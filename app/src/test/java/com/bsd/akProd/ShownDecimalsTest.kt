package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Test

/** Recognized values go into the inputs with the decimals the HMI screen prints. */
class ShownDecimalsTest {
    @Test fun colorScreen() {
        assertEquals("10.0", Cp3TableReader.shown("METER_1_POSITION", "10"))
        assertEquals("221.5", Cp3TableReader.shown("SUCKBACK_2_POSITION", "221.5"))
        assertEquals("25.0", Cp3TableReader.shown("INJECT_5_TIME", "25"))
        assertEquals("100.0", Cp3TableReader.shown(Cp3TableReader.COOL_TIME, "100"))
        assertEquals("140", Cp3TableReader.shown("METER_1_PRESSURE", "140"))
        assertEquals("29", Cp3TableReader.shown("METER_1_SPEED", "29"))
        assertEquals("18", Cp3TableReader.shown("METER_1_BACK_PRESSURE", "18"))
    }

    @Test fun monoScreen() {
        assertEquals("41.0", Cp14TableReader.shown("IF5", "41"))
        assertEquals("130.0", Cp14TableReader.shown("S0", "130"))
        assertEquals("27.0", Cp14TableReader.shown("IV5", "27"))
        assertEquals("3.7", Cp14TableReader.shown("IV2", "3.7"))
        assertEquals("35.0", Cp14TableReader.shown("HT1", "35"))
        assertEquals("10.0", Cp14TableReader.shown("S5", "10"))
        assertEquals("16.3", Cp14TableReader.shown("RV1", "16.3"))
        assertEquals("1.0", Cp14TableReader.shown(Cp14TableReader.SUCK_BACK, "1"))
        assertEquals("65.0", Cp14TableReader.shown(Cp14TableReader.COOL_TIME, "65"))
        assertEquals("76", Cp14TableReader.shown("IP5", "76"))
        assertEquals("95", Cp14TableReader.shown("HP1", "95"))
        assertEquals("21", Cp14TableReader.shown("BP1", "21"))
    }
}

class UnusedHoldTest {
    @Test fun zeroLikeReadingsOfAnUnusedHoldStage() {
        listOf("0", "8", "9", "9.0", "8.8", "0.4").forEach { org.junit.Assert.assertTrue(it, Cp3TableReader.zeroLikeHold(it)) }
        listOf("100", "25", "5", "30", "12").forEach { org.junit.Assert.assertFalse(it, Cp3TableReader.zeroLikeHold(it)) }
    }

    /** 흘림방지 위치 on the 공정일지 is the 흘림방지2 위치 (color) or "2 : 계량 이후" (mono) as read. */
    @Test
    fun suckBackPositionIsTheReadValue() {
        assertEquals("175.5", CpvcJournalActivity.suckBackPosition("175.5", ""))
        assertEquals("146.0", CpvcJournalActivity.suckBackPosition("146", ""))
        assertEquals("1.0", CpvcJournalActivity.suckBackPosition("", "1"))
        assertEquals(null, CpvcJournalActivity.suckBackPosition("", ""))
    }
}
