package chronus.network;

import chronus.protocol.ProtocolVersion;
import io.netty.util.concurrent.ScheduledFuture;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * One player's staff login: {@code /staff login}, {@code register}, {@code logout} and
 * {@code resetpass}, the password prompt, and how long the login lasts.
 *
 * <p>Who is staff, and what staff may do, is decided on the server: ChronusCore there tells
 * Chronus (see {@link ServerConnection#coreKey}) and keeps a staff member to the rights of a
 * regular player until Chronus says they are logged in. The login holds for the whole visit, on
 * every server, until it runs out, {@code /staff logout}, or the password is reset.
 *
 * <p>The password prompt: after {@code /staff login} the player's next chat line is the
 * password. It never reaches a server, a log or other players. Chronus takes it out itself when
 * it reads the client's packets; on a server where the client's bytes go through unchanged
 * (ChronusBridge), Chronus first asks the bridge to take out the next chat line ({@link #CAPTURE}).
 *
 * <p>Everything here runs on the client's event loop, except the hashing ({@link Staff#hash}).
 */
final class StaffLogin {

    private static final Logger LOG = Logger.getLogger(StaffLogin.class.getName());

    /** To the bridge, on {@link PlayerSession#CHANNEL}: take out the client's next chat line for Chronus. */
    static final String CAPTURE = "capture";
    /** To the bridge: the next chat line goes to the server again. */
    static final String NO_CAPTURE = "nocapture";

    /** The bridge link version that knows {@link #CAPTURE} and /staff. */
    static final int BRIDGE_WITH_CAPTURE = 2;

    private enum Prompt { NONE, LOGIN, REGISTER, CONFIRM }

    private final PlayerSession session;
    private final Staff staff;
    private final UUID uuid;
    private final String logName;

    /** Until when the player is logged in as staff (System.nanoTime); 0 if not. */
    private long until;
    private ScheduledFuture<?> expiry;
    private Prompt prompt = Prompt.NONE;
    /** Counts prompts, so the timeout of an old one does nothing. */
    private int prompts;
    private ScheduledFuture<?> promptTimeout;
    /** The password typed first at /staff register, until it is typed again. */
    private char[] first;
    /** A password is being hashed: no second one meanwhile. */
    private boolean busy;
    /** Whether the player was told once this visit to set a password. */
    private boolean toldToRegister;

    StaffLogin(PlayerSession session, Staff staff, UUID uuid) {
        this.session = session;
        this.staff = staff;
        this.uuid = uuid;
        this.logName = session.logName();
    }

    /** Whether staff on this player's version must log in (staff.legacy-clients / staff.newer-clients). */
    boolean required() {
        return staff.settings().required(session.version() == ProtocolVersion.V1_2_5);
    }

    boolean loggedIn() {
        return until != 0 && until - System.nanoTime() > 0;
    }

    /** Seconds the login still lasts; 0 if not logged in. */
    long secondsLeft() {
        if (!loggedIn()) {
            return 0;
        }
        return Math.max(1, TimeUnit.NANOSECONDS.toSeconds(until - System.nanoTime()));
    }

    boolean registered() {
        return staff.passwords().has(uuid);
    }

    /** Whether the next chat line is the answer to a prompt. */
    boolean prompting() {
        return prompt != Prompt.NONE;
    }

    // ---------------------------------------------------------------- what the server says

    /** ChronusCore on the current server says this player is staff there. */
    void staffHere() {
        if (required() && !registered() && !toldToRegister) {
            toldToRegister = true;
            session.message("§eYou are staff here: set your staff password with §f/staff register§e.");
        }
    }

    // ---------------------------------------------------------------- commands

    /** {@code /staff ...}: {@code words[0]} is "/staff". */
    void command(String[] words) {
        String sub = words.length > 1 ? words[1].toLowerCase() : "";
        switch (sub) {
            case "login" -> {
                if (words.length == 2) {
                    login();
                } else {
                    usage();
                }
            }
            case "register" -> {
                if (words.length == 2) {
                    register();
                } else {
                    usage();
                }
            }
            case "logout" -> {
                if (words.length != 2) {
                    usage();
                } else if (loggedIn()) {
                    end("§eYou are logged out as staff.");
                } else {
                    session.message("§eYou are not logged in as staff.");
                }
            }
            case "resetpass" -> {
                if (words.length == 3) {
                    resetPassword(words[2]);
                } else {
                    session.message("§cUsage: /staff resetpass <player>");
                }
            }
            default -> status();
        }
    }

    private void usage() {
        session.message("§cUsage: /staff login, /staff register, /staff logout, /staff resetpass <player>");
    }

    private void status() {
        if (loggedIn()) {
            session.message("§eLogged in as staff for " + minutes(secondsLeft()) + " more. §f/staff logout§e ends it.");
        } else {
            usage();
        }
    }

    /** Whether the player is staff on the current server and must log in; tells them why not. */
    private boolean staffWithLogin() {
        ServerConnection current = session.current();
        if (!required()) {
            session.message("§eStaff on your Minecraft version do not need to log in on this network.");
            return false;
        }
        if (current == null || current.coreKey() == null) {
            session.message("§cThis server has no ChronusCore: there is no staff login here.");
            return false;
        }
        if (!current.staff()) {
            session.message("§cYou are not staff on this server.");
            return false;
        }
        return true;
    }

    private void login() {
        if (!staffWithLogin() || busy) {
            return;
        }
        if (!registered()) {
            session.message("§cSet your staff password first: §f/staff register");
            return;
        }
        if (loggedIn()) {
            status();
            return;
        }
        long locked = staff.lockedFor(uuid);
        if (locked > 0) {
            session.message("§cToo many wrong passwords. Try again in " + minutes(TimeUnit.NANOSECONDS.toSeconds(locked)) + ".");
            return;
        }
        ask(Prompt.LOGIN, "§eType your staff password in chat. Nobody else sees it.");
    }

    private void register() {
        if (!staffWithLogin() || busy) {
            return;
        }
        if (registered()) {
            session.message("§cYou have a staff password already. To set a new one, ask for §f/staff resetpass§c.");
            return;
        }
        ask(Prompt.REGISTER, "§eType your new staff password in chat (at least " + staff.settings().minPasswordLength()
                + " characters). Nobody else sees it.");
    }

    private void resetPassword(String name) {
        ServerConnection current = session.current();
        boolean allowed = current != null && current.coreKey() != null && current.canReset() && (loggedIn() || !required());
        if (!allowed) {
            session.message(current != null && current.canReset() && !loggedIn()
                    ? "§cLog in first: §f/staff login" : "§cYou may not reset staff passwords.");
            return;
        }
        session.message("§e" + staff.resetPassword(name, session.username()));
    }

    // ---------------------------------------------------------------- the prompt

    /** Starts a prompt: the next chat line is the answer. */
    private void ask(Prompt kind, String question) {
        ServerConnection current = session.current();
        if (current == null) {
            return;
        }
        if (current.rawClient() && current.bridgeVersion() < BRIDGE_WITH_CAPTURE) {
            // The bridge would hand the password to the server as chat: no prompt there.
            session.message("§cThe ChronusBridge on this server is too old for /staff: it must be updated first.");
            LOG.warning("Server " + current.server() + " has an old ChronusBridge: /staff does not work there until it is updated");
            return;
        }
        prompt = kind;
        int number = ++prompts;
        if (promptTimeout != null) {
            promptTimeout.cancel(false);
        }
        promptTimeout = session.client().eventLoop().schedule(() -> {
            if (prompts == number && prompting()) {
                stopPrompt();
                session.message("§cNo password came in time.");
            }
        }, staff.limits().promptSeconds(), TimeUnit.SECONDS);
        if (current.rawClient()) {
            // The question only once the bridge takes out the answer.
            session.toServerAtBoundary(current, CAPTURE, () -> session.message(question));
        } else {
            session.message(question);
        }
    }

    /** Ends the prompt; a bridge that still waits for a chat line stops waiting. */
    private void stopPrompt() {
        boolean wasPrompting = prompting();
        prompt = Prompt.NONE;
        clearFirst();
        if (promptTimeout != null) {
            promptTimeout.cancel(false);
            promptTimeout = null;
        }
        ServerConnection current = session.current();
        if (wasPrompting && current != null && current.rawClient()) {
            session.toServerAtBoundary(current, NO_CAPTURE, null);
        }
    }

    /** A chat line while {@link #prompting()}: the answer. It goes nowhere else. */
    void answer(String line) {
        Prompt kind = prompt;
        prompt = Prompt.NONE; // the bridge took out this one line only
        if (promptTimeout != null) {
            promptTimeout.cancel(false);
            promptTimeout = null;
        }
        if (line.startsWith("/")) {
            clearFirst();
            session.message("§eStopped. Type the command again.");
            return;
        }
        char[] password = line.toCharArray();
        switch (kind) {
            case LOGIN -> check(password);
            case REGISTER -> {
                if (password.length < staff.settings().minPasswordLength()) {
                    Arrays.fill(password, '\0');
                    session.message("§cThe password must have at least " + staff.settings().minPasswordLength() + " characters.");
                    return;
                }
                first = password;
                ask(Prompt.CONFIRM, "§eType the same password again.");
            }
            case CONFIRM -> {
                boolean same = Arrays.equals(first, password);
                clearFirst();
                if (!same) {
                    Arrays.fill(password, '\0');
                    session.message("§cThe two passwords differ. Start again with §f/staff register§c.");
                    return;
                }
                save(password);
            }
            default -> Arrays.fill(password, '\0');
        }
    }

    private void check(char[] password) {
        busy = true;
        staff.hash(() -> {
            boolean right = staff.passwords().matches(uuid, password);
            Arrays.fill(password, '\0');
            session.client().eventLoop().execute(() -> {
                busy = false;
                if (!session.client().isActive()) {
                    return;
                }
                if (right) {
                    staff.right(uuid);
                    start();
                } else if (staff.wrong(uuid)) {
                    LOG.warning(logName + " typed a wrong staff password too often: /staff login is refused for "
                            + staff.limits().lockoutMinutes() + " minutes");
                    session.message("§cWrong password. Too many wrong passwords: try again in "
                            + staff.limits().lockoutMinutes() + " minutes.");
                } else {
                    LOG.warning(logName + " typed a wrong staff password");
                    session.message("§cWrong password.");
                }
            });
        });
    }

    private void save(char[] password) {
        busy = true;
        staff.hash(() -> {
            staff.passwords().set(uuid, password);
            Arrays.fill(password, '\0');
            session.client().eventLoop().execute(() -> {
                busy = false;
                LOG.info(logName + " set a staff password");
                session.message("§aYour staff password is set. Log in with §f/staff login§a.");
                session.sendStaffState();
            });
        });
    }

    private void clearFirst() {
        if (first != null) {
            Arrays.fill(first, '\0');
            first = null;
        }
    }

    // ---------------------------------------------------------------- the login itself

    private void start() {
        int minutes = staff.settings().sessionMinutes();
        until = System.nanoTime() + TimeUnit.MINUTES.toNanos(minutes);
        if (expiry != null) {
            expiry.cancel(false);
        }
        long due = until;
        expiry = session.client().eventLoop().schedule(() -> {
            if (until == due) {
                end("§eYour staff login has run out (" + minutes + " minutes). §f/staff login§e to go on.");
            }
        }, minutes, TimeUnit.MINUTES);
        LOG.info(logName + " logged in as staff for " + minutes + " minutes");
        session.message("§aLogged in as staff for " + minutes + " minutes. §f/staff logout§a ends it.");
        session.sendStaffState();
    }

    /** Ends the login (if any) and tells the player {@code why}. */
    private void end(String why) {
        boolean was = until != 0;
        until = 0;
        if (expiry != null) {
            expiry.cancel(false);
            expiry = null;
        }
        if (was) {
            LOG.info(logName + " is no longer logged in as staff");
        }
        session.message(why);
        session.sendStaffState();
    }

    /** {@code /staff resetpass} for this player, from anywhere: on this player's event loop. */
    void passwordReset() {
        session.client().eventLoop().execute(() -> {
            stopPrompt();
            toldToRegister = true;
            if (until != 0) {
                until = 0;
                if (expiry != null) {
                    expiry.cancel(false);
                    expiry = null;
                }
            }
            session.message("§eYour staff password was reset: set a new one with §f/staff register§e.");
            session.sendStaffState();
        });
    }

    /**
     * The player moved to another server during a prompt: the answer must not go there (that
     * server's bridge was not asked to take it out), so the prompt ends.
     */
    void serverChanged() {
        if (prompting()) {
            prompt = Prompt.NONE;
            clearFirst();
            if (promptTimeout != null) {
                promptTimeout.cancel(false);
                promptTimeout = null;
            }
            session.message("§cThe password prompt stopped: you changed server.");
        }
    }

    /** The player left. */
    void left() {
        clearFirst();
        if (expiry != null) {
            expiry.cancel(false);
        }
        if (promptTimeout != null) {
            promptTimeout.cancel(false);
        }
        staff.left(uuid, this);
    }

    private static String minutes(long seconds) {
        long minutes = Math.max(1, (seconds + 59) / 60);
        return minutes + (minutes == 1 ? " minute" : " minutes");
    }
}
