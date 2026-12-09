package com.bsd.akProd

/**
 * Within one value, glyphs of the same digit look alike and glyphs of different digits do not. OCR sometimes reads a
 * slashed 0 as 2, 3 or 6 (000.0 read as 200.0) while the cell's other 0s are read right. Such a
 * glyph is a 0 when it matches a glyph of the same cell read as 0 closely, and clearly better than any glyph read as
 * another digit; a real digit (the 2 of 020.0) looks unlike the cell's 0s and is kept.
 */
object GlyphConsistency {
    /** Similarity a glyph needs with a 0 of its own cell … */
    internal const val MIN_ZERO_MATCH = .80f
    /** … and its lead over every glyph of the cell read as another digit. */
    internal const val LEAD = .15f
    private const val GRID_W = 10
    private const val GRID_H = 16
    /** Read as these, a glyph may be a slashed 0 judged by its likeness to the cell's 0s (a real 8 resembles a slashed 0 too
     *  closely for that: 8 is left to [MiraconEightGlyph]; 9 is untested next to a real 0 and left alone). */
    private const val SUSPECT = "236"

    /** The glyph must also show the slash of a 0 ([MiraconEightGlyph.Shape.diagonal]): slashed 0s measured 0.47 and
     *  up on PBI-IMM-02, real 8s (which also resemble a slashed 0 on the grid) 0.34 at most. */
    internal const val MIN_SLASH = .45f

    /**
     * A 2/3/6 this like the cell's 0s is a 0 without the slash: a real 2 has a diagonal stroke of its own (0.55–1.0), so the
     * slash does not tell it from a 0, the likeness does. PBI-IMM-02 HT3/HT2/HT4 000.0 read as 200.0: 0.88–0.90 with
     * slash 0.34–0.53; real 2/3/6 next to 0s on the same screen (020.0, 022.0, 032.0, 042.0, 032, 036): 0.72 at most.
     */
    internal const val STRONG_ZERO_MATCH = .85f

    /**
     * A 0 keeps a wall at its upper left and at its lower right; a 2 is open at both (3 at the upper left). On small
     * photos a real 2 still resembles the cell's 0 closely (CP 계량 BP5 20 at 0.85, slash 0.45, read 00): its upper-left
     * wall was 0.40 lit. 0s read as 2: 0.93–1.00 on both walls; real 2s: upper left 0.20–0.53.
     */
    internal const val MIN_WALL = .75f

    /**
     * [text] with each 2/3/6 that is a 0 by its glyph turned into 0, or null when nothing changes or the glyphs
     * cannot be matched one-to-one with the digits. [pixels] is the value's crop: lit LCD digits on a darker screen.
     */
    /**
     * An 8 is a 0 only when it measures like the cell's own 0s on both slash and middle bar (within this): PBI-IMM-02
     * HT1 820.0 had its "8" at slash 0.32 / bar 0.17 against 0s at 0.35 / 0.14–0.16, while a real 8 next to a 0
     * shows a much stronger bar (PB 6호기 9번 IP4 038: 0.41 against the 0's 0.08).
     */
    internal const val SHAPE_MATCH = .10f

    /** Diagnostic for tests. */
    internal var trace: StringBuilder? = null

    fun correct(width: Int, height: Int, pixels: IntArray, text: String): String? {
        val raw = text.trim()
        if (!raw.matches(Regex("[0-9]+(?:\\.[0-9]+)?")) || '0' !in raw || raw.none { it in SUSPECT || it == '8' }) return null
        val positions = raw.indices.filter { raw[it] != '.' }
        val grids = glyphs(width, height, pixels, positions.size) ?: return null.also { trace?.append("no grids\n") }
        val shapes = MiraconEightGlyph.shapes(width, height, pixels, raw) ?: return null.also { trace?.append("no shapes\n") }
        val digit = positions.map { raw[it] }
        val chars = raw.toCharArray()
        for (i in grids.indices) {
            if (digit[i] !in SUSPECT && digit[i] != '8') continue
            val zeros = grids.indices.filter { it != i && digit[it] == '0' }
            val zero = zeros.maxOfOrNull { similarity(grids[i], grids[it]) } ?: continue
            val other = grids.indices.filter { it != i && digit[it] != '0' && digit[it] !in SUSPECT && digit[it] != '8' }
                .maxOfOrNull { similarity(grids[i], grids[it]) } ?: 0f
            val shape = shapes[positions[i]] ?: continue
            trace?.append("glyph $i '${digit[i]}' zero=%.2f other=%.2f diag=%.2f bar=%.2f walls=%s zeroWalls=%s\n".format(zero, other, shape.diagonal, shape.bar,
                walls(grids[i]).let { "%.2f/%.2f".format(it.first, it.second) }, zeros.joinToString { z -> walls(grids[z]).let { "%.2f/%.2f".format(it.first, it.second) } }))
            if (zero < MIN_ZERO_MATCH || zero - other < LEAD) continue
            // An 8 must match every 0 of the cell, and each of those must clearly show its slash: a single faint 0
            // (PBI 계량 S1 108.0, the 0 after the point at slash 0.11) is no reference, and a real 8 matched it.
            val isZero = if (digit[i] == '8') zeros.all { z ->
                val zs = shapes[positions[z]] ?: return@all false
                zs.diagonal >= MiraconEightGlyph.MIN_ZERO_DIAGONAL &&
                    kotlin.math.abs(shape.diagonal - zs.diagonal) <= SHAPE_MATCH && kotlin.math.abs(shape.bar - zs.bar) <= SHAPE_MATCH
            } else (shape.diagonal >= MIN_SLASH || zero >= STRONG_ZERO_MATCH) && walls(grids[i]).let { (ul, lr) -> ul >= MIN_WALL && lr >= MIN_WALL }
            if (isZero) chars[positions[i]] = '0'
        }
        return String(chars).takeIf { it != raw }
    }

