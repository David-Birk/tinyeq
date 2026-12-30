package com.tinyeq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test
    fun comparesVersionsNumerically() {
        assertTrue(isNewer("0.10.0", "0.9.9"))
        assertFalse(isNewer("0.3.0", "0.3.0"))
        assertFalse(isNewer("0.2.9", "0.3.0"))
        assertFalse(isNewer("kaputt", "0.3.0"))
    }

    @Test
    fun readsDaemonEvent() {
        val json = """{"event":"daemon","version":"0.3.0","update":"failed","error":"x"}"""
        val event = protocolJson.decodeFromString(ServerEvent.serializer(), json)
        assertEquals(ServerEvent.Daemon("0.3.0", null, UpdatePhase.FAILED, "x"), event)
    }
}
