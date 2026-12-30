package chronus.network;

import chronus.auth.Authenticator;
import chronus.config.AdvancedSettings;
import chronus.config.ChronusConfig;
import chronus.protocol.Disconnect;
import chronus.protocol.LegacyStrings;
import chronus.protocol.PacketIds;
import chronus.protocol.ProtocolVersion;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Logs in a 1.3 - 1.6.4 player. These versions encrypt the connection, so Chronus must be
 * the end point of the login: it cannot pass it on to the 1.2.5 hub.
 *
 * <pre>
 *   client                                   Chronus                        Mojang
 *     | -- 0x02 handshake (protocol, name) --> |                               |
 *     | <-- 0xFD server id, public key, token  |                               |
 *     | ------------ joinserver.jsp (name, session, hash) ------------------> |
 *     | -- 0xFC secret + token (RSA) --------> |                               |
 *     | <-- 0xFC (empty) ---------------------- |   from here on: AES          |
 *     | -- 0xCD "ready to spawn" ------------> |                               |
 *     |                                         | -- checkserver.jsp (name, hash) -> |
 *     |                                         | <---------------- YES / NO ------ |
 *     |       verified: log in to the hub as a 1.2.5 player and translate      |
 * </pre>
 *
 * The hash both sides send to Mojang is SHA-1 over the server id, the shared secret and
 * the public key, written as a signed hex number. In offline mode the server id is "-":
 * the client skips Mojang, but the connection is still encrypted.
 */
final class EncryptedLoginHandler extends ByteToMessageDecoder {

    static final String NAME = "chronus-encrypted-login";

    private static final Logger LOG = Logger.getLogger(EncryptedLoginHandler.class.getName());

    /** Longest name read from the handshake; the name rules (chronus_advanced.toml) decide what is allowed. */
    private static final int MAX_NAME_LENGTH = 255;
    private static final int MAX_HOST_LENGTH = 255;
    private static final int MAX_ARRAY_LENGTH = 512;

    /** The server's RSA key pair; made once, like a vanilla server does at start-up. */
    private static final class Keys {
        static final KeyPair PAIR = generate();

        private static KeyPair generate() {
            try {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(1024);
                return generator.generateKeyPair();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("RSA is not available", e);
            }
        }
    }

    /** Where the login is. DONE: nothing more is read (Mojang is being asked, or the player was kicked). */
    private enum State { HANDSHAKE, ENCRYPTION_RESPONSE, CLIENT_STATUS, DONE }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final ChronusConfig config;
    private final Services services;
    private final Authenticator authenticator;
    private final OnlinePlayers players;
    private final ConnectionLimits limits;
    /** Bytes kept in {@link #loginPackets} so far. */
    private int loginBytes;
    private final String serverId;
    private final byte[] verifyToken = new byte[4];

    private State state = State.HANDSHAKE;
    private ProtocolVersion version;
    private String username;
    /** The name the servers know the player by (see {@code PlayerNames}); set once verified. */
    private String serverName;
    private String host;
    private int port;
    private SecretKey secret;
    private String description;
    /** The client's packets between the encryption and 0xCD (see {@link #clientStatus}). */
    private final List<ByteBuf> loginPackets = new ArrayList<>();

    EncryptedLoginHandler(ChronusConfig config, Services services, Authenticator authenticator, OnlinePlayers players,
                          ConnectionLimits limits) {
        this.limits = limits;
        this.config = config;
        this.services = services;
        this.authenticator = authenticator;
        this.players = players;
        this.serverId = authenticator.newServerId();
        RANDOM.nextBytes(verifyToken);
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
        if (!in.isReadable()) {
            return;
        }
        if (state == State.DONE) {
            in.skipBytes(in.readableBytes());
            return;
        }
        int start = in.readerIndex();
        int id = in.readUnsignedByte();
        if (id == PacketIds.DISCONNECT) {
            LOG.info((description != null ? description : ClientAddress.of(ctx.channel())) + " left during login");
            in.skipBytes(in.readableBytes());
            ctx.close();
            return;
        }
        boolean complete = switch (state) {
            case HANDSHAKE -> id == PacketIds.HANDSHAKE ? handshake(ctx, in) : unexpected(ctx, id);
            case ENCRYPTION_RESPONSE -> id == 0xFC ? encryptionResponse(ctx, in) : unexpected(ctx, id);
            case CLIENT_STATUS -> clientStatus(ctx, in, id);
            case DONE -> true;
        };
        if (!complete) {
            in.readerIndex(start); // wait for the rest of the packet
        }
    }

