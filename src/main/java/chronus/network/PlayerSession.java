package chronus.network;

import chronus.config.AdvancedSettings;
import chronus.config.ChronusConfig;
import chronus.config.ServerInfo;
import chronus.protocol.Disconnect;
import chronus.protocol.ProtocolVersion;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * One player, from authentication until they leave, and the backend(s) they are on.
 *
 * <p>The client connection stays the same for the whole visit; backends come and go. A switch
 * opens a second backend connection while the player keeps playing on the first. Only when the
 * new server has sent its login does the player move over:
 *
 * <pre>
 *   client  <- tab list cleared, new login, respawn (other dimension), respawn (real dimension)
 *   old backend closed; client packets go to the new backend from now on
 * </pre>
 *
 * Why a second login works: a pre-netty client handles every login packet the same way, the
 * first or not: it builds a new world and takes the entity id from it (NetClientHandler in
 * 1.2.5, 1.3.2 and 1.6.4). It only clears its "terrain loaded" flag on a respawn into another
 * dimension, so without the two respawns it stays on "Downloading terrain". The last respawn
 * also spawns the player in the world the new chunks go to.
 *
 * <p>The move happens at a packet boundary of the client's stream. When Chronus reads the
 * client's packets itself, every packet ends at one. When the old server has ChronusBridge, the
 * client's bytes go there unchanged and only the server knows where its packets end: the move
 * waits until the bridge reports that the server has read every byte sent to it.
 *
 * <p>Which servers a player can go to: one of their own version (any mods, with the bridge),
 * or a 1.2.5 server, where newer clients are translated. If the new server refuses the player
 * (full, Forge required, offline, another version), the player stays where they were and is
 * told why. If the server a player is on kicks them or goes down, they are sent to the default
 * server; only a kick from the default server itself ends the visit.
 *
 * <p>The servers know the player by their server name, fixed for their UUID (see
 * {@code chronus.players.PlayerNames}); players see each other by their current names
 * ({@link NameDisplay}). Staff members log in with {@code /staff} ({@link StaffLogin}).
 *
 * <p>Everything here runs on the client's event loop, which all its backend connections share.
 */
final class PlayerSession {

    private static final Logger LOG = Logger.getLogger(PlayerSession.class.getName());

    /** A server that has not sent its login this long after the connect is given up on. */
    private static final int JOIN_TIMEOUT_SECONDS = 30;

    /** Plugin channel a backend plugin (a portal) uses to ask Chronus to move a player. */
    static final String CHANNEL = "Chronus";

    private final ChronusConfig config;
    private final Services services;
    private final Channel client;
    /** The name the player joined with: what they and other players see. */
    private final String username;
    /** The name the servers know the player by, fixed for their UUID (see {@code PlayerNames}). */
    private final String serverName;
    private final UUID uuid;
    private final ProtocolVersion version;
    private final JoinData join;
    private final StaffLogin staff;

    /** A message for the server's plugins that waits for a boundary of the client's stream (see {@link #toServerAtBoundary}). */
    private record Waiting(ServerConnection to, String data, Runnable sent) {
    }

    private final List<Waiting> waiting = new ArrayList<>();

    /** Names on the client's tab list; a new server does not know them, so they are cleared on a switch. */
    private final Set<String> tabList = new HashSet<>();

