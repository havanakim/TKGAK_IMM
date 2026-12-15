package com.bsd.akProd

import kotlin.math.abs

/**
 * HYUNDAI 온도 설정 screen: heater headers NH, H4, H3, H2, H1 over 경보 상태 (OK / —), 현재 온도, 설정 온도 rows.
 * The 현재 온도 of each heater is the first number under its header (the 경보 상태 row holds no number); the five
 * readings must lie on one row. These fill the PB journal's 사출부 온도 fields (NH, H4~H1).
 */
object TemperatureReader {
    val keys = listOf("NH", "H4", "H3", "H2", "H1")
    /** Journal key of the oil temperature (유온온도): 작동유 on the HYUNDAI screen, Oil on the colored one. */
    const val OIL = "OIL_TEMP"

    /** The 작동유 header (Korean OCR) at the right of the HYUNDAI screen; the glare often eats its first letter. */
    fun oilHeader(korean: List<Cp14TableReader.Word>): Cp14TableReader.Word? =
        korean.firstOrNull { w -> w.text.replace(" ", "").let { "작동유" in it || it.endsWith("동유") } }

    /**
     * 작동유 현재 온도: the first number under its header (the 경보 상태 cell above it shows OK / —, not a number),
     * e.g. 018 over the 설정 온도 25.
     */
    fun readOil(header: Cp14TableReader.Word, words: List<Cp14TableReader.Word>): Cp14TableReader.Word? {
        val width = (header.right - header.left).coerceAtLeast(header.height * 2)
        return words.filter {
            it.text.trim().matches(Regex("[0-9OoBSIl|]{2,4}")) && abs(it.x - header.x) < width * .8f &&
                it.top > header.bottom && it.y < header.bottom + header.height * 8 &&
                Cp14TableReader.number(OcrNumericGlyphs.canonical(it.text)) != null
        }.minByOrNull { it.y }
    }

    private fun code(text: String): String? {
        val t = text.uppercase().replace(Regex("[\\s:.]"), "")
            .replace(Regex("^N[HN]$"), "NH").replace(Regex("^[HN]([1-4])$"), "H$1").replace(Regex("^H[Il|]$"), "H1")
        return t.takeIf { it in keys }
    }

