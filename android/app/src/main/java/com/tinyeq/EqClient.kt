package com.tinyeq

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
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

sealed interface Connection {
    data object Disconnected : Connection
    data class Connecting(val target: String) : Connection
    data class Connected(val target: String) : Connection
}

/** WebSocket zum Daemon, verbindet sich bei Abbruch alle 2 s neu. */
class EqClient(private val scope: CoroutineScope) {

    private val http = OkHttpClient.Builder()
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private val _connection = MutableStateFlow<Connection>(Connection.Disconnected)
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    private val _events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<ServerEvent> = _events.asSharedFlow()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var target: String? = null
    // Jede neue Verbindung bekommt eine Nummer; Callbacks alter Sockets werden ignoriert.
    @Volatile private var generation = 0
    private var reconnect: Job? = null

    fun connect(host: String, port: Int) {
        val h = if (':' in host) "[$host]" else host
        target = "$h:$port"
        val gen = ++generation
        reconnect?.cancel()
        socket?.close(1000, null)
        socket = null
        open(gen)
    }

    fun send(message: JsonObject) {
        socket?.send(message.toString())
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
        val request = Request.Builder().url("ws://$t/ws").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (gen == generation) _connection.value = Connection.Connected(t)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                runCatching { protocolJson.decodeFromString(ServerEvent.serializer(), text) }
                    .onSuccess { _events.tryEmit(it) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen == generation) scheduleReconnect(gen)
            }

            override fun onFailure(webSocket: WebSocket, error: Throwable, response: Response?) {
                if (gen == generation) scheduleReconnect(gen)
            }
        })
    }

    private fun scheduleReconnect(gen: Int) {
        socket = null
        target?.let { _connection.value = Connection.Connecting(it) }
        reconnect?.cancel()
        reconnect = scope.launch {
            delay(2000)
            if (gen == generation) open(gen)
        }
    }
}
