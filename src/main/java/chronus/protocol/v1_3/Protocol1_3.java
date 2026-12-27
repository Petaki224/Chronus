package chronus.protocol.v1_3;

import chronus.protocol.codec.Direction;
import chronus.protocol.codec.FieldType;
import chronus.protocol.codec.ProtocolDefinition;
import chronus.protocol.v1_2_5.Protocol1_2_5;

import static chronus.protocol.codec.Fields.BOOLEAN;
import static chronus.protocol.codec.Fields.BYTE;
import static chronus.protocol.codec.Fields.DOUBLE;
import static chronus.protocol.codec.Fields.FLOAT;
import static chronus.protocol.codec.Fields.INT;
import static chronus.protocol.codec.Fields.OPTIONAL_SHORT_BYTES;
import static chronus.protocol.codec.Fields.SHORT;
import static chronus.protocol.codec.Fields.SHORT_BYTES;
import static chronus.protocol.codec.Fields.STRING;
import static chronus.protocol.codec.Fields.repeated;
import static chronus.protocol.codec.Fields.skipBytes;

/**
 * Minecraft 1.3.1 / 1.3.2 (protocol 39): the packets that changed since 1.2.5.
 *
 * <p>Source: the read methods of the 1.3.1 server's packet classes, disassembled from
 * CraftBukkit 1.3.1-R2.0, compared with those of 1.2.5. The big changes: a new, encrypted
 * login (0x02, 0xFC, 0xFD, 0xCD), item slots that always carry an NBT field, and a few
 * packets with new or wider fields.
 */
public final class Protocol1_3 {

    public static final int VERSION = 39;

    /**
     * Item slot, from 1.3 on: short item id; -1 means empty and ends the field. Otherwise
     * byte count, short damage and, for every item, a short NBT length plus that many bytes
     * of gzipped NBT (a negative length means no NBT).
     */
    public static final FieldType SLOT = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        if (in.readShort() < 0) {
            return true;
        }
        return skipBytes(in, Byte.BYTES + Short.BYTES) && OPTIONAL_SHORT_BYTES.skip(in);
    };

    /** 0x33 tail: int compressed size, then the zlib-compressed chunk data (the unused int is gone). */
    public static final FieldType CHUNK_DATA = in -> {
        if (in.readableBytes() < Integer.BYTES) {
            return false;
        }
        return skipBytes(in, in.readInt());
    };

    /**
     * 0x38 MapChunkBulk (new; Chronus never sends it, but a 1.3 server does): short column
     * count, int data size, the compressed data, then per column int x, int z and two short bitmasks.
     */
    public static final FieldType CHUNK_BULK = in -> {
        if (in.readableBytes() < Short.BYTES + Integer.BYTES) {
            return false;
        }
        int columns = in.readShort();
        int size = in.readInt();
        return skipBytes(in, size) && skipBytes(in, columns * 12);
    };

    public static final ProtocolDefinition PROTOCOL = ProtocolDefinition.basedOn(Protocol1_2_5.PROTOCOL, "1.3.2", VERSION)
            //   id    name                    fields
            .both(0x01, "Login", INT, STRING, BYTE, BYTE, BYTE, BYTE, BYTE)                  // entity id, level type, mode, dimension, difficulty, unused, max players
            .serverbound(0x02, "Handshake", BYTE, STRING, STRING, INT)                      // protocol, name, host, port
            .remove(Direction.CLIENTBOUND, 0x02)
            .clientbound(0x05, "EntityEquipment", INT, SHORT, SLOT)
            .serverbound(0x0F, "Place", INT, BYTE, INT, BYTE, SLOT, BYTE, BYTE, BYTE)       // ..., cursor x, y, z on the block face
            .clientbound(0x14, "NamedEntitySpawn", INT, STRING, INT, INT, INT, BYTE, BYTE, SHORT, Protocol1_2_5.METADATA)
            .clientbound(0x18, "MobSpawn", INT, BYTE, INT, INT, INT, BYTE, BYTE, BYTE, SHORT, SHORT, SHORT, Protocol1_2_5.METADATA)
            .clientbound(0x1D, "DestroyEntity", repeated(1, INT))
            .remove(Direction.CLIENTBOUND, 0x32)                                            // PreChunk: unload is now a 0x33 without sections
            .clientbound(0x33, "MapChunk", INT, INT, BOOLEAN, SHORT, SHORT, CHUNK_DATA)
            .clientbound(0x35, "BlockChange", INT, BYTE, INT, SHORT, BYTE)                  // block type is now a short
            .clientbound(0x36, "BlockAction", INT, SHORT, INT, BYTE, BYTE, SHORT)           // + block id
            .clientbound(0x37, "BlockBreakAnimation", INT, INT, INT, INT, BYTE)
            .clientbound(0x38, "MapChunkBulk", CHUNK_BULK)
            .clientbound(0x3C, "Explosion", DOUBLE, DOUBLE, DOUBLE, FLOAT, Protocol1_2_5.EXPLOSION_RECORDS,
                    FLOAT, FLOAT, FLOAT)                                                    // + player knockback x, y, z
            .clientbound(0x3E, "NamedSound", STRING, INT, INT, INT, FLOAT, BYTE)
            .serverbound(0x66, "WindowClick", BYTE, SHORT, BYTE, SHORT, BOOLEAN, SLOT)
            .clientbound(0x67, "SetSlot", BYTE, SHORT, SLOT)
            .clientbound(0x68, "WindowItems", BYTE, repeated(2, SLOT))
            .both(0x6B, "SetCreativeSlot", SHORT, SLOT)
            .clientbound(0x84, "TileEntityData", INT, SHORT, INT, BYTE, OPTIONAL_SHORT_BYTES) // action, gzipped NBT
            .both(0xCA, "Abilities", BYTE, BYTE, BYTE)                                      // flags, fly speed, walk speed
            .both(0xCB, "TabComplete", STRING)
            .serverbound(0xCC, "ClientSettings", STRING, BYTE, BYTE, BYTE)                  // locale, view distance, chat flags, difficulty
            .serverbound(0xCD, "ClientStatus", BYTE)                                        // 0 initial spawn, 1 respawn
            .both(0xFC, "EncryptionResponse", SHORT_BYTES, SHORT_BYTES)                     // shared secret, verify token (RSA)
            .clientbound(0xFD, "EncryptionRequest", STRING, SHORT_BYTES, SHORT_BYTES);      // server id, public key, verify token

    private Protocol1_3() {
    }
}
