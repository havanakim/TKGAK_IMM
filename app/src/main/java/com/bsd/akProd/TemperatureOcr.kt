package com.bsd.akProd

import android.graphics.Bitmap
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 현재 온도 of an HMI 온도 screen read on three versions of the photo (original, contrast, yellow-text mask):
 * the HYUNDAI mono 온도 설정 screen ([TemperatureReader], plus 작동유 when a Korean recognizer is given) or the colored
 * 온도 screen ([ColorTemperatureReader], heaters and Oil). A value is kept only when at least two readings agree and
 * none disagrees more often; the slashed 0 of the mono LCD font is easily misread, so a lone reading is never used.
 */
class TemperatureOcr(private val image: Bitmap, private val color: Boolean = false) {
    val log = StringBuilder()

    private fun words(text: Text) = text.textBlocks.flatMap { b -> b.lines.flatMap { it.elements } }.mapNotNull { e ->
        e.boundingBox?.let { r ->
            Cp14TableReader.Word(e.text, r.left.toFloat() / image.width, r.top.toFloat() / image.height,
                r.right.toFloat() / image.width, r.bottom.toFloat() / image.height)
        }
    }

    /** True when the photo shows the heater header row (cheap check on one OCR result). */
    fun isTemperatureScreen(text: Text) =
        if (color) ColorTemperatureReader.headers(words(text)).isNotEmpty()
        else TemperatureReader.headers(words(text)).isNotEmpty()

