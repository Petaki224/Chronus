package chronus.protocol.v1_4_4;

import chronus.protocol.translation.Packets;
import chronus.protocol.translation.TranslationStep;
import io.netty.buffer.ByteBuf;

import java.util.List;

import static chronus.protocol.translation.Packets.copy;
import static chronus.protocol.translation.Packets.create;

/**
 * Translates between 1.4.4 (client side) and 1.4.2 (server side): only the map data
 * length grew from a byte to a short. (Metadata item values grew too, but 1.2.5 entities
 * never carry them.)
 */
public final class Translation1_4_4 implements TranslationStep {

    @Override
    public void toClient(ByteBuf packet, List<ByteBuf> out) {
        if (Packets.id(packet) != 0x83) {
            out.add(packet);
            return;
        }
        packet.skipBytes(1);
        ByteBuf result = create(packet, 0x83);
        copy(packet, result, 2 * Short.BYTES); // item type, map id
        int length = packet.readUnsignedByte();
        result.writeShort(length);
        copy(packet, result, length);
        packet.release();
        out.add(result);
    }

    @Override
    public void toServer(ByteBuf packet, List<ByteBuf> out) {
        out.add(packet);
    }
}
