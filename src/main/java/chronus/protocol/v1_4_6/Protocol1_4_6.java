package chronus.protocol.v1_4_6;

import chronus.protocol.codec.Direction;
import chronus.protocol.codec.FieldType;
import chronus.protocol.codec.ProtocolDefinition;
import chronus.protocol.v1_2_5.Protocol1_2_5;
import chronus.protocol.v1_4_4.Protocol1_4_4;

import static chronus.protocol.codec.Fields.BYTE;
import static chronus.protocol.codec.Fields.INT;
import static chronus.protocol.codec.Fields.SHORT;
import static chronus.protocol.codec.Fields.skipBytes;

/**
 * Minecraft 1.4.6 / 1.4.7 (protocol 51): the packets that changed since 1.4.4.
 * Source: CraftBukkit 1.4.7-R1.0, compared with 1.4.5.
 */
public final class Protocol1_4_6 {

    public static final int VERSION = 51;

    /** 0x38 MapChunkBulk: as in 1.3, plus a boolean (sky light sent) after the data size. */
    private static final FieldType CHUNK_BULK = in -> {
        if (in.readableBytes() < Short.BYTES + Integer.BYTES + 1) {
            return false;
        }
        int columns = in.readShort();
        int size = in.readInt();
        in.skipBytes(1);
        return skipBytes(in, size) && skipBytes(in, columns * 12);
    };

    public static final ProtocolDefinition PROTOCOL = ProtocolDefinition.basedOn(Protocol1_4_4.PROTOCOL, "1.4.7", VERSION)
            .both(0x10, "BlockItemSwitch", SHORT)                                          // the server may now set the held slot
            .remove(Direction.CLIENTBOUND, 0x15)                                           // dropped items are objects (0x17, type 2)
            .clientbound(0x17, "VehicleSpawn", INT, BYTE, INT, INT, INT, BYTE, BYTE, Protocol1_2_5.VEHICLE_THROWER) // + pitch, yaw
            .clientbound(0x38, "MapChunkBulk", CHUNK_BULK);

    private Protocol1_4_6() {
    }
}
