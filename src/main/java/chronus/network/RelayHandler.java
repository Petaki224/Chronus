package chronus.network;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Copies everything that arrives on one connection to another connection, unchanged.
 * It forwards whatever the handler before it passes on: raw bytes, or whole packets when a
 * {@link PacketFramer} sits in front of it.
 *
 * <p>Messages are written as they come in and flushed once per read, so a read that holds
 * many packets is sent in one go. Auto-read is off on both connections: the next read is
 * only requested after that flush has completed. A slow side therefore slows the other side
 * down instead of filling up memory (back-pressure).
 */
final class RelayHandler extends ChannelInboundHandlerAdapter {

    static final String NAME = "chronus-relay";

    private static final Logger LOG = Logger.getLogger(RelayHandler.class.getName());

    private final Channel target;

    /** @param target the connection that receives what this handler's connection reads */
    RelayHandler(Channel target) {
        this.target = target;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        target.write(msg).addListener((ChannelFutureListener) future -> {
            if (!future.isSuccess()) {
                if (!(future.cause() instanceof java.io.IOException)) {
                    LOG.log(Level.WARNING, "Could not pass a message on to " + ClientAddress.of(target), future.cause());
                }
                future.channel().close();
            }
        });
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        target.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener((ChannelFutureListener) future -> {
            if (future.isSuccess()) {
                ctx.channel().read(); // flushed: ready for the next read
            } else {
                future.channel().close();
            }
        });
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        closeOnFlush(target); // one side closed: close the other once its data is out
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.log(cause instanceof java.io.IOException ? Level.FINE : Level.WARNING,
                "Relay error on " + ClientAddress.of(ctx.channel()), cause);
        closeOnFlush(ctx.channel());
    }

    static void closeOnFlush(Channel channel) {
        if (channel.isActive()) {
            channel.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(ChannelFutureListener.CLOSE);
        }
    }
}
