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
        assertTrue(toml.contains("dhcp = \"10.99.0.0/24\""))
        assertFalse(toml.contains("socks5"))
    }

    @Test
    fun localRelayAndFallbackAreIndependentAndPersisted() {
        val config = EasyTierConfig(true, "phone", "test", "test", listOf("udp://host:11010"))
        for (fallback in listOf(false, true)) {
            for (allow in listOf(false, true)) {
                val edited = config.copy(relayFallback = fallback, allowLocalRelay = allow)
                val flags = edited.toml().substringAfter("[flags]\n").lines()
                assertTrue("p2p_only = ${!fallback}" in flags)
                assertTrue("disable_relay_data = ${!allow}" in flags)
                if (allow) assertFalse(flags.any { it.startsWith("relay_network_whitelist") })
                else assertTrue("relay_network_whitelist = \"\"" in flags)
                val saved = EasyTierProfiles(true, config.id, listOf(config)).put(edited).encode(null)
                assertTrue(EasyTierProfiles.decode(saved, null, "").active == edited)
            }
        }
    }

    @Test
    fun missingLocalRelayDefaultsToAllowedEvenWithFallbackDisabled() {
        val old = """{"device":"p","network":"test","secret":"test","peers":["udp://host:11010"],"relayFallback":false}"""
        for (json in listOf(old, """{"activeId":"default","profiles":[$old]}""")) {
            val active = EasyTierProfiles.decode(json, null, "").active!!
            assertTrue(active.allowLocalRelay)
            assertFalse(active.relayFallback)
        }
    }

    @Test
    fun validatesAndPersistsTheDhcpNetwork() {
        val config = EasyTierConfig(true, "phone", "test", "test", listOf("udp://host:11010"), subnet = "172.20.128.0/17")
        assertTrue(config.toml().contains("dhcp = \"172.20.128.0/17\""))
        val saved = EasyTierProfiles(true, config.id, listOf(config)).encode(null)
        assertTrue(EasyTierProfiles.decode(saved, null, "").active == config)
        for (bad in listOf("::/64", "10.1.0.1/24", "0.0.0.0/0", "256.1.2.0/24", "10.0.0.0/31", "10.0.0.0/24\n")) {
            assertFalse(config.copy(subnet = bad).valid())
        }
    }

    @Test
    fun rejectsEmptyOrInvalidPeerLists() {
        for (peers in listOf(emptyList(), listOf("missing"), listOf("tcp://host:0"), listOf("udp://host:70000"))) {
            assertFalse(EasyTierConfig(true, "AB", "test", "test", peers).valid())
        }
    }
}
