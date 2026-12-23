package com.bsd.akProd

import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ProductionDayTest {
    @Test
    fun dayRunsFromEightToSevenFiftyNineTheNextDay() {
        assertEquals("2026-12-23", ProductionDay.of("2026-12-24", "07:59"))
        assertEquals("2026-12-24", ProductionDay.of("2026-12-24", "08:00"))
        assertEquals("2026-12-24", ProductionDay.of("2026-12-24", "23:59"))
        assertEquals("2026-12-24", ProductionDay.of("2026-12-25", "00:00"))
        assertEquals("2026-12-24", ProductionDay.of("2026-12-25", "7:59"))
        assertEquals("2026-12-25", ProductionDay.of("2026-12-25", "08:00"))
    }

    @Test
    fun missingTimeKeepsTheDateAndMonthsRollOver() {
        assertEquals("2026-12-24", ProductionDay.of("2026-12-24", ""))
        assertEquals("", ProductionDay.of("", "07:00"))
        assertEquals("2026-12-31", ProductionDay.of("2027-01-01", "03:00"))
        assertEquals("2027-01-01", ProductionDay.next("2026-12-31"))
    }

    @Test
    fun currentProductionDayChangesAtEight() {
        val at = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        assertEquals("2026-12-23", ProductionDay.at(at.parse("2026-12-24 07:59")!!))
        assertEquals("2026-12-24", ProductionDay.at(at.parse("2026-12-24 08:00")!!))
    }
}
