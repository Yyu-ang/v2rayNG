package com.v2ray.ang.easytier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EasyTierManagementTest {
    private val preset = EasyTierConfig(false, "phone", "example", "test-only", listOf("tcp://example.org:11010"))

    @Test
    fun migrateAndEditWithoutPersistingPackagedSecretOrResurrectingDeletedProfiles() {
        val old = EasyTierProfiles.decode("""{"enabled":false,"device":"old"}""", preset, "model")
        assertFalse(old.enabled)
        assertEquals("old", old.active?.device)
        val edited = old.put(old.active!!.copy(network = "new"))
        val extra = preset.copy(id = "other", secret = "other-value")
        val saved = edited.put(extra).copy(activeId = extra.id).encode(preset)
        assertFalse(saved.contains(preset.secret))
        val loaded = EasyTierProfiles.decode(saved, preset, "model")
        assertEquals(extra, loaded.active)
        assertEquals("new", loaded.remove(extra.id).active?.network)
        val empty = loaded.remove(extra.id).remove(preset.id).encode(preset)
        assertNull(EasyTierProfiles.decode(empty, preset, "model").active)
        assertNull(EasyTierProfiles.decode(null, null, "model").active)
        assertTrue(EasyTierProfiles.decode(null, preset, "model").enabled)
        assertEquals(preset, EasyTierProfiles.decode(EasyTierStatus.gson.toJson(preset), null, "model").active)
    }

    @Test
    fun peerSnapshotRequiresLiveConnectionAndNeverCopiesNativeEvents() {
        val json = """{"map":{"v2rayng":{"running":true,"events":["{\"time\":\"2026-01-01T12:00:00Z\",\"event\":{\"ConnectError\":\"not-for-display\"}}"],
            "my_node_info":{"peer_id":1,"virtual_ipv4":{"address":{"addr":174260231}},"stun_info":{"udp_nat_type":"Symmetric"}},
            "peer_route_pairs":[{"route":{"peer_id":1}},{"route":{"hostname":"host","peer_id":2,"ipv4_addr":{"address":{"addr":174260228}}},
            "peer":{"conns":[{"stats":{"latency_us":2600}}]}},{"route":{"peer_id":3,"path_latency":42},"peer":null}]}}}"""
        val status = EasyTierStatus.parse(json, "id")
        assertTrue(status.connected)
        assertEquals("10.99.0.7", status.ip)
        assertEquals("Symmetric", status.nat)
        assertEquals(listOf("12:00:00 ConnectError"), status.diagnostics)
        assertEquals(EasyTierDevice("host", "10.99.0.4", true, 3), status.devices.first())
        assertEquals(EasyTierDevice("3", null, false, 42), status.devices.last())
        assertFalse(EasyTierStatus.gson.toJson(status).contains("not-for-display"))
        assertFalse(EasyTierStatus.parse(json.replace("\"stats\"", "\"is_closed\":true,\"stats\""), "id").connected)
        assertFalse(EasyTierStatus.parse(json.replace("174260231", "1"), "id").connected)
        assertFalse(EasyTierStatus.parse(null, "id").connected)
        assertEquals(null, status.conflict)
        val clash = EasyTierStatus.parse(json.replace("174260228", "174260231"), "id")
        assertEquals("10.99.0.7", clash.ip)
        assertEquals("host", clash.conflict)
        val other = preset.copy(subnet = "10.100.0.0/16")
        assertNull(EasyTierStatus.parse(json, "id", other).ip)
        val moved = json.replace("174260231", "174325767").replace("174260228", "174325764")
        assertEquals("10.100.0.7", EasyTierStatus.parse(moved, "id", other).ip)
        assertEquals("10.100.0.4", EasyTierStatus.parse(moved, "id", other).devices.first().ip)
    }

    @Test
    fun oldProfilesDefaultToJumpFirstAndKeepEditedPolicy() {
        val old = EasyTierProfiles.decode("""{"profiles":[{"id":"default"}],"activeId":"default","enabled":true}""", null, "model")
        assertEquals("10.99.0.0/24", old.active!!.subnet)
        assertTrue(old.active!!.relayFallback)
        assertFalse(old.active!!.publicFirst)
        val edited = preset.copy(relayFallback = false, publicFirst = true, publicNodes = listOf("server"))
        assertEquals(edited, EasyTierProfiles.decode(old.put(edited).encode(preset), preset, "model").active)
    }

    @Test
    fun ranksLiveFirstHopsAndShowsTheReportedRoute() {
        val config = preset.copy(peers = listOf("udp://8.8.8.8:80", "tcp://192.168.0.8:81"), publicNodes = listOf("server"))
        val json = """{"map":{"v2rayng":{"my_node_info":{"peer_id":4294967295},"peer_route_pairs":[
            {"route":{"peer_id":5,"next_hop_peer_id":2,"path_latency":36,"hostname":"target"}},
            {"route":{"peer_id":2,"hostname":"jump"},"peer":{"conns":[{"tunnel":{"remote_addr":{"url":"tcp://192.168.0.8:81"}}}]}},
            {"route":{"peer_id":3,"hostname":"server"},"peer":{"conns":[{}]}},
            {"route":{"peer_id":4,"feature_flag":{"is_public_server":true}},"peer":{"conns":[{}]}},
            {"route":{"peer_id":4294967294},"peer":{"conns":[{"tunnel":{"resolved_remote_addr":{"url":"udp://8.8.8.8:80"}}}]}}
        ]}}}"""
        var last = emptyList<Int>()
        val status = EasyTierStatus.parse(json, "id", config) { local, ids ->
            assertEquals(-1, local)
            last = ids.toList()
        }
        assertEquals(listOf(3, 4, -2), last)
        assertEquals(EasyTierDevice("target", null, false, 36, "jump"), status.devices.first())
        EasyTierStatus.parse(json, "id", config.copy(publicFirst = true)) { _, ids -> last = ids.toList() }
        assertEquals(listOf(2), last)
        val off = EasyTierStatus.parse(json, "id", config.copy(relayFallback = false)) { _, _ -> error("disabled") }
        assertFalse(off.relayFallback)
    }

    @Test
    fun presetLeaseIsNeverInherited() {
        // Even if a packaged preset somehow carried a fixed IP, two phones installing
        // the same private build must not end up claiming the same address.
        val packaged = preset.copy(fixedIp = "10.99.0.9", autoIp = true)
        val fresh = EasyTierProfiles.decode(null, packaged, "model")
        assertEquals("", fresh.active!!.fixedIp)
        assertFalse(fresh.active!!.autoIp)
        val assigned = fresh.withActiveAssigned(null, kotlin.random.Random(5))
        assertTrue(assigned.active!!.fixedIp.substringAfterLast('.').toInt() in 100..250)
        assertFalse(assigned.encode(packaged).contains(preset.secret))
    }
}
