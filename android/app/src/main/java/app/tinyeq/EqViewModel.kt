package app.tinyeq

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val SEND_INTERVAL_MS = 25L // höchstens 40 Updates pro Sekunde
private const val CLIP_HOLD_MS = 1500L
private const val KEY_HOST = "host"
private const val KEY_PORT = "port"

/**
 * Der lokale Zustand ist führend: Änderungen landen sofort in [state] und werden
 * gedrosselt an den Daemon geschickt. Eingehende Zustände überschreiben nie das
 * Band oder den Preamp, die gerade bewegt werden.
 */
class EqViewModel(app: Application) : AndroidViewModel(app) {

    private val client = EqClient(viewModelScope)
    private val prefs = app.getSharedPreferences("tinyeq", Context.MODE_PRIVATE)

    val connection: StateFlow<Connection> = client.connection

    private val _state = MutableStateFlow<EqState?>(null)
    val state: StateFlow<EqState?> = _state.asStateFlow()

    private val _meters = MutableStateFlow<ServerEvent.Meters?>(null)
    val meters: StateFlow<ServerEvent.Meters?> = _meters.asStateFlow()

    private val _clipping = MutableStateFlow(false)
    val clipping: StateFlow<Boolean> = _clipping.asStateFlow()

    private val _presets = MutableStateFlow<List<String>>(emptyList())
    val presets: StateFlow<List<String>> = _presets.asStateFlow()

    /** Preset, das gerade eingestellt ist; null, sobald etwas verändert wurde. */
    private val _activePreset = MutableStateFlow<String?>(null)
    val activePreset: StateFlow<String?> = _activePreset.asStateFlow()

    private val _selected = MutableStateFlow(0)
    val selected: StateFlow<Int> = _selected.asStateFlow()

    private val _discovered = MutableStateFlow<List<TinyHost>>(emptyList())
    val discovered: StateFlow<List<TinyHost>> = _discovered.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var draggingBand: Int? = null
    private var draggingPreamp = false
    private val dirtyBands = mutableSetOf<Int>()
    private var dirtyPreamp = false
    private var lastClips = -1L
    private var clipUntil = 0L

    init {
        viewModelScope.launch { client.events.collect { onEvent(it) } }
        viewModelScope.launch {
            while (isActive) {
                delay(SEND_INTERVAL_MS)
                flush()
            }
        }
        viewModelScope.launch {
            discoverTinyEq(app).collect { host ->
                _discovered.update { list -> list.filterNot { it.name == host.name } + host }
                if (connection.value is Connection.Disconnected) connect(host.host, host.port)
            }
        }
        prefs.getString(KEY_HOST, null)?.let { connect(it, prefs.getInt(KEY_PORT, DEFAULT_PORT)) }
    }

    fun connect(host: String, port: Int) {
        prefs.edit().putString(KEY_HOST, host).putInt(KEY_PORT, port).apply()
        client.connect(host, port)
    }

    fun select(index: Int) {
        _selected.value = index
    }

    fun startDrag(index: Int) {
        draggingBand = index
    }

    fun dragBand(index: Int, freq: Float, gain: Float) = updateBand(index) { b ->
        b.copy(freq = freq, gain = if (b.type.hasGain) gain else b.gain)
    }

    fun setQ(index: Int, q: Float) = updateBand(index) { it.copy(q = q) }

    /** Laufende Änderung über einen Slider; abgeschlossen mit [endDrag]. */
    fun editBand(index: Int, band: Band) {
        draggingBand = index
        updateBand(index) { band }
    }

    /** Einmalige Änderung (Typ, An/Aus), sofort senden. */
    fun commitBand(index: Int, band: Band) {
        updateBand(index) { band }
        flush()
    }

    fun endDrag() {
        draggingBand = null
        flush()
    }

    fun setPreamp(gain: Float) {
        draggingPreamp = true
        _state.update { it?.copy(preamp = gain.coerceIn(-GAIN_RANGE, GAIN_RANGE)) }
        dirtyPreamp = true
        // Eigene Änderungen spiegelt der Daemon nicht zurück, also hier abwählen.
        _activePreset.value = null
    }

    fun endPreamp() {
        draggingPreamp = false
        flush()
    }

    fun autoGain() {
        flush()
        client.send(Requests.simple("auto_gain"))
    }

    fun toggleBypass() {
        val s = _state.value ?: return
        _state.value = s.copy(bypass = !s.bypass)
        client.send(Requests.bypass(!s.bypass))
    }

    fun loadPreset(name: String) {
        flush()
        _activePreset.value = name
        client.send(Requests.preset("load_preset", name))
    }

    fun savePreset(name: String) {
        flush()
        client.send(Requests.preset("save_preset", name.trim()))
    }

    fun deletePreset(name: String) {
        client.send(Requests.preset("delete_preset", name))
    }

    fun reset() {
        dirtyBands.clear()
        dirtyPreamp = false
        client.send(Requests.simple("reset"))
    }

    private fun updateBand(index: Int, change: (Band) -> Band) {
        _state.update { s ->
            s?.copy(bands = s.bands.toMutableList().also { it[index] = change(it[index]).clamped() })
        }
        dirtyBands += index
        _activePreset.value = null
    }

    private fun flush() {
        val s = _state.value ?: return
        for (i in dirtyBands) client.send(Requests.setBand(i, s.bands[i]))
        dirtyBands.clear()
        if (dirtyPreamp) {
            client.send(Requests.setPreamp(s.preamp))
            dirtyPreamp = false
        }
    }

    private fun onEvent(event: ServerEvent) {
        when (event) {
            is ServerEvent.State -> {
                val local = _state.value
                val incoming = event.state
                val editing = draggingBand != null || dirtyBands.isNotEmpty() || draggingPreamp || dirtyPreamp
                _activePreset.value = if (editing) null else event.preset
                _state.value = if (local == null || local.bands.size != incoming.bands.size) {
                    incoming
                } else {
                    incoming.copy(
                        bands = incoming.bands.mapIndexed { i, b ->
                            if (i == draggingBand || i in dirtyBands) local.bands[i] else b
                        },
                        preamp = if (draggingPreamp || dirtyPreamp) local.preamp else incoming.preamp,
                    )
                }
                _selected.update { it.coerceIn(0, incoming.bands.lastIndex) }
            }
            is ServerEvent.Meters -> {
                val now = SystemClock.uptimeMillis()
                if (lastClips >= 0 && event.clips > lastClips) clipUntil = now + CLIP_HOLD_MS
                lastClips = event.clips
                _meters.value = event
                _clipping.value = now < clipUntil
            }
            is ServerEvent.Presets -> _presets.value = event.presets
            is ServerEvent.Error -> _messages.tryEmit(event.error)
        }
    }

    override fun onCleared() {
        client.close()
    }
}
