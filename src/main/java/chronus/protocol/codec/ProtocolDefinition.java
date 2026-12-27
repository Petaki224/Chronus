package chronus.protocol.codec;

import java.util.BitSet;
import java.util.List;

/**
 * All packets of one protocol version, per direction.
 *
 * <p>A version class (such as {@code Protocol1_2_5}) builds one instance with
 * {@link #clientbound}, {@link #serverbound} and {@link #both}, once, at class load.
 * After that the definition is only read, so it can be shared by every connection.
 *
 * <p>Most packets stay the same from one version to the next, so a newer version is
 * usually {@linkplain #basedOn based on} the one before it: it starts as a copy, and only
 * the packets that changed are defined again (or {@linkplain #remove removed}).
 */
public final class ProtocolDefinition {

    private final String name;
    private final int version;
    private final PacketDefinition[] clientbound = new PacketDefinition[256];
    private final PacketDefinition[] serverbound = new PacketDefinition[256];

    /** Ids defined by this version itself (not inherited), to catch a packet defined twice. */
    private final BitSet ownClientbound = new BitSet(256);
    private final BitSet ownServerbound = new BitSet(256);

    /**
     * An empty definition, for the oldest version.
     *
     * @param name    the Minecraft version, e.g. "1.2.5"
     * @param version the protocol number the client sends when it joins, e.g. 29
     */
    public ProtocolDefinition(String name, int version) {
        this.name = name;
        this.version = version;
    }

    /**
     * A definition that starts as a copy of {@code base}. Packets defined on it replace
     * the inherited ones with the same id.
     */
    public static ProtocolDefinition basedOn(ProtocolDefinition base, String name, int version) {
        ProtocolDefinition definition = new ProtocolDefinition(name, version);
        System.arraycopy(base.clientbound, 0, definition.clientbound, 0, 256);
        System.arraycopy(base.serverbound, 0, definition.serverbound, 0, 256);
        return definition;
    }

    public String name() {
        return name;
    }

    public int version() {
        return version;
    }

    public ProtocolDefinition clientbound(int id, String packetName, FieldType... fields) {
        register(clientbound, ownClientbound, id, packetName, fields);
        return this;
    }

    public ProtocolDefinition serverbound(int id, String packetName, FieldType... fields) {
        register(serverbound, ownServerbound, id, packetName, fields);
        return this;
    }

    public ProtocolDefinition both(int id, String packetName, FieldType... fields) {
        register(clientbound, ownClientbound, id, packetName, fields);
        register(serverbound, ownServerbound, id, packetName, fields);
        return this;
    }

    /** Removes an inherited packet that this version no longer has in the given direction. */
    public ProtocolDefinition remove(Direction direction, int id) {
        (direction == Direction.CLIENTBOUND ? clientbound : serverbound)[id] = null;
        return this;
    }

    /** The packet with this id in this direction, or {@code null} if the version has no such packet. */
    public PacketDefinition packet(Direction direction, int id) {
        return (direction == Direction.CLIENTBOUND ? clientbound : serverbound)[id];
    }

    private void register(PacketDefinition[] table, BitSet own, int id, String packetName, FieldType[] fields) {
        if (own.get(id)) {
            throw new IllegalStateException(name + ": packet id " + id + " defined twice");
        }
        own.set(id);
        table[id] = new PacketDefinition(id, packetName, List.of(fields));
    }
}
