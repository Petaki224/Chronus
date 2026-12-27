package chronus.protocol;

/**
 * Packet ids of the pre-netty protocol that Chronus needs to recognise.
 *
 * <p>Pre-netty packets have no length prefix: every packet is one id byte followed by
 * fields whose layout depends on the id and on the protocol version. These are the ids
 * used before a player is in game (handshake, login, ping, kick). The full packet layouts
 * per version are in the version classes, such as {@code chronus.protocol.v1_2_5.Protocol1_2_5}.
 */
public final class PacketIds {

    /** Client to server: login request, sent after the handshake (1.2.5, see {@link LoginRequest}). */
    public static final int LOGIN = 0x01;

    /**
     * Both directions: first packet of a join. From the client it carries the player's name;
     * the server answers with its server id (see {@link Handshake}). Layout differs between 1.2.5 and 1.3+.
     */
    public static final int HANDSHAKE = 0x02;

    /** Client to server: server list ping (followed by extra bytes from 1.4 on). */
    public static final int SERVER_LIST_PING = 0xFE;

    /** Both directions: disconnect with a reason string ("kick"). Same layout in every legacy version. */
    public static final int DISCONNECT = 0xFF;

    private PacketIds() {
    }
}
