package com.bsd.akProd

import kotlin.math.abs

/** Each printed header owns the number directly beneath it; never assign by a guessed column index. */
object Cp14TableReader {
    const val NAME = "CP14호기"
    const val MACHINE = "CP14"
    const val INJECTION = "INJECTION_HOLDING"
    const val METERING = "METERING_BACK_PRESSURE"
    const val LEGACY = "LEGACY_COMBINED"
    /** HYUNDAI MIRACON-I 계량·배압 screen: BP1~3, R1~3 + SB.SPEED, S6 ==> S5 ==> S0 ==> SB. */
    const val MIRACON = "METERING_MIRACON"
    /** PB 사출기 HMI: 사출(IF5~IF1, IF0 · IP · IV)·보압(HP1 · HT1) screen and the 계량(S · RV · BP) screen. */
    const val PB_INJECTION = "PB_INJECTION_HOLDING"
    const val PB_METERING = "PB_METERING_BACK_PRESSURE"
    val pbPages = setOf(PB_INJECTION, PB_METERING)
    /**
     * HYUNDAI MIRACON-I 사출 및 보압 screen (PB 6호기): IP4~IP1, IV4~IV1, S4 <== S3 <== S2 <== S1 <== S0,
     * HP3~HP1 and IHT, HT2, HT1. Stored with the 사출/보압 keys of the same meaning: S4~S1 as IF4~IF1 (사출 위치),
     * IHT (under HP3) as HT3.
     */
    const val MIRACON_INJECTION = "INJECTION_MIRACON"
    /** Screens printed in the MIRACON-I LCD font, whose slashed 0 OCR misreads as 8. */
    val miraconPages = setOf(MIRACON, MIRACON_INJECTION)
    private val miraconInjectionPrinted = mapOf(
        "IF4" to "S4", "IF3" to "S3", "IF2" to "S2", "IF1" to "S1", "HT3" to "IHT"
    )
    /** 계량·배압 및 흘림방지 (S5~S1 screen): "흘림 방지 설정 2 : 계량 이후 : YES: 001.0 mm" — the journal's 흘림방지 위치. */
    const val SUCK_BACK = "SB2"
    /** 계량·배압 및 흘림방지: "냉각 시간 065.0 021.5 sec" — the left (set) value, the journal's 공정조건 냉각. */
    const val COOL_TIME = "CT_COOL"
    /**
     * Values are filled in with the decimals the HYUNDAI screen prints: 위치 (IF·S0·S), 속도 (IV·RV), 보압 시간 (HT),
     * 흘림방지 위치 (SB2) and 냉각 시간 with one (041.0 → 41.0, 03.7 → 3.7, 065.0 → 65.0); 압력·보압·배압 as integers.
     */
    private val oneDecimalPrefixes = setOf("IF", "S0", "S", "IV", "RV", "HT", "SB", "CT")
    fun shown(key: String, value: String) = if (key == COOL_TIME || key == SUCK_BACK || prefix(key) in oneDecimalPrefixes)
        value.toBigDecimalOrNull()?.setScale(1, java.math.RoundingMode.HALF_UP)?.toPlainString() ?: value else value
    val stages = listOf("IF", "S0", "IP", "IV", "HP", "HT", "S", "RV", "BP", "SB", "CT")
    val miraconStages = listOf("MBP", "MR", "MS")
    val blankAllowed = emptySet<String>()
    val groups = linkedMapOf(
        "IF" to "사출 위치 설정 (mm)", "S0" to "사출 시작 위치 설정 (mm)",
        "IP" to "사출 압력 (kg/cm²)", "IV" to "사출 속도 (%)", "HP" to "보압 압력 (kg/cm²)",
        "HT" to "보압 시간 (sec)", "S" to "계량 위치 (mm)", "RV" to "계량 속도 (%)", "BP" to "배압 (kg/cm²)",
        "SB" to "흘림방지 위치 (mm)",
        "CT" to "냉각 시간 (sec)",
        "MBP" to "배압 (kg/cm²)", "MR" to "계량 속도 (%)", "MS" to "계량 위치 (mm)"
    )
    /** MIRACON keys carry an M prefix so they never mix with the S5~S1 screen; text is as printed. */
    private val miraconKeys = linkedMapOf(
        "MBP1" to "BP1", "MBP2" to "BP2", "MBP3" to "BP3",
        "MR1" to "R1", "MR2" to "R2", "MR3" to "R3", "MRS" to "SB.SPEED",
        "MS6" to "S6", "MS5" to "S5", "MS0" to "S0", "MSB" to "SB"
    )
    fun printedName(key: String) = miraconKeys[key] ?: key
    val labels = linkedMapOf<String, String>().apply {
        groups.forEach { (prefix, title) ->
            if (prefix == "S0") put("S0", "S0 · $title")
            else if (prefix == "SB") put(SUCK_BACK, "계량 이후 · $title")
            else if (prefix == "CT") put(COOL_TIME, "설정 · $title")
            else if (prefix in miraconStages) miraconKeys.filterKeys { prefix(it) == prefix }
                .forEach { (key, printed) -> put(key, "$printed · $title") }
            else for (stage in 5 downTo 1) put("$prefix$stage", "$prefix$stage · $title")
        }
    }

