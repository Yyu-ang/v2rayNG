package com.v2ray.ang.easytier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class EasyTierConfigTest {
    @Test
    fun escapesTomlAndDefaultsToDirectWithRelayFallback() {
        val config = EasyTierConfig(true, "AB", "test", "x\"\n[flags]", listOf("udp://host:11010"),
            fixedIp = "10.99.0.123")
        val toml = config.toml()
        assertTrue(toml.contains("network_secret = \"x\\\"\\n[flags]\""))
        assertTrue(toml.contains("latency_first = false"))
        assertTrue(toml.contains("need_p2p = true"))
        assertTrue(toml.contains("ipv4 = \"10.99.0.123/24\""))
        assertTrue(toml.contains("dhcp = false"))
        assertFalse(toml.contains("dhcp = \"10.99.0.0/24\""))
        assertFalse(toml.contains("socks5"))
    }

    @Test
    fun localRelayAndFallbackAreIndependentAndPersisted() {
        val config = EasyTierConfig(true, "phone", "test", "test", listOf("udp://host:11010"),
            fixedIp = "10.99.0.123")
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
        val config = EasyTierConfig(true, "phone", "test", "test", listOf("udp://host:11010"),
            subnet = "172.20.128.0/17", autoIp = true)
        assertTrue(config.toml().contains("dhcp = \"172.20.128.0/17\""))
        assertFalse(config.toml().contains("ipv4 ="))
        val fixed = config.copy(autoIp = false, fixedIp = "172.20.200.9")
        assertTrue(fixed.toml().contains("ipv4 = \"172.20.200.9/17\""))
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

    @Test
    fun validatesFixedIpInsideSubnet() {
        val config = EasyTierConfig(true, "phone", "test", "test", listOf("udp://host:11010"))
        for (good in listOf("10.99.0.1", "10.99.0.254", "")) {
            assertTrue(config.copy(fixedIp = good).valid(), good)
        }
        for (bad in listOf("10.99.0.0", "10.99.0.255", "10.99.1.5", "10.99.0.256",
            "010.99.0.5", "10.99.0", "10.99.0.5/24", "abc", "10.99.0.-1")) {
            assertFalse(config.copy(fixedIp = bad).valid(), bad)
        }
        // Unassigned fixed mode must not silently fall back to DHCP in the TOML.
        assertThrows(IllegalArgumentException::class.java) { config.toml() }
    }

    @Test
    fun assignmentAdoptsLastDhcpAndOtherwiseGeneratesInRange() {
        val config = EasyTierConfig(true, "phone", "test", "test", listOf("udp://host:11010"))
        assertEquals("10.99.0.1", config.withAssignedIp(emptySet(), "10.99.0.1", Random(1)).fixedIp)
        assertEquals("10.99.0.1", config.copy(fixedIp = "10.99.0.1")
            .withAssignedIp(emptySet(), "10.99.0.2", Random(1)).fixedIp)
        assertEquals("", config.copy(autoIp = true).withAssignedIp(emptySet(), "10.99.0.1", Random(1)).fixedIp)
        for (seed in 0 until 50) {
            val generated = config.withAssignedIp(emptySet(), "192.168.1.5", Random(seed)).fixedIp
            val last = generated.substringAfterLast('.').toInt()
            assertTrue(generated.startsWith("10.99.0.") && last in 100..250, generated)
        }
        // Same seed, but the first device's lease is taken: the second must differ.
        val first = EasyTierIp.generate(config.subnet, emptySet(), Random(7))
        val second = EasyTierIp.generate(config.subnet, setOf(first), Random(7))
        assertNotEquals(first, second)
        val almostFull = (100..250).filter { it != 177 }.map { "10.99.0.$it" }.toSet()
        assertEquals("10.99.0.177", EasyTierIp.generate(config.subnet, almostFull, Random(3)))
        val small = EasyTierIp.generate("10.99.0.0/26", emptySet(), Random(3))
        assertTrue(small.substringAfterLast('.').toInt() in 2..62, small)
        assertThrows(IllegalStateException::class.java) {
            EasyTierIp.generate("10.99.0.0/30", setOf("10.99.0.1", "10.99.0.2"), Random(3))
        }
    }

    @Test
    fun fixedIpPersistsAndOldProfilesDefaultToUnassignedFixed() {
        val config = EasyTierConfig(true, "phone", "test", "test", listOf("udp://host:11010"),
            fixedIp = "10.99.0.123")
        val saved = EasyTierProfiles(true, config.id, listOf(config)).encode(null)
        assertEquals(config, EasyTierProfiles.decode(saved, null, "").active)
        val auto = config.copy(autoIp = true)
        val savedAuto = EasyTierProfiles(true, auto.id, listOf(auto)).encode(null)
        assertEquals(auto, EasyTierProfiles.decode(savedAuto, null, "").active)

        val old = """{"enabled":true,"device":"phone","network":"test","secret":"test","peers":["udp://host:11010"]}"""
        val migrated = EasyTierProfiles.decode(old, null, "")
        assertEquals("", migrated.active!!.fixedIp)
        assertFalse(migrated.active!!.autoIp)
        val assigned = migrated.withActiveAssigned(null, Random(11))
        val lease = assigned.active!!.fixedIp
        assertTrue(lease.substringAfterLast('.').toInt() in 100..250, lease)
        assertEquals(lease, EasyTierProfiles.decode(assigned.encode(null), null, "").active!!.fixedIp)
        // Re-running assignment keeps the persisted lease.
        assertEquals(lease, assigned.withActiveAssigned("10.99.0.1", Random(12)).active!!.fixedIp)
    }
}