    /** Keys as in the journal: NH, H4~H1 and, when found, [TemperatureReader.OIL]. */
    suspend fun read(latin: TextRecognizer, first: Text? = null, korean: TextRecognizer? = null): Map<String, String> {
        val votes = linkedMapOf<String, MutableMap<String, Int>>()
        // Mono 작동유 is a Korean header: found once on the original, then read under it on every pass.
        val oilHeader = if (!color && korean != null) {
            runCatching { TemperatureReader.oilHeader(words(LcdOcrPipeline.recognize(korean, image))) }.getOrNull()
                .also { log.append("[온도 작동유 머리글] ${it?.text ?: "없음"}\n") }
        } else null
        fun count(text: Text, pass: String) {
            val all = words(text)
            // Colored screen: 현재온도 (above the headers) and the heaters' 설정온도 (first row below, SP_ keys).
            val found = if (color) ColorTemperatureReader.readWords(all) + ColorTemperatureReader.readSetWords(all)
            else TemperatureReader.readWords(all) + TemperatureReader.readSetWords(all) + listOfNotNull(oilHeader?.let { h ->
                TemperatureReader.readOil(h, all)?.let { TemperatureReader.OIL to it } })
            val read = found.mapNotNull { (key, w) ->
                val raw = if (color) ColorTemperatureReader.digits(w.text) else OcrNumericGlyphs.canonical(w.text)
                // Mono only: the source-pixel zero check of the table reader. The slashed 0 of this font is read as 8
                // (190 read 198), a real 8 (185) keeps its stacked holes. A "fix" adding 8/9s is refused.
                val fixed = if (color) null else CaptureNumberCorrection.correct(image, w.left, w.top, w.right, w.bottom, w.text, null,
                    Cp14TableReader.MACHINE)?.takeIf { f -> f.count { it in "89" } <= raw.count { it in "89" } }
                if (fixed != null) log.append("[온도 0 보정] $key $raw -> $fixed\n")
                Cp14TableReader.number(fixed ?: raw)?.let { key to it }
            }.toMap()
            log.append("[온도 $pass] $read\n")
            read.forEach { (k, v) -> votes.getOrPut(k) { linkedMapOf() }.let { it[v] = (it[v] ?: 0) + 1 } }
        }
        val original = first ?: LcdOcrPipeline.recognize(latin, image)
        count(original, "원본")
        val variants: List<Pair<String, (Bitmap) -> Bitmap>> =
            listOf("대비" to { b -> MonoTableOcr.contrast(b) }, "노란 글자" to { b -> MonoTableOcr.yellowTextMask(b) })
        for ((pass, make) in variants) {
            val bitmap = withContext(Dispatchers.Default) { make(image) }
            try { count(LcdOcrPipeline.recognize(latin, bitmap), pass) } finally { bitmap.recycle() }
        }
        val result = votes.mapNotNull { (key, options) ->
            val ranked = options.entries.sortedByDescending { it.value }
            val top = ranked.first()
            if (top.value >= 2 && (ranked.getOrNull(1)?.value ?: 0) < top.value) key to top.key else null
        }.toMap().toMutableMap()
        // Colored screen: a cell the full-photo OCR did not see at all (H2 16, H4 설정 0 on the 12/10 photo) is cut out
        // at its place in the table, enlarged and read again; kept only when the plain and contrast crops agree.
        // Mono: a heater's 현재 온도 the full photo missed (NH 195 on the 11/30 PB photo) the same way, under its header.
        run {
            val boxes = (if (color) ColorTemperatureReader.cellBoxes(words(original)) else TemperatureReader.cellBoxes(words(original)))
                .filterKeys { it !in result }
            for ((key, box) in boxes) {
                // Plain and contrast crops; a red alarm cell (설정 202 on red) also from its red channel.
                val readings = listOf(false, true).map { contrast -> readCell(latin, box, contrast) }
                    .map { reading -> if (color || reading == null) reading else monoZero(key, box, reading) } +
                    (if (color) listOfNotNull(readCell(latin, box, contrast = false, red = true)) else emptyList())
                log.append("[온도 칸 다시 읽기] $key $readings\n")
                // These readings and the full-photo ones together: a value read at least twice and more often than
                // any other (170 by the photo and the plain crop, the contrast crop reading nothing).
                val tally = votes[key].orEmpty().toMutableMap()
                readings.filterNotNull().forEach { tally[it] = (tally[it] ?: 0) + 1 }
                val ranked = tally.entries.sortedByDescending { it.value }
                val value = ranked.firstOrNull()?.takeIf { it.value >= 2 && (ranked.getOrNull(1)?.value ?: 0) < it.value }?.key
                if (value != null) {
                    // This font's 0 is read as 9 or 8 in an enlarged cell (170 as 179): a reading of the cell that
                    // differs only by having 0 there is kept instead.
                    val zero = tally.keys.firstOrNull { ZeroCandidateAgreement.supersedes(it, value) }
                    if (zero != null) log.append("[온도 칸 0 우선] $key $value -> $zero\n")
                    result[key] = zero ?: value
                }
            }
        }
        return result.also { log.append("[온도 결과] $it\n") }
    }

    /** Photo checks only: the enlarged cell image the zero shape check is run on, by cell key. */
    var onZeroCheck: ((String, Bitmap) -> Unit)? = null

    /**
     * A mono cell reading through the source-pixel zero check of the full-photo passes: this font's slashed 0 is read
     * as 8 (190 as 198). A "fix" adding 8/9s is refused.
     */
    private fun monoZero(key: String, box: Cp14TableReader.Word, reading: String): String {
        val fixed = CaptureNumberCorrection.correct(image, box.left, box.top, box.right, box.bottom, reading, null, Cp14TableReader.MACHINE)
            ?.takeIf { f -> f.count { it in "89" } <= reading.count { it in "89" } }
            ?.let { Cp14TableReader.number(OcrNumericGlyphs.canonical(it)) }
        if (fixed != null && fixed != reading) log.append("[온도 칸 0 보정] $key $reading -> $fixed\n")
        return fixed ?: reading
    }

