package chronus.network;

import chronus.protocol.LegacyStrings;
import chronus.protocol.PacketIds;
import chronus.protocol.ProtocolVersion;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;

import java.util.List;

/**
 * What Chronus needs to log a player in to any backend, gathered once during their own login.
 *
 * <ul>
 *   <li>The join in the 1.2.5 layout ({@link #legacyHandshake}, {@link #legacyLogin}): for a 1.2.5
 *       client exactly what it sent (a Forge client marks its login), for a newer client one
 *       written for it (it is translated on 1.2.5 servers).</li>
 *   <li>For a 1.3+ client, the packets it sent during its login besides the handshake and the
 *       encryption ({@link #loginPackets}, in order): settings, plugin channel registrations and,
 *       from a Forge client, FML's own login packet. A server of the client's version gets them
 *       again, so it sees the same client.</li>
 * </ul>
 */
final class JoinData {

    /** The "mode" a Forge 1.2.5 client puts in its login request (ForgeHooks), instead of 0. */
    static final int FORGE_1_2_5_MARKER = 68066119;

    private final String host;
    private final int port;
    private final ByteBuf legacyHandshake;
    private final ByteBuf legacyLogin;
    private final List<ByteBuf> loginPackets;

    JoinData(String host, int port, ByteBuf legacyHandshake, ByteBuf legacyLogin, List<ByteBuf> loginPackets) {
        this.host = host;
        this.port = port;
        this.legacyHandshake = legacyHandshake;
        this.legacyLogin = legacyLogin;
        this.loginPackets = List.copyOf(loginPackets);
    }

    /** The 1.2.5 handshake; the caller owns the returned buffer. */
    ByteBuf legacyHandshake() {
        return legacyHandshake.retainedDuplicate();
    }

    /** The 1.2.5 login request; the caller owns the returned buffer. */
    ByteBuf legacyLogin() {
        return legacyLogin.retainedDuplicate();
    }

    /** The 1.3+ handshake for a server of {@code version}: byte protocol, string name, string host, int port. */
    ByteBuf handshake(ByteBufAllocator alloc, ProtocolVersion version, String username) {
        ByteBuf out = alloc.buffer();
        out.writeByte(PacketIds.HANDSHAKE);
        out.writeByte(version.protocol());
        LegacyStrings.write(out, username);
        LegacyStrings.write(out, host);
        out.writeInt(port);
        return out;
    }

    /**
     * A 1.2.5 handshake with {@code name}: string "name;host:port" (as a 1.2.5 client writes it;
     * without host and port if the client sent none).
     */
    static ByteBuf legacyHandshake(ByteBufAllocator alloc, String name, String host, int port) {
        ByteBuf out = alloc.buffer();
        out.writeByte(PacketIds.HANDSHAKE);
        String address = host.isEmpty() && port < 0 ? "" : ";" + host + (port >= 0 ? ":" + port : "");
        LegacyStrings.write(out, name + address);
        return out;
    }

    /**
     * The 1.2.5 login request {@code login} (id, int protocol, string name, the rest) with
     * {@code name} in place of the client's: everything else stays as the client sent it (a Forge
     * client's marker). The caller owns the result; {@code login} is left as it is.
     */
    static ByteBuf renamedLogin(ByteBufAllocator alloc, ByteBuf login, String name) {
        ByteBuf in = login.duplicate();
        int start = in.readerIndex();
        in.skipBytes(1 + Integer.BYTES);
        int nameStart = in.readerIndex() - start;
        int nameLength = in.readUnsignedShort();
        int rest = nameStart + Short.BYTES + nameLength * 2;
        ByteBuf out = alloc.buffer(login.readableBytes() + name.length() * 2);
        out.writeBytes(login, start, nameStart);
        LegacyStrings.write(out, name);
        out.writeBytes(login, start + rest, login.readableBytes() - rest);
        return out;
    }

    /** The client's other login packets (1.3+), for a server of its version; the caller owns the buffers. */
    List<ByteBuf> loginPackets() {
        return loginPackets.stream().map(ByteBuf::retainedDuplicate).toList();
    }

    void release() {
        legacyHandshake.release();
        legacyLogin.release();
        loginPackets.forEach(ByteBuf::release);
    }
}
