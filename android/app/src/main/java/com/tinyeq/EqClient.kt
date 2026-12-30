package com.tinyeq

import android.os.Build
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

private const val RETRY_MS = 2000L

sealed interface Connection {
    data object Disconnected : Connection
    data class Connecting(val target: String) : Connection
    data class Connected(val target: String) : Connection
    /** Der Rechner will eine PIN; [error] sagt, warum die letzte nicht galt. */
    data class NeedsPin(val target: String, val error: String?) : Connection
    /** Unter der Adresse antwortet nicht der Rechner, mit dem gekoppelt wurde. */
    data class Untrusted(val target: String) : Connection
}

/**
 * Verschlüsselter WebSocket zum Daemon, verbindet sich bei Abbruch alle 2 s neu. Klartext gibt es
 * nur für Daemons vor der PIN (bis 0.3.0) und nie für einen gekoppelten Rechner.
 */
class EqClient(private val scope: CoroutineScope, private val onPaired: (HostKey) -> Unit) {

    private val http = OkHttpClient.Builder()
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private val _connection = MutableStateFlow<Connection>(Connection.Disconnected)
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    private val _events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<ServerEvent> = _events.asSharedFlow()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var target: String? = null
    @Volatile private var hostKey: HostKey? = null
    @Volatile private var plain = false
    private var challenge: Challenge? = null
    // Jede neue Verbindung bekommt eine Nummer; Callbacks alter Sockets werden ignoriert.
    @Volatile private var generation = 0
    private var reconnect: Job? = null
    @Volatile private var pending: Challenge? = null

    private class Challenge(val event: ServerEvent.PinRequired, val fingerprint: String, val target: String) {
        @Volatile var proof: PairingProof? = null
    }

    fun connect(host: String, port: Int, key: HostKey?) {
        val h = if (':' in host) "[$host]" else host
        target = "$h:$port"
        hostKey = key
        plain = false
        val gen = ++generation
        reconnect?.cancel()
        socket?.close(1000, null)
        socket = null
        open(gen)
    }

    fun send(message: JsonObject) {
        if (_connection.value is Connection.Connected) socket?.send(message.toString())
    }

    /** Antwortet auf [Connection.NeedsPin]. */
    fun pair(pin: String) {
        val current = challenge ?: return
        val gen = generation
        challenge = null // gilt nur für einen Versuch, danach kommt eine neue
        _connection.value = Connection.Connecting(current.target)
        scope.launch(Dispatchers.Default) {
            val proof = runCatching {
                PairingProof(pin, current.event.salt, current.event.public, current.fingerprint.unhex())
            }.getOrNull()
            if (gen != generation) return@launch
            if (proof == null) {
                socket?.cancel()
            } else {
                pending = current.apply { this.proof = proof }
                socket?.send(Requests.pair(proof, Build.MODEL).toString())
            }
        }
    }

    fun close() {
        generation++
        reconnect?.cancel()
        socket?.close(1000, null)
        socket = null
        _connection.value = Connection.Disconnected
    }

    private fun open(gen: Int) {
        val t = target ?: return
        _connection.value = Connection.Connecting(t)
        challenge = null
        pending = null
        val key = hostKey
        val unencrypted = plain && key == null
        val trust = HostTrust(key?.fingerprint)
        val request = Request.Builder().url("${if (unencrypted) "ws" else "wss"}://$t/ws")
        if (key != null) request.header("Authorization", "Bearer ${key.key}")
        val client = if (unencrypted) http else trust.applyTo(http)
        socket = client.newWebSocket(request.build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                val event = runCatching { protocolJson.decodeFromString(ServerEvent.serializer(), text) }.getOrNull() ?: return
                when (event) {
                    is ServerEvent.PinRequired -> {
                        // Im Klartext gäbe es kein Zertifikat, das der Beweis absichert.
                        challenge = Challenge(event, trust.seen ?: return webSocket.cancel(), t)
                        _connection.value = Connection.NeedsPin(t, event.error)
                    }
                    is ServerEvent.Paired -> {
                        val paired = pending
                        pending = null
                        if (paired?.proof?.accepts(event.proof) != true) return webSocket.cancel()
                        val new = HostKey(paired.fingerprint, event.key)
                        hostKey = new
                        onPaired(new)
                    }
                    else -> {
                        _connection.value = Connection.Connected(t)
                        _events.tryEmit(event)
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen == generation) scheduleReconnect(gen)
            }

            override fun onFailure(webSocket: WebSocket, error: Throwable, response: Response?) {
                if (gen != generation) return
                val noTls = error is SSLException
                // Ein Daemon bis 0.3.0 versteht kein TLS; beim nächsten Mal wieder erst verschlüsselt.
                plain = noTls && key == null
                scheduleReconnect(gen, if (plain) 0 else RETRY_MS)
                if (noTls && key != null) _connection.value = Connection.Untrusted(t)
            }
        })
    }

    private fun scheduleReconnect(gen: Int, wait: Long = RETRY_MS) {
        socket = null
        target?.let { _connection.value = Connection.Connecting(it) }
        reconnect?.cancel()
        reconnect = scope.launch {
            delay(wait)
            if (gen == generation) open(gen)
        }
    }
}
