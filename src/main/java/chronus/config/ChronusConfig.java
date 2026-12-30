package chronus.config;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.logging.Logger;

/**
 * Runtime settings of Chronus.
 *
 * <p>Settings come from {@code chronus.toml} in the working directory. On the first start
 * that file does not exist yet: Chronus then writes the default file (with comments) and uses it.
 * Environment variables override the file, which suits Docker Compose:
 *
 * <table>
 *   <tr><th>chronus.toml</th><th>environment</th><th>default</th></tr>
 *   <tr><td>{@code bind}</td><td>{@code CHRONUS_BIND}</td><td>{@code 0.0.0.0:25565}</td></tr>
 *   <tr><td>{@code [servers]}</td><td>{@code CHRONUS_SERVERS}</td><td>{@code hub = "legacy-hub:25565"}</td></tr>
 *   <tr><td>{@code default-server}</td><td>{@code CHRONUS_DEFAULT_SERVER}</td><td>{@code hub}</td></tr>
 *   <tr><td>{@code online-mode}</td><td>{@code CHRONUS_ONLINE_MODE}</td><td>{@code true}</td></tr>
 *   <tr><td>{@code motd}</td><td>{@code CHRONUS_MOTD}</td><td>{@code Chronus legacy hub}</td></tr>
 *   <tr><td>{@code max-players}</td><td>{@code CHRONUS_MAX_PLAYERS}</td><td>{@code 100}</td></tr>
 *   <tr><td>{@code proxy-protocol}</td><td>{@code CHRONUS_PROXY_PROTOCOL}</td><td>{@code false}</td></tr>
 *   <tr><td>{@code selfmanage_advanced_settings}</td><td>{@code CHRONUS_SELFMANAGE_ADVANCED_SETTINGS}</td><td>{@code false}</td></tr>
 * </table>
 *
 * {@code CHRONUS_SERVERS} lists the servers as {@code name=host:port,name=host:port}. The {@code [staff]}
 * settings (see {@link Staff}) have {@code CHRONUS_STAFF_*} variables as well.
 *
 * <p>A setting missing from an older chronus.toml takes its default, with a warning. The
 * settings most networks never change are in {@link AdvancedSettings}.
 *
 * @param bindAddress    where Chronus accepts client connections
 * @param servers        the backends players can be on, by name (see {@link ServerInfo})
 * @param defaultServer  where players arrive, and where they go when another server kicks them
 * @param onlineMode     whether players are authenticated with Mojang before they reach a backend
 * @param motd           the server description in the server list
 * @param maxPlayers     the maximum shown in the server list
 * @param proxyProtocol  whether every connection starts with a PROXY protocol header from a
 *                       sorter in front of Chronus (HAProxy), which carries the player's address
 * @param staff          the staff login ({@code /staff})
 * @param advanced       the advanced settings: from chronus_advanced.toml with
 *                       {@code selfmanage_advanced_settings = true}, otherwise the defaults
 */
