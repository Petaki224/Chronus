package chronus.network;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.haproxy.HAProxyCommand;
import io.netty.handler.codec.haproxy.HAProxyMessage;

import java.net.InetSocketAddress;
import java.util.logging.Logger;

/**
 * Takes the player's address from the PROXY protocol header a sorter (HAProxy) puts in front
 * of every connection, when {@code proxy-protocol} is on.
 *
 * <p>Netty's {@code HAProxyMessageDecoder} sits before this handler: it reads the header (v1
 * or v2), passes it on as one {@link HAProxyMessage} and then removes itself, so everything
 * after it reaches the {@link InitialHandler} as normal. A connection without a valid header
 * makes the decoder fail and is closed: with this setting on, only the sorter may connect.
 */
final class ProxyProtocolHandler extends SimpleChannelInboundHandler<HAProxyMessage> {

    static final String DECODER_NAME = "chronus-proxy-protocol-decoder";
    static final String NAME = "chronus-proxy-protocol";

    private static final Logger LOG = Logger.getLogger(ProxyProtocolHandler.class.getName());

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, HAProxyMessage header) {
        // LOCAL: a connection the sorter makes itself (a health check); it names no player.
        if (header.command() == HAProxyCommand.PROXY && header.sourceAddress() != null) {
            ctx.channel().attr(ClientAddress.KEY).set(
                    new InetSocketAddress(header.sourceAddress(), header.sourcePort()));
        }
        ctx.pipeline().remove(this);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.fine(() -> "Closing " + ctx.channel().remoteAddress() + ": no valid PROXY protocol header ("
                + cause.getMessage() + ")");
        ctx.close();
    }
}
