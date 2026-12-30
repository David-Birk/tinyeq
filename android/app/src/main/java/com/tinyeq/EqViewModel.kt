package com.tinyeq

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

    private val _mode = MutableStateFlow(ChannelMode.BOTH)
    val mode: StateFlow<ChannelMode> = _mode.asStateFlow()
    /** Beim ersten Zustand: sind die Kanäle verschieden, mit „Links“ starten. */
    private var modeChosen = false

    private val _discovered = MutableStateFlow<List<TinyHost>>(emptyList())
    val discovered: StateFlow<List<TinyHost>> = _discovered.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var draggingBand: Int? = null
    private var draggingPreamp = false
    /** Geänderte, noch nicht gesendete Bänder: Modus (welche Kanäle) und Index. */
    private val dirtyBands = mutableSetOf<Pair<ChannelMode, Int>>()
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

    /** Wechselt zwischen L + R, Links und Rechts. Offene Änderungen gehen vorher raus. */
    fun setMode(mode: ChannelMode) {
        flush()
        modeChosen = true
        _mode.value = mode
    }

    /** Übernimmt alle Bänder von [from] auf den anderen Kanal. */
    fun copyChannel(from: Channel) {
        flush()
        _state.update { s ->
            s?.copy(channels = s.channels.toMutableList().also { it[from.other.index] = it[from.index] })
        }
        client.send(Requests.copyChannel(from))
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
        // Anti-Clip kann den Preamp während des Ziehens gesenkt haben.
        client.send(Requests.simple("get_state"))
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

    fun toggleAntiClip() {
        val s = _state.value ?: return
        _state.value = s.copy(antiClip = !s.antiClip)
        client.send(Requests.antiClip(!s.antiClip))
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

    /** Ändert das angezeigte Band; im Modus L + R landet das Ergebnis auf beiden Kanälen. */
    private fun updateBand(index: Int, change: (Band) -> Band) {
        val mode = _mode.value
        _state.update { s ->
            s?.withBand(mode, index, change(s.bands(mode.shown)[index]).clamped())
        }
        dirtyBands += mode to index
        _activePreset.value = null
    }

    private fun flush() {
        val s = _state.value ?: return
        for ((mode, i) in dirtyBands) client.send(Requests.setBand(i, s.bands(mode.shown)[i], mode.channel))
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
                if (!modeChosen) {
                    modeChosen = true
                    if (!incoming.linked) _mode.value = ChannelMode.LEFT
                }
                val sameShape = local != null &&
                    local.channels.size == incoming.channels.size &&
                    local.channels.indices.all { local.channels[it].size == incoming.channels[it].size }
                _state.value = if (local == null || !sameShape) {
                    incoming
                } else {
                    incoming.copy(
                        channels = incoming.channels.mapIndexed { ch, bands ->
                            bands.mapIndexed { i, b -> if (isBusy(ch, i)) local.channels[ch][i] else b }
                        },
                        preamp = if (draggingPreamp || dirtyPreamp) local.preamp else incoming.preamp,
                    )
                }
                _selected.update { it.coerceIn(0, incoming.channels[0].lastIndex) }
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

    /** Wird Band [index] auf Kanal [ch] gerade gezogen oder wartet es aufs Senden? */
    private fun isBusy(ch: Int, index: Int): Boolean {
        fun ChannelMode.covers() = channel == null || channel.index == ch
        return (index == draggingBand && _mode.value.covers()) ||
            dirtyBands.any { (mode, i) -> i == index && mode.covers() }
    }

    override fun onCleared() {
        client.close()
    }
}