    /**
     * One cell cut from the photo, enlarged to ~120 px high on a black margin, read as a 1–4 digit number. With [red],
     * only an alarm cell (red behind the digits) is read, from its red channel ([redFree]); any other gives null.
     */
    private suspend fun readCell(latin: TextRecognizer, box: Cp14TableReader.Word, contrast: Boolean, red: Boolean = false): String? {
        val left = (box.left * image.width).toInt().coerceIn(0, image.width - 1)
        val top = (box.top * image.height).toInt().coerceIn(0, image.height - 1)
        val right = (box.right * image.width).toInt().coerceIn(left + 1, image.width)
        val bottom = (box.bottom * image.height).toInt().coerceIn(top + 1, image.height)
        val cut = Bitmap.createBitmap(image, left, top, right - left, bottom - top)
        val crop = if (!red) cut else (redFree(cut).also { if (cut !== image) cut.recycle() } ?: return null)
        val scale = 120f / crop.height
        val scaled = Bitmap.createScaledBitmap(crop, (crop.width * scale).toInt().coerceAtLeast(1), 120, true)
        val source = if (contrast) withContext(Dispatchers.Default) { MonoTableOcr.contrast(scaled) } else scaled
        // Margin in the cell's own background (black 현재온도 cells, light gray 설정온도 cells): the corner pixel.
        val background = source.getPixel(2, 2)
        val padded = Bitmap.createBitmap(source.width + 80, source.height + 80, Bitmap.Config.ARGB_8888).apply {
            android.graphics.Canvas(this).apply {
                drawColor(background)
                drawBitmap(source, 40f, 40f, null)
            }
        }
        // ML Kit finds no text in a cell holding one glyph (설정 "0", drawn slashed): the cell repeated three times
        // reads as e.g. "000", taken when the three parts agree.
        val tiled = Bitmap.createBitmap(padded.width * 3, padded.height, Bitmap.Config.ARGB_8888).apply {
            android.graphics.Canvas(this).apply { for (i in 0..2) drawBitmap(padded, (padded.width * i).toFloat(), 0f, null) }
        }
        fun clean(raw: String) = raw.replace(Regex("\\s"), "").replace('Ø', '0').replace('ø', '0')
        return try {
            val raw = LcdOcrPipeline.recognize(latin, padded).text
            log.append("[온도 칸 OCR] ${box.text}${if (contrast) " 대비" else ""}${if (red) " 빨강" else ""} '${raw.replace("\n", " ")}'\n")
            val text = clean(raw).takeIf { it.isNotEmpty() } ?: run {
                val repeated = clean(LcdOcrPipeline.recognize(latin, tiled).text)
                log.append("[온도 칸 OCR 반복] ${box.text}${if (contrast) " 대비" else ""} '$repeated'\n")
                repeated.chunked((repeated.length / 3).coerceAtLeast(1)).takeIf { repeated.length % 3 == 0 && it.size == 3 && it.distinct().size == 1 }
                    ?.first() ?: run {
                    // Still nothing: a lone 0 is recognised from its shape ([SingleZeroGlyph]).
                    onZeroCheck?.invoke(box.text + if (contrast) "-대비" else "", scaled)
                    val pixels = IntArray(scaled.width * scaled.height).also { scaled.getPixels(it, 0, scaled.width, 0, 0, scaled.width, scaled.height) }
                    val gray = IntArray(pixels.size) { (android.graphics.Color.red(pixels[it]) * 299 +
                        android.graphics.Color.green(pixels[it]) * 587 + android.graphics.Color.blue(pixels[it]) * 114) / 1000 }
                    val darkText = gray.average() > 128
                    val why = StringBuilder()
                    // A lone 0 (colored 설정), or zeros only (mono 설정 "000", slashed).
                    val zero = SingleZeroGlyph.isZero(scaled.width, scaled.height, gray, darkText) ||
                        SingleZeroGlyph.isZeros(scaled.width, scaled.height, gray, darkText) { why.append(it).append("; ") }
                    log.append("[온도 칸 0 모양] ${box.text} $zero $why\n")
                    if (zero) "0" else ""
                }
            }
            Cp14TableReader.number(OcrNumericGlyphs.canonical(text))?.takeIf { text.length in 1..4 }
        } finally {
            listOf(crop, scaled, source, padded, tiled).distinct().forEach { if (it !== image) it.recycle() }
        }
    }
}
