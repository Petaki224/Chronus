package chronus.network;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The players connected through Chronus: counted for the server list, and kicked when Chronus
 * stops. A player counts from the moment they are handed to the hub until their connection
 * closes.
 */
final class OnlinePlayers {

    /** Set on a client channel once the player is logged in (see the login deadline in {@link ChronusServer}). */
    static final AttributeKey<Boolean> LOGGED_IN = AttributeKey.valueOf("chronus-logged-in");

    private final Set<Channel> channels = ConcurrentHashMap.newKeySet();

    /** Counts this player until their connection closes. */
    void add(Channel client) {
        client.attr(LOGGED_IN).set(Boolean.TRUE);
        channels.add(client);
        client.closeFuture().addListener(future -> channels.remove(client));
    }

    int count() {
        return channels.size();
    }

    /** The connections of the players online now. */
    List<Channel> channels() {
        return List.copyOf(channels);
    }
}
