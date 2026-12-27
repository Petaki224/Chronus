package chronus.protocol.v1_4_6;

import chronus.protocol.translation.Packets;
import chronus.protocol.translation.TranslationStep;
import io.netty.buffer.ByteBuf;

import java.util.List;

import static chronus.protocol.translation.Packets.copy;
import static chronus.protocol.translation.Packets.copyRest;
import static chronus.protocol.translation.Packets.create;

/**
 * Translates between 1.4.6 (client side) and 1.4.4 (server side).
 *
 * <p>The main change: dropped items are no longer spawned with their own packet (0x15) but
 * as an object of type 2 (0x17), followed by entity metadata that holds the item.
 */
public final class Translation1_4_6 implements TranslationStep {

    /** Object type of a dropped item in 0x17. */
    private static final int ITEM_OBJECT = 2;

    /** Metadata entry header: type 5 (item) at index 10, where an item entity keeps its stack. */
    private static final int ITEM_METADATA_HEADER = 5 << 5 | 10;

    @Override
    public void toClient(ByteBuf packet, List<ByteBuf> out) {
        switch (Packets.id(packet)) {
            case 0x15 -> {
                pickupSpawn(packet, out);
                packet.release();
            }
            case 0x17 -> {
                out.add(vehicleSpawn(packet));
                packet.release();
            }
            default -> out.add(packet);
        }
    }

    /**
     * 0x15 (entity, slot, x, y, z, motion as bytes of 1/128) becomes an item object with the
     * motion as a velocity (shorts of 1/8000), plus metadata with the item stack.
     */
    private static void pickupSpawn(ByteBuf in, List<ByteBuf> out) {
        in.skipBytes(1);
        int entity = in.readInt();
        int slotStart = in.readerIndex();
        skipSlot(in);
        ByteBuf slot = in.slice(slotStart, in.readerIndex() - slotStart);

        ByteBuf spawn = create(in, 0x17);
        spawn.writeInt(entity);
        spawn.writeByte(ITEM_OBJECT);
        copy(in, spawn, 3 * Integer.BYTES); // x, y, z
        spawn.writeByte(0);                 // pitch
        spawn.writeByte(0);                 // yaw
        spawn.writeInt(1);                  // data above 0: a velocity follows
        for (int i = 0; i < 3; i++) {
            spawn.writeShort(in.readByte() * 8000 / 128);
        }
        out.add(spawn);

        ByteBuf metadata = create(in, 0x28);
        metadata.writeInt(entity);
        metadata.writeByte(ITEM_METADATA_HEADER);
        metadata.writeBytes(slot);
        metadata.writeByte(0x7F);
        out.add(metadata);
    }

    /** 1.4.6 adds pitch and yaw after the position. */
    private static ByteBuf vehicleSpawn(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x17);
        copy(in, out, Integer.BYTES + 1 + 3 * Integer.BYTES); // entity, type, x, y, z
        out.writeByte(0);
        out.writeByte(0);
        copyRest(in, out); // data and velocity
        return out;
    }

    /** Skips a 1.3+ slot (see {@code Protocol1_3.SLOT}). */
    private static void skipSlot(ByteBuf in) {
        if (in.readShort() < 0) {
            return;
        }
        in.skipBytes(1 + Short.BYTES);
        short nbt = in.readShort();
        if (nbt > 0) {
            in.skipBytes(nbt);
        }
    }

    @Override
    public void toServer(ByteBuf packet, List<ByteBuf> out) {
        out.add(packet);
    }
}
