package com.v2ray.ang.easytier

import android.content.Context
import android.os.Build
import com.google.gson.Gson
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import java.net.URI

internal class EasyTierConfig(
    val enabled: Boolean = false,
    val device: String = "",
    val network: String = "",
    val secret: String = "",
    val peers: List<String> = emptyList()
) {
    fun valid() = device.isNotBlank() && network.isNotBlank() && secret.isNotBlank() &&
        peers.isNotEmpty() && peers.all { peer ->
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
        appendLine("dhcp = \"10.99.0.0/24\"")
        appendLine("listeners = [\"udp://0.0.0.0:0\"]")
        appendLine("[network_identity]")
        appendLine("network_name = ${gson.toJson(network)}")
        appendLine("network_secret = ${gson.toJson(secret)}")
        peers.forEach {
            appendLine("[[peer]]")
            appendLine("uri = ${gson.toJson(it)}")
        }
        appendLine("[flags]")
        appendLine("bind_device = false")
        appendLine("p2p_only = true")
        appendLine("disable_relay_data = true")
        appendLine("no_tun = false")
    }

    fun save(preset: Boolean): Boolean {
        // Never copy a packaged secret into user settings or their backups.
        val stored = if (preset) EasyTierConfig(enabled, device) else this
        return MmkvManager.encodeSettings(KEY, gson.toJson(stored))
    }

    companion object {
        const val INSTANCE = "v2rayng"
        private const val KEY = "easytier_config"
        private const val ASSET = "easytier-private.json"
        private val gson = Gson()

        fun load(context: Context): Pair<EasyTierConfig, Boolean> {
            val saved = MmkvManager.decodeSettingsString(KEY)?.let {
                gson.fromJson(it, EasyTierConfig::class.java)
            }
            if (ASSET !in context.assets.list("").orEmpty()) {
                return (saved ?: EasyTierConfig()) to false
            }
            val preset = context.assets.open(ASSET).bufferedReader().use {
                gson.fromJson(it, EasyTierConfig::class.java)
            }
            return EasyTierConfig(
                saved?.enabled ?: true, saved?.device?.ifBlank { null } ?: Build.MODEL,
                preset.network, preset.secret, preset.peers
            ) to true
        }
    }
}

// Native errors can contain unredacted TOML. Record the phase and type only.
internal fun logEasyTierFailure(phase: String, cause: Throwable) {
    LogUtil.e(message = "VPN EasyTier $phase failed", throwable = Exception(cause.javaClass.simpleName))
}
