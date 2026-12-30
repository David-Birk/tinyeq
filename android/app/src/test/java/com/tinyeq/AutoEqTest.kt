package com.tinyeq

import java.io.File
import kotlin.math.abs
import kotlin.math.log2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqTest {
    private val freqs = measureFreqs(240)
    private val flat = List(14) { Band(BandType.PEAK, 32f * (it + 1), 5f, 2f, false) }

    /** Ein Raum aus bekannten Überhöhungen und Löchern um -40 dB. */
    private fun room(vararg peaks: Triple<Double, Double, Double>): List<Double> {
        val coeffs = peaks.map { (f, g, q) -> Coeffs.design(BandType.PEAK, f, g, q) }
        return freqs.map { -40 - 0.8 * log2(it / 1000) + coeffs.responseDb(it) }
    }

    private fun after(measured: List<Double>, bands: List<Band>): List<Double> {
        val coeffs = bands.activeCoeffs()
        return measured.mapIndexed { i, db -> db + coeffs.responseDb(freqs[i]) }
    }

    @Test
    fun removesRoomModes() {
        val measured = room(Triple(45.0, 10.0, 5.0), Triple(120.0, 7.0, 3.0), Triple(3000.0, 4.0, 1.0))
        val bands = suggestBands(measured, flat, 20_000.0)
        assertEquals(14, bands.size)
        val target = targetCurve(measured)
        after(measured, bands).forEachIndexed { i, db -> assertTrue("${freqs[i]} Hz: ${db - target[i]}", abs(db - target[i]) < 2) }
    }

    @Test
    fun bassOnlyLeavesTheRestAlone() {
        val measured = room(Triple(45.0, 10.0, 5.0), Triple(3000.0, 6.0, 1.0))
        val coeffs = suggestBands(measured, flat, 300.0).activeCoeffs()
        for (f in listOf(1000.0, 3000.0, 10_000.0)) assertTrue(abs(coeffs.responseDb(f)) < 0.5)
        assertTrue(coeffs.responseDb(45.0) < -7)
    }

    @Test
    fun neverPushesCancellationsOrMissingBass() {
        // Tiefes schmales Loch und ein Lautsprecher, der unter 60 Hz steil abfällt.
        val measured = room(Triple(90.0, -20.0, 8.0)).mapIndexed { i, db -> if (freqs[i] < 60) db - 24 * log2(60 / freqs[i]) else db }
        val coeffs = suggestBands(measured, flat, 300.0).activeCoeffs()
        for (f in freqs) assertTrue("$f Hz: ${coeffs.responseDb(f)}", coeffs.responseDb(f) < 4.5)
        assertTrue(coeffs.responseDb(25.0) < 1.5)
    }

    @Test
    fun readsCalibrationFiles() {
        val ecm = Calibration.parse(File("src/main/res/raw/ecm8000.txt").readText())!!
        assertEquals(-0.07, ecm.db(20.0), 0.001)
        assertEquals(-4.92, ecm.db(21_999.0), 0.001)
        val umik = Calibration.parse("\"Sens Factor =-1.378dB, SERNO: 7001234\"\n10.0\t-6.0\n20.0\t-3.0\n100\t0\n1000\t0\n20000\t2\n")!!
        assertEquals(-3.0, umik.db(20.0), 0.001)
        assertEquals(2.0, umik.db(30_000.0), 0.001)
        assertNotNull(Calibration.parse("20;1,5\n50;1\n100;0\n1000;0\n20000;-2,5"))
        assertEquals(1.5, Calibration.parse("20,1.5,30\n50,1,0\n100,0,0\n1000,0,0\n20000,-2,0")!!.db(20.0), 0.001)
        for (bad in listOf("", "Hallo 1 2 3", "1 2\n3 4", "{\"a\": 1}")) assertNull(Calibration.parse(bad))
        // Die Kalibrierung wird abgezogen, nicht addiert.
        assertEquals(-2.0, List(240) { 0f }.corrected(umik).last(), 0.001)
    }

    @Test
    fun readsMeasurementEvents() {
        fun read(json: String) = protocolJson.decodeFromString(ServerEvent.serializer(), json)
        assertEquals(
            ServerEvent.Measurement(MeasurePhase.DONE, Channel.RIGHT, listOf(-3f)),
            read("""{"event":"measurement","phase":"done","channel":"right","db":[-3.0]}"""),
        )
        assertEquals(
            ServerEvent.Inputs(listOf(Input("alsa_input.usb-x", "Scarlett"))),
            read("""{"event":"inputs","inputs":[{"name":"alsa_input.usb-x","label":"Scarlett"}]}"""),
        )
    }

    @Test
    fun averagesSweepsPerSide() {
        val sweeps = listOf(
            Sweep(Channel.LEFT, listOf(-40f, -30f)),
            Sweep(Channel.RIGHT, listOf(-20f, -20f)),
            Sweep(Channel.LEFT, listOf(-50f, -34f)),
        )
        assertEquals(mapOf(Channel.LEFT to listOf(-45f, -32f), Channel.RIGHT to listOf(-20f, -20f)), MeasureState(sweeps = sweeps).results)
    }

    @Test
    fun judgesTheMicrophoneLevel() {
        assertEquals(MicLevel.LOUD, micLevel(-10f, -70f))
        assertEquals(MicLevel.QUIET, micLevel(-60f, -90f))
        assertEquals(MicLevel.NOISY, micLevel(-45f, -52f))
        assertEquals(MicLevel.GOOD, micLevel(-30f, -60f))
    }
}
