package chronus.protocol.v1_4_4;

import chronus.protocol.codec.FieldType;
import chronus.protocol.codec.Fields;
import chronus.protocol.codec.ProtocolDefinition;
import chronus.protocol.v1_3.Protocol1_3;
import chronus.protocol.v1_4_2.Protocol1_4_2;

import static chronus.protocol.codec.Fields.BYTE;
import static chronus.protocol.codec.Fields.INT;
import static chronus.protocol.codec.Fields.SHORT;
import static chronus.protocol.codec.Fields.STRING;
import static chronus.protocol.codec.Fields.USHORT_BYTES;

/**
 * Minecraft 1.4.4 / 1.4.5 (protocol 49): the packets that changed since 1.4.2.
 * Source: CraftBukkit 1.4.5-R0.2, compared with 1.4.2.
 */
public final class Protocol1_4_4 {

    public static final int VERSION = 49;

    /** Metadata item values are full slots now, NBT included. */
    public static final FieldType METADATA = Fields.metadata(Protocol1_3.SLOT);

    public static final ProtocolDefinition PROTOCOL = ProtocolDefinition.basedOn(Protocol1_4_2.PROTOCOL, "1.4.5", VERSION)
            .clientbound(0x14, "NamedEntitySpawn", INT, STRING, INT, INT, INT, BYTE, BYTE, SHORT, METADATA)
            .clientbound(0x18, "MobSpawn", INT, BYTE, INT, INT, INT, BYTE, BYTE, BYTE, SHORT, SHORT, SHORT, METADATA)
            .clientbound(0x28, "EntityMetadata", INT, METADATA)
            .clientbound(0x83, "ItemData", SHORT, SHORT, USHORT_BYTES);                     // map data length is now a short

    private Protocol1_4_4() {
    }
}
