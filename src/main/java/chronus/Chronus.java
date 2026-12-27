package chronus;

import chronus.config.ChronusConfig;
import chronus.network.ChronusServer;

import java.security.Security;
import java.util.logging.Logger;

/**
 * Entry point of Chronus, the legacy Minecraft proxy.
 *
 * <p>Chronus accepts pre-netty clients (1.2.5 up to 1.6.4) and connects them to servers of
 * any of those versions; players move between them with {@code /server}. On a 1.2.5 server,
 * newer clients are translated packet by packet, one protocol version at a time (see
 * {@code chronus.protocol.ProtocolVersion}).
 */
public final class Chronus {

    static {
        // One readable line per log record: "[12:34:56 INFO] message".
        // Must be set before the first logger is used.
        System.setProperty("java.util.logging.SimpleFormatter.format", "[%1$tT %4$s] %5$s%6$s%n");

        // Containers get a new IP when they restart: keep DNS answers only briefly,
        // so a restarted backend is found again (Java's default is 30s, failures 10s).
        Security.setProperty("networkaddress.cache.ttl", "5");
        Security.setProperty("networkaddress.cache.negative.ttl", "1");
    }

    private static final Logger LOG = Logger.getLogger(Chronus.class.getName());

    private Chronus() {
    }

    public static void main(String[] args) throws InterruptedException {
        ChronusConfig config = ChronusConfig.load();
        LOG.info("Starting Chronus " + versionOf(Chronus.class) + " (servers: " + config.servers().keySet()
                + ", default: " + config.defaultServer() + ")");

        ChronusServer server = new ChronusServer(config);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "chronus-shutdown"));
        server.start(); // blocks until the server is stopped
    }

    /** Version from the jar manifest, or "dev" when running from an IDE. */
    private static String versionOf(Class<?> type) {
        String version = type.getPackage().getImplementationVersion();
        return version != null ? version : "dev";
    }
}
