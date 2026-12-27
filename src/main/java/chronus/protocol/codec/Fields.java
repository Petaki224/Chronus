package chronus.protocol.codec;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

/**
 * The field types every pre-netty version shares. Version-specific fields (item slots,
 * entity metadata, packets with a length or a condition inside) live in that version's
 * protocol definition, built from the helpers here.
 *
 * <p>All numbers are big-endian, as written by Java's {@code DataOutputStream}.
 */
public final class Fields {

    public static final FieldType BYTE = fixed(Byte.BYTES);
    public static final FieldType BOOLEAN = fixed(1);
    public static final FieldType SHORT = fixed(Short.BYTES);
    public static final FieldType INT = fixed(Integer.BYTES);
    public static final FieldType LONG = fixed(Long.BYTES);
    public static final FieldType FLOAT = fixed(Float.BYTES);
    public static final FieldType DOUBLE = fixed(Double.BYTES);

    /** String: signed 16-bit length in characters, then that many UTF-16BE characters. */
    public static final FieldType STRING = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        int length = in.readShort();
        if (length < 0) {
            throw new CorruptedFrameException("negative string length " + length);
        }
        return skipBytes(in, length * Character.BYTES);
    };

    /** Byte array with a signed 16-bit length (1.3+ encryption packets). A negative length is invalid. */
    public static final FieldType SHORT_BYTES = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        return skipBytes(in, in.readShort());
    };

    /** Byte array with a signed 16-bit length, where a negative length means "absent" (gzipped NBT). */
    public static final FieldType OPTIONAL_SHORT_BYTES = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        int length = in.readShort();
        return length < 0 || skipBytes(in, length);
    };

    /** Byte array with an unsigned 16-bit length (1.4.4+ map data). */
    public static final FieldType USHORT_BYTES = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        return skipBytes(in, in.readUnsignedShort());
    };

    private Fields() {
    }

    /**
     * A field repeated a number of times, where the count comes first as a signed byte or
     * short ({@code countBytes} 1 or 2). A negative count is invalid.
     */
    public static FieldType repeated(int countBytes, FieldType element) {
        return in -> {
            if (in.readableBytes() < countBytes) {
                return false;
            }
            int count = countBytes == 1 ? in.readByte() : in.readShort();
            if (count < 0) {
                throw new CorruptedFrameException("negative count " + count);
            }
            for (int i = 0; i < count; i++) {
                if (!element.skip(in)) {
                    return false;
                }
            }
            return true;
        };
    }

    /**
     * Entity metadata: entries until the byte 0x7F. Each entry starts with a byte whose top
     * 3 bits are the value type: 0 byte, 1 short, 2 int, 3 float, 4 string, 5 item, 6 three
     * ints. The item layout differs between versions, so it is passed in.
     */
    public static FieldType metadata(FieldType item) {
        return in -> {
            while (true) {
                if (!in.isReadable()) {
                    return false;
                }
                int header = in.readUnsignedByte();
                if (header == 0x7F) {
                    return true;
                }
                boolean complete = switch (header >> 5) {
                    case 0 -> skipBytes(in, 1);
                    case 1 -> skipBytes(in, 2);
                    case 2, 3 -> skipBytes(in, 4);
                    case 4 -> STRING.skip(in);
                    case 5 -> item.skip(in);
                    case 6 -> skipBytes(in, 12);
                    default -> true; // type 7 does not exist and carries no value
                };
                if (!complete) {
                    return false;
                }
            }
        };
    }

    public static FieldType fixed(int bytes) {
        return in -> skipBytes(in, bytes);
    }

    /**
     * Skips {@code count} bytes if they are all there.
     *
     * @return {@code false} if fewer than {@code count} bytes are readable
     */
    public static boolean skipBytes(ByteBuf in, int count) {
        if (count < 0) {
            throw new CorruptedFrameException("negative length " + count);
        }
        if (in.readableBytes() < count) {
            return false;
        }
        in.skipBytes(count);
        return true;
    }
}
