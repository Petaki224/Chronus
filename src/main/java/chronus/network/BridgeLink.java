package chronus.network;

import io.netty.buffer.ByteBuf;

/**
 * The link between Chronus and ChronusBridge, the server-side part for modded servers
 * (bridge/ in this repository; {@code chronus.bridge.core.Link} has the same constants:
 * change both together).
 *
 * <p>Pre-netty packets carry no length, so a proxy can only find where one ends by knowing
 * every packet, and mods add their own. On a server with the bridge, Chronus does not need
 * to: the server itself marks its packets.
 *
 * <pre>
 *   Chronus -> server:  GREETING (once), then the client's bytes unchanged
 *   server -> Chronus:  frames: varint length, byte type, data (length counts type + data)
 *     HELLO    byte bridge version; the first frame, as soon as the greeting is read
 *     PACKET   one whole packet the server sends to the client
 *     CONSUMED long: client bytes the server has read (after the greeting); a packet boundary.
 *              Right after the server's login packet, then after every packet it reads.
 *     COMMAND  UTF-8 chat line that is a Chronus command (/server, /hub, /staff), or a captured
 *              chat line (version 2); the server never saw it
 *     FORWARD  a client packet of the Forge handshake that arrived after this server's login:
 *              it belongs to the server the player is switching to
 * </pre>
 *
 * A server without the bridge reads 0xC7 as an unknown packet id and closes the connection,
 * which is how {@link BackendProbe} tells the two apart.
 */
final class BridgeLink {

    /**
     * The newest link version this Chronus speaks, and the oldest. The bridge says its own in HELLO.
     * 2 added: COMMAND also for /staff, and the capture of a chat line for a password prompt (a
     * client plugin message on "Chronus": "capture" takes out the next chat line as a COMMAND,
     * "nocapture" stops waiting for it; the bridge takes both out).
     */
    static final int VERSION = 2;
    static final int OLDEST_VERSION = 1;

    /** The greeting stays the one of version 1, so a bridge of any version knows it. */
    static final byte[] GREETING = {(byte) 0xC7, 'C', 'H', 'R', 'O', 'N', 'U', 'S', 1};

    static final int HELLO = 0;
    static final int PACKET = 1;
    static final int CONSUMED = 2;
    static final int COMMAND = 3;
    static final int FORWARD = 4;

    private BridgeLink() {
    }

    /** CONSUMED: the server has read this many client bytes, up to a packet boundary. */
    record Consumed(long total) {
    }

    /** COMMAND: a chat line the bridge took out for Chronus. */
    record Command(String line) {
    }

    /** FORWARD: a client Forge handshake packet for the server being joined. The receiver releases it. */
    record Forward(ByteBuf packet) {
    }
}
