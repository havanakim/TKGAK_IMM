package com.bsd.akProd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorRedTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun alarmRedIsRedButDigitsAndPanelAreNot() {
        assertTrue(ColorRed.isRed(rgb(230, 40, 40)))   // alarm cell
        assertTrue(ColorRed.isRed(rgb(190, 70, 80)))   // photographed tint
        assertFalse(ColorRed.isRed(rgb(40, 30, 30)))   // dark digit
        assertFalse(ColorRed.isRed(rgb(200, 205, 215))) // light cell
        assertFalse(ColorRed.isRed(rgb(230, 200, 60))) // yellow
        assertFalse(ColorRed.isRed(rgb(90, 40, 40)))   // dark brownish digit edge
    }
}

class SplitZeroTest {
    @org.junit.Test fun sixAgainstEightIsZero() {
        org.junit.Assert.assertEquals("70.0", SplitZero.of(listOf("70.6", "70.8")))
        org.junit.Assert.assertEquals("100", SplitZero.of(listOf("160", "190", "100")))
        org.junit.Assert.assertNull(SplitZero.of(listOf("18", "19")))
        org.junit.Assert.assertNull(SplitZero.of(listOf("70.6", "71.8")))
        org.junit.Assert.assertNull(SplitZero.of(listOf("70.6")))
        org.junit.Assert.assertNull(SplitZero.of(listOf("16", "160")))
    }
}