    /** PB 사출/보압: the position row ends with IF0 (IF5 <= … <= IF1 <= IF0); 보압 is one stage (HP1, HT1). */
    private val pbInjectionLabels = linkedMapOf<String, String>().apply {
        for (stage in 5 downTo 0) put("IF$stage", "IF$stage · ${groups.getValue("IF")}")
        for (prefix in listOf("IP", "IV")) for (stage in 5 downTo 1) put("$prefix$stage", "$prefix$stage · ${groups.getValue(prefix)}")
        put("HP1", "HP1 · ${groups.getValue("HP")}"); put("HT1", "HT1 · ${groups.getValue("HT")}")
    }

    /** MIRACON-I 사출 및 보압, labelled as printed (S4 for IF4, IHT for HT3). */
    private val miraconInjectionLabels = linkedMapOf<String, String>().apply {
        fun add(key: String) = put(key, (miraconInjectionPrinted[key] ?: key) + " · " + groups.getValue(prefix(key)))
        for (prefix in listOf("IP", "IV")) for (stage in 4 downTo 1) add("$prefix$stage")
        for (stage in 4 downTo 1) add("IF$stage"); add("S0")
        for (prefix in listOf("HP", "HT")) for (stage in 3 downTo 1) add("$prefix$stage")
    }

    fun prefix(key: String) = if (key == "S0") "S0" else if (key == COOL_TIME) "CT" else key.dropLast(1)
    private fun rowFamily(key: String) = if (prefix(key) in setOf("IF", "S0")) "IF" else prefix(key)

    /** A slanted row must use the next header in its own column, not the leftmost next-row header. */
    fun nextRowTop(anchor: Word, headers: Collection<Word>): Float? {
        val start = anchor.bottom + anchor.height * .03f
        val later =
            headers.filter { it.top > start && rowFamily(it.text) != rowFamily(anchor.text) }
        val radius = maxOf(anchor.height * 4.5f, (anchor.right - anchor.left) * 1.5f)
        return later.filter { abs(it.x - anchor.x) < radius }.minOfOrNull { it.top }
            ?: later.minOfOrNull { it.top }
    }

    fun stageName(prefix: String) = groups.getValue(prefix)
    fun prefixes(page: String): Set<String> = when (page) {
        INJECTION -> setOf("IF", "S0", "IP", "IV", "HP", "HT")
        METERING -> setOf("S", "RV", "BP", "SB", "CT")
        MIRACON -> miraconStages.toSet()
        PB_INJECTION -> setOf("IF", "IP", "IV", "HP", "HT")
        PB_METERING -> setOf("S", "RV", "BP")
        MIRACON_INJECTION -> setOf("IP", "IV", "IF", "S0", "HP", "HT")
        LEGACY -> stages.toSet()
        else -> error("화면 구분을 선택하세요.")
    }

    fun pageTitle(page: String) = when (page) {
        INJECTION -> "사출 및 보압"
        METERING -> "계량·배압·흘림방지"
        MIRACON -> "MIRACON-I 계량·배압"
        PB_INJECTION -> "PB 사출·보압"
        PB_METERING -> "PB 계량·배압"
        MIRACON_INJECTION -> "MIRACON-I 사출·보압"
        else -> "기존 통합자료"
    }

