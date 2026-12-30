package chronus.protocol.v1_3;

import chronus.protocol.translation.Packets;
import chronus.protocol.translation.TranslationStep;
import chronus.protocol.v1_2_5.Protocol1_2_5;
import io.netty.buffer.ByteBuf;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

import static chronus.protocol.translation.Packets.copy;
import static chronus.protocol.translation.Packets.copyRest;
import static chronus.protocol.translation.Packets.create;
import static chronus.protocol.translation.Packets.readString;
import static chronus.protocol.translation.Packets.writeString;

/**
 * Translates between 1.3 (client side) and 1.2.5 (server side).
 *
 * <p>The login (handshake and encryption) is not here: Chronus does that itself, see
 * {@code EncryptedLoginHandler}. This step covers the packets of a player in game.
 */
public final class Translation1_3 implements TranslationStep {

    /** Fly and walk speed as a 1.3 server sends them: (byte) (0.05 * 255) and (byte) (0.1 * 255). */
    private static final int FLY_SPEED = 12;
    private static final int WALK_SPEED = 25;

    /** Block ids that 1.2.5 spawns as separate falling-block object types; 1.3 uses type 70 + block id. */
    private static final int SAND = 12;
    private static final int GRAVEL = 13;
    private static final int DRAGON_EGG = 122;

    /** Entity ids of 1.2.5 (EntityTypes), for the mob spawner's NBT. */
    private static final Map<Integer, String> ENTITY_NAMES = Map.ofEntries(
            Map.entry(50, "Creeper"), Map.entry(51, "Skeleton"), Map.entry(52, "Spider"), Map.entry(53, "Giant"),
            Map.entry(54, "Zombie"), Map.entry(55, "Slime"), Map.entry(56, "Ghast"), Map.entry(57, "PigZombie"),
            Map.entry(58, "Enderman"), Map.entry(59, "CaveSpider"), Map.entry(60, "Silverfish"), Map.entry(61, "Blaze"),
            Map.entry(62, "LavaSlime"), Map.entry(63, "EnderDragon"), Map.entry(90, "Pig"), Map.entry(91, "Sheep"),
            Map.entry(92, "Cow"), Map.entry(93, "Chicken"), Map.entry(94, "Squid"), Map.entry(95, "Wolf"),
            Map.entry(96, "MushroomCow"), Map.entry(97, "SnowMan"), Map.entry(98, "Ozelot"), Map.entry(99, "VillagerGolem"),
            Map.entry(120, "Villager"));

    /**
     * The data of a chunk without sections, for unloading: just the 256 biome bytes, compressed.
     * A 1.3 client unloads a column when it gets a full column with an empty section mask.
     */
    private static final byte[] EMPTY_COLUMN = deflate(new byte[256]);

    private final ActionBlocks actionBlocks = new ActionBlocks();
    /** The dimension the player is in (from the login and respawns), to notice a new world. */
    private int dimension;

    // ------------------------------------------------------------------ server -> client

    @Override
    public void toClient(ByteBuf packet, List<ByteBuf> out) {
        int id = Packets.id(packet);
        if (id == 0x01 || id == 0x09) {
            newWorld(packet, id);
        }
        ByteBuf result = switch (id) {
            case 0x01 -> login(packet);
            case 0x02 -> null; // handshake reply: Chronus has already done the login
            case 0x05 -> entityEquipment(packet);
            case 0x14 -> namedEntitySpawn(packet);
            case 0x17 -> vehicleSpawn(packet);
            case 0x18 -> mobSpawn(packet);
            case 0x1D -> destroyEntity(packet);
            case 0x32 -> preChunk(packet);
            case 0x33 -> mapChunk(packet);
            case 0x34 -> multiBlockChange(packet);
            case 0x35 -> blockChange(packet);
            case 0x36 -> blockAction(packet);
            case 0x3C -> explosion(packet);
            case 0x67 -> setSlot(packet);
            case 0x68 -> windowItems(packet);
            case 0x6B -> creativeSlotToClient(packet);
            case 0x84 -> tileEntity(packet);
            case 0xCA -> abilitiesToClient(packet);
            default -> packet;
        };
        if (result != packet) {
            packet.release();
        }
        if (result != null) {
            out.add(result);
        }
    }

    /**
     * A login, or a respawn into another dimension, starts a new world on the client: the
     * blocks remembered for the old one are forgotten (the server sends the new chunks).
     */
    private void newWorld(ByteBuf packet, int id) {
        int at = packet.readerIndex() + 1;
        if (id == 0x01) {
            at += Integer.BYTES;
            at += Short.BYTES + packet.getUnsignedShort(at) * Character.BYTES; // unused string
            at += Short.BYTES + packet.getUnsignedShort(at) * Character.BYTES; // level type
            at += Integer.BYTES;                                                 // game mode
        }
        int now = packet.getInt(at);
        if (id == 0x01 || now != dimension) {
            actionBlocks.clear();
        }
        dimension = now;
    }

