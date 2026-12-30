package chronus.network;

import chronus.config.ChronusConfig;
import chronus.config.ServerInfo;
import chronus.protocol.LegacyStrings;
import chronus.protocol.PacketIds;
import chronus.protocol.ProtocolVersion;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.logging.Logger;

/**
 * Finds out, once per server, which Minecraft version it runs and whether it has
 * ChronusBridge, so the config only needs a name and an address. Chronus probes every server
 * when it starts; a join waits only for a probe that is still running. What is found is
 * remembered until a join to the server fails; then the next join asks again (the server may
 * have been changed).
 *
 * <ol>
 *   <li>A server list ping in the 1.6 form. 1.4 to 1.6.4 answer with their protocol number;
 *       1.2.5 and 1.3 read the rest of it as a login and drop the connection.</li>
 *   <li>1.4 and later: the same ping behind the bridge greeting. A server with the bridge
 *       answers HELLO; one without reads 0xC7 as a bad packet id and drops the connection.</li>
 *   <li>1.2.5 and 1.3: the old one-byte ping behind the greeting (bridge or not, the same way),
 *       then a 1.2.5 handshake. A 1.2.5 server answers with its own handshake; a 1.3 server
 *       reads it as a 1.3 handshake from protocol 0 and kicks.</li>
 * </ol>
 *
 * The connections of one probe are {@link ConnectionThrottle#WINDOW_MILLIS} apart, so a
 * server's connection throttle does not drop them.
 */
final class BackendProbe {

    private static final Logger LOG = Logger.getLogger(BackendProbe.class.getName());

    private static final int TIMEOUT_MILLIS = 4_000;

    /** Most of a server's answer to a probe that is kept. */
    private static final int MAX_ANSWER_BYTES = 64 * 1024;

    /** What a server runs. {@code version} is null for a protocol Chronus does not know. */
    record Result(ProtocolVersion version, int protocol, boolean bridge) {
    }

    private static final Map<String, Result> KNOWN = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<Result>> RUNNING = new ConcurrentHashMap<>();

    private BackendProbe() {
    }

    /** What is known about the server, or null if it has to be probed first. */
    static Result known(ServerInfo server) {
        return KNOWN.get(server.name());
    }

    /** Forget the server: the next join probes it again. */
    static void forget(ServerInfo server) {
        KNOWN.remove(server.name());
    }

    /** Probes every server, each on its own event loop of {@code group}, and logs what it finds. */
    static void probeAll(EventLoopGroup group, Collection<ServerInfo> servers) {
        for (ServerInfo server : servers) {
            probeUntilFound(group, server, true);
        }
    }

    /** How long to wait before probing again a server that could not be reached at startup. */
    static final int RETRY_SECONDS = 15;

    /**
     * Probes the server; if it cannot be reached (still starting, or down), again every
     * {@link #RETRY_SECONDS} until it answers, so that the first player who goes there does not
     * wait for the probe. Stops as soon as the server is known (also when a join probed it).
     */
    private static void probeUntilFound(EventLoopGroup group, ServerInfo server, boolean first) {
        if (known(server) != null) {
            return;
        }
        probe(group.next(), server).whenComplete((found, error) -> {
            if (error == null) {
                return;
            }
            if (first) {
                LOG.warning("Server " + server + " (" + ChronusConfig.format(server.address()) + ") unreachable: "
                        + error.getMessage() + "; trying again every " + RETRY_SECONDS + " s");
            }
            group.schedule(() -> probeUntilFound(group, server, false), RETRY_SECONDS, TimeUnit.SECONDS);
        });
    }

