package chronus.network;

import chronus.protocol.LegacyStrings;
import chronus.protocol.PacketIds;
import chronus.protocol.ProtocolVersion;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Logs an already authenticated player in to a backend, as a client of the backend's version
 * would. It sits right after the framing (so it sees whole packets) and removes itself when done.
 *
 * <pre>
 *   1.2.5 server:  -> handshake          <- 0x02 server id    -> login request         done
 *   1.3+ server:   -> handshake          <- 0xFD id, key, token
 *                  -> 0xFC secret, token (RSA)                <- 0xFC     from here on AES
 *                  -> the client's own login packets (settings, channels, FML's login)
 *                  -> 0xCD "ready to spawn"                                            done
 * </pre>
 *
 * The client itself has done all this with Chronus already, so a 1.3+ connection is encrypted
 * twice over: client to Chronus, and Chronus to the server, each with its own key. Backends run
 * in offline mode (server id "-"): Chronus checked the player with Mojang.
 *
 * <p>Anything else the server sends (a kick, a Forge server's mod list check) flows on to the
 * {@link ServerConnection}. On the first join, the client is pointed at this server once the
 * login is sent, so its answers during the join (a Forge client's mod list) reach it.
 */
final class BackendHandshakeHandler extends ChannelInboundHandlerAdapter {

    static final String NAME = "chronus-backend-login";

    private static final Logger LOG = Logger.getLogger(BackendHandshakeHandler.class.getName());

    private static final int MAX_SERVER_ID_LENGTH = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PlayerSession session;
    private final ServerConnection connection;
    private final ProtocolVersion version;

    BackendHandshakeHandler(PlayerSession session, ServerConnection connection) {
        this.session = session;
        this.connection = connection;
        this.version = connection.version();
    }

    /** Sends the handshake; called once the connection is up. */
    void start() {
        if (version == ProtocolVersion.V1_2_5) {
            connection.send(session.join().legacyHandshake());
        } else {
            connection.send(session.join().handshake(session.client().alloc(), version, session.serverName()));
        }
        connection.flush();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws GeneralSecurityException {
        if (!(msg instanceof ByteBuf packet)) {
            ctx.fireChannelRead(msg);
            return;
        }
        int id = packet.getUnsignedByte(packet.readerIndex());
        if (version == ProtocolVersion.V1_2_5 && id == PacketIds.HANDSHAKE) {
            String serverId;
            try {
                serverId = LegacyStrings.tryRead(packet.skipBytes(1), MAX_SERVER_ID_LENGTH);
            } finally {
                packet.release(); // also when the server sent something that cannot be read
            }
            warnIfOnline(serverId);
            connection.send(session.join().legacyLogin());
            done(ctx);
        } else if (version != ProtocolVersion.V1_2_5 && id == 0xFD) {
            try {
                encryptionRequest(packet.skipBytes(1));
            } finally {
                packet.release();
            }
        } else if (version != ProtocolVersion.V1_2_5 && id == 0xFC) {
            packet.release();
            loginRest(ctx);
        } else {
            ctx.fireChannelRead(packet); // a kick, or a plugin message before the login
        }
    }

    /** 0xFD: string server id, short-prefixed public key (X.509), short-prefixed verify token. */
    private void encryptionRequest(ByteBuf in) throws GeneralSecurityException {
        String serverId = LegacyStrings.tryRead(in, MAX_SERVER_ID_LENGTH);
        warnIfOnline(serverId);
        byte[] key = new byte[in.readShort()];
        in.readBytes(key);
        byte[] token = new byte[in.readShort()];
        in.readBytes(token);

        PublicKey publicKey = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(key));
        byte[] secret = new byte[16];
        RANDOM.nextBytes(secret);
        connection.secret(new SecretKeySpec(secret, "AES"));
        byte[] encryptedSecret = rsa(publicKey, secret);
        byte[] encryptedToken = rsa(publicKey, token);
        ByteBuf response = session.client().alloc().buffer();
        response.writeByte(0xFC);
        response.writeShort(encryptedSecret.length).writeBytes(encryptedSecret);
        response.writeShort(encryptedToken.length).writeBytes(encryptedToken);
        connection.send(response);
        connection.flush();
    }

    /** After the server's 0xFC: encrypt, then the client's own login packets and 0xCD. */
    private void loginRest(ChannelHandlerContext ctx) throws GeneralSecurityException {
        SecretKey secret = connection.secret();
        Encryption.enable(ctx.channel(), secret);
        if (version == session.version()) {
            session.join().loginPackets().forEach(connection::send);
        }
        ByteBuf ready = session.client().alloc().buffer(2);
        ready.writeByte(0xCD);
        ready.writeByte(0);
        connection.send(ready);
        done(ctx);
    }

    private void done(ChannelHandlerContext ctx) {
        connection.flush();
        ctx.pipeline().remove(this);
        if (!session.inWorld()) {
            connection.attachClient();
        }
    }

    private void warnIfOnline(String serverId) {
        if (!"-".equals(serverId)) {
            // An online-mode backend would ask Mojang about a join that never happened.
            LOG.warning("Server " + connection.server() + " is in online mode; set online-mode=false, Chronus authenticates players");
        }
    }

    private static byte[] rsa(PublicKey key, byte[] data) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        return cipher.doFinal(data);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.log(Level.FINE, "Error during the login at " + connection.server(), cause);
        ctx.fireExceptionCaught(cause);
    }
}
