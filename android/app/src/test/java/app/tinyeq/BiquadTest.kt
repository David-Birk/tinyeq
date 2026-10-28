package app.tinyeq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BiquadTest {

    @Test
    fun peakHitsGainAtCenter() {
        val c = Coeffs.design(BandType.PEAK, 1000.0, 6.0, 1.0)
        assertEquals(6.0, c.magnitudeDb(1000.0), 1e-6)
        assertEquals(0.0, c.magnitudeDb(20.0), 0.1)
    }

    @Test
    fun lowpassIsMinus3dBAtCutoff() {
        val c = Coeffs.design(BandType.LOW_PASS, 1000.0, 0.0, 0.70710678)
        assertEquals(-3.0103, c.magnitudeDb(1000.0), 0.01)
    }

    @Test
    fun notchRemovesCenter() {
        assertTrue(Coeffs.design(BandType.NOTCH, 1000.0, 0.0, 5.0).magnitudeDb(1000.0) < -60)
    }

    @Test
    fun suggestedPreampCompensatesBoost() {
        val flat = List(10) { Band(BandType.PEAK, 100f * (it + 1), 0f, 1f, true) }
        assertEquals(0f, suggestedPreamp(flat), 1e-6f)
        val boosted = flat.toMutableList().also { it[3] = it[3].copy(gain = 6f) }
        assertEquals(-6f, suggestedPreamp(boosted), 0.05f)
    }

    @Test
    fun parsesDaemonEvents() {
        val state = protocolJson.decodeFromString(
            ServerEvent.serializer(),
            """{"event":"state","state":{"bands":[{"type":"low_shelf","freq":80.0,"gain":3.0,"q":0.7,"enabled":true}],"preamp":-3.0,"bypass":false},"suggested_preamp":-3.0}""",
        )
        assertTrue(state is ServerEvent.State)
        assertEquals(BandType.LOW_SHELF, (state as ServerEvent.State).state.bands[0].type)

        val meters = protocolJson.decodeFromString(
            ServerEvent.serializer(),
            """{"event":"meters","peak_db":[-6.0,-7.5],"clips":2}""",
        )
        assertEquals(ServerEvent.Meters(listOf(-6f, -7.5f), 2), meters)
    }

    @Test
    fun setBandUsesDaemonFieldNames() {
        val json = Requests.setBand(2, Band(BandType.HIGH_SHELF, 8000f, -2f, 0.7f, true)).toString()
        assertTrue(json, json.contains(""""cmd":"set_band""""))
        assertTrue(json, json.contains(""""type":"high_shelf""""))
    }
}