    /** The server the player is on, once its login has arrived; null while there is none. */
    private ServerConnection current;
    /** A server being joined; the player moves over when its login arrives (and the old one is drained). */
    private ServerConnection pending;
    /** The pending server's login packet, held while the old server reads the last client bytes. */
    private ByteBuf pendingLogin;
    /** Where the client's packets go: the current server, or the one being joined on the first join. */
    private ServerConnection attached;
    /** Whether the client has been in a world: from then on a new server needs the respawns. */
    private boolean inWorld;
    /** Shown once the player arrives on the next server (why they were moved). */
    private String arrivalNotice;
    /** The current server still has to get the REGISTER for {@link #CHANNEL}, at the next boundary. */
    private boolean registerPending;
    /** /server lines for the current server's permission check, to send at the next boundary (bridge only). */
    private final List<String> checksPending = new ArrayList<>();
    /** Servers checked again for the bridge for this player (see {@link #forgeWithoutBridge}). */
    private final Set<String> bridgeRechecked = new HashSet<>();
    /** Counts the player's requests to go somewhere, so a late answer for an old one is dropped. */
    private int requests;
    /**
     * Whether the client reads 0x35 block types as an int: a Forge 1.2.5 client does after a
     * server's mod list said so, until its own next login (never, here).
     */
    private boolean client4096;
    /** The server being probed for this player before the join (see {@link #connect(ServerInfo)}); null if none. */
    private ServerInfo probing;
    /** When the player last typed /server or /hub (System.nanoTime), for the cooldown; 0 if never. */
    private long lastTyped;
    /** When the player arrived on the current server (System.nanoTime). */
    private long arrived;
    /** Servers in guarded-servers that were found without the permission check, warned about once. */
    private static final Set<String> UNGUARDED_WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Most /server lines waiting for the permission check at once; older ones are dropped. */
    private static final int MAX_CHECKS_PENDING = 4;
    /** The name as it may be logged (see {@link LogText}). */
    private final String logName;

    private PlayerSession(ChronusConfig config, Services services, Channel client, String username, String serverName,
                          UUID uuid, ProtocolVersion version, JoinData join) {
        this.config = config;
        this.services = services;
        this.client = client;
        this.username = username;
        this.serverName = serverName;
        this.uuid = uuid;
        this.logName = LogText.clean(username);
        this.version = version;
        this.join = join;
        this.staff = new StaffLogin(this, services.staff(), uuid);
    }

    /**
     * Starts the visit of an authenticated player: connects them to the default server. Takes over
     * {@code join}, which must already carry {@code serverName}.
     */
    static void start(ChronusConfig config, Services services, Channel client, String username, String serverName,
                      UUID uuid, ProtocolVersion version, JoinData join) {
        PlayerSession session = new PlayerSession(config, services, client, username, serverName, uuid, version, join);
        services.staff().joined(uuid, session.staff);
        client.closeFuture().addListener(future -> session.clientClosed());
        client.pipeline().addFirst(StallWatch.NAME, new StallWatch(config.advanced().connections().stallSeconds(), session.logName));
        session.connect(config.defaultServer());
    }

    String username() {
        return username;
    }

    /** The name the servers know the player by (see {@code PlayerNames}). */
    String serverName() {
        return serverName;
    }

    Services services() {
        return services;
    }

    /** The name as it may be logged: control characters written out (see {@link LogText}). */
    String logName() {
        return logName;
    }

    ProtocolVersion version() {
        return version;
    }

    Channel client() {
        return client;
    }

    ChronusConfig config() {
        return config;
    }

    JoinData join() {
        return join;
    }

    ServerConnection current() {
        return current;
    }

    ServerConnection pending() {
        return pending;
    }

    ServerConnection attached() {
        return attached;
    }

    void attach(ServerConnection connection) {
        attached = connection;
    }

    boolean inWorld() {
        return inWorld;
    }

    boolean client4096() {
        return client4096;
    }

    void client4096(boolean wide) {
        client4096 = wide;
    }

    void tabList(String name, boolean online) {
        if (online) {
            tabList.add(name);
        } else {
            tabList.remove(name);
        }
    }

    // ---------------------------------------------------------------- moving between servers

    /** Sends the player to {@code target}; they stay where they are until it has accepted them. */
    void connect(ServerInfo target) {
        requests++;
        if (!client.isActive()) {
            return;
        }
        ServerInfo busy = pending != null ? pending.server() : probing;
        if (busy != null) {
            message("§cAlready connecting to " + busy + ".");
            return;
        }
        if (current != null && current.server().equals(target)) {
            message("§cYou are already on " + target + ".");
            return;
        }
        BackendProbe.Result known = BackendProbe.known(target);
        if (known != null) {
            connect(target, known);
            return;
        }
        // First visit to this server since Chronus started (or since a join to it failed): find
        // out what it runs. One request at a time: a second one waits for this answer.
        probing = target;
        BackendProbe.probe(client.eventLoop(), target).whenComplete((info, error) -> client.eventLoop().execute(() -> {
            probing = null;
            if (error != null) {
                LOG.warning("Server " + target + " (" + ChronusConfig.format(target.address()) + ") unreachable: " + error.getMessage());
                refused(target, target + " is offline. Try again later.");
            } else {
                connect(target, info);
            }
        }));
    }

