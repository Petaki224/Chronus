package chronus.network;

import chronus.auth.Authenticator;
import chronus.config.ChronusConfig;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.haproxy.HAProxyMessageDecoder;
import io.netty.handler.timeout.ReadTimeoutHandler;

import java.net.InetSocketAddress;
import java.util.logging.Logger;

/**
 * The listening side of Chronus: accepts client connections and gives each one an
 * {@link InitialHandler}, which decides what happens with the connection.
 */
public final class ChronusServer {

    private static final Logger LOG = Logger.getLogger(ChronusServer.class.getName());

    /** A client that sends nothing for this long during its first packet is dropped. */
    static final int INITIAL_TIMEOUT_SECONDS = 30;

    private final ChronusConfig config;
    private final Authenticator authenticator;
    private final OnlinePlayers players = new OnlinePlayers();
    private final EventLoopGroup acceptorGroup = new NioEventLoopGroup(1);
    private final EventLoopGroup workerGroup = new NioEventLoopGroup();
    private volatile Channel serverChannel;

    public ChronusServer(ChronusConfig config) {
        this.config = config;
        this.authenticator = Authenticator.forMode(config.onlineMode());
    }

    /** Binds the listening port and blocks until {@link #stop()} is called. */
    public void start() throws InterruptedException {
        try {
            ServerBootstrap bootstrap = new ServerBootstrap()
                    .group(acceptorGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel client) {
                            if (config.proxyProtocol()) {
                                // Behind a sorter: the PROXY header comes first; both remove themselves after it.
                                client.pipeline()
                                        .addLast(ProxyProtocolHandler.DECODER_NAME, new HAProxyMessageDecoder())
                                        .addLast(ProxyProtocolHandler.NAME, new ProxyProtocolHandler());
                            }
                            // Both handlers are removed once the connection is handed to a backend.
                            client.pipeline()
                                    .addLast(InitialHandler.TIMEOUT_NAME, new ReadTimeoutHandler(INITIAL_TIMEOUT_SECONDS))
                                    .addLast(InitialHandler.NAME, new InitialHandler(config, authenticator, players));
                        }
                    });

            InetSocketAddress bind = config.bindAddress();
            serverChannel = bootstrap.bind(bind.getHostString(), bind.getPort()).sync().channel();
            LOG.info("Listening on " + ChronusConfig.format(bind)
                    + (config.proxyProtocol() ? " (expecting the PROXY protocol from a sorter)" : ""));
            BackendProbe.probeAll(workerGroup, config.servers().values());

            serverChannel.closeFuture().sync();
        } finally {
            shutdownEventLoops();
        }
    }

    /** Stops accepting connections and shuts the event loops down. Safe to call more than once. */
    public void stop() {
        Channel channel = serverChannel;
        if (channel != null && channel.isOpen()) {
            LOG.info("Stopping Chronus");
            channel.close().syncUninterruptibly();
        }
        shutdownEventLoops();
    }

    private void shutdownEventLoops() {
        acceptorGroup.shutdownGracefully();
        workerGroup.shutdownGracefully();
    }
}
