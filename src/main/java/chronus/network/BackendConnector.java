package chronus.network;

import chronus.config.ChronusConfig;
import chronus.config.ServerInfo;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.socket.nio.NioSocketChannel;

import java.util.logging.Logger;

/**
 * Opens a connection from Chronus to a backend for a player. The pipeline on it is set up by
 * {@link ServerConnection#connected}; the login is done by {@link BackendHandshakeHandler}.
 */
final class BackendConnector {

    private static final Logger LOG = Logger.getLogger(BackendConnector.class.getName());

    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;

    private BackendConnector() {
    }

    /**
     * Starts connecting the player to the connection's server, on the client's event loop (so
     * the client and all its backend connections share one thread: no locking needed).
     * The session hears back through the connection.
     */
    static void open(PlayerSession session, ServerConnection connection) {
        ServerInfo server = connection.server();
        Channel client = session.client();
        Bootstrap bootstrap = new Bootstrap()
                .group(client.eventLoop())
                .channel(NioSocketChannel.class)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.AUTO_READ, false) // nothing is read until the pipeline is ready
                .handler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel backend) {
                        // Handlers are added once the connection is up.
                    }
                });

        connection.soonAfterAnother(ConnectionThrottle.opening(server));
        ChannelFuture connectFuture = bootstrap.connect(server.address());
        connectFuture.addListener(future -> {
            Channel backend = connectFuture.channel();
            if (!future.isSuccess()) {
                LOG.warning("Server " + server + " (" + ChronusConfig.format(server.address()) + ") unreachable: "
                        + future.cause().getMessage());
                session.connectFailed(connection, server + " is offline. Try again later.");
                return;
            }
            if (!client.isActive() || connection.leaving()) { // the player left, or the switch was called off
                backend.close();
                return;
            }
            connection.connected(backend); // sets up the pipeline and starts the login
        });
    }
}
