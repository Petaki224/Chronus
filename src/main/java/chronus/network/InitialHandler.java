package chronus.network;

import chronus.auth.Authenticator;
import chronus.config.ChronusConfig;
import chronus.protocol.Handshake;
import chronus.protocol.LegacyStrings;
import chronus.protocol.PacketIds;
import chronus.protocol.ProtocolVersion;
import chronus.protocol.ServerListPing;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * First handler of every client connection. It looks at the first packet only and decides:
 *
 * <ul>
 *   <li><b>Server list ping</b>: Chronus answers it itself, in the format of the client's version.</li>
 *   <li><b>1.2.5 handshake</b>: the join continues in {@link LoginHandler}.</li>
 *   <li><b>Handshake of a newer client (1.3 - 1.6.4)</b>: the join continues in
 *       {@link EncryptedLoginHandler}; the player is translated to 1.2.5 later on.</li>
 *   <li><b>Anything else</b>: not a legacy Minecraft client, the connection is closed.</li>
 * </ul>
 */
final class InitialHandler extends ByteToMessageDecoder {

    static final String NAME = "chronus-initial";
    static final String TIMEOUT_NAME = "chronus-initial-timeout";

    private static final Logger LOG = Logger.getLogger(InitialHandler.class.getName());

    /** The first packet is small; more buffered data than this means the client is not Minecraft. */
    private static final int MAX_INITIAL_BYTES = 1024;

    /** Plugin channel of the extra ping data a 1.6 client sends after 0xFE 0x01. */
    private static final String PING_HOST_CHANNEL = "MC|PingHost";

    private final ChronusConfig config;
    private final Authenticator authenticator;
    private final OnlinePlayers players;

    InitialHandler(ChronusConfig config, Authenticator authenticator, OnlinePlayers players) {
        this.config = config;
        this.authenticator = authenticator;
        this.players = players;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        if (!in.isReadable()) {
            return;
        }
        if (in.readableBytes() > MAX_INITIAL_BYTES) {
            LOG.fine(() -> "Closing " + ClientAddress.of(ctx.channel()) + ": first packet too large");
            ctx.close();
            return;
        }

        int packetId = in.getUnsignedByte(in.readerIndex());
        switch (packetId) {
            case PacketIds.SERVER_LIST_PING -> answerPing(ctx, in);
            case PacketIds.HANDSHAKE -> handleHandshake(ctx, in);
            default -> {
                LOG.fine(() -> "Closing " + ClientAddress.of(ctx.channel()) + ": unknown first packet 0x" + Integer.toHexString(packetId));
                in.skipBytes(in.readableBytes());
                ctx.close();
            }
        }
    }

    /**
     * Server list ping. What follows the 0xFE tells the client generation:
     *
     * <pre>
     *   1.2.5 - 1.3:  0xFE
     *   1.4 - 1.5:    0xFE 0x01
     *   1.6:          0xFE 0x01 0xFA string "MC|PingHost" short length (byte protocol, string host, int port)
     * </pre>
     *
     * Each sends its ping in one go, so what has arrived together is the whole ping.
     */
    private void answerPing(ChannelHandlerContext ctx, ByteBuf in) {
        int start = in.readerIndex();
        int online = players.count();
        String answer;
        if (in.readableBytes() == 1 || in.getUnsignedByte(start + 1) != 1) {
            answer = ServerListPing.legacy(config.motd(), online, config.maxPlayers());
        } else if (in.readableBytes() > 2 && in.getUnsignedByte(start + 2) == 0xFA) {
            in.skipBytes(3);
            String channel = LegacyStrings.tryRead(in, 32);
            if (channel == null || in.readableBytes() < Short.BYTES || in.readableBytes() < Short.BYTES + in.getShort(in.readerIndex())) {
                in.readerIndex(start); // the 1.6 ping data is not complete yet
                return;
            }
            in.skipBytes(Short.BYTES);
            int protocol = PING_HOST_CHANNEL.equals(channel) ? in.readUnsignedByte() : -1;
            answer = modernAnswer(ProtocolVersion.byProtocol(protocol), online);
        } else {
            // 1.4 / 1.5: the ping does not say which version asks; see ServerListPing.CLIENT_PROTOCOL
            answer = ServerListPing.modern(ServerListPing.CLIENT_PROTOCOL, ProtocolVersion.SUPPORTED_RANGE,
                    config.motd(), online, config.maxPlayers());
        }
        in.skipBytes(in.readableBytes());
        LOG.fine(() -> "Answering server list ping from " + ClientAddress.of(ctx.channel()));
        ServerListPing.send(ctx.channel(), answer);
    }

    /**
     * A supported version gets its own protocol number back (shown as compatible); the
     * version text is then only shown for other versions, so it names the supported range.
     */
    private String modernAnswer(ProtocolVersion version, int online) {
        int protocol = version != null ? version.protocol() : ProtocolVersion.V1_6_4.protocol();
        return ServerListPing.modern(String.valueOf(protocol), ProtocolVersion.SUPPORTED_RANGE, config.motd(), online, config.maxPlayers());
    }

    /**
     * Handles packet {@link PacketIds#HANDSHAKE}. Its layout tells the client generation apart:
     *
     * <pre>
     *   1.2.5:  0x02 | string "username;host:port"         (string = 2-byte length + UTF-16 chars)
     *   1.3+:   0x02 | byte protocol | string username | string host | int port
     * </pre>
     *
     * The byte after the id is therefore the high byte of a string length (always 0 for a
     * handshake of at most 255 chars) in 1.2.5, and the protocol number (39 or higher) in 1.3+.
     */
    private void handleHandshake(ChannelHandlerContext ctx, ByteBuf in) {
        if (in.readableBytes() < 2) {
            return; // wait for the byte after the packet id
        }

        int start = in.readerIndex();
        if (in.getUnsignedByte(start + 1) != 0) {
            // Newer client: the encrypted login reads the handshake itself. Adding it before
            // removing this handler makes the buffered bytes flow on to it.
            ctx.pipeline().addAfter(NAME, EncryptedLoginHandler.NAME, new EncryptedLoginHandler(config, authenticator, players));
            ctx.pipeline().remove(this);
            return;
        }

        in.skipBytes(1); // packet id
        String raw = LegacyStrings.tryRead(in, Handshake.MAX_LENGTH);
        if (raw == null) {
            in.readerIndex(start); // incomplete: start over when more bytes arrive
            return;
        }
        Handshake handshake = Handshake.parse(raw);

        // Keep the handshake exactly as the client sent it: the backend gets it unchanged.
        ByteBuf handshakeBytes = in.retainedSlice(start, in.readerIndex() - start);

        LoginHandler login = new LoginHandler(config, authenticator, players, handshake, handshakeBytes);
        ctx.pipeline().addAfter(NAME, LoginHandler.NAME, login);
        ctx.pipeline().remove(this);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.log(Level.FINE, "Error on " + ClientAddress.of(ctx.channel()) + " before hand-over", cause);
        ctx.close();
    }
}
