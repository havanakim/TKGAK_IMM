package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** HYUNDAI 온도 설정: 현재 온도 under the heater headers NH, H4~H1 (layout of the PBI-IMM-02 photos). */
class TemperatureReaderTest {
    private fun w(t: String, x: Float, y: Float) = Cp14TableReader.Word(t, x, y, x + .03f, y + .02f)

    /** Header row at y .30, 경보 상태 (OK / —) at .34, 현재 온도 at .38, 설정 온도 at .42; columns .25 apart by .07. */
    private fun screen(headers: List<String>, now: List<String>, set: List<String>) = buildList {
        val xs = listOf(.25f, .32f, .39f, .46f, .53f)
        TemperatureReader.keys.forEachIndexed { i, key ->
            if (key in headers) add(w(key, xs[i], .30f))
            add(w(if (key == "H4") "—" else "OK", xs[i], .34f))
            add(w(now[i], xs[i], .38f)); add(w(set[i], xs[i], .42f))
        }
        add(w("현재", .10f, .38f)); add(w("온도", .14f, .38f))
    }

    @Test
    fun readsTheCurrentTemperatureRow() {
        val read = TemperatureReader.read(screen(TemperatureReader.keys, listOf("194", "159", "194", "190", "185"),
            listOf("195", "000", "195", "190", "185")))
        assertEquals(mapOf("NH" to "194", "H4" to "159", "H3" to "194", "H2" to "190", "H1" to "185"), read)
    }

    @Test
    fun placesAHeaderOcrMissed() {
        // H3 not read as a header (PBI-IMM-02): its column comes from the evenly spaced others.
        val read = TemperatureReader.read(screen(listOf("NH", "H4", "H2", "H1"), listOf("195", "159", "195", "190", "185"),
            listOf("195", "000", "195", "190", "185")))
        assertEquals("195", read["H3"])
    }

    @Test
    fun noTemperatureScreenNoReading() {
        // Two heater-like codes are not enough to call it the temperature screen.
        assertTrue(TemperatureReader.read(listOf(w("H1", .2f, .3f), w("H2", .3f, .3f), w("100", .2f, .35f))).isEmpty())
    }
}
