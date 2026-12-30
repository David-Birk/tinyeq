package com.tinyeq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dieselben Werte prüft `src/auth.rs` (matches_the_app). */
class PairingTest {
    private val expected = javaClass.getResource("/pairing.txt")!!.readText().trim().lines()
    private val salt = "01".repeat(16)

    private fun pair(pin: String) =
        PairingProof(pin, salt, expected[0], ByteArray(32) { 9 }, secret = ByteArray(64) { 3 })

    @Test
    fun calculatesLikeTheDaemon() {
        val pairing = pair("123456")
        assertEquals(expected[1], pairing.public)
        assertEquals(expected[2], pairing.proof)
        assertTrue(pairing.accepts(expected[3]))
    }

    @Test
    fun wrongPinFailsOnBothSides() {
        val pairing = pair("123457")
        assertFalse(pairing.proof == expected[2])
        assertFalse(pairing.accepts(expected[3]))
        assertFalse(pairing.accepts("kein hex"))
    }

    @Test
    fun rejectsZeroFromTheDaemon() {
        assertThrows(IllegalArgumentException::class.java) { PairingProof("123456", salt, "00", ByteArray(32)) }
    }
}
