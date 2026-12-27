package chronus.protocol;

import io.netty.buffer.ByteBuf;

/**
 * The 1.2.5 login request: the second packet of a join, sent by the client after the
 * server's handshake reply (and after the client announced its join to Mojang).
 *
 * <pre>
 *   0x01 | int protocol | string username | string level type
 *        | int mode | int dimension | byte difficulty | byte world height | byte max players
 * </pre>
 *
 * The client fills the last five fields with zeros; only the server's reply uses them.
 * Chronus needs just the protocol version and the username.
 *
 * @param protocolVersion the client's protocol number (29 for 1.2.4 - 1.2.5)
 * @param username        the name the client logs in with
 */
public record LoginRequest(int protocolVersion, String username) {

    /** Longest username and level type the 1.2.5 protocol allows. */
    private static final int MAX_STRING_LENGTH = 16;

    /** mode (int) + dimension (int) + difficulty, world height, max players (3 bytes). */
    private static final int TRAILING_BYTES = Integer.BYTES * 2 + 3;

    /**
     * Tries to read a login request, starting at the packet id.
     *
     * @return the request with the reader index just past the packet, or {@code null}
     *         (reader index unchanged) if the packet has not fully arrived yet
     */
    public static LoginRequest tryRead(ByteBuf in) {
        int start = in.readerIndex();
        if (in.readableBytes() < 1 + Integer.BYTES) {
            return null;
        }
        in.skipBytes(1); // packet id
        int protocol = in.readInt();

        String username = LegacyStrings.tryRead(in, MAX_STRING_LENGTH);
        String levelType = username == null ? null : LegacyStrings.tryRead(in, MAX_STRING_LENGTH);
        if (levelType == null || in.readableBytes() < TRAILING_BYTES) {
            in.readerIndex(start);
            return null;
        }
        in.skipBytes(TRAILING_BYTES);
        return new LoginRequest(protocol, username);
    }
}
