package chronus.network;

import chronus.protocol.LegacyStrings;
import chronus.protocol.ProtocolVersion;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;

import java.util.Locale;
import java.util.Map;

/**
 * Shows players by their current name, while the servers know them by their fixed server name
 * (see {@code chronus.players.PlayerNames}). Three server packets carry names to the client, the
 * same way in every version:
 *
 * <pre>
 *   0x14 named entity spawn: int entity id, string name, ...   the name above the head (and the skin)
 *   0xC9 player list item:   string name, boolean, short ping  the tab list
 *   0x03 chat:               string text                        chat lines (JSON from 1.6 on)
 * </pre>
 *
 * Only whole names are replaced: a word made of name characters (letters, digits, _) that is the
 * server name of a renamed player. Everything around it stays, so prefixes and colours
 * ({@code §c[Admin] Dave}) are kept; a colour code is never part of a word. Each word is looked
 * at once, so names that swap places do not chain.
 */
final class NameDisplay {

    static final int NAMED_ENTITY_SPAWN = 0x14;

    /** Longest name in the tab list and above the head; a longer current name is not shown there. */
    private static final int MAX_NAME_LENGTH = 16;

    /** Longest chat line a client before 1.6 accepts (it disconnects on a longer one). */
    private static final int MAX_CHAT_LENGTH = 119;

    private NameDisplay() {
    }

    /**
     * The packet with names replaced, or null if nothing changes (the caller keeps the original).
     *
     * @param names   server name (lower case) to the name to show
     * @param version the server's version: the packet's layout
     */
    static ByteBuf rewrite(ByteBufAllocator alloc, ByteBuf packet, Map<String, String> names, ProtocolVersion version) {
        if (names.isEmpty()) {
            return null;
        }
        int id = packet.getUnsignedByte(packet.readerIndex());
        return switch (id) {
            case NAMED_ENTITY_SPAWN -> renameField(alloc, packet, 1 + Integer.BYTES, names);
            case ServerPackets.PLAYER_INFO -> renameField(alloc, packet, 1, names);
            case ServerPackets.CHAT -> chat(alloc, packet, names, version);
            default -> null;
        };
    }

    /** Replaces the string at {@code offset} (a whole name) if it is a renamed player's server name. */
    private static ByteBuf renameField(ByteBufAllocator alloc, ByteBuf packet, int offset, Map<String, String> names) {
        ByteBuf in = packet.duplicate().skipBytes(offset);
        String name = LegacyStrings.tryRead(in, Short.MAX_VALUE);
        if (name == null) {
            return null;
        }
        String shown = names.get(name.toLowerCase(Locale.ROOT));
        if (shown == null || shown.length() > MAX_NAME_LENGTH) {
            return null;
        }
        return replaceString(alloc, packet, offset, in.readerIndex() - packet.readerIndex(), shown);
    }

    private static ByteBuf chat(ByteBufAllocator alloc, ByteBuf packet, Map<String, String> names, ProtocolVersion version) {
        ByteBuf in = packet.duplicate().skipBytes(1);
        String text = LegacyStrings.tryRead(in, Short.MAX_VALUE);
        if (text == null) {
            return null;
        }
        String shown = replaceNames(text, names);
        if (shown.equals(text)) {
            return null;
        }
        if (!version.atLeast(ProtocolVersion.V1_6_1) && shown.length() > MAX_CHAT_LENGTH) {
            if (text.length() <= MAX_CHAT_LENGTH) {
                shown = shown.substring(0, MAX_CHAT_LENGTH); // a longer name must not get the client kicked
            }
        }
        return replaceString(alloc, packet, 1, in.readerIndex() - packet.readerIndex(), shown);
    }

    /** Replaces every whole word that is a key of {@code names} (any case) by its value. */
    static String replaceNames(String text, Map<String, String> names) {
        StringBuilder out = null;
        int i = 0;
        int copied = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '§') {
                i += 2; // a colour or format code: never part of a name
                continue;
            }
            if (!nameChar(c)) {
                i++;
                continue;
            }
            int start = i;
            while (i < text.length() && nameChar(text.charAt(i))) {
                i++;
            }
            String shown = names.get(text.substring(start, i).toLowerCase(Locale.ROOT));
            if (shown != null) {
                if (out == null) {
                    out = new StringBuilder(text.length() + 16);
                }
                out.append(text, copied, start).append(shown);
                copied = i;
            }
        }
        if (out == null) {
            return text;
        }
        return out.append(text, Math.min(copied, text.length()), text.length()).toString();
    }

    private static boolean nameChar(char c) {
        return c == '_' || (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** The packet with the string from {@code start} to {@code end} (offsets in the packet) replaced by {@code value}. */
    private static ByteBuf replaceString(ByteBufAllocator alloc, ByteBuf packet, int start, int end, String value) {
        int from = packet.readerIndex();
        ByteBuf out = alloc.buffer(packet.readableBytes() + value.length() * 2);
        out.writeBytes(packet, from, start);
        LegacyStrings.write(out, value);
        out.writeBytes(packet, from + end, packet.readableBytes() - end);
        return out;
    }
}
