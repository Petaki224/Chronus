package chronus.auth;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Accepts every player without checking. Only for local testing: anyone can then join
 * with any name, including the names of staff members. The UUID is the offline one of the
 * name ({@link Authenticator#offlineUuid}).
 */
final class OfflineAuthenticator implements Authenticator {

    /** "-" tells a legacy client that the server does not authenticate. */
    @Override
    public String newServerId() {
        return "-";
    }

    @Override
    public CompletableFuture<UUID> verify(String username, String serverId) {
        return CompletableFuture.completedFuture(Authenticator.offlineUuid(username));
    }

    @Override
    public boolean asksMojang() {
        return false;
    }
}
