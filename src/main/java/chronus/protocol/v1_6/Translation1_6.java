package chronus.protocol.v1_6;

import chronus.protocol.translation.Packets;
import chronus.protocol.translation.TranslationStep;
import io.netty.buffer.ByteBuf;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static chronus.protocol.translation.Packets.copy;
import static chronus.protocol.translation.Packets.copyRest;
import static chronus.protocol.translation.Packets.create;
import static chronus.protocol.translation.Packets.readString;
import static chronus.protocol.translation.Packets.writeString;

/**
 * Translates between 1.6 (client side) and 1.5 (server side).
 *
 * <p>Entity metadata needs care here: 1.6 moved the shared fields of living entities
 * (the potion colour went from index 8 to 7, and index 8 became a byte) and turned a few
 * ints into floats. A value of the wrong type crashes the 1.6 client, so this step
 * remembers what kind each entity is and rewrites its metadata to match.
 */
public final class Translation1_6 implements TranslationStep {

    /** What an entity is, as far as its metadata is concerned. */
    private enum Kind { PLAYER, WOLF, LIVING, BOAT, MINECART, OTHER }

    /** Mob type of the wolf in 0x18. */
    private static final int WOLF = 95;
    /** Object types in 0x17. */
    private static final int BOAT = 1;
    private static final int MINECART = 10;

    /** Metadata value types (top three bits of an entry's header). */
    private static final int TYPE_INT = 2;
    private static final int TYPE_FLOAT = 3;

    /** Highest entity action 1.5 knows (5 = stop sprinting); 1.6 adds horse actions. */
    private static final int LAST_OLD_ACTION = 5;

    /**
     * Base walking speed of a player. 1.6 moved it into entity properties; vanilla sends it
     * right after login and respawn, and 1.6.1 falls back to the generic mob default (0.7,
     * seven times too fast) without it.
     */
    private static final String MOVEMENT_SPEED = "generic.movementSpeed";
    private static final double PLAYER_SPEED = 0.10000000149011612; // (double) 0.1f, as vanilla sends it

    /** Entity properties carry a modifier list from 1.6.2 on; 1.6.1 has none. */
    private final boolean propertyModifiers;

    private final Map<Integer, Kind> entities = new HashMap<>();

    /** Entity id of the player on this connection, from the login packet. */
    private int self = -1;
    /** The dimension the player is in (from the login and respawns), to notice a new world. */
    private int dimension;

    /** @param propertyModifiers false for 1.6.1, whose entity properties have no modifier list */
    public Translation1_6(boolean propertyModifiers) {
        this.propertyModifiers = propertyModifiers;
    }

    // ------------------------------------------------------------------ server -> client

    @Override
    public void toClient(ByteBuf packet, List<ByteBuf> out) {
        int id = Packets.id(packet);
        if (id == 0x01 || id == 0x09) {
            newWorld(packet, id);
        }
        ByteBuf result = switch (id) {
            case 0x01 -> login(packet);
            case 0x03 -> chat(packet);
            case 0x08 -> updateHealth(packet);
            case 0x14 -> spawn(packet, packet.getInt(packet.readerIndex() + 1), Kind.PLAYER);
            case 0x17 -> spawn(packet, packet.getInt(packet.readerIndex() + 1), objectKind(packet.getByte(packet.readerIndex() + 5)));
            case 0x18 -> mobSpawn(packet);
            case 0x1D -> destroyEntities(packet);
            case 0x27 -> attachEntity(packet);
            case 0x28 -> entityMetadata(packet);
            case 0xC8 -> statistic(packet);
            case 0xCA -> abilitiesToClient(packet);
            default -> packet;
        };
        if (result != packet) {
            packet.release();
        }
        out.add(result);
        if ((id == 0x01 || id == 0x09) && self >= 0) {
            out.add(playerSpeed(result)); // the client (re)creates its player on login and respawn
        }
    }

    /**
     * A login, or a respawn into another dimension, starts a new world on the client: the
     * entities of the old one are forgotten, except the player's own (the server sends no
     * destroy for them). Login (1.5 layout): int entity, string level type, byte mode, byte
     * dimension. Respawn: int dimension first.
     */
    private void newWorld(ByteBuf packet, int id) {
        int at = packet.readerIndex() + 1;
        int now;
        if (id == 0x01) {
            at += Integer.BYTES;
            at += Short.BYTES + packet.getUnsignedShort(at) * Character.BYTES + 1;
            now = packet.getByte(at);
        } else {
            now = packet.getInt(at);
        }
        if (id == 0x01) {
            entities.clear(); // login() puts the player's new entity back
        } else if (now != dimension) {
            entities.keySet().removeIf(entity -> entity != self);
        }
        dimension = now;
    }

