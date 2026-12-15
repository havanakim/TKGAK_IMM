package com.bsd.akProd

import kotlin.math.abs

/**
 * Colored HMI 온도 screen: one table whose column headers are Nozzle, H4, H3, H2, H1, Move, Fix, Oil (white on green).
 * The 현재온도 row sits ABOVE the headers (yellow numbers on black); 설정온도 and 편차 rows follow below.
 * Reads the 현재온도 of the heaters (journal 사출부 온도 NH, H4~H1) and of Oil (journal 유온온도).
 */
object ColorTemperatureReader {
    /** Journal keys read, in screen order. */
    val keys = TemperatureReader.keys + TemperatureReader.OIL

    /** Column position of each header in the table: Move and Fix (not read) sit between H1 and Oil. */
    private val column = mapOf("NH" to 0, "H4" to 1, "H3" to 2, "H2" to 3, "H1" to 4, TemperatureReader.OIL to 7)

    private fun code(text: String): String? {
        val t = text.uppercase().replace(Regex("[\\s:.]"), "")
        return when {
            Regex("^N[O0]Z.*").matches(t) || t == "NOZZLE" -> "NH"
            Regex("^H[1-4]$").matches(t) -> t
            Regex("^H[IL|]$").matches(t) -> "H1"
            Regex("^[O0][I1L|][L1I|]$").matches(t) -> TemperatureReader.OIL
            else -> null
        }
    }