    /** 0x02: byte protocol, string name, string host, int port. Answered with 0xFD. */
    private boolean handshake(ChannelHandlerContext ctx, ByteBuf in) {
        if (!in.isReadable()) {
            return false;
        }
        int protocol = in.readUnsignedByte();
        String name = LegacyStrings.tryRead(in, MAX_NAME_LENGTH);
        String hostName = name == null ? null : LegacyStrings.tryRead(in, MAX_HOST_LENGTH);
        if (hostName == null || in.readableBytes() < Integer.BYTES) {
            return false;
        }
        username = name;
        host = hostName;
        port = in.readInt();

        version = ProtocolVersion.byProtocol(protocol);
        Channel client = ctx.channel();
        String logName = LogText.clean(name);
        String problem = config.advanced().usernames().problem(name);
        if (problem != null) {
            LOG.info("Refused the name '" + logName + "' from " + ClientAddress.of(client) + ": " + problem
                    + " (usernames in " + AdvancedSettings.FILE + ")");
            Disconnect.send(client, "Invalid username.");
            state = State.DONE;
            return true;
        }
        if (version == null) {
            LOG.info(logName + " (protocol " + protocol + ") from " + ClientAddress.of(client) + ": version not supported");
            Disconnect.send(client, "Minecraft with protocol " + protocol + " is not supported. Use "
                    + ProtocolVersion.SUPPORTED_RANGE + ".");
            state = State.DONE;
            return true;
        }
        description = logName + " (" + version.displayName() + ")";
        LOG.info(description + " joining from " + ClientAddress.of(client));
        client.closeFuture().addListener(future -> LOG.info(description + " disconnected"));

        // 0xFD: server id, public key (X.509), verify token.
        byte[] publicKey = Keys.PAIR.getPublic().getEncoded();
        ByteBuf request = client.alloc().buffer();
        request.writeByte(0xFD);
        LegacyStrings.write(request, serverId);
        request.writeShort(publicKey.length);
        request.writeBytes(publicKey);
        request.writeShort(verifyToken.length);
        request.writeBytes(verifyToken);
        client.writeAndFlush(request);
        state = State.ENCRYPTION_RESPONSE;
        return true;
    }

    /** 0xFC: shared secret and verify token, both RSA-encrypted with our public key. */
    private boolean encryptionResponse(ChannelHandlerContext ctx, ByteBuf in) throws GeneralSecurityException {
        byte[] encryptedSecret = readArray(in);
        byte[] encryptedToken = encryptedSecret == null ? null : readArray(in);
        if (encryptedToken == null) {
            return false;
        }
        Channel client = ctx.channel();
        Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsa.init(Cipher.DECRYPT_MODE, Keys.PAIR.getPrivate());
        byte[] token;
        byte[] secretBytes;
        try {
            token = rsa.doFinal(encryptedToken);
            rsa.init(Cipher.DECRYPT_MODE, Keys.PAIR.getPrivate());
            secretBytes = rsa.doFinal(encryptedSecret);
        } catch (GeneralSecurityException e) {
            LOG.info(description + " sent an encryption response that cannot be decrypted");
            Disconnect.send(client, "Invalid encryption response.");
            state = State.DONE;
            return true;
        }
        if (!Arrays.equals(token, verifyToken) || secretBytes.length != 16) {
            LOG.info(description + " sent a wrong verify token");
            Disconnect.send(client, "Invalid encryption response.");
            state = State.DONE;
            return true;
        }
        secret = new SecretKeySpec(secretBytes, "AES");

        // Answer with an empty 0xFC, still in plain text; everything after it is encrypted.
        ByteBuf reply = client.alloc().buffer(5);
        reply.writeByte(0xFC);
        reply.writeShort(0);
        reply.writeShort(0);
        client.writeAndFlush(reply);
        Encryption.enable(client, secret);
        state = State.CLIENT_STATUS;
        return true;
    }