    /**
     * Probes the server, on {@code loop}, or joins the probe of it that is already running.
     * Fails if the server cannot be reached or answers nonsense.
     */
    static CompletableFuture<Result> probe(EventLoop loop, ServerInfo server) {
        CompletableFuture<Result> fresh = new CompletableFuture<>();
        CompletableFuture<Result> running = RUNNING.putIfAbsent(server.name(), fresh);
        if (running != null) {
            return running;
        }
        Steps steps = new Steps(loop, server);
        byte[] modern = ping(server);
        steps.exchange(modern, bytes -> false).thenCompose(plain -> {
            String answer = pingAnswer(plain);
            if (answer != null) {
                if (!answer.startsWith("§1\0")) {
                    throw new IllegalStateException("an answer to the server list ping Chronus does not understand");
                }
                int protocol = Integer.parseInt(answer.split("\0")[1]);
                return steps.exchange(concat(BridgeLink.GREETING, modern), bytes -> false)
                        .thenApply(greeted -> new Result(ProtocolVersion.byProtocol(protocol), protocol, startsWithHello(greeted)));
            }
            return steps.exchange(concat(BridgeLink.GREETING, OLD_PING), bytes -> false).thenCompose(greeted -> {
                boolean bridge = startsWithHello(greeted);
                byte[] handshake = legacyHandshake(server);
                byte[] send = bridge ? concat(BridgeLink.GREETING, handshake) : handshake;
                int needed = bridge ? 6 : 1; // HELLO frame (3) + frame length + type + packet id
                return steps.exchange(send, bytes -> bytes.readableBytes() >= needed).thenApply(reply -> {
                    int id = reply.readableBytes() >= needed ? reply.getUnsignedByte(needed - 1) : -1;
                    reply.release();
                    // 1.3 kicks, or drops the connection when the name it reads is too long.
                    ProtocolVersion version = id == PacketIds.HANDSHAKE ? ProtocolVersion.V1_2_5 : ProtocolVersion.V1_3;
                    return new Result(version, version.protocol(), bridge);
                });
            });
        }).whenComplete((found, error) -> {
            RUNNING.remove(server.name(), fresh);
            if (error != null) {
                fresh.completeExceptionally(error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
                return;
            }
            KNOWN.put(server.name(), found);
            LOG.info("Server " + server + ": Minecraft " + describe(found)
                    + (found.bridge() ? ", with ChronusBridge" : ", no ChronusBridge"));
            fresh.complete(found);
        });
        return fresh;
    }

    /**
     * Checks again only whether the server has the bridge, with one connection, for a server
     * already known to run {@code old}'s version. Remembers and logs what it finds.
     */
    static CompletableFuture<Result> recheckBridge(EventLoop loop, ServerInfo server, Result old) {
        CompletableFuture<Result> result = new CompletableFuture<>();
        recheckBridge(loop, server, old, result, true);
        return result;
    }

    private static void recheckBridge(EventLoop loop, ServerInfo server, Result old, CompletableFuture<Result> result, boolean first) {
        // 1.4 (protocol 47) and later answer the 1.6 ping; older servers only the one-byte one.
        byte[] ping = old.protocol() >= 47 ? ping(server) : OLD_PING;
        exchange(loop, server, concat(BridgeLink.GREETING, ping), bytes -> false).whenComplete((greeted, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
                return;
            }
            if (!greeted.isReadable() && first) {
                // No answer at all: the server's connection throttle may have dropped this one (it
                // came right after the join), or it is a 1.4+ server without the bridge, which
                // drops the greeting. Once more, after the throttle.
                greeted.release();
                loop.schedule(() -> recheckBridge(loop, server, old, result, false),
                        ConnectionThrottle.waitMillis(server), TimeUnit.MILLISECONDS);
                return;
            }
            Result found = new Result(old.version(), old.protocol(), startsWithHello(greeted));
            KNOWN.put(server.name(), found);
            LOG.info("Server " + server + ": Minecraft " + describe(found)
                    + (found.bridge() ? ", with ChronusBridge" : ", no ChronusBridge"));
            result.complete(found);
        });
    }

    /** The connections of one probe, {@link ConnectionThrottle#WINDOW_MILLIS} apart. */
    private static final class Steps {
        private final EventLoop loop;
        private final ServerInfo server;
        private boolean first = true;

        Steps(EventLoop loop, ServerInfo server) {
            this.loop = loop;
            this.server = server;
        }

        CompletableFuture<ByteBuf> exchange(byte[] data, Predicate<ByteBuf> enough) {
            if (first) {
                first = false;
                return BackendProbe.exchange(loop, server, data, enough);
            }
            CompletableFuture<ByteBuf> later = new CompletableFuture<>();
            loop.schedule(() -> BackendProbe.exchange(loop, server, data, enough).whenComplete((bytes, error) -> {
                if (error != null) {
                    later.completeExceptionally(error);
                } else {
                    later.complete(bytes);
                }
            }), ConnectionThrottle.WINDOW_MILLIS, TimeUnit.MILLISECONDS);
            return later;
        }
    }

    /** The ping before 1.4: one byte. */
    private static final byte[] OLD_PING = {(byte) 0xFE};

