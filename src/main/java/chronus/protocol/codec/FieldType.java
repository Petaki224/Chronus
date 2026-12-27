package chronus.protocol.codec;

import io.netty.buffer.ByteBuf;

/**
 * One field of a pre-netty packet, for example an int or a string.
 *
 * <p>Pre-netty packets carry no length, so the only way to find where a packet ends is to
 * walk over its fields one by one. That is all a field type does: {@link #skip} moves the
 * reader index past the field.
 */
@FunctionalInterface
public interface FieldType {

    /**
     * Moves the reader index past this field.
     *
     * <p>Network data arrives in pieces, so the field may not be complete yet. Then this
     * method returns {@code false}; it may already have moved the reader index, so the
     * caller resets it to the start of the packet and tries again when more bytes are in.
     *
     * @return {@code true} if the whole field was skipped, {@code false} if more bytes are needed
     * @throws io.netty.handler.codec.CorruptedFrameException if the data cannot be valid
     */
    boolean skip(ByteBuf in);
}