    fun labelsFor(page: String): Map<String, String> = when (page) {
        PB_INJECTION -> pbInjectionLabels
        MIRACON_INJECTION -> miraconInjectionLabels
        else -> labels.filterKeys { prefix(it) in prefixes(page) }
    }
    fun validatePage(values: Map<String, String>, page: String) {
        val scoped = labelsFor(page)
        require(values.keys.all { it in scoped }) { "다른 화면의 항목이 포함되어 있습니다." }
        CaptureFieldValues.nullableValues(scoped.keys, values, number = ::number)
    }

    data class Word(
        val text: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val x get() = (left + right) / 2;
        val y get() = (top + bottom) / 2;
        val height get() = bottom - top
    }

    data class Cell(val value: String, val words: List<Word>)
    data class Result(
        val cells: Map<String, Cell>,
        val visibleStages: Set<String>,
        val headers: List<Word>,
        /** MIRACON-only headers (R1~R3, SB.SPEED, S6) seen while reading another screen. */
        val miraconHeaders: Int = 0
    )

    // Compiled once: table reading runs these on every word of every OCR pass, and compiling a Regex per call
    // cost a slow tablet a second or more per photo.
    private val compactChars = Regex("[\\s<>=→←:：()]")
    private val header1P = Regex("^1P"); private val header1V = Regex("^1V"); private val headerIF = Regex("^[1L|]F")
    private val headerRV = Regex("^[RB][UVW]"); private val headerIV = Regex("^[I1L|][UW](?=[1-5SIZ]${'$'})")
    private val headerS = Regex("^[8${'$'}](?=[1-5SI]${'$'})"); private val headerIF0 = Regex("IF[0OØ]")
    private val headerIHT = Regex("[I1L|]HT"); private val headerMiracon = Regex("M(BP[1-3]|R[1-3S]|S[650B])")
    private val headerSpeed = Regex("(SB\\.?|S8\\.?)?SPEED"); private val headerR = Regex("R([1-3])")
    private val headerCode = Regex("^(IF|IP|IV|HP|HT|RV|BP|S)([1-5SIZ])$")
    private val whitespace = Regex("\\s"); private val plainNumber = Regex("[0-9]{1,9}(?:\\.[0-9]{1,4})?")
    private val leadingArrow = Regex("^[<>=({\\[\\-—~]+")
    private fun compact(text: String) = text.uppercase().replace(compactChars, "")
    private fun header(text: String): String? {
        val cleaned = compact(text).replace(header1P, "IP").replace(header1V, "IV")
            .replace(headerIF, "IF")
            .replace(headerRV, "RV")
            // The mono LCD font draws V like U; ML Kit reads IV1..IV5 as IU1/IUi/IUZ/IUS.
            .replace(headerIV, "IV")
            .replace(headerS, "S")
        // PB 사출 화면의 마지막 위치 IF0 (IF1 <= IF0).
        if (cleaned.matches(headerIF0)) return "IF0"
        // MIRACON-I 사출 및 보압: IHT heads the first 보압 time (HP3's column).
        if (cleaned.matches(headerIHT)) return "IHT"
        // Anchors fed back between passes keep their MIRACON key.
        if (cleaned.matches(headerMiracon)) return cleaned
        // MIRACON-I headers: R1~R3, SB.SPEED, S6 and SB (SB stays separate here; see [alias]).
        if (cleaned.matches(headerSpeed)) return "RS"
        headerR.matchEntire(cleaned)?.let { return "R" + it.groupValues[1] }
        if (cleaned == "S6" || cleaned == "SG") return "S6"
        if (cleaned == "SB") return "SB"
        if (cleaned in setOf("S0", "SO", "S8", "SØ")) return "S0"
        val match =
            headerCode.matchEntire(cleaned) ?: return null
        val digit = when (match.groupValues[2]) {
            "S" -> "5"; "I" -> "1"; "Z" -> "2"; else -> match.groupValues[2]
        }
        return match.groupValues[1] + digit
    }

    fun number(text: String): String? {
        val value = text.trim().replace(whitespace, "").replace('O', '0').replace('o', '0')
        return value.takeIf { it.matches(plainNumber) }
            ?.toBigDecimal()?.stripTrailingZeros()?.toPlainString()
    }

    private val miraconOnly = setOf("R1", "R2", "R3", "RS", "S6")

