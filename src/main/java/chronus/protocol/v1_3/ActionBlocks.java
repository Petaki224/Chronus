package chronus.protocol.v1_3;

import io.netty.buffer.ByteBuf;

import java.util.HashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Remembers where the blocks are that receive block actions: note blocks, pistons and chests.
 *
 * <p>From 1.3 on, a block action (0x36: note played, piston moved, chest lid opened) carries
 * the id of the block it is for, and the client hands the action to that block. 1.2.5 does
 * not send that id. So this class reads the block ids out of every chunk the server sends
 * (and every block change after it) and keeps the positions of just these few block types,
 * to fill in the id when an action arrives.
 */
final class ActionBlocks {

    /** Block ids that get block actions in 1.2.5: note block, sticky piston, piston, chest. */
    private static final boolean[] TRACKED = new boolean[256];

    static {
        for (int id : new int[] {25, 29, 33, 54}) {
            TRACKED[id] = true;
        }
    }

    private static final int SECTION_BLOCKS = 16 * 16 * 16;

    /** Per chunk column (key: x and z packed into a long): position in the column -> block id. */
    private final Map<Long, Map<Integer, Integer>> columns = new HashMap<>();

    /** The block id at a world position, or 0 if it is not a tracked block. */
    int blockAt(int x, int y, int z) {
        Map<Integer, Integer> column = columns.get(columnKey(x >> 4, z >> 4));
        if (column == null) {
            return 0;
        }
        return column.getOrDefault(localIndex(x & 15, y, z & 15), 0);
    }

    /**
     * Reads a 1.2.5 chunk packet's data (zlib compressed). The data holds, per section in
     * {@code sectionMask}, 4096 block ids first (then light and other arrays, not needed here).
     */
    void chunk(int chunkX, int chunkZ, boolean fullColumn, int sectionMask, ByteBuf compressed) {
        long key = columnKey(chunkX, chunkZ);
        Map<Integer, Integer> column = fullColumn ? new HashMap<>() : columns.computeIfAbsent(key, k -> new HashMap<>());
        if (!fullColumn) {
            // Sections that are sent again are replaced completely.
            column.keySet().removeIf(index -> (sectionMask & (1 << ((index >> 8) >> 4))) != 0);
        }

        int sections = Integer.bitCount(sectionMask & 0xFFFF);
        byte[] blocks = inflate(compressed, sections * SECTION_BLOCKS);
        int offset = 0;
        for (int section = 0; section < 16; section++) {
            if ((sectionMask & (1 << section)) == 0) {
                continue;
            }
            for (int i = 0; i < SECTION_BLOCKS; i++) {
                int id = blocks[offset + i] & 0xFF;
                if (TRACKED[id]) {
                    // Within a section the index is y << 8 | z << 4 | x.
                    column.put(((section << 4) + (i >> 8)) << 8 | (i & 0xFF), id);
                }
            }
            offset += SECTION_BLOCKS;
        }

        if (column.isEmpty()) {
            columns.remove(key);
        } else {
            columns.put(key, column);
        }
    }

    /** Forgets every block: the client is in a new world. */
    void clear() {
        columns.clear();
    }

    void unload(int chunkX, int chunkZ) {
        columns.remove(columnKey(chunkX, chunkZ));
    }

    /** A single block changed (0x35, or one record of 0x34). */
    void blockChange(int x, int y, int z, int id) {
        long key = columnKey(x >> 4, z >> 4);
        int index = localIndex(x & 15, y, z & 15);
        if (id >= 0 && id < 256 && TRACKED[id]) {
            columns.computeIfAbsent(key, k -> new HashMap<>()).put(index, id);
        } else {
            Map<Integer, Integer> column = columns.get(key);
            if (column != null) {
                column.remove(index);
            }
        }
    }

    private static long columnKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    private static int localIndex(int x, int y, int z) {
        return (y & 0xFF) << 8 | z << 4 | x;
    }

    /** Inflates the first {@code length} bytes of zlib data; a short or broken stream gives zeros. */
    private static byte[] inflate(ByteBuf compressed, int length) {
        byte[] input = new byte[compressed.readableBytes()];
        compressed.getBytes(compressed.readerIndex(), input);
        byte[] output = new byte[length];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(input);
            int done = 0;
            while (done < length && !inflater.finished() && !inflater.needsInput()) {
                int n = inflater.inflate(output, done, length - done);
                if (n == 0) {
                    // No progress: the data asks for a preset dictionary, or is broken. Looping on
                    // would keep the network thread busy for ever.
                    break;
                }
                done += n;
            }
        } catch (DataFormatException e) {
            // Leave the rest as air: only block actions lose their block id.
        } finally {
            inflater.end();
        }
        return output;
    }
}
