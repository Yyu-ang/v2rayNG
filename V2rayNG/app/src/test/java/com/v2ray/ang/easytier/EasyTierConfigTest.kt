package com.v2ray.ang.easytier

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EasyTierConfigTest {
    @Test
    fun escapesTomlAndDefaultsToDirectWithRelayFallback() {
        val config = EasyTierConfig(true, "AB", "test", "x\"\n[flags]", listOf("udp://host:11010"))
        val toml = config.toml()
        assertTrue(toml.contains("network_secret = \"x\\\"\\n[flags]\""))
        assertTrue(toml.contains("latency_first = false"))
        assertTrue(toml.contains("need_p2p = true"))
        val directOnly = config.copy(relayFallback = false).toml()
        for (flag in listOf("p2p_only", "disable_relay_data")) {
            assertTrue(toml.contains("$flag = false"))
            assertTrue(directOnly.contains("$flag = true"))
        }
        assertTrue(toml.contains("dhcp = \"10.99.0.0/24\""))
        assertFalse(toml.contains("socks5"))
    }

    @Test
    fun rejectsEmptyOrInvalidPeerLists() {
        for (peers in listOf(emptyList(), listOf("missing"), listOf("tcp://host:0"), listOf("udp://host:70000"))) {
            assertFalse(EasyTierConfig(true, "AB", "test", "test", peers).valid())
        }
    }
}