    /**
     * MIRACON-I codes become M-keys; elsewhere they are dropped (only counted, so a MIRACON photo in
     * another screen can be recognised) and "SB" is the usual misreading of S0.
     */
    private fun alias(candidates: LinkedHashMap<String, MutableList<Word>>, page: String) {
        if (page != PB_INJECTION) candidates.remove("IF0")
        if (page == MIRACON_INJECTION) {
            // The position row is printed S4 <== … <== S1 <== S0: S4~S1 are 사출 위치 (IF4~IF1); IHT is HT3.
            (mapOf("IHT" to "HT3") + (1..4).associate { "S$it" to "IF$it" }).forEach { (from, to) ->
                candidates.remove(from)?.let { list -> candidates.getOrPut(to) { mutableListOf() }.addAll(list.map { it.copy(text = to) }) }
            }
        } else candidates.remove("IHT")
        if (page != MIRACON) {
            candidates.remove("SB")?.let { candidates.getOrPut("S0") { mutableListOf() }.addAll(it) }
            miraconOnly.forEach { candidates.remove(it) }
            return
        }
        // S0 and SB are both read as S0/SB/S8; along "S6 ==> S5 ==> S0 ==> SB" the left one is S0.
        val zeroLike = (candidates.remove("S0").orEmpty() + candidates.remove("SB").orEmpty().map { it.copy(text = "SB") })
            .sortedBy { it.x }
        when {
            zeroLike.size >= 2 -> {
                candidates.getOrPut("MS0") { mutableListOf() }.add(zeroLike.first().copy(text = "MS0"))
                candidates.getOrPut("MSB") { mutableListOf() }.add(zeroLike.last().copy(text = "MSB"))
            }
            zeroLike.size == 1 -> {
                val key = if (zeroLike.single().text == "SB") "MSB" else "MS0"
                candidates.getOrPut(key) { mutableListOf() }.add(zeroLike.single().copy(text = key))
            }
        }
        val rename = mapOf("BP1" to "MBP1", "BP2" to "MBP2", "BP3" to "MBP3", "R1" to "MR1", "R2" to "MR2",
            "R3" to "MR3", "RS" to "MRS", "S6" to "MS6", "S5" to "MS5")
        rename.forEach { (from, to) ->
            candidates.remove(from)?.let { list -> candidates.getOrPut(to) { mutableListOf() }.addAll(list.map { it.copy(text = to) }) }
        }
    }

