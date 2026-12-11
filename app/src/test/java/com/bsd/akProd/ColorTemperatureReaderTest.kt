package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Colored 온도 screen: 현재온도 row ABOVE the Nozzle, H4~H1, Move, Fix, Oil headers; 설정온도 and 편차 rows below. */
class ColorTemperatureReaderTest {
    private fun w(t: String, x: Float, y: Float) = Cp14TableReader.Word(t, x, y, x + .04f, y + .03f)

    /** Columns .08 apart from .22; 현재온도 at y .35, headers at .39, 설정온도 .44, 편차(+) .49, 편차(-) .54. */
    private fun screen(headers: List<String>, now: List<String>) = buildList {
        val names = listOf("Nozzle", "H4", "H3", "H2", "H1", "Move", "Fix", "Oil")
        val set = listOf("183", "0", "163", "162", "153", "0", "20", "40")
        names.forEachIndexed { i, name ->
            val x = .22f + i * .08f
            if (name in headers) add(w(name, x, .39f))
            add(w(now[i], x, .35f)); add(w(set[i], x, .44f)); add(w("10", x, .49f)); add(w("0", x, .54f))
        }
        add(w("현재온도", .08f, .35f)); add(w("설정온도", .08f, .44f))
    }

    private val all = listOf("Nozzle", "H4", "H3", "H2", "H1", "Move", "Fix", "Oil")
    private val photo = listOf("16", "15", "16", "16", "17", "---", "---", "18")

    @Test
    fun readsTheCurrentRowAboveTheHeaders() {
        assertEquals(mapOf("NH" to "16", "H4" to "15", "H3" to "16", "H2" to "16", "H1" to "17", "OIL_TEMP" to "18"),
            ColorTemperatureReader.read(screen(all, photo)))
    }

    @Test
    fun readsTheSetRowBelowTheHeaders() {
        assertEquals(mapOf("SP_NH" to "183", "SP_H4" to "0", "SP_H3" to "163", "SP_H2" to "162", "SP_H1" to "153"),
            ColorTemperatureReader.readSet(screen(all, photo)))
    }

    @Test
    fun placesAHeaderOcrMissed() {
        // H3 and Oil not read as headers: their columns come from the evenly spaced others.
        val read = ColorTemperatureReader.read(screen(listOf("Nozzle", "H4", "H2", "H1"), photo))
        assertEquals("16", read["H3"])
        assertEquals("18", read["OIL_TEMP"])
    }

    @Test
    fun ocrVariantsOfTheHeaders() {
        val read = ColorTemperatureReader.read(screen(listOf("NOZZLE", "H4", "H3", "H2", "HI", "0il"), photo)
            .map { if (it.text == "NOZZLE") it.copy(text = "Nozz1e") else it })
        assertEquals("17", read["H1"])
        assertEquals("18", read["OIL_TEMP"])
    }

    @Test
    fun noTemperatureScreenNoReading() {
        assertTrue(ColorTemperatureReader.read(listOf(w("H1", .2f, .3f), w("H2", .3f, .3f), w("100", .2f, .25f))).isEmpty())
    }

    /** HYUNDAI mono: 작동유 header, OK (경보) under it, then 현재 018, then 설정 25. */
    @Test
    fun readsTheMonoOilUnderItsHeader() {
        val header = Cp14TableReader.Word("작동유", .80f, .30f, .88f, .33f)
        val words = listOf(w("OK", .82f, .35f), w("018", .82f, .40f), w("25", .82f, .45f), w("019", .70f, .40f))
        assertEquals("018", TemperatureReader.readOil(header, words)?.text)
        assertEquals(header, TemperatureReader.oilHeader(listOf(w("가동반", .6f, .3f), header)))
        assertEquals("잔동유", TemperatureReader.oilHeader(listOf(w("잔동유", .8f, .3f)))?.text)
        assertNull(TemperatureReader.oilHeader(listOf(w("가동반", .6f, .3f))))
    }
}