    /** The column headers found on one row (at least three), with any missing one placed from the others' spacing. */
    fun headers(words: List<Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> {
        val found = linkedMapOf<String, Cp14TableReader.Word>()
        words.forEach { w -> code(w.text)?.let { c -> if (c !in found) found[c] = w.copy(text = c) } }
        if (found.size < 3) return emptyMap()
        val rowY = found.values.map { it.y }.sorted()[found.size / 2]
        val row = found.filterValues { abs(it.y - rowY) < it.height * 1.2f }
        if (row.size < 3) return emptyMap()
        val ordered = keys.filter { it in row }
        if (ordered.zipWithNext().any { (a, b) -> row.getValue(a).x >= row.getValue(b).x }) return emptyMap()
        // Columns are evenly spaced: x against column index through the headers found places the ones OCR missed.
        val index = row.keys.map { column.getValue(it).toFloat() }
        val xs = row.values.map { it.x }
        val mi = index.average().toFloat(); val mx = xs.average().toFloat()
        val spread = index.sumOf { ((it - mi) * (it - mi)).toDouble() }
        if (spread == 0.0) return emptyMap()
        val slope = (index.zip(xs).sumOf { (i, x) -> ((i - mi) * (x - mx)).toDouble() } / spread).toFloat()
        if (slope <= 0f) return emptyMap()
        val halfW = row.values.map { (it.right - it.left) / 2 }.average().toFloat()
        val top = row.values.map { it.top }.average().toFloat(); val bottom = row.values.map { it.bottom }.average().toFloat()
        return keys.associateWith { key ->
            row[key] ?: (mx + slope * (column.getValue(key) - mi)).let { x -> Cp14TableReader.Word(key, x - halfW, top, x + halfW, bottom) }
        }
    }

    /**
     * A cell's text with the letters OCR gives for this font's digits made digits: T, I, l and | are 1 ("T68" is 168
     * on the 12/15 tablet photo), then [OcrNumericGlyphs.canonical] (O → 0, B → 8).
     */
    fun digits(text: String): String = OcrNumericGlyphs.canonical(text.trim().replace(Regex("[TIl|]"), "1"))

    /** The number a cell's text shows, or null. */
    fun value(text: String): String? = Cp14TableReader.number(digits(text))

    /** 현재온도 per column found, e.g. {NH=16, H4=15, …, OIL_TEMP=18}. */
    fun read(words: List<Cp14TableReader.Word>): Map<String, String> =
        readWords(words).mapNotNull { (key, w) -> value(w.text)?.let { key to it } }.toMap()

    /** Key prefix of a 설정온도 (journal s.p row), e.g. SP_NH. */
    const val SET_POINT = "SP_"

    /** 설정온도 per heater found, keyed SP_NH, SP_H4 … (the journal's s.p row). */
    fun readSet(words: List<Cp14TableReader.Word>): Map<String, String> =
        readSetWords(words).mapNotNull { (key, w) -> value(w.text)?.let { key to it } }.toMap()

    /** The 현재온도 word above each header (the nearest number over its column), all on one row. */
    fun readWords(words: List<Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> = nearestRow(words, above = true, headers(words))

    /** The 설정온도 word under each heater header (the first table row below the headers), keyed SP_NH … SP_H1. */
    fun readSetWords(words: List<Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> =
        nearestRow(words, above = false, headers(words).filterKeys { it in TemperatureReader.keys })
            .mapKeys { (key, _) -> SET_POINT + key }

    /** Where each value cell should be (normalized box), for re-reading a cell the full-photo OCR missed. */
    fun cellBoxes(words: List<Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> {
        val headers = headers(words)
        if (headers.isEmpty()) return emptyMap()
        val heaters = TemperatureReader.keys.mapNotNull { headers[it] }
        val pitch = heaters.zipWithNext { a, b -> b.x - a.x }.average().toFloat()
        val rowHeight = headers.values.map { it.height }.average().toFloat()
        // Each row's distance from the headers as read where possible (measured per column, so a tilted photo keeps its
        // slope); otherwise at the spacing of the photos (현재 ~2.2 rows above, 설정 ~1.9 below).
        fun offset(read: Map<String, Cp14TableReader.Word>, keyOf: (String) -> String, fallback: Float) =
            read.map { (key, w) -> w.y - headers.getValue(keyOf(key)).y }.sorted().let { if (it.isEmpty()) fallback else it[it.size / 2] }
        val currentOffset = offset(readWords(words), { it }, -rowHeight * 2.2f)
        val setOffset = offset(readSetWords(words), { it.removePrefix(SET_POINT) }, rowHeight * 1.9f)
        fun box(key: String, x: Float, y: Float) = Cp14TableReader.Word(key, x - pitch * .42f, y - rowHeight * .9f, x + pitch * .42f, y + rowHeight * .9f)
        return headers.map { (key, h) -> key to box(key, h.x, h.y + currentOffset) }.toMap() +
            TemperatureReader.keys.mapNotNull { key -> headers[key]?.let { SET_POINT + key to box(SET_POINT + key, it.x, it.y + setOffset) } }
    }

    private fun nearestRow(words: List<Cp14TableReader.Word>, above: Boolean,
                           headers: Map<String, Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> {
        if (headers.isEmpty()) return emptyMap()
        val heaters = TemperatureReader.keys.mapNotNull { headers[it] }
        val pitch = heaters.zipWithNext { a, b -> b.x - a.x }.average().toFloat()
        val rowHeight = headers.values.map { it.height }.average().toFloat()
        val numbers = words.filter { it.text.trim().matches(Regex("[0-9OoBSIlT|]{1,4}")) && value(it.text) != null }
        // Every number of each column within four rows of its header on that side, with its distance from that header
        // (per column, so a tilted photo does not split a row: Oil 24 sat higher than the heaters on the 12/15 photo).
        val candidates = headers.flatMap { (key, h) ->
            numbers.filter { abs(it.x - h.x) < pitch * .45f &&
                if (above) it.bottom <= h.top + rowHeight * .3f && it.y > h.y - rowHeight * 4f
                else it.top >= h.bottom - rowHeight * .3f && it.y < h.y + rowHeight * 4f
            }.map { Triple(key, it, abs(it.y - h.y)) }
        }
        // The row nearest the headers that at least two columns read. A column whose cell there was missed (a red
        // 202, a "T68") stays empty to be read again in its place; the 편차 row under it never stands in for it.
        val tolerance = rowHeight * .8f
        fun columnsNear(d: Float) = candidates.filter { abs(it.third - d) < tolerance }
        val first = candidates.map { it.third }.sorted().firstOrNull { d -> columnsNear(d).map { it.first }.distinct().size >= 2 }
            ?: return emptyMap()
        val center = columnsNear(first).map { it.third }.sorted().let { it[it.size / 2] }
        return columnsNear(center).groupBy { it.first }.mapValues { (_, c) -> c.minBy { abs(it.third - center) }.second }
    }
}
