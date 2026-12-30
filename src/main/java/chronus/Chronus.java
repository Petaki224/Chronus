package chronus;

import chronus.config.AdvancedSettings;
import chronus.config.ChronusConfig;
import chronus.network.ChronusServer;

import java.io.UncheckedIOException;
import java.security.Security;
import java.util.logging.Level;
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
        ChronusConfig config = loadConfig();
        LOG.info("Starting Chronus " + versionOf(Chronus.class) + " (servers: " + config.servers().keySet()
                + ", default: " + config.defaultServer() + ")");
        if (!config.onlineMode()) {
            banner(Level.WARNING,
                    "Chronus runs in OFFLINE MODE (online-mode = false): it does not check players' accounts.",
                    "Anyone can join with any name, also with the name of an operator, and play as them.",
                    "Not recommended unless you know what you are doing (for example a test setup).",
                    "To turn it on: online-mode = true in " + ChronusConfig.FILE.toAbsolutePath()
                            + " or CHRONUS_ONLINE_MODE=true.");
        }

        if (config.staff().legacyClients() && !config.staff().disableStaffWarning()) {
            banner(Level.WARNING,
                    "Minecraft 1.2.5 does not encrypt its connection: the /staff password of a 1.2.5 player",
                    "travels readable over the network between the player and Chronus. Nothing in Chronus can",
                    "change that; it is how 1.2.5 works. The login still keeps someone who takes over a 1.2.5",
                    "staff account through another server from having staff rights.",
                    "To leave this warning out: disable-staff-warning = true under [staff] in "
                            + ChronusConfig.FILE.toAbsolutePath() + ".");
        }

        ChronusServer server;
        try {
            server = new ChronusServer(config);
        } catch (IllegalArgumentException | UncheckedIOException e) {
            String problem = e.getMessage();
            if (e instanceof UncheckedIOException && e.getCause() != null) {
                problem += ": " + e.getCause().getMessage();
            }
            banner(Level.SEVERE,
                    "Chronus did not start: a data file cannot be read",
                    "  " + problem,
                    "  Fix or restore that file (from a backup); Chronus does not start without it, so that",
                    "  no player gets another name on the servers.");
            System.exit(1);
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "chronus-shutdown"));
        server.start(); // blocks until the server is stopped
    }

    /**
     * Loads the settings. A wrong setting stops Chronus with only its message, as the last lines
     * of the log (no stack trace), so the user sees at once what to fix.
     */
    private static ChronusConfig loadConfig() {
        try {
            return ChronusConfig.load();
        } catch (IllegalArgumentException | UncheckedIOException e) {
            String problem = e.getMessage();
            if (e instanceof UncheckedIOException && e.getCause() != null) {
                problem += ": " + e.getCause().getMessage();
            }
            String file = problem.contains(AdvancedSettings.FILE.toString())
                    ? AdvancedSettings.FILE.toAbsolutePath().toString()
                    : ChronusConfig.FILE.toAbsolutePath() + " (CHRONUS_* environment variables override it)";
            banner(Level.SEVERE,
                    "Chronus did not start: error in the settings",
                    "  " + problem,
                    "  file: " + file);
            System.exit(1);
            return null; // not reached
        }
    }

    /** Logs lines as one block between rules, so they stand out in the console and in docker logs. */
    private static void banner(Level level, String... lines) {
        String rule = "=".repeat(72);
        LOG.log(level, rule);
        for (String line : lines) {
            LOG.log(level, line);
        }
        LOG.log(level, rule);
    }

    /** Version from the jar manifest, or "dev" when running from an IDE. */
    private static String versionOf(Class<?> type) {
        String version = type.getPackage().getImplementationVersion();
        return version != null ? version : "dev";
    }
}
