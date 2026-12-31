package com.v2ray.ang.easytier

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Snapshot for one VPN lifetime. Xray evaluates process rules on flow dispatch, not per packet. */
internal class PerAppRouting(private val selected: Set<Int>, private val bypass: Boolean) {
    fun process(uid: Int, port: Int): Long = when {
        // Android may attribute shared resolver requests to the system or no app at all.
        uid < 10000 && (port == 53 || port == 853) -> DIRECT
        uid < 0 -> UNKNOWN
        (uid in selected) == bypass -> DIRECT
        else -> uid.toLong()
    }

    fun configure(content: String): String {
        val config = JsonParser.parseString(content).asJsonObject
        val inbounds = config.getAsJsonArray("inbounds").map { it.asJsonObject }
        val tun = inbounds.single { it["protocol"]?.asString == "tun" }
        val tag = tun["tag"]?.asString?.takeIf(String::isNotBlank) ?: run {
            var name = "et-tun"
            while (inbounds.any { it["tag"]?.asString == name }) name += "-"
            tun.addProperty("tag", name)
            name
        }
        // Keep the actual destination for UID lookup and direct sockets even when HTTP/TLS sniffing is enabled.
        tun.getAsJsonObject("sniffing")?.addProperty("routeOnly", true)
        val routing = config.getAsJsonObject("routing") ?: JsonObject().also { config.add("routing", it) }
        val rules = JsonArray()
        val outbounds = config.getAsJsonArray("outbounds")
        fun addRoute(process: Long, protocol: String) {
            var outbound = "et-$protocol"
            while (outbounds.any { it.asJsonObject["tag"]?.asString == outbound }) outbound += "-"
            outbounds.add(JsonObject().apply {
                addProperty("tag", outbound)
                addProperty("protocol", protocol)
            })
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add(tag) })
                add("process", JsonArray().apply { add(process.toString()) })
                addProperty("outboundTag", outbound)
            })
        }
        addRoute(DIRECT, "freedom")
        addRoute(UNKNOWN, "blackhole")
        routing.getAsJsonArray("rules")?.let(rules::addAll)
        routing.add("rules", rules)
        return config.toString()
    }

    private companion object {
        // AndroidLibXrayLite exposes the finder result as a decimal process name.
        const val DIRECT = -2L
        const val UNKNOWN = -1L
    }
}
