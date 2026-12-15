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

    private val panel = rgb(200, 205, 215)
    private val alarm = rgb(235, 66, 69)

    /** A [w] x [h] light cell with red where [red] says so. */
    private fun cell(w: Int, h: Int, red: (Int, Int) -> Boolean) =
        IntArray(w * h) { i -> if (red(i % w, i / w)) alarm else panel }

    @Test fun wholeRedCellIsAlarm() {
        assertTrue(ColorRed.alarmCell(cell(100, 36) { x, y -> x in 5..94 && y in 4..31 }, 100, 36))
    }

    @Test fun redBlockBehindDigitsOnlyIsAlarm() {
        // 사출1 속도 "11" (2026-12-15): a 34x21 red block in a 107x42 cell, 15% of it.
        assertTrue(ColorRed.alarmCell(cell(107, 42) { x, y -> x in 34..67 && y in 7..27 }, 107, 42))
    }

    @Test fun digitsOnRedBlockBecomeBlackOnWhite() {
        // Red block x 34..67, y 7..27 with two thin dark-red 1s (R 135) at x 45..46 and 56..57.
        val darkDigit = rgb(135, 10, 12)
        val w = 107; val h = 42
        val pixels = cell(w, h) { x, y -> x in 34..67 && y in 7..27 }
        for (y in 9..25) for (x in listOf(45, 46, 56, 57)) pixels[y * w + x] = darkDigit
        val box = ColorRed.alarmBox(pixels, w, h)!!
        org.junit.Assert.assertArrayEquals(intArrayOf(34, 7, 67, 27), box)
        val gray = ColorRed.stretchedDigits(pixels, w, h, box)
        org.junit.Assert.assertEquals(0, gray[15 * w + 45])     // digit stroke
        org.junit.Assert.assertEquals(255, gray[15 * w + 40])   // red background
        org.junit.Assert.assertEquals(255, gray[15 * w + 10])   // gray panel outside the block
    }

    /** A stretched gray block of [w] x [h] (box = the whole of it) inked where [ink] says. */
    private fun block(w: Int, h: Int, ink: (Int, Int) -> Boolean) = IntArray(w * h) { i -> if (ink(i % w, i / w)) 0 else 255 }

    @Test fun bareStrokesAreOnes() {
        val w = 34; val h = 21; val box = intArrayOf(0, 0, w - 1, h - 1)
        // 사출1 속도 "11": two 3-px bars over most of the height.
        org.junit.Assert.assertEquals("11", ColorRed.ones(block(w, h) { x, y -> x in 15..17 && y in 3..17 || x in 26..28 && y in 3..17 }, w, box))
        org.junit.Assert.assertEquals("1", ColorRed.ones(block(w, h) { x, y -> x in 15..17 && y in 3..17 }, w, box))
        // The 1's small flag at its top-left does not spoil it.
        org.junit.Assert.assertEquals("11", ColorRed.ones(block(w, h) { x, y -> x in 15..17 && y in 3..17 || x in 26..28 && y in 3..17 || x in 24..25 && y in 3..4 }, w, box))
    }

    @Test fun zeroAndWideGlyphsAreNotOnes() {
        val w = 34; val h = 21; val box = intArrayOf(0, 0, w - 1, h - 1)
        // A 0: two walls joined top and bottom.
        org.junit.Assert.assertNull(ColorRed.ones(block(w, h) { x, y -> y in 3..17 && (x in 10..11 || x in 20..21) || x in 10..21 && (y in 3..4 || y in 16..17) }, w, box))
        // This font's dotted 0: two walls and a centre dot, no bars.
        org.junit.Assert.assertNull(ColorRed.ones(block(w, h) { x, y -> y in 3..17 && (x in 10..11 || x in 20..21) || x in 15..16 && y in 9..11 }, w, box))
        // A wide solid glyph (8-like blob).
        org.junit.Assert.assertNull(ColorRed.ones(block(w, h) { x, y -> x in 8..20 && y in 3..17 }, w, box))
        // Nothing inked.
        org.junit.Assert.assertNull(ColorRed.ones(block(w, h) { _, _ -> false }, w, box))
    }

    @Test fun plainCellRedTextAndRedFrameAreNotAlarm() {
        assertFalse(ColorRed.alarmCell(cell(107, 42) { _, _ -> false }, 107, 42))
        // Red frame line around the cell.
        assertFalse(ColorRed.alarmCell(cell(107, 42) { x, y -> x == 0 || x == 106 || y == 0 || y == 41 }, 107, 42))
        // Thin red strokes (red text): many pixels, little of their box.
        assertFalse(ColorRed.alarmCell(cell(107, 42) { x, y -> y in 8..33 && x in 20..86 && x % 6 == 0 }, 107, 42))
        // A small red dot.
        assertFalse(ColorRed.alarmCell(cell(107, 42) { x, y -> x in 50..54 && y in 18..22 }, 107, 42))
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
