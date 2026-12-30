package com.tinyeq

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Datenmodell und Protokoll, passend zu src/state.rs und src/protocol.rs im Daemon.

const val DEFAULT_PORT = 7070
const val MIN_FREQ = 20f
const val MAX_FREQ = 20_000f
const val GAIN_RANGE = 15f
const val MIN_Q = 0.1f
const val MAX_Q = 20f
const val MAX_PRESET_NAME = 40

@Serializable
enum class BandType(val label: String, val hasGain: Boolean) {
    @SerialName("peak") PEAK("Peak", true),
    @SerialName("low_shelf") LOW_SHELF("Low-Shelf", true),
    @SerialName("high_shelf") HIGH_SHELF("High-Shelf", true),
    @SerialName("low_pass") LOW_PASS("Low-Pass", false),
    @SerialName("high_pass") HIGH_PASS("High-Pass", false),
    @SerialName("notch") NOTCH("Notch", false),
}

@Serializable
data class Band(
    val type: BandType,
    val freq: Float,
    val gain: Float,
    val q: Float,
    val enabled: Boolean,
) {
    fun clamped() = copy(
        freq = freq.coerceIn(MIN_FREQ, MAX_FREQ),
        gain = gain.coerceIn(-GAIN_RANGE, GAIN_RANGE),
        q = q.coerceIn(MIN_Q, MAX_Q),
    )
}

/** Ein Ausgangskanal, im Protokoll `"left"` / `"right"`. */
@Serializable
enum class Channel(val index: Int, val label: String) {
    @SerialName("left") LEFT(0, "L"),
    @SerialName("right") RIGHT(1, "R");

    val other: Channel get() = if (this == LEFT) RIGHT else LEFT
}

/** Was die App gerade bearbeitet: beide Kanäle gemeinsam oder einen einzeln. */
enum class ChannelMode(val label: String, val channel: Channel?) {
    BOTH("L + R", null),
    LEFT("Links", Channel.LEFT),
    RIGHT("Rechts", Channel.RIGHT);

    /** Kanal, dessen Bänder angezeigt werden (bei L + R der linke). */
    val shown: Channel get() = channel ?: Channel.LEFT
}

@Serializable
data class EqState(
    /** `channels[0]` links, `channels[1]` rechts, gleich viele Bänder. */
    val channels: List<List<Band>>,
    val preamp: Float,
    val bypass: Boolean,
    /** Der Daemon senkt den Preamp bei Clipping; ältere Daemons kennen das nicht. */
    @SerialName("anti_clip") val antiClip: Boolean = false,
    /** Preamp bei viel Luft langsam anheben; null, wenn der Daemon das nicht kennt. */
    @SerialName("auto_raise") val autoRaise: Boolean? = null,
) {
    fun bands(channel: Channel): List<Band> = channels[channel.index]

    val linked: Boolean get() = channels.all { it == channels[0] }

    /** Ersetzt Band [index] in den Kanälen, die [mode] betrifft. */
    fun withBand(mode: ChannelMode, index: Int, band: Band): EqState = copy(
        channels = channels.mapIndexed { ch, bands ->
            if (mode.channel == null || mode.channel.index == ch) {
                bands.toMutableList().also { it[index] = band }
            } else {
                bands
            }
        },
    )
}

@Serializable
sealed class ServerEvent {
    @Serializable
    @SerialName("state")
    data class State(
        val state: EqState,
        @SerialName("suggested_preamp") val suggestedPreamp: Float,
        /** Preset, das genau diesem Zustand entspricht. */
        val preset: String? = null,
    ) : ServerEvent()

    @Serializable
    @SerialName("presets")
    data class Presets(val presets: List<String>) : ServerEvent()

    /** Alle Presets samt Inhalt, Antwort auf `export_presets`. */
    @Serializable
    @SerialName("preset_backup")
    data class PresetBackup(val presets: JsonObject) : ServerEvent()

    @Serializable
    @SerialName("meters")
    data class Meters(
        @SerialName("peak_db") val peakDb: List<Float>,
        val clips: Long,
    ) : ServerEvent()

    /** Version des Daemons und Stand seines Updates; Daemons vor 0.3.0 schicken das nicht. */
    @Serializable
    @SerialName("daemon")
    data class Daemon(
        val version: String,
        /** Ist eine PIN gesetzt? Null bei 0.3.0, das noch keine kennt. */
        val pin: Boolean? = null,
        val update: UpdatePhase,
        val error: String? = null,
    ) : ServerEvent()