    /**
     * Waits for 0xCD with 0 ("ready to spawn"), the client's signal that the login is done
     * on its side. What may come before it is kept, to be sent to every server of the client's
     * version (see {@link JoinData}): client settings (0xCC), plugin messages (0xFA: channel
     * registrations) and, from a Forge client (FML, 1.3 - 1.6.4), a login packet of its own with
     * FML's marker, which tells a Forge server that the client has FML.
     */
    private boolean clientStatus(ChannelHandlerContext ctx, ByteBuf in, int id) {
        int start = in.readerIndex() - 1;
        if (id == 0xCC) {
            // locale string, view distance, chat flags, difficulty, and from 1.4 on "show cape"
            if (LegacyStrings.tryRead(in, 16) == null) {
                return false;
            }
            int rest = version.protocol() >= ProtocolVersion.V1_4_2.protocol() ? 4 : 3;
            if (in.readableBytes() < rest) {
                return false;
            }
            in.skipBytes(rest);
            return keep(ctx, in, start);
        }
        if (id == 0xFA) {
            // plugin message: string, short length, data
            if (LegacyStrings.tryRead(in, 20) == null || in.readableBytes() < Short.BYTES) {
                return false;
            }
            int length = in.readShort();
            if (length > 0) {
                if (in.readableBytes() < length) {
                    return false;
                }
                in.skipBytes(length);
            }
            return keep(ctx, in, start);
        }
        if (id == PacketIds.LOGIN) {
            // FML's login packet: int, string, 5 bytes (the 1.3+ login layout)
            if (in.readableBytes() < Integer.BYTES) {
                return false;
            }
            in.skipBytes(Integer.BYTES);
            if (LegacyStrings.tryRead(in, 32) == null || in.readableBytes() < 5) {
                return false;
            }
            in.skipBytes(5);
            return keep(ctx, in, start);
        }
        if (id != 0xCD) {
            return unexpected(ctx, id);
        }
        if (!in.isReadable()) {
            return false;
        }
        in.readByte();
        state = State.DONE;
        verify(ctx);
        return true;
    }

    /**
     * Keeps the whole packet from {@code start} to here (see {@link #clientStatus}), as a copy:
     * a slice would keep the whole receive buffer alive for as long as the player is online.
     * The player is not verified yet, so how much is kept is limited ({@code [login]} in
     * chronus_advanced.toml); past the limit the player is kicked.
     */
    private boolean keep(ChannelHandlerContext ctx, ByteBuf in, int start) {
        int length = in.readerIndex() - start;
        AdvancedSettings.Login limit = config.advanced().login();
        if (loginPackets.size() >= limit.maxPackets() || loginBytes + length > limit.maxBytes()) {
            LOG.info(description + " sent more than " + limit.maxPackets() + " packets or " + limit.maxBytes()
                    + " bytes during login (login.max-packets, login.max-bytes in " + AdvancedSettings.FILE + ")");
            Disconnect.send(ctx.channel(), "Too much data during login.");
            state = State.DONE;
            return true;
        }
        loginBytes += length;
        loginPackets.add(in.copy(start, length));
        return true;
    }