    private void connect(ServerInfo target, BackendProbe.Result info) {
        if (!client.isActive() || pending != null) {
            return;
        }
        if (info.version() == null || (info.version() != version && info.version() != ProtocolVersion.SERVER)) {
            String runs = info.version() != null ? "Minecraft " + info.version().displayName() : "a Minecraft version Chronus does not know";
            refused(target, target + " runs " + runs + "; join with that version to play there.");
            return;
        }
        LOG.info(logName + (current == null ? " connecting to " : " switching " + current.server() + " -> ") + target);
        start(new ServerConnection(this, target, info, false));
    }

    /** Opens the connection, after {@code delayMillis}, as the pending one; refused if no login comes in time. */
    private void start(ServerConnection connection) {
        start(connection, 0);
    }

    private void start(ServerConnection connection, long delayMillis) {
        pending = connection;
        if (delayMillis > 0) {
            client.eventLoop().schedule(() -> {
                if (pending == connection && client.isActive()) {
                    BackendConnector.open(this, connection);
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
        } else {
            BackendConnector.open(this, connection); // may fail at once; then pending is cleared again
        }
        client.eventLoop().schedule(() -> {
            if (pending == connection) {
                refusedBeforeLogin(connection, "The server did not answer in time.");
            }
        }, delayMillis + TimeUnit.SECONDS.toMillis(JOIN_TIMEOUT_SECONDS), TimeUnit.MILLISECONDS);
    }

    /**
     * The server dropped the connection at once, right after another one to it: its connection
     * throttle (see {@link ConnectionThrottle}). Tries once more when the throttle has passed.
     */
    void throttled(ServerConnection connection) {
        if (connection != pending) {
            return;
        }
        ConnectionThrottle.throttled(connection.server());
        connection.leave();
        start(connection.retry(), ConnectionThrottle.waitMillis(connection.server()));
    }

    /** The backend connection could not be opened (offline, refused). */
    void connectFailed(ServerConnection connection, String reason) {
        if (connection == pending) {
            pending = null;
        }
        BackendProbe.forget(connection.server());
        refused(connection.server(), reason);
    }

    /**
     * A server sent its login: move the player onto it, once the old server has read every
     * client byte sent to it (see the class comment). Takes over {@code loginPacket}.
     */
    void loggedIn(ServerConnection connection, ByteBuf loginPacket) {
        if (connection != pending) {
            loginPacket.release();
            return;
        }
        if (inWorld && current != null && current.rawClient() && !current.drained()) {
            pendingLogin = loginPacket; // see consumed()
            return;
        }
        moveTo(connection, loginPacket);
    }

    /** The bridge on a server reported a boundary of the client's stream. */
    void consumed(ServerConnection connection) {
        if (connection != current || !current.drained()) {
            return;
        }
        if (pendingLogin != null) {
            ByteBuf login = pendingLogin;
            pendingLogin = null;
            moveTo(pending, login);
        } else {
            if (registerPending) {
                registerPending = false;
                current.toServer(ServerPackets.customPayload(client.alloc(), "REGISTER", CHANNEL));
            }
            for (String line : checksPending) {
                current.toServer(ServerPackets.customPayload(client.alloc(), CHANNEL, "check " + line));
            }
            checksPending.clear();
            sendWaiting();
        }
    }

    /**
     * Sends a plugin message on {@link #CHANNEL} to {@code to}, as if the client sent it. Into a
     * client stream that goes to the server unchanged (the bridge) only at a boundary: now if the
     * server has read everything, else at the next one it reports. {@code sent} (may be null)
     * runs once it is out.
     */
    void toServerAtBoundary(ServerConnection to, String data, Runnable sent) {
        if (to.rawClient() && to == current && (!to.drained() || !waiting.isEmpty())) {
            waiting.add(new Waiting(to, data, sent));
            return;
        }
        to.toServer(ServerPackets.customPayload(client.alloc(), CHANNEL, data));
        if (sent != null) {
            sent.run();
        }
    }

    /** The messages that waited for a boundary (see {@link #toServerAtBoundary}); only those for the current server. */
    private void sendWaiting() {
        List<Waiting> out = List.copyOf(waiting);
        waiting.clear();
        for (Waiting message : out) {
            if (message.to() == current) {
                current.toServer(ServerPackets.customPayload(client.alloc(), CHANNEL, message.data()));
                if (message.sent() != null) {
                    message.sent().run();
                }
            }
        }
    }

    /**
     * Tells ChronusCore on the current server whether the player is logged in as staff:
     * "&lt;key&gt; state &lt;login required 0/1&gt; &lt;seconds left&gt; &lt;has a password 0/1&gt;". Only
     * for a staff member there; the key (see {@link ServerConnection#coreKey}) shows it comes
     * from Chronus, as a client cannot know it.
     */
    void sendStaffState() {
        ServerConnection to = current;
        if (to == null || to.coreKey() == null || !to.staff()) {
            return;
        }
        toServerAtBoundary(to, to.coreKey() + " state " + (staff.required() ? 1 : 0) + " " + staff.secondsLeft()
                + " " + (staff.registered() ? 1 : 0), null);
    }

    private void moveTo(ServerConnection connection, ByteBuf loginPacket) {
        ServerPackets.ServerLogin info;
        try {
            info = ServerPackets.ServerLogin.read(loginPacket, connection.version());
        } catch (RuntimeException e) {
            loginPacket.release(); // a login that cannot be read: the join fails (see exceptionCaught)
            throw e;
        }
        ServerConnection old = current;
        pending = null;
        current = connection;
        waiting.clear(); // they were for the old server
        staff.serverChanged();
        // Lets plugins on the server send us plugin messages for this player (Bukkit only sends on
        // channels the "client" registered). Into the client's stream only at a boundary: when
        // Chronus frames the client, between any two packets; with the bridge, once it reports one.
        registerPending = connection.rawClient();
        checksPending.clear();
        if (!registerPending) {
            connection.toServer(ServerPackets.customPayload(client.alloc(), "REGISTER", CHANNEL));
        }
        if (!inWorld) {
            if (attached != connection) {
                connection.attachClient();
            }
            connection.clientLoggedIn();
            connection.toClient(loginPacket);
        } else {
            connection.attachClient();
            for (String name : tabList) {
                connection.toClient(ServerPackets.removeFromTabList(client.alloc(), name));
            }
            connection.toClient(loginPacket);
            int other = info.dimension() == 0 ? -1 : 0;
            connection.toClient(ServerPackets.respawn(client.alloc(), other, info));
            connection.toClient(ServerPackets.respawn(client.alloc(), info.dimension(), info));
        }
        if (old != null) {
            old.leave();
        }
        client.flush();
        tabList.clear();
        inWorld = true;
        arrived = System.nanoTime();
        LOG.info(logName + " is on " + connection.server());
        if (arrivalNotice != null) {
            message(arrivalNotice);
            arrivalNotice = null;
        }
        connection.release(); // what the server sent after its login, now that the login is through
    }

    /** A server refused the player before its login (a kick, or its connection closed). */
    /**
     * A server Chronus found without the bridge sent a Forge handshake before its login: it was
     * probably checked while it was starting, before the bridge was loaded. Nothing has gone
     * wrong yet, so the join is dropped, the server checked again and joined anew. Once per
     * server per player; returns false if it does not take over (the join then goes on as it is).
     */
    boolean forgeWithoutBridge(ServerConnection connection) {
        ServerInfo target = connection.server();
        if (connection != pending || !bridgeRechecked.add(target.name())) {
            return false;
        }
        LOG.info("Server " + target + " sent a Forge handshake, but had no ChronusBridge when it was checked: checking again");
        pending = null;
        if (connection == attached && !inWorld) {
            attached = null;
        }
        connection.leave();
        int request = requests;
        BackendProbe.recheckBridge(client.eventLoop(), target, connection.info()).whenComplete((info, error) -> client.eventLoop().execute(() -> {
            if (request != requests) {
                return; // the player asked for another server meanwhile
            }
            if (error != null) {
                BackendProbe.forget(target);
                refused(target, target + " is offline. Try again later.");
            } else {
                connect(target, info);
            }
        }));
        return true;
    }

    void refusedBeforeLogin(ServerConnection connection, String reason) {
        if (connection == pending) {
            pending = null;
            if (pendingLogin != null) {
                pendingLogin.release();
                pendingLogin = null;
            }
        }
        if (connection == attached && !inWorld) {
            attached = null;
        }
        connection.leave();
        refused(connection.server(), reason);
    }

    private void refused(ServerInfo server, String reason) {
        LOG.info(logName + " could not join " + server + ": " + LogText.clean(reason));
        if (current != null) {
            message("§cCould not connect to " + server + ": " + reason);
        } else if (inWorld && !server.equals(config.defaultServer())) {
            arrivalNotice = "§cCould not connect to " + server + ": " + reason;
            connect(config.defaultServer());
        } else {
            // First join, or the default server itself refused: nowhere left to go.
            Disconnect.send(client, reason);
        }
    }

    /** The server the player is on kicked them, or its connection was lost. */
    void lost(ServerConnection connection, String reason) {
        if (connection != current) {
            return;
        }
        current = null;
        attached = null;
        connection.leave();
        LOG.info(logName + " left " + connection.server() + ": " + LogText.clean(reason));
        if (pendingLogin != null) {
            // A switch was waiting for the old server to read the last bytes: it is gone, so go now.
            ByteBuf login = pendingLogin;
            pendingLogin = null;
            moveTo(pending, login);
            return;
        }
        if (connection.server().equals(config.defaultServer())) {
            Disconnect.send(client, reason);
            return;
        }
        arrivalNotice = "§cYou were moved from " + connection.server() + ": " + reason;
        if (pending == null) {
            connect(config.defaultServer());
        }
    }

    /** The client left: close every backend connection and free what is held for them. */
    private void clientClosed() {
        if (current != null) {
            current.leave();
        }
        if (pending != null) {
            pending.leave();
        }
        current = null;
        pending = null;
        attached = null;
        if (pendingLogin != null) {
            pendingLogin.release();
            pendingLogin = null;
        }
        waiting.clear();
        staff.left();
        join.release();
    }

    /** A Forge handshake packet the bridge on {@code from} took out: it is for the server being joined. */
    void forward(ServerConnection from, ByteBuf packet) {
        if (pending != null && pending.backend() != null && pending.backend().isActive()) {
            pending.toServer(packet);
        } else {
            LOG.fine(() -> "Dropped a Forge handshake packet from " + logName + " on " + from.server() + ": no switch under way");
            packet.release();
        }
    }

    // ---------------------------------------------------------------- commands

    /**
     * A plugin message on {@link #CHANNEL} from a backend: "connect &lt;server&gt;"; "guard" (the
     * server checks the permission for /server: Chronus sends it each /server line as
     * "check &lt;line&gt;"); "run &lt;line&gt;" (the player may: carry out that /server line).
     */
    void pluginMessage(ServerConnection from, String data) {
        if (data.equals("guard")) {
            from.guard();
            return;
        }
        if (data.startsWith("core ")) {
            // ChronusCore: "core <version> <key>". The key comes from the server and never reaches
            // the client, so messages that start with it are Chronus's (see sendStaffState).
            String[] parts = data.split(" ");
            if (parts.length == 3 && parts[1].equals("1") && parts[2].matches("[0-9a-f]{32}")) {
                from.core(parts[2]);
            } else {
                LOG.warning(from.server() + " has a ChronusCore that this Chronus does not know ('" + LogText.clean(data)
                        + "'): update the one that is older");
            }
            return;
        }
        if (data.equals("staff") || data.equals("staff reset") || data.equals("notstaff")) {
            boolean isStaff = !data.equals("notstaff");
            from.staff(isStaff, data.equals("staff reset"));
            if (from == current && isStaff) {
                sendStaffState();
                staff.staffHere();
            }
            return;
        }
        if (data.startsWith("run ")) {
            if (from == current && !run(data.substring(4))) {
                message(USAGE);
            }
            return;
        }
        String[] words = data.trim().split("\\s+");
        if (words.length == 2 && words[0].equals("connect")) {
            ServerInfo target = config.servers().get(words[1]);
            if (target == null) {
                LOG.warning(from.server() + " asked to send " + logName + " to unknown server '" + LogText.clean(words[1]) + "'");
                message("§cThere is no server called " + words[1] + ".");
                return;
            }
            connect(target);
            return;
        }
        LOG.warning(from.server() + " sent an unknown " + CHANNEL + " message for " + logName + ": '" + LogText.clean(data) + "'");
    }

    /**
     * A chat line the bridge on a server took out (it never reaches the server): a Chronus command,
     * or the answer to a password prompt (see {@link StaffLogin}).
     */
    void bridgeCommand(ServerConnection from, String line) {
        if (command(line)) {
            return;
        }
        String first = line.trim().split("\\s+")[0].toLowerCase();
        if (first.equals("/server") || first.equals("/hub") || first.equals("/staff")) {
            message(USAGE);
        } else {
            // Taken out for a prompt that has ended meanwhile: it may be a password, so it is not
            // passed on as chat.
            message("§cThat line was not sent: the password prompt had ended.");
        }
    }

    private static final String USAGE = "§cUsage: /server [name], /hub, /staff";

    /**
     * A chat line from the player. Returns true if it was a Chronus command, which the server
     * then never sees: {@code /server}, {@code /server <name>} and {@code /hub}. On a server that
     * guards /server, a /server line goes to the server's permission check first. A line longer
     * than {@code commands.max-length} (chronus_advanced.toml) is no command: it goes to the
     * server as the chat it is.
     */
    boolean command(String line) {
        if (staff.prompting()) {
            staff.answer(line); // the answer to a password prompt goes nowhere else
            return true;
        }
        if (line.length() > config.advanced().commands().maxLength()) {
            return false;
        }
        if (!line.trim().split("\\s+")[0].equalsIgnoreCase("/server") || current == null) {
            return run(line);
        }
        if (current.guarded()) {
            if (current.rawClient()) {
                if (checksPending.size() >= MAX_CHECKS_PENDING) {
                    checksPending.remove(0); // only the newest lines matter; the list must not grow
                }
                checksPending.add(line.trim());
            } else {
                current.toServer(ServerPackets.customPayload(client.alloc(), CHANNEL, "check " + line.trim()));
            }
            return true;
        }
        if (config.advanced().commands().guardedServers().contains(current.server().name())) {
            // The server checks who may use /server, but has not said so yet (just after the join):
            // without the check, everyone could switch in that moment.
            if (System.nanoTime() - arrived > TimeUnit.SECONDS.toNanos(10) && UNGUARDED_WARNED.add(current.server().name())) {
                LOG.warning("Server " + current.server() + " is in commands.guarded-servers (" + AdvancedSettings.FILE
                        + "), but does not check /server: is ChronusPortals installed there? /server is refused there until it does");
            }
            message("§c/server is not available here yet. Try again in a moment.");
            return true;
        }
        return run(line);
    }

    /**
     * Whether a typed /server or /hub must wait ({@code commands.server-cooldown-ms}); tells the
     * player so. Portals and being sent back after a kick do not come through here.
     */
    private boolean coolingDown() {
        long now = System.nanoTime();
        long cooldown = TimeUnit.MILLISECONDS.toNanos(config.advanced().commands().serverCooldownMillis());
        if (lastTyped != 0 && now - lastTyped < cooldown) {
            message("§cWait a moment before switching again.");
            return true;
        }
        lastTyped = now;
        return false;
    }

    /** Carries out a Chronus command; false if the line is none. */
    private boolean run(String line) {
        String[] words = line.trim().split("\\s+");
        switch (words[0].toLowerCase()) {
            case "/hub" -> {
                if (words.length != 1) {
                    return false;
                }
                if (!coolingDown()) {
                    connect(config.defaultServer());
                }
                return true;
            }
            case "/staff" -> {
                staff.command(words);
                return true;
            }
            case "/server" -> {
                if (words.length == 1) {
                    message("§eServers: §f" + String.join(", ", config.servers().keySet())
                            + (current != null ? "§e. You are on §f" + current.server() + "§e." : ""));
                    return true;
                }
                if (words.length != 2) {
                    return false;
                }
                ServerInfo target = config.servers().get(words[1].toLowerCase());
                if (target == null) {
                    message("§cThere is no server called " + words[1] + ".");
                } else if (!coolingDown()) {
                    connect(target);
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /** A chat line to the player, through the server they are on (so it is translated for them). */
    void message(String text) {
        if (current != null) {
            current.toClient(ServerPackets.chat(client.alloc(), current.version(), text));
            client.flush();
        }
    }
}
