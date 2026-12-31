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
    }
}