    /** The heater headers found on one row (at least three of the five), left to right; empty when this is no such screen. */
    fun headers(words: List<Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> {
        val found = linkedMapOf<String, Cp14TableReader.Word>()
        words.forEach { w -> code(w.text)?.let { c -> if (c !in found) found[c] = w.copy(text = c) } }
        if (found.size < 3) return emptyMap()
        // One row, in screen order NH, H4 … H1 left to right.
        val rowY = found.values.map { it.y }.sorted()[found.size / 2]
        val row = found.filterValues { abs(it.y - rowY) < it.height * 1.2f }
        if (row.size < 3) return emptyMap()
        val ordered = keys.filter { it in row }
        if (ordered.zipWithNext().any { (a, b) -> row.getValue(a).x >= row.getValue(b).x }) return emptyMap()
        // The five heater columns are evenly spaced: a header OCR missed (H3 on PBI-IMM-02) is placed on the line
        // through the found ones (x against column index), at their height and size.
        val index = row.keys.map { keys.indexOf(it).toFloat() }
        val xs = row.values.map { it.x }
        val mi = index.average().toFloat(); val mx = xs.average().toFloat()
        val slope = index.zip(xs).sumOf { (i, x) -> ((i - mi) * (x - mx)).toDouble() } /
            index.sumOf { ((it - mi) * (it - mi)).toDouble() }
        val halfW = row.values.map { (it.right - it.left) / 2 }.average().toFloat()
        val top = row.values.map { it.top }.average().toFloat(); val bottom = row.values.map { it.bottom }.average().toFloat()
        val complete = linkedMapOf<String, Cp14TableReader.Word>()
        keys.forEachIndexed { i, key ->
            complete[key] = row[key] ?: (mx + (slope * (i - mi)).toFloat()).let { x -> Cp14TableReader.Word(key, x - halfW, top, x + halfW, bottom) }
        }
        return complete
    }

    /**
     * Where the 현재 온도 cell of each heater the row reading missed should be (normalized box), for reading it again:
     * under its header at the distance the found cells of the row have from theirs (NH 195 was not seen at all on
     * the 11/30 PB photo, so the 설정 195 under it had been the "first number" and was dropped).
     */
    fun cellBoxes(words: List<Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> {
        val headers = headers(words)
        val read = readWords(words)
        if (headers.isEmpty() || read.size < 2) return emptyMap()
        val pitch = headers.values.sortedBy { it.x }.zipWithNext { a, b -> b.x - a.x }.average().toFloat()
        val offset = read.map { (key, w) -> w.y - headers.getValue(key).y }.sorted()[read.size / 2]
        val half = read.values.map { it.height }.average().toFloat() * .9f
        fun box(key: String, h: Cp14TableReader.Word, at: Float) =
            Cp14TableReader.Word(key, h.x - pitch * .42f, h.y + at - half, h.x + pitch * .42f, h.y + at + half)
        val set = readSetWords(words)
        // 설정 온도 at the distance it was read, else half the header→현재 distance below 현재 (11/30 photo: .44, .50, .53).
        val setOffset = set.map { (key, w) -> w.y - headers.getValue(key.removePrefix(SET_POINT)).y }.sorted()
            .let { if (it.isEmpty()) offset * 1.5f else it[it.size / 2] }
        return headers.filterKeys { it !in read }.mapValues { (key, h) -> box(key, h, offset) } +
            headers.filterKeys { SET_POINT + it !in set }.map { (key, h) -> SET_POINT + key to box(SET_POINT + key, h, setOffset) }
    }

    /** Journal key prefix of a heater's 설정 온도 (the s.p row), as on the colored screen. */
    const val SET_POINT = ColorTemperatureReader.SET_POINT

    /** 설정 온도 per heater, e.g. {SP_NH=190, SP_H4=0, …}: the row just below the 현재 온도 row. */
    fun readSet(words: List<Cp14TableReader.Word>): Map<String, String> =
        readSetWords(words).mapNotNull { (key, w) -> Cp14TableReader.number(OcrNumericGlyphs.canonical(w.text))?.let { key to it } }.toMap()

    /**
     * The 설정 온도 word of each heater (keys SP_NH …): the row nearest below the 현재 온도 row that at least two
     * columns read. A missed cell stays empty (to be read again in its place); the 상한 경보 row under it never stands in.
     */
    fun readSetWords(words: List<Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> {
        val headers = headers(words)
        val current = readWords(words)
        if (headers.isEmpty() || current.size < 2) return emptyMap()
        val pitch = headers.values.sortedBy { it.x }.zipWithNext { a, b -> b.x - a.x }.average().toFloat()
        val offset = current.map { (key, w) -> w.y - headers.getValue(key).y }.sorted()[current.size / 2]
        val rowHeight = current.values.map { it.height }.average().toFloat()
        val candidates = headers.flatMap { (key, h) ->
            words.filter { it.text.trim().matches(Regex("[0-9OoBSIl|]{2,4}")) &&
                Cp14TableReader.number(OcrNumericGlyphs.canonical(it.text)) != null && abs(it.x - h.x) < pitch * .45f }
                .map { Triple(key, it, it.y - h.y - offset) }
                .filter { it.third > rowHeight * 1.2f && it.third < rowHeight * 6f }
        }
        val tolerance = rowHeight * .8f
        fun near(d: Float) = candidates.filter { abs(it.third - d) < tolerance }
        val first = candidates.map { it.third }.sorted().firstOrNull { d -> near(d).map { it.first }.distinct().size >= 2 }
            ?: return emptyMap()
        val center = near(first).map { it.third }.sorted().let { it[it.size / 2] }
        return near(center).groupBy { it.first }.map { (key, c) -> SET_POINT + key to c.minBy { abs(it.third - center) }.second }.toMap()
    }

    /** 현재 온도 per heater found, e.g. {NH=194, H4=159, …}; empty when the headers or a single value row are not found. */
    fun read(words: List<Cp14TableReader.Word>): Map<String, String> =
        readWords(words).mapNotNull { (key, w) -> Cp14TableReader.number(OcrNumericGlyphs.canonical(w.text))?.let { key to it } }.toMap()

    /** The 현재 온도 word under each heater header found (as read, with its box). */
    fun readWords(words: List<Cp14TableReader.Word>): Map<String, Cp14TableReader.Word> {
        val headers = headers(words)
        if (headers.isEmpty()) return emptyMap()
        val sorted = headers.values.sortedBy { it.x }
        val pitch = sorted.zipWithNext { a, b -> b.x - a.x }.average().toFloat()
        val numbers = words.filter { it.text.trim().matches(Regex("[0-9OoBSIl|]{2,4}")) }
        val firstBelow = headers.mapValues { (_, h) ->
            numbers.filter { abs(it.x - h.x) < pitch * .45f && it.top > h.bottom && it.y < h.y + pitch * 3f }
                .minByOrNull { it.y }
        }.filterValues { it != null }.mapValues { it.value!! }
        if (firstBelow.size < 3) return emptyMap()
        // The 현재 온도 row: all first numbers on one line (a missing header's column is simply not read).
        val rowY = firstBelow.values.map { it.y }.sorted()[firstBelow.size / 2]
        return firstBelow.filterValues { abs(it.y - rowY) < it.height * .8f && Cp14TableReader.number(OcrNumericGlyphs.canonical(it.text)) != null }
    }
}
