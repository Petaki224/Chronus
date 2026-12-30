package chronus.network;

import chronus.protocol.LegacyStrings;
import chronus.protocol.PacketIds;
import chronus.protocol.translation.Packets;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Last handler on the client connection: sends what the client sends to the server it is
 * attached to (see {@link ServerConnection#attachClient}).
 *
 * <p><b>Unchanged bytes</b>, when that server has ChronusBridge and the player is logged in
 * there: they go there as they come. The bridge takes out Chronus's commands and the Forge
 * handshake of a switch itself.
 *
 * <p><b>Whole packets</b> otherwise (the framer, and maybe translation, run before this):
 * <ul>
 *   <li>a chat line that is a Chronus command ({@code /server}, {@code /hub}): handled here;</li>
 *   <li>a login packet (handshake, encryption response): dropped. Chronus logged the client in
 *       itself; one sent again could log the player in to the server under another name;</li>
 *   <li>a plugin message on Chronus's own channel: dropped. Only Chronus talks to the server's
 *       plugins on it;</li>
 *   <li>a Forge handshake message while a switch is under way: to the server being joined,
 *       which asked for it (its mod list check);</li>
 *   <li>anything else: to the attached server. With none (it was just lost), the packet is
 *       dropped: it belongs to a world that is gone.</li>
 * </ul>
 *
 * <p>Like {@link RelayHandler}, it flushes once per read and only reads on after the flush, so
 * a slow server slows the client down instead of filling memory. It also waits while the
 * client's own connection has too much unsent data: replies to commands must not pile up for
 * a client that sends but does not read.
 */
final class ClientConnection extends ChannelInboundHandlerAdapter {

    static final String NAME = "chronus-client";

    private static final Logger LOG = Logger.getLogger(ClientConnection.class.getName());

    /** Plugin channels of the Forge handshake (1.2.5 Forge: "Forge"; FML from 1.3 on: "FML"). */
    private static final String FORGE = "Forge";
    private static final String FML = "FML";

    /** The encryption response (1.3+): only valid during the login, which Chronus did itself. */
    private static final int ENCRYPTION_RESPONSE = 0xFC;

    private final PlayerSession session;
    /** Whether reading waits for the client's connection to take its unsent data. */
    private boolean waitingForClient;

    ClientConnection(PlayerSession session) {
        this.session = session;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        ByteBuf data = (ByteBuf) msg;
        boolean passedOn = false;
        try {
            passedOn = route(ctx, data);
        } finally {
            if (!passedOn) {
                data.release();
            }
        }
    }

    /** Sends the data where it belongs; false if it is not passed on (the caller releases it). */
    private boolean route(ChannelHandlerContext ctx, ByteBuf data) {
        ServerConnection attached = session.attached();
        if (attached == null || attached.backend() == null || !attached.backend().isActive()) {
            return false;
        }
        if (attached.rawClient() && ctx.pipeline().get(PacketFramer.NAME) == null) {
            attached.send(data);
            return true;
        }
        int id = Packets.id(data);
        if (id == PacketIds.HANDSHAKE || id == ENCRYPTION_RESPONSE) {
            LOG.fine(() -> "Dropped a login packet 0x" + Integer.toHexString(id) + " from " + session.logName());
            return false;
        }
        if (id == ServerPackets.CHAT && session.command(LegacyStrings.tryRead(data.duplicate().skipBytes(1), Short.MAX_VALUE))) {
            return false;
        }
        if (id == ServerPackets.CUSTOM_PAYLOAD && PlayerSession.CHANNEL.equals(channel(data))) {
            LOG.fine(() -> "Dropped a " + PlayerSession.CHANNEL + " plugin message from " + session.logName());
            return false;
        }
        ServerConnection pending = session.pending();
        if (pending != null && pending != attached && pending.backend() != null
                && id == ServerPackets.CUSTOM_PAYLOAD && isForgeHandshake(data)) {
            pending.send(data);
            return true;
        }
        attached.send(data);
        return true;
    }

    private static String channel(ByteBuf packet) {
        return LegacyStrings.tryRead(packet.duplicate().skipBytes(1), Short.MAX_VALUE);
    }

    private static boolean isForgeHandshake(ByteBuf packet) {
        String channel = channel(packet);
        return FORGE.equals(channel) || FML.equals(channel);
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        ServerConnection pending = session.pending();
        if (pending != null && pending.backend() != null) {
            pending.flush();
        }
        ServerConnection attached = session.attached();
        if (attached == null || attached.backend() == null || !attached.backend().isActive()) {
            readOn(ctx);
            return;
        }
        // Read on once the server has taken the data; a failed flush closes that server,
        // which the session handles, and the client keeps reading for the next one.
        attached.backend().writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(future -> readOn(ctx));
    }

    /** Reads the next data from the client, or waits until its connection has taken what is unsent. */
    private void readOn(ChannelHandlerContext ctx) {
        if (ctx.channel().isWritable()) {
            ctx.channel().read();
        } else {
            waitingForClient = true; // see channelWritabilityChanged
        }
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        if (waitingForClient && ctx.channel().isWritable()) {
            waitingForClient = false;
            ctx.channel().read();
        }
        ctx.fireChannelWritabilityChanged();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        // A reset by the client is normal; anything else is a fault worth seeing.
        LOG.log(cause instanceof java.io.IOException ? Level.FINE : Level.WARNING,
                "Error on the client connection of " + session.logName(), cause);
        ctx.close();
    }
}
