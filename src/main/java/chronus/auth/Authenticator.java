package chronus.auth;

import java.util.concurrent.CompletableFuture;

/**
 * Checks that a player really owns the account name they join with.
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
     * @return completes with {@code true} if the player is verified, {@code false} if not;
     *         completes exceptionally if the authentication service could not be reached
     */
    CompletableFuture<Boolean> verify(String username, String serverId);

    /** Picks the authenticator for the configured mode. */
    static Authenticator forMode(boolean onlineMode) {
        return onlineMode ? new MojangAuthenticator() : new OfflineAuthenticator();
    }
}
