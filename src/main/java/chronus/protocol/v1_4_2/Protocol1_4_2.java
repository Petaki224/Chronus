package chronus.protocol.v1_4_2;

import chronus.protocol.codec.FieldType;
import chronus.protocol.codec.Fields;
import chronus.protocol.codec.ProtocolDefinition;
import chronus.protocol.v1_3.Protocol1_3;

import static chronus.protocol.codec.Fields.BOOLEAN;
import static chronus.protocol.codec.Fields.BYTE;
import static chronus.protocol.codec.Fields.INT;
import static chronus.protocol.codec.Fields.LONG;
import static chronus.protocol.codec.Fields.SHORT;
import static chronus.protocol.codec.Fields.STRING;
import static chronus.protocol.codec.Fields.skipBytes;

/**
 * Minecraft 1.4.2 (protocol 47): the packets that changed since 1.3.
 * Source: CraftBukkit 1.4.2-R0.2, compared with 1.3.1.
 */
public final class Protocol1_4_2 {

    public static final int VERSION = 47;

    /** Metadata item value in 1.4.2: short id; only if it is 0 or more, byte count and short damage follow. */
    private static final FieldType METADATA_ITEM = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        return in.readShort() < 0 || skipBytes(in, Byte.BYTES + Short.BYTES);
    };

    public static final FieldType METADATA = Fields.metadata(METADATA_ITEM);

    public static final ProtocolDefinition PROTOCOL = ProtocolDefinition.basedOn(Protocol1_3.PROTOCOL, "1.4.2", VERSION)
            .clientbound(0x04, "UpdateTime", LONG, LONG)                                   // world age, time of day
            .clientbound(0x14, "NamedEntitySpawn", INT, STRING, INT, INT, INT, BYTE, BYTE, SHORT, METADATA)
            .clientbound(0x15, "PickupSpawn", INT, Protocol1_3.SLOT, INT, INT, INT, BYTE, BYTE, BYTE)
            .clientbound(0x18, "MobSpawn", INT, BYTE, INT, INT, INT, BYTE, BYTE, BYTE, SHORT, SHORT, SHORT, METADATA)
            .clientbound(0x28, "EntityMetadata", INT, METADATA)
            .clientbound(0x3D, "WorldEvent", INT, INT, BYTE, INT, INT, BOOLEAN)            // + "ignore distance"
            .serverbound(0xCC, "ClientSettings", STRING, BYTE, BYTE, BYTE, BOOLEAN)        // + show cape
            .serverbound(0xFE, "GetInfo", BYTE);                                           // server list ping, always 1

    private Protocol1_4_2() {
    }
}
