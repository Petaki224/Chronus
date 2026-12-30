package chronus.protocol.v1_2_5;

import chronus.protocol.codec.FieldType;
import chronus.protocol.codec.ProtocolDefinition;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.BitSet;

import static chronus.protocol.codec.Fields.BOOLEAN;
import static chronus.protocol.codec.Fields.BYTE;
import static chronus.protocol.codec.Fields.DOUBLE;
import static chronus.protocol.codec.Fields.FLOAT;
import static chronus.protocol.codec.Fields.INT;
import static chronus.protocol.codec.Fields.LONG;
import static chronus.protocol.codec.Fields.SHORT;
import static chronus.protocol.codec.Fields.STRING;
import static chronus.protocol.codec.Fields.skipBytes;

/**
 * Every packet of Minecraft 1.2.4 / 1.2.5 (protocol 29).
 *
 * <p>Source: the read methods of the 1.2.5 server's packet classes ({@code Packet*.a(DataInputStream)}),
 * disassembled from CraftBukkit 1.2.5-R5.1, whose class names are readable. The direction of
 * each packet comes from the id registry in {@code Packet}. Field names in the comments are
 * descriptive; the wire only has the types.
 */
public final class Protocol1_2_5 {

    /** The protocol number a 1.2.5 client sends in its login request. */
    public static final int VERSION = 29;

    /**
     * Item ids whose slots carry NBT (enchantments): every item with durability, i.e.
     * tools, weapons, armour, bow, fishing rod, flint and steel and shears.
     * In 1.2.5 the server decides this per item ({@code Item.g() || Item.i()}); this list
     * was read from the 1.2.5 item table.
     */
    private static final BitSet ITEMS_WITH_NBT = bits(
            256, 257, 258, 259, 261, 267, 268, 269, 270, 271, 272, 273, 274, 275, 276, 277, 278, 279,
            283, 284, 285, 286, 290, 291, 292, 293, 294,
            298, 299, 300, 301, 302, 303, 304, 305, 306, 307, 308, 309, 310, 311, 312, 313, 314, 315, 316, 317,
            346, 359);

