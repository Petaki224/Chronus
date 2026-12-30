package chronus.config;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * One entry of a list of trusted addresses: an IP address, a range such as
 * {@code 172.16.0.0/12} or {@code fd00::/8}, or a host name. A host name is looked up every
 * time it is checked (briefly cached, see {@code Chronus}), because a container gets a new
 * address when it restarts.
 */
public final class AddressRange {

    private static final Pattern IP_LITERAL = Pattern.compile("[0-9.]+|.*:.*");

    private final String text;
    private final byte[] network;
    private final int prefix;
    private final String host;

    private AddressRange(String text, byte[] network, int prefix, String host) {
        this.text = text;
        this.network = network;
        this.prefix = prefix;
        this.host = host;
    }

    /**
     * Parses one entry.
     *
     * @param setting the setting it comes from, for the error message
     * @throws IllegalArgumentException if it is not a valid address, range or host name
     */
    public static AddressRange parse(String setting, String entry) {
        String text = entry.trim();
        int slash = text.indexOf('/');
        String address = slash < 0 ? text : text.substring(0, slash);
        if (address.isEmpty()) {
            throw new IllegalArgumentException(AdvancedSettings.FILE + ": " + setting + " has an empty entry");
        }
        if (!IP_LITERAL.matcher(address).matches()) {
            if (slash >= 0) {
                throw new IllegalArgumentException(AdvancedSettings.FILE + ": " + setting + ": a range needs an IP address, got '" + text + "'");
            }
            return new AddressRange(text, null, 0, address);
        }
        byte[] bytes;
        try {
            bytes = InetAddress.getByName(address).getAddress(); // a literal: no lookup
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(AdvancedSettings.FILE + ": " + setting + " has an invalid address '" + text + "'", e);
        }
        int bits = bytes.length * 8;
        int prefix = bits;
        if (slash >= 0) {
            try {
                prefix = Integer.parseInt(text.substring(slash + 1));
            } catch (NumberFormatException e) {
                prefix = -1;
            }
            if (prefix < 0 || prefix > bits) {
                throw new IllegalArgumentException(AdvancedSettings.FILE + ": " + setting + " has an invalid range '" + text + "'");
            }
        }
        return new AddressRange(text, bytes, prefix, null);
    }

    /** Whether the address is in this range (or is the host name's address). */
    public boolean contains(InetAddress address) {
        if (host != null) {
            try {
                for (InetAddress known : InetAddress.getAllByName(host)) {
                    if (known.equals(address)) {
                        return true;
                    }
                }
            } catch (UnknownHostException e) {
                return false;
            }
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length != network.length) {
            return false;
        }
        int full = prefix / 8;
        for (int i = 0; i < full; i++) {
            if (bytes[i] != network[i]) {
                return false;
            }
        }
        int rest = prefix % 8;
        if (rest == 0) {
            return true;
        }
        int mask = 0xFF << (8 - rest) & 0xFF;
        return (bytes[full] & mask) == (network[full] & mask);
    }

    @Override
    public String toString() {
        return text;
    }
}
