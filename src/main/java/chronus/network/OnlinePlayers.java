package chronus.network;

import io.netty.channel.Channel;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts the players connected through Chronus, for the server list. A player counts from
 * the moment they are handed to the hub until their connection closes.
 */
final class OnlinePlayers {

    private final AtomicInteger count = new AtomicInteger();

    /** Counts this player until their connection closes. */
    void add(Channel client) {
        count.incrementAndGet();
        client.closeFuture().addListener(future -> count.decrementAndGet());
    }

    int count() {
        return count.get();
    }
}
