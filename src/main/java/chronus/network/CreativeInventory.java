package chronus.network;

import chronus.protocol.translation.Packets;
import chronus.protocol.v1_2_5.Protocol1_2_5;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageDecoder;

import java.util.Arrays;
import java.util.List;
import java.util.logging.Logger;

/**
 * Lets a client newer than 1.2.5 put creative items anywhere in its inventory.
 *
 * <p>From 1.3 on, the creative screen shows the whole inventory and the armour slots, and the
 * client sends every change there as a creative-slot packet (0x6B). A 1.2.5 server only takes
 * those for the hotbar (slots 36 - 44) and ignores the rest: a 1.2.5 creative player had no
 * inventory screen. So without help the item is gone again after the next inventory update.
 *
 * <p>Normal window clicks (0x66) do reach every slot, also in creative. So a creative change
 * to slot T is carried out as a short series the hub does accept, with a hotbar slot H as a
 * stepping stone:
 * <ol>
 *   <li>creative: H := the new item (or empty, when T is being cleared);</li>
 *   <li>click H: the new item goes onto the cursor (skipped when clearing);</li>
 *   <li>click T: the cursor goes into T, and what T held goes onto the cursor;</li>
 *   <li>click H: whatever is on the cursor goes into H;</li>
 *   <li>creative: H := what H held before, which also throws away that leftover.</li>
 * </ol>
 *
 * <p>The hub only accepts a click if the packet names the item the slot held before the click
 * (id, count, damage and NBT must all match). After a mismatch it refuses every further click
 * until the client answers. So this class keeps a copy of the player's own inventory
 * (window 0) exactly as the hub sent it, and keeps the hub's confirmations of its own clicks
 * away from the client, which never sent them.
 *
 * <p>Both halves sit where packets are in the 1.2.5 layout: {@link FromServer} on the backend
 * connection right after the framer, {@link FromClient} on the client connection after the
 * {@link ItemFilter}. Both connections share one event loop, so no locking is needed.
 */
final class CreativeInventory {

    static final String SERVER_NAME = "chronus-creative-server";
    static final String CLIENT_NAME = "chronus-creative-client";

    private static final Logger LOG = Logger.getLogger(CreativeInventory.class.getName());

    // 1.2.5 packet ids
    private static final int LOGIN = 0x01;
    private static final int RESPAWN = 0x09;
    private static final int GAME_STATE = 0x46;
    private static final int OPEN_WINDOW = 0x64;
    private static final int CLOSE_WINDOW = 0x65;
    private static final int WINDOW_CLICK = 0x66;
    private static final int SET_SLOT = 0x67;
    private static final int WINDOW_ITEMS = 0x68;
    private static final int TRANSACTION = 0x6A;
    private static final int CREATIVE_SLOT = 0x6B;

    /** Game state change (0x46) reason that carries a new game mode. */
    private static final int GAME_MODE_CHANGED = 3;
    private static final int CREATIVE = 1;

    /**
     * The player's own inventory window. Its 45 slots: 0 crafting result, 1 - 4 crafting grid,
     * 5 - 8 armour, 9 - 35 main inventory, 36 - 44 hotbar.
     */
    private static final int INVENTORY_WINDOW = 0;
    private static final int SLOTS = 45;
    private static final int FIRST_SETTABLE = 1; // the crafting result cannot be set
    private static final int HOTBAR = 36;

    /** Click fields: a plain left click, and the action number that marks our own clicks. */
    private static final int LEFT_BUTTON = 0;
    private static final short OWN_ACTION = Short.MIN_VALUE + 1; // ItemFilter's resync uses MIN_VALUE

    /** An empty slot in the 1.2.5 layout: item id -1. */
    private static final byte[] EMPTY = {(byte) 0xFF, (byte) 0xFF};
    private static final int MAX_STACK = 64;

    /** The inventory as the hub sees it, each slot as its 1.2.5 bytes. */
    private final byte[][] slots = new byte[SLOTS][];

    private boolean creative;

    /** A chest, furnace and so on: clicks then go to that window, not to the inventory. */
    private boolean otherWindowOpen;

    CreativeInventory() {
        Arrays.fill(slots, EMPTY);
    }

    /** The shared state of the {@link FromServer} on this backend connection, or null if it has none. */
    static CreativeInventory of(Channel backend) {
        FromServer handler = backend.pipeline().get(FromServer.class);
        return handler == null ? null : handler.owner();
    }

    FromServer fromServer() {
        return new FromServer();
    }

    FromClient fromClient() {
        return new FromClient();
    }

    /** Watches the hub's packets to follow the game mode, open windows and the inventory. */
    final class FromServer extends MessageToMessageDecoder<ByteBuf> {

