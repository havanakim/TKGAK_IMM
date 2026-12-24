package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalPreviousLookupTest {
    private fun form(date: String, time: String, item: String = "엘보류 / 엘보", spec: String = "65mm", machine: String = "CPS01") =
        mapOf("date" to date, "time" to time, "item" to item, "spec" to spec, "machine" to machine)

    private val query = JournalPreviousLookup.Query("CPS01", "2026-12-24", "09:16", "엘보류 / 엘보", "65mm", "", "")

    @Test
    fun onlyTheSameMachineItemAndSpecUpToNowMatches() {
        assertTrue(JournalPreviousLookup.matches(query, form("2026-12-24", "05:23")::getValue))
        assertTrue(JournalPreviousLookup.matches(query, form("2026-12-23", "17:20")::getValue))
        assertTrue(JournalPreviousLookup.matches(query, form("2026-12-24", "9:05")::getValue))
        assertFalse(JournalPreviousLookup.matches(query, form("2026-12-24", "10:00")::getValue))
        assertFalse(JournalPreviousLookup.matches(query, form("2026-12-25", "01:00")::getValue))
        assertFalse(JournalPreviousLookup.matches(query, form("2026-12-23", "17:20", spec = "80mm")::getValue))
        assertFalse(JournalPreviousLookup.matches(query, form("2026-12-23", "17:20", machine = "CPS02")::getValue))
    }

    @Test
    fun theMostRecentSourceWins() {
        val found = JournalPreviousLookup.latest(listOf(
            JournalPreviousLookup.LOCAL to null,
            JournalPreviousLookup.SERVER to form("2026-12-24", "05:23"),
            JournalPreviousLookup.AKEP to form("2026-12-17", "11:00")
        )) { JournalPreviousLookup.timestamp(it.getValue("date"), it.getValue("time")) }!!
        assertEquals(JournalPreviousLookup.SERVER, found.first)
        assertEquals("05:23", found.second["time"])
        assertNull(JournalPreviousLookup.latest<String>(listOf(JournalPreviousLookup.SERVER to null)) { it })
    }

    @Test
    fun halfTypedTimesFallBack() {
        assertEquals("09:05", JournalPreviousLookup.clockOr("9:05", "23:59"))
        assertEquals("23:59", JournalPreviousLookup.clockOr("09:", "23:59"))
        assertEquals("00:00", JournalPreviousLookup.clockOr("", "00:00"))
    }
}
