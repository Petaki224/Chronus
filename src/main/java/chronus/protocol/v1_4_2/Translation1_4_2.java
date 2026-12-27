package chronus.protocol.v1_4_2;

import chronus.protocol.translation.Packets;
import chronus.protocol.translation.TranslationStep;
import chronus.protocol.v1_3.Translation1_3;
import io.netty.buffer.ByteBuf;

import java.util.List;

import static chronus.protocol.translation.Packets.copyRest;
import static chronus.protocol.translation.Packets.create;

/**
 * Translates between 1.4.2 (client side) and 1.3 (server side).
 *
 * <p>Entity metadata also changed (an empty item value got shorter), but 1.2.5 entities
 * never carry item values, so metadata passes unchanged.
 */
public final class Translation1_4_2 implements TranslationStep {

    @Override
    public void toClient(ByteBuf packet, List<ByteBuf> out) {
        ByteBuf result = switch (Packets.id(packet)) {
            case 0x04 -> updateTime(packet);
            case 0x15 -> pickupSpawn(packet);
            case 0x3D -> worldEvent(packet);
            default -> packet;
        };
        if (result != packet) {
            packet.release();
        }
        out.add(result);
    }

    /** 1.4 sends the world age before the time of day; the time serves for both. */
    private static ByteBuf updateTime(ByteBuf in) {
        in.skipBytes(1);
        long time = in.readLong();
        ByteBuf out = create(in, 0x04);
        out.writeLong(time);
        out.writeLong(time);
        return out;
    }

    /** The dropped item is now a slot (with an NBT field) instead of id, count and damage. */
    private static ByteBuf pickupSpawn(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x15);
        out.writeInt(in.readInt()); // entity id
        short item = in.readShort();
        byte count = in.readByte();
        short damage = in.readShort();
        Translation1_3.writeSlot(out, item, count, damage);
        copyRest(in, out); // position and motion
        return out;
    }

    /** 1.4 adds "play at any distance" (used for the wither and the dragon); always off here. */
    private static ByteBuf worldEvent(ByteBuf in) {
        ByteBuf out = create(in, 0x3D);
        in.skipBytes(1);
        copyRest(in, out);
        out.writeBoolean(false);
        return out;
    }

    @Override
    public void toServer(ByteBuf packet, List<ByteBuf> out) {
        if (Packets.id(packet) == 0xCC) {
            packet.release(); // client settings: unknown to the server (1.3 had a shorter layout)
            return;
        }
        out.add(packet);
    }
}
