package chronus.network;

import chronus.protocol.LegacyStrings;
import chronus.protocol.ProtocolVersion;
import chronus.protocol.v1_6.Translation1_6;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;

import java.nio.charset.StandardCharsets;

/**
 * The packets Chronus writes itself when it moves a player between servers. Packets towards
 * the client are injected where the server's packets come in, so they go through the player's
 * translation like any server packet: they are written in the layout of the server's version.
 */
final class ServerPackets {

    static final int LOGIN = 0x01;
    static final int CHAT = 0x03;
    static final int RESPAWN = 0x09;
    static final int BLOCK_CHANGE = 0x35;
    static final int PLAYER_INFO = 0xC9;
    static final int CUSTOM_PAYLOAD = 0xFA;
    static final int DISCONNECT = 0xFF;

    /** Longest chat message a 1.2.5 client shows. */
    private static final int MAX_CHAT_LENGTH = 119;

    private ServerPackets() {
    }

    /** Server to client: a chat line (JSON from 1.6 on). */
    static ByteBuf chat(ByteBufAllocator alloc, ProtocolVersion version, String text) {
        ByteBuf out = alloc.buffer();
        out.writeByte(CHAT);
        String line = text.length() > MAX_CHAT_LENGTH ? text.substring(0, MAX_CHAT_LENGTH) : text;
        LegacyStrings.write(out, version.atLeast(ProtocolVersion.V1_6_1)
                ? "{\"text\":\"" + Translation1_6.escapeJson(line) + "\"}" : line);
        return out;
    }

    /**
     * Server to client: respawn into {@code dimension}, with the world settings of {@code login}.
     * The same layout in every version: int dimension, byte difficulty, byte game mode, short
     * world height, string level type.
     */
    static ByteBuf respawn(ByteBufAllocator alloc, int dimension, ServerLogin login) {
        ByteBuf out = alloc.buffer();
        out.writeByte(RESPAWN);
        out.writeInt(dimension);
        out.writeByte(login.difficulty());
        out.writeByte(login.gameMode());
        out.writeShort(login.worldHeight());
        LegacyStrings.write(out, login.levelType());
        return out;
    }

    /** Server to client: take {@code name} off the tab list (the same in every version). */
    static ByteBuf removeFromTabList(ByteBufAllocator alloc, String name) {
        ByteBuf out = alloc.buffer();
        out.writeByte(PLAYER_INFO);
        LegacyStrings.write(out, name);
        out.writeBoolean(false); // not online
        out.writeShort(0);       // ping
        return out;
    }

    /** Client to server: a plugin message, such as REGISTER for a channel (the same in every version). */
    static ByteBuf customPayload(ByteBufAllocator alloc, String channel, String data) {
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > Short.MAX_VALUE) {
            // The length would not fit, and the server would read the rest as packets of its own.
            throw new IllegalArgumentException("plugin message of " + bytes.length + " bytes");
        }
        ByteBuf out = alloc.buffer();
        out.writeByte(CUSTOM_PAYLOAD);
        LegacyStrings.write(out, channel);
        out.writeShort(bytes.length);
        out.writeBytes(bytes);
        return out;
    }

    /**
     * The fields of a server's login packet that a switch needs.
     *
     * <pre>
     *   1.2.5: int entity id, string (unused), string level type, int game mode, int dimension,
     *          byte difficulty, unsigned byte world height, unsigned byte max players
     *   1.3+:  int entity id, string level type, byte game mode, byte dimension, byte difficulty,
     *          byte (unused), byte max players; the world height is always 256. A Forge server
     *          sends an FML client the dimension as an int.
     * </pre>
     */
    record ServerLogin(int entityId, String levelType, int gameMode, int dimension, int difficulty, int worldHeight) {

        static ServerLogin read(ByteBuf packet, ProtocolVersion version) {
            ByteBuf in = packet.duplicate().skipBytes(1);
            int entityId = in.readInt();
            if (version.atLeast(ProtocolVersion.V1_3)) {
                String levelType = LegacyStrings.tryRead(in, Short.MAX_VALUE);
                int gameMode = in.readByte();
                // Then dimension, difficulty, unused, max players. A Forge server sends an FML
                // client the dimension as an int (dimension ids beyond a byte): 3 bytes more.
                int dimension = in.readableBytes() >= 7 ? in.readInt() : in.readByte();
                int difficulty = in.readByte();
                return new ServerLogin(entityId, levelType, gameMode, dimension, difficulty, 256);
            }
            LegacyStrings.tryRead(in, Short.MAX_VALUE);
            String levelType = LegacyStrings.tryRead(in, Short.MAX_VALUE);
            int gameMode = in.readInt();
            int dimension = in.readInt();
            int difficulty = in.readByte();
            int worldHeight = in.readUnsignedByte();
            return new ServerLogin(entityId, levelType, gameMode, dimension, difficulty, worldHeight);
        }
    }

    /**
     * 0x35 block change with the block type widened from a byte to an int, for a Forge 1.2.5
     * client that reads it as an int (see {@link PlayerSession#client4096}): int x, byte y,
     * int z, byte type, byte meta becomes int x, byte y, int z, int type, byte meta.
     */
    static ByteBuf widenBlockChange(ByteBufAllocator alloc, ByteBuf packet) {
        ByteBuf in = packet.duplicate();
        ByteBuf out = alloc.buffer(15);
        out.writeBytes(in, 1 + 4 + 1 + 4);        // id, x, y, z
        out.writeInt(in.readUnsignedByte());       // type
        out.writeBytes(in, 1);                     // meta
        return out;
    }
}
