package com.bsd.akProd

import android.graphics.Bitmap
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 현재 온도 of the HYUNDAI 온도 설정 screen ([TemperatureReader]) read on three versions of the photo (original,
 * contrast, yellow-text mask). A heater's value is kept only when at least two readings agree and none disagrees more
 * often; the slashed 0 of this LCD font is easily misread, so a lone reading is never used.
 */
class TemperatureOcr(private val image: Bitmap) {
    val log = StringBuilder()

    private fun words(text: Text) = text.textBlocks.flatMap { b -> b.lines.flatMap { it.elements } }.mapNotNull { e ->
        e.boundingBox?.let { r ->
            Cp14TableReader.Word(e.text, r.left.toFloat() / image.width, r.top.toFloat() / image.height,
                r.right.toFloat() / image.width, r.bottom.toFloat() / image.height)
        }
    }

    /** True when the photo shows the heater header row (cheap check on one OCR result). */
    fun isTemperatureScreen(text: Text) = TemperatureReader.headers(words(text)).isNotEmpty()

    suspend fun read(latin: TextRecognizer, first: Text? = null): Map<String, String> {
        val votes = linkedMapOf<String, MutableMap<String, Int>>()
        fun count(text: Text, pass: String) {
            // Each reading goes through the source-pixel zero check of the table reader: the slashed 0 of this font is
            // read as 8 (190 read 198), a real 8 (185) keeps its stacked holes. A "fix" adding 8/9s is refused.
            val read = TemperatureReader.readWords(words(text)).mapNotNull { (key, w) ->
                val raw = OcrNumericGlyphs.canonical(w.text)
                val fixed = CaptureNumberCorrection.correct(image, w.left, w.top, w.right, w.bottom, w.text, null, Cp14TableReader.MACHINE)
                    ?.takeIf { f -> f.count { it in "89" } <= raw.count { it in "89" } }
                if (fixed != null) log.append("[온도 0 보정] $key $raw -> $fixed\n")
                Cp14TableReader.number(fixed ?: raw)?.let { key to it }
            }.toMap()
            log.append("[온도 $pass] $read\n")
            read.forEach { (k, v) -> votes.getOrPut(k) { linkedMapOf() }.let { it[v] = (it[v] ?: 0) + 1 } }
        }
        count(first ?: LcdOcrPipeline.recognize(latin, image), "원본")
        val variants: List<Pair<String, (Bitmap) -> Bitmap>> =
            listOf("대비" to { b -> MonoTableOcr.contrast(b) }, "노란 글자" to { b -> MonoTableOcr.yellowTextMask(b) })
        for ((pass, make) in variants) {
            val bitmap = withContext(Dispatchers.Default) { make(image) }
            try { count(LcdOcrPipeline.recognize(latin, bitmap), pass) } finally { bitmap.recycle() }
        }
        return votes.mapNotNull { (key, options) ->
            val ranked = options.entries.sortedByDescending { it.value }
            val top = ranked.first()
            if (top.value >= 2 && (ranked.getOrNull(1)?.value ?: 0) < top.value) key to top.key else null
        }.toMap().also { log.append("[온도 결과] $it\n") }
    }
}
