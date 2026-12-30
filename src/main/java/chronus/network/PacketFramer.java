package chronus.network;

import chronus.protocol.Disconnect;
import chronus.protocol.codec.Direction;
import chronus.protocol.codec.PacketDefinition;
import chronus.protocol.codec.ProtocolDefinition;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.List;
import java.util.logging.Logger;

/**
 * Cuts a pre-netty byte stream into whole packets.
 *
 * <p>Pre-netty packets have no length prefix, so the framer walks over each packet's fields
 * using the {@link ProtocolDefinition} to find where it ends. Every complete packet is passed
 * on as its own buffer (id byte included); an incomplete one waits for more bytes. This is
 * the base for translation: later steps can look at, change or drop single packets.
 *
 * <p>If a packet id is unknown or a packet cannot be valid, the stream can no longer be
 * followed: the player is kicked with the packet id and the packet before it. A wrong
 * layout in the definition usually shows up as a garbage id right after the culprit, so
 * the previous packet is the first suspect.
 */
final class PacketFramer extends ByteToMessageDecoder {

    static final String NAME = "chronus-framer";

    private static final Logger LOG = Logger.getLogger(PacketFramer.class.getName());

    private final ProtocolDefinition protocol;
    private final Direction direction;
    private final Channel client;
    /** Largest packet accepted; a larger one cannot be a real packet and is not buffered. */
    private final int maxPacket;

    /** The last complete packet, for error messages. */
    private PacketDefinition previous;
    private boolean failed;
    /** Added to the kick message on an error, when something is known about the likely cause. */
    private String hint;

    /**
     * @param protocol  the version spoken on this connection
     * @param direction which way the bytes on this connection travel
     * @param client    the player's connection: kicked on a framing error, from either side
     * @param maxPacket the largest packet accepted ({@code [packets]} in chronus_advanced.toml)
     */
    PacketFramer(ProtocolDefinition protocol, Direction direction, Channel client, int maxPacket) {
        this.maxPacket = maxPacket;
        this.protocol = protocol;
        this.direction = direction;
        this.client = client;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        if (failed) {
            in.skipBytes(in.readableBytes()); // connection is being closed; ignore the rest
            return;
        }
        if (!in.isReadable()) {
            return;
        }

        int start = in.readerIndex();
        int id = in.readUnsignedByte();
        PacketDefinition packet = protocol.packet(direction, id);
        if (packet == null) {
            fail(ctx, String.format("unknown %s packet 0x%02X", direction.name().toLowerCase(), id));
            return;
        }

        boolean complete;
        try {
            complete = packet.skipFields(in);
        } catch (CorruptedFrameException e) {
            fail(ctx, "invalid " + packet + ": " + e.getMessage());
            return;
        }
        if (!complete) {
            if (in.writerIndex() - start > maxPacket) {
                // A field announced more data than any real packet has: do not wait for it.
                fail(ctx, packet + " larger than " + maxPacket + " bytes (packets in chronus_advanced.toml)");
                return;
            }
            in.readerIndex(start); // wait for the rest of the packet
            return;
        }

        out.add(in.retainedSlice(start, in.readerIndex() - start));
        previous = packet;
    }

    /** Sets the hint for the kick message on an error (see {@link #hint}). */
    void hint(String hint) {
        this.hint = hint;
    }

    /** Logs the error, kicks the player and closes this connection. */
    private void fail(ChannelHandlerContext ctx, String problem) {
        failed = true;
        String after = previous == null ? "none" : previous.toString();
        LOG.warning("Protocol error (" + protocol.name() + ", " + ClientAddress.of(client) + "): "
                + problem + ", previous packet: " + after);
        Disconnect.send(client, "Chronus protocol error: " + problem + " (after " + after + ")"
                + (hint != null ? ". " + hint : ""));
        if (ctx.channel() != client) {
            ctx.close();
        }
    }
}
