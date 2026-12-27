package chronus.protocol.v1_5;

import chronus.protocol.translation.Packets;
import chronus.protocol.translation.TranslationStep;
import chronus.protocol.v1_3.Translation1_3;
import io.netty.buffer.ByteBuf;

import java.util.List;

import static chronus.protocol.translation.Packets.copy;
import static chronus.protocol.translation.Packets.copyRest;
import static chronus.protocol.translation.Packets.create;

/**
 * Translates between 1.5 (client side) and 1.4.6 (server side).
 */
public final class Translation1_5 implements TranslationStep {

    /** 1.4.6 object types of the three minecarts; 1.5 uses type 10 with the kind as data. */
    private static final int MINECART = 10;
    private static final int CHEST_MINECART = 11;
    private static final int FURNACE_MINECART = 12;

    /** Click modes of 1.5 that older servers understand: a normal and a shift click. */
    private static final int MODE_CLICK = 0;
    private static final int MODE_SHIFT_CLICK = 1;

    /**
     * Button value that makes a 1.2.5 server ignore a click: it only handles buttons 0 and 1
     * ({@code Container.clickItem} returns at once for anything else).
     */
    private static final int IGNORED_BUTTON = 2;

    @Override
    public void toClient(ByteBuf packet, List<ByteBuf> out) {
        ByteBuf result = switch (Packets.id(packet)) {
            case 0x17 -> vehicleSpawn(packet);
            case 0x64 -> openWindow(packet);
            default -> packet;
        };
        if (result != packet) {
            packet.release();
        }
        out.add(result);
    }

    /** Chest and furnace minecarts become type 10 with data 1 or 2; data above 0 needs a velocity. */
    private static ByteBuf vehicleSpawn(ByteBuf in) {
        int type = in.getByte(in.readerIndex() + 5);
        if (type != CHEST_MINECART && type != FURNACE_MINECART) {
            return in;
        }
        in.skipBytes(1);
        ByteBuf out = create(in, 0x17);
        out.writeInt(in.readInt()); // entity id
        in.skipBytes(1);
        out.writeByte(MINECART);
        copy(in, out, 3 * Integer.BYTES + 2); // x, y, z, pitch, yaw
        int data = in.readInt();
        out.writeInt(type - MINECART);
        if (data > 0) {
            copyRest(in, out);
        } else {
            out.writeZero(3 * Short.BYTES);
        }
        return out;
    }

    /**
     * 1.5 adds "the title is literal text". 1.2.5 sends translation keys such as
     * "container.chest", so: false, the client translates it.
     */
    private static ByteBuf openWindow(ByteBuf in) {
        ByteBuf out = create(in, 0x64);
        in.skipBytes(1);
        copyRest(in, out);
        out.writeBoolean(false);
        return out;
    }

    @Override
    public void toServer(ByteBuf packet, List<ByteBuf> out) {
        if (Packets.id(packet) != 0x66) {
            out.add(packet);
            return;
        }
        out.add(windowClick(packet));
        packet.release();
    }

    /**
     * 1.5 replaced the click's "shift" flag with a mode. Normal and shift clicks map back
     * directly. The newer modes (number keys, middle click, dropping with Q, dragging,
     * double click) do not exist in 1.2.5.
     *
     * <p>For those the client has already changed its inventory on screen. So the click is
     * sent with a button the server ignores and an item that cannot match: the server then
     * rejects the click and sends the real inventory, which puts the client back in sync.
     */
    private static ByteBuf windowClick(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x66);
        copy(in, out, 1 + Short.BYTES); // window, slot
        byte button = in.readByte();
        short action = in.readShort();
        int mode = in.readByte();

        if (mode == MODE_CLICK || mode == MODE_SHIFT_CLICK) {
            out.writeByte(button);
            out.writeShort(action);
            out.writeByte(mode); // 0 = normal, 1 = shift: the same values as the old flag
            copyRest(in, out);   // clicked item
        } else {
            out.writeByte(IGNORED_BUTTON);
            out.writeShort(action);
            out.writeByte(0);
            Translation1_3.writeSlot(out, 1, 1, 0); // one stone: never what an ignored click returns
        }
        return out;
    }
}