    /** 1.2.5: int entity, string (empty), string level type, int mode, int dimension, byte x3. 1.3: the ints are bytes, the empty string is gone. */
    private static ByteBuf login(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x01);
        out.writeInt(in.readInt());   // entity id
        readString(in);               // unused (username)
        writeString(out, readString(in)); // level type
        out.writeByte(in.readInt());  // game mode
        out.writeByte(in.readInt());  // dimension
        copy(in, out, 3);             // difficulty, world height (unused in 1.3), max players
        return out;
    }

    /** 1.2.5: short item, short damage. 1.3: a slot. */
    private static ByteBuf entityEquipment(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x05);
        copy(in, out, Integer.BYTES + Short.BYTES); // entity, equipment slot
        short item = in.readShort();
        short damage = in.readShort();
        writeSlot(out, item, 1, damage);
        return out;
    }

    /** 1.3 adds entity metadata at the end; 1.2.5 sends none for players, so the list is empty. */
    private static ByteBuf namedEntitySpawn(ByteBuf in) {
        ByteBuf out = create(in, 0x14);
        in.skipBytes(1);
        copyRest(in, out);
        out.writeByte(0x7F); // end of metadata
        return out;
    }

    /**
     * Falling blocks: 1.2.5 has an object type per block (70 sand, 71 gravel, 74 dragon egg);
     * 1.3 uses type 70 with the block id in the data field. A data field above 0 is followed
     * by a velocity, so one is added.
     */
    private static ByteBuf vehicleSpawn(ByteBuf in) {
        int type = in.getByte(in.readerIndex() + 5);
        int block = switch (type) {
            case 70 -> SAND;
            case 71 -> GRAVEL;
            case 74 -> DRAGON_EGG;
            default -> 0;
        };
        if (block == 0) {
            return in;
        }
        in.skipBytes(1);
        ByteBuf out = create(in, 0x17);
        out.writeInt(in.readInt()); // entity id
        in.skipBytes(1);
        out.writeByte(70);
        copy(in, out, 3 * Integer.BYTES); // x, y, z
        int data = in.readInt();
        out.writeInt(block);
        if (data > 0) {
            copy(in, out, 3 * Short.BYTES);
        } else {
            out.writeZero(3 * Short.BYTES);
        }
        return out;
    }

    /** 1.3 adds a velocity (three shorts) before the metadata; a new mob stands still. */
    private static ByteBuf mobSpawn(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x18);
        copy(in, out, Integer.BYTES + 1 + 3 * Integer.BYTES + 3); // entity, type, x, y, z, yaw, pitch, head yaw
        out.writeZero(3 * Short.BYTES);
        copyRest(in, out); // metadata, same layout
        return out;
    }

    /** 1.3 destroys a list of entities; 1.2.5 one per packet. */
    private static ByteBuf destroyEntity(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x1D);
        out.writeByte(1);
        out.writeInt(in.readInt());
        return out;
    }

    /** 0x32 is gone in 1.3: loading needs nothing, unloading is a 0x33 without sections. */
    private ByteBuf preChunk(ByteBuf in) {
        in.skipBytes(1);
        int x = in.readInt();
        int z = in.readInt();
        boolean load = in.readBoolean();
        if (load) {
            return null;
        }
        actionBlocks.unload(x, z);
        ByteBuf out = create(in, 0x33);
        out.writeInt(x);
        out.writeInt(z);
        out.writeBoolean(true);
        out.writeShort(0);
        out.writeShort(0);
        out.writeInt(EMPTY_COLUMN.length);
        out.writeBytes(EMPTY_COLUMN);
        return out;
    }

    /** 1.3 drops the unused int before the data. The block ids are read for {@link ActionBlocks}. */
    private ByteBuf mapChunk(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x33);
        int x = in.readInt();
        int z = in.readInt();
        boolean full = in.readBoolean();
        short sections = in.readShort();
        short addSections = in.readShort();
        int size = in.readInt();
        in.skipBytes(Integer.BYTES); // unused
        actionBlocks.chunk(x, z, full, sections, in.slice(in.readerIndex(), size));

        out.writeInt(x);
        out.writeInt(z);
        out.writeBoolean(full);
        out.writeShort(sections);
        out.writeShort(addSections);
        out.writeInt(size);
        copy(in, out, size);
        return out;
    }

    /** Unchanged; only read for {@link ActionBlocks}. Records: short x<<12|z<<8|y, short id<<4|data. */
    private ByteBuf multiBlockChange(ByteBuf in) {
        int start = in.readerIndex() + 1;
        int chunkX = in.getInt(start);
        int chunkZ = in.getInt(start + 4);
        int size = in.getInt(start + 10);
        for (int i = 0; i + 4 <= size; i += 4) {
            int position = in.getUnsignedShort(start + 14 + i);
            int block = in.getUnsignedShort(start + 16 + i) >> 4;
            actionBlocks.blockChange(chunkX * 16 + (position >> 12), position & 0xFF, chunkZ * 16 + ((position >> 8) & 15), block);
        }
        return in;
    }

    /** The block type is a byte in 1.2.5 and a short in 1.3. */
    private ByteBuf blockChange(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x35);
        int x = in.readInt();
        int y = in.readUnsignedByte();
        int z = in.readInt();
        int block = in.readUnsignedByte();
        actionBlocks.blockChange(x, y, z, block);
        out.writeInt(x);
        out.writeByte(y);
        out.writeInt(z);
        out.writeShort(block);
        copy(in, out, 1); // data
        return out;
    }

    /** 1.3 adds the block id; see {@link ActionBlocks}. */
    private ByteBuf blockAction(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x36);
        int x = in.readInt();
        short y = in.readShort();
        int z = in.readInt();
        out.writeInt(x);
        out.writeShort(y);
        out.writeInt(z);
        copy(in, out, 2); // the two action bytes
        out.writeShort(actionBlocks.blockAt(x, y, z));
        return out;
    }

    /** 1.3 adds the knockback for the player; 1.2.5 clients worked it out themselves. */
    private static ByteBuf explosion(ByteBuf in) {
        ByteBuf out = create(in, 0x3C);
        in.skipBytes(1);
        copyRest(in, out);
        out.writeFloat(0);
        out.writeFloat(0);
        out.writeFloat(0);
        return out;
    }

    private static ByteBuf setSlot(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x67);
        copy(in, out, 1 + Short.BYTES); // window, slot
        slotToClient(in, out);
        return out;
    }

    private static ByteBuf windowItems(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x68);
        copy(in, out, 1); // window
        short count = in.readShort();
        out.writeShort(count);
        for (int i = 0; i < count; i++) {
            slotToClient(in, out);
        }
        return out;
    }

    private static ByteBuf creativeSlotToClient(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x6B);
        copy(in, out, Short.BYTES);
        slotToClient(in, out);
        return out;
    }

    /**
     * 1.2.5 only uses this packet for mob spawners (action 1, the mob as an entity id).
     * 1.3 sends the spawner's NBT instead; the client reads the mob name from "EntityId".
     */
    private static ByteBuf tileEntity(ByteBuf in) {
        in.skipBytes(1);
        int x = in.readInt();
        short y = in.readShort();
        int z = in.readInt();
        int action = in.readByte();
        int entityType = in.readInt();
        String mob = ENTITY_NAMES.get(entityType);
        if (action != 1 || mob == null) {
            return null;
        }
        byte[] nbt = spawnerNbt(x, y, z, mob);
        ByteBuf out = create(in, 0x84);
        out.writeInt(x);
        out.writeShort(y);
        out.writeInt(z);
        out.writeByte(1);
        out.writeShort(nbt.length);
        out.writeBytes(nbt);
        return out;
    }

    /** 1.2.5: four booleans. 1.3: a bit field plus fly and walk speed. */
    private static ByteBuf abilitiesToClient(ByteBuf in) {
        in.skipBytes(1);
        int flags = 0;
        if (in.readBoolean()) flags |= 1; // invulnerable
        if (in.readBoolean()) flags |= 2; // flying
        if (in.readBoolean()) flags |= 4; // may fly
        if (in.readBoolean()) flags |= 8; // creative (instant build)
        ByteBuf out = create(in, 0xCA);
        out.writeByte(flags);
        out.writeByte(FLY_SPEED);
        out.writeByte(WALK_SPEED);
        return out;
    }

    // ------------------------------------------------------------------ client -> server

    @Override
    public void toServer(ByteBuf packet, List<ByteBuf> out) {
        int id = Packets.id(packet);
        ByteBuf result = switch (id) {
            case 0x0F -> place(packet);
            case 0x66 -> windowClick(packet);
            case 0x6B -> creativeSlotToServer(packet);
            case 0xCA -> abilitiesToServer(packet);
            case 0xCD -> clientStatus(packet);
            case 0xCB, 0xCC, 0xFC -> null; // tab completion, client settings: 1.2.5 has neither
            default -> packet;
        };
        if (result != packet) {
            packet.release();
        }
        if (result != null) {
            out.add(result);
        }
    }

    /** 1.3 adds the cursor position on the block face; 1.2.5 does not use it. */
    private static ByteBuf place(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x0F);
        copy(in, out, Integer.BYTES + 1 + Integer.BYTES + 1); // x, y, z, face
        slotToServer(in, out);
        return out; // the three cursor bytes are left behind
    }

    private static ByteBuf windowClick(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x66);
        copy(in, out, 1 + Short.BYTES + 1 + Short.BYTES + 1); // window, slot, button, action, shift
        slotToServer(in, out);
        return out;
    }

    private static ByteBuf creativeSlotToServer(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x6B);
        copy(in, out, Short.BYTES);
        slotToServer(in, out);
        return out;
    }

    /** 1.3: bit field and speeds. 1.2.5: four booleans (the server only looks at "flying"). */
    private static ByteBuf abilitiesToServer(ByteBuf in) {
        in.skipBytes(1);
        int flags = in.readByte();
        ByteBuf out = create(in, 0xCA);
        out.writeBoolean((flags & 1) != 0);
        out.writeBoolean((flags & 2) != 0);
        out.writeBoolean((flags & 4) != 0);
        out.writeBoolean((flags & 8) != 0);
        return out;
    }

    /**
     * 0 = initial spawn (Chronus already logged the player in: dropped),
     * 1 = respawn after death, which 1.2.5 asks for with a respawn packet.
     */
    private static ByteBuf clientStatus(ByteBuf in) {
        in.skipBytes(1);
        if (in.readByte() != 1) {
            return null;
        }
        ByteBuf out = create(in, 0x09);
        out.writeInt(0);     // dimension (the server decides)
        out.writeByte(0);    // difficulty
        out.writeByte(0);    // game mode
        out.writeShort(128); // world height
        writeString(out, "default");
        return out;
    }

    // ------------------------------------------------------------------ item slots

    /** Writes a 1.3 slot without NBT. */
    public static void writeSlot(ByteBuf out, int item, int count, int damage) {
        out.writeShort(item);
        if (item >= 0) {
            out.writeByte(count);
            out.writeShort(damage);
            out.writeShort(-1);
        }
    }

    /** 1.2.5 slot -> 1.3 slot: every item now has the NBT field. */
    private static void slotToClient(ByteBuf in, ByteBuf out) {
        short item = in.readShort();
        out.writeShort(item);
        if (item < 0) {
            return;
        }
        copy(in, out, 1 + Short.BYTES); // count, damage
        if (Protocol1_2_5.hasNbt(item)) {
            Packets.copyShortBytes(in, out);
        } else {
            out.writeShort(-1);
        }
    }

    /** 1.3 slot -> 1.2.5 slot: only items with durability keep their NBT field. */
    private static void slotToServer(ByteBuf in, ByteBuf out) {
        short item = in.readShort();
        out.writeShort(item);
        if (item < 0) {
            return;
        }
        copy(in, out, 1 + Short.BYTES); // count, damage
        if (Protocol1_2_5.hasNbt(item)) {
            Packets.copyShortBytes(in, out);
        } else {
            short length = in.readShort();
            if (length > 0) {
                in.skipBytes(length);
            }
        }
    }

    // ------------------------------------------------------------------ data helpers

    /** The NBT a 1.3 server sends for a mob spawner, gzipped like every NBT on the wire. */
    private static byte[] spawnerNbt(int x, int y, int z, String mob) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream nbt = new DataOutputStream(new GZIPOutputStream(bytes))) {
            nbt.writeByte(10);  // TAG_Compound
            nbt.writeUTF("");   // root name
            stringTag(nbt, "id", "MobSpawner");
            intTag(nbt, "x", x);
            intTag(nbt, "y", y);
            intTag(nbt, "z", z);
            stringTag(nbt, "EntityId", mob);
            nbt.writeByte(2);   // TAG_Short
            nbt.writeUTF("Delay");
            nbt.writeShort(20);
            nbt.writeByte(0);   // TAG_End
        } catch (IOException e) {
            throw new UncheckedIOException(e); // cannot happen: in memory
        }
        return bytes.toByteArray();
    }

    private static void stringTag(DataOutputStream nbt, String name, String value) throws IOException {
        nbt.writeByte(8);
        nbt.writeUTF(name);
        nbt.writeUTF(value);
    }

    private static void intTag(DataOutputStream nbt, String name, int value) throws IOException {
        nbt.writeByte(3);
        nbt.writeUTF(name);
        nbt.writeInt(value);
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater();
        deflater.setInput(data);
        deflater.finish();
        byte[] buffer = new byte[data.length + 64];
        int length = deflater.deflate(buffer);
        deflater.end();
        byte[] result = new byte[length];
        System.arraycopy(buffer, 0, result, 0, length);
        return result;
    }
}
