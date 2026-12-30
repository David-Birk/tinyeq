package com.tinyeq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HostsTest {
    private val tiny = TinyHost("wohnzimmer", "192.168.1.105", 7070)
    private val laptop = TinyHost("laptop", "192.168.1.60", 7070)

    @Test
    fun addsNewHostsAndUpdatesAddressesInPlace() {
        assertEquals(listOf(tiny, laptop), listOf(tiny).merge(laptop))
        val moved = tiny.copy(host = "192.168.1.200")
        assertEquals(listOf(moved, laptop), listOf(tiny, laptop).merge(moved))
    }

    @Test
    fun foundHostReplacesManualEntryWithTheSameAddress() {
        val manual = TinyHost("192.168.1.105", "192.168.1.105", 7070)
        assertEquals(listOf(tiny, laptop), listOf(manual, laptop).merge(tiny))
        // Rechner kam unter neuer Adresse zurück, die schon von Hand eingetragen war.
        assertEquals(listOf(tiny), listOf(tiny.copy(host = "10.0.0.1"), manual).merge(tiny))
    }

    @Test
    fun keepsPairingWhenFoundAgain() {
        val paired = tiny.copy(key = "geheim")
        val moved = tiny.copy(host = "192.168.1.200")
        assertEquals(listOf(moved.copy(key = "geheim")), listOf(paired).merge(moved))
        // Die alte Adresse gehört jetzt dem Laptop: Es zählt der Schlüssel zum Namen.
        val other = laptop.copy(host = tiny.host, key = "anderer")
        assertEquals("geheim", listOf(other, paired).merge(tiny).single().key)
        assertEquals("neu", listOf(paired).merge(tiny.copy(key = "neu")).single().key)
    }

    @Test
    fun acceptsOnlyPresetBackups() {
        assertNotNull(parseBackup("""{"Abend":{"channels":[[],[]],"preamp":-3}}"""))
        assertNotNull(parseBackup("""{"Alt":{"bands":[]}}"""))
        for (bad in listOf("", "[]", "{}", "{\"a\":1}", "{\"a\":{\"b\":2}}")) assertNull(parseBackup(bad))
    }
}