public record ChronusConfig(InetSocketAddress bindAddress, Map<String, ServerInfo> servers, ServerInfo defaultServer,
                            boolean onlineMode, String motd, int maxPlayers, boolean proxyProtocol,
                            Staff staff, AdvancedSettings advanced) {

    /**
     * The staff login: staff members (chronus.staff, or operator, on a server with ChronusCore)
     * only have the rights of a regular player there until they log in with {@code /staff login}.
     *
     * @param legacyClients       whether staff on a 1.2.5 client must log in
     * @param newerClients        whether staff on a 1.3 - 1.6.4 client must log in
     * @param sessionMinutes      how long a login lasts
     * @param minPasswordLength   the shortest password {@code /staff register} accepts
     * @param disableStaffWarning whether the warning at start-up about 1.2.5 (no encryption) is left out
     */
    public record Staff(boolean legacyClients, boolean newerClients, int sessionMinutes, int minPasswordLength,
                        boolean disableStaffWarning) {

        /** Whether staff on a client of this version must log in. */
        public boolean required(boolean legacyClient) {
            return legacyClient ? legacyClients : newerClients;
        }
    }

    private static final Logger LOG = Logger.getLogger(ChronusConfig.class.getName());

    /** The config file, relative to the working directory. */
    public static final Path FILE = Path.of("chronus.toml");

    /** The default file shipped inside the jar (src/main/resources). */
    private static final String DEFAULT_RESOURCE = "/chronus.toml";

    /** Server names: short, lower case, safe to type in chat. */
    private static final Pattern SERVER_NAME = Pattern.compile("[a-z0-9_-]{1,16}");

    /**
     * Loads {@link #FILE}, creating it from the default first if it does not exist,
     * then applies the environment overrides.
     *
     * @throws IllegalArgumentException when a setting is invalid; the message names the setting
     */
    public static ChronusConfig load() {
        Config file = readFile();
        Config defaults = parse(DEFAULT_RESOURCE, defaultFile());
        Map<String, ServerInfo> servers = servers(file, defaults);
        String defaultName = setting(file, defaults, "default-server", "CHRONUS_DEFAULT_SERVER");
        ServerInfo defaultServer = servers.get(defaultName);
        if (defaultServer == null) {
            throw new IllegalArgumentException("default-server '" + defaultName + "' is not one of the servers " + servers.keySet());
        }
        return new ChronusConfig(
                parseAddress("bind", setting(file, defaults, "bind", "CHRONUS_BIND")),
                servers,
                defaultServer,
                parseBoolean("online-mode", setting(file, defaults, "online-mode", "CHRONUS_ONLINE_MODE")),
                setting(file, defaults, "motd", "CHRONUS_MOTD"),
                parseInt("max-players", setting(file, defaults, "max-players", "CHRONUS_MAX_PLAYERS"), 0, 1_000_000),
                parseBoolean("proxy-protocol", setting(file, defaults, "proxy-protocol", "CHRONUS_PROXY_PROTOCOL")),
                new Staff(
                        parseBoolean("staff.legacy-clients", setting(file, defaults, "staff.legacy-clients", "CHRONUS_STAFF_LEGACY_CLIENTS")),
                        parseBoolean("staff.newer-clients", setting(file, defaults, "staff.newer-clients", "CHRONUS_STAFF_NEWER_CLIENTS")),
                        parseInt("staff.session-minutes", setting(file, defaults, "staff.session-minutes", "CHRONUS_STAFF_SESSION_MINUTES"), 1, 24 * 60),
                        parseInt("staff.min-password-length", setting(file, defaults, "staff.min-password-length", "CHRONUS_STAFF_MIN_PASSWORD_LENGTH"), 1, 64),
                        parseBoolean("staff.disable-staff-warning", setting(file, defaults, "staff.disable-staff-warning", "CHRONUS_STAFF_DISABLE_STAFF_WARNING"))),
                AdvancedSettings.load(parseBoolean("selfmanage_advanced_settings",
                        setting(file, defaults, "selfmanage_advanced_settings", "CHRONUS_SELFMANAGE_ADVANCED_SETTINGS"))));
    }

    /** Formats an address as {@code host:port} for log messages. */
    public static String format(InetSocketAddress address) {
        return address.getHostString() + ":" + address.getPort();
    }

    // ---------------------------------------------------------------- reading

    /**
     * Reads the config file. A missing file is created from the default; if that is not possible
     * (read-only directory), the default is used from inside the jar.
     */
    private static Config readFile() {
        if (Files.notExists(FILE)) {
            try (InputStream defaults = defaultFile()) {
                Files.copy(defaults, FILE);
                LOG.info("Created " + FILE.toAbsolutePath() + " with the default settings");
            } catch (IOException e) {
                LOG.warning("Could not create " + FILE.toAbsolutePath() + " (" + e.getMessage()
                        + "); using the default settings");
                return parse(DEFAULT_RESOURCE, defaultFile());
            }
        }
        try {
            return parse(FILE.toString(), Files.newInputStream(FILE));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + FILE.toAbsolutePath(), e);
        }
    }

    private static InputStream defaultFile() {
        InputStream in = ChronusConfig.class.getResourceAsStream(DEFAULT_RESOURCE);
        if (in == null) {
            throw new IllegalStateException("Default config " + DEFAULT_RESOURCE + " is missing from the jar");
        }
        return in;
    }

    /** Parses TOML; a syntax error names the file so it is easy to find. */
    static Config parse(String name, InputStream in) {
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return new TomlParser().parse(reader);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + name, e);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(name + " is not valid TOML: " + e.getMessage(), e);
        }
    }

    /**
     * Value of one setting: the environment variable if set, otherwise the file. A setting
     * missing from the file (one added in a later Chronus version) takes the default.
     */
    private static String setting(Config file, Config defaults, String key, String envName) {
        String env = System.getenv(envName);
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        Object value = file.get(key);
        if (value == null) {
            value = defaults.get(key);
            LOG.warning(key + " is missing from " + FILE + "; using the default: " + value);
        }
        return value.toString().trim();
    }

    /**
     * The servers: from {@code CHRONUS_SERVERS} if set ({@code name=host:port,...}), otherwise the
     * {@code [servers]} table of the file, otherwise an old config's one backend as "hub", otherwise
     * the default table. Kept in the given order.
     */
    private static Map<String, ServerInfo> servers(Config file, Config defaults) {
        Map<String, String> raw = new LinkedHashMap<>();
        String env = System.getenv("CHRONUS_SERVERS");
        if (env != null && !env.isBlank()) {
            for (String entry : env.split(",")) {
                int eq = entry.indexOf('=');
                if (eq <= 0) {
                    throw new IllegalArgumentException("CHRONUS_SERVERS must look like name=host:port,name=host:port, got '" + env + "'");
                }
                raw.put(entry.substring(0, eq).trim(), entry.substring(eq + 1).trim());
            }
        } else if (file.get("servers") instanceof Config table) {
            for (Map.Entry<String, Object> entry : table.valueMap().entrySet()) {
                raw.put(entry.getKey(), String.valueOf(entry.getValue()).trim());
            }
        } else if (legacyBackend(file) != null) {
            // A config from before Chronus knew several servers: its one backend becomes "hub".
            String backend = legacyBackend(file);
            LOG.warning("backend (" + backend + ") is the old way to name one server; using it as [servers] hub."
                    + " List the servers under [servers] in " + FILE + " (or CHRONUS_SERVERS) instead");
            raw.put("hub", backend);
        } else {
            Config table = defaults.get("servers");
            LOG.warning("[servers] is missing from " + FILE + "; using the default: " + table);
            for (Map.Entry<String, Object> entry : table.valueMap().entrySet()) {
                raw.put(entry.getKey(), String.valueOf(entry.getValue()).trim());
            }
        }
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("[servers] must list at least one server");
        }
        Map<String, ServerInfo> servers = new LinkedHashMap<>();
        raw.forEach((name, address) -> {
            if (!SERVER_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("server name '" + name + "' must be 1-16 of a-z, 0-9, _ and -");
            }
            servers.put(name, new ServerInfo(name, parseAddress("servers." + name, address)));
        });
        return Collections.unmodifiableMap(servers);
    }

    /** The one server of an old config: {@code CHRONUS_BACKEND} or {@code backend}; null if neither. */
    private static String legacyBackend(Config file) {
        String env = System.getenv("CHRONUS_BACKEND");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        Object value = file.get("backend");
        return value != null ? value.toString().trim() : null;
    }

    // ---------------------------------------------------------------- parsing

    /**
     * Parses {@code host:port} into an unresolved address (DNS lookup happens at connect time).
     *
     * @throws IllegalArgumentException with the setting name, so a typo is easy to find
     */
    private static InetSocketAddress parseAddress(String setting, String value) {
        int colon = value.lastIndexOf(':');
        if (colon <= 0 || colon == value.length() - 1) {
            throw new IllegalArgumentException(setting + " must look like host:port, got '" + value + "'");
        }
        String host = value.substring(0, colon);
        int port;
        try {
            port = Integer.parseInt(value.substring(colon + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(setting + " has an invalid port: '" + value + "'", e);
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException(setting + " port must be 1-65535, got " + port);
        }
        return InetSocketAddress.createUnresolved(host, port);
    }

    private static int parseInt(String setting, String value, int min, int max) {
        int number;
        try {
            number = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(setting + " must be a whole number, got '" + value + "'", e);
        }
        if (number < min || number > max) {
            throw new IllegalArgumentException(setting + " must be " + min + "-" + max + ", got " + number);
        }
        return number;
    }

    /** Parses {@code true} or {@code false}; anything else is a configuration error. */
    private static boolean parseBoolean(String setting, String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException(setting + " must be true or false, got '" + value + "'");
        };
    }
}
