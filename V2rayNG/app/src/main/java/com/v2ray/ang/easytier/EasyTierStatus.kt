package com.v2ray.ang.easytier

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.easytier.EasyTierConfig.Companion.INSTANCE
import java.net.InetAddress
import java.net.URI

internal data class EasyTierDevice(
    val name: String, val ip: String?, val direct: Boolean, val ms: Long?,
    val via: String? = null, val publicServer: Boolean = false
)

internal data class EasyTierStatus(
    val id: String,
    val address: Int = 0,
    val devices: List<EasyTierDevice> = emptyList(),
    val nat: String = "—",
    val diagnostics: List<String> = emptyList(),
    val failure: String? = null,
    val relayFallback: Boolean = true,
    /** Hostname of another device claiming the same IP, if any. */
    val conflict: String? = null
) {
    val ip get() = ipv4(address)?.hostAddress
    val directCount get() = devices.count { it.direct }
    val connected get() = failure == null && ip != null && devices.any { it.direct } &&
        devices.any { it.ip != null && (it.direct || relayFallback) }

    companion object {
        val gson = Gson()
        private val eventNames = setOf("TunDeviceReady", "TunDeviceError", "PeerAdded", "PeerRemoved",
            "ListenerAddFailed", "ListenerAcceptFailed", "ConnectionError", "ConnectError", "DhcpIpv4Conflicted")

        private fun diagnostic(raw: String): String? {
            val entry = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return null
            val event = entry.obj("event")?.keySet()?.firstOrNull { it in eventNames } ?: return null
            val time = entry.text("time").substringAfter('T').take(8)
            if (!time.matches(Regex("[0-9]{2}:[0-9]{2}:[0-9]{2}"))) return null
            return "$time $event"
        }

        fun ipv4(value: Int): InetAddress? {
            if (value == 0) return null
            return InetAddress.getByAddress(ByteArray(4) { (value ushr (24 - it * 8)).toByte() })
        }

        private fun JsonObject.obj(key: String) = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
        private fun JsonObject.text(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        private fun JsonObject.number(key: String) = text(key).toLongOrNull() ?: 0L
        private fun JsonObject.address(key: String) = obj(key)?.obj("address")?.number("addr")?.toInt() ?: 0

        // Only parse IP literals. DNS peers can be marked by device name without resolving them here.
        private fun publicIp(url: String): InetAddress? = runCatching {
            val host = URI(url).host?.removeSurrounding("[", "]") ?: return null
            if (':' !in host && !host.matches(Regex("[0-9]+([.][0-9]+){3}"))) return null
            InetAddress.getByName(host).takeUnless {
                it.isSiteLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress || it.isAnyLocalAddress ||
                    it.isMulticastAddress || (it.address.size == 16 && (it.address[0].toInt() and 254) == 252) ||
                    (it.address.size == 4 && it.address[0].toInt() == 100 && (it.address[1].toInt() and 192) == 64)
            }
        }.getOrNull()

        fun parse(
            raw: String?, id: String, config: EasyTierConfig = EasyTierConfig(),
            setPreference: (Int, IntArray) -> Unit = { _, _ -> }
        ): EasyTierStatus {
            val info = raw?.let { JsonParser.parseString(it).asJsonObject.obj("map")?.obj(INSTANCE) }
                ?: return EasyTierStatus(id)
            if (info.text("running") == "false" || info.text("error_msg").isNotEmpty()) {
                return EasyTierStatus(id, failure = "JNI")
            }
            val local = info.obj("my_node_info") ?: return EasyTierStatus(id)
            val subnet = PacketRoute(config.subnet)
            val address = local.address("virtual_ipv4")
            val publicIps = config.peers.mapNotNull(::publicIp).toSet()
            val last = mutableListOf<Int>()
            val pairs = info.getAsJsonArray("peer_route_pairs")?.toList().orEmpty()
            val names = pairs.mapNotNull { it.asJsonObject.obj("route") }.associate {
                it.number("peer_id") to it.text("hostname").filterNot(Char::isISOControl).take(64)
            }
            val devices = pairs.mapNotNull { item ->
                val pair = item.asJsonObject
                val route = pair.obj("route") ?: return@mapNotNull null
                val peerId = route.number("peer_id")
                if (peerId == local.number("peer_id")) return@mapNotNull null
                val live = pair.obj("peer")?.getAsJsonArray("conns")?.toList().orEmpty().map { it.asJsonObject }
                    .filterNot { it.get("is_closed")?.asBoolean == true }
                val latency = live.mapNotNull { it.obj("stats")?.number("latency_us")?.takeIf { value -> value > 0 } }.minOrNull()
                val name = names[peerId].orEmpty().ifBlank { peerId.toString() }
                val publicServer = route.obj("feature_flag")?.text("is_public_server") == "true" ||
                    name in config.publicNodes || live.any { conn ->
                        val tunnel = conn.obj("tunnel") ?: return@any false
                        listOf("remote_addr", "resolved_remote_addr").any { key ->
                            tunnel.obj(key)?.text("url")?.let(::publicIp) in publicIps
                        }
                    }
                if (live.isNotEmpty() && publicServer != config.publicFirst) last.add(peerId.toInt())
                val hop = route.number("next_hop_peer_id")
                val via = names[hop]?.takeIf { live.isEmpty() && hop != peerId && it.isNotBlank() }
                EasyTierDevice(name, route.address("ipv4_addr").takeIf(subnet::isHost)?.let(::ipv4)?.hostAddress, live.isNotEmpty(),
                    latency?.let { (it + 500) / 1000 } ?: route.number("path_latency").takeIf { it > 0 }, via, publicServer)
            }.sortedBy { it.ip?.substringAfterLast('.')?.toIntOrNull() ?: 256 }
            if (config.relayFallback) setPreference(local.number("peer_id").toInt(), last.toIntArray())
            val types = listOf("—", "OpenInternet", "NoPAT", "FullCone", "Restricted", "PortRestricted",
                "Symmetric", "SymUdpFirewall", "SymmetricEasyInc", "SymmetricEasyDec")
            val nat = local.obj("stun_info")?.text("udp_nat_type").orEmpty()
            val localIp = if (subnet.isHost(address)) ipv4(address)?.hostAddress else null
            val conflict = localIp?.let { ip -> devices.firstOrNull { it.ip == ip }?.name }
            return EasyTierStatus(id, if (subnet.isHost(address)) address else 0, devices,
                types.getOrNull(nat.toIntOrNull() ?: -1) ?: types.firstOrNull { it.equals(nat, true) } ?: "—",
                info.getAsJsonArray("events")?.toList().orEmpty().mapNotNull {
                    if (it.isJsonPrimitive) diagnostic(it.asString) else null
                }.distinct().take(6), relayFallback = config.relayFallback, conflict = conflict)
        }
    }
}