    /**
     * Item slot: short item id; -1 means an empty slot and ends the field. Otherwise
     * byte count, short damage, and for {@link #ITEMS_WITH_NBT} a short length plus that many
     * bytes of gzipped NBT (a negative length means no NBT).
     *
     * <p>An item 1.2.5 does not have (a mod's, from a modded client) may or may not carry the NBT
     * field: the client decides by its own item table, which Chronus does not know. Then the next
     * bytes tell: NBT is either -1 or a length followed by gzip's magic bytes 1F 8B, which no
     * packet that could follow starts with. Waits for those bytes if they are not there yet.
     */
    public static final FieldType SLOT = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        int itemId = in.readShort();
        if (itemId < 0) {
            return true;
        }
        if (!skipBytes(in, Byte.BYTES + Short.BYTES)) {
            return false;
        }
        if (!KnownItems.isKnown(itemId)) {
            return skipUnknownItemNbt(in);
        }
        if (!ITEMS_WITH_NBT.get(itemId)) {
            return true;
        }
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        int nbtLength = in.readShort();
        return nbtLength < 0 || skipBytes(in, nbtLength);
    };

    /**
     * Entity metadata: entries until the byte 0x7F. Each entry starts with a byte whose top
     * 3 bits are the value type: 0 byte, 1 short, 2 int, 3 float, 4 string,
     * 5 item (short id, byte count, short damage; never NBT here), 6 three ints (a position).
     * Unchanged in 1.3; public so that version can reuse it.
     */
    public static final FieldType METADATA = in -> {
        while (true) {
            if (!in.isReadable()) {
                return false;
            }
            int header = in.readUnsignedByte();
            if (header == 0x7F) {
                return true;
            }
            boolean complete = switch (header >> 5) {
                case 0 -> skipBytes(in, 1);
                case 1 -> skipBytes(in, 2);
                case 2, 3 -> skipBytes(in, 4);
                case 4 -> STRING.skip(in);
                case 5 -> skipBytes(in, 5);
                case 6 -> skipBytes(in, 12);
                default -> true; // type 7 does not exist; the server reads no value for it either
            };
            if (!complete) {
                return false;
            }
        }
    };

    /** 0x17 tail: int thrower entity id; only if it is above 0, three shorts of velocity follow. */
    public static final FieldType VEHICLE_THROWER = in -> {
        if (in.readableBytes() < Integer.BYTES) {
            return false;
        }
        int thrower = in.readInt();
        return thrower <= 0 || skipBytes(in, 3 * Short.BYTES);
    };

    /** 0x33 tail: int compressed size, an unused int, then the zlib-compressed chunk data. */
    private static final FieldType CHUNK_DATA = in -> {
        if (in.readableBytes() < 2 * Integer.BYTES) {
            return false;
        }
        int size = in.readInt();
        in.skipBytes(Integer.BYTES); // unused
        return skipBytes(in, size);
    };

    /** 0x34 tail: short record count (informational), int data size, then the records. */
    private static final FieldType MULTI_BLOCK_RECORDS = in -> {
        if (in.readableBytes() < Short.BYTES + Integer.BYTES) {
            return false;
        }
        in.skipBytes(Short.BYTES);
        int size = in.readInt();
        return size <= 0 || skipBytes(in, size);
    };

    /** 0x3C tail: int record count, then 3 bytes (relative x, y, z) per destroyed block. */
    public static final FieldType EXPLOSION_RECORDS = in -> {
        if (in.readableBytes() < Integer.BYTES) {
            return false;
        }
        int records = in.readInt();
        if (records < 0 || records > Integer.MAX_VALUE / 3) {
            throw new CorruptedFrameException("explosion with " + records + " records");
        }
        return skipBytes(in, records * 3);
    };

    /** 0x68 tail: short slot count, then that many slots. */
    private static final FieldType SLOT_ARRAY = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        int count = in.readShort();
        if (count < 0) {
            throw new CorruptedFrameException("negative slot count " + count);
        }
        for (int i = 0; i < count; i++) {
            if (!SLOT.skip(in)) {
                return false;
            }
        }
        return true;
    };

    /** 0x83 tail: unsigned byte length, then the map data. */
    private static final FieldType MAP_DATA = in -> {
        if (!in.isReadable()) {
            return false;
        }
        return skipBytes(in, in.readUnsignedByte());
    };

    /**
     * 0xFA tail: short length, then the payload. The server only reads the payload when
     * 0 &lt; length &lt; 32767, so other lengths carry no data.
     */
    private static final FieldType PAYLOAD = in -> {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        int length = in.readShort();
        return length <= 0 || length >= Short.MAX_VALUE || skipBytes(in, length);
    };

    public static final ProtocolDefinition PROTOCOL = new ProtocolDefinition("1.2.5", VERSION)
            //   id    name                    fields
            .both(0x00, "KeepAlive", INT)                                                     // id
            .both(0x01, "Login", INT, STRING, STRING, INT, INT, BYTE, BYTE, BYTE)            // entity id / protocol, name, level type, mode, dimension, difficulty, height, max players
            .both(0x02, "Handshake", STRING)                                                  // "name;host:port" / server id
            .both(0x03, "Chat", STRING)
            .clientbound(0x04, "UpdateTime", LONG)
            .clientbound(0x05, "EntityEquipment", INT, SHORT, SHORT, SHORT)                   // entity, slot, item, damage
            .clientbound(0x06, "SpawnPosition", INT, INT, INT)
            .serverbound(0x07, "UseEntity", INT, INT, BOOLEAN)                                // player, target, left click
            .clientbound(0x08, "UpdateHealth", SHORT, SHORT, FLOAT)                           // health, food, saturation
            .both(0x09, "Respawn", INT, BYTE, BYTE, SHORT, STRING)                            // dimension, difficulty, mode, height, level type
            .both(0x0A, "Flying", BOOLEAN)                                                    // on ground
            .both(0x0B, "PlayerPosition", DOUBLE, DOUBLE, DOUBLE, DOUBLE, BOOLEAN)            // x, y, stance, z, on ground
            .both(0x0C, "PlayerLook", FLOAT, FLOAT, BOOLEAN)                                  // yaw, pitch, on ground
            .both(0x0D, "PlayerLookMove", DOUBLE, DOUBLE, DOUBLE, DOUBLE, FLOAT, FLOAT, BOOLEAN)
            .serverbound(0x0E, "BlockDig", BYTE, INT, BYTE, INT, BYTE)                        // status, x, y, z, face
            .serverbound(0x0F, "Place", INT, BYTE, INT, BYTE, SLOT)                           // x, y, z, face, held item
            .serverbound(0x10, "BlockItemSwitch", SHORT)                                      // hotbar slot
            .clientbound(0x11, "EntityLocationAction", INT, BYTE, INT, BYTE, INT)             // use bed
            .both(0x12, "ArmAnimation", INT, BYTE)
            .serverbound(0x13, "EntityAction", INT, BYTE)                                     // crouch, sprint, leave bed
            .clientbound(0x14, "NamedEntitySpawn", INT, STRING, INT, INT, INT, BYTE, BYTE, SHORT)
            .clientbound(0x15, "PickupSpawn", INT, SHORT, BYTE, SHORT, INT, INT, INT, BYTE, BYTE, BYTE)
            .clientbound(0x16, "Collect", INT, INT)
            .clientbound(0x17, "VehicleSpawn", INT, BYTE, INT, INT, INT, VEHICLE_THROWER)
            .clientbound(0x18, "MobSpawn", INT, BYTE, INT, INT, INT, BYTE, BYTE, BYTE, METADATA)
            .clientbound(0x19, "EntityPainting", INT, STRING, INT, INT, INT, INT)
            .clientbound(0x1A, "AddExpOrb", INT, INT, INT, INT, SHORT)
            .clientbound(0x1C, "EntityVelocity", INT, SHORT, SHORT, SHORT)
            .clientbound(0x1D, "DestroyEntity", INT)
            .clientbound(0x1E, "Entity", INT)
            .clientbound(0x1F, "RelEntityMove", INT, BYTE, BYTE, BYTE)
            .clientbound(0x20, "EntityLook", INT, BYTE, BYTE)
            .clientbound(0x21, "RelEntityMoveLook", INT, BYTE, BYTE, BYTE, BYTE, BYTE)
            .clientbound(0x22, "EntityTeleport", INT, INT, INT, INT, BYTE, BYTE)
            .clientbound(0x23, "EntityHeadRotation", INT, BYTE)
            .clientbound(0x26, "EntityStatus", INT, BYTE)
            .clientbound(0x27, "AttachEntity", INT, INT)
            .clientbound(0x28, "EntityMetadata", INT, METADATA)
            .clientbound(0x29, "MobEffect", INT, BYTE, BYTE, SHORT)
            .clientbound(0x2A, "RemoveMobEffect", INT, BYTE)
            .clientbound(0x2B, "SetExperience", FLOAT, SHORT, SHORT)
            .clientbound(0x32, "PreChunk", INT, INT, BOOLEAN)
            .clientbound(0x33, "MapChunk", INT, INT, BOOLEAN, SHORT, SHORT, CHUNK_DATA)       // x, z, full column, section bitmasks
            .clientbound(0x34, "MultiBlockChange", INT, INT, MULTI_BLOCK_RECORDS)
            .clientbound(0x35, "BlockChange", INT, BYTE, INT, BYTE, BYTE)                     // x, y, z, type, data
            .clientbound(0x36, "PlayNoteBlock", INT, SHORT, INT, BYTE, BYTE)
            .clientbound(0x3C, "Explosion", DOUBLE, DOUBLE, DOUBLE, FLOAT, EXPLOSION_RECORDS)
            .clientbound(0x3D, "WorldEvent", INT, INT, BYTE, INT, INT)                        // effect, x, y, z, data
            .clientbound(0x46, "Bed", BYTE, BYTE)                                             // game state change
            .clientbound(0x47, "Weather", INT, BYTE, INT, INT, INT)                           // lightning
            .clientbound(0x64, "OpenWindow", BYTE, BYTE, STRING, BYTE)
            .both(0x65, "CloseWindow", BYTE)
            .serverbound(0x66, "WindowClick", BYTE, SHORT, BYTE, SHORT, BOOLEAN, SLOT)        // window, slot, button, action, shift, item
            .clientbound(0x67, "SetSlot", BYTE, SHORT, SLOT)
            .clientbound(0x68, "WindowItems", BYTE, SLOT_ARRAY)
            .clientbound(0x69, "CraftProgressBar", BYTE, SHORT, SHORT)
            .both(0x6A, "Transaction", BYTE, SHORT, BOOLEAN)
            .both(0x6B, "SetCreativeSlot", SHORT, SLOT)
            .serverbound(0x6C, "ButtonClick", BYTE, BYTE)                                     // enchanting table
            .both(0x82, "UpdateSign", INT, SHORT, INT, STRING, STRING, STRING, STRING)
            .clientbound(0x83, "ItemData", SHORT, SHORT, MAP_DATA)                            // map item data
            .clientbound(0x84, "TileEntityData", INT, SHORT, INT, BYTE, INT, INT, INT)        // mob spawner
            .clientbound(0xC8, "Statistic", INT, BYTE)
            .clientbound(0xC9, "PlayerInfo", STRING, BOOLEAN, SHORT)                          // tab list: name, online, ping
            .both(0xCA, "Abilities", BOOLEAN, BOOLEAN, BOOLEAN, BOOLEAN)
            .both(0xFA, "CustomPayload", STRING, PAYLOAD)                                     // plugin channel
            .serverbound(0xFE, "GetInfo")                                                     // server list ping
            .both(0xFF, "KickDisconnect", STRING);

    private Protocol1_2_5() {
    }

    /** The NBT field of an unknown item, if it has one (see {@link #SLOT}). */
    private static boolean skipUnknownItemNbt(io.netty.buffer.ByteBuf in) {
        if (in.readableBytes() < Short.BYTES) {
            return false;
        }
        int length = in.getShort(in.readerIndex());
        if (length == -1) {
            in.skipBytes(Short.BYTES); // NBT field, no tag
            return true;
        }
        if (length <= 0) {
            return true; // no NBT field: the next packet starts here
        }
        if (in.readableBytes() < Short.BYTES + 2) {
            return false;
        }
        int at = in.readerIndex() + Short.BYTES;
        if (in.getUnsignedByte(at) != 0x1F || in.getUnsignedByte(at + 1) != 0x8B) {
            return true; // no NBT field
        }
        in.skipBytes(Short.BYTES);
        return skipBytes(in, length);
    }

    /** Whether a 1.2.5 item slot with this item id carries an NBT field (see {@link #ITEMS_WITH_NBT}). */
    public static boolean hasNbt(int itemId) {
        return itemId >= 0 && ITEMS_WITH_NBT.get(itemId);
    }

    private static BitSet bits(int... values) {
        BitSet set = new BitSet();
        for (int value : values) {
            set.set(value);
        }
        return set;
    }
}
