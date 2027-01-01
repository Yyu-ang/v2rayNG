package com.v2ray.ang.easytier

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.core.content.ContextCompat
import com.v2ray.ang.helper.MessageHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.FileDescriptor
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One datagram equals one raw IP packet in both directions. Neither core reads the system TUN. */
internal class SplitTunnel(
    private val vpn: VpnService,
    val route: PacketRoute,
    private val tun: () -> ParcelFileDescriptor,
    private val configure: (InetAddress?) -> Boolean
) : Closeable, ServiceConnection {
    private val descriptors = mutableListOf<ParcelFileDescriptor>()
    private var pump: Job? = null
    private var bound = false
    private var registered = false
    private var address = 0
    private var received = 0L
    private var snapshot: String? = null
    private val events = ArrayDeque<String>()
    private val query = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isOrderedBroadcast) return
            setResultExtras(Bundle().apply {
                if (SystemClock.elapsedRealtime() - received < 5000 && pump?.isActive == true) {
                    putString("status", snapshot)
                    putBoolean("ready", ready)
                }
                putStringArrayList("events", ArrayList(events))
            })
        }
    }

    private fun record(event: String) {
        if (events.firstOrNull()?.substringAfter(' ') == event) return
        if (events.size == 12) events.removeLast()
        events.addFirst(SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date()) + " " + event)
    }
    @Volatile private var ready = false
    lateinit var proxy: ParcelFileDescriptor
        private set
    private lateinit var overlay: ParcelFileDescriptor

    private fun pair(): Pair<ParcelFileDescriptor, ParcelFileDescriptor> {
        val a = FileDescriptor()
        val b = FileDescriptor()
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, a, b)
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                for (fd in arrayOf(a, b)) {
                    for (option in intArrayOf(OsConstants.SO_SNDBUF, OsConstants.SO_RCVBUF)) {
                        try {
                            Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, option, 4 * 1024 * 1024)
                        } catch (e: ErrnoException) {
                            logEasyTierFailure("socket buffer $option", e)
                        }
                    }
                }
            }
            // Only the pump end is ours. The native cores control their own blocking mode.
            if (Build.VERSION.SDK_INT >= 30) Os.fcntlInt(a, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            return ParcelFileDescriptor.dup(a).also(descriptors::add) to
                ParcelFileDescriptor.dup(b).also(descriptors::add)
        } finally {
            Os.close(a)
            Os.close(b)
        }
    }

    private fun openPorts(): Array<StructPollfd> {
        val (toProxy, proxyFd) = pair()
        val (toOverlay, overlayFd) = pair()
        proxy = proxyFd
        overlay = overlayFd
        val system = tun()
        return arrayOf(system, toProxy, toOverlay).map {
            StructPollfd().apply {
                fd = it.fileDescriptor
                events = OsConstants.POLLIN.toShort()
            }
        }.toTypedArray()
    }

    suspend fun start(scope: CoroutineScope) {
        val ports = try {
            withContext(Dispatchers.IO) { openPorts() }
        } catch (e: Exception) {
            releaseDescriptors()
            throw e
        }
        pump = scope.launch(Dispatchers.IO) {
            val packet = ByteArray(65535)
            val single = arrayOf(StructPollfd())
            fun available(fd: FileDescriptor, event: Int): Boolean {
                single[0].fd = fd
                single[0].events = event.toShort()
                return Os.poll(single, 0) > 0 && single[0].revents.toInt() and event != 0
            }
            try {
                while (isActive) {
                    val current = tun()
                    ports[0].fd = current.fileDescriptor
                    try {
                        if (Os.poll(ports, 150) == 0 || current !== tun()) continue
                    } catch (e: ErrnoException) {
                        if (current !== tun() || e.errno == OsConstants.EINTR) continue
                        throw e
                    }
                    for (i in ports.indices) {
                        if (ports[i].revents.toInt() and OsConstants.POLLIN == 0) continue
                        // Bound each burst so a busy TUN cannot starve either return path.
                        for (n in 0 until 32) {
                            if (!isActive || current !== tun()) break
                            try {
                                // VpnService supplies a nonblocking TUN. Before API 30 fcntlInt is
                                // unavailable, so poll the single-reader sockets until minSdk reaches 30.
                                if (Build.VERSION.SDK_INT < 30 && i != 0 && n > 0 &&
                                    !available(ports[i].fd, OsConstants.POLLIN)) break
                                val count = Os.read(ports[i].fd, packet, 0, packet.size)
                                if (count <= 0) break
                                val target = if (i == 0) route.destination(packet, count) else 0
                                if ((i == PacketRoute.EASYTIER || target == PacketRoute.EASYTIER) && !ready) continue
                                if (Build.VERSION.SDK_INT < 30 && target != 0 &&
                                    !available(ports[target].fd, OsConstants.POLLOUT)) continue
                                try {
                                    Os.write(ports[target].fd, packet, 0, count)
                                } catch (e: ErrnoException) {
                                    // Drop only this packet if the destination queue is full.
                                    if (e.errno != OsConstants.EAGAIN) throw e
                                }
                            } catch (e: ErrnoException) {
                                if (e.errno != OsConstants.EAGAIN && e.errno != OsConstants.EINTR) {
                                    logEasyTierFailure("packet on port $i", e)
                                }
                                break
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive) logEasyTierFailure("TUN poll", e)
            }
        }.also { it.invokeOnCompletion { releaseDescriptors() } }
        try {
            ContextCompat.registerReceiver(vpn, query, IntentFilter(MessageHelper.EASYTIER_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            record("VPN → JNI")
            bound = vpn.bindService(Intent(vpn, EasyTierService::class.java), this, Context.BIND_AUTO_CREATE)
            check(bound)
        } catch (e: Exception) {
            record("VPN → JNI × ${e.javaClass.simpleName}")
            logEasyTierFailure("bind", e)
        }
    }

    private val replies = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (bound) {
            val next = msg.arg1
            if (address != next || !ready && next != 0) updateAddress(EasyTierStatus.ipv4(next))
            address = next
            received = SystemClock.elapsedRealtime()
            snapshot = msg.data.getString("status")
            record(msg.data.getString("event").orEmpty() + if (ready) " · TUN ✓" else " · TUN —")
        }
        true
    })

    private fun updateAddress(next: InetAddress?) {
        ready = false
        try {
            if (next != null) ready = configure(next)
        } catch (e: Exception) {
            logEasyTierFailure("DHCP address", e)
        }
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (!bound) return
        try {
            Messenger(service).send(Message.obtain(null, 0, overlay).apply { replyTo = replies })
        } catch (e: Exception) {
            record("IPC × ${e.javaClass.simpleName}")
            logEasyTierFailure("send descriptor", e)
        }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        ready = false
        snapshot = null
        record("JNI ×")
    }

    private fun releaseDescriptors() {
        descriptors.forEach { fd ->
            try {
                fd.close()
            } catch (e: Exception) {
                logEasyTierFailure("close", e)
            }
        }
    }

    override fun close() {
        ready = false
        if (registered) {
            registered = false
            vpn.unregisterReceiver(query)
        }
        if (bound) {
            bound = false
            vpn.unbindService(this)
        }
        pump?.cancel()
    }
}