        private CreativeInventory owner() {
            return CreativeInventory.this;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf packet, List<Object> out) {
            ByteBuf in = packet.duplicate().skipBytes(1);
            switch (Packets.id(packet)) {
                case LOGIN -> {
                    in.skipBytes(Integer.BYTES);  // entity id
                    Packets.readString(in);       // name (empty)
                    Packets.readString(in);       // level type
                    creative = in.readInt() == CREATIVE;
                }
                case RESPAWN -> {
                    in.skipBytes(Integer.BYTES + Byte.BYTES); // dimension, difficulty
                    creative = in.readByte() == CREATIVE;
                }
                case GAME_STATE -> {
                    if (in.readByte() == GAME_MODE_CHANGED) {
                        creative = in.readByte() == CREATIVE;
                    }
                }
                case OPEN_WINDOW -> otherWindowOpen = true;
                case CLOSE_WINDOW -> otherWindowOpen = false;
                case SET_SLOT -> {
                    if (in.readByte() == INVENTORY_WINDOW) { // window -1 is the cursor
                        int slot = in.readShort();
                        if (slot >= 0 && slot < SLOTS) {
                            slots[slot] = readSlot(in);
                        }
                    }
                }
                case WINDOW_ITEMS -> {
                    if (in.readByte() == INVENTORY_WINDOW) {
                        int count = in.readShort();
                        for (int slot = 0; slot < Math.min(count, SLOTS); slot++) {
                            slots[slot] = readSlot(in);
                        }
                    }
                }
                case TRANSACTION -> {
                    boolean ours = in.readByte() == INVENTORY_WINDOW && in.readShort() == OWN_ACTION;
                    if (ours && in.readBoolean()) {
                        return; // the hub accepted one of our clicks: nothing for the client
                    }
                    // A refused click of ours goes on: the client answers it, and only that
                    // answer lets the hub take clicks again.
                }
                default -> {
                }
            }
            out.add(packet.retain());
        }
    }

    /** Turns creative changes outside the hotbar into clicks the hub accepts. */
    final class FromClient extends MessageToMessageDecoder<ByteBuf> {

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf packet, List<Object> out) {
            int id = Packets.id(packet);
            if (id == CLOSE_WINDOW) {
                otherWindowOpen = false;
            }
            if (id != CREATIVE_SLOT || !creative) {
                out.add(packet.retain());
                return;
            }
            ByteBuf in = packet.duplicate().skipBytes(1);
            int slot = in.readShort();
            byte[] item = readSlot(in);
            if (!isAccepted(item)) {
                out.add(packet.retain()); // the hub ignores this one, as it would from any client
                return;
            }
            if (slot >= HOTBAR && slot < SLOTS) {
                slots[slot] = item; // the hub takes this one as it is
                out.add(packet.retain());
                return;
            }
            if (slot < FIRST_SETTABLE || slot >= HOTBAR || otherWindowOpen) {
                out.add(packet.retain()); // not a slot of the inventory screen: leave it to the hub
                return;
            }
            LOG.fine(() -> String.format("Creative item for slot %d from %s placed by clicks",
                    slot, ClientAddress.of(ctx.channel())));
            place(ctx, slot, item, out);
        }
    }

    /** Puts {@code item} (or nothing) into a slot outside the hotbar; see the class comment. */
    private void place(ChannelHandlerContext ctx, int slot, byte[] item, List<Object> out) {
        int stone = steppingStone();
        byte[] stoneBefore = slots[stone];
        byte[] slotBefore = slots[slot];

        out.add(creativeSlot(ctx, stone, item));
        if (!isEmpty(item)) {
            out.add(click(ctx, stone, item));
        }
        out.add(click(ctx, slot, slotBefore));
        out.add(click(ctx, stone, EMPTY));
        out.add(creativeSlot(ctx, stone, stoneBefore));

        if (isEmpty(item) || isEmpty(slotBefore)) {
            slots[slot] = item; // a plain put or clear: the hub now has what the client shows
        } else {
            // Into an occupied slot the hub may swap or merge: let it send what it made of it.
            out.add(ItemFilter.inventoryResync(ctx));
        }
    }

    /** An empty hotbar slot if there is one (so the player's held item does not flicker), else the last. */
    private int steppingStone() {
        for (int slot = HOTBAR; slot < SLOTS; slot++) {
            if (isEmpty(slots[slot])) {
                return slot;
            }
        }
        return SLOTS - 1;
    }

    /** The checks the hub makes before it takes a creative item (unknown ids are the ItemFilter's job). */
    private static boolean isAccepted(byte[] item) {
        if (isEmpty(item)) {
            return true;
        }
        int count = item[2];
        int damage = (short) ((item[3] & 0xFF) << 8 | item[4] & 0xFF);
        return count > 0 && count <= MAX_STACK && damage >= 0;
    }

    private static boolean isEmpty(byte[] item) {
        return item[0] < 0; // a negative item id
    }

    /** Reads one slot (1.2.5 layout) and returns its bytes. */
    private static byte[] readSlot(ByteBuf in) {
        int start = in.readerIndex();
        Protocol1_2_5.SLOT.skip(in); // the packet is complete, so the slot is too
        byte[] bytes = new byte[in.readerIndex() - start];
        in.getBytes(start, bytes);
        return bytes;
    }

    private static ByteBuf creativeSlot(ChannelHandlerContext ctx, int slot, byte[] item) {
        ByteBuf out = ctx.alloc().buffer(1 + Short.BYTES + item.length);
        out.writeByte(CREATIVE_SLOT);
        out.writeShort(slot);
        out.writeBytes(item);
        return out;
    }

    /** A left click on an inventory slot; {@code before} is what the slot holds, or the hub refuses it. */
    private static ByteBuf click(ChannelHandlerContext ctx, int slot, byte[] before) {
        ByteBuf out = ctx.alloc().buffer(1 + 1 + Short.BYTES + 1 + Short.BYTES + 1 + before.length);
        out.writeByte(WINDOW_CLICK);
        out.writeByte(INVENTORY_WINDOW);
        out.writeShort(slot);
        out.writeByte(LEFT_BUTTON);
        out.writeShort(OWN_ACTION);
        out.writeBoolean(false); // shift
        out.writeBytes(before);
        return out;
    }
}
