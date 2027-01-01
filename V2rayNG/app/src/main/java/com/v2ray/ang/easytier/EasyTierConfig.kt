package com.v2ray.ang.easytier

import android.content.Context
import android.os.Build
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import java.net.URI

internal data class EasyTierConfig(
    val enabled: Boolean = false,
    val device: String = "",
    val network: String = "",
    val secret: String = "",
    val peers: List<String> = emptyList(),
    val id: String = "default",
    val relayFallback: Boolean = true,
    val allowLocalRelay: Boolean = true,
    val publicFirst: Boolean = false,
    val publicNodes: List<String> = emptyList(),
    val subnet: String = "10.99.0.0/24"
) {
    override fun toString() = "EasyTierConfig($id)"

    fun valid() = device.isNotBlank() && network.isNotBlank() && secret.isNotBlank() &&
        runCatching { PacketRoute(subnet) }.isSuccess && peers.isNotEmpty() && peers.all { peer ->
            runCatching {
                val uri = URI(peer)
                uri.scheme in setOf("udp", "tcp", "ws", "wss", "quic", "wg") &&
                    uri.host != null && uri.port in 1..65535 && uri.userInfo == null
            }.getOrDefault(false)
        }

    fun toml() = buildString {
        require(valid())
        appendLine("instance_name = \"$INSTANCE\"")
        appendLine("hostname = ${gson.toJson(device)}")
        appendLine("dhcp = \"$subnet\"")
        appendLine("listeners = [\"udp://0.0.0.0:0\", \"tcp://0.0.0.0:0\", \"udp://[::]:0\", \"tcp://[::]:0\"]")
        appendLine("[network_identity]")
        appendLine("network_name = ${gson.toJson(network)}")
        appendLine("network_secret = ${gson.toJson(secret)}")
        peers.forEach {
            appendLine("[[peer]]")
            appendLine("uri = ${gson.toJson(it)}")
        }
        appendLine("[flags]")
        appendLine("bind_device = false")
        appendLine("need_p2p = true")
        appendLine("latency_first = false")
        appendLine("p2p_only = ${!relayFallback}")
        appendLine("disable_relay_data = ${!allowLocalRelay}")
        if (!allowLocalRelay) appendLine("relay_network_whitelist = \"\"")
        appendLine("no_tun = false")
    }

    companion object {
        const val INSTANCE = "v2rayng"
        private val gson = Gson()
    }
}

internal data class EasyTierProfiles(
    val enabled: Boolean,
    val activeId: String?,
    val profiles: List<EasyTierConfig>
) {
    val active get() = profiles.firstOrNull { it.id == activeId }

    fun put(config: EasyTierConfig): EasyTierProfiles {
        require(config.valid())
        val updated = if (profiles.any { it.id == config.id }) {
            profiles.map { if (it.id == config.id) config else it }
        } else profiles + config
        return copy(activeId = activeId ?: config.id, profiles = updated)
    }

    fun remove(id: String): EasyTierProfiles {
        val remaining = profiles.filterNot { it.id == id }
        return if (activeId == id) EasyTierProfiles(false, remaining.firstOrNull()?.id, remaining)
        else copy(profiles = remaining)
    }

    fun encode(preset: EasyTierConfig?): String = gson.toJson(copy(profiles = profiles.map {
        if (it.secret == preset?.secret) it.copy(secret = "") else it
    }))

    fun save(context: Context) = MmkvManager.encodeSettings(KEY, encode(preset(context)))

    companion object {
        private const val KEY = "easytier_config"
        private const val ASSET = "easytier-private.json"
        private val gson = Gson()

        private fun preset(context: Context): EasyTierConfig? {
            if (ASSET !in context.assets.list("").orEmpty()) return null
            return context.assets.open(ASSET).bufferedReader().use {
                gson.fromJson(it, EasyTierConfig::class.java)
            }
        }

        fun load(context: Context) = decode(MmkvManager.decodeSettingsString(KEY), preset(context), Build.MODEL)

        fun decode(raw: String?, preset: EasyTierConfig?, model: String): EasyTierProfiles {
            val json = raw?.let { JsonParser.parseString(it).asJsonObject }
            if (json?.has("profiles") == true) {
                val saved = gson.fromJson(json, EasyTierProfiles::class.java)
                return saved.copy(profiles = saved.profiles.map {
                    if (it.secret.isEmpty() && preset != null) it.copy(secret = preset.secret) else it
                })
            }
            val old = json?.let { gson.fromJson(it, EasyTierConfig::class.java) }
            val first = old?.takeIf { it.valid() } ?: preset?.copy(device = old?.device?.ifBlank { model } ?: model)
            return EasyTierProfiles(first != null && (old?.enabled ?: true), first?.id, listOfNotNull(first))
        }
    }
}

// Native errors can contain unredacted TOML. Record the phase and type only.
internal fun logEasyTierFailure(phase: String, cause: Throwable) {
    LogUtil.e(message = "VPN EasyTier $phase failed", throwable = Exception(cause.javaClass.simpleName))
}
