package chronus.protocol.codec;

import io.netty.buffer.ByteBuf;

import java.util.List;

/**
 * The layout of one packet: its id, a readable name (for logs) and its fields in order.
 *
 * @param id     the packet id, the first byte on the wire
 * @param name   for log messages, e.g. "MapChunk"
 * @param fields the fields after the id, in wire order
 */
public record PacketDefinition(int id, String name, List<FieldType> fields) {

    /**
     * Moves the reader index past this packet's fields (the id byte is already read).
     *
     * @return {@code false} if the packet is not complete yet (see {@link FieldType#skip})
     */
    public boolean skipFields(ByteBuf in) {
        for (FieldType field : fields) {
            if (!field.skip(in)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        return String.format("0x%02X %s", id, name);
    }
}
