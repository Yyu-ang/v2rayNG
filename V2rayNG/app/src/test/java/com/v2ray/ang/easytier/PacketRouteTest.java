package com.v2ray.ang.easytier;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PacketRouteTest {
    private final PacketRoute route = new PacketRoute("10.99.0.0/24");

    @Test void respectsActiveNetworkAndNonOctetPrefix() {
        PacketRoute other = new PacketRoute("172.20.128.0/17");
        byte[] packet = new byte[20];
        packet[0] = 0x45;
        packet[16] = (byte) 172;
        packet[17] = 20;
        packet[18] = (byte) 129;
        assertEquals(PacketRoute.EASYTIER, other.destination(packet, 20));
        assertEquals(PacketRoute.PROXY, other.destination(packet, 19));
        assertEquals(PacketRoute.PROXY, route.destination(packet, 20));
        assertTrue(other.isHost(0xac148100));
        assertFalse(other.isHost(0xac148000));
        assertFalse(other.isHost(0xac14ffff));
        packet[18] = 127;
        assertEquals(PacketRoute.PROXY, other.destination(packet, 20));
    }

    @Test void routesEntireSubnetWithoutChangingUdpIcmpOrFragments() {
        for (int protocol : new int[]{1, 6, 17}) {
            for (int host = 0; host <= 255; host++) {
                byte[] packet = {0x45, 0, 0, 32, 0, 1, 0, 0, 64, (byte) protocol, 0, 0,
                        10, 99, 0, 15, 10, 99, 0, (byte) host, 12, 13, 0, 53, 0, 12, 0, 0, 1, 2, 3, 4};
                byte[] original = packet.clone();
                assertEquals(PacketRoute.EASYTIER, route.destination(packet, packet.length));
                assertArrayEquals(original, packet);
                packet[7] = 1;
                assertEquals(PacketRoute.EASYTIER, route.destination(packet, packet.length));
                for (int offset : new int[]{16, 17, 18}) {
                    packet[offset]++;
                    assertEquals(PacketRoute.PROXY, route.destination(packet, packet.length));
                    packet[offset]--;
                }
                packet[0] = 0x60;
                assertEquals(PacketRoute.PROXY, route.destination(packet, packet.length));
            }
        }
    }
}
