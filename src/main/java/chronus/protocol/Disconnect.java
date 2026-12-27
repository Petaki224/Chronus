package chronus.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;

/**
 * Sends a disconnect ("kick") to a legacy client. The client shows the reason on its screen.
 *
 * <p>The packet layout is the same in every pre-netty version, so this works for any
 * client Chronus receives, including versions it does not support yet.
 */
public final class Disconnect {

    /** Legacy clients cut off longer reasons, so keep messages short. */
    private static final int MAX_REASON_LENGTH = 100;

    private Disconnect() {
    }

    /** Writes the disconnect packet and closes the connection once it has been sent. */
    public static void send(Channel channel, String reason) {
        String text = reason.length() > MAX_REASON_LENGTH ? reason.substring(0, MAX_REASON_LENGTH) : reason;

        ByteBuf packet = channel.alloc().buffer(1 + Short.BYTES + text.length() * Character.BYTES);
        packet.writeByte(PacketIds.DISCONNECT);
        LegacyStrings.write(packet, text);

        channel.writeAndFlush(packet).addListener(ChannelFutureListener.CLOSE);
    }
}
