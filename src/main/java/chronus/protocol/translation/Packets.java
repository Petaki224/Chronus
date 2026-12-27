package chronus.protocol.translation;

import chronus.protocol.LegacyStrings;
import io.netty.buffer.ByteBuf;

/**
 * Small helpers for rewriting packets. Translation steps read the old packet field by field
 * and write the new one; these helpers keep that code short.
 *
 * <p>The packets have already passed the {@code PacketFramer}, so they are known to be
 * complete: reads never run out of bytes.
 */
public final class Packets {

    private Packets() {
    }

    public static ByteBuf create(ByteBuf like, int id) {
        ByteBuf out = like.alloc().buffer();
        out.writeByte(id);
        return out;
    }

    /** The packet id (the first byte), without moving the reader index. */
    public static int id(ByteBuf packet) {
        return packet.getUnsignedByte(packet.readerIndex());
    }

    /** Reads a string; the packet is complete, so it is always there. */
    public static String readString(ByteBuf in) {
        return LegacyStrings.tryRead(in, Short.MAX_VALUE);
    }

    public static void writeString(ByteBuf out, String value) {
        LegacyStrings.write(out, value);
    }

    public static void copy(ByteBuf in, ByteBuf out, int length) {
        out.writeBytes(in, length);
    }

    public static void copyRest(ByteBuf in, ByteBuf out) {
        out.writeBytes(in);
    }

    /** Copies a byte array with a signed 16-bit length; a negative length (no data) is copied as is. */
    public static void copyShortBytes(ByteBuf in, ByteBuf out) {
        short length = in.readShort();
        out.writeShort(length);
        if (length > 0) {
            out.writeBytes(in, length);
        }
    }

    /**
     * Copies entity metadata entries (see {@code Protocol1_2_5.METADATA}) up to and including
     * the end marker 0x7F. Only valid for versions where an item entry is 5 bytes (1.2.5 - 1.3).
     */
    public static void copyMetadata(ByteBuf in, ByteBuf out) {
        while (true) {
            int header = in.readUnsignedByte();
            out.writeByte(header);
            if (header == 0x7F) {
                return;
            }
            copyMetadataValue(header >> 5, in, out);
        }
    }

    /** Copies one metadata value of the given type (the 1.2.5 - 1.3 layout). */
    public static void copyMetadataValue(int type, ByteBuf in, ByteBuf out) {
        switch (type) {
            case 0 -> copy(in, out, 1);
            case 1 -> copy(in, out, 2);
            case 2, 3 -> copy(in, out, 4);
            case 4 -> writeString(out, readString(in));
            case 5 -> copy(in, out, 5);
            case 6 -> copy(in, out, 12);
            default -> {
                // type 7 does not exist and carries no value
            }
        }
    }
}
