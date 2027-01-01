package com.v2ray.ang.easytier

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Snapshot for one VPN lifetime. Xray evaluates process rules on flow dispatch, not per packet. */
internal class PerAppRouting(selected: Set<Int>, private val bypass: Boolean) {
    private val selectedAppIds = selected.mapTo(mutableSetOf()) { it % PER_USER_RANGE }

    fun process(uid: Int, port: Int): Long {
        if (uid < 0) return UNKNOWN
        // Android uses a 100000 UID range per user. Preserve the full UID for user rules.
        val appId = uid % PER_USER_RANGE
        // DNS from an app follows that app's selection: an unselected app resolves directly, so its
        // CDN answers come from the local network instead of the proxy exit, and a broken proxy UDP
        // path cannot take its name resolution down. Only a system-owned resolver (appId < 10000,
        // e.g. Private DNS) has no app owner and keeps the normal routing rules.
        if ((port == 53 || port == 853) && appId < 10000) return uid.toLong()
        return if ((appId in selectedAppIds) == bypass) DIRECT else uid.toLong()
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
        var outbound = "et-freedom"
        while (outbounds.any { it.asJsonObject["tag"]?.asString == outbound }) outbound += "-"
        outbounds.add(JsonObject().apply {
            addProperty("tag", outbound)
            addProperty("protocol", "freedom")
        })
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add(tag) })
            add("process", JsonArray().apply { add(DIRECT.toString()) })
            addProperty("outboundTag", outbound)
        })
        routing.getAsJsonArray("rules")?.let(rules::addAll)
        routing.add("rules", rules)
        return config.toString()
    }

    private companion object {
        const val PER_USER_RANGE = 100000

        // AndroidLibXrayLite exposes the finder result as a decimal process name.
        const val DIRECT = -2L
        const val UNKNOWN = -1L
    }
}

/**
 * Short-lived five-tuple to UID memory for flows whose owner lookup fails. A short UDP socket can
 * close before Xray dispatches its first packet; without this the flow is unknown and follows the
 * proxy rules even when its app is unselected. Entries expire quickly and are only consulted after
 * a failed lookup, so a reused port is misattributed only if the same tuple recurs within the TTL
 * and its lookup also fails.
 */
internal class FlowUidCache(private val ttlMs: Long = 30_000, private val maxEntries: Int = 512) {
    private val entries = LinkedHashMap<String, Pair<Int, Long>>()

    @Synchronized
    fun put(key: String, uid: Int, nowMs: Long) {
        if (uid < 0) return
        entries[key] = uid to nowMs
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun get(key: String, nowMs: Long): Int? {
        val (uid, at) = entries[key] ?: return null
        if (nowMs - at > ttlMs) {
            entries.remove(key)
            return null
        }
        return uid
    }
}
