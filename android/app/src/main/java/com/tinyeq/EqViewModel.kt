package com.tinyeq

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject

private const val SEND_INTERVAL_MS = 25L // höchstens 40 Updates pro Sekunde
private const val CLIP_HOLD_MS = 1500L
private const val RECONNECT_WAIT_MS = 8000L
private const val KEY_HOST = "host" // bis 0.2.0: nur eine Adresse
private const val KEY_PORT = "port"
private const val KEY_HOSTS = "hosts"
private const val KEY_CURRENT = "current"
private const val KEY_LEGACY = "legacy"
private const val KEY_AUTO_CONNECT = "auto_connect"
private const val PROBE_TIMEOUT_MS = 1500

/**
 * Der lokale Zustand ist führend: Änderungen landen sofort in [state] und werden
 * gedrosselt an den Daemon geschickt. Eingehende Zustände überschreiben nie das
 * Band oder den Preamp, die gerade bewegt werden.
 */
class EqViewModel(app: Application) : AndroidViewModel(app) {

    private val client = EqClient(viewModelScope, ::onPaired)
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

    /** Bedienung der ersten Version: alles offen statt in Menüs. */
    private val _legacy = MutableStateFlow(prefs.getBoolean(KEY_LEGACY, false))
    val legacy: StateFlow<Boolean> = _legacy.asStateFlow()

