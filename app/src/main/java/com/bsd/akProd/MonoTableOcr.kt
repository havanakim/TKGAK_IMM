package com.bsd.akProd

import android.content.Context
import android.graphics.*
import java.util.Locale
import kotlin.math.abs
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Mono(HYUNDAI LCD) photo OCR shared by Cp14Activity and the device regression check.
 * Collects header-anchored candidates; it never fills a cell that has no verified source glyphs.
 */
class MonoTableOcr(
    private val image: Bitmap,
    private val page: String,
    private val active: Set<String>,
    private val context: Context? = null,
    /** Pass names to leave out; only the regression check uses this to measure each pass. */
    private val skip: Set<String> = emptySet()
) {
    val candidates = linkedMapOf<String, MutableMap<String, Pair<Cp14TableReader.Cell, Int>>>()
    val zeroCorrected = mutableSetOf<String>()
    val segmentReview = mutableSetOf<String>()
    val notices = mutableSetOf<String>()
    val beforeZeroCorrection = mutableMapOf<String, MutableSet<String>>()
    val afterZeroCorrection = mutableMapOf<String, MutableSet<String>>()
    val localVotes = mutableMapOf<String, MutableMap<String, Int>>()
    val allZeroVerified = mutableSetOf<String>()
    val anchors = linkedMapOf<String, Cp14TableReader.Word>()

    /** Candidate values that were read at least once in the screen's printed digit layout. */
    val displayMatched = mutableMapOf<String, MutableSet<String>>()

    /**
     * MIRACON-I: per cell and value, how many readings had every 8 confirmed as a real 8 by its glyph
     * ([MiraconEightGlyph]) and how many had an 8 measured as a slashed 0.
     */
    val eightChecks = mutableMapOf<String, MutableMap<String, IntArray>>()

    /** The YES/NO marker of the 흘림 방지 "2 : 계량 이후" line, from the first full-photo pass that read it. */
    private var suckBackMarker: Cp14TableReader.Word? = null
    private var coolAnchor: Cp14TableReader.Word? = null
    /** Stand-in 냉각 label placed from the 흘림방지 YES/NO markers, when no pass read the label or the sec stack. */
    private var coolFromMarkers: Cp14TableReader.Word? = null
    private val coolRow get() = coolAnchor ?: coolFromMarkers

    /** Cells read as cursor cells ([readCursorCell]), held to the stricter filling rule in [decide]. */
    private val cursorKeys = mutableSetOf<String>()

    /** Cells found under the HMI cursor (inverted box), read or not: the screen asks for a retake when one stays blank. */
    val cursorCells = linkedSetOf<String>()

    /** While a cursor cell is read: its key, its inverted crop and where that crop lies in the photo. */
    private var cursorSource: Triple<String, Bitmap, RectF>? = null

    /** A value whose 8s the glyph check confirmed in at least two readings and twice as often as it refused them. */
    fun eightsVerified(key: String, value: String): Boolean =
        eightChecks[key]?.get(value)?.let { (yes, no) -> yes >= 2 && yes >= no * 2 } == true

    private fun checkEights(key: String, value: String, shown: String, left: Float, top: Float, right: Float, bottom: Float) {
        // The crop the glyph check was tuned on: the value's box plus a margin, so no digit touches the edge.
        val boxHeight = bottom - top
        val padX = boxHeight * .3f
        val l = ((left - padX) * image.width).toInt().coerceAtLeast(0)
        val r = ((right + padX) * image.width).toInt().coerceAtMost(image.width)
        val t = ((top - boxHeight * .25f) * image.height).toInt().coerceAtLeast(0)
        val b = ((bottom + boxHeight * .25f) * image.height).toInt().coerceAtMost(image.height)
        if (r - l < 6 || b - t < 8) return
        val pixels = IntArray((r - l) * (b - t))
        image.getPixels(pixels, 0, r - l, l, t, r - l, b - t)
        val real = MiraconEightGlyph.realEights(r - l, b - t, pixels, shown) ?: return
        val all = shown.indices.filter { shown[it] == '8' }.all { it in real }
        eightChecks.getOrPut(key) { linkedMapOf() }.getOrPut(value) { IntArray(2) }[if (all) 0 else 1]++
        val slashed = !all && MiraconEightGlyph.allEightsSlashed(r - l, b - t, pixels, shown)
        if (slashed) slashedEights.getOrPut(key) { linkedMapOf() }.let { it[value] = (it[value] ?: 0) + 1 }
        log.append("[8 형태 확인] $key $shown : " + (if (all) "진짜 8" else if (slashed) "빗금 0 (뚜렷)" else "빗금 0 의심") + "\n")
    }

    /** MIRACON-I: per cell and value, how many readings had every 8 measured clearly as a slashed 0. */
    val slashedEights = mutableMapOf<String, MutableMap<String, Int>>()

    /**
     * A reading whose 8s were measured clearly as slashed 0s in at least two readings and never confirmed as real 8s
     * is that value with 0s (40.8 → 40): it yields to that rival when the rival was read too.
     */
    private fun slashedMisread(key: String, value: String, rivals: Set<String>): Boolean {
        if ((slashedEights[key]?.get(value) ?: 0) < 2 || (eightChecks[key]?.get(value)?.get(0) ?: 0) > 0) return false
        val zeroed = Cp14TableReader.number(value.replace('8', '0')) ?: return false
        return zeroed != value && zeroed in rivals
    }

    /** A reading whose 8 was measured as a clear slashed 0 at least once and never as a real 8 (28.0 for 00.0). */
    private fun slashedOnce(key: String, value: String): Boolean =
        '8' in value && (slashedEights[key]?.get(value) ?: 0) >= 1 && (eightChecks[key]?.get(value)?.get(0) ?: 0) == 0

    /**
     * MIRACON-I: a reading whose every 8 was measured as a clear slashed 0 in at least two readings, and never as a
     * real 8, is that value with 0s (08.0 → 00.0, the 8 shaped like the cell's own 0s). Its votes, layout match and
     * local votes move to the zero value, which counts as verified on the pixels.
     */
    private fun mergeSlashedEights() {
        for ((key, options) in candidates) {
            for (value in options.keys.toList()) {
                if ('8' !in value || (slashedEights[key]?.get(value) ?: 0) < 2 || (eightChecks[key]?.get(value)?.get(0) ?: 0) > 0) continue
                val zeroed = Cp14TableReader.number(value.replace('8', '0')) ?: continue
                if (zeroed == value) continue
                val (cell, votes) = options.remove(value) ?: continue
                val existing = options[zeroed]
                options[zeroed] = (existing?.first ?: cell.copy(value = zeroed)) to ((existing?.second ?: 0) + votes)
                if (displayMatched[key]?.remove(value) == true) displayMatched.getOrPut(key) { mutableSetOf() }.add(zeroed)
                localVotes[key]?.remove(value)?.let { n -> localVotes.getValue(key).let { it[zeroed] = (it[zeroed] ?: 0) + n } }
                afterZeroCorrection.getOrPut(key) { mutableSetOf() }.add(zeroed)
                log.append("[빗금 0 → 0] $key $value → $zeroed (${votes}표)\n")
            }
        }
    }
    val log = StringBuilder()
    var wrongPage = false
        private set

    /** When [wrongPage]: the screen the photo appears to show, if recognisable. */
    var suggestedPage: String? = null
        private set

    private fun words(text: Text, width: Int, height: Int, roi: RectF) =
        text.textBlocks.flatMap { block -> block.lines.flatMap { it.elements } }
            .mapNotNull { element ->
                element.boundingBox?.let { b ->
                    Cp14TableReader.Word(
                        element.text,
                        roi.left + b.left.toFloat() / width * roi.width(),
                        roi.top + b.top.toFloat() / height * roi.height(),
                        roi.left + b.right.toFloat() / width * roi.width(),
                        roi.top + b.bottom.toFloat() / height * roi.height()
                    )
                }
            }

    /** Time spent in each check of [accept], summed per stage and written after its [시간] line. */
    private val spent = linkedMapOf<String, Long>()
    private inline fun <T> timed(name: String, block: () -> T): T {
        val start = android.os.SystemClock.elapsedRealtime()
        try {
            return block()
        } finally {
            synchronized(spent) { spent[name] = (spent[name] ?: 0L) + android.os.SystemClock.elapsedRealtime() - start }
        }
    }

    fun accept(
        text: Text, width: Int = image.width, height: Int = image.height,
        roi: RectF = RectF(0f, 0f, 1f, 1f), pass: String = "원본"
    ) {
        if (wrongPage) return
        val probes = mutableSetOf<Cp14TableReader.Word>()
        val tokens = words(text, width, height, roi).let {
            if (page == Cp14TableReader.MIRACON_INJECTION) letterDecimals(it, probes) else it
        }
        log.append("[인식 경로] $pass\n")
        if (roi.width() < .5f || pass.startsWith("칸별") || pass == "미수집 칸 확대") log.append("[원문] " + text.text.replace("\n", " / ") + "\n")
        // A re-read strip of the 냉각 시간 row holds no label: the one found on the full photo marks the row.
        val coolLabel = coolRow?.takeIf { roi.width() < 1f && it.text.contains("각") && tokens.none { t -> t.text.contains("각") } }
        val parsed = timed("표 읽기") { Cp14TableReader.read(tokens + anchors.values + listOfNotNull(coolLabel), page) }
        if (page == Cp14TableReader.METERING && suckBackMarker == null && roi.width() >= .5f)
            suckBackMarker = Cp14TableReader.suckBackMarker(tokens)
        if (page == Cp14TableReader.METERING && coolFromMarkers == null && roi.width() >= .5f)
            coolFromMarkers = Cp14TableReader.coolLabelFromMarkers(tokens)
        if (page == Cp14TableReader.METERING && roi.width() >= .5f)
            Cp14TableReader.coolTimeAnchor(tokens)?.let { found ->
                // A "sec" of the stack beats the Korean label: its strip is narrower and certain to hold both times.
                if (coolAnchor == null || (coolAnchor!!.text.contains("각") && !found.text.contains("각"))) coolAnchor = found
            }
        parsed.headers.forEach { anchors.putIfAbsent(it.text, it) }
        // MIRACON-I 사출 has four injection stages and three 보압 stages: stage-5 headers (IP5, IV5, HP5, HT5, IF5) mean the
        // HYUNDAI 5-stage 사출 및 보압 screen.
        val fiveStage = page == Cp14TableReader.MIRACON_INJECTION &&
            parsed.headers.count { it.text.matches(Regex("(IP|IV|HP|HT|IF)5")) } >= 2
        if (pass == "원본" && page != Cp14TableReader.LEGACY && (parsed.miraconHeaders >= 2 || fiveStage || parsed.cells.keys.any {
                Cp14TableReader.prefix(it) !in Cp14TableReader.prefixes(page)
            })) {
            wrongPage = true
            // Which screen the photo shows, so the metering menu can switch to it.
            suggestedPage = when {
                fiveStage -> Cp14TableReader.INJECTION
                parsed.miraconHeaders >= 2 -> Cp14TableReader.MIRACON
                // MIRACON-I 사출 및 보압 seen as another 사출 screen: IP/IV with an S4~S1 position row.
                page != Cp14TableReader.MIRACON_INJECTION && parsed.cells.keys.any { it.startsWith("IP") || it.startsWith("IV") } &&
                    parsed.cells.keys.any { it.matches(Regex("S[1-4]")) } -> Cp14TableReader.MIRACON_INJECTION
                // The S5~S1 metering screen has no S0; MIRACON-I's position row does.
                (page == Cp14TableReader.METERING || page == Cp14TableReader.PB_METERING) && "S0" in parsed.cells -> Cp14TableReader.MIRACON
                parsed.cells.keys.any {
                    Cp14TableReader.prefix(it) in Cp14TableReader.prefixes(
                        Cp14TableReader.METERING
                    )
                } -> Cp14TableReader.METERING

                parsed.cells.keys.any {
                    Cp14TableReader.prefix(it) in Cp14TableReader.prefixes(
                        Cp14TableReader.INJECTION
                    )
                } -> Cp14TableReader.INJECTION

                else -> null
            }
            return
        }
        log.append("[표 인식]\n" + parsed.cells.entries.joinToString("\n") { (key, cell) -> "${Cp14TableReader.labels[key]}=${cell.value}" } + "\n")
        parsed.cells.filterKeys { it in active }.forEach { (key, original) ->
            val glyphs = original.words
            val left = glyphs.minOf { it.left };
            val top = glyphs.minOf { it.top }
            val right = glyphs.maxOf { it.right };
            val bottom = glyphs.maxOf { it.bottom }
            val rawText = OcrNumericGlyphs.canonical(glyphs.joinToString("") { it.text })
            // A piece of the printed value (the last 0 of HT1 020.0, read as "0" under the right end of the cell) is
            // no reading of it: off the screen's layout and under half as wide as the header above it. A whole cell
            // read short ("000" as 0) still spans about the header's width.
            val header = anchors[key]
            if (header != null && Cp14TableReader.matchesDisplay(key, rawText, page) == false &&
                right - left < (header.right - header.left) * .5f) {
                log.append("[조각 제외] $key ($rawText) 폭 %.4f < 머리글 %.4f의 절반\n".format(Locale.US, right - left, header.right - header.left))
                return@forEach
            }
            // A cursor-cell reading is checked on its inverted crop (lit digits like every other cell), not on
            // the photo's dark-on-lit pixels; its box is mapped into that crop.
            val cursor = cursorSource?.takeIf { pass.startsWith("커서 칸") && it.first == key }
            val source = cursor?.second ?: image
            val (pl, pt, pr, pb) = cursor?.third?.let { roi ->
                listOf((left - roi.left) / roi.width(), (top - roi.top) / roi.height(),
                    (right - roi.left) / roi.width(), (bottom - roi.top) / roi.height()).map { it.coerceIn(0f, 1f) }
            } ?: listOf(left, top, right, bottom)
            // The check exists to turn misread 8/9 back into 0. On small photos it can instead invent
            // 8s (030.0 -> 830.0, 53 -> 853.0); a "correction" with more 8/9 than the reading is refused.
            val zeroCheck = timed("0 검사") { CaptureNumberCorrection.correct(
                source, pl, pt, pr, pb, glyphs.joinToString("") { it.text }
            ) }?.takeIf { fixed -> fixed.count { it in "89" } <= rawText.count { it in "89" } }
            // A decimal digit OCR gave as a letter ("152. E") was probed as 8: kept only when the pixels turn exactly
            // that digit into a 0 and change nothing else (53.8 → 53.0, never 953.0).
            if (glyphs.any { it in probes } && zeroCheck?.let { Cp14TableReader.number(it) } != Cp14TableReader.number(rawText.dropLast(1) + "0")) {
                log.append("[소수 글자 제외] $key ($rawText → ${zeroCheck ?: "-"}) 0 확인 못 함\n"); return@forEach
            }
            // The slashed zero is also misread as 3 or 6 (100.0 -> 103.0, 130.0 -> 136.0). Probe those
            // glyphs like an 8; only a positively verified zero shape replaces them, a real 3/6 stays.
            val base = zeroCheck ?: OcrNumericGlyphs.canonical(glyphs.joinToString("") { it.text })
            // A 2/3/6 shaped like the cell's own 0s is a slashed 0 too (000.0 read as 200.0) — [GlyphConsistency].
            val slashed = timed("3·6 검사") { zeroFromThreeOrSix(base, pl, pt, pr, pb, source) }
                ?: timed("글자 일관성") { glyphConsistent(source, pl, pt, pr, pb, base) }?.also { log.append("[글자 일관성] $key : $base -> $it\n") }
            if (slashed != null) {
                Cp14TableReader.number(base)
                    ?.let { beforeZeroCorrection.getOrPut(key) { mutableSetOf() }.add(it) }
                log.append("[0/3·6 형태 보정] $key : $base -> $slashed\n")
            }
            // 냉각 시간 is never 800 sec or more: a leading 8/9 the glyph checks keep is still the dotted 0 (070.0).
            val corrected = (slashed ?: zeroCheck)?.let { if (key == Cp14TableReader.COOL_TIME && it.first() in "89") "0" + it.drop(1) else it }
            val cell = if (corrected != null) {
                zeroCorrected.add(key)
                beforeZeroCorrection.getOrPut(key) { mutableSetOf() }.add(original.value)
                Cp14TableReader.number(corrected)
                    ?.let { afterZeroCorrection.getOrPut(key) { mutableSetOf() }.add(it) }
                log.append("[0/8/9 형태 보정] $key : " + original.value + " -> " + corrected + "\n")
                original.copy(value = Cp14TableReader.number(corrected) ?: original.value)
            } else original
            if (corrected == null && timed("획 검토") { CaptureNumberCorrection.needsSegmentReview(
                    source, pl, pt, pr, pb, glyphs.joinToString("") { it.text }) }
            ) segmentReview.add(key)
            val shown = corrected ?: glyphs.joinToString("") { it.text }
            // The cursor box often hides the last digit (02.7 read as 02): a cursor reading counts only in the
            // cell's full printed layout.
            if (cursor != null && Cp14TableReader.matchesDisplay(key, shown, page) != true) {
                log.append("[커서 칸 제외] $key ($shown) 표시 형식 불일치\n"); return@forEach
            }
            val votes = candidates.getOrPut(key) { linkedMapOf() }
            votes[cell.value] = cell to ((votes[cell.value]?.second ?: 0) + 1)
            if (Cp14TableReader.matchesDisplay(key, shown, page) != false)
                displayMatched.getOrPut(key) { mutableSetOf() }.add(cell.value)
            log.append("[후보] $pass $key=${cell.value} ($shown) @%.4f,%.4f,%.4f,%.4f\n".format(Locale.US, left, top, right, bottom))
            if (page in Cp14TableReader.miraconPages && '8' in OcrNumericGlyphs.canonical(shown))
                checkEights(key, cell.value, OcrNumericGlyphs.canonical(shown), left, top, right, bottom)
            if (pass == "미수집 칸 확대" || pass == "칸별 CLAHE" || pass == "칸별 Otsu" || pass.startsWith("커서 칸")) {
                val counts = localVotes.getOrPut(key) { linkedMapOf() }
                counts[cell.value] = (counts[cell.value] ?: 0) + 1
            }
        }
    }

    /** [GlyphConsistency] on the value's crop of [source] (box plus the margin the glyph checks were tuned on). */
    private fun glyphConsistent(source: Bitmap, left: Float, top: Float, right: Float, bottom: Float, text: String): String? {
        // An OCR word box can clip the first digit (PBI HT1 820.0 started inside its 0): pad by half the digit height
        // in pixels on each side. A neighbour's digits pulled in change the glyph count, and then nothing is changed.
        val digitPx = (bottom - top) * source.height
        val l = (left * source.width - digitPx * .5f).toInt().coerceAtLeast(0)
        val r = (right * source.width + digitPx * .5f).toInt().coerceAtMost(source.width)
        val t = (top * source.height - digitPx * .25f).toInt().coerceAtLeast(0)
        val b = (bottom * source.height + digitPx * .25f).toInt().coerceAtMost(source.height)
        if (r - l < 6 || b - t < 8) return null
        val pixels = IntArray((r - l) * (b - t))
        source.getPixels(pixels, 0, r - l, l, t, r - l, b - t)
        return GlyphConsistency.correct(r - l, b - t, pixels, text)
    }

    private fun zeroFromThreeOrSix(
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        source: Bitmap = image
    ): String? {
        if (!text.matches(Regex("[0-9]+(?:\\.[0-9]+)?")) || text.none { it == '3' || it == '6' }) return null
        val probe = text.map { if (it == '3' || it == '6') '8' else it }.joinToString("")
        val verified = CaptureNumberCorrection.correct(
            source,
            left,
            top,
            right,
            bottom,
            probe
        )
            ?: return null
        if (verified.length != probe.length) return null
        // Keep every non-3/6 position as already decided; a 3/6 changes only when it verified as 0.
        val merged = text.indices.joinToString("") { i ->
            if (text[i] == '3' || text[i] == '6') (if (verified[i] == '0') "0" else text[i].toString()) else text[i].toString()
        }
        return merged.takeIf { it != text }
    }

    /** Full-image passes, LCD passes, then enlarged reading of missing/conflicting cells. */
    suspend fun run(
        latin: TextRecognizer,
        korean: TextRecognizer,
        alive: () -> Boolean = { true }
    ) {
        var mark = android.os.SystemClock.elapsedRealtime()
        fun lap(name: String) {
            val now = android.os.SystemClock.elapsedRealtime()
            log.append("[시간] $name ${now - mark}ms\n"); mark = now
            synchronized(spent) {
                if (spent.isNotEmpty()) log.append("[시간 내역] " + spent.entries.joinToString { "${it.key} ${it.value}ms" } + "\n")
                spent.clear()
            }
        }
        // The 대비 and 노란 글자 reads (12MP bitmap built, then ML Kit) run off the caller, not as its children (a
        // cancelled screen must not wait on them), while the 원본 한글 result is being checked. Their results are
        // still taken in the same order as before, so the outcome does not change. Each job releases its own
        // bitmap; an early return cancels the ones that have not reached ML Kit yet.
        val scope = CoroutineScope(Dispatchers.Default)
        fun read(build: (Bitmap) -> Bitmap) = scope.async {
            val bitmap = build(image)
            try {
                ensureActive()
                runCatching { LcdOcrPipeline.recognize(latin, bitmap) }
            } finally {
                bitmap.recycle()
            }
        }
        val contrastJob = if ("대비" !in skip) read { contrast(it) } else null
        val maskJob = if ("노란 글자" !in skip) read { yellowTextMask(it) } else null
        var finished = false
        try {
            if ("원본 한글" !in skip) runCatching { accept(timed("ML Kit") { LcdOcrPipeline.recognize(korean, image) }) }
            lap("원본 한글")
            if (!alive() || wrongPage) return
            contrastJob?.let { job -> timed("앞선 읽기 대기") { job.await() }.onSuccess { runCatching { accept(it) } } }
            lap("대비")
            if (!alive()) return
            maskJob?.let { job -> timed("앞선 읽기 대기") { job.await() }.onSuccess { runCatching { accept(it) } } }
            lap("노란 글자")
            if (!alive()) return
            finished = true
        } finally {
            if (!finished) scope.cancel()
        }
        LcdOcrPipeline.run(
            // Only CLAHE and Otsu: on the 6-photo regression the two directional-closing passes added
            // no correct value and no rival (12 mismatches/0 wrong either way) but cost ~2s per photo.
            image, latin, korean, modes = 2, shouldContinue = alive, skip = skip,
            accept = { text, w, h, roi, pass -> accept(text, w, h, roi, pass); lap("LCD $pass") },
            notice = { notices.add(it); log.append("[LCD 처리] $it\n") })
        if (alive()) readHoldPressureRow(latin)
        // Read missing cells at larger scale. Headers determine the region; never fill missing cells with zero.
        val cells = anchors.values.filter {
            it.text in active && (it.text.startsWith("HP") || candidates[it.text].isNullOrEmpty() ||
                    candidates[it.text]!!.size > 1 ||
                    (it.text in segmentReview && candidates[it.text]!!.keys.any { value -> value.any { digit -> digit in "89" } }) ||
                    suspect(it.text) ||
                    // MIRACON-I fills a down-sized photo's value only from two readings: a lone one is re-read.
                    page in Cp14TableReader.miraconPages && candidates[it.text]!!.values.maxOf { c -> c.second } < 2)
        }.toList()
        // ML Kit and OpenCV work off the caller thread; candidate bookkeeping still resumes on the
        // caller's dispatcher, so a few cells can be in flight at once without racing the maps.
        val gate = Semaphore(3)
        // Each cell's pixel checks start now on a few worker threads, in reading order; a cell whose crop moved
        // meanwhile (a header found by an earlier cell) is checked at its turn instead.
        val workers = java.util.concurrent.Executors.newFixedThreadPool(
            (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 4)
        )
        try {
            for (anchor in cells) {
                val (x, y, w, h) = cellBounds(anchor) ?: continue
                ahead["${anchor.text}:$x,$y,$w,$h"] = workers.submit<CellPixels> { cellPixels(anchor.text, x, y, w, h) }
            }
            coroutineScope {
                cells.map { anchor ->
                    async { gate.withPermit { if (alive()) readCell(anchor, latin) } }
                }.awaitAll()
            }
        } finally {
            workers.shutdownNow(); ahead.clear()
        }
        lap("칸별 확대 ${cells.size}칸")
        if (alive() && page == Cp14TableReader.METERING && Cp14TableReader.SUCK_BACK in active) readSuckBack(latin)
        lap("흘림방지 계량 이후")
        if (alive() && page == Cp14TableReader.METERING && Cp14TableReader.COOL_TIME in active) readCoolTime(latin)
        lap("냉각 시간")
        if (alive()) zeroFromRowPeer()
    }

    /**
     * When no HP cell has a reading yet, the strip between the HP header row and the HT header row is read once,
     * enlarged. If it holds one value per HP header, the headers are moved onto those values (on MIRACON-I the HP
     * columns sit left of IHT/HT2/HT1, so headers placed from the HT row miss them) and the values are accepted.
     */
    private suspend fun readHoldPressureRow(latin: TextRecognizer) {
        val hp = anchors.filterKeys { it.startsWith("HP") && it in active }
        val ht = anchors.filterKeys { it.startsWith("HT") }
        if (hp.isEmpty() || ht.isEmpty() || hp.keys.any { !candidates[it].isNullOrEmpty() }) return
        val top = hp.values.maxOf { it.bottom }; val bottom = ht.values.minOf { it.top }
        if (bottom <= top) return
        val pitch = ht.values.map { it.x }.sorted().zipWithNext { a, b -> b - a }.average().toFloat()
            .takeIf { !it.isNaN() && it > 0f } ?: ht.values.first().let { (it.right - it.left) * 2 }
        val all = hp.values + ht.values
        val l = (all.minOf { it.left } - pitch).coerceAtLeast(0f)
        val r = (all.maxOf { it.right } + pitch * .5f).coerceAtMost(1f)
        val x = (l * image.width).toInt(); val y = (top * image.height).toInt()
        val w = ((r - l) * image.width).toInt().coerceAtMost(image.width - x)
        val h = ((bottom - top) * image.height).toInt().coerceAtMost(image.height - y)
        if (w * 3 < 32 || h * 3 < 32) return
        val source = Bitmap.createBitmap(image, x, y, w, h)
        val enlarged = Bitmap.createScaledBitmap(source, w * 3, h * 3, true)
        try {
            val roi = RectF(x.toFloat() / image.width, y.toFloat() / image.height,
                (x + w).toFloat() / image.width, (y + h).toFloat() / image.height)
            val text = runCatching { LcdOcrPipeline.recognize(latin, enlarged) }.getOrNull() ?: return
            var values = Cp14TableReader.holdPressureValues(anchors, words(text, enlarged.width, enlarged.height, roi))
            // OCR often skips slashed 000 entirely: then the printed values are found as blocks of lit ink.
            if (values.size != hp.size) inkBlocks(source, hp.size)?.let { blocks ->
                values = blocks.map { (bl, br) ->
                    Cp14TableReader.Word("#", roi.left + bl * roi.width(), roi.top, roi.left + br * roi.width(), roi.bottom)
                }
                log.append("[보압 줄] 글자 덩어리 ${blocks.size}개로 위치 확인\n")
            }
            if (!Cp14TableReader.alignToValues(anchors, "HP", values)) {
                log.append("[보압 줄] 값 ${values.size}개 · HP 머리글 ${hp.size}개: 위치 그대로 · 원문 " +
                    text.textBlocks.flatMap { b -> b.lines.flatMap { it.elements } }.joinToString(" ") { e ->
                        e.text + "@" + (e.boundingBox?.let { "${it.left},${it.top}" } ?: "?") } + "\n"); return
            }
            log.append("[보압 줄] HP 머리글을 값 위로 이동: " + values.joinToString { it.text } + "\n")
            accept(text, enlarged.width, enlarged.height, roi, "보압 줄")
        } finally {
            enlarged.recycle(); source.recycle()
        }
    }

    /**
     * The first [count] blocks of lit LCD ink in a one-line strip, left to right, as (left, right) shares of its width:
     * digits of one value sit a stroke apart, values (and a unit like Kg/cm² after them) are columns apart. Null unless
     * there are at least [count] blocks and those are alike in width (one printed value each).
     */
    private fun inkBlocks(strip: Bitmap, count: Int): List<Pair<Float, Float>>? {
        val w = strip.width; val h = strip.height
        val px = IntArray(w * h); strip.getPixels(px, 0, w, 0, 0, w, h)
        val lit = (0 until w).map { x ->
            (0 until h).count { y ->
                val c = px[y * w + x]; val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
                r > 110 && g > 75 && r > b * 1.4f && g > b * 1.3f
            } >= 2
        }
        val runs = mutableListOf<IntArray>()
        var start = -1
        for (x in 0..w) {
            val on = x < w && lit[x]
            if (on && start < 0) start = x
            if (!on && start >= 0) { runs.add(intArrayOf(start, x)); start = -1 }
        }
        // Gaps inside a value are about a stroke; between values they are wider than a digit is tall (h ≈ row).
        val blocks = mutableListOf<IntArray>()
        for (run in runs) {
            val last = blocks.lastOrNull()
            if (last != null && run[0] - last[1] < h * .5f) last[1] = run[1] else blocks.add(run.copyOf())
        }
        val first = blocks.filter { it[1] - it[0] >= h * .5f }.take(count)
        if (first.size < count) return null
        val widths = first.map { it[1] - it[0] }.sorted()
        if (widths.last() > widths.first() * 1.6f) return null
        return first.map { it[0].toFloat() / w to it[1].toFloat() / w }
    }

    /**
     * An HP cell still without any reading (glare on one glyph defeats the zero check: 000 seen as 800) is compared
     * with an HP cell of the same row that the source pixels did verify as 000 ([ZeroPeer]). When all three glyphs
     * match that verified 0, the cell is 000. Both crops are cut alike, centred on their own header and about its
     * width, so the unit (Kg/cm²) after the last column stays out.
     */
    private fun zeroFromRowPeer() {
        val row = anchors.filterKeys { it.startsWith("HP") && it in active }
        val reference = row.keys.firstOrNull { it in allZeroVerified } ?: return
        fun valueCrop(anchor: Cp14TableReader.Word): Triple<Int, Int, IntArray>? {
            val l = ((anchor.left - anchor.height * .8f).coerceAtLeast(0f) * image.width).toInt()
            val r = ((anchor.right + anchor.height * .8f).coerceAtMost(1f) * image.width).toInt()
            val t = ((anchor.bottom + anchor.height * .03f) * image.height).toInt()
            val bottom = minOf(1f, anchor.bottom + anchor.height * 2.2f, Cp14TableReader.nextRowTop(anchor, anchors.values) ?: 1f)
            val b = (bottom * image.height).toInt().coerceAtMost(image.height)
            if (r - l < 6 || b - t < 8) return null
            val px = IntArray((r - l) * (b - t)); image.getPixels(px, 0, r - l, l, t, r - l, b - t)
            return Triple(r - l, b - t, px)
        }
        val template = valueCrop(row.getValue(reference)) ?: return
        row.filterKeys { candidates[it].isNullOrEmpty() }.forEach { (key, anchor) ->
            val crop = valueCrop(anchor) ?: return@forEach
            val (zero, why) = ZeroPeer.allZeroLike(crop, template)
            log.append("[같은 줄 0 비교] $key ↔ $reference : " + (if (zero) "000 확인" else "확인 못 함") + " · $why\n")
            if (!zero) return@forEach
            val word = Cp14TableReader.Word("000", anchor.left, anchor.bottom, anchor.right, anchor.bottom + anchor.height * 2f)
            candidates.getOrPut(key) { linkedMapOf() }["0"] = Cp14TableReader.Cell("0", listOf(word)) to 1
            zeroCorrected.add(key); allZeroVerified.add(key)
            afterZeroCorrection.getOrPut(key) { linkedSetOf() }.add("0")
        }
    }

    /**
     * On the MIRACON-I font OCR sometimes gives the slashed 0 after a decimal point as a letter ("152. E"), and the
     * reading is lost. Such a "152." with a lone E/C/G right after it on the same line becomes one word "152.8", a
     * probe recorded in [probes]: the value stands only if the zero check then turns that 8 into a 0 on the pixels.
     */
    private fun letterDecimals(tokens: List<Cp14TableReader.Word>, probes: MutableSet<Cp14TableReader.Word>): List<Cp14TableReader.Word> {
        val out = tokens.toMutableList()
        for (head in tokens.filter { it.text.matches(Regex("[0-9]+\\.")) }) {
            val letter = tokens.firstOrNull {
                it.text in setOf("E", "C", "G", "e", "c") && it.left >= head.right - head.height * .2f &&
                    it.left - head.right < head.height * 1.2f && abs(it.y - head.y) < head.height * .5f
            } ?: continue
            if (head !in out || letter !in out) continue
            val merged = Cp14TableReader.Word(head.text + "8", head.left, minOf(head.top, letter.top),
                letter.right, maxOf(head.bottom, letter.bottom))
            out.remove(head); out.remove(letter); out.add(merged); probes.add(merged)
        }
        return out
    }

    /**
     * One cursor-cell reading completed from its cut-off last digit ([shown], e.g. "030.0"): a candidate and a local
     * vote like any other reading, kept only when it has the cell's printed layout.
     */
    private fun addCursorReading(key: String, shown: String, area: RectF, pass: String) {
        val value = Cp14TableReader.number(shown) ?: return
        if (Cp14TableReader.matchesDisplay(key, shown, page) != true) {
            log.append("[커서 칸 제외] $key ($shown) 표시 형식 불일치\n"); return
        }
        val word = Cp14TableReader.Word(shown, area.left, area.top, area.right, area.bottom)
        val votes = candidates.getOrPut(key) { linkedMapOf() }
        votes[value] = Cp14TableReader.Cell(value, listOf(word)) to ((votes[value]?.second ?: 0) + 1)
        displayMatched.getOrPut(key) { mutableSetOf() }.add(value)
        localVotes.getOrPut(key) { linkedMapOf() }.let { it[value] = (it[value] ?: 0) + 1 }
        log.append("[후보] $pass $key=$value ($shown, 잘린 0 보완)\n")
    }

    /**
     * Reads a cursor cell ([CursorCell]) from its box cut out and inverted: enlarged, then CLAHE and Otsu, each
     * reading a local vote ("커서 칸 …"). Returns false for an ordinary cell, which is left to the usual passes.
     * [x], [y] are the crop's pixel position in [image].
     */
    private suspend fun readCursorCell(key: String, pixels: CellPixels, x: Int, y: Int, latin: TextRecognizer): Boolean {
        val margin = CURSOR_MARGIN
        val box = pixels.cursorBox ?: return false
        cursorCells.add(key)
        val (w, h, normalized) = pixels.cursorShape ?: return false
        if (w * 3 < 32 || h * 3 < 32) return false
        val cell = Bitmap.createBitmap(normalized, w, h, Bitmap.Config.ARGB_8888)
        val enlarged = Bitmap.createScaledBitmap(cell, w * 3, h * 3, true)
        // Readings of this cell so far came from the inverted pixels (030.0 read as 30.8, 938.6 …): set them
        // aside. They come back if the cursor passes yield nothing (e.g. the box hides the last digit).
        log.append("[커서 칸] $key 반전 영역 ${box.joinToString(",")} · 이전 후보 보류: ${candidates[key]?.keys}\n")
        val maps: List<MutableMap<String, *>> =
            listOf(candidates, localVotes, displayMatched, beforeZeroCorrection, afterZeroCorrection, eightChecks)
        val saved = maps.map { it.remove(key) }
        val flags = (key in zeroCorrected) to (key in segmentReview)
        zeroCorrected.remove(key); segmentReview.remove(key)
        var read = false
        try {
            // Where the normalised crop lies in the photo (its margin reaches just past the box).
            val roi = RectF(
                (x + box[0] - margin).toFloat() / image.width, (y + box[1] - margin).toFloat() / image.height,
                (x + box[0] - margin + w).toFloat() / image.width, (y + box[1] - margin + h).toFloat() / image.height
            )
            cursorSource = Triple(key, cell, roi)
            // OCR reads the value without the digit the box cuts off ("030." for 030.0, "930." with its slashed 0 as 9).
            // It is completed only when every digit agrees with the cell's own glyphs and the cut-off digit matches
            // the cell's full 0 ([CursorCell.complete]); otherwise it goes the usual way.
            fun acceptCursor(text: Text, tw: Int, th: Int, area: RectF, pass: String) {
                val raw = text.text.replace(Regex("\\s"), "")
                if (raw.matches(Regex("[0-9]+\\."))) {
                    val (completed, why) = CursorCell.complete(w, h, normalized, raw)
                    log.append("[커서 칸 끝자리] $key $raw : " + (completed?.let { "→ $it" } ?: "확인 못 함") + " · $why\n")
                    if (completed != null) { addCursorReading(key, completed, area, pass); return }
                }
                accept(text, tw, th, area, pass)
            }
            runCatching { acceptCursor(LcdOcrPipeline.recognize(latin, enlarged), enlarged.width, enlarged.height, roi, "커서 칸 확대") }
            LcdOcrPipeline.run(
                cell, latin, selected = true, modes = 2,
                accept = { text, cw, ch, local, pass ->
                    val mapped = RectF(
                        roi.left + local.left * roi.width(), roi.top + local.top * roi.height(),
                        roi.left + local.right * roi.width(), roi.top + local.bottom * roi.height()
                    )
                    if (pass == "CLAHE" || pass == "Otsu") acceptCursor(text, cw, ch, mapped, "커서 칸 $pass")
                },
                notice = {})
            read = !candidates[key].isNullOrEmpty()
            if (read) cursorKeys.add(key)
            if (read) {
                // An earlier reading of the very value the box gave (030.0 both ways) is independent support for it;
                // earlier readings of other values stay set aside.
                @Suppress("UNCHECKED_CAST")
                (saved[0] as? Map<String, Pair<Cp14TableReader.Cell, Int>>)?.forEach { (value, earlier) ->
                    val now = candidates[key]?.get(value) ?: return@forEach
                    candidates.getValue(key)[value] = now.first to now.second + earlier.second
                    log.append("[커서 칸] $key 이전 후보 $value 일치 · ${earlier.second}표 추가\n")
                }
            }
        } finally {
            cursorSource = null; enlarged.recycle(); cell.recycle()
            if (!read) {
                // Nothing usable from the box: restore the earlier readings and let the ordinary passes run.
                @Suppress("UNCHECKED_CAST")
                maps.zip(saved).forEach { (map, value) ->
                    (map as MutableMap<String, Any?>).remove(key); if (value != null) map[key] = value
                }
                if (flags.first) zeroCorrected.add(key)
                if (flags.second) segmentReview.add(key)
                log.append("[커서 칸] $key 읽은 값 없음 · 이전 후보 복원, 일반 경로로 읽기\n")
            }
        }
        return read
    }

    /**
     * Every reading so far has a 6/8/9, which the slashed-zero LCD font is prone to (130.0 -> 136.0,
     * 000.0 -> 800.0). Such a cell is re-read at larger scale so a lone misreading must face a rival.
     */
    private fun suspect(key: String) =
        candidates[key].orEmpty().keys.let { values -> values.isNotEmpty() && values.all { v -> v.any { it in "689" } } }

    /**
     * 흘림 방지 설정 "2 : 계량 이후 : YES: 001.0 mm" has no header above it, so [readCell] cannot reach it. When the
     * passes left it undecided, the strip around where it was read (with the "1 : 계량 이전" line above, whose marker
     * tells the two lines apart) is enlarged and read again like a missed cell.
     */
    private suspend fun readSuckBack(latin: TextRecognizer) {
        val key = Cp14TableReader.SUCK_BACK
        if (decide(key)?.value != null) return
        val words = candidates[key]?.values?.flatMap { it.first.words }.orEmpty()
        // Around the value as read, or right of its YES/NO marker when no reading of the value parsed.
        val marker = suckBackMarker
        val (rawLeft, rawRight) = if (words.isNotEmpty()) {
            val wide = words.maxOf { it.right } - words.minOf { it.left }
            (words.minOf { it.left } - wide * 1.4f) to (words.maxOf { it.right } + wide * .4f)
        } else if (marker != null) {
            val wide = marker.right - marker.left
            (marker.left - wide * .2f) to (marker.right + wide * 2.6f)
        } else return
        val l = rawLeft.coerceAtLeast(0f); val r = rawRight.coerceAtMost(1f)
        val box = words.ifEmpty { listOf(marker!!) }
        val top = box.minOf { it.top }; val bottom = box.maxOf { it.bottom }; val high = bottom - top
        val t = (top - high * 2.2f).coerceAtLeast(0f); val b = (bottom + high * .5f).coerceAtMost(1f)
        rereadStrip(l, t, r, b, latin)
    }

    /**
     * 냉각 시간 "070.0 034.3 sec" has no header either. When the passes left it undecided, the three stacked sec rows
     * (계량 지연 / 냉각 / 인트류션) with their numbers are enlarged and read again, so [Cp14TableReader.coolTime] finds
     * the middle row by its "sec" stack in the strip.
     */
    private suspend fun readCoolTime(latin: TextRecognizer) {
        if (decide(Cp14TableReader.COOL_TIME)?.value != null) return
        val anchor = coolRow ?: return
        val high = anchor.bottom - anchor.top
        val label = anchor.text.contains("각")
        // Width in glyph heights: the numbers start ~10 heights left of "sec", ~13 right of the label's end.
        val l = (if (label) anchor.right else anchor.left - high * 12f).coerceAtLeast(0f)
        val r = (if (label) anchor.right + high * 26f else anchor.right + high * .8f).coerceAtMost(1f)
        val t = (anchor.top - high * 2.3f).coerceAtLeast(0f); val b = (anchor.bottom + high * 2.3f).coerceAtMost(1f)
        log.append("[냉각 시간 칸] 기준 ${anchor.text} (${anchor.left},${anchor.top},${anchor.right},${anchor.bottom}) · 영역 $l,$t,$r,$b · 미결정 후보 ${candidates[Cp14TableReader.COOL_TIME]?.keys}\n")
        rereadStrip(l, t, r, b, latin)
    }

    private suspend fun rereadStrip(l: Float, t: Float, r: Float, b: Float, latin: TextRecognizer) {
        val x = (l * image.width).toInt(); val y = (t * image.height).toInt()
        val w = ((r - l) * image.width).toInt().coerceAtMost(image.width - x)
        val h = ((b - t) * image.height).toInt().coerceAtMost(image.height - y)
        if (w * 3 < 32 || h * 3 < 32) return
        val source = Bitmap.createBitmap(image, x, y, w, h)
        val enlarged = Bitmap.createScaledBitmap(source, w * 3, h * 3, true)
        val roi = RectF(x.toFloat() / image.width, y.toFloat() / image.height, (x + w).toFloat() / image.width, (y + h).toFloat() / image.height)
        try {
            accept(LcdOcrPipeline.recognize(latin, enlarged), enlarged.width, enlarged.height, roi, "미수집 칸 확대")
            LcdOcrPipeline.run(
                source, latin, selected = true, modes = 2,
                accept = { text, cw, ch, local, pass ->
                    val mapped = RectF(
                        roi.left + local.left * roi.width(), roi.top + local.top * roi.height(),
                        roi.left + local.right * roi.width(), roi.top + local.bottom * roi.height()
                    )
                    if (pass == "CLAHE" || pass == "Otsu") accept(text, cw, ch, mapped, "칸별 $pass")
                },
                notice = {})
        } finally {
            enlarged.recycle(); source.recycle()
        }
    }

    /** The pixel checks [readCell] makes on a cell crop: its zero check and, for the HMI cursor, its box. */
    class CellPixels(val zero: Boolean, val cursorBox: IntArray?, val cursorShape: Triple<Int, Int, IntArray>?, val ms: Long = 0)

    /**
     * Cell checks started ahead on worker threads, by cell and crop. They are pixel work only, so the cells are
     * checked in parallel; [readCell] still takes each result at its own turn (waiting, not suspending), so the
     * cells are read in exactly the order they were before.
     */
    private val ahead = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.Future<CellPixels>>()

    private fun cellPixels(key: String, x: Int, y: Int, w: Int, h: Int): CellPixels {
        val started = android.os.SystemClock.elapsedRealtime()
        val source = Bitmap.createBitmap(image, x, y, w, h)
        try {
            // HP and IP values are always three digits (000, 038): a partial match on fewer glyphs is no zero.
            val zero = CaptureNumberCorrection.verifiedZero(source, if (key.startsWith("HP") || key.startsWith("IP")) 3 else null)
            val pixels = IntArray(w * h)
            source.getPixels(pixels, 0, w, 0, 0, w, h)
            val box = CursorCell.box(w, h, pixels)
            val shape = box?.let { CursorCell.normalize(w, h, pixels, CURSOR_MARGIN) }
            return CellPixels(zero, box, shape, android.os.SystemClock.elapsedRealtime() - started)
        } finally {
            source.recycle()
        }
    }

    private fun pixelsFor(key: String, x: Int, y: Int, w: Int, h: Int): CellPixels {
        val started = ahead.remove("$key:$x,$y,$w,$h") ?: return cellPixels(key, x, y, w, h)
        return try {
            started.get()
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** The crop (x, y, w, h in [image] pixels) that [readCell] reads for [anchor]; null when there is none. */
    private fun cellBounds(anchor: Cp14TableReader.Word): IntArray? {
        val family = { key: String -> if (key == "S0") "IF" else Cp14TableReader.prefix(key) }
        val peers =
            anchors.values.filter { family(it.text) == family(anchor.text) }.sortedBy { it.x }
        val index = peers.indexOf(anchor)
        // An edge column (IF5, S0) has no neighbour midpoint; a short header like "S0" sits over a
        // five-glyph value (130.0), so the crop must follow the column pitch or it cuts the last digit.
        val pitch = peers.zipWithNext { a, b -> b.x - a.x }.filter { it > 0 }.average().toFloat()
            .takeIf { !it.isNaN() } ?: 0f
        val edge = index == 0 || index == peers.lastIndex
        val half = maxOf(
            anchor.height * 3.0f,
            (anchor.right - anchor.left) * .85f,
            if (edge) pitch * .5f else 0f
        )
        // Position values sit right of their header ("041.0" runs under the "<==" of IF4), so in the IF
        // row a cell ends just before the next header's glyphs instead of at the centre midpoint.
        val ifRow = family(anchor.text) == "IF"
        val prev = peers.getOrNull(index - 1);
        val next = peers.getOrNull(index + 1)
        val l = maxOf(
            0f, anchor.x - half, when {
                prev == null -> 0f
                ifRow -> anchor.left - anchor.height * .9f
                else -> (prev.x + anchor.x) / 2
            }
        )
        val r = minOf(
            1f, if (ifRow && next != null) 1f
            // MIRACON-I S0 (152.0) runs right of its short header: let the last column reach most of a pitch further.
            else if (ifRow && page == Cp14TableReader.MIRACON_INJECTION) maxOf(anchor.x + half, anchor.right + pitch * .75f)
            else anchor.x + half, when {
                next == null -> 1f
                ifRow -> next.left - next.height * .5f
                else -> (next.x + anchor.x) / 2
            }
        )
        val t = anchor.bottom + anchor.height * .03f
        val b = minOf(
            1f,
            anchor.bottom + anchor.height * 2.2f,
            Cp14TableReader.nextRowTop(anchor, anchors.values) ?: 1f
        )
        if (r <= l || b <= t) return null
        val x = (l * image.width).toInt()
        val y = (t * image.height).toInt()
        val w = ((r - l) * image.width).toInt().coerceAtMost(image.width - x)
        val h = ((b - t) * image.height).toInt().coerceAtMost(image.height - y)
        // ML Kit refuses images under 32px on a side; such a sliver is no cell worth reading.
        if (w < 2 || h < 2 || w * 3 < 32 || h * 3 < 32) return null
        return intArrayOf(x, y, w, h)
    }

    private suspend fun readCell(anchor: Cp14TableReader.Word, latin: TextRecognizer) {
        val (x, y, w, h) = cellBounds(anchor) ?: return
        val pixels = timed("칸 픽셀 검사") { pixelsFor(anchor.text, x, y, w, h) }
        log.append("[칸 픽셀] ${anchor.text} ${w}x$h 검사 ${pixels.ms}ms\n")
        val source = Bitmap.createBitmap(image, x, y, w, h)
        val enlarged = Bitmap.createScaledBitmap(source, w * 3, h * 3, true)
        try {
            val roi = RectF(
                x.toFloat() / image.width, y.toFloat() / image.height,
                (x + w).toFloat() / image.width, (y + h).toFloat() / image.height
            )
            if ((anchor.text.startsWith("HP") || candidates[anchor.text].isNullOrEmpty() || suspect(
                    anchor.text
                )) &&
                pixels.zero
            ) {
                val word = Cp14TableReader.Word("0", roi.left, roi.top, roi.right, roi.bottom)
                candidates.getOrPut(anchor.text) { linkedMapOf() }["0"] =
                    Cp14TableReader.Cell("0", listOf(word)) to 1
                zeroCorrected.add(anchor.text)
                allZeroVerified.add(anchor.text)
                afterZeroCorrection.getOrPut(anchor.text) { linkedSetOf() }.add("0")
                log.append("[원본 0 글자 검증] ${anchor.text}=0\n")
                // Every HP glyph is positively a zero on the source pixels; OCR cannot add evidence here.
                if (anchor.text.startsWith("HP")) return
            }
            // The field under the HMI cursor is drawn inverted (dark digits on a lit box, e.g. IHT 030.0). The
            // ordinary passes read it as 30.8/38.8, so it is read only from its box cut out and inverted.
            if (timed("커서 칸") { readCursorCell(anchor.text, pixels, x, y, latin) }) return
            accept(
                timed("ML Kit") { LcdOcrPipeline.recognize(latin, enlarged) },
                enlarged.width,
                enlarged.height,
                roi,
                "미수집 칸 확대"
            )
            if (anchor.text in allZeroVerified) return
            // The enlarged read confirmed an unambiguous value seen elsewhere: skip the two costlier passes.
            val settled = decide(anchor.text)?.value
            if (settled != null && (localVotes[anchor.text]?.get(settled) ?: 0) >= 1 &&
                (candidates[anchor.text]?.get(settled)?.second ?: 0) >= 2
            ) return
            timed("칸 LCD 2회") { LcdOcrPipeline.run(
                source, latin, selected = true, modes = 2,
                accept = { text, cw, ch, local, pass ->
                    val mapped = RectF(
                        roi.left + local.left * roi.width(), roi.top + local.top * roi.height(),
                        roi.left + local.right * roi.width(), roi.top + local.bottom * roi.height()
                    )
                    if (pass == "CLAHE" || pass == "Otsu") accept(text, cw, ch, mapped, "칸별 $pass")
                },
                notice = {}) }
        } finally {
            enlarged.recycle(); source.recycle()
        }
    }

    data class Decision(
        val cell: Cp14TableReader.Cell,
        val pressureAgreement: String?,
        val conflict: Set<String>?,
        val ambiguousDigits: Boolean,
        val outOfOrder: Boolean = false
    ) {
        val value get() = if (conflict == null && !ambiguousDigits && !outOfOrder) cell.value else null
    }

    /**
     * All decisions, with the stage-position order checked: while some decided position breaks the
     * order, the one breaking it against the most others is withheld (marked [Decision.outOfOrder]).
     */
    fun decideAll(): Map<String, Decision> {
        if (page in Cp14TableReader.miraconPages) mergeSlashedEights()
        val decisions = candidates.keys.mapNotNull { key -> decide(key)?.let { key to it } }.toMap()
            .toMutableMap()
        for (row in Cp14TableReader.orderedPositions) {
            while (true) {
                val known = row.mapIndexedNotNull { i, key ->
                    decisions[key]?.value?.toBigDecimalOrNull()?.let { Triple(i, key, it) }
                }
                val breaks = known.associate { (i, key, v) ->
                    key to known.count { (j, _, w) -> (j < i && w >= v) || (j > i && w <= v) }
                }
                val most = breaks.values.maxOrNull()?.takeIf { it > 0 } ?: break
                // A tie (two values contradicting only each other) cannot say which one is wrong: withhold both.
                breaks.filterValues { it == most }.keys.forEach { key ->
                    decisions[key] = decisions.getValue(key).copy(outOfOrder = true)
                    log.append("[순서 불일치] $key=${decisions.getValue(key).cell.value}\n")
                }
            }
        }
        return decisions
    }

    fun decide(key: String): Decision? {
        val options = candidates[key]?.takeIf { it.isNotEmpty() } ?: return null
        val sourceVerified = afterZeroCorrection[key].orEmpty().toSet()
        val local = localVotes[key].orEmpty().entries.sortedByDescending { it.value }
        val verifiedSet = afterZeroCorrection[key].orEmpty().toMutableSet()
        if (local.isNotEmpty() && local[0].value >= 2 && (local.size == 1 || local[0].value > local[1].value)) {
            verifiedSet.add(local[0].key)
        }
        val pressureAgreement = if (key.startsWith("HP") && key in allZeroVerified) "0"
        else if (key.startsWith("BP") || key.startsWith("HP")) MonoLocalAgreement.value(
            localVotes[key].orEmpty(),
            sourceVerified
        )
        else null
        val verified = options.filterKeys { it in verifiedSet }.values
        var chosen = pressureAgreement?.let { options[it]?.first }
            ?: (if (verified.isNotEmpty()) verified else options.values).maxBy { it.second }.first
        var remaining = if (pressureAgreement != null) setOf(pressureAgreement)
        else options.keys.filterNot { candidate ->
            verifiedSet.any { ZeroCandidateAgreement.supersedes(it, candidate) }
        }.toSet() - beforeZeroCorrection[key].orEmpty() + verifiedSet
        if (page in Cp14TableReader.miraconPages && remaining.size > 1) {
            // 40.8 whose 8 the glyph shape shows as a slashed 0 (twice, never a real 8) is the misread of 40; a reading
            // whose 8 showed as a slashed 0 even once and never as a real 8 (28.0) is a misread too.
            val misread = remaining.filter { slashedMisread(key, it, remaining) || slashedOnce(key, it) }.toSet()
            if (misread.isNotEmpty() && remaining.size > misread.size) {
                log.append("[빗금 0 정리] $key ${misread.joinToString()} → ${(remaining - misread).joinToString()}\n")
                remaining = remaining - misread
            }
        }
        if (remaining.size > 1) {
            // A reading that never matched the printed layout (e.g. 2230 for a 00.0 speed) is OCR debris.
            val formatted =
                remaining.filter { it in displayMatched[key].orEmpty() || (it == "0" && key in allZeroVerified) }
                    .toSet()
            // Dropping debris must not crown a lone reading (e.g. 935.0 for 035.0): a sole survivor needs 2 passes.
            if (formatted.size > 1 || formatted.size == 1 && (options[formatted.single()]?.second
                    ?: 0) >= 2
            )
                remaining = formatted
        }
        if (remaining.size > 1) {
            // Accept a source-verified reading only when it clearly out-votes every rival.
            val ranked = remaining.sortedByDescending { options[it]?.second ?: 0 }
            val top = ranked[0];
            val topVotes = options[top]?.second ?: 0
            val rival = ranked.drop(1).maxOf { options[it]?.second ?: 0 }
            // Votes cannot settle 0 against 8/9: if a rival is the same reading with a zero there
            // (130.0 vs 130.8), only the pixels could tell, so the conflict stays.
            val zeroRival = ranked.drop(1).any { ZeroCandidateAgreement.supersedes(it, top) }
            if (top in verifiedSet && topVotes >= 2 && topVotes >= rival * 2 && !zeroRival) remaining =
                setOf(top)
        }
        if (remaining.size == 1) options[remaining.single()]?.first?.let { chosen = it }
        var ambiguous =
            key in segmentReview && key !in zeroCorrected && pressureAgreement == null &&
                    chosen.value.any { it in "89" }
        if (page in Cp14TableReader.miraconPages) {
            // The slashed 0 of this font is read as 8 on blurred photos (60.0 -> 68, 40.0 -> 40.8) and a
            // partial pixel fix still leaves 8s, so a value with a 9, or an 8 whose glyph shape was not
            // confirmed as a real 8 (middle bar, no slash: [eightsVerified]), is never filled. A forwarded,
            // down-sized photo (60.0 read once as 65) must also match the printed layout and come from two
            // passes; a camera original may drop padding (053.0 read as 53) and is trusted as read.
            val downSized = maxOf(image.width, image.height) < 2500
            val realEight = '8' in chosen.value && '9' !in chosen.value && eightsVerified(key, chosen.value)
            // The glyph check settles 8 against slashed 0, which is what the segment review flagged.
            if (realEight) ambiguous = false
            // HP 000 whose three glyphs were each verified as a zero on the source pixels ("원본 0 글자 검증") is
            // settled by the pixels; the two-readings rule for down-sized photos does not apply (HP3 043 never
            // verified as 000 on the PB 6호기 photos, HP2/HP1 000 did in 7 of 8 cells).
            val verifiedHpZero = key.startsWith("HP") && key in allZeroVerified && chosen.value == "0"
            if (chosen.value.any { it in "89" } && !realEight || !verifiedHpZero && downSized &&
                (chosen.value !in displayMatched[key].orEmpty() || (options[chosen.value]?.second ?: 0) < 2)) ambiguous = true
        }
        // A cursor cell (inverted digits, last digit partly hidden, slashed 0 easily read as 8) on any screen is not
        // filled with an unconfirmed 8/9 (PBI-IMM-02 HP1 040 was read as 840 and 848); its readings already had to
        // match the printed layout.
        if (key in cursorKeys && chosen.value.any { it in "89" } && !eightsVerified(key, chosen.value)) ambiguous = true
        return Decision(chosen, pressureAgreement, remaining.takeIf { it.size > 1 }, ambiguous)
    }

    companion object {
        private const val CURSOR_MARGIN = 4
        fun contrast(image: Bitmap): Bitmap {
            val out = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
            val gray = ColorMatrix().apply { setSaturation(0f) }
            gray.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.35f,
                        0f,
                        0f,
                        0f,
                        -35f,
                        0f,
                        1.35f,
                        0f,
                        0f,
                        -35f,
                        0f,
                        0f,
                        1.35f,
                        0f,
                        -35f,
                        0f,
                        0f,
                        0f,
                        1f,
                        0f
                    )
                )
            )
            Canvas(out).drawBitmap(
                image,
                0f,
                0f,
                Paint().apply { colorFilter = ColorMatrixColorFilter(gray) })
            return out
        }

        fun yellowTextMask(image: Bitmap): Bitmap {
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            for (index in pixels.indices) {
                val pixel = pixels[index]
                val r = pixel shr 16 and 255;
                val g = pixel shr 8 and 255;
                val b = pixel and 255
                pixels[index] =
                    if (r > 75 && g > 55 && r > b * 1.3 && g > b * 1.2) Color.BLACK else Color.WHITE
            }
            return Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
        }
    }
}
