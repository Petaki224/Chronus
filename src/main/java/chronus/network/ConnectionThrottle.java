package chronus.network;

import chronus.config.ServerInfo;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * CraftBukkit and vanilla servers drop, without a word, a connection that comes within 4
 * seconds of the one before from the same address (bukkit.yml {@code connection-throttle}).
 * Every player comes from Chronus's address, so this remembers when Chronus last connected to
 * each server: a connection the server drops at once, that soon after the one before, was
 * throttled and is tried once more when the time is up.
 */
final class ConnectionThrottle {

    private static final Logger LOG = Logger.getLogger(ConnectionThrottle.class.getName());

    /** Just over CraftBukkit's default throttle of 4000 ms. */
    static final int WINDOW_MILLIS = 4_500;

    /** When Chronus last opened a connection to each server (System.nanoTime). */
    private static final Map<String, Long> LAST = new ConcurrentHashMap<>();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private ConnectionThrottle() {
    }

    /** Records a new connection to the server; returns whether it comes within the window of the one before. */
    static boolean opening(ServerInfo server) {
        Long last = LAST.put(server.name(), System.nanoTime());
        return last != null && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - last) < WINDOW_MILLIS;
    }

    /** How long until a connection to the server is outside the window of the last one. */
    static long waitMillis(ServerInfo server) {
        Long last = LAST.get(server.name());
        if (last == null) {
            return 0;
        }
        return Math.max(0, WINDOW_MILLIS - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - last));
    }

    /** Logs, once per server, why a join waited and how to make that unnecessary. */
    static void throttled(ServerInfo server) {
        if (WARNED.add(server.name())) {
            LOG.warning("Server " + server + " dropped a connection that came right after another one: its connection"
                    + " throttle. Chronus waits and tries again; for no wait, set connection-throttle: -1 in its bukkit.yml.");
        }
    }
}