    /** Statt aller anderen Events, bis dieses Gerät gekoppelt ist. */
    @Serializable
    @SerialName("pin_required")
    data class PinRequired(val salt: String, val public: String, val error: String? = null) : ServerEvent()

    @Serializable
    @SerialName("paired")
    data class Paired(val key: String, val proof: String) : ServerEvent()

    /** Interfaces mit Eingang am Rechner; ältere Daemons schicken das nicht. */
    @Serializable
    @SerialName("inputs")
    data class Inputs(val inputs: List<Input>) : ServerEvent()

    @Serializable
    @SerialName("measurement")
    data class Measurement(
        val phase: MeasurePhase,
        val channel: Channel,
        val db: List<Float> = emptyList(),
        /** Beim Einpegeln: Spitze am Mikrofon in dBFS, und wie laut es ohne Rauschen war. */
        val mic: Float? = null,
        val noise: Float? = null,
        val error: String? = null,
    ) : ServerEvent()

    @Serializable
    @SerialName("error")
    data class Error(val error: String) : ServerEvent()
}

@Serializable
data class Input(val name: String, val label: String)

@Serializable
enum class MeasurePhase {
    @SerialName("idle") IDLE,
    @SerialName("running") RUNNING,
    @SerialName("done") DONE,
    @SerialName("failed") FAILED,
}

@Serializable
enum class UpdatePhase {
    @SerialName("idle") IDLE,
    @SerialName("running") RUNNING,
    @SerialName("restarting") RESTARTING,
    @SerialName("failed") FAILED,
}

val protocolJson = Json {
    classDiscriminator = "event"
    ignoreUnknownKeys = true
}

/** Liest eine Sicherung (Name → Preset, wie `presets.json`); null, wenn es keine ist. */
fun parseBackup(text: String): JsonObject? {
    val presets = runCatching { protocolJson.parseToJsonElement(text) }.getOrNull() as? JsonObject
    return presets?.takeIf { all -> all.isNotEmpty() && all.values.all { it is JsonObject && ("channels" in it || "bands" in it) } }
}

object Requests {
    fun pair(proof: PairingProof, name: String): JsonObject = buildJsonObject {
        put("cmd", "pair")
        put("public", proof.public)
        put("proof", proof.proof)
        put("name", name)
    }

    /** Ohne [channel] setzt der Daemon das Band auf beiden Kanälen. */
    fun setBand(id: Int, band: Band, channel: Channel? = null): JsonObject = buildJsonObject {
        put("cmd", "set_band")
        put("id", id)
        if (channel != null) put("channel", protocolJson.encodeToJsonElement(Channel.serializer(), channel))
        put("type", protocolJson.encodeToJsonElement(BandType.serializer(), band.type))
        put("freq", band.freq)
        put("gain", band.gain)
        put("q", band.q)
        put("enabled", band.enabled)
    }

    fun setPreamp(gain: Float): JsonObject = buildJsonObject {
        put("cmd", "set_preamp")
        put("gain", gain)
    }

    fun bypass(on: Boolean): JsonObject = buildJsonObject {
        put("cmd", "bypass")
        put("on", on)
    }

    fun antiClip(on: Boolean): JsonObject = buildJsonObject {
        put("cmd", "anti_clip")
        put("on", on)
    }

    fun autoRaise(on: Boolean): JsonObject = buildJsonObject {
        put("cmd", "auto_raise")
        put("on", on)
    }

    fun preset(cmd: String, name: String): JsonObject = buildJsonObject {
        put("cmd", cmd)
        put("name", name)
    }

    fun importPresets(presets: JsonObject): JsonObject = buildJsonObject {
        put("cmd", "import_presets")
        put("presets", presets)
    }

    fun copyChannel(from: Channel): JsonObject = buildJsonObject {
        put("cmd", "copy_channel")
        put("from", protocolJson.encodeToJsonElement(Channel.serializer(), from))
    }

    /** [cmd]: `measure` oder `test_tone`. */
    fun measure(cmd: String, input: String, channel: Channel, level: Float): JsonObject = buildJsonObject {
        put("cmd", cmd)
        put("input", input)
        put("channel", protocolJson.encodeToJsonElement(Channel.serializer(), channel))
        put("level", level)
    }

    fun simple(cmd: String): JsonObject = buildJsonObject { put("cmd", cmd) }
}
