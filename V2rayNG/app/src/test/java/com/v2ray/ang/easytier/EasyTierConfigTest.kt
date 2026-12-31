package com.v2ray.ang.easytier

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EasyTierConfigTest {
    @Test
    fun escapesTomlAndRequiresDirectDhcp() {
        val config = EasyTierConfig(true, "AB", "test", "x\"\n[flags]", listOf("udp://host:11010"))
        val toml = config.toml()
        assertTrue(toml.contains("network_secret = \"x\\\"\\n[flags]\""))
        assertTrue(toml.contains("p2p_only = true"))
        assertTrue(toml.contains("disable_relay_data = true"))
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
