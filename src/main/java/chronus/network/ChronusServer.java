package chronus.network;

import chronus.auth.Authenticator;
import chronus.config.AddressRange;
import chronus.config.AdvancedSettings;
import chronus.config.ChronusConfig;
import chronus.players.PlayerNames;
import chronus.protocol.Disconnect;
import chronus.staff.StaffPasswords;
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

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * The listening side of Chronus: accepts client connections and gives each one an
 * {@link InitialHandler}, which decides what happens with the connection.
 *
 * <p>Every connection must be logged in within {@code login.timeout-seconds}
 * (chronus_advanced.toml); the idle timeout alone would let a client that sends a byte now and
 * then stay forever. When Chronus stops, the players are kicked with a message first.
 */
public final class ChronusServer {

    private static final Logger LOG = Logger.getLogger(ChronusServer.class.getName());

    /** A client that sends nothing for this long during its first packet is dropped. */
    static final int INITIAL_TIMEOUT_SECONDS = 30;

    /** At most one warning a minute about refused connections, so an attacker cannot flood the log. */
    private static final long WARN_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final ChronusConfig config;
    private final AdvancedSettings advanced;
    private final Authenticator authenticator;
    private final OnlinePlayers players = new OnlinePlayers();
    private final ConnectionLimits limits;
    private final Services services;
    private final EventLoopGroup acceptorGroup = new NioEventLoopGroup(1);
    private final EventLoopGroup workerGroup = new NioEventLoopGroup();
    private volatile Channel serverChannel;
    private volatile long lastWarning;
    private volatile boolean warned;
    /** Set by {@link #stop()}: it shuts the event loops down itself, after the players are kicked. */
    private volatile boolean stopping;

    /**
     * Reads the players' server names ({@link PlayerNames#FILE}) and the staff passwords
     * ({@link StaffPasswords#FILE}) from the working directory.
     *
     * @throws IllegalArgumentException when one of those files cannot be read; the message names it
     */
    public ChronusServer(ChronusConfig config) {
        this.config = config;
        this.advanced = config.advanced();
        this.authenticator = Authenticator.forMode(config.onlineMode(), Duration.ofSeconds(advanced.mojang().timeoutSeconds()));
        this.limits = new ConnectionLimits(advanced);
        PlayerNames names = PlayerNames.load(PlayerNames.FILE);
        this.services = new Services(names, new Staff(config.staff(), advanced.staff(), StaffPasswords.load(StaffPasswords.FILE), names));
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
                            accept(client);
                        }
                    });

            InetSocketAddress bind = config.bindAddress();
            serverChannel = bootstrap.bind(bind.getHostString(), bind.getPort()).sync().channel();
            LOG.info("Listening on " + ChronusConfig.format(bind)
                    + (config.proxyProtocol() ? " (expecting the PROXY protocol from a sorter)" : ""));
            BackendProbe.probeAll(workerGroup, config.servers().values());
            Console.start(System.in, services.staff());
            workerGroup.scheduleAtFixedRate(limits::expire, 1, 1, TimeUnit.MINUTES);

            serverChannel.closeFuture().sync();
        } finally {
            if (!stopping) {
                shutdownEventLoops();
            }
        }
    }

    private void accept(SocketChannel client) {
        if (config.proxyProtocol() && !trustedSorter(client.remoteAddress().getAddress())) {
            warn("Refused a connection from " + client.remoteAddress().getAddress().getHostAddress()
                    + ": it is not in proxy-protocol.trusted-sorters (" + AdvancedSettings.FILE + ")");
            client.close();
            return;
        }
        if (!limits.openConnection(client)) {
            warn("Refused a connection: connections.max-total (" + advanced.connections().maxTotal()
                    + ") is reached (" + AdvancedSettings.FILE + ")");
            client.close();
            return;
        }
        if (config.proxyProtocol()) {
            // Behind a sorter: the PROXY header comes first; both remove themselves after it.
            client.pipeline()
                    .addLast(ProxyProtocolHandler.DECODER_NAME, new HAProxyMessageDecoder())
                    .addLast(ProxyProtocolHandler.NAME, new ProxyProtocolHandler());
        }
        // Both handlers are removed once the connection is handed to a backend.
        client.pipeline()
                .addLast(InitialHandler.TIMEOUT_NAME, new ReadTimeoutHandler(INITIAL_TIMEOUT_SECONDS))
                .addLast(InitialHandler.NAME, new InitialHandler(config, services, authenticator, players, limits));
        client.eventLoop().schedule(() -> {
            if (client.isActive() && client.attr(OnlinePlayers.LOGGED_IN).get() == null) {
                LOG.fine(() -> "Closing " + ClientAddress.of(client) + ": not logged in within "
                        + advanced.login().timeoutSeconds() + " s");
                Disconnect.send(client, "Took too long to log in.");
            }
        }, advanced.login().timeoutSeconds(), TimeUnit.SECONDS);
    }

    private boolean trustedSorter(InetAddress address) {
        List<AddressRange> trusted = advanced.trustedSorters();
        if (trusted.isEmpty()) {
            return true;
        }
        for (AddressRange range : trusted) {
            if (range.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /** Logs a warning, at most once a minute (the rest is logged at FINE). */
    private void warn(String message) {
        long now = System.nanoTime();
        if (!warned || now - lastWarning >= WARN_INTERVAL_NANOS) {
            warned = true;
            lastWarning = now;
            LOG.warning(message);
        } else {
            LOG.fine(message);
        }
    }

    /**
     * Stops accepting connections, kicks the players with {@code shutdown.message} and waits up
     * to {@code shutdown.wait-seconds} for them to go, then shuts the event loops down. Safe to
     * call more than once.
     */
    public void stop() {
        Channel channel = serverChannel;
        stopping = true;
        if (channel != null && channel.isOpen()) {
            LOG.info("Stopping Chronus");
            channel.close().syncUninterruptibly();
            kickEveryone();
        }
        shutdownEventLoops();
        workerGroup.terminationFuture().awaitUninterruptibly(2, TimeUnit.SECONDS);
    }

    private void kickEveryone() {
        List<Channel> online = players.channels();
        if (online.isEmpty()) {
            return;
        }
        LOG.info("Kicking " + online.size() + " player(s)");
        String message = advanced.shutdown().message();
        for (Channel client : online) {
            client.eventLoop().execute(() -> Disconnect.send(client, message));
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(advanced.shutdown().waitSeconds());
        for (Channel client : online) {
            long left = deadline - System.nanoTime();
            if (left <= 0 || !client.closeFuture().awaitUninterruptibly(left, TimeUnit.NANOSECONDS)) {
                break;
            }
        }
    }

    private void shutdownEventLoops() {
        acceptorGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS);
        workerGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS);
    }
}
