package chronus.protocol.v1_5;

import chronus.protocol.codec.FieldType;
import chronus.protocol.codec.ProtocolDefinition;
import chronus.protocol.v1_4_6.Protocol1_4_6;

import static chronus.protocol.codec.Fields.BOOLEAN;
import static chronus.protocol.codec.Fields.BYTE;
import static chronus.protocol.codec.Fields.FLOAT;
import static chronus.protocol.codec.Fields.INT;
import static chronus.protocol.codec.Fields.STRING;
import static chronus.protocol.codec.Fields.repeated;

/**
 * Minecraft 1.5 - 1.5.2 (protocols 60 and 61, same layout): the packets that changed since 1.4.6.
 * Source: CraftBukkit 1.5.0-R0.1 and 1.5.2-R1.0, compared with 1.4.7.
 *
 * <p>Apart from new packets (particles, scoreboard), the click packet's "shift" flag became
 * a click mode; see {@code Translation1_5}.
 */
public final class Protocol1_5 {

    public static final int VERSION = 60;

    /** 0xCF tail: byte action; unless it is 1 (remove), string objective and int value follow. */
    private static final FieldType SCORE_UPDATE = in -> {
        if (!in.isReadable()) {
            return false;
        }
        return in.readByte() == 1 || (STRING.skip(in) && INT.skip(in));
    };

    /**
     * 0xD1 tail: byte mode; modes 0 (create) and 2 (update) carry display name, prefix, suffix
     * and friendly fire; modes 0, 3 (add players) and 4 (remove players) carry a player list.
     */
    private static final FieldType TEAM = in -> {
        if (!in.isReadable()) {
            return false;
        }
        int mode = in.readByte();
        if ((mode == 0 || mode == 2) && !(STRING.skip(in) && STRING.skip(in) && STRING.skip(in) && BYTE.skip(in))) {
            return false;
        }
        return !(mode == 0 || mode == 3 || mode == 4) || repeated(2, STRING).skip(in);
    };

    public static final ProtocolDefinition PROTOCOL = ProtocolDefinition.basedOn(Protocol1_4_6.PROTOCOL, "1.5.2", VERSION)
            .clientbound(0x3F, "Particle", STRING, FLOAT, FLOAT, FLOAT, FLOAT, FLOAT, FLOAT, FLOAT, INT)
            .clientbound(0x64, "OpenWindow", BYTE, BYTE, STRING, BYTE, BOOLEAN)            // + "title is literal text"
            .clientbound(0xCE, "ScoreboardObjective", STRING, STRING, BYTE)
            .clientbound(0xCF, "UpdateScore", STRING, SCORE_UPDATE)
            .clientbound(0xD0, "DisplayScoreboard", BYTE, STRING)
            .clientbound(0xD1, "Teams", STRING, TEAM);

    private Protocol1_5() {
    }
}
