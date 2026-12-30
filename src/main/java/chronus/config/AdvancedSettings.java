package chronus.config;

import com.electronwill.nightconfig.core.Config;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;

/**
 * The settings most networks never change: limits, timeouts and checks. They live in
 * {@code chronus_advanced.toml}, next to {@code chronus.toml}.
 *
 * <p>The file is only read when {@code chronus.toml} has {@code selfmanage_advanced_settings = true};
 * it is then created with every setting and its explanation if it does not exist. With
 * {@code false} the built-in defaults are used and the file, if there is one, is left as it is.
 *
 * @param login            limits on a login, before the player reaches a server
 * @param connections      limits on connections, and when a stalled one is closed
 * @param mojang           limits on the checks with Mojang
 * @param usernames        which player names are refused
 * @param commands         limits on /server and /hub, and which servers guard /server
 * @param packets          the largest packet accepted from a server and from a client
 * @param legacyBlocked    names (lower case) that may not join with a 1.2.5 client
 * @param trustedSorters   where PROXY protocol connections may come from; empty: anywhere
 * @param staff            limits on the staff login (/staff)
 * @param shutdown         what players see when Chronus stops
 */
public record AdvancedSettings(Login login, Connections connections, Mojang mojang, UsernameRules usernames,
                               Commands commands, Packets packets, Set<String> legacyBlocked,
                               List<AddressRange> trustedSorters, Staff staff, Shutdown shutdown) {

    private static final Logger LOG = Logger.getLogger(AdvancedSettings.class.getName());

    /** The file, relative to the working directory (next to chronus.toml). */
    public static final Path FILE = Path.of("chronus_advanced.toml");

    /** The file with the defaults, inside the jar (src/main/resources). */
    private static final String DEFAULT_RESOURCE = "/chronus_advanced.toml";

    public record Login(int timeoutSeconds, int maxPackets, int maxBytes) {
    }

    public record Connections(int maxTotal, int maxPerIp, int loginsPerIpPerMinute, int stallSeconds) {
    }

    public record Mojang(int maxRequests, int maxRequestsPerIp, int timeoutSeconds) {
    }

    public record Commands(int maxLength, int serverCooldownMillis, Set<String> guardedServers) {
    }

    public record Packets(int maxServerPacket, int maxClientPacket) {
    }

    public record Shutdown(String message, int waitSeconds) {
    }

    public record Staff(int maxAttempts, int lockoutMinutes, int promptSeconds) {
    }

    /** The built-in defaults: what Chronus uses when it does not manage the file. */
    public static AdvancedSettings defaults() {
        Config defaults = defaultConfig();
        return read(defaults, defaults, false);
    }

    /**
     * The settings to use: from {@link #FILE} when {@code selfManaged} (creating the file with
     * the defaults first if it is missing), otherwise the defaults.
     *
     * @throws IllegalArgumentException when a setting is invalid; the message starts with the
     *                                  file name and names the setting
     */
    public static AdvancedSettings load(boolean selfManaged) {
        if (!selfManaged) {
            if (Files.exists(FILE)) {
                LOG.info(FILE + " is not used (selfmanage_advanced_settings = false in " + ChronusConfig.FILE
                        + "): the default advanced settings apply");
            }
            return defaults();
        }
        if (Files.notExists(FILE)) {
            try (InputStream in = defaultStream()) {
                Files.copy(in, FILE);
                LOG.info("Created " + FILE.toAbsolutePath() + " with the default advanced settings");
            } catch (IOException e) {
                LOG.warning("Could not create " + FILE.toAbsolutePath() + " (" + e.getMessage()
                        + "); using the default advanced settings");
                return defaults();
            }
        }
        Config file;
        try {
            file = ChronusConfig.parse(FILE.toString(), Files.newInputStream(FILE));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + FILE.toAbsolutePath(), e);
        }
        Config defaults = defaultConfig();
        reportUnknown(file, defaults);
        return read(file, defaults, true);
    }

    private static AdvancedSettings read(Config file, Config defaults, boolean warnMissing) {
        Reader r = new Reader(file, defaults, warnMissing);
        Login login = new Login(
                r.integer("login.timeout-seconds", 5, 600),
                r.integer("login.max-packets", 1, 100_000),
                r.integer("login.max-bytes", 1024, 64 * 1024 * 1024));
        Connections connections = new Connections(
                r.integer("connections.max-total", 1, 1_000_000),
                r.integer("connections.max-per-ip", 1, 1_000_000),
                r.integer("connections.logins-per-ip-per-minute", 1, 1_000_000),
                r.integer("connections.stall-seconds", 5, 3600));
        Mojang mojang = new Mojang(
                r.integer("mojang.max-requests", 1, 10_000),
                r.integer("mojang.max-requests-per-ip", 1, 10_000),
                r.integer("mojang.timeout-seconds", 1, 120));
        UsernameRules usernames = new UsernameRules(
                r.integer("usernames.max-length", 1, 255),
                r.bool("usernames.block-control-characters"),
                r.bool("usernames.blacklist-enabled"),
                r.string("usernames.blacklist"),
                r.bool("usernames.whitelist-enabled"),
                r.string("usernames.whitelist"),
                r.bool("usernames.block-dot-names"));
        Commands commands = new Commands(
                r.integer("commands.max-length", 10, 32_000),
                r.integer("commands.server-cooldown-ms", 0, 600_000),
                lowerCase(r.list("commands.guarded-servers")));
        Packets packets = new Packets(
                r.integer("packets.max-server-packet", 64 * 1024, Integer.MAX_VALUE),
                r.integer("packets.max-client-packet", 64 * 1024, Integer.MAX_VALUE));
        Set<String> legacyBlocked = lowerCase(r.list("legacy-clients.blocked-names"));
        List<AddressRange> sorters = new ArrayList<>();
        for (String entry : r.list("proxy-protocol.trusted-sorters")) {
            sorters.add(AddressRange.parse("proxy-protocol.trusted-sorters", entry));
        }
        Staff staff = new Staff(
                r.integer("staff.max-attempts", 1, 1000),
                r.integer("staff.lockout-minutes", 1, 24 * 60),
                r.integer("staff.prompt-seconds", 10, 600));
        Shutdown shutdown = new Shutdown(
                r.string("shutdown.message"),
                r.integer("shutdown.wait-seconds", 0, 60));
        return new AdvancedSettings(login, connections, mojang, usernames, commands, packets,
                legacyBlocked, List.copyOf(sorters), staff, shutdown);
    }

    /** Warns about settings the defaults do not have: a typo would otherwise be silently ignored. */
    private static void reportUnknown(Config file, Config defaults) {
        for (Map.Entry<String, Object> section : file.valueMap().entrySet()) {
            if (!(section.getValue() instanceof Config table) || !(defaults.get(section.getKey()) instanceof Config known)) {
                LOG.warning("Unknown setting '" + section.getKey() + "' in " + FILE + " (ignored)");
                continue;
            }
            for (String key : table.valueMap().keySet()) {
                if (!known.contains(key)) {
                    LOG.warning("Unknown setting '" + section.getKey() + "." + key + "' in " + FILE + " (ignored)");
                }
            }
        }
    }

    private static Set<String> lowerCase(List<String> values) {
        Set<String> out = new TreeSet<>();
        for (String value : values) {
            out.add(value.trim().toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(out);
    }

    private static Config defaultConfig() {
        return ChronusConfig.parse(DEFAULT_RESOURCE, defaultStream());
    }

    private static InputStream defaultStream() {
        InputStream in = AdvancedSettings.class.getResourceAsStream(DEFAULT_RESOURCE);
        if (in == null) {
            throw new IllegalStateException("Default " + DEFAULT_RESOURCE + " is missing from the jar");
        }
        return in;
    }

    /** Reads typed values from the file, falling back to the defaults for a missing one. */
    private record Reader(Config file, Config defaults, boolean warnMissing) {

        private Object raw(String path) {
            Object value = file.get(path);
            if (value == null) {
                value = defaults.get(path);
                if (warnMissing) {
                    LOG.warning(path + " is missing from " + FILE + "; using the default: " + value);
                }
            }
            return value;
        }

        int integer(String path, int min, int max) {
            Object value = raw(path);
            long number;
            if (value instanceof Number n && !(value instanceof Double) && !(value instanceof Float)) {
                number = n.longValue();
            } else {
                throw new IllegalArgumentException(FILE + ": " + path + " must be a whole number, got '" + value + "'");
            }
            if (number < min || number > max) {
                throw new IllegalArgumentException(FILE + ": " + path + " must be " + min + "-" + max + ", got " + number);
            }
            return (int) number;
        }

        boolean bool(String path) {
            Object value = raw(path);
            if (value instanceof Boolean b) {
                return b;
            }
            throw new IllegalArgumentException(FILE + ": " + path + " must be true or false, got '" + value + "'");
        }

        String string(String path) {
            Object value = raw(path);
            if (value instanceof String s) {
                return s;
            }
            throw new IllegalArgumentException(FILE + ": " + path + " must be text in quotes, got '" + value + "'");
        }

        List<String> list(String path) {
            Object value = raw(path);
            if (value instanceof List<?> items) {
                List<String> out = new ArrayList<>();
                for (Object item : items) {
                    if (!(item instanceof String s)) {
                        throw new IllegalArgumentException(FILE + ": " + path + " must be a list of texts in quotes, such as [\"a\", \"b\"], got " + value);
                    }
                    out.add(s);
                }
                return out;
            }
            throw new IllegalArgumentException(FILE + ": " + path + " must be a list such as [\"a\", \"b\"], got '" + value + "'");
        }
    }
}