    fun read(words: List<Word>, page: String = INJECTION): Result {
        val candidates = linkedMapOf<String, MutableList<Word>>()
        words.filter { it.height > 0 }.forEach { first ->
            val near = words.filter {
                it.left >= first.left &&
                        abs(it.y - first.y) < maxOf(it.height, first.height) * .65f &&
                        it.left - first.right < maxOf(it.height, first.height) * 3
            }.sortedBy { it.left }.take(3)
            for (count in 1..near.size) {
                val group = near.take(count)
                val code = header(group.joinToString("") { it.text }) ?: continue
                // ML Kit returns "<==IF4" as one word; the arrow would pull the column centre left of
                // the printed IF4 and cut the last digit of the value under it. Keep only the code glyphs.
                val first = group.first()
                val arrow = leadingArrow.find(first.text)?.value?.length ?: 0
                val left = if (arrow in 1 until first.text.length)
                    first.left + (first.right - first.left) * arrow / first.text.length
                else first.left
                val box = Word(
                    code,
                    if (group.size == 1) left else group.minOf { it.left },
                    group.minOf { it.top },
                    group.maxOf { it.right },
                    group.maxOf { it.bottom })
                val instances = candidates.getOrPut(code) { mutableListOf() }
                // "<== S0" and "S0" are the same printed header: keep the tighter box instead of two rivals.
                val overlap = instances.indexOfFirst {
                    abs(it.y - box.y) < maxOf(it.height, box.height) &&
                            it.left < box.right && box.left < it.right
                }
                if (overlap < 0) instances.add(box)
                else if (box.right - box.left < instances[overlap].right - instances[overlap].left) instances[overlap] = box
                break
            }
        }
        val miraconHeaders = if (page == MIRACON) 0 else candidates.keys.count { it in miraconOnly }
        alias(candidates, page)
        val all = candidates.values.flatten()
        fun support(word: Word) = all.filter {
            rowFamily(it.text) == rowFamily(word.text) &&
                    abs(it.y - word.y) < maxOf(it.height, word.height) * 2
        }.map { it.text }.distinct().size

        val anchors = linkedMapOf<String, Word>()
        candidates.forEach { (code, instances) ->
            val best = instances.maxOf { support(it) }
            val winners = instances.filter { support(it) == best }
            // A solitary HP5 label on a graph must not displace the five-column HP table.
            if (winners.size == 1) anchors[code] = winners.single()
        }
        relocateHoldPressure(anchors, words)
        inferMissingHeaders(anchors)
        if (page == MIRACON_INJECTION) inferStartPosition(anchors)
        val output = linkedMapOf<String, Cell>()
        anchors.forEach { (code, anchor) ->
            val prefix = rowFamily(code)
            val peers = anchors.filter { (key, word) ->
                rowFamily(key) == prefix && abs(word.y - anchor.y) < maxOf(
                    word.height,
                    anchor.height
                ) * 2
            }.values.sortedBy { it.x }
            val index = peers.indexOf(anchor)
            val defaultHalf = maxOf((anchor.right - anchor.left) * .85f, anchor.height * 2.1f)
            val left = if (index > 0) maxOf(
                anchor.x - defaultHalf,
                (peers[index - 1].x + anchor.x) / 2
            ) else anchor.x - defaultHalf
            val right = if (index + 1 < peers.size) minOf(
                anchor.x + defaultHalf,
                (peers[index + 1].x + anchor.x) / 2
            ) else anchor.x + defaultHalf
            val nextHeader =
                anchors.values.filter { other -> other.y > anchor.y + anchor.height && other.x in left..right }
                    .minOfOrNull { it.top }
            val bottom = minOf(anchor.bottom + anchor.height * 2.5f, nextHeader ?: 1f)
            val values = words.filter {
                (number(OcrNumericGlyphs.canonical(it.text)) != null || it.text.trim() == ".") &&
                        it.x in left..right && it.y > anchor.bottom + anchor.height * .03f && it.y < bottom
            }.sortedBy { it.y }
            val lines = mutableListOf<MutableList<Word>>()
            values.forEach { word ->
                val line = lines.lastOrNull()
                if (line != null && abs(line.map { it.y }.average() - word.y) < maxOf(
                        word.height,
                        line.maxOf { it.height }) * .65f
                ) line.add(word)
                else lines.add(mutableListOf(word))
            }
            if (lines.size != 1) return@forEach
            val row = lines.single().sortedBy { it.left }
            if (row.zipWithNext()
                    .any { (a, b) -> b.left - a.right > maxOf(a.height, b.height) }
            ) return@forEach
            val value = number(OcrNumericGlyphs.canonical(row.joinToString("") { it.text }))
                ?: return@forEach
            output[code] = Cell(value, row)
        }
        if (page == METERING) suckBackAfter(words)?.let { output[SUCK_BACK] = it }
        if (page == METERING) coolTime(words)?.let { output[COOL_TIME] = it }
        return Result(output, anchors.keys.map { prefix(it) }.toSet(), anchors.values.toList(), miraconHeaders)
    }

    private val yesNo = Regex("^(YES|YE5|VES|NO|N0)[:;]?$")

    /**
     * 흘림 방지 설정 "2 : 계량 이후 : YES: 001.0 mm": the number right of the second YES/NO marker (the first is
     * "1 : 계량 이전 : NO: 000.0 mm" one line above, at about the same x), or right of a marker on the line of "이후"
     * when the other marker was not read. The number is the first one right of the marker on its line.
     */
    internal fun suckBackAfter(words: List<Word>): Cell? {
        val marker = suckBackMarker(words) ?: return null
        val row = words.filter {
            it !== marker && it.left > marker.right - marker.height * .3f && it.left < marker.right + marker.height * 4 &&
                abs(it.y - marker.y) < marker.height * .65f && (number(OcrNumericGlyphs.canonical(it.text)) != null ||
                    it.text.trim() == "." || number(OcrNumericGlyphs.canonical(it.text.trim().removeSuffix("."))) != null)
        }.sortedBy { it.left }
        // The printed value only: neighbouring pieces with no wide gap ("901." "0" read apart).
        val value = mutableListOf<Word>()
        for (word in row) {
            if (value.isNotEmpty() && word.left - value.last().right > word.height) break
            value += word
        }
        if (value.isEmpty()) return null
        return number(OcrNumericGlyphs.canonical(value.joinToString("") { it.text }))?.let { Cell(it, value) }
    }

