package com.bsd.akProd

import kotlin.math.abs

/**
 * A table cell holding a lone 0, which ML Kit does not report as text at all (설정온도 "0" of an unused heater on the
 * colored 온도 screen, drawn with a dot inside). Decided from pixels: one glyph near the middle of the cell, taller than
 * wide, ink at BOTH sides on its upper, middle and lower rows and none between them at the upper and lower rows.
 * An 8 is narrow at its waist (no ink at the sides on the middle row), 6 and 9 are open on one side, 1 is too narrow.
 * Cell border lines (a row or column inked almost end to end) are left out first.
 */
object SingleZeroGlyph {
    /**
     * A cell showing only zeros of this font in two to four glyphs (HYUNDAI mono 설정 "000" of an unused heater, which
     * ML Kit also reports as nothing): each glyph, cut out with a margin, must pass [isZero]. Glyphs are the runs of
     * inked columns of a digit's height; a speck or a 1 (too narrow) is no zero, so "100" or "010" are refused.
     */
    fun isZeros(w: Int, h: Int, source: IntArray, textDark: Boolean, why: (String) -> Unit = {}): Boolean {
        if (w < 24 || h < 12 || source.size != w * h) return false
        // Dim text behind glare (11/30 PB photo) stretched first: 2nd..98th percentile to 0..255; the shape decides.
        val order = source.sorted()
        val lo = order[order.size / 50]; val hi = order[order.size - 1 - order.size / 50]
        if (hi - lo < 25) { why("flat ${hi - lo}"); return false }
        // Which way the text goes, from the cell itself: the ink lies farther from the background (the median) than
        // the background's own shading. Yellow digits on the gray glare of the 11/30 photo average over 128.
        val median = order[order.size / 2]
        // When the cell does not tell, both ways are tried.
        val clear = abs((hi - median) - (median - lo)) > (hi - lo) / 10
        return (if (clear) listOf(median - lo > hi - median) else listOf(textDark, !textDark)).any { darkText ->
            zerosOf(w, h, source, lo, hi, darkText, why)
        }
    }

    private fun zerosOf(w: Int, h: Int, source: IntArray, lo: Int, hi: Int, darkText: Boolean, why: (String) -> Unit): Boolean {
        val gray = IntArray(w * h) { ((source[it] - lo) * 255 / (hi - lo)).coerceIn(0, 255) }
        val values = IntArray(w * h) { gray[it].let { g -> if (darkText) g else 255 - g } }
        val sorted = values.sorted()
        val background = sorted[sorted.size / 2]; val strongest = sorted[sorted.size / 50]
        if (background - strongest < 60) { why("contrast ${background - strongest}"); return false }
        // Glare shades the background across the cell: several ink levels are tried, the shape check decides.
        return listOf(.4f, .25f, .15f).any { level -> zerosAt(w, h, gray, values, strongest + (background - strongest) * level, darkText, why) }
    }

    private fun zerosAt(w: Int, h: Int, gray: IntArray, values: IntArray, threshold: Float, darkText: Boolean, why: (String) -> Unit): Boolean {
        val columnInk = IntArray(w) { x -> (0 until h).count { y -> values[y * w + x] < threshold } }
        // Columns inked over almost the whole height are cell borders, not glyphs.
        val inked = BooleanArray(w) { x -> columnInk[x] > 0 && columnInk[x] < h * .85f }
        val runs = mutableListOf<IntRange>()
        var start = -1; var gap = 0
        for (x in 0 until w) {
            if (inked[x]) { if (start < 0) start = x; gap = 0 }
            else if (start >= 0 && ++gap > 1) { runs += start..(x - gap); start = -1; gap = 0 }
        }
        if (start >= 0) runs += start..(w - 1 - gap)
        val tallest = runs.maxOfOrNull { r -> r.maxOf { columnInk[it] } } ?: 0
        // Glyphs: runs whose ink reaches a third of the tallest (a stray dot or line end is left out).
        // Glyphs touching through glare (12/10 photo: one run of two 0s) are split evenly: a glyph of this font is
        // about .8 of its height wide.
        val glyphs = runs.filter { r -> r.maxOf { columnInk[it] } >= tallest * .33f && r.last - r.first >= 2 }.flatMap { r ->
            val width = r.last - r.first + 1
            val parts = Math.round(width / (r.maxOf { columnInk[it] } * .8f)).coerceIn(1, 4)
            if (parts == 1) listOf(r) else (0 until parts).map { i ->
                (r.first + width * i / parts + 1)..(r.first + width * (i + 1) / parts - 2)
            }
        }
        why("threshold ${threshold.toInt()} runs $runs")
        if (glyphs.size !in 2..4) { why("glyphs ${glyphs.size} of runs $runs"); return false }
        val widths = glyphs.map { it.last - it.first + 1 }
        if (widths.max() > widths.min() * 1.6f) { why("widths $widths"); return false }
        return glyphs.all { g ->
            val pad = ((g.last - g.first + 1) * .6f).toInt().coerceAtLeast(4)
            val a = (g.first - pad).coerceAtLeast(0); val b = (g.last + pad).coerceAtMost(w - 1)
            // Neighbouring glyphs inside the margin are blanked to background.
            val cw = b - a + 1
            val cut = IntArray(cw * h) { i ->
                val x = a + i % cw; val y = i / cw
                if (x in g) gray[y * w + x] else if (inked[x] && glyphs.any { o -> o !== g && x in o }) (if (darkText) 255 else 0) else gray[y * w + x]
            }
            isZero(cw, h, cut, darkText) { why("glyph $g: $it") }
        }
    }