    /** 0xFE 0x01 0xFA "MC|PingHost" (byte protocol, string host, int port): what a 1.6.4 client sends. */
    private static byte[] ping(ServerInfo server) {
        ByteBuf data = Unpooled.buffer();
        data.writeByte(ProtocolVersion.V1_6_4.protocol());
        LegacyStrings.write(data, server.address().getHostString());
        data.writeInt(server.address().getPort());
        ByteBuf ping = Unpooled.buffer();
        ping.writeByte(0xFE).writeByte(0x01).writeByte(0xFA);
        LegacyStrings.write(ping, "MC|PingHost");
        ping.writeShort(data.readableBytes()).writeBytes(data);
        data.release();
        return bytes(ping);
    }

    /** A 1.2.5 handshake: 0x02, string "name;host:port". */
    private static byte[] legacyHandshake(ServerInfo server) {
        ByteBuf out = Unpooled.buffer();
        out.writeByte(PacketIds.HANDSHAKE);
        LegacyStrings.write(out, "Chronus;" + server.address().getHostString() + ":" + server.address().getPort());
        return bytes(out);
    }

    /** The kick text a server answers a ping with; null if none. */
    private static String pingAnswer(ByteBuf in) {
        try {
            if (!in.isReadable() || in.readUnsignedByte() != PacketIds.DISCONNECT) {
                return null;
            }
            return LegacyStrings.tryRead(in, Short.MAX_VALUE);
        } catch (RuntimeException e) {
            return null;
        } finally {
            in.release();
        }
    }

    private static boolean startsWithHello(ByteBuf in) {
        boolean hello = in.readableBytes() >= 3 && in.getUnsignedByte(0) == 2
                && in.getUnsignedByte(1) == BridgeLink.HELLO
                && in.getUnsignedByte(2) >= BridgeLink.OLDEST_VERSION && in.getUnsignedByte(2) <= BridgeLink.VERSION;
        in.release();
        return hello;
    }

    /**
     * Connects, sends {@code data}, and collects what comes back until {@code enough} says so,
     * the server closes the connection, or the time is up. The caller releases the result.
     */
    private static CompletableFuture<ByteBuf> exchange(EventLoop loop, ServerInfo server, byte[] data, Predicate<ByteBuf> enough) {
        CompletableFuture<ByteBuf> result = new CompletableFuture<>();
        ByteBuf received = Unpooled.buffer();
        Bootstrap bootstrap = new Bootstrap()
                .group(loop)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, TIMEOUT_MILLIS)
                .handler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel channel) {
                        channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                            @Override
                            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                                ByteBuf in = (ByteBuf) msg;
                                if (result.isDone()) {
                                    in.release();
                                    return;
                                }
                                // An answer is a few hundred bytes: a server that sends more is not
                                // kept in memory beyond the limit (the probe takes what it has).
                                received.writeBytes(in, Math.min(in.readableBytes(), MAX_ANSWER_BYTES - received.readableBytes()));
                                in.release();
                                if (received.readableBytes() >= MAX_ANSWER_BYTES || enough.test(received)) {
                                    ctx.close();
                                }
                            }

                            @Override
                            public void channelInactive(ChannelHandlerContext ctx) {
                                result.complete(received); // no-op after a time-out
                            }

                            @Override
                            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                                ctx.close(); // a reset after the answer is normal for an old server
                            }
                        });
                    }
                });
        ConnectionThrottle.opening(server);
        ChannelFuture connect = bootstrap.connect(server.address());
        connect.addListener(future -> {
            if (!future.isSuccess()) {
                received.release();
                result.completeExceptionally(future.cause());
                return;
            }
            Channel channel = connect.channel();
            channel.writeAndFlush(Unpooled.wrappedBuffer(data));
            loop.schedule(() -> {
                if (channel.isOpen() && !enough.test(received)) {
                    result.completeExceptionally(new IllegalStateException("no answer within " + TIMEOUT_MILLIS + " ms"));
                    received.release();
                }
                channel.close();
            }, TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        });
        return result;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] bytes(ByteBuf buf) {
        byte[] out = new byte[buf.readableBytes()];
        buf.readBytes(out);
        buf.release();
        return out;
    }

    static String describe(Result result) {
        return result.version() != null ? result.version().displayName() : "protocol " + result.protocol();
    }
}
