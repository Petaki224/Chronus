package chronus.network;

import chronus.auth.Authenticator;
import chronus.config.ChronusConfig;
import chronus.protocol.Disconnect;
import chronus.protocol.Handshake;
import chronus.protocol.LoginRequest;
import chronus.protocol.PacketIds;
import chronus.protocol.ProtocolVersion;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;

import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Authenticates a 1.2.5 player before they reach any backend. This is where Chronus,
 * not the backend, plays the "online-mode server":
 *
 * <pre>
 *   client                     Chronus                          Mojang
 *     | -- handshake --------->  |                                  |
 *     | <-- handshake reply ---  |  (fresh server id)               |
 *     | ---------------- joinserver.jsp (name, session, id) ------> |
 *     | -- login request ----->  |                                  |
 *     |                          | -- hasJoined (name, id) -------> |
 *     |                          | <--------- profile / nothing --- |
 *     |   verified: connect to the default server  /  not: kick    |
 * </pre>
 *
 * Backends therefore run in offline mode and trust Chronus. They must not be reachable
 * any other way, or anyone could join them with any name.
 */
final class LoginHandler extends ByteToMessageDecoder {

    static final String NAME = "chronus-login";

    private static final Logger LOG = Logger.getLogger(LoginHandler.class.getName());

    /** Protocol number of Minecraft 1.2.4 - 1.2.5. */
    private static final int PROTOCOL_1_2_5 = ProtocolVersion.V1_2_5.protocol();

    private final ChronusConfig config;
    private final Services services;
    private final Authenticator authenticator;
    private final OnlinePlayers players;
    private final ConnectionLimits limits;
    private final Handshake handshake;
    private final String serverId;
    private final String description;

    /** The client's original handshake; released when this handler goes (the servers get one with the server name). */
    private ByteBuf handshakeBytes;

    /** Set once the login request has arrived; after that this handler only waits for Mojang. */
    private boolean loginReceived;

    LoginHandler(ChronusConfig config, Services services, Authenticator authenticator, OnlinePlayers players,
                 ConnectionLimits limits, Handshake handshake, ByteBuf handshakeBytes) {
        this.config = config;
        this.services = services;
        this.authenticator = authenticator;
        this.players = players;
        this.limits = limits;
        this.handshake = handshake;
        this.handshakeBytes = handshakeBytes;
        this.serverId = authenticator.newServerId();
        this.description = LogText.clean(handshake.username()) + " (1.2.5)";
    }

    /** Step 1: answer the handshake with our server id. */
    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        Channel client = ctx.channel();
        LOG.info(description + " joining from " + ClientAddress.of(client));
        client.closeFuture().addListener(future -> LOG.info(description + " disconnected"));

        ByteBuf reply = client.alloc().buffer();
        Handshake.writeReply(reply, serverId);
        client.writeAndFlush(reply);
    }

    /** Step 2: wait for the login request, then ask Mojang. */
    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        if (loginReceived || !in.isReadable()) {
            in.skipBytes(in.readableBytes()); // nothing is expected while Mojang is being asked
            return;
        }

        int packetId = in.getUnsignedByte(in.readerIndex());
        if (packetId == PacketIds.DISCONNECT) {
            // The client gave up, usually because its own call to Mojang failed ("Bad login").
            LOG.info(description + " left during authentication");
            ctx.close();
            return;
        }
        if (packetId != PacketIds.LOGIN) {
            LOG.fine(() -> description + " sent packet 0x" + Integer.toHexString(packetId) + " instead of a login request");
            ctx.close();
            return;
        }

        int start = in.readerIndex();
        LoginRequest request = LoginRequest.tryRead(in);
        if (request == null) {
            return; // wait for the rest of the packet
        }
        // A copy: a slice would keep the whole receive buffer alive for as long as the player is online.
        ByteBuf loginBytes = in.copy(start, in.readerIndex() - start);
        loginReceived = true;

        if (!checkRequest(ctx.channel(), request)) {
            loginBytes.release();
            return;
        }
        Channel client = ctx.channel();
        boolean counted = authenticator.asksMojang();
        if (counted && !limits.startCheck(client)) {
            loginBytes.release();
            limits.warn("Refused " + description + ": too many Mojang checks at once (mojang.max-requests"
                    + " or mojang.max-requests-per-ip)");
            Disconnect.send(client, "Too many players are logging in. Try again in a minute.");
            return;
        }

        // Stop reading from the client until it has been handed to a backend.
        client.config().setAutoRead(false);
        authenticator.verify(handshake.username(), serverId).whenComplete((verified, error) ->
                client.eventLoop().execute(() -> {
                    if (counted) {
                        limits.endCheck(client);
                    }
                    finish(ctx, verified, error, loginBytes);
                }));
    }

    /**
     * The login request must match the handshake and come from a 1.2.5 client. (Older clients,
     * 1.2.3 and before, use the same handshake but a lower protocol number.)
     */
    private boolean checkRequest(Channel client, LoginRequest request) {
        if (request.protocolVersion() != PROTOCOL_1_2_5) {
            LOG.info(description + " sent protocol " + request.protocolVersion() + ", which is not supported");
            Disconnect.send(client, "Minecraft with protocol " + request.protocolVersion() + " is not supported. Use "
                    + ProtocolVersion.SUPPORTED_RANGE + ".");
            return false;
        }
        if (!request.username().equals(handshake.username())) {
            LOG.warning(description + " logged in as '" + LogText.clean(request.username()) + "', which differs from the handshake");
            Disconnect.send(client, "Invalid username.");
            return false;
        }
        return true;
    }

    /** Step 3: act on Mojang's answer (the player's UUID, or null: not verified). Runs on the client's event loop. */
    private void finish(ChannelHandlerContext ctx, UUID verified, Throwable error, ByteBuf loginBytes) {
        Channel client = ctx.channel();
        if (!client.isActive()) {
            loginBytes.release();
            return;
        }
        if (error != null) {
            loginBytes.release();
            LOG.log(Level.WARNING, "Could not reach Mojang to verify " + description, error);
            Disconnect.send(client, "Authentication servers are down. Try again later.");
            return;
        }
        if (verified == null) {
            loginBytes.release();
            LOG.info(description + " failed authentication");
            Disconnect.send(client, "Failed to verify username!");
            return;
        }

        LOG.info(description + " authenticated");
        String serverName = services.names().resolve(verified, handshake.username(), authenticator.asksMojang());
        // The servers get the join as the client sent it, with the server name in it.
        ByteBuf handshakeToReplay = JoinData.legacyHandshake(client.alloc(), serverName, handshake.host(), handshake.port());
        ByteBuf loginToReplay = JoinData.renamedLogin(client.alloc(), loginBytes, serverName);
        loginBytes.release();
        client.pipeline().remove(InitialHandler.TIMEOUT_NAME);
        client.pipeline().remove(this); // releases the client's own handshake
        players.add(client);
        JoinData join = new JoinData(handshake.host(), handshake.port(), handshakeToReplay, loginToReplay, List.of());
        PlayerSession.start(config, services, client, handshake.username(), serverName, verified, ProtocolVersion.V1_2_5, join);
    }

    @Override
    protected void handlerRemoved0(ChannelHandlerContext ctx) {
        if (handshakeBytes != null) {
            handshakeBytes.release();
            handshakeBytes = null;
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.log(Level.FINE, "Error during login of " + description, cause);
        ctx.close();
    }
}
