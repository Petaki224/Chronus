package chronus.network;

import chronus.config.ServerInfo;
import chronus.protocol.LegacyStrings;
import chronus.protocol.ProtocolVersion;
import chronus.protocol.codec.Direction;
import chronus.protocol.translation.Packets;
import chronus.protocol.translation.TranslationStep;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.util.ReferenceCountUtil;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * One connection from Chronus to a backend for one player, and the handler on it that sees
 * every server packet first.
 *
 * <pre>
 *   backend: [decrypt] -> framing -> login -> this -> [creative -> translation] -> relay -> client
 * </pre>
 *
 * <b>Framing.</b> A server with ChronusBridge marks its own packets ({@link BridgeDecoder});
 * then mods do not matter and the client's bytes go to it unchanged. Any other server is read
 * with the packet layout of its version ({@link PacketFramer}), and so is the client.
 *
 * <p><b>Translation.</b> A 1.2.5 server also takes players of newer versions: their packets are
 * translated both ways. Any other server takes players of its own version only; nothing is
 * translated then. The translation steps and the creative inventory copy start fresh on every
 * server, as the client starts a fresh world.
 *
 * <p>Before the server's login, a switching player is still in the old world: only plugin
 * messages (a Forge server's mod list check) reach the client then. After the login it watches
 * for kicks, the tab list and Chronus plugin messages, and passes the rest on. When the
 * connection closes, it tells the {@link PlayerSession} instead of closing the client.
 */
final class ServerConnection extends ChannelInboundHandlerAdapter {

    static final String NAME = "chronus-server";

    private static final Logger LOG = Logger.getLogger(ServerConnection.class.getName());

    private final PlayerSession session;
    private final ServerInfo server;
    private final BackendProbe.Result info;
    private final List<TranslationStep> chain;
    /** Only translated clients (1.3+ on a 1.2.5 server) need it; null otherwise. */
    private final CreativeInventory creative;

    private Channel backend;
    private ChannelHandlerContext ctx;
    private PacketFramer framer;
    private SecretKey secret;
    private boolean loggedIn;
    private boolean leaving;
    /**
     * Packets this server sent after its login while the player is not on it yet (the switch waits
     * for the old server, see {@link PlayerSession#loggedIn}): they must reach the client after the
     * login, so they wait here, and no more is read, until {@link #release}. Null when not holding.
     */
    private List<ByteBuf> held;

    /** Bytes sent to the server (after the bridge greeting), and the last boundary it reported. */
    private long sent;
    private long consumed;

    /** Whether this server sends 0x35 with an int block type (Forge 1.2.5 with 4096 block ids). */
    private boolean server4096;

    /** Whether this is the second try after the server's connection throttle dropped the first. */
    private final boolean retried;
    /** Whether the connection came right after another one to the server (its throttle may drop it). */
    private boolean soonAfterAnother;
    /** Whether the server has sent anything on this connection. */
    private boolean heard;
    /** Whether a plugin on the server (ChronusPortals) checks the permission for /server. */
    private boolean guarded;
    /** Whether the packet {@link #channelRead} is handling has been passed on or released. */
    private boolean handedOver;
    /** The bridge's reader, for its link version; null without the bridge. */
    private BridgeDecoder bridgeDecoder;
    /** The key ChronusCore on this server gave for this player (see {@link PlayerSession#sendStaffState}); null without it. */
    private String coreKey;
    /** What ChronusCore says: the player is staff here, and may reset staff passwords. */
    private boolean staff;
    private boolean canReset;

    ServerConnection(PlayerSession session, ServerInfo server, BackendProbe.Result info, boolean retried) {
        this.session = session;
        this.server = server;
        this.info = info;
        this.retried = retried;
        this.chain = translated() ? session.version().newTranslationChain() : List.of();
        this.creative = translated() ? new CreativeInventory() : null;
    }

    ServerInfo server() {
        return server;
    }

    /** A fresh connection to the same server, for the second try after the throttle. */
    ServerConnection retry() {
        return new ServerConnection(session, server, info, true);
    }

    /** Set by the connector: whether this connection came right after another one to the server. */
    void soonAfterAnother(boolean soon) {
        this.soonAfterAnother = soon;
    }

    ProtocolVersion version() {
        return info.version();
    }

    boolean bridge() {
        return info.bridge();
    }

    /** What Chronus knew about the server when it opened this connection. */
    BackendProbe.Result info() {
        return info;
    }

    /** Whether the player's packets are translated (a newer client on a 1.2.5 server). */
    boolean translated() {
        return session.version() != info.version();
    }

    boolean guarded() {
        return guarded;
    }

    void guard() {
        guarded = true;
    }

    /** The key ChronusCore gave for this player; null if the server has no ChronusCore (or has not said yet). */
    String coreKey() {
        return coreKey;
    }

    void core(String key) {
        coreKey = key;
    }

    /** Whether ChronusCore says the player is staff on this server. */
    boolean staff() {
        return staff;
    }

    /** Whether ChronusCore says the player may reset staff passwords (chronus.staff.reset). */
    boolean canReset() {
        return canReset;
    }

    void staff(boolean isStaff, boolean mayReset) {
        staff = isStaff;
        canReset = isStaff && mayReset;
    }

    /** The bridge's link version (see {@link BridgeLink}); 0 without the bridge. */
    int bridgeVersion() {
        return bridgeDecoder != null ? bridgeDecoder.version() : 0;
    }

    /** Whether the client's bytes go to this server unchanged (the bridge finds the packets). */
    boolean rawClient() {
        return bridge() && !translated();
    }

    /** The backend channel; null until the connection is up. */
    Channel backend() {
        return backend;
    }

    boolean leaving() {
        return leaving;
    }

    boolean loggedIn() {
        return loggedIn;
    }

    SecretKey secret() {
        return secret;
    }

    void secret(SecretKey secret) {
        this.secret = secret;
    }

    /** Whether the server has read every byte sent to it, as far as it reported: then the next byte starts a packet. */
    boolean drained() {
        return consumed == sent;
    }

    /** Sets up the backend pipeline on a fresh connection (see the class comment) and starts the login. */
    void connected(Channel backend) {
        this.backend = backend;
        Channel client = session.client();
        ChannelPipeline pipeline = backend.pipeline();
        pipeline.addLast("chronus-heard", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                heard = true;
                ctx.pipeline().remove(this);
                ctx.fireChannelRead(msg);
            }
        });
        if (bridge()) {
            bridgeDecoder = new BridgeDecoder();
            pipeline.addLast(BridgeDecoder.NAME, bridgeDecoder);
        } else {
            framer = new PacketFramer(version().definition(), Direction.CLIENTBOUND, client,
                    session.config().advanced().packets().maxServerPacket());
            pipeline.addLast(PacketFramer.NAME, framer);
        }
        BackendHandshakeHandler login = new BackendHandshakeHandler(session, this);
        pipeline.addLast(BackendHandshakeHandler.NAME, login).addLast(NAME, this);
        if (creative != null) {
            pipeline.addLast(CreativeInventory.SERVER_NAME, creative.fromServer())
                    .addLast(TranslationHandler.NAME, new TranslationHandler(chain, Direction.CLIENTBOUND, client));
        }
        pipeline.addLast(RelayHandler.NAME, new RelayHandler(client));
        if (bridge()) {
            backend.write(Unpooled.wrappedBuffer(BridgeLink.GREETING)); // not counted: the bridge counts after it
        }
        login.start();
        backend.read();
    }

    /**
     * Points the client connection at this server: client packets go here from now on (see
     * {@link ClientConnection}). The client side is set up for this server:
     *
     * <pre>
     *   client: [decrypt] -> [framer (client version)] -> [translation -> item filter -> creative] -> ClientConnection
     * </pre>
     *
     * Without framer for a server with the bridge (unless translated) once its login is through
     * (see {@link #clientLoggedIn}); translation, the
     * {@link ItemFilter} (newer items are unknown to a 1.2.5 server) and the creative inventory
     * only for a translated client. Called at a packet boundary of the client's stream: bytes the
     * framer still holds when it goes are the start of the next packet and go here unchanged.
     */
    void attachClient() {
        Channel client = session.client();
        ChannelPipeline pipeline = client.pipeline();
        session.attach(this);
        if (pipeline.get(ClientConnection.NAME) == null) {
            pipeline.addLast(ClientConnection.NAME, new ClientConnection(session));
        }
        if (translated()) {
            TranslationHandler translation = new TranslationHandler(chain, Direction.SERVERBOUND, client);
            if (pipeline.get(TranslationHandler.NAME) == null) {
                if (pipeline.get(ItemFilter.NAME) != null) {
                    pipeline.remove(ItemFilter.NAME); // added again after the translation
                }
                pipeline.addBefore(ClientConnection.NAME, TranslationHandler.NAME, translation)
                        .addBefore(ClientConnection.NAME, ItemFilter.NAME, new ItemFilter())
                        .addBefore(ClientConnection.NAME, CreativeInventory.CLIENT_NAME, creative.fromClient());
            } else {
                pipeline.replace(TranslationHandler.NAME, TranslationHandler.NAME, translation);
                pipeline.replace(CreativeInventory.CLIENT_NAME, CreativeInventory.CLIENT_NAME, creative.fromClient());
            }
        } else {
            if (pipeline.get(TranslationHandler.NAME) != null) {
                pipeline.remove(CreativeInventory.CLIENT_NAME);
                pipeline.remove(ItemFilter.NAME);
                pipeline.remove(TranslationHandler.NAME);
            }
            // A 1.2.5 server without the bridge is a vanilla one (a modded one needs the bridge): it
            // fails on an item it does not have, such as a mod's from a modded client, so those
            // are taken out. With the bridge the server has the client's mods: everything goes.
            boolean filter = !rawClient() && version() == ProtocolVersion.V1_2_5;
            if (filter && pipeline.get(ItemFilter.NAME) == null) {
                pipeline.addBefore(ClientConnection.NAME, ItemFilter.NAME, new ItemFilter());
            } else if (!filter && pipeline.get(ItemFilter.NAME) != null) {
                pipeline.remove(ItemFilter.NAME);
            }
        }
        boolean framed = pipeline.get(PacketFramer.NAME) != null;
        if ((!rawClient() || !loggedIn) && !framed) {
            String next = pipeline.get(TranslationHandler.NAME) != null ? TranslationHandler.NAME
                    : pipeline.get(ItemFilter.NAME) != null ? ItemFilter.NAME : ClientConnection.NAME;
            pipeline.addBefore(next, PacketFramer.NAME, clientFramer());
        } else if (rawClient() && framed && loggedIn) {
            pipeline.remove(PacketFramer.NAME); // what it holds flows on to ClientConnection, and here
        }
        client.read();
    }

    /**
     * The server's login has arrived on the first join: from now on the client's bytes go to a
     * server with the bridge unchanged. Until then they are read as packets (see
     * {@link ClientConnection}): a client that sends a second handshake before the server has
     * created the player would otherwise be logged in there under another name.
     */
    void clientLoggedIn() {
        ChannelPipeline pipeline = session.client().pipeline();
        if (rawClient() && pipeline.get(PacketFramer.NAME) != null) {
            pipeline.remove(PacketFramer.NAME); // at a packet boundary: what it holds is the start of the next one
        }
    }

    private PacketFramer clientFramer() {
        return new PacketFramer(session.version().definition(), Direction.SERVERBOUND, session.client(),
                session.config().advanced().packets().maxClientPacket());
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof BridgeLink.Consumed report) {
            consumed = report.total();
            session.consumed(this);
            return;
        }
        if (msg instanceof BridgeLink.Command command) {
            session.bridgeCommand(this, command.line());
            return;
        }
        if (msg instanceof BridgeLink.Forward forward) {
            session.forward(this, forward.packet());
            return;
        }
        if (held != null) {
            held.add((ByteBuf) msg);
            return;
        }
        ByteBuf packet = loggedIn ? shownNames(ctx, (ByteBuf) msg) : (ByteBuf) msg;
        boolean outer = handedOver; // a held packet can be handled while another one is
        handedOver = false;
        try {
            handle(ctx, packet);
        } catch (RuntimeException e) {
            // A packet that could not be read (bad data from the server): release it, unless it
            // was passed on or released already.
            if (!handedOver) {
                packet.release();
            }
            throw e;
        } finally {
            handedOver = outer;
        }
    }

    /**
     * Renamed players are shown by their current name, not the server name (see {@link NameDisplay}):
     * the packet itself, or a rewritten copy (the original is released then).
     */
    private ByteBuf shownNames(ChannelHandlerContext ctx, ByteBuf packet) {
        int id = Packets.id(packet);
        if (id != ServerPackets.CHAT && id != ServerPackets.PLAYER_INFO && id != NameDisplay.NAMED_ENTITY_SPAWN) {
            return packet;
        }
        ByteBuf shown;
        try {
            shown = NameDisplay.rewrite(ctx.alloc(), packet, session.services().names().display(), version());
        } catch (RuntimeException e) {
            packet.release();
            throw e;
        }
        if (shown == null) {
            return packet;
        }
        packet.release();
        return shown;
    }

    /** Passes the packet on to the client side (it owns it from now on). */
    private void pass(ChannelHandlerContext ctx, ByteBuf packet) {
        handedOver = true;
        ctx.fireChannelRead(packet);
    }

    /** Releases the packet: it goes no further. */
    private void drop(ByteBuf packet) {
        handedOver = true;
        packet.release();
    }

    private void handle(ChannelHandlerContext ctx, ByteBuf packet) {
        int id = Packets.id(packet);
        if (!loggedIn) {
            beforeLogin(ctx, packet, id);
            return;
        }
        switch (id) {
            case ServerPackets.DISCONNECT -> {
                String reason = reason(packet);
                drop(packet);
                session.lost(this, reason);
            }
            case ServerPackets.PLAYER_INFO -> {
                ByteBuf in = packet.duplicate().skipBytes(1);
                String name = LegacyStrings.tryRead(in, Short.MAX_VALUE);
                session.tabList(name, in.readBoolean());
                pass(ctx, packet);
            }
            case ServerPackets.CUSTOM_PAYLOAD -> {
                String data = chronusMessage(packet);
                if (data == null) {
                    forgeModList(packet);
                    pass(ctx, packet);
                    return;
                }
                drop(packet);
                session.pluginMessage(this, data);
            }
            case ServerPackets.BLOCK_CHANGE -> {
                if (session.client4096() && !server4096 && version() == ProtocolVersion.V1_2_5 && !translated()) {
                    ByteBuf wide = ServerPackets.widenBlockChange(ctx.alloc(), packet);
                    drop(packet);
                    ctx.fireChannelRead(wide);
                } else {
                    pass(ctx, packet);
                }
            }
            default -> pass(ctx, packet);
        }
    }

    private void beforeLogin(ChannelHandlerContext ctx, ByteBuf packet, int id) {
        switch (id) {
            case ServerPackets.LOGIN -> {
                loggedIn = true;
                handedOver = true;
                session.loggedIn(this, packet);
                if (session.pending() == this) {
                    held = new ArrayList<>(); // the move waits: hold what follows the login
                }
            }
            case ServerPackets.DISCONNECT -> {
                String reason = reason(packet);
                drop(packet);
                session.refusedBeforeLogin(this, reason);
            }
            default -> {
                // On the first join the client waits for this server, so it gets everything.
                // A switching client is still in the old world: only plugin messages are for it.
                if (id == ServerPackets.CUSTOM_PAYLOAD && chronusMessage(packet) != null) {
                    drop(packet); // Chronus's own channel never reaches the client (ChronusCore's key travels on it)
                    return;
                }
                if (!session.inWorld() || id == ServerPackets.CUSTOM_PAYLOAD) {
                    if (id == ServerPackets.CUSTOM_PAYLOAD) {
                        if (!bridge() && isForgeHandshake(packet) && session.forgeWithoutBridge(this)) {
                            drop(packet);
                            return;
                        }
                        forgeModList(packet);
                    }
                    pass(ctx, packet);
                } else {
                    drop(packet);
                }
            }
        }
    }

    /**
     * Looks at a plugin message on its way to the client for the Forge handshake.
     *
     * <ul>
     *   <li>On a server without the bridge, a Forge handshake means mods with packets of their
     *       own will follow, which Chronus cannot read: a framing error then says so.</li>
     *   <li>A Forge 1.2.5 mod list (channel "Forge", type 2): its last byte says whether the server
     *       sends block types as an int (4096 block ids), and the client reads them that way from
     *       then on (ForgeHooksClient.enable4096), on any server.</li>
     * </ul>
     */
    private void forgeModList(ByteBuf packet) {
        if (!isForgeHandshake(packet)) {
            return;
        }
        ByteBuf in = packet.duplicate().skipBytes(1);
        String channel = LegacyStrings.tryRead(in, 20);
        if (framer != null) {
            framer.hint("This is a Forge server: install ChronusBridge on it (plugins/ or mods/).");
        }
        if (!"Forge".equals(channel) || session.version() != ProtocolVersion.V1_2_5 || in.readableBytes() < Short.BYTES) {
            return;
        }
        int length = in.readShort();
        if (length < 2 || in.readableBytes() < length || in.getUnsignedByte(in.readerIndex()) != 2) {
            return;
        }
        boolean wide = in.getByte(in.readerIndex() + length - 1) != 0;
        server4096 = wide;
        session.client4096(wide);
    }

    /** Whether the plugin message is a Forge handshake (channel "Forge" or "FML"). */
    private static boolean isForgeHandshake(ByteBuf packet) {
        String channel = LegacyStrings.tryRead(packet.duplicate().skipBytes(1), 20);
        return "Forge".equals(channel) || "FML".equals(channel);
    }

    /** The data of a plugin message on {@link PlayerSession#CHANNEL}, or null for any other packet. */
    private static String chronusMessage(ByteBuf packet) {
        ByteBuf in = packet.duplicate().skipBytes(1);
        if (!PlayerSession.CHANNEL.equals(LegacyStrings.tryRead(in, Short.MAX_VALUE))) {
            return null;
        }
        int length = in.readShort();
        return length <= 0 ? "" : in.toString(in.readerIndex(), length, StandardCharsets.UTF_8);
    }

    private static String reason(ByteBuf packet) {
        return LegacyStrings.tryRead(packet.duplicate().skipBytes(1), Short.MAX_VALUE);
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        // Passed on, the RelayHandler would flush and read on: while holding, nothing more is read.
        if (held == null) {
            ctx.fireChannelReadComplete();
        }
    }

    /** The player is on this server now: the packets held since its login go to the client, and reading goes on. */
    void release() {
        if (held == null) {
            return;
        }
        List<ByteBuf> packets = held;
        held = null;
        int next = 0;
        try {
            while (next < packets.size()) {
                channelRead(ctx, packets.get(next++));
            }
        } finally {
            // One that could not be read stops the rest: those are released, not lost.
            for (int i = next; i < packets.size(); i++) {
                packets.get(i).release();
            }
        }
        ctx.fireChannelReadComplete();
    }

    /** Sends a packet (in the server's layout) to the client as if this server sent it, so it gets translated. */
    void toClient(ByteBuf packet) {
        ctx.fireChannelRead(packet);
    }

    /** Sends a packet (in the server's layout) to this server as if the client sent it, and flushes. */
    void toServer(ByteBuf packet) {
        send(packet);
        flush();
    }

    /** Writes bytes to the server, counting them (see {@link #drained}). */
    void send(ByteBuf bytes) {
        sent += bytes.readableBytes();
        backend.write(bytes).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }

    void flush() {
        backend.flush();
    }

    /** Closes this connection without the session treating it as lost. */
    void leave() {
        leaving = true;
        if (held != null) {
            held.forEach(ReferenceCountUtil::release);
            held = null;
        }
        if (backend != null) {
            backend.close();
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        // Not passed on: the RelayHandler after this would close the client.
        if (leaving) {
            return;
        }
        leaving = true;
        if (loggedIn) {
            session.lost(this, "Lost connection to the server.");
        } else if (!heard && soonAfterAnother && !retried) {
            session.throttled(this);
        } else {
            session.refusedBeforeLogin(this, "The server closed the connection.");
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (cause instanceof BridgeDecoder.NoBridgeException || cause.getCause() instanceof BridgeDecoder.NoBridgeException) {
            LOG.warning("Server " + server + " no longer has ChronusBridge; it will be checked again on the next join");
            BackendProbe.forget(server);
        } else {
            LOG.log(cause instanceof java.io.IOException ? Level.FINE : Level.WARNING,
                    "Error on the connection to " + server + " for " + session.username(), cause);
        }
        ctx.close();
    }
}