    /** The YES/NO marker of the "2 : 계량 이후" line (see [suckBackAfter]). */
    internal fun suckBackMarker(words: List<Word>): Word? {
        val markers = words.filter { yesNo.matches(it.text.uppercase().replace(" ", "")) }.sortedBy { it.y }
        return markers.firstOrNull { lower ->
            markers.any { upper ->
                upper !== lower && upper.y < lower.y && lower.y - upper.y < lower.height * 2.5f &&
                    abs(upper.right - lower.right) < lower.height * 3
            } || words.any { it.text.contains("이후") && it.x < lower.left && abs(it.y - lower.y) < lower.height }
        }
    }

    private fun numeric(word: Word) = number(OcrNumericGlyphs.canonical(word.text)) != null

    /**
     * "냉각 시간   065.0   021.5   sec": the left number (the set time; the right one is the running time). The row is
     * found by its Korean label, or as the middle of the three stacked "sec" rows (계량 지연 시간 / 냉각 시간 / 인트류션)
     * when only Latin text was read; then the row must show both numbers left of its "sec".
     */
    /** The "sec" of the 냉각 시간 row, else its Korean label: where [coolTime]'s strip is re-read when it went undecided. */
    internal fun coolTimeAnchor(words: List<Word>): Word? =
        coolSecStack(words) ?: words.firstOrNull { Regex("[냉넹]각").containsMatchIn(it.text) }

    /**
     * When neither the label nor the "sec" stack was read: the 냉각 시간 row is four lines above "2 : 계량 이후"
     * (냉각 / 인트류션 / 흘림 방지 설정 / 1 : 계량 이전 / 2 : 계량 이후), the line pitch being the gap between the
     * two YES/NO markers. A stand-in label is placed there, ending at the markers' right edge (left of both times).
     */
    internal fun coolLabelFromMarkers(words: List<Word>): Word? {
        val lower = suckBackMarker(words) ?: return null
        val upper = words.filter { yesNo.matches(it.text.uppercase().replace(" ", "")) }.filter {
            it !== lower && it.y < lower.y && lower.y - it.y < lower.height * 2.5f && abs(it.right - lower.right) < lower.height * 3
        }.maxByOrNull { it.y } ?: return null
        val pitch = lower.y - upper.y
        if (pitch < lower.height * .8f) return null
        val shift = pitch * 4
        return Word("냉각", lower.left - lower.height * 6, lower.top - shift, lower.right, lower.bottom - shift)
    }

    private fun coolSecStack(words: List<Word>): Word? {
        val secs = words.filter { it.text.trim().lowercase().matches(Regex("s[e3]c")) }.sortedBy { it.y }
        return secs.windowed(3).firstOrNull { (a, b, c) ->
            abs(a.x - b.x) < b.height * 2 && abs(c.x - b.x) < b.height * 2 &&
                b.y - a.y in b.height * .8f..b.height * 2.5f && c.y - b.y in b.height * .8f..b.height * 2.5f
        }?.get(1)
    }

    internal fun coolTime(words: List<Word>): Cell? {
        fun sameRow(a: Word, b: Word) = abs(a.y - b.y) < maxOf(a.height, b.height) * .65f
        // Both times read in the printed layout (065.0 021.5): with one missing, the one left would be the running
        // time; "870" for 070.0 is no reading of either.
        fun printed(word: Word) = Regex("\\d{3}\\.\\d").matches(OcrNumericGlyphs.canonical(word.text))
        // The dotted 0 of this font reads as 8 (070.0 as 870.0); a cooling time is never 800 sec or more.
        fun left(row: List<Word>) = row.sortedBy { it.left }.takeIf { it.size == 2 && it.all(::printed) }
            ?.first()?.let { word ->
                val digits = OcrNumericGlyphs.canonical(word.text).let { if (it.startsWith("8") || it.startsWith("9")) "0" + it.drop(1) else it }
                Cell(number(digits)!!, listOf(word))
            }
        val label = words.firstOrNull { Regex("[냉넹]각").containsMatchIn(it.text) }
        if (label != null) return left(words.filter { it.left > label.right && sameRow(it, label) && numeric(it) })
        val middle = coolSecStack(words) ?: return null
        return left(words.filter { it.right < middle.left && sameRow(it, middle) && numeric(it) })
    }

