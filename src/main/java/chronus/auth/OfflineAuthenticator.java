package chronus.auth;

import java.util.concurrent.CompletableFuture;

/**
 * Accepts every player without checking. Only for local testing: anyone can then join
 * with any name, including the names of staff members.
 */
final class OfflineAuthenticator implements Authenticator {

    /** "-" tells a legacy client that the server does not authenticate. */
    @Override
    public String newServerId() {
        return "-";
    }

    @Override
    public CompletableFuture<Boolean> verify(String username, String serverId) {
        return CompletableFuture.completedFuture(true);
    }
}
