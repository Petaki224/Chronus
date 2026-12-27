package chronus.protocol.v1_6;

import chronus.protocol.codec.FieldType;
import chronus.protocol.codec.ProtocolDefinition;
import chronus.protocol.v1_5.Protocol1_5;

import static chronus.protocol.codec.Fields.BOOLEAN;
import static chronus.protocol.codec.Fields.BYTE;
import static chronus.protocol.codec.Fields.DOUBLE;
import static chronus.protocol.codec.Fields.FLOAT;
import static chronus.protocol.codec.Fields.INT;
import static chronus.protocol.codec.Fields.SHORT;
import static chronus.protocol.codec.Fields.STRING;
import static chronus.protocol.codec.Fields.skipBytes;

/**
 * Minecraft 1.6.1 - 1.6.4 (protocols 73, 74 and 78): the packets that changed since 1.5.
 * Source: CraftBukkit 1.6.2-R1.0 and 1.6.4-R2.0, compared with 1.5.2. There is no 1.6.1
 * CraftBukkit; testing against the vanilla 1.6.1 server showed one difference, see
 * {@link #PROTOCOL_1_6_1}.
 *
 * <p>Chat from the server became JSON, health a float, and entity metadata moved around;
 * see {@code Translation1_6}.
 */
public final class Protocol1_6 {

    public static final int VERSION = 78;

    /** Horse window type: only for it, 0x64 ends with the horse's entity id. */
    private static final int HORSE_WINDOW = 11;

    /** 0x64 tail: byte type, string title, byte slots, boolean literal title, int entity (horse windows only). */
    private static final FieldType OPEN_WINDOW = in -> {
        if (!in.isReadable()) {
            return false;
        }
        int type = in.readUnsignedByte();
        if (!(STRING.skip(in) && skipBytes(in, 2))) {
            return false;
        }
        return type != HORSE_WINDOW || skipBytes(in, Integer.BYTES);
    };

    /** Attribute modifiers: short count, per modifier two longs (UUID), a double and a byte. */
    private static final FieldType SHORT_COUNTED_MODIFIERS = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        return skipBytes(in, in.readShort() * (2 * Long.BYTES + Double.BYTES + 1));
    };

    /**
     * 0x2C tail: int property count; per property a string key, double value, short modifier
     * count and per modifier two longs (UUID), a double and a byte.
     */
    private static final FieldType PROPERTIES = in -> {
        if (in.readableBytes() < Integer.BYTES) {
            return false;
        }
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
            if (!(STRING.skip(in) && DOUBLE.skip(in) && SHORT_COUNTED_MODIFIERS.skip(in))) {
                return false;
            }
        }
        return true;
    };

    public static final ProtocolDefinition PROTOCOL = ProtocolDefinition.basedOn(Protocol1_5.PROTOCOL, "1.6.4", VERSION)
            .clientbound(0x08, "UpdateHealth", FLOAT, SHORT, FLOAT)                        // health is a float now
            .serverbound(0x13, "EntityAction", INT, BYTE, INT)                             // + horse jump boost
            .serverbound(0x1B, "SteerVehicle", FLOAT, FLOAT, BOOLEAN, BOOLEAN)
            .clientbound(0x27, "AttachEntity", INT, INT, BYTE)                             // + leash
            .clientbound(0x2C, "EntityProperties", INT, PROPERTIES)
            .clientbound(0x64, "OpenWindow", BYTE, OPEN_WINDOW)
            .clientbound(0x85, "OpenTileEditor", BYTE, INT, INT, INT)
            .clientbound(0xC8, "Statistic", INT, INT)                                      // amount is an int now
            .both(0xCA, "Abilities", BYTE, FLOAT, FLOAT);                                  // speeds are floats now

    /**
     * 1.6.1 (protocol 73): as 1.6.2+, except that entity properties (0x2C) have no modifier
     * list yet: per property only a string key and a double value. Chronus never sends 0x2C,
     * so this only matters for reading a 1.6.1 server.
     */
    private static final FieldType PROPERTIES_1_6_1 = in -> {
        if (in.readableBytes() < Integer.BYTES) {
            return false;
        }
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
            if (!(STRING.skip(in) && DOUBLE.skip(in))) {
                return false;
            }
        }
        return true;
    };

    public static final ProtocolDefinition PROTOCOL_1_6_1 = ProtocolDefinition.basedOn(PROTOCOL, "1.6.1", 73)
            .clientbound(0x2C, "EntityProperties", INT, PROPERTIES_1_6_1);

    private Protocol1_6() {
    }
}
