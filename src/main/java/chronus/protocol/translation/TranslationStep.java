package chronus.protocol.translation;

import io.netty.buffer.ByteBuf;

import java.util.List;

/**
 * Translates packets between two neighbouring protocol versions: a newer one (spoken
 * towards the client) and the one just before it (spoken towards the server).
 *
 * <p>Steps are chained: a 1.6.4 client goes through 1.6 -> 1.5 -> 1.4.6 -> ... -> 1.2.5, one
 * step per protocol change, until it reaches the 1.2.5 hub. Each step only knows about
 * the changes of its own version, so every version is translated in one small place.
 *
 * <p>Every packet arrives whole (id byte included), framed by the version it is in. A step
 * adds zero, one or more packets to {@code out}: the same buffer when the packet did not
 * change, new buffers otherwise. It owns the buffer it is given: a packet that is not added
 * to {@code out} must be released.
 *
 * <p>One instance serves one player, and both of its directions run on the same event loop,
 * so a step may keep state (such as the entities it has seen) without locking.
 */
public interface TranslationStep {

    /** A packet from the server, in the older version, to be sent on in the newer version. */
    void toClient(ByteBuf packet, List<ByteBuf> out);

    /** A packet from the client, in the newer version, to be sent on in the older version. */
    void toServer(ByteBuf packet, List<ByteBuf> out);
}
