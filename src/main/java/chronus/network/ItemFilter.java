package chronus.network;

import chronus.protocol.v1_2_5.KnownItems;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageDecoder;

import java.util.List;
import java.util.logging.Logger;

/**
 * Keeps items that 1.2.5 does not know away from the hub.
 *
 * <p>A newer client can hold items the hub has never heard of: its creative inventory offers
 * emeralds, ender chests and so on. A 1.2.5 server that reads such an item id fails on it
 * (it looks the id up in its item list and gets null), which drops the player. This handler
 * checks every item a client sends against {@link KnownItems} and takes unknown ones out.
 *
 * <p>It sits on the client connection after translation, so it sees the 1.2.5 layout whatever
 * the client's version. Three packets carry an item, always as their last field:
 * <ul>
 *   <li>0x0F place and 0x66 window click: the item is only the client's idea of what it holds;
 *       the server works from its own inventory. It is sent as "no item". For a click the
 *       server then sees a mismatch, rejects it and sends the real inventory.</li>
 *   <li>0x6B creative slot: the client put the item into its inventory. The slot is emptied on
 *       the server and the server is asked for the real inventory, so the item disappears from
 *       the client's screen too. Throwing an unknown item away (slot -1) is just dropped.</li>
 * </ul>
 */
final class ItemFilter extends MessageToMessageDecoder<ByteBuf> {

    static final String NAME = "chronus-item-filter";

    private static final Logger LOG = Logger.getLogger(ItemFilter.class.getName());

    private static final int PLACE = 0x0F;
    private static final int WINDOW_CLICK = 0x66;
    private static final int CREATIVE_SLOT = 0x6B;

    /** Where the item starts in each of those packets (1.2.5 layout, counted from the id). */
    private static final int PLACE_ITEM = 1 + Integer.BYTES + 1 + Integer.BYTES + 1;  // x, y, z, face
    private static final int CLICK_ITEM = 1 + 1 + Short.BYTES + 1 + Short.BYTES + 1; // window, slot, button, action, shift
    private static final int CREATIVE_ITEM = 1 + Short.BYTES;                         // slot

    /**
     * The click that makes the server send the whole inventory: a button 1.2.5 ignores
     * ({@code Container.clickItem} only handles 0 and 1) and an item that cannot match the
     * result (one stone), so the server rejects it and resends every slot. It is the same
     * mechanism the 1.5 translation uses for inventory actions 1.2.5 does not have.
     */
    private static final int INVENTORY_WINDOW = 0;
    private static final int HOTBAR_SLOT = 36;
    private static final int IGNORED_BUTTON = 2;
    private static final short RESYNC_ACTION = Short.MIN_VALUE; // the client echoes it back; any value works
    private static final int STONE = 1;

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf packet, List<Object> out) {
        int id = packet.getUnsignedByte(packet.readerIndex());
        int itemAt = switch (id) {
            case PLACE -> PLACE_ITEM;
            case WINDOW_CLICK -> CLICK_ITEM;
            case CREATIVE_SLOT -> CREATIVE_ITEM;
            default -> -1;
        };
        if (itemAt < 0) {
            out.add(packet.retain());
            return;
        }
        int item = packet.getShort(packet.readerIndex() + itemAt);
        if (KnownItems.isKnown(item)) {
            out.add(packet.retain());
            return;
        }
        LOG.fine(() -> String.format("Unknown item %d in packet 0x%02X from %s taken out",
                item, id, ClientAddress.of(ctx.channel())));

        if (id != CREATIVE_SLOT) {
            out.add(withoutItem(ctx, packet, itemAt));
            return;
        }
        int slot = packet.getShort(packet.readerIndex() + 1);
        if (slot < 0) {
            return; // thrown out of the creative inventory: nothing to undo
        }
        out.add(withoutItem(ctx, packet, itemAt));
        out.add(inventoryResync(ctx));
    }

    /** The packet up to its item, then "no item". */
    private static ByteBuf withoutItem(ChannelHandlerContext ctx, ByteBuf packet, int itemAt) {
        ByteBuf out = ctx.alloc().buffer(itemAt + Short.BYTES);
        out.writeBytes(packet, packet.readerIndex(), itemAt);
        out.writeShort(-1);
        return out;
    }

    /** A window click the server rejects, after which it sends the whole inventory. */
    static ByteBuf inventoryResync(ChannelHandlerContext ctx) {
        ByteBuf out = ctx.alloc().buffer(CLICK_ITEM + Short.BYTES + 1 + Short.BYTES);
        out.writeByte(WINDOW_CLICK);
        out.writeByte(INVENTORY_WINDOW);
        out.writeShort(HOTBAR_SLOT);
        out.writeByte(IGNORED_BUTTON);
        out.writeShort(RESYNC_ACTION);
        out.writeBoolean(false); // shift
        out.writeShort(STONE);   // 1.2.5 slot: id, count, damage (stone has no NBT field)
        out.writeByte(1);
        out.writeShort(0);
        return out;
    }
}
