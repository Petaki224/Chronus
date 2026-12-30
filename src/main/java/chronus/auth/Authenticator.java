package chronus.auth;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Checks that a player really owns the account name they join with, and gives their UUID.
 *
 * <p>Legacy authentication works with a <em>server id</em>, a random string the server
 * sends in its handshake reply:
 *
 * <ol>
 *   <li>Chronus sends the client a fresh server id ({@link #newServerId()}).</li>
 *   <li>The client tells Mojang "I am joining the server with this id" ({@code joinserver.jsp}).</li>
 *   <li>Chronus asks Mojang "did this player just join with this id?" ({@link #verify}).</li>
 * </ol>
 *
 * Only the real account owner can do step 2, because it needs the account's session token.
 */
public interface Authenticator {

    /** The server id to send in the handshake reply. */
    String newServerId();

    /**
     * Asks whether {@code username} has announced a join with {@code serverId}.
     *
     * @return completes with the player's UUID if they are verified, with {@code null} if not;
     *         completes exceptionally if the authentication service could not be reached
     */
    CompletableFuture<UUID> verify(String username, String serverId);

    /** Whether {@link #verify} asks Mojang (and so counts towards the limits on Mojang checks). */
    boolean asksMojang();

    /**
     * The UUID of a name in offline mode, the same one Minecraft servers use for offline
     * players: a name-based UUID of "OfflinePlayer:" and the name.
     */
    static UUID offlineUuid(String username) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Picks the authenticator for the configured mode.
     *
     * @param timeout how long to wait for Mojang's whole answer
     */
    static Authenticator forMode(boolean onlineMode, Duration timeout) {
        return onlineMode ? new MojangAuthenticator(timeout) : new OfflineAuthenticator();
    }
}