    /** Fixed digit layout printed on the HYUNDAI 사출 및 보압 screen (e.g. 041.0, 076, 27.0, 000, 035.0). */
    private val displayFormats = mapOf(
        "IF" to Regex("\\d{3}\\.\\d"), "S0" to Regex("\\d{3}\\.\\d"), "IP" to Regex("\\d{3}"),
        "IV" to Regex("\\d{2}\\.\\d"), "HP" to Regex("\\d{3}"), "HT" to Regex("\\d{3}\\.\\d"),
        // 계량·배압 화면: 010.0 / 24.0 / 20
        "S" to Regex("\\d{3}\\.\\d"), "RV" to Regex("\\d{2}\\.\\d"), "BP" to Regex("\\d{2,3}"), "SB" to Regex("\\d{3}\\.\\d"), "CT" to Regex("\\d{3}\\.\\d"),
        // MIRACON-I: BP 03, R 60.0 / SB.SPEED 40.0, S6~S0 010.0 and SB 06.0
        "MBP" to Regex("\\d{2,3}"), "MR" to Regex("\\d{2}\\.\\d"), "MS" to Regex("\\d{2,3}\\.\\d")
    )

    /**
     * Stage positions run one way along the screen arrows (S5 ==> S1, IF5 ==> IF1 ==> S0), so a
     * decided position that breaks the order against most others is a misread (010.0 read as 818).
     */
    val orderedPositions = listOf(listOf("S5", "S4", "S3", "S2", "S1"), listOf("IF5", "IF4", "IF3", "IF2", "IF1", "S0"), listOf("IF5", "IF4", "IF3", "IF2", "IF1", "IF0"), listOf("MS6", "MS5", "MS0"))

    /** null when the field has no known layout; then the format is never used to discard a reading. */
    fun matchesDisplay(key: String, shown: String, page: String = ""): Boolean? =
        // MIRACON-I 사출 및 보압 prints IHT as 030.0 but HT2/HT1 as 00.0.
        (if (page == MIRACON_INJECTION && prefix(key) == "HT") Regex("\\d{2,3}\\.\\d") else displayFormats[prefix(key)])
            ?.matches(OcrNumericGlyphs.canonical(shown))

    // Rows printed in the same columns: a header OCR missed takes the column of its partner row
    // (RV above a highlighted or cursor cell is often unread; BP sits right under it).
    private val columnPairs = mapOf("IP" to "IV", "IV" to "IP", "HP" to "HT", "HT" to "HP", "RV" to "BP", "BP" to "RV")

    /**
     * The 보압 table prints HP headers above their HT row, column for column. HP headers found level with or below
     * the HT row are the graph caption "<— HP3 <— HP2 <— HP1" (MIRACON-I), whose cells are empty: they are dropped
     * and each HP header is placed over its HT header, one IP→IV step up (the same header/value/header layout).
     * Nothing changes when the HP headers sit above the HT row or the IP/IV offset cannot be measured.
     */
    internal fun relocateHoldPressure(anchors: MutableMap<String, Word>, words: List<Word>) {
        val ht = anchors.filterKeys { prefix(it) == "HT" }
        if (ht.size < 2) return
        val htTop = ht.values.minOf { it.top }
        val hp = anchors.filterKeys { prefix(it) == "HP" }
        if (hp.isNotEmpty() && hp.values.all { it.bottom <= htTop }) return
        // IV header minus IP header of the same stage: one header-to-header step down.
        val steps = (1..5).mapNotNull { s ->
            val ip = anchors["IP$s"]; val iv = anchors["IV$s"]
            if (ip != null && iv != null && iv.y > ip.y) (iv.x - ip.x) to (iv.y - ip.y) else null
        }
        if (steps.isEmpty()) return
        val dx = steps.map { it.first }.sorted()[steps.size / 2]
        val dy = steps.map { it.second }.sorted()[steps.size / 2]
        hp.keys.forEach { anchors.remove(it) }
        ht.forEach { (key, word) ->
            val code = "HP" + key.last()
            anchors[code] = Word(code, word.left - dx, word.top - dy, word.right - dx, word.bottom - dy)
        }
        // On MIRACON-I the HP columns are shifted left of IHT/HT2/HT1: follow the printed values when they are read.
        alignToValues(anchors, "HP", holdPressureValues(anchors, words))
    }

    /** Numbers printed between the HP header row and the HT header row (043 000 000), left to right. */
    internal fun holdPressureValues(anchors: Map<String, Word>, words: List<Word>): List<Word> {
        val hpBottom = anchors.filterKeys { prefix(it) == "HP" }.values.maxOfOrNull { it.bottom } ?: return emptyList()
        val htTop = anchors.filterKeys { prefix(it) == "HT" }.values.minOfOrNull { it.top } ?: return emptyList()
        return words.filter { number(OcrNumericGlyphs.canonical(it.text)) != null && it.y > hpBottom && it.y < htTop }
            .sortedBy { it.x }
    }

