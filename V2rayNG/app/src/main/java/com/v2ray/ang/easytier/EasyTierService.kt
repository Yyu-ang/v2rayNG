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
import org.json.JSONObject

/** Bound in its own process so a native fault cannot terminate the proxy daemon. */
class EasyTierService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        val fd = message.obj as? ParcelFileDescriptor ?: return@Handler false
        val reply = message.replyTo
        scope.launch {
            try {
                instanceLock.withLock {
                    val (config, _) = EasyTierConfig.load(this@EasyTierService)
                    if (!config.enabled) return@withLock
                    check(EasyTierJNI.runNetworkInstance(config.toml()) == 0)
                    try {
                        var current = 0
                        while (isActive) {
                            val addr = address()
                            if (addr != current) {
                                // EasyTier drains its mobile NIC on every DHCP address change.
                                if (addr != 0) check(EasyTierJNI.setTunFd(INSTANCE, fd.fd) == 0)
                                reply.send(Message.obtain(null, 0, addr, 0))
                                current = addr
                            }
                            delay(1500)
                        }
                    } finally {
                        EasyTierJNI.deleteNetworkInstance(INSTANCE)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logEasyTierFailure("network", e)
            } catch (e: LinkageError) {
                logEasyTierFailure("JNI load", e)
            }
        }.invokeOnCompletion { fd.close() }
        true
    })

    private fun address(): Int {
        val info = JSONObject(EasyTierJNI.collectNetworkInfos(1) ?: return 0)
            .optJSONObject("map")?.optJSONObject(INSTANCE) ?: return 0
        val addr = info.optJSONObject("my_node_info")?.optJSONObject("virtual_ipv4")
            ?.optJSONObject("address")?.optInt("addr") ?: return 0
        return if (addr ushr 8 == 0x0a6300 && (addr and 255) in 1..254) addr else 0
    }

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
