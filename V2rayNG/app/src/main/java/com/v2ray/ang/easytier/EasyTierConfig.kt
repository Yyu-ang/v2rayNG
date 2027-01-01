package com.v2ray.ang.easytier

import android.content.Context
import android.os.Build
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import java.net.URI
import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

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
    val subnet: String = "10.99.0.0/24",
    // Per-device lease, generated and persisted on this device only.
    // A packaged preset must never carry one: every phone would claim the same IP.
    val fixedIp: String = "",
    val autoIp: Boolean = false
) {
    override fun toString() = "EasyTierConfig($id)"

    fun valid() = device.isNotBlank() && network.isNotBlank() && secret.isNotBlank() &&
        runCatching { PacketRoute(subnet) }.isSuccess && fixedIpValid() && peers.isNotEmpty() && peers.all { peer ->
            runCatching {
                val uri = URI(peer)
                uri.scheme in setOf("udp", "tcp", "ws", "wss", "quic", "wg") &&
                    uri.host != null && uri.port in 1..65535 && uri.userInfo == null
            }.getOrDefault(false)
        }

    /** Empty means "not assigned yet"; a stored lease must be a host address in [subnet]. */
    fun fixedIpValid(): Boolean {
        val ip = (fixedIp as String?).orEmpty()
        return ip.isEmpty() || EasyTierIp.isHost(ip, subnet)
    }

    fun hasFixedIp() = !autoIp && (fixedIp as String?).orEmpty().isNotEmpty() && fixedIpValid()

    /**
     * Resolve the lease before connecting: keep a stored fixed IP, otherwise adopt the
     * last DHCP address this device was seen with, otherwise generate one in the
     * .100-.250 host range. The caller persists the result, so it survives restarts.
     */
    fun withAssignedIp(
        taken: Set<String>,
        lastIp: String? = null,
        random: Random = SecureRandom().asKotlinRandom()
    ): EasyTierConfig {
        if (autoIp || hasFixedIp()) return this
        val adopted = lastIp?.takeIf { EasyTierIp.isHost(it, subnet) && it !in taken }
        return copy(fixedIp = adopted ?: EasyTierIp.generate(subnet, taken, random))
    }

    fun toml() = buildString {
        require(valid())
        appendLine("instance_name = \"$INSTANCE\"")
        appendLine("hostname = ${gson.toJson(device)}")
        if (autoIp) {
            appendLine("dhcp = \"$subnet\"")
        } else {
            require(hasFixedIp()) { "fixed IP is not assigned yet" }
            appendLine("ipv4 = \"$fixedIp/${PacketRoute(subnet).prefix}\"")
            appendLine("dhcp = false")
        }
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

    /** Assign (but do not persist) a fixed IP for the active profile if it has none yet. */
    fun withActiveAssigned(
        lastIp: String? = null,
        random: Random = SecureRandom().asKotlinRandom()
    ): EasyTierProfiles {
        val current = active ?: return this
        val taken = profiles.filter { it.id != current.id }.map { (it.fixedIp as String?).orEmpty() }.toSet()
        val assigned = current.withAssignedIp(taken, lastIp, random)
        return if (assigned == current) this else copy(
            profiles = profiles.map { if (it.id == current.id) assigned else it })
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
                // Never inherit a lease from the package: it would be identical on
                // every device that installs the private build.
                gson.fromJson(it, EasyTierConfig::class.java).copy(fixedIp = "", autoIp = false)
            }
        }

        fun load(context: Context) = decode(MmkvManager.decodeSettingsString(KEY), preset(context), Build.MODEL)

        // Last address EasyTier actually gave this profile, kept outside the profile
        // JSON so the service process can record it without racing UI profile saves.
        fun lastIp(id: String): String? = MmkvManager.decodeSettingsString("easytier_last_ip_$id")

        fun saveLastIp(id: String, ip: String) {
            if (lastIp(id) != ip) MmkvManager.encodeSettings("easytier_last_ip_$id", ip)
        }

        fun decode(raw: String?, packaged: EasyTierConfig?, model: String): EasyTierProfiles {
            val preset = packaged?.copy(fixedIp = "", autoIp = false)
            val json = raw?.let { JsonParser.parseString(it).asJsonObject }
            if (json?.has("profiles") == true) {
                val saved = gson.fromJson(json, EasyTierProfiles::class.java)
                return saved.copy(profiles = saved.profiles.map {
                    val normalized = it.copy(fixedIp = (it.fixedIp as String?).orEmpty())
                    if (normalized.secret.isEmpty() && preset != null) {
                        normalized.copy(secret = preset.secret)
                    } else normalized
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

/** Strict IPv4 host-address helpers for the per-device fixed-IP lease. */
internal object EasyTierIp {
    fun parse(value: String): Int? {
        val octets = value.split(".", limit = 5)
        if (octets.size != 4) return null
        var result = 0
        for (octet in octets) {
            val n = octet.toIntOrNull() ?: return null
            if (n !in 0..255 || octet != n.toString()) return null
            result = (result shl 8) or n
        }
        return result
    }

    fun format(value: Int): String =
        (24 downTo 0 step 8).joinToString(".") { ((value ushr it) and 255).toString() }

    fun isHost(ip: String, subnet: String): Boolean {
        val parsed = parse(ip) ?: return false
        return runCatching { PacketRoute(subnet).isHost(parsed) }.getOrDefault(false)
    }

    /**
     * Pick a free host address, preferring host offsets 100..250 so generated leases
     * stay clear of the low addresses used by manually configured infrastructure.
     * Random per device: two phones with the same preset must not pick the same IP.
     */
    fun generate(subnet: String, taken: Set<String>, random: Random = SecureRandom().asKotlinRandom()): String {
        val route = PacketRoute(subnet)
        val hosts = route.hostCount()
        val takenOffsets = taken.mapNotNull { parse(it) }.map { route.offset(it) }.toSet()
        var low = 100L
        var high = minOf(250L, hosts)
        if (high < low) {
            low = if (hosts > 2) 2 else 1
            high = hosts
        }
        val span = (high - low + 1).toInt()
        var offset = low + random.nextInt(span)
        repeat(span) {
            if (offset !in takenOffsets) return format(route.hostAt(offset))
            offset = if (offset == high) low else offset + 1
        }
        // Preferred range exhausted: scan the rest of the subnet from a random start.
        if (hosts > span) {
            var candidate = 1 + (random.nextLong() and Long.MAX_VALUE) % hosts
            repeat(minOf(hosts, 100_000L).toInt()) {
                if (candidate !in takenOffsets && candidate !in low..high) {
                    return format(route.hostAt(candidate))
                }
                candidate = if (candidate == hosts) 1 else candidate + 1
            }
        }
        throw IllegalStateException("no free IP address in $subnet")
    }
}
