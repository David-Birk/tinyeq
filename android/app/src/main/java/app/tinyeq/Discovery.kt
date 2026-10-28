package app.tinyeq

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class TinyHost(val name: String, val host: String, val port: Int)

/** Sucht per mDNS nach `_tinyeq._tcp` (angekündigt von Avahi auf dem Tiny). */
@Suppress("DEPRECATION") // resolveService/host: die Nachfolger gibt es erst ab API 34
fun discoverTinyEq(context: Context): Flow<TinyHost> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)

    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val address = resolved.host?.hostAddress ?: return
                    trySend(TinyHost(resolved.serviceName, address, resolved.port))
                }

                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
            })
        }

        override fun onServiceLost(info: NsdServiceInfo) {}
        override fun onDiscoveryStarted(serviceType: String) {}
        override fun onDiscoveryStopped(serviceType: String) {}
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            close()
        }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
    }

    nsd.discoverServices("_tinyeq._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}
