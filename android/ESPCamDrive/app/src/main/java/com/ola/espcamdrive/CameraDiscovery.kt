package com.ola.espcamdrive

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

/** Firmware advertises _espcam._tcp with a stable device ID, independent of its DHCP address. */
class CameraDiscovery(context: Context) {
    private val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager

    @Suppress("DEPRECATION")
    suspend fun find(): List<CameraConnection> {
        val services = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val found = linkedMapOf<String, CameraConnection>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType.trimEnd('.') == "_espcam._tcp") services.trySend(service)
            }
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                services.close(AppError("Nie można wyszukać kamer w Wi-Fi ($code)"))
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        try {
            manager.discoverServices("_espcam._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            withTimeoutOrNull(7000) {
                while (true) {
                    val service = services.receive()
                    val camera = withTimeoutOrNull(1500) {
                        suspendCancellableCoroutine<CameraConnection?> { continuation ->
                            manager.resolveService(service, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                                    if (continuation.isActive) continuation.resume(null)
                                }
                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    val address = if (android.os.Build.VERSION.SDK_INT >= 34) {
                                        info.hostAddresses.firstOrNull { it is Inet4Address }
                                    } else info.host?.takeIf { it is Inet4Address }
                                    val id = info.attributes["id"]?.toString(Charsets.UTF_8).orEmpty()
                                    val camera = if (info.port == 80 && address != null &&
                                        id.matches(Regex("[0-9a-f]{12}"))) {
                                        CameraConnection(address.hostAddress.orEmpty(), id)
                                    } else null
                                    if (continuation.isActive) continuation.resume(camera)
                                }
                            })
                        }
                    }
                    if (camera != null) found[camera.deviceId] = camera
                }
            }
        } finally {
            runCatching { manager.stopServiceDiscovery(listener) }
            services.close()
        }
        return found.values.toList()
    }
}
