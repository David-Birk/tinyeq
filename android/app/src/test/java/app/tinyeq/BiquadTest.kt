package app.tinyeq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            """{"event":"state","state":{"channels":[[{"type":"low_shelf","freq":80.0,"gain":3.0,"q":0.7,"enabled":true}],[{"type":"peak","freq":145.0,"gain":-4.3,"q":6.0,"enabled":true}]],"preamp":-3.0,"bypass":false},"suggested_preamp":-3.0}""",
        )
        assertTrue(state is ServerEvent.State)
        val s = (state as ServerEvent.State).state
        assertEquals(BandType.LOW_SHELF, s.bands(Channel.LEFT)[0].type)
        assertEquals(145f, s.bands(Channel.RIGHT)[0].freq)
        assertFalse(s.linked)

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
        assertFalse(json, json.contains("channel"))

        val right = Requests.setBand(2, Band(BandType.PEAK, 145f, -4.3f, 6f, true), Channel.RIGHT).toString()
        assertTrue(right, right.contains(""""channel":"right""""))
    }

    @Test
    fun withBandOnlyTouchesSelectedChannels() {
        val flat = List(10) { Band(BandType.PEAK, 100f * (it + 1), 0f, 1f, true) }
        val state = EqState(listOf(flat, flat), 0f, false)
        val cut = Band(BandType.PEAK, 128f, -4.7f, 6f, true)

        val left = state.withBand(ChannelMode.LEFT, 2, cut)
        assertEquals(cut, left.bands(Channel.LEFT)[2])
        assertEquals(flat[2], left.bands(Channel.RIGHT)[2])
        assertFalse(left.linked)

        val both = left.withBand(ChannelMode.BOTH, 2, cut)
        assertTrue(both.linked)
    }

    @Test
    fun autoGainUsesLouderChannel() {
        val flat = List(10) { Band(BandType.PEAK, 100f * (it + 1), 0f, 1f, true) }
        val boosted = flat.toMutableList().also { it[3] = it[3].copy(gain = 6f) }
        assertEquals(-6f, EqState(listOf(flat, boosted), 0f, false).suggestedPreamp(), 0.05f)
    }
}
