package app.tinyeq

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

@Serializable
data class EqState(
    val bands: List<Band>,
    val preamp: Float,
    val bypass: Boolean,
)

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

    @Serializable
    @SerialName("meters")
    data class Meters(
        @SerialName("peak_db") val peakDb: List<Float>,
        val clips: Long,
    ) : ServerEvent()

    @Serializable
    @SerialName("error")
    data class Error(val error: String) : ServerEvent()
}

val protocolJson = Json {
    classDiscriminator = "event"
    ignoreUnknownKeys = true
}

object Requests {
    fun setBand(id: Int, band: Band): JsonObject = buildJsonObject {
        put("cmd", "set_band")
        put("id", id)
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

    fun preset(cmd: String, name: String): JsonObject = buildJsonObject {
        put("cmd", cmd)
        put("name", name)
    }

    fun simple(cmd: String): JsonObject = buildJsonObject { put("cmd", cmd) }
}
