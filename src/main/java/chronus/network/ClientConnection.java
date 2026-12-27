package chronus.network;

import chronus.protocol.LegacyStrings;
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
 * <p><b>Unchanged bytes</b>, when that server has ChronusBridge: they go there as they come.
 * The bridge takes out Chronus's commands and the Forge handshake of a switch itself.
 *
 * <p><b>Whole packets</b> otherwise (the framer, and maybe translation, run before this):
 * <ul>
 *   <li>a chat line that is a Chronus command ({@code /server}, {@code /hub}): handled here;</li>
 *   <li>a Forge handshake message while a switch is under way: to the server being joined,
 *       which asked for it (its mod list check);</li>
 *   <li>anything else: to the attached server. With none (it was just lost), the packet is
 *       dropped: it belongs to a world that is gone.</li>
 * </ul>
 *
 * <p>Like {@link RelayHandler}, it flushes once per read and only reads on after the flush, so
 * a slow server slows the client down instead of filling memory.
 */
final class ClientConnection extends ChannelInboundHandlerAdapter {

    static final String NAME = "chronus-client";

    private static final Logger LOG = Logger.getLogger(ClientConnection.class.getName());

    /** Plugin channels of the Forge handshake (1.2.5 Forge: "Forge"; FML from 1.3 on: "FML"). */
    private static final String FORGE = "Forge";
    private static final String FML = "FML";

    private final PlayerSession session;

    ClientConnection(PlayerSession session) {
        this.session = session;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        ByteBuf data = (ByteBuf) msg;
        ServerConnection attached = session.attached();
        if (attached == null || attached.backend() == null || !attached.backend().isActive()) {
            data.release();
            return;
        }
        if (attached.rawClient() && ctx.pipeline().get(PacketFramer.NAME) == null) {
            attached.send(data);
            return;
        }
        int id = Packets.id(data);
        if (id == ServerPackets.CHAT && session.command(LegacyStrings.tryRead(data.duplicate().skipBytes(1), Short.MAX_VALUE))) {
            data.release();
            return;
        }
        ServerConnection pending = session.pending();
        if (pending != null && pending != attached && pending.backend() != null
                && id == ServerPackets.CUSTOM_PAYLOAD && isForgeHandshake(data)) {
            pending.send(data);
            return;
        }
        attached.send(data);
    }

    private static boolean isForgeHandshake(ByteBuf packet) {
        String channel = LegacyStrings.tryRead(packet.duplicate().skipBytes(1), Short.MAX_VALUE);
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
            ctx.channel().read();
            return;
        }
        // Read on once the server has taken the data; a failed flush closes that server,
        // which the session handles, and the client keeps reading for the next one.
        attached.backend().writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(future -> ctx.channel().read());
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        // A reset by the client is normal; anything else is a fault worth seeing.
        LOG.log(cause instanceof java.io.IOException ? Level.FINE : Level.WARNING,
                "Error on the client connection of " + session.username(), cause);
        ctx.close();
    }
}
