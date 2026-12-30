package chronus.network;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

import java.net.SocketAddress;

/**
 * The address of the player behind a connection.
 *
 * <p>Normally that is simply the other end of the socket. Behind a sorter (HAProxy) the other
 * end is the sorter; the player's own address then comes from the PROXY protocol header
 * (see {@link ProxyProtocolHandler}) and is kept on the channel.
 */
final class ClientAddress {

    /** Set on the client channel when a PROXY protocol header named the player's address. */
    static final AttributeKey<SocketAddress> KEY = AttributeKey.valueOf("chronus-client-address");

    private ClientAddress() {
    }

    /** The player's address: from the PROXY header if there was one, otherwise the socket's. */
    static SocketAddress of(Channel channel) {
        SocketAddress proxied = channel.attr(KEY).get();
        return proxied != null ? proxied : channel.remoteAddress();
    }

}