    /** [gray] is w*h luminance 0..255; [darkText] when the glyph is darker than the cell (light 설정 cells). */
    fun isZero(w: Int, h: Int, gray: IntArray, darkText: Boolean, why: (String) -> Unit = {}): Boolean {
        if (w < 12 || h < 12 || gray.size != w * h) return false
        val x0 = (w * .04f).toInt(); val x1 = w - x0
        val y0 = (h * .04f).toInt(); val y1 = h - y0
        // Ink is measured from the cell background (the median; most of a cell is background) toward the strongest
        // ink (2nd percentile from the ink side): the bevel and shading of the photo stay background.
        val values = IntArray((x1 - x0) * (y1 - y0)).also { v ->
            var i = 0
            for (y in y0 until y1) for (x in x0 until x1) v[i++] = gray[y * w + x].let { if (darkText) it else 255 - it }
        }.sorted()
        val background = values[values.size / 2]; val strongest = values[values.size / 50]
        if (background - strongest < 60) { why("contrast ${background - strongest}"); return false }
        val threshold = strongest + (background - strongest) * .4f
        fun raw(x: Int, y: Int) = gray[y * w + x].let { (if (darkText) it else 255 - it) < threshold }
        // Border lines: rows inked over most of the width, columns inked over almost all the height.
        val lineRow = BooleanArray(h) { y -> y in y0 until y1 && (x0 until x1).count { raw(it, y) } > (x1 - x0) * .6f }
        val lineCol = BooleanArray(w) { x -> x in x0 until x1 && (y0 until y1).count { raw(x, it) } > (y1 - y0) * .85f }
        fun ink(x: Int, y: Int) = !lineRow[y] && !lineCol[x] && raw(x, y)
        // Runs of inked columns; the glyph is the run nearest the middle, and no other sizeable run may sit inside
        // the middle of the cell (two digits).
        val inked = (x0 until x1).map { x -> (y0 until y1).any { ink(x, it) } }
        val runs = mutableListOf<IntRange>()
        var start = -1; var gap = 0
        inked.forEachIndexed { i, on ->
            val x = x0 + i
            if (on) { if (start < 0) start = x; gap = 0 }
            else if (start >= 0 && ++gap > 1) { runs += start..(x - gap); start = -1; gap = 0 }
        }
        if (start >= 0) runs += start..(x1 - 1 - gap)
        if (runs.isEmpty()) { why("no ink"); return false }
        // The glyph is the widest run away from the crop's sides (the crop is placed from the column spacing and need
        // not be centred on it); another run of a digit's size inside means more than one digit.
        fun height(run: IntRange) = (y0 until y1).count { y -> run.any { ink(it, y) } }
        val inside = runs.filter { it.first < w * .85f && it.last > w * .15f }
        val glyph = inside.maxByOrNull { it.last - it.first } ?: run { why("no ink inside"); return false }
        val glyphWidth = glyph.last - glyph.first + 1; val glyphHeight = height(glyph)
        if (inside.any { it != glyph && (it.last - it.first + 1) >= glyphWidth * .3f && height(it) >= glyphHeight * .4f }) {
            why("runs $runs glyph $glyph"); return false
        }
        val left = glyph.first; val right = glyph.last
        // The glyph's rows: the longest block of inked rows (a speck above or below the glyph stays out).
        val inkedRows = (y0 until y1).map { y -> (left..right).any { ink(it, y) } }
        var bestTop = -1; var bestBottom = -2; var blockTop = -1; var empty = 0
        inkedRows.forEachIndexed { i, on ->
            val y = y0 + i
            if (on) { if (blockTop < 0) blockTop = y; empty = 0
                if (y - blockTop > bestBottom - bestTop) { bestTop = blockTop; bestBottom = y } }
            else if (blockTop >= 0 && ++empty > 2) { blockTop = -1; empty = 0 }
        }
        if (bestTop < 0) { why("no rows"); return false }
        val top = bestTop; val bottom = bestBottom
        val bw = right - left + 1; val bh = bottom - top + 1
        if (bh < (y1 - y0) * .3f || bw < bh * .3f || bw > bh * .9f) { why("box ${bw}x$bh of ${w}x$h"); return false }
        val side = (bw * .3f).toInt().coerceAtLeast(1)
        fun sides(y: Int) = (left until left + side).any { ink(it, y) } && (right - side + 1..right).any { ink(it, y) }
        // Hollow: between the left and right strokes at least a fifth of the width is empty (the dot or slash inside
        // a 0 is small; a bar of a 2, 3, 5 or 7 fills the row).
        fun hollow(y: Int): Boolean {
            val first = (left..right).firstOrNull { ink(it, y) } ?: return false
            val firstEnd = (first..right).firstOrNull { !ink(it, y) } ?: return false
            val last = (right downTo left).firstOrNull { ink(it, y) } ?: return false
            val lastStart = (last downTo left).firstOrNull { !ink(it, y) } ?: return false
            return lastStart > firstEnd && (firstEnd..lastStart).count { !ink(it, y) } >= bw * .2f
        }
        val upper = top + bh / 4; val middle = top + bh / 2; val lower = top + bh * 3 / 4
        why("box ${bw}x$bh sides ${sides(upper)} ${sides(middle)} ${sides(lower)} hollow ${hollow(upper)} ${hollow(lower)}")
        return sides(upper) && sides(middle) && sides(lower) && hollow(upper) && hollow(lower)
    }
}
