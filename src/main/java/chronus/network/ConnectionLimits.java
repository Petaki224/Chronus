package chronus.network;

import chronus.config.AdvancedSettings;
import io.netty.channel.Channel;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Limits what one address, and everyone together, can ask of Chronus before logging in (see
 * {@code [connections]} and {@code [mojang]} in chronus_advanced.toml): open connections, new
 * logins per minute and checks with Mojang at the same time. Without them, one machine could
 * use up the proxy's sockets and memory, or make Mojang refuse the proxy's requests.
 *
 * <p>Counters of an address are removed once they are back at zero, so the maps only hold the
 * addresses that are connected or logged in during the last minute.
 */
final class ConnectionLimits {

    private static final Logger LOG = Logger.getLogger(ConnectionLimits.class.getName());

    private static final long MINUTE_NANOS = TimeUnit.MINUTES.toNanos(1);

    private volatile boolean warned;
    private volatile long lastWarning;

    private final AdvancedSettings.Connections connections;
    private final AdvancedSettings.Mojang mojang;

    private final AtomicInteger open = new AtomicInteger();
    private final Map<InetAddress, Integer> openPerIp = new ConcurrentHashMap<>();
    private final Map<InetAddress, Window> loginsPerIp = new ConcurrentHashMap<>();
    private final AtomicInteger checks = new AtomicInteger();
    private final Map<InetAddress, Integer> checksPerIp = new ConcurrentHashMap<>();

    /** Logins from one address in the minute that started at {@code start} (System.nanoTime). */
    private record Window(long start, int count) {
    }

    ConnectionLimits(AdvancedSettings settings) {
        this.connections = settings.connections();
        this.mojang = settings.mojang();
    }

    /** The address limits are counted for: the player's (from the PROXY header behind a sorter). */
    static InetAddress address(Channel channel) {
        SocketAddress address = ClientAddress.of(channel);
        return address instanceof InetSocketAddress inet ? inet.getAddress() : null;
    }

    /** Counts a new connection in the total until it closes; false (not counted) if the total is reached. */
    boolean openConnection(Channel channel) {
        if (open.incrementAndGet() > connections.maxTotal()) {
            open.decrementAndGet();
            return false;
        }
        channel.closeFuture().addListener(future -> open.decrementAndGet());
        return true;
    }

    /** Counts the connection for its address until it closes; false (not counted) if that address has too many. */
    boolean openFromAddress(Channel channel) {
        InetAddress address = address(channel);
        if (address == null) {
            return true;
        }
        if (!acquire(openPerIp, address, connections.maxPerIp())) {
            return false;
        }
        channel.closeFuture().addListener(future -> release(openPerIp, address));
        return true;
    }

    /** Counts a login attempt; false if the address has made too many this minute. */
    boolean login(Channel channel) {
        InetAddress address = address(channel);
        if (address == null) {
            return true;
        }
        long now = System.nanoTime();
        Window window = loginsPerIp.compute(address, (key, old) ->
                old == null || now - old.start() >= MINUTE_NANOS ? new Window(now, 1) : new Window(old.start(), old.count() + 1));
        return window.count() <= connections.loginsPerIpPerMinute();
    }

    /** Forgets the login windows that have ended; called once a minute. */
    void expire() {
        long now = System.nanoTime();
        loginsPerIp.values().removeIf(window -> now - window.start() >= MINUTE_NANOS);
    }

    /** Starts a Mojang check, if one more may run (in total and for the address); end it with {@link #endCheck}. */
    boolean startCheck(Channel channel) {
        if (checks.incrementAndGet() > mojang.maxRequests()) {
            checks.decrementAndGet();
            return false;
        }
        InetAddress address = address(channel);
        if (address != null && !acquire(checksPerIp, address, mojang.maxRequestsPerIp())) {
            checks.decrementAndGet();
            return false;
        }
        return true;
    }

    void endCheck(Channel channel) {
        checks.decrementAndGet();
        InetAddress address = address(channel);
        if (address != null) {
            release(checksPerIp, address);
        }
    }

    /**
     * Logs a refused connection as a warning, at most once a minute (the rest at FINE): an admin
     * sees why players are refused, and an attacker cannot flood the log.
     */
    void warn(String message) {
        long now = System.nanoTime();
        if (!warned || now - lastWarning >= MINUTE_NANOS) {
            warned = true;
            lastWarning = now;
            LOG.warning(message + " (" + AdvancedSettings.FILE + ")");
        } else {
            LOG.fine(message);
        }
    }

    private static boolean acquire(Map<InetAddress, Integer> counts, InetAddress address, int max) {
        boolean[] counted = {false};
        counts.compute(address, (key, count) -> {
            int now = count == null ? 0 : count;
            if (now >= max) {
                return count;
            }
            counted[0] = true;
            return now + 1;
        });
        return counted[0];
    }

    private static void release(Map<InetAddress, Integer> counts, InetAddress address) {
        counts.computeIfPresent(address, (key, count) -> count <= 1 ? null : count - 1);
    }
}
