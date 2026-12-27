package chronus.protocol;

import io.netty.buffer.ByteBuf;

/**
 * The 1.2.5 handshake: the first packet a 1.2.5 client sends when it joins.
 *
 * <p>On the wire it is packet {@link PacketIds#HANDSHAKE} with a single string field,
 * {@code "username;host:port"} (the host part is what the player typed in the server list).
 * Very old clients send only the username, so host and port are optional.
 *
 * @param username the player's name
 * @param host     the host the player connected to, or an empty string if not sent
 * @param port     the port the player connected to, or -1 if not sent
 */
public record Handshake(String username, String host, int port) {

    /** Longest handshake string Chronus accepts (username + host + port, in characters). */
    public static final int MAX_LENGTH = 255;

    /**
     * Writes the server's handshake reply: packet {@link PacketIds#HANDSHAKE} with the
     * server id. A real id makes the client authenticate with Mojang; {@code "-"} means
     * the server does not authenticate.
     */
    public static void writeReply(ByteBuf out, String serverId) {
        out.writeByte(PacketIds.HANDSHAKE);
        LegacyStrings.write(out, serverId);
    }

    /** Parses the handshake string {@code "username;host:port"}. */
    public static Handshake parse(String raw) {
        int separator = raw.indexOf(';');
        if (separator < 0) {
            return new Handshake(raw, "", -1);
        }
        String username = raw.substring(0, separator);
        String address = raw.substring(separator + 1);

        int colon = address.lastIndexOf(':');
        if (colon < 0) {
            return new Handshake(username, address, -1);
        }
        try {
            return new Handshake(username, address.substring(0, colon), Integer.parseInt(address.substring(colon + 1)));
        } catch (NumberFormatException e) {
            return new Handshake(username, address, -1);
        }
    }
}
