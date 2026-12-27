package chronus.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.charset.StandardCharsets;

/**
 * Reads and writes strings in the pre-netty format:
 * an unsigned 16-bit length (in characters), followed by that many UTF-16BE characters.
 */
public final class LegacyStrings {

    private LegacyStrings() {
    }

    /**
     * Tries to read a string from the buffer.
     *
     * <p>Network data arrives in pieces, so the string may not be complete yet. In that case
     * this method returns {@code null} and leaves the reader index untouched; call it again
     * when more bytes have arrived.
     *
     * @param maxLength the longest string (in characters) that is accepted
     * @return the string, or {@code null} if the buffer does not hold the whole string yet
     * @throws CorruptedFrameException if the announced length is above {@code maxLength}
     */
    public static String tryRead(ByteBuf in, int maxLength) {
        if (in.readableBytes() < Short.BYTES) {
            return null;
        }
        int length = in.getUnsignedShort(in.readerIndex());
        if (length > maxLength) {
            throw new CorruptedFrameException("String of " + length + " chars exceeds limit of " + maxLength);
        }
        int byteLength = length * Character.BYTES;
        if (in.readableBytes() < Short.BYTES + byteLength) {
            return null;
        }
        in.skipBytes(Short.BYTES);
        return in.readCharSequence(byteLength, StandardCharsets.UTF_16BE).toString();
    }

    public static void write(ByteBuf out, String value) {
        out.writeShort(value.length());
        out.writeCharSequence(value, StandardCharsets.UTF_16BE);
    }
}
