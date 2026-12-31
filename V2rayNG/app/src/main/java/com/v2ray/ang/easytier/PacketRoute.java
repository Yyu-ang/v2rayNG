package com.v2ray.ang.easytier;

/** All fragments carry the same IPv4 destination, including packets without a transport header. */
final class PacketRoute {
    static final int PROXY = 1;
    static final int EASYTIER = 2;

    static int destination(byte[] packet, int size) {
        if (size >= 20 && (packet[0] & 0xf0) == 0x40
                && packet[16] == 10 && packet[17] == 99 && packet[18] == 0) {
            return EASYTIER;
        }
        return PROXY;
    }
}
