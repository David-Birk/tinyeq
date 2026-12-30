package com.tinyeq

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

const val MIC_NONE = "Ohne Kalibrierung"
const val MIC_ECM8000 = "Behringer ECM8000"
private const val KEY_MIC = "mic"
private const val MAX_CALIBRATION_BYTES = 1_000_000

/** Mikrofone, deren Hersteller zu jeder Seriennummer eine eigene Datei anbieten. */
val SERIAL_MICS = listOf(
    "miniDSP UMIK-1 / UMIK-2" to "https://support.minidsp.com/support/solutions/articles/47000681537-where-is-my-umik-1-2-calibration-file-",
    "Dayton Audio EMM-6 / UMM-6" to "https://support.daytonaudio.com/MicrophoneCalibrationTool",
)

data class MeasureState(
    val inputs: List<Input> = emptyList(),
    /** `name` des gewählten Eingangs. */
    val input: String? = null,
    /** Importierte Kalibrierdateien. */
    val imported: List<String> = emptyList(),
    val mic: String = MIC_NONE,
    /** Sweep in dBFS; leise anfangen. */
    val level: Float = -36f,
    val running: Channel? = null,
    /** Unkorrigierte Messungen, damit sich das Mikrofon danach noch wechseln lässt. */
    val results: Map<Channel, List<Float>> = emptyMap(),
    val error: String? = null,
    val upTo: Float = 300f,
    /** Vorschlag je Kanal, sobald beide gemessen sind. */
    val suggestion: List<List<Band>>? = null,
    val calibration: Calibration? = null,
)

/** Ablauf des Einmessens: erst links, dann rechts, dann der Vorschlag. */
class Measuring(
    private val app: Application,
    private val scope: CoroutineScope,
    private val send: (JsonObject) -> Unit,
    private val currentBands: () -> List<List<Band>>?,
) {
    private val dir = File(app.filesDir, "calibration")
    private val prefs = app.getSharedPreferences("tinyeq", Application.MODE_PRIVATE)
    private val _state = MutableStateFlow(MeasureState())
    val state: StateFlow<MeasureState> = _state.asStateFlow()

    init {
        val imported = dir.list().orEmpty().sorted()
        _state.update { it.copy(imported = imported) }
        prefs.getString(KEY_MIC, null)?.takeIf { it == MIC_ECM8000 || it in imported }?.let(::chooseMic)
    }

    fun onInputs(inputs: List<Input>) = _state.update { s ->
        s.copy(inputs = inputs, input = s.input.takeIf { name -> inputs.any { it.name == name } } ?: inputs.firstOrNull()?.name)
    }

    /** Neuer Rechner oder Verbindung weg: Messungen gelten nur für den Raum, in dem sie entstanden. */
    fun onDisconnected(otherHost: Boolean) = _state.update { s ->
        val broken = if (s.running != null) "Verbindung während der Messung verloren" else s.error
        if (otherHost) {
            s.copy(inputs = emptyList(), input = null, running = null, results = emptyMap(), suggestion = null, error = null)
        } else {
            // Der Daemon meldet die Interfaces beim Verbinden neu; ohne ihn lässt sich nichts messen.
            s.copy(inputs = emptyList(), running = null, error = broken)
        }
    }

    fun chooseInput(name: String) = _state.update { it.copy(input = name) }

    fun setLevel(level: Float) = _state.update { it.copy(level = level) }

    fun setRange(upTo: Float) {
        _state.update { it.copy(upTo = upTo) }
        suggest()
    }

    fun chooseMic(name: String) {
        scope.launch {
            val calibration = withContext(Dispatchers.IO) {
                runCatching {
                    when (name) {
                        MIC_NONE -> null
                        MIC_ECM8000 -> app.resources.openRawResource(R.raw.ecm8000).reader().use { it.readText() }
                        else -> File(dir, name).readText()
                    }?.let { checkNotNull(Calibration.parse(it)) }
                }
            }
            if (calibration.isFailure) {
                _state.update { it.copy(error = "Kalibrierdatei „$name“ ist nicht lesbar") }
                return@launch
            }
            prefs.edit().putString(KEY_MIC, name).apply()
            _state.update { it.copy(mic = name, calibration = calibration.getOrNull(), error = null) }
            suggest()
        }
    }

    fun importMic(uri: Uri) {
        scope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = app.contentResolver
                    val shown = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    // Der Name kommt von einer anderen App und wird zum Dateinamen.
                    val name = (shown ?: "Mikrofon").replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trimStart('.').take(60).ifBlank { "Mikrofon" }
                    val bytes = checkNotNull(resolver.openInputStream(uri)).use { it.readNBytesCompat(MAX_CALIBRATION_BYTES) }
                    checkNotNull(Calibration.parse(bytes.decodeToString()))
                    dir.mkdirs()
                    File(dir, name).writeBytes(bytes)
                    name
                }.getOrNull()
            }
            if (name == null) {
                _state.update { it.copy(error = "Das ist keine Kalibrierdatei (Zeilen mit Frequenz und dB)") }
            } else {
                _state.update { it.copy(imported = (it.imported + name).distinct().sorted()) }
                chooseMic(name)
            }
        }
    }

    fun removeMic(name: String) {
        File(dir, name).delete()
        _state.update { it.copy(imported = it.imported - name) }
        if (_state.value.mic == name) chooseMic(MIC_NONE)
    }

    fun start() {
        if (_state.value.running != null || _state.value.inputs.isEmpty()) return
        _state.update { it.copy(results = emptyMap(), suggestion = null, error = null) }
        measure(Channel.LEFT)
    }

    /** Bricht nur die eigene Messung ab, nicht die eines anderen Handys. */
    fun stop() {
        if (_state.value.running != null) send(Requests.simple("stop_measure"))
    }

    /** Meldet der Daemon einen Fehler als `error`, kam die Messung gar nicht erst zustande. */
    fun onError(message: String) = _state.update { if (it.running != null) it.copy(running = null, error = message) else it }

    fun onMeasurement(event: ServerEvent.Measurement) {
        // Messungen, die ein anderes Handy gestartet hat, gehen uns nichts an.
        if (_state.value.running != event.channel) return
        when (event.phase) {
            MeasurePhase.IDLE, MeasurePhase.RUNNING -> {}
            MeasurePhase.FAILED -> _state.update { it.copy(running = null, error = event.error) }
            MeasurePhase.DONE -> {
                _state.update { it.copy(running = null, results = it.results + (event.channel to event.db)) }
                if (event.channel == Channel.LEFT) measure(Channel.RIGHT) else suggest()
            }
        }
    }

    private fun measure(channel: Channel) {
        val s = _state.value
        val input = s.input ?: return
        _state.update { it.copy(running = channel) }
        send(Requests.measure(input, channel, s.level))
    }

    private fun suggest() {
        val s = _state.value
        val current = currentBands() ?: return
        if (s.results.size < 2) return
        scope.launch {
            val bands = withContext(Dispatchers.Default) {
                Channel.entries.map { ch ->
                    suggestBands(s.results.getValue(ch).corrected(s.calibration), current[ch.index], s.upTo.toDouble())
                }
            }
            // Inzwischen kann neu gemessen oder etwas anderes gewählt worden sein.
            _state.update { if (it.results == s.results && it.mic == s.mic && it.upTo == s.upTo) it.copy(suggestion = bands) else it }
        }
    }
}

/** `InputStream.readNBytes` gibt es erst ab API 33. */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        out.write(buffer, 0, n)
        check(out.size() <= limit) { "Datei zu groß" }
    }
}
