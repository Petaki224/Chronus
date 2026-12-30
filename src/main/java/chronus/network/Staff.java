package chronus.network;

import chronus.config.AdvancedSettings;
import chronus.config.ChronusConfig;
import chronus.players.PlayerNames;
import chronus.staff.StaffPasswords;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * What the staff logins of all players share: the passwords, the wrong-password counts, and who
 * is online (for {@code /staff resetpass}). One per Chronus; each player's login is a
 * {@link StaffLogin}.
 *
 * <p>Hashing a password takes a moment on purpose (see {@link StaffPasswords}), so it runs on a
 * thread of its own, never on a network thread.
 */
final class Staff {

    private static final Logger LOG = Logger.getLogger(Staff.class.getName());

    private final ChronusConfig.Staff settings;
    private final AdvancedSettings.Staff limits;
    private final StaffPasswords passwords;
    private final PlayerNames names;
    private final Map<UUID, StaffLogin> online = new ConcurrentHashMap<>();
    private final Map<UUID, Attempts> attempts = new ConcurrentHashMap<>();
    private final ExecutorService hashing = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "chronus-staff");
        thread.setDaemon(true);
        return thread;
    });

    /** Wrong passwords in a row, and until when /staff login is refused (System.nanoTime; 0: not locked). */
    private record Attempts(int wrong, long lockedUntil) {
    }

    Staff(ChronusConfig.Staff settings, AdvancedSettings.Staff limits, StaffPasswords passwords, PlayerNames names) {
        this.settings = settings;
        this.limits = limits;
        this.passwords = passwords;
        this.names = names;
    }

    ChronusConfig.Staff settings() {
        return settings;
    }

    AdvancedSettings.Staff limits() {
        return limits;
    }

    StaffPasswords passwords() {
        return passwords;
    }

    /** Runs slow work (hashing) off the network threads. */
    void hash(Runnable work) {
        hashing.execute(work);
    }

    void joined(UUID uuid, StaffLogin login) {
        online.put(uuid, login);
    }

    void left(UUID uuid, StaffLogin login) {
        online.remove(uuid, login);
    }

    /** Nanoseconds until /staff login is allowed again for this account; 0 if it is allowed now. */
    long lockedFor(UUID uuid) {
        Attempts state = attempts.get(uuid);
        if (state == null || state.lockedUntil() == 0) {
            return 0;
        }
        long left = state.lockedUntil() - System.nanoTime();
        if (left <= 0) {
            attempts.remove(uuid, state);
            return 0;
        }
        return left;
    }

    /** Counts a wrong password; returns true if the account is locked now. */
    boolean wrong(UUID uuid) {
        Attempts state = attempts.compute(uuid, (key, old) -> {
            int wrong = (old == null || old.lockedUntil() != 0 ? 0 : old.wrong()) + 1;
            long locked = wrong >= limits.maxAttempts()
                    ? System.nanoTime() + TimeUnit.MINUTES.toNanos(limits.lockoutMinutes()) : 0;
            return new Attempts(wrong, locked);
        });
        return state.lockedUntil() != 0;
    }

    /** A right password: the count starts again. */
    void right(UUID uuid) {
        attempts.remove(uuid);
    }

    /**
     * Clears the staff password of the player called {@code name} (current or server name), so they
     * must {@code /staff register} again; ends their login if they are online.
     *
     * @param by who asks, for the log ("the console", or a player's name)
     * @return what to tell the one who asked
     */
    String resetPassword(String name, String by) {
        PlayerNames.Entry player = names.find(name);
        if (player == null) {
            return "No player called " + name + " has joined through Chronus.";
        }
        boolean had = passwords.remove(player.uuid());
        attempts.remove(player.uuid());
        if (had) {
            LOG.info(LogText.clean(by) + " reset the staff password of " + LogText.clean(player.lastName()) + " (" + player.uuid() + ")");
        }
        StaffLogin login = online.get(player.uuid());
        if (login != null) {
            login.passwordReset();
        }
        if (!had) {
            return player.lastName() + " has no staff password.";
        }
        return "The staff password of " + player.lastName() + " is reset: they must set a new one with /staff register.";
    }
}
