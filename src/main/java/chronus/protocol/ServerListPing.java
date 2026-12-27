package chronus.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;

/**
 * The answer to a server list ping. Pre-netty clients ask with packet 0xFE and get the
 * answer as the reason of a kick (0xFF), in one of two formats:
 *
 * <pre>
 *   1.2.5 - 1.3:   motd §online§max
 *   1.4 - 1.6.4:   §1 \0 protocol \0 version \0 motd \0 online \0 max
 * </pre>
 *
 * A 1.2.5 - 1.3 client reads at most 100 characters, a newer one 256, so the motd is
 * shortened to fit. In the newer format the client compares the protocol number with its own:
 * equal shows the signal bars and enables the Join button, different shows the version text
 * in red and disables the button (Direct Connect still works).
 */
public final class ServerListPing {

    private ServerListPing() {
    }

    /**
     * Protocol field that makes any 1.4 - 1.5 client see its own protocol. They all ping
     * with the same bytes (0xFE 0x01), so Chronus cannot tell which version asks. The client
     * parses the field as {@code parseIntWithDefault(field, serverData.protocol)}, and a fresh
     * server entry starts at the client's own protocol (checked in the official 1.4.2 - 1.5.2
     * clients). A field that is not a number therefore leaves it at the client's own protocol.
     */
    public static final String CLIENT_PROTOCOL = "";

    /** Longest kick reason a 1.2.5 - 1.3 client accepts; newer clients accept 256. */
    private static final int LEGACY_MAX_LENGTH = 100;
    private static final int MODERN_MAX_LENGTH = 256;

    /** The answer for 1.2.5 and 1.3 clients. They split on §, so the motd loses its colour codes. */
    public static String legacy(String motd, int online, int max) {
        String counts = "§" + online + "§" + max;
        return fit(stripColours(motd), LEGACY_MAX_LENGTH - counts.length()) + counts;
    }

    /**
     * The answer for 1.4 and later.
     *
     * @param protocol the protocol field: the client's protocol number to show the server as
     *                 compatible, or {@link #CLIENT_PROTOCOL} when that number is not known
     * @param version  the version text, shown (in red) when the protocol differs
     */
    public static String modern(String protocol, String version, String motd, int online, int max) {
        String head = "§1\0" + protocol + "\0" + version + "\0";
        String counts = "\0" + online + "\0" + max;
        return head + fit(motd, MODERN_MAX_LENGTH - head.length() - counts.length()) + counts;
    }

    /** Sends the answer as a kick and closes the connection, as servers of that time did. */
    public static void send(Channel channel, String answer) {
        ByteBuf packet = channel.alloc().buffer();
        packet.writeByte(PacketIds.DISCONNECT);
        LegacyStrings.write(packet, answer);
        channel.writeAndFlush(packet).addListener(ChannelFutureListener.CLOSE);
    }

    private static String fit(String text, int length) {
        return text.length() <= length ? text : text.substring(0, Math.max(0, length));
    }

    /** Removes colour codes: § plus the character after it. */
    static String stripColours(String text) {
        return text.replaceAll("§.?", "");
    }
}