    /** Asks Mojang (in online mode) whether the player really joined with our hash. */
    private void verify(ChannelHandlerContext ctx) {
        Channel client = ctx.channel();
        client.config().setAutoRead(false);
        String hash;
        try {
            hash = loginHash();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-1 is not available", e);
        }
        boolean counted = authenticator.asksMojang();
        if (counted && !limits.startCheck(client)) {
            limits.warn("Refused " + description + ": too many Mojang checks at once (mojang.max-requests"
                    + " or mojang.max-requests-per-ip)");
            Disconnect.send(client, "Too many players are logging in. Try again in a minute.");
            return;
        }
        authenticator.verify(username, hash).whenComplete((verified, error) ->
                client.eventLoop().execute(() -> {
                    if (counted) {
                        limits.endCheck(client);
                    }
                    finish(ctx, verified, error);
                }));
    }

    private void finish(ChannelHandlerContext ctx, UUID verified, Throwable error) {
        Channel client = ctx.channel();
        if (!client.isActive()) {
            return;
        }
        if (error != null) {
            LOG.log(Level.WARNING, "Could not reach Mojang to verify " + description, error);
            Disconnect.send(client, "Authentication servers are down. Try again later.");
            return;
        }
        if (verified == null) {
            LOG.info(description + " failed authentication");
            Disconnect.send(client, "Failed to verify username!");
            return;
        }

        LOG.info(description + " authenticated");
        serverName = services.names().resolve(verified, username, authenticator.asksMojang());
        JoinData join = new JoinData(host, port, JoinData.legacyHandshake(client.alloc(), serverName, host, port), legacyLogin(client), loginPackets);
        loginPackets.clear(); // ownership moves to the JoinData (before removing this handler, which releases what it still holds)
        client.pipeline().remove(InitialHandler.TIMEOUT_NAME);
        client.pipeline().remove(this);
        players.add(client);
        PlayerSession.start(config, services, client, username, serverName, verified, version, join);
    }

    @Override
    protected void handlerRemoved0(ChannelHandlerContext ctx) {
        loginPackets.forEach(ByteBuf::release);
        loginPackets.clear();
    }

    /** The 1.2.5 login request for a 1.2.5 server (see {@code LoginRequest}), with the server name. */
    private ByteBuf legacyLogin(Channel client) {
        ByteBuf login = client.alloc().buffer();
        login.writeByte(PacketIds.LOGIN);
        login.writeInt(ProtocolVersion.SERVER.protocol());
        LegacyStrings.write(login, serverName);
        LegacyStrings.write(login, "");  // level type: filled in by the server
        login.writeInt(0);               // game mode
        login.writeInt(0);               // dimension
        login.writeByte(0);              // difficulty
        login.writeByte(0);              // world height
        login.writeByte(0);              // max players
        return login;
    }

    /** SHA-1 of server id + secret + public key, as Minecraft's signed hex ("-" sign for negative). */
    private String loginHash() throws GeneralSecurityException {
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(serverId.getBytes(StandardCharsets.ISO_8859_1));
        sha1.update(secret.getEncoded());
        sha1.update(Keys.PAIR.getPublic().getEncoded());
        return new BigInteger(sha1.digest()).toString(16);
    }

    /** A byte array with a short length; {@code null} if it has not fully arrived. */
    private static byte[] readArray(ByteBuf in) {
        if (in.readableBytes() < Short.BYTES) {
            return null;
        }
        int length = in.readShort();
        if (length < 0 || length > MAX_ARRAY_LENGTH) {
            throw new CorruptedFrameException("array length " + length);
        }
        if (in.readableBytes() < length) {
            return null;
        }
        byte[] data = new byte[length];
        in.readBytes(data);
        return data;
    }

    private boolean unexpected(ChannelHandlerContext ctx, int id) {
        LOG.fine(() -> description + " sent packet 0x" + Integer.toHexString(id) + " during login");
        state = State.DONE;
        ctx.close();
        return true;
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.log(Level.FINE, "Error during login of " + description, cause);
        ctx.close();
    }
}
