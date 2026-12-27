package chronus.protocol;

import chronus.protocol.codec.ProtocolDefinition;
import chronus.protocol.translation.TranslationStep;
import chronus.protocol.v1_2_5.Protocol1_2_5;
import chronus.protocol.v1_3.Protocol1_3;
import chronus.protocol.v1_3.Translation1_3;
import chronus.protocol.v1_4_2.Protocol1_4_2;
import chronus.protocol.v1_4_2.Translation1_4_2;
import chronus.protocol.v1_4_4.Protocol1_4_4;
import chronus.protocol.v1_4_4.Translation1_4_4;
import chronus.protocol.v1_4_6.Protocol1_4_6;
import chronus.protocol.v1_4_6.Translation1_4_6;
import chronus.protocol.v1_5.Protocol1_5;
import chronus.protocol.v1_5.Translation1_5;
import chronus.protocol.v1_6.Protocol1_6;
import chronus.protocol.v1_6.Translation1_6;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Every client version Chronus accepts, by the protocol number the client sends.
 *
 * <p>Each version names its packet layout and the translation step to the version before
 * it. Some versions share a layout (1.5 and 1.5.2; 1.6.2 and 1.6.4) and then also share
 * the step; 1.6.1 differs from 1.6.2 only in a packet the hub never sends, so it shares the
 * step too. Following the {@code previous} links from any version always ends at 1.2.5,
 * the version of the legacy hub.
 */
public enum ProtocolVersion {

    //       protocol  name      layout                  step to previous       previous
    V1_2_5(29, "1.2.5", Protocol1_2_5.PROTOCOL, null, null),
    V1_3(39, "1.3.2", Protocol1_3.PROTOCOL, Translation1_3::new, V1_2_5),
    V1_4_2(47, "1.4.2", Protocol1_4_2.PROTOCOL, Translation1_4_2::new, V1_3),
    V1_4_4(49, "1.4.5", Protocol1_4_4.PROTOCOL, Translation1_4_4::new, V1_4_2),
    V1_4_6(51, "1.4.7", Protocol1_4_6.PROTOCOL, Translation1_4_6::new, V1_4_4),
    V1_5(60, "1.5.1", Protocol1_5.PROTOCOL, Translation1_5::new, V1_4_6),
    V1_5_2(61, "1.5.2", Protocol1_5.PROTOCOL, Translation1_5::new, V1_4_6),
    V1_6_1(73, "1.6.1", Protocol1_6.PROTOCOL_1_6_1, () -> new Translation1_6(false), V1_5_2),
    V1_6_2(74, "1.6.2", Protocol1_6.PROTOCOL, () -> new Translation1_6(true), V1_5_2),
    V1_6_4(78, "1.6.4", Protocol1_6.PROTOCOL, () -> new Translation1_6(true), V1_5_2);

    /**
     * The version newer clients are translated to: a 1.2.5 server (the legacy hub) takes every
     * client. Any other server takes clients of its own version only.
     */
    public static final ProtocolVersion SERVER = V1_2_5;

    /** Shown in the server list and in kick messages. */
    public static final String SUPPORTED_RANGE = "1.2.5 - 1.6.4";

    private final int protocol;
    private final String displayName;
    private final ProtocolDefinition definition;
    private final Supplier<TranslationStep> step;
    private final ProtocolVersion previous;

    ProtocolVersion(int protocol, String displayName, ProtocolDefinition definition,
                    Supplier<TranslationStep> step, ProtocolVersion previous) {
        this.protocol = protocol;
        this.displayName = displayName;
        this.definition = definition;
        this.step = step;
        this.previous = previous;
    }

    /** The version with this protocol number, or {@code null} if Chronus does not support it. */
    public static ProtocolVersion byProtocol(int protocol) {
        for (ProtocolVersion version : values()) {
            if (version.protocol == protocol) {
                return version;
            }
        }
        return null;
    }

    public int protocol() {
        return protocol;
    }

    /** The newest Minecraft version with this protocol, e.g. "1.4.7" for protocol 51. */
    public String displayName() {
        return displayName;
    }

    public boolean atLeast(ProtocolVersion other) {
        return compareTo(other) >= 0;
    }

    public ProtocolDefinition definition() {
        return definition;
    }

    /**
     * New translation steps from this version down to the server's, newest first.
     * Empty for 1.2.5. Steps keep state per player, so call this once per player.
     */
    public List<TranslationStep> newTranslationChain() {
        List<TranslationStep> chain = new ArrayList<>();
        for (ProtocolVersion version = this; version.step != null; version = version.previous) {
            chain.add(version.step.get());
        }
        return chain;
    }
}
