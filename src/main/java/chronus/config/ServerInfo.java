package chronus.config;

import java.net.InetSocketAddress;

/**
 * One backend server players can be on, as configured under {@code [servers]}.
 *
 * @param name    the name players use in {@code /server <name>} and portals use in plugin messages
 * @param address host and port; left unresolved, so a restarted backend with a new IP is found again
 */
public record ServerInfo(String name, InetSocketAddress address) {

    @Override
    public String toString() {
        return name;
    }
}
