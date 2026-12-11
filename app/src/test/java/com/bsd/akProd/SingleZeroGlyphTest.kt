package com.bsd.akProd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** Lone glyphs drawn dark on a light cell (설정온도), 60 x 40 crops with the glyph in the middle. */
class SingleZeroGlyphTest {
    private val w = 60; private val h = 40

    private fun cell(ink: (Float, Float) -> Boolean) = IntArray(w * h) { i ->
        val x = (i % w - 30f) / 7f; val y = (i / w - 20f) / 12f   // glyph about 14 x 24 px, centred
        if (ink(x, y)) 30 else 220
    }

    private fun ring(x: Float, y: Float, cy: Float = 0f, ry: Float = 1f) = sqrt(x * x + ((y - cy) / ry).let { it * it }).let { it in .72f..1.0f }

    @Test
    fun slashedZeroWithItsDot() {
        assertTrue(SingleZeroGlyph.isZero(w, h, cell { x, y -> ring(x, y) || (abs(x) < .2f && abs(y) < .12f) }, darkText = true))
    }

    @Test
    fun zeroInsideCellBorders() {
        // The crop of a 설정 cell takes in its top border and the vertical lines of the cells beside it.
        val pixels = cell { x, y -> ring(x, y) || (abs(x) < .2f && abs(y) < .12f) }
        for (x in 0 until w) for (y in 2..3) pixels[y * w + x] = 30
        for (y in 0 until h) for (x in listOf(4, 5, 55, 56)) pixels[y * w + x] = 30
        assertTrue(SingleZeroGlyph.isZero(w, h, pixels, darkText = true))
    }

    @Test
    fun plainZeroLightOnDark() {
        val dark = cell { x, y -> ring(x, y) }.map { 255 - it }.toIntArray()
        assertTrue(SingleZeroGlyph.isZero(w, h, dark, darkText = false))
    }

    @Test
    fun eightIsNotZero() {
        // Two stacked loops: narrow waist, so no ink at the sides on the middle row.
        assertFalse(SingleZeroGlyph.isZero(w, h, cell { x, y -> ring(x * 1.15f, y, -.5f, .5f) || ring(x, y, .5f, .5f) }, darkText = true))
    }

    @Test
    fun oneAndBlankAreNotZero() {
        assertFalse(SingleZeroGlyph.isZero(w, h, cell { x, y -> abs(x) < .15f && abs(y) < 1f }, darkText = true))
        assertFalse(SingleZeroGlyph.isZero(w, h, cell { _, _ -> false }, darkText = true))
    }

    @Test
    fun twoDigitsAreNotOneZero() {
        assertFalse(SingleZeroGlyph.isZero(w, h, cell { x, y -> ring((x + 1.6f) * 1.4f, y) || ring((x - 1.6f) * 1.4f, y) }, darkText = true))
    }
}
