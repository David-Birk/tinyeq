package com.tinyeq

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.Serializable

/** Ein Rechner mit TinyEQ. Der Name bleibt, die Adresse kann sich per DHCP ändern. */
@Serializable
data class TinyHost(
    val name: String,
    val host: String,
    val port: Int,
    /** Ergebnis des Koppelns, verschlüsselt mit [KeyVault]. */
    val key: String? = null,
) {
    fun sameAs(other: TinyHost) = name == other.name || (host == other.host && port == other.port)
}

/** Nimmt [found] auf; ein schon bekannter Rechner behält Platz und Kopplung und bekommt Name und Adresse von [found]. */
fun List<TinyHost>.merge(found: TinyHost): List<TinyHost> {
    val index = indexOfFirst { it.sameAs(found) }
    if (index < 0) return this + found
    // Beim Namen gekoppelt geht vor: Die Adresse kann inzwischen ein anderer Rechner haben.
    val key = found.key ?: (filter { it.name == found.name } + filter { it.sameAs(found) }).firstNotNullOfOrNull { it.key }
    return mapIndexedNotNull { i, host ->
        if (i == index) found.copy(key = key) else host.takeUnless { it.sameAs(found) }
    }
}

/** Sucht per mDNS nach `_tinyeq._tcp` (angekündigt von Avahi auf dem Rechner). */
@Suppress("DEPRECATION") // resolveService/host: die Nachfolger gibt es erst ab API 34
fun discoverTinyEq(context: Context): Flow<TinyHost> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)

    // Vor Android 14 löst NsdManager nur einen Dienst gleichzeitig auf, weitere schlagen fehl.
    val waiting = ArrayDeque<NsdServiceInfo>()
    fun resolveNext() {
        val info = synchronized(waiting) { waiting.firstOrNull() } ?: return
        fun done() {
            synchronized(waiting) { waiting.removeFirst() }
            resolveNext()
        }
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(resolved: NsdServiceInfo) {
                resolved.host?.hostAddress?.let {
                    // Avahi kündigt „TinyEQ auf <Rechner>“ an.
                    trySend(TinyHost(resolved.serviceName.removePrefix("TinyEQ auf "), it, resolved.port))
                }
                done()
            }

            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = done()
        })
    }

    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) {
            val idle = synchronized(waiting) { waiting.isEmpty().also { waiting.addLast(info) } }
            if (idle) resolveNext()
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
