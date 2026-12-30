package chronus.network;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.concurrent.ScheduledFuture;

import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Closes a player's connection that stops taking data. Data for such a client piles up in
 * Chronus, and the connection would otherwise stay open (with its server connection, session
 * and buffers) for as long as the client keeps it open.
 *
 * <p>It counts the writes that have not reached the network yet: if there are some and none has
 * gone out for {@code stall-seconds} (chronus_advanced.toml), the client is stalled. A quiet
 * connection, with nothing to send, is not: a slow server or a long switch does not close it.
 */
final class StallWatch extends ChannelDuplexHandler {

    static final String NAME = "chronus-stall-watch";

    private static final Logger LOG = Logger.getLogger(StallWatch.class.getName());

    private static final int CHECK_SECONDS = 5;

    private final long stallNanos;
    private final String player;
    /** Writes not done yet, and when the last one was done (or the first of them was made). */
    private int pending;
    private long lastProgress = System.nanoTime();
    private ScheduledFuture<?> check;

    StallWatch(int stallSeconds, String player) {
        this.stallNanos = TimeUnit.SECONDS.toNanos(stallSeconds);
        this.player = player;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        check = ctx.executor().scheduleAtFixedRate(() -> check(ctx), CHECK_SECONDS, CHECK_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        check.cancel(false);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        check.cancel(false);
        ctx.fireChannelInactive();
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        if (pending++ == 0) {
            lastProgress = System.nanoTime();
        }
        ChannelPromise counted = promise.unvoid();
        counted.addListener(future -> {
            pending--;
            lastProgress = System.nanoTime();
        });
        ctx.write(msg, counted);
    }

    private void check(ChannelHandlerContext ctx) {
        if (pending > 0 && System.nanoTime() - lastProgress > stallNanos) {
            LOG.info(player + " stopped taking data for " + TimeUnit.NANOSECONDS.toSeconds(stallNanos) + " s: closing the connection");
            check.cancel(false);
            ctx.channel().close();
        }
    }
}