    /**
     * Moves each header of the [prefix] row sideways onto the value printed under it, when exactly one value per
     * header was read (left to right). Returns false, changing nothing, otherwise.
     */
    internal fun alignToValues(anchors: MutableMap<String, Word>, prefix: String, values: List<Word>): Boolean {
        val row = anchors.entries.filter { prefix(it.key) == prefix }.sortedBy { it.value.x }
        if (row.isEmpty() || values.size != row.size) return false
        row.forEachIndexed { index, (key, word) ->
            val shift = values[index].x - word.x
            anchors[key] = word.copy(left = word.left + shift, right = word.right + shift)
        }
        return true
    }

    /**
     * A header OCR missed (e.g. IV4 between IV5 and IV3) is placed only from printed neighbours:
     * the midpoint of both same-row neighbours, or the same stage of the paired row (IP/IV, HP/HT)
     * shifted by the offset measured on at least two shared stages. Values still come from source glyphs.
     */
    /**
     * S0 closes the position row ("IF5 <== … <== IF1 <== S0", MIRACON-I "S4 <== … <== S1 <== S0"): when OCR missed it,
     * it is placed one column pitch right of IF1, the pitch measured between the row's other headers.
     */
    internal fun inferStartPosition(anchors: MutableMap<String, Word>) {
        if ("S0" in anchors) return
        val one = anchors["IF1"] ?: return
        val row = (1..5).mapNotNull { s -> anchors["IF$s"] }
        if (row.size < 3) return
        // Pitches right to left (IF1←IF2, IF2←IF3 …); a slanted photo widens them toward one side, so the next
        // one continues the last step's growth, within 20% of it.
        val pitches = row.zipWithNext { a, b -> a.x - b.x }
        if (pitches.size < 2 || pitches.any { it <= 0 }) return
        val pitch = (pitches[0] + (pitches[0] - pitches[1])).coerceIn(pitches[0], pitches[0] * 1.2f)
        anchors["S0"] = Word("S0", one.left + pitch, one.top, one.right + pitch, one.bottom)
    }

    internal fun inferMissingHeaders(anchors: MutableMap<String, Word>) {
        repeat(2) {
            for (prefix in listOf("IF", "IP", "IV", "HP", "HT", "S", "RV", "BP")) {
                for (stage in 5 downTo 1) {
                    val code = "$prefix$stage"
                    if (code in anchors) continue
                    val before = anchors["$prefix${stage + 1}"]
                    val after = anchors["$prefix${stage - 1}"]
                    if (before != null && after != null && after.x > before.x &&
                        abs(before.y - after.y) < maxOf(before.height, after.height) * 1.5f
                    ) {
                        val halfW = ((before.right - before.left) + (after.right - after.left)) / 4
                        val halfH = (before.height + after.height) / 4
                        val x = (before.x + after.x) / 2; val y = (before.y + after.y) / 2
                        anchors[code] = Word(code, x - halfW, y - halfH, x + halfW, y + halfH)
                        continue
                    }
                    val pair = columnPairs[prefix] ?: continue
                    val source = anchors["$pair$stage"] ?: continue
                    val shared = (1..5).mapNotNull { s ->
                        val a = anchors["$prefix$s"]; val b = anchors["$pair$s"]
                        if (a != null && b != null) (a.x - b.x) to (a.y - b.y) else null
                    }
                    if (shared.size < 2) continue
                    val dx = shared.map { it.first }.sorted()[shared.size / 2]
                    val dy = shared.map { it.second }.sorted()[shared.size / 2]
                    val rowHeight = anchors.filterKeys { prefix(it) == prefix }.values.map { it.height }.average().toFloat()
                    if (abs(dy) < rowHeight * .8f || shared.any { abs(it.second - dy) > rowHeight }) continue
                    anchors[code] = Word(code, source.left + dx, source.top + dy, source.right + dx, source.bottom + dy)
                }
            }
        }
    }

    fun validate(values: Map<String, String>, absent: Set<String> = emptySet()) {
        CaptureFieldValues.nullableValues(labels.keys, values, absent, ::number)
    }
}