    /** Beim Start gleich zum letzten Rechner statt zur Übersicht. */
    private val _autoConnect = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CONNECT, false))
    val autoConnect: StateFlow<Boolean> = _autoConnect.asStateFlow()

    /** Alle bekannten Rechner: gefunden oder von Hand eingetragen. */
    private val _hosts = MutableStateFlow(loadHosts())
    val hosts: StateFlow<List<TinyHost>> = _hosts.asStateFlow()

    /** Null: Die Übersicht der Rechner ist zu sehen. */
    private val _currentHost = MutableStateFlow<TinyHost?>(null)
    val currentHost: StateFlow<TinyHost?> = _currentHost.asStateFlow()

    /** Zum Speichern bereite Presets; die Oberfläche fragt dann nach dem Ort. */
    private val _backupReady = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val backupReady: SharedFlow<Unit> = _backupReady.asSharedFlow()
    private var backup: String? = null

    /** Gelesene Sicherung, die noch bestätigt werden muss. */
    private val _pendingImport = MutableStateFlow<JsonObject?>(null)
    val pendingImport: StateFlow<JsonObject?> = _pendingImport.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val updater = Updater(app)
    val appUpdate: StateFlow<AppUpdate> = updater.state

    /** Null, solange der Daemon seine Version nicht genannt hat (vor 0.3.0 oder nicht verbunden). */
    private val _daemon = MutableStateFlow<ServerEvent.Daemon?>(null)
    val daemon: StateFlow<ServerEvent.Daemon?> = _daemon.asStateFlow()

    /** Einmessen mit einem Messmikrofon am Rechner. */
    val measuring = Measuring(app, viewModelScope, client::send) { _state.value?.channels }

    /** Stand vor dem Übernehmen einer Messung, zum Zurücknehmen. */
    private val _beforeMeasured = MutableStateFlow<EqState?>(null)
    val beforeMeasured: StateFlow<EqState?> = _beforeMeasured.asStateFlow()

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
            // Nach Neustart oder Rechnerwechsel gilt die alte Version nicht mehr.
            connection.collect {
                if (it !is Connection.Connected) {
                    _daemon.value = null
                    measuring.onDisconnected(otherHost = false)
                }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(SEND_INTERVAL_MS)
                flush()
            }
        }
        viewModelScope.launch {
            discoverTinyEq(app).collect(::onFound)
        }
        if (_autoConnect.value) {
            val last = prefs.getString(KEY_CURRENT, null)
            _hosts.value.find { it.name == last }?.let(::connect)
        }
    }

    /** Fragt nach neuen Versionen, höchstens einmal pro Stunde. */
    fun checkForUpdates() {
        viewModelScope.launch { updater.check() }
    }

    fun updateApp() {
        viewModelScope.launch { updater.install() }
    }

    fun updateDaemon() = client.send(Requests.simple("update"))

    /** Wechselt zu [host] und merkt ihn sich. */
    fun connect(host: TinyHost) {
        flush()
        // Nichts vom vorigen Rechner darf angezeigt oder an den neuen geschickt werden.
        forgetState()
        _hosts.update { it.merge(host) }
        // Mit dem Schlüssel aus der Liste: Gefundene und eingetippte Rechner bringen keinen mit.
        val known = _hosts.value.first { it.sameAs(host) }
        _currentHost.value = known
        saveHosts()
        client.connect(known.host, known.port, known.key?.let(KeyVault::open))
    }

    fun pair(pin: String) = client.pair(pin)

    /** Vergisst die Kopplung mit dem aktuellen Rechner; er fragt dann wieder nach der PIN. */
    fun pairAgain() {
        val host = _currentHost.value ?: return
        _hosts.update { hosts -> hosts.map { if (it.sameAs(host)) it.copy(key = null) else it } }
        connect(host.copy(key = null))
    }

    /** Kommt vom Netzwerk-Thread. */
    private fun onPaired(key: HostKey) {
        val target = _currentHost.value ?: return
        viewModelScope.launch {
            val sealed = runCatching { withContext(Dispatchers.Default) { KeyVault.seal(key) } }.getOrNull()
            if (sealed == null) {
                _messages.emit("Kopplung lässt sich nicht speichern, die PIN wird wieder abgefragt")
                return@launch
            }
            _hosts.update { hosts -> hosts.map { if (it.sameAs(target)) it.copy(key = sealed) else it } }
            _currentHost.update { if (it?.sameAs(target) == true) it.copy(key = sealed) else it }
            saveHosts()
        }
    }

    fun removeHost(host: TinyHost) {
        _hosts.update { it - host }
        if (_currentHost.value == host) disconnect()
        saveHosts()
    }

    /** Zurück zur Übersicht. */
    fun disconnect() {
        flush()
        client.close()
        forgetState()
        _currentHost.value = null
    }

    fun setAutoConnect(on: Boolean) {
        _autoConnect.value = on
        prefs.edit().putBoolean(KEY_AUTO_CONNECT, on).apply()
    }

    /** Antwortet unter der Adresse jemand? Sagt nichts darüber, ob es der gekoppelte Rechner ist. */
    suspend fun reachable(host: TinyHost): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { it.connect(InetSocketAddress(host.host, host.port), PROBE_TIMEOUT_MS) }
        }.isSuccess
    }

    private fun onFound(host: TinyHost) {
        val current = _currentHost.value
        when {
            // Neue Adresse (DHCP): dorthin verbinden. Sonst höchstens den Namen übernehmen.
            current != null && current.sameAs(host) && (current.host != host.host || current.port != host.port) &&
                connection.value !is Connection.Connected -> connect(host)
            else -> {
                _hosts.update { it.merge(host) }
                if (current?.sameAs(host) == true) _currentHost.value = _hosts.value.first { it.sameAs(host) }
                saveHosts()
            }
        }
    }

    private fun forgetState() {
        draggingBand = null
        draggingPreamp = false
        dirtyBands.clear()
        dirtyPreamp = false
        lastClips = -1
        clipUntil = 0
        modeChosen = false
        _mode.value = ChannelMode.BOTH
        _state.value = null
        _meters.value = null
        _clipping.value = false
        _presets.value = emptyList()
        _activePreset.value = null
        _daemon.value = null
        _pendingImport.value = null
        _beforeMeasured.value = null
        measuring.onDisconnected(otherHost = true)
    }

    private fun loadHosts(): List<TinyHost> {
        prefs.getString(KEY_HOSTS, null)?.let { json ->
            runCatching { return protocolJson.decodeFromString<List<TinyHost>>(json) }
        }
        val old = prefs.getString(KEY_HOST, null) ?: return emptyList()
        return listOf(TinyHost(old, old, prefs.getInt(KEY_PORT, DEFAULT_PORT)))
    }

    private fun saveHosts() {
        prefs.edit()
            .putString(KEY_HOSTS, protocolJson.encodeToString(_hosts.value))
            // In der Übersicht bleibt der letzte Rechner gemerkt.
            .apply { _currentHost.value?.let { putString(KEY_CURRENT, it.name) } }
            .apply()
    }

    fun exportPresets() {
        if (backupSupported()) client.send(Requests.simple("export_presets"))
    }

    /** Schreibt die zuletzt angeforderte Sicherung in die gewählte Datei. */
    fun writeBackup(uri: Uri) {
        val text = backup
        viewModelScope.launch {
            val written = text != null && withContext(Dispatchers.IO) {
                runCatching {
                    val stream = checkNotNull(getApplication<Application>().contentResolver.openOutputStream(uri, "wt"))
                    stream.use { it.write(text.toByteArray()) }
                }.isSuccess
            }
            _messages.emit(if (written) "Presets gesichert" else "Sichern fehlgeschlagen")
        }
    }

    fun readBackup(uri: Uri) {
        viewModelScope.launch {
            val presets = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = checkNotNull(getApplication<Application>().contentResolver.openInputStream(uri))
                    parseBackup(stream.reader().use { it.readText() })
                }.getOrNull()
            }
            if (presets == null) _messages.emit("Das ist keine Preset-Sicherung") else _pendingImport.value = presets
        }
    }

    fun finishImport(confirmed: Boolean) {
        val presets = _pendingImport.value ?: return
        _pendingImport.value = null
        if (!confirmed) return
        viewModelScope.launch {
            // Während der Dateiauswahl trennt Android die Verbindung, sie kommt gleich wieder.
            withTimeoutOrNull(RECONNECT_WAIT_MS) { _daemon.first { it != null } }
            if (backupSupported()) client.send(Requests.importPresets(presets))
        }
    }

    private fun backupSupported(): Boolean {
        if (connection.value !is Connection.Connected) {
            _messages.tryEmit("Nicht verbunden")
        } else if (_daemon.value == null) {
            _messages.tryEmit("TinyEQ auf diesem Rechner ist zu alt dafür")
        } else {
            return true
        }
        return false
    }

    fun toggleLegacy() {
        _legacy.update { !it }
        prefs.edit().putBoolean(KEY_LEGACY, _legacy.value).apply()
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

    /** Übernimmt den Vorschlag des Einmessens für beide Kanäle, samt passendem Preamp. */
    fun applyMeasured() {
        val before = _state.value ?: return
        val suggestion = measuring.state.value.suggestion ?: return
        // Beim zweiten Übernehmen bleibt der Stand von vor dem ersten.
        _beforeMeasured.update { it ?: before }
        sendChannels(suggestion)
        client.send(Requests.simple("auto_gain"))
    }

    fun undoMeasured() {
        val before = _beforeMeasured.value ?: return
        _beforeMeasured.value = null
        sendChannels(before.channels)
        client.send(Requests.setPreamp(before.preamp))
        client.send(Requests.simple("get_state"))
    }

    private fun sendChannels(channels: List<List<Band>>) {
        flush()
        _activePreset.value = null
        _state.update { it?.copy(channels = channels) }
        for (ch in Channel.entries) channels[ch.index].forEachIndexed { i, band -> client.send(Requests.setBand(i, band, ch)) }
        // L und R unterscheiden sich jetzt; bei „L + R“ würde die nächste Änderung einen Kanal überschreiben.
        if (_mode.value == ChannelMode.BOTH && channels[0] != channels[1]) _mode.value = ChannelMode.LEFT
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

    fun toggleAutoRaise() {
        val s = _state.value ?: return
        val on = !(s.autoRaise ?: return)
        _state.value = s.copy(autoRaise = on)
        client.send(Requests.autoRaise(on))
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
            is ServerEvent.PresetBackup -> {
                backup = event.presets.toString()
                _backupReady.tryEmit(Unit)
            }
            is ServerEvent.Daemon -> _daemon.value = event
            is ServerEvent.Inputs -> measuring.onInputs(event.inputs)
            is ServerEvent.Measurement -> measuring.onMeasurement(event)
            is ServerEvent.PinRequired, is ServerEvent.Paired -> {} // erledigt EqClient
            is ServerEvent.Error -> {
                measuring.onError(event.error)
                _messages.tryEmit(event.error)
            }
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
