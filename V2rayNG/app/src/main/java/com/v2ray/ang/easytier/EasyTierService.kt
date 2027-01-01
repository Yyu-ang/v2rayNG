package com.v2ray.ang.easytier

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger
import android.os.Message
import android.os.ParcelFileDescriptor
import com.easytier.jni.EasyTierJNI
import com.v2ray.ang.easytier.EasyTierConfig.Companion.INSTANCE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Bound in its own process so a native fault cannot terminate the proxy daemon. */
class EasyTierService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        val fd = message.obj as? ParcelFileDescriptor ?: return@Handler false
        val reply = message.replyTo
        scope.launch {
            var id = ""
            var phase = "MMKV"
            fun report(status: EasyTierStatus) {
                reply.send(Message.obtain(null, 0, status.address, 0).apply {
                    data.putString("status", EasyTierStatus.gson.toJson(status))
                    data.putString("event", status.failure ?: if (status.conflict != null) {
                        "IP conflict ${status.ip} (${status.conflict})"
                    } else {
                        "IP ${status.ip ?: "—"} · UDP NAT ${status.nat} · P2P ${status.directCount}/${status.devices.size}"
                    })
                })
            }
            fun failed(cause: Throwable) {
                logEasyTierFailure("$id $phase", cause)
                runCatching { report(EasyTierStatus(id, failure = "$phase: ${cause.javaClass.simpleName}")) }
                    .onFailure { logEasyTierFailure("$id IPC", it) }
            }
            try {
                instanceLock.withLock {
                    val loaded = EasyTierProfiles.load(this@EasyTierService)
                    val pending = loaded.active?.takeIf { loaded.enabled } ?: return@withLock
                    id = pending.id
                    phase = "fixed IP"
                    val profiles = loaded.withActiveAssigned(EasyTierProfiles.lastIp(id))
                    if (profiles != loaded) check(profiles.save(this@EasyTierService))
                    val config = profiles.active ?: return@withLock
                    phase = "JNI.start"
                    check(EasyTierJNI.runNetworkInstance(config.toml()) == 0)
                    try {
                        var current = 0
                        while (isActive) {
                            phase = "JNI.info"
                            val raw = EasyTierJNI.collectNetworkInfos(1)
                            val status = try {
                                EasyTierStatus.parse(raw, id, config) { local, last ->
                                    check(EasyTierJNI.setRelayPreference(local, last) == 0)
                                }
                            } catch (error: RuntimeException) {
                                logEasyTierFailure("$id $phase", error)
                                EasyTierStatus(id, current, failure = "$phase: ${error.javaClass.simpleName}")
                            }
                            status.ip?.let { EasyTierProfiles.saveLastIp(id, it) }
                            val addr = status.address
                            if (addr != current) {
                                // EasyTier drains its mobile NIC on every DHCP address change.
                                phase = "JNI.TUN"
                                if (addr != 0) check(EasyTierJNI.setTunFd(INSTANCE, fd.fd) == 0)
                                current = addr
                            }
                            phase = "IPC"
                            report(status)
                            delay(1500)
                        }
                    } finally {
                        EasyTierJNI.deleteNetworkInstance(INSTANCE)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } catch (e: LinkageError) {
                failed(e)
            }
        }.invokeOnCompletion { fd.close() }
        true
    })

    override fun onBind(intent: Intent): IBinder = endpoint.binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        // A new binding may arrive while the preceding service is still stopping JNI.
        val instanceLock = Mutex()
    }
}
