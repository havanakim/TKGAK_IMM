package com.bsd.akProd

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 개당 C/T (실측) = (C/T, or 사출 + 냉각 while it is blank, + 직교체류시간) ÷ 캐비티수. */
class JournalTotalsCtTest {
    private fun ct(vararg values: Pair<String, String>): BigDecimal? {
        val form = values.toMap()
        return JournalTotals { form[it]?.toBigDecimalOrNull() }.ct
    }

    @Test
    fun followsTheCavity() {
        assertEquals(BigDecimal("50.00"), ct("cycle" to "100", "cavity" to "2"))
        assertEquals(BigDecimal("25.00"), ct("cycle" to "100", "cavity" to "4"))
    }

    @Test
    fun blankCycleUsesInjectionPlusCooling() {
        val times = arrayOf("CT_INJECT" to "15", "CT_COOL" to "85.0")
        assertEquals(BigDecimal("50.00"), ct(*times, "cavity" to "2"))
        assertEquals(BigDecimal("52.50"), ct(*times, "ROBOT_DWELL" to "5", "cavity" to "2"))
    }

    @Test
    fun typedCycleWins() =
        assertEquals(BigDecimal("60.00"), ct("cycle" to "120", "CT_INJECT" to "15", "CT_COOL" to "85", "cavity" to "2"))

    @Test
    fun nothingWithoutBothTimesOrCavity() {
        assertNull(ct("CT_COOL" to "85", "cavity" to "2"))
        assertNull(ct("CT_INJECT" to "15", "CT_COOL" to "85"))
    }
}
