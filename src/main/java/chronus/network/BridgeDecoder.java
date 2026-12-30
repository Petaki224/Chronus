package chronus.network;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Reads the frames of a server with ChronusBridge (see {@link BridgeLink}): instead of the
 * {@link PacketFramer}, it passes on each PACKET as one whole packet buffer, and the other
 * frames as {@link BridgeLink} records. The first frame must be HELLO; anything else means the
 * server has no bridge (any more), and the connection fails.
 */
final class BridgeDecoder extends ByteToMessageDecoder {

    static final String NAME = "chronus-bridge";

    /** A packet larger than this is not a packet: Minecraft's own limit is 2 MiB. */
    private static final int MAX_FRAME = 4 * 1024 * 1024;

    private boolean hello;
    /** The bridge's link version, from its HELLO; 0 before it. */
    private int version;

    /** The bridge's link version (see {@link BridgeLink#VERSION}); 0 until its HELLO is read. */
    int version() {
        return version;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        while (in.isReadable()) {
            int start = in.readerIndex();
            int length = readVarInt(in);
            if (length < 0) {
                in.readerIndex(start); // wait for the rest of the length
                return;
            }
            // Checked before waiting for the data: a frame announced as huge is refused at once,
            // not buffered up to its size.
            if (length < 1 || length > MAX_FRAME) {
                throw new CorruptedFrameException("bridge frame of " + length + " bytes");
            }
            if (in.readableBytes() < length) {
                in.readerIndex(start); // wait for the rest of the frame
                return;
            }
            int type = in.readUnsignedByte();
            int size = length - 1;
            if (!hello) {
                if (type != BridgeLink.HELLO || size != 1) {
                    throw new NoBridgeException();
                }
                int linkVersion = in.readUnsignedByte();
                if (linkVersion < BridgeLink.OLDEST_VERSION || linkVersion > BridgeLink.VERSION) {
                    throw new CorruptedFrameException("ChronusBridge link version " + linkVersion + ", this Chronus speaks "
                            + BridgeLink.OLDEST_VERSION + " to " + BridgeLink.VERSION + ": update the one that is older");
                }
                version = linkVersion;
                hello = true;
                continue;
            }
            switch (type) {
                case BridgeLink.PACKET -> out.add(in.readRetainedSlice(size));
                case BridgeLink.CONSUMED -> {
                    if (size != Long.BYTES) {
                        throw new CorruptedFrameException("CONSUMED frame of " + size + " bytes");
                    }
                    out.add(new BridgeLink.Consumed(in.readLong()));
                }
                case BridgeLink.COMMAND -> out.add(new BridgeLink.Command(in.readCharSequence(size, StandardCharsets.UTF_8).toString()));
                case BridgeLink.FORWARD -> out.add(new BridgeLink.Forward(in.readRetainedSlice(size)));
                default -> throw new CorruptedFrameException("unknown bridge frame type " + type);
            }
        }
    }

    /** A varint (7 bits per byte, low first), or -1 if it has not fully arrived. */
    private static int readVarInt(ByteBuf in) {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            if (!in.isReadable()) {
                return -1;
            }
            int b = in.readUnsignedByte();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                if (value < 0) {
                    throw new CorruptedFrameException("negative bridge frame length");
                }
                return value;
            }
        }
        throw new CorruptedFrameException("bridge frame length too long");
    }

    /** The server answered the greeting with something other than HELLO: it runs without the bridge. */
    static final class NoBridgeException extends CorruptedFrameException {
        NoBridgeException() {
            super("the server did not answer as ChronusBridge");
        }
    }
}
