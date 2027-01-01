package com.v2ray.ang.easytier;

/** The active DHCP network is also the VPN route and the raw packet filter. */
public final class PacketRoute {
    static final int PROXY = 1;
    static final int EASYTIER = 2;
    public final String address;
    public final int prefix;
    private final int network;
    private final int mask;

    public PacketRoute(String cidr) {
        String[] parts = cidr.split("/", -1);
        if (parts.length != 2) throw new IllegalArgumentException();
        address = parts[0];
        prefix = Integer.parseInt(parts[1]);
        if (prefix < 1 || prefix > 30 || !parts[1].equals(Integer.toString(prefix))) throw new IllegalArgumentException();
        mask = -1 << (32 - prefix);
        String[] octets = address.split("[.]", -1);
        if (octets.length != 4) throw new IllegalArgumentException();
        int value = 0;
        for (String octet : octets) {
            int n = Integer.parseInt(octet);
            if (n < 0 || n > 255 || !octet.equals(Integer.toString(n))) throw new IllegalArgumentException();
            value = (value << 8) | n;
        }
        if ((value & mask) != value) throw new IllegalArgumentException();
        network = value;
    }

    boolean isHost(int ip) {
        return (ip & mask) == network && ip != network && ip != (network | ~mask);
    }

    long hostCount() {
        return (1L << (32 - prefix)) - 2;
    }

    int hostAt(long offset) {
        return network + (int) offset;
    }

    long offset(int ip) {
        return (ip & 0xffffffffL) - (network & 0xffffffffL);
    }

    // All IPv4 fragments carry the destination, including those without a transport header.
    int destination(byte[] packet, int size) {
        if (size >= 20 && (packet[0] & 0xf0) == 0x40) {
            int ip = packet[16] << 24 | (packet[17] & 255) << 16 | (packet[18] & 255) << 8 | (packet[19] & 255);
            if ((ip & mask) == network) return EASYTIER;
        }
        return PROXY;
    }
}
