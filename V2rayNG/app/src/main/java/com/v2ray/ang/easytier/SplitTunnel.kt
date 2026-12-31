package com.v2ray.ang.easytier

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.VpnService
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.FileDescriptor
import java.net.InetAddress

/** One datagram equals one raw IP packet in both directions. Neither core reads the system TUN. */
internal class SplitTunnel(
    private val vpn: VpnService,
    private val tun: () -> ParcelFileDescriptor,
    private val configure: (InetAddress?) -> Boolean
) : Closeable, ServiceConnection {
    private val descriptors = mutableListOf<ParcelFileDescriptor>()
    private var pump: Job? = null
    private var bound = false
    @Volatile private var ready = false
    lateinit var proxy: ParcelFileDescriptor
        private set
    private lateinit var overlay: ParcelFileDescriptor

    private fun pair(): Pair<ParcelFileDescriptor, ParcelFileDescriptor> {
        val a = FileDescriptor()
        val b = FileDescriptor()
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, a, b)
        try {
            Os.fcntlInt(a, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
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
                        try {
                            val count = Os.read(ports[i].fd, packet, 0, packet.size)
                            if (count <= 0) continue
                            val target = if (i == 0) PacketRoute.destination(packet, count) else 0
                            if ((i == PacketRoute.EASYTIER || target == PacketRoute.EASYTIER) && !ready) continue
                            Os.write(ports[target].fd, packet, 0, count)
                        } catch (e: ErrnoException) {
                            // A full datagram queue must never block the other path or leak private traffic.
                            if (e.errno != OsConstants.EAGAIN && e.errno != OsConstants.EINTR) {
                                logEasyTierFailure("packet on port $i", e)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive) logEasyTierFailure("TUN poll", e)
            }
        }.also { it.invokeOnCompletion { releaseDescriptors() } }
        try {
            bound = vpn.bindService(Intent(vpn, EasyTierService::class.java), this, Context.BIND_AUTO_CREATE)
            check(bound)
        } catch (e: Exception) {
            logEasyTierFailure("bind", e)
        }
    }

    private val replies = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (bound) {
            val ip = msg.arg1
            updateAddress(if (ip == 0) null else InetAddress.getByAddress(
                ByteArray(4) { (ip ushr (24 - it * 8)).toByte() }
            ))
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
            logEasyTierFailure("send descriptor", e)
        }
    }

    override fun onServiceDisconnected(name: ComponentName) { ready = false }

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
        if (bound) {
            bound = false
            vpn.unbindService(this)
        }
        pump?.cancel()
    }
}
