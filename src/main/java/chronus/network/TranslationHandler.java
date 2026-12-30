package chronus.network;

import chronus.protocol.Disconnect;
import chronus.protocol.codec.Direction;
import chronus.protocol.translation.TranslationStep;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageDecoder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runs each framed packet through a player's chain of {@link TranslationStep}s.
 *
 * <p>It sits right after the {@link PacketFramer} on both connections of a translated player:
 * <ul>
 *   <li>on the backend connection ({@link Direction#CLIENTBOUND}), packets go from the hub's
 *       version up to the client's: oldest step first;</li>
 *   <li>on the client connection ({@link Direction#SERVERBOUND}), packets go from the client's
 *       version down to the hub's: newest step first.</li>
 * </ul>
 * The two handlers of one player share the same step objects, so a step sees both directions.
 */
final class TranslationHandler extends MessageToMessageDecoder<ByteBuf> {

    static final String NAME = "chronus-translation";

    private static final Logger LOG = Logger.getLogger(TranslationHandler.class.getName());

    /** The steps in the order this direction needs them. */
    private final List<TranslationStep> steps;
    private final Direction direction;
    private final Channel client;
    private boolean failed;

    /**
     * @param chain     the player's steps, newest first (see {@code ProtocolVersion.newTranslationChain})
     * @param direction which way the packets on this connection travel
     * @param client    the player's connection: kicked if a packet cannot be translated
     */
    TranslationHandler(List<TranslationStep> chain, Direction direction, Channel client) {
        List<TranslationStep> ordered = new ArrayList<>(chain);
        if (direction == Direction.CLIENTBOUND) {
            Collections.reverse(ordered);
        }
        this.steps = List.copyOf(ordered);
        this.direction = direction;
        this.client = client;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf packet, List<Object> out) {
        if (failed) {
            return;
        }
        int id = packet.getUnsignedByte(packet.readerIndex());
        // The steps own what they are given; MessageToMessageDecoder releases the original
        // after this method, so hand them a reference of their own.
        List<ByteBuf> current = new ArrayList<>(1);
        current.add(packet.retain());
        List<ByteBuf> next = List.of();
        try {
            for (TranslationStep step : steps) {
                next = new ArrayList<>(current.size());
                for (ByteBuf message : current) {
                    if (direction == Direction.CLIENTBOUND) {
                        step.toClient(message, next);
                    } else {
                        step.toServer(message, next);
                    }
                }
                current = next;
            }
        } catch (RuntimeException e) {
            // A packet that does not look like the definition said: a bug in a step. What the
            // failing step was given and what it already made are both released, each once (a
            // step may pass a packet on as it is).
            Set<ByteBuf> left = Collections.newSetFromMap(new IdentityHashMap<>());
            left.addAll(current);
            left.addAll(next);
            for (ByteBuf message : left) {
                if (message.refCnt() > 0) {
                    message.release();
                }
            }
            failed = true;
            String problem = String.format("cannot translate %s packet 0x%02X", direction.name().toLowerCase(), id);
            LOG.log(Level.WARNING, "Translation error (" + ClientAddress.of(client) + "): " + problem, e);
            Disconnect.send(client, "Chronus translation error: " + problem);
            if (ctx.channel() != client) {
                ctx.close();
            }
            return;
        }
        out.addAll(current);
    }
}