    /** One [GRID_W]×[GRID_H] ink grid per digit, left to right; null unless exactly [count] digits are found. */
    private fun glyphs(width: Int, height: Int, pixels: IntArray, count: Int): List<BooleanArray>? {
        if (width < 6 || height < 8 || pixels.size != width * height || count < 2) return null
        val g = IntArray(pixels.size) { ((pixels[it] shr 16 and 255) + (pixels[it] shr 8 and 255)) / 2 }
        val hist = IntArray(256); g.forEach { hist[it]++ }
        val total = g.sumOf { it.toLong() }.toDouble()
        var n = 0; var sum = 0.0; var best = -1.0; var threshold = 127
        for (v in 0..254) {
            n += hist[v]; sum += v.toDouble() * hist[v]
            val rest = g.size - n
            if (n == 0 || rest == 0) continue
            val d = sum / n - (total - sum) / rest
            val s = n.toDouble() * rest * d * d
            if (s > best) { best = s; threshold = v }
        }
        val ink = BooleanArray(g.size) { g[it] > threshold }
        val runs = mutableListOf<IntArray>(); var from = -1
        for (x in 0..width) {
            val on = x < width && (0 until height).any { ink[it * width + x] }
            if (on && from < 0) from = x
            if (!on && from >= 0) {
                val rows = (0 until height).filter { y -> (from until x).any { ink[y * width + it] } }
                runs.add(intArrayOf(from, rows.first(), x, rows.last() + 1)); from = -1
            }
        }
        val tallest = runs.maxOfOrNull { it[3] - it[1] } ?: return null
        val tall = runs.filter { it[3] - it[1] >= tallest * .7f && it[2] - it[0] >= 2 }
        if (tall.isEmpty()) return null
        // Touching digits are cut at the fixed pitch.
        val unit = tall.sumOf { it[2] - it[0] }.toFloat() / count
        val counts = tall.map { Math.round((it[2] - it[0]) / unit).coerceAtLeast(1) }
        if (counts.sum() != count) return null
        val top = tall.minOf { it[1] }; val bottom = tall.maxOf { it[3] }
        val boxes = tall.zip(counts).flatMap { (run, k) ->
            val step = (run[2] - run[0]).toFloat() / k
            (0 until k).map { i -> intArrayOf(run[0] + Math.round(step * i), run[0] + Math.round(step * (i + 1))) }
        }
        if (boxes.any { (it[1] - it[0]) < unit * .6f || (it[1] - it[0]) > unit * 1.4f }) return null
        return boxes.map { (l, r) ->
            BooleanArray(GRID_W * GRID_H) { i ->
                val gx = i % GRID_W; val gy = i / GRID_W
                val x0 = l + gx * (r - l) / GRID_W; val x1 = maxOf(x0 + 1, l + (gx + 1) * (r - l) / GRID_W)
                val y0 = top + gy * (bottom - top) / GRID_H; val y1 = maxOf(y0 + 1, top + (gy + 1) * (bottom - top) / GRID_H)
                var lit = 0; var all = 0
                for (y in y0 until minOf(y1, height)) for (x in x0 until minOf(x1, width)) { all++; if (ink[y * width + x]) lit++ }
                all > 0 && lit * 2 >= all
            }
        }
    }

    /** Lit share of the upper-left wall (columns 0–2, rows 3–7) and of the lower-right wall (columns 7–9, rows 8–12). */
    internal fun walls(g: BooleanArray): Pair<Float, Float> {
        fun fill(cols: IntRange, rows: IntRange) = rows.sumOf { y -> cols.count { x -> g[y * GRID_W + x] } }.toFloat() / (cols.count() * rows.count())
        return fill(0..2, 3..7) to fill(7..9, 8..12)
    }

    private fun similarity(a: BooleanArray, b: BooleanArray): Float {
        var same = 0; var total = 0
        for (i in a.indices) if (a[i] || b[i]) { total++; if (a[i] == b[i]) same++ }
        return if (total == 0) 0f else same.toFloat() / total
    }
}
