package chronus.players;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * The name each player has on the servers: fixed per UUID, so that their data stays theirs.
 *
 * <p>Servers of 1.2.5 - 1.6.4 keep everything by name: the inventory ({@code players/<name>.dat}),
 * operators, bans, the permissions of most plugins and the data of many mods. A player who renames
 * their account would arrive as a new player, and whoever takes the old name next would get the
 * old data. So Chronus gives every UUID one <em>server name</em> for good: the name it first
 * joined with. What other players see is the player's current name (see
 * {@code chronus.network.NameDisplay}).
 *
 * <p>Rules, for a player joining with UUID {@code u} and name {@code n}:
 * <ul>
 *   <li>{@code u} is known: its server name, whatever {@code n} is now.</li>
 *   <li>Online mode (the UUID is Mojang's), {@code n} is the server name of an entry from offline
 *       mode: that entry becomes this account's, once. A network that switches to online mode
 *       keeps everyone's data: in offline mode anyone could be {@code n} anyway.</li>
 *   <li>Offline mode, {@code n} is the last known name of an online-mode account: that account's
 *       server name (switching back to offline mode keeps the data as well).</li>
 *   <li>Otherwise a new entry: {@code n}, or {@code n_2}, {@code n_3}, ... if another UUID has
 *       {@code n} already (someone took the name of a player who renamed).</li>
 * </ul>
 *
 * <p>Kept in {@link #FILE}, one line per player: UUID, {@code online} or {@code offline},
 * server name, last name, separated by tabs.
 */
public final class PlayerNames {

    private static final Logger LOG = Logger.getLogger(PlayerNames.class.getName());

    /** The file, relative to the working directory (next to chronus.toml). */
    public static final Path FILE = Path.of("players.tsv");

    /** Longest name a pre-netty client accepts; a suffix ({@code _2}) is fitted within it. */
    static final int MAX_NAME_LENGTH = 16;

    /** Longest name kept (usernames.max-length allows longer names than Minecraft's own). */
    private static final int MAX_STORED_LENGTH = 255;

    private static final String HEADER = "# Chronus: the name each player has on the servers (see the README). Do not edit while Chronus runs.";

    /**
     * One player.
     *
     * @param uuid       the account (Mojang's in online mode, the offline one otherwise)
     * @param online     whether the UUID is Mojang's
     * @param serverName the name the servers know the player by; never changes
     * @param lastName   the name the player last joined with
     */
    public record Entry(UUID uuid, boolean online, String serverName, String lastName) {
    }

    private final Path file;
    private final Map<UUID, Entry> byUuid = new LinkedHashMap<>();
    private final Map<String, Entry> byServerName = new HashMap<>();
    /** Server name (lower case) to the name to show, for every player whose two names differ. */
    private volatile Map<String, String> display = Map.of();

    private PlayerNames(Path file) {
        this.file = file;
    }

    /**
     * Reads the file; a missing file is an empty list.
     *
     * @throws IllegalArgumentException when a line cannot be read: Chronus must not start then,
     *                                  or it would give the players of the lost lines new names
     */
    public static PlayerNames load(Path file) {
        PlayerNames names = new PlayerNames(file);
        if (Files.notExists(file)) {
            return names;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + file.toAbsolutePath(), e);
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            Entry entry;
            try {
                if (parts.length != 4 || !(parts[1].equals("online") || parts[1].equals("offline"))
                        || !validName(parts[2]) || !validName(parts[3])) {
                    throw new IllegalArgumentException();
                }
                entry = new Entry(UUID.fromString(parts[0]), parts[1].equals("online"), parts[2], parts[3]);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(file + " line " + (i + 1) + " cannot be read: '" + line
                        + "' (expected: uuid, online or offline, server name, last name; separated by tabs)");
            }
            if (names.byUuid.containsKey(entry.uuid()) || names.byServerName.containsKey(key(entry.serverName()))) {
                throw new IllegalArgumentException(file + " line " + (i + 1) + ": the UUID or server name is already on an earlier line");
            }
            names.put(entry);
        }
        names.refreshDisplay();
        return names;
    }

    /** An empty list that is never saved, for tests. */
    public static PlayerNames inMemory() {
        return new PlayerNames(null);
    }

    /**
     * The server name for a player who joins (see the class comment); remembers the join.
     *
     * @param online whether {@code uuid} is Mojang's (online mode)
     */
    public synchronized String resolve(UUID uuid, String name, boolean online) {
        Entry known = byUuid.get(uuid);
        if (known != null) {
            if (!known.lastName().equals(name)) {
                replace(known, new Entry(uuid, known.online(), known.serverName(), name));
                LOG.info(name + " used to join as " + known.lastName() + "; on the servers they stay " + known.serverName());
            }
            return known.serverName();
        }
        Entry holder = byServerName.get(key(name));
        if (online && holder != null && !holder.online()) {
            replace(holder, new Entry(uuid, true, holder.serverName(), name));
            LOG.info("The name " + holder.serverName() + " from offline mode now belongs to the Mojang account " + uuid);
            return holder.serverName();
        }
        if (!online) {
            for (Entry entry : byUuid.values()) {
                if (entry.online() && entry.lastName().equalsIgnoreCase(name)) {
                    return entry.serverName();
                }
            }
        }
        String serverName = free(name);
        if (!serverName.equals(name)) {
            LOG.info("The name " + name + " is the server name of an earlier player; " + name + " (" + uuid
                    + ") is " + serverName + " on the servers");
        }
        put(new Entry(uuid, online, serverName, name));
        save();
        refreshDisplay();
        return serverName;
    }

    /** The player with this name: the one who last joined with it, else the one the servers know by it; null if none. */
    public synchronized Entry find(String name) {
        Entry found = null;
        for (Entry entry : byUuid.values()) {
            if (entry.lastName().equalsIgnoreCase(name)) {
                found = entry; // a later line is a later join with that name
            }
        }
        return found != null ? found : byServerName.get(key(name));
    }

    /** Server name (lower case) to the name to show, for every player whose two names differ. Never changes; replaced as a whole. */
    public Map<String, String> display() {
        return display;
    }

    // ---------------------------------------------------------------- inside

    private void replace(Entry old, Entry updated) {
        byUuid.remove(old.uuid());
        byServerName.remove(key(old.serverName()));
        put(updated);
        save();
        refreshDisplay();
    }

    private void put(Entry entry) {
        byUuid.put(entry.uuid(), entry);
        byServerName.put(key(entry.serverName()), entry);
    }

    /** {@code name}, or the first of {@code name_2}, {@code name_3}, ... that nobody has (cut to fit 16 characters). */
    private String free(String name) {
        if (!byServerName.containsKey(key(name))) {
            return name;
        }
        int limit = Math.max(MAX_NAME_LENGTH, name.length());
        for (int n = 2; ; n++) {
            String suffix = "_" + n;
            String base = name.length() + suffix.length() > limit ? name.substring(0, limit - suffix.length()) : name;
            String candidate = base + suffix;
            if (!byServerName.containsKey(key(candidate))) {
                return candidate;
            }
        }
    }

    private void refreshDisplay() {
        Map<String, String> map = new HashMap<>();
        for (Entry entry : byUuid.values()) {
            if (!entry.serverName().equals(entry.lastName())) {
                map.put(key(entry.serverName()), entry.lastName());
            }
        }
        display = Map.copyOf(map);
    }

    /** Writes the file through a temporary one, so a crash never leaves half a file. */
    private void save() {
        if (file == null) {
            return;
        }
        List<String> lines = new ArrayList<>(byUuid.size() + 1);
        lines.add(HEADER);
        for (Entry entry : byUuid.values()) {
            lines.add(entry.uuid() + "\t" + (entry.online() ? "online" : "offline") + "\t" + entry.serverName() + "\t" + entry.lastName());
        }
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.write(temporary, lines, StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.severe("Could not save " + file.toAbsolutePath() + " (" + e.getMessage() + "): after a restart, players"
                    + " who joined since could get other server names. Make the folder writable.");
        }
    }

    private static boolean validName(String name) {
        return !name.isEmpty() && name.length() <= MAX_STORED_LENGTH && name.chars().noneMatch(c -> c < 0x20 || c == '\t');
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