    /**
     * Login: the player's own entity never gets a spawn packet, so remember it here. Its
     * metadata (sneaking, sprinting, ...) then gets the same rewrite as other players'.
     */
    private ByteBuf login(ByteBuf in) {
        self = in.getInt(in.readerIndex() + 1);
        entities.put(self, Kind.PLAYER);
        return in;
    }

    /** Entity properties (0x2C) with the player's base walking speed. */
    private ByteBuf playerSpeed(ByteBuf like) {
        ByteBuf out = create(like, 0x2C);
        out.writeInt(self);
        out.writeInt(1); // one property
        writeString(out, MOVEMENT_SPEED);
        out.writeDouble(PLAYER_SPEED);
        if (propertyModifiers) {
            out.writeShort(0); // no modifiers
        }
        return out;
    }

    /** Chat from the server is JSON in 1.6. Colour codes (§) inside the text still work. */
    private static ByteBuf chat(ByteBuf in) {
        in.skipBytes(1);
        String message = readString(in);
        ByteBuf out = create(in, 0x03);
        writeString(out, "{\"text\":\"" + escapeJson(message) + "\"}");
        return out;
    }

    /** Health became a float. */
    private static ByteBuf updateHealth(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0x08);
        out.writeFloat(in.readShort());
        copyRest(in, out); // food, saturation
        return out;
    }

    private ByteBuf spawn(ByteBuf in, int entity, Kind kind) {
        entities.put(entity, kind);
        if (kind != Kind.PLAYER) {
            return in; // objects carry no metadata in their spawn packet
        }
        // Named entity spawn: fixed fields, then metadata.
        in.skipBytes(1);
        ByteBuf out = create(in, 0x14);
        copy(in, out, Integer.BYTES);
        writeString(out, readString(in));
        copy(in, out, 3 * Integer.BYTES + 2 + Short.BYTES); // x, y, z, yaw, pitch, held item
        metadata(in, out, kind);
        return out;
    }

    private ByteBuf mobSpawn(ByteBuf in) {
        int entity = in.getInt(in.readerIndex() + 1);
        Kind kind = in.getByte(in.readerIndex() + 5) == WOLF ? Kind.WOLF : Kind.LIVING;
        entities.put(entity, kind);
        in.skipBytes(1);
        ByteBuf out = create(in, 0x18);
        copy(in, out, Integer.BYTES + 1 + 3 * Integer.BYTES + 3 + 3 * Short.BYTES); // up to the metadata
        metadata(in, out, kind);
        return out;
    }

    private ByteBuf destroyEntities(ByteBuf in) {
        int count = in.getByte(in.readerIndex() + 1);
        for (int i = 0; i < count; i++) {
            entities.remove(in.getInt(in.readerIndex() + 2 + i * Integer.BYTES));
        }
        return in;
    }

    /** 1.6 adds "is a leash"; 1.5 only knows riding. */
    private static ByteBuf attachEntity(ByteBuf in) {
        ByteBuf out = create(in, 0x27);
        in.skipBytes(1);
        copyRest(in, out);
        out.writeByte(0);
        return out;
    }

    private ByteBuf entityMetadata(ByteBuf in) {
        in.skipBytes(1);
        int entity = in.readInt();
        ByteBuf out = create(in, 0x28);
        out.writeInt(entity);
        metadata(in, out, entities.getOrDefault(entity, Kind.OTHER));
        return out;
    }

    /** The amount became an int. */
    private static ByteBuf statistic(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0xC8);
        out.writeInt(in.readInt());
        out.writeInt(in.readByte());
        return out;
    }

    /** Fly and walk speed: bytes of 1/255 in 1.5, floats in 1.6. */
    private static ByteBuf abilitiesToClient(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0xCA);
        copy(in, out, 1); // flags
        out.writeFloat(in.readUnsignedByte() / 255f);
        out.writeFloat(in.readUnsignedByte() / 255f);
        return out;
    }

    /**
     * Copies a metadata list (1.5 layout) and rewrites the entries 1.6 changed:
     * <ul>
     *   <li>players and mobs: potion colour (int) index 8 -> 7;</li>
     *   <li>players: index 17 dropped (1.5 byte, 1.6 float "absorption", which 1.2.5 does not have);</li>
     *   <li>wolves: health at index 18, int -> float;</li>
     *   <li>boats and minecarts: damage at index 19, int -> float.</li>
     * </ul>
     */
    private static void metadata(ByteBuf in, ByteBuf out, Kind kind) {
        boolean living = kind == Kind.PLAYER || kind == Kind.WOLF || kind == Kind.LIVING;
        while (true) {
            int header = in.readUnsignedByte();
            if (header == 0x7F) {
                out.writeByte(0x7F);
                return;
            }
            int type = header >> 5;
            int index = header & 0x1F;

            if (living && index == 8 && type == TYPE_INT) {
                out.writeByte(TYPE_INT << 5 | 7);
                copy(in, out, Integer.BYTES);
            } else if (kind == Kind.PLAYER && index == 17) {
                skipValue(type, in);
            } else if (type == TYPE_INT && ((kind == Kind.WOLF && index == 18)
                    || ((kind == Kind.BOAT || kind == Kind.MINECART) && index == 19))) {
                out.writeByte(TYPE_FLOAT << 5 | index);
                out.writeFloat(in.readInt());
            } else {
                out.writeByte(header);
                copyValue(type, in, out);
            }
        }
    }

    /** Copies one metadata value in the 1.4.4+ layout (items are full slots). */
    private static void copyValue(int type, ByteBuf in, ByteBuf out) {
        int start = in.readerIndex();
        skipValue(type, in);
        out.writeBytes(in, start, in.readerIndex() - start);
    }

    private static void skipValue(int type, ByteBuf in) {
        switch (type) {
            case 0 -> in.skipBytes(1);
            case 1 -> in.skipBytes(2);
            case 2, 3 -> in.skipBytes(4);
            case 4 -> in.skipBytes(in.readShort() * Character.BYTES);
            case 5 -> {
                if (in.readShort() >= 0) {
                    in.skipBytes(1 + Short.BYTES);
                    short nbt = in.readShort();
                    if (nbt > 0) {
                        in.skipBytes(nbt);
                    }
                }
            }
            case 6 -> in.skipBytes(12);
            default -> {
                // type 7 does not exist and carries no value
            }
        }
    }

    private static Kind objectKind(int type) {
        return switch (type) {
            case BOAT -> Kind.BOAT;
            case MINECART -> Kind.MINECART;
            default -> Kind.OTHER;
        };
    }

    // ------------------------------------------------------------------ client -> server

    @Override
    public void toServer(ByteBuf packet, List<ByteBuf> out) {
        ByteBuf result = switch (Packets.id(packet)) {
            case 0x13 -> entityAction(packet);
            case 0x1B -> null; // steering (horses, vehicles): 1.5 has no such packet
            case 0xCA -> abilitiesToServer(packet);
            default -> packet;
        };
        if (result != packet) {
            packet.release();
        }
        if (result != null) {
            out.add(result);
        }
    }

    /** 1.6 adds a jump boost (horses) and actions for horses; both are dropped. */
    private static ByteBuf entityAction(ByteBuf in) {
        in.skipBytes(1);
        int entity = in.readInt();
        int action = in.readByte();
        if (action < 1 || action > LAST_OLD_ACTION) {
            return null;
        }
        ByteBuf out = create(in, 0x13);
        out.writeInt(entity);
        out.writeByte(action);
        return out;
    }

    private static ByteBuf abilitiesToServer(ByteBuf in) {
        in.skipBytes(1);
        ByteBuf out = create(in, 0xCA);
        copy(in, out, 1); // flags
        out.writeByte(Math.round(in.readFloat() * 255));
        out.writeByte(Math.round(in.readFloat() * 255));
        return out;
    }

    // ------------------------------------------------------------------ helpers

    public static String escapeJson(String text) {
        StringBuilder json = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (c < 0x20) {
                        json.append(String.format("\\u%04x", (int) c));
                    } else {
                        json.append(c);
                    }
                }
            }
        }
        return json.toString();
    }
}
