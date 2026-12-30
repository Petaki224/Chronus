package chronus.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;

import java.util.concurrent.TimeUnit;

/**
 * Sends a disconnect ("kick") to a legacy client. The client shows the reason on its screen.
 *
 * <p>The packet layout is the same in every pre-netty version, so this works for any
 * client Chronus receives, including versions it does not support yet.
 */
public final class Disconnect {

    /** Legacy clients cut off longer reasons, so keep messages short. */
    private static final int MAX_REASON_LENGTH = 100;

    /** A client that does not take the kick within this time is closed anyway. */
    private static final int CLOSE_SECONDS = 5;

    private Disconnect() {
    }

    /**
     * Writes the disconnect packet and closes the connection once it has been sent, or after
     * {@link #CLOSE_SECONDS} if the client does not take it (it stopped reading).
     */
    public static void send(Channel channel, String reason) {
        String text = reason.length() > MAX_REASON_LENGTH ? reason.substring(0, MAX_REASON_LENGTH) : reason;

        ByteBuf packet = channel.alloc().buffer(1 + Short.BYTES + text.length() * Character.BYTES);
        packet.writeByte(PacketIds.DISCONNECT);
        LegacyStrings.write(packet, text);

        channel.writeAndFlush(packet).addListener(ChannelFutureListener.CLOSE);
        channel.eventLoop().schedule(() -> {
            channel.close();
        }, CLOSE_SECONDS, TimeUnit.SECONDS);
    }
}
