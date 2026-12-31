package com.v2ray.ang.easytier;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PacketRouteTest {
    @Test void routesEntireSubnetWithoutChangingUdpIcmpOrFragments() {
        for (int protocol : new int[]{1, 6, 17}) {
            for (int host = 0; host <= 255; host++) {
                byte[] packet = {0x45, 0, 0, 32, 0, 1, 0, 0, 64, (byte) protocol, 0, 0,
                        10, 99, 0, 15, 10, 99, 0, (byte) host, 12, 13, 0, 53, 0, 12, 0, 0, 1, 2, 3, 4};
                byte[] original = packet.clone();
                assertEquals(PacketRoute.EASYTIER, PacketRoute.destination(packet, packet.length));
                assertArrayEquals(original, packet);
                packet[7] = 1;
                assertEquals(PacketRoute.EASYTIER, PacketRoute.destination(packet, packet.length));
                for (int offset : new int[]{16, 17, 18}) {
                    packet[offset]++;
                    assertEquals(PacketRoute.PROXY, PacketRoute.destination(packet, packet.length));
                    packet[offset]--;
                }
                packet[0] = 0x60;
                assertEquals(PacketRoute.PROXY, PacketRoute.destination(packet, packet.length));
            }
        }
    }
}
