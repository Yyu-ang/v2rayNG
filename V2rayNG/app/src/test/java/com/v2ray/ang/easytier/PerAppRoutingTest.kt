package com.v2ray.ang.easytier

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PerAppRoutingTest {
    private val normal = PerAppRouting(setOf(10001), false)

    @Test
    fun selectionAndBypassApplyToExternalFlowsOnly() {
        val bypass = PerAppRouting(setOf(10001), true)
        for (port in listOf(53, 443, 853)) {
            assertEquals(10001L, normal.process(10001, port))
            assertEquals(-2L, normal.process(10002, port))
            assertEquals(-2L, bypass.process(10001, port))
            assertEquals(10002L, bypass.process(10002, port))
        }
        assertEquals(-2L, PerAppRouting(emptySet(), false).process(10001, 443))
        assertEquals(-1L, normal.process(-1, 443))
        assertEquals(-2L, bypass.process(1051, 53))
        assertEquals(-2L, normal.process(-1, 853))
    }

    @Test
    fun createsRoutingForAnUntaggedCustomTunWithoutChangingSocks() {
        val input = """{"inbounds":[{"protocol":"socks","tag":"et-tun"},{"protocol":"tun"}],"outbounds":[{"protocol":"socks"}]}"""
        val config = JsonParser.parseString(normal.configure(input)).asJsonObject
        assertEquals("et-tun-", config.getAsJsonArray("inbounds")[1].asJsonObject["tag"].asString)
        val rules = config.getAsJsonObject("routing").getAsJsonArray("rules")
        assertEquals(2, rules.size())
        assertEquals("et-tun-", rules[1].asJsonObject.getAsJsonArray("inboundTag")[0].asString)
        assertEquals("-1", rules[1].asJsonObject.getAsJsonArray("process")[0].asString)
    }

    @Test
    fun directPrecedesDnsAndPreservesCustomRulesAndDefaultOutbound() {
        val input = """{"inbounds":[{"protocol":"tun","tag":"private","sniffing":{"enabled":true}}],
            "outbounds":[{"tag":"et-freedom","protocol":"socks"}],"routing":{"rules":[{"outboundTag":"dns-out"}]}}"""
        val config = JsonParser.parseString(normal.configure(input)).asJsonObject
        val rules = config.getAsJsonObject("routing").getAsJsonArray("rules")
        val out = config.getAsJsonArray("outbounds")
        assertEquals("socks", out[0].asJsonObject["protocol"].asString)
        assertEquals("freedom", out[1].asJsonObject["protocol"].asString)
        assertEquals("blackhole", out[2].asJsonObject["protocol"].asString)
        assertEquals("et-freedom-", rules[0].asJsonObject["outboundTag"].asString)
        assertEquals("private", rules[0].asJsonObject.getAsJsonArray("inboundTag")[0].asString)
        assertEquals("-2", rules[0].asJsonObject.getAsJsonArray("process")[0].asString)
        assertEquals("dns-out", rules[2].asJsonObject["outboundTag"].asString)
        assertEquals(true, config.getAsJsonArray("inbounds")[0].asJsonObject.getAsJsonObject("sniffing")["routeOnly"].asBoolean)
    }
}
