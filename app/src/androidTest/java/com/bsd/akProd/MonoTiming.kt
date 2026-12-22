package com.bsd.akProd

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SystemClock
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Times the mono HMI reading on this device: every photo kept by the CP 모노 screen (the .jpg files in files/cp14, already
 * upright) goes through [MonoTableOcr] as the screen runs it, switching page once when the photo shows the other
 * screen. Writes files/mono-timing.json with each stage's time ([시간] lines of the OCR log) and the total.
 * Run: am instrument -w -e timing true [-e limit N] [-e skip k,c,y,L1,L2] com.bsd.akProd.test/com.bsd.akProd.MonoFullPhotoInstrumentation
 */
object MonoTiming {
    var cells = false
    var photoFilter: String? = null
    private var checks = 0
    private val mismatches = mutableListOf<String>()
    /**
     * Times, per header cell, the pieces the 칸별 확대 pass runs (zero check on the source pixels, the 3x enlargement,
     * one ML Kit read of it, then the CLAHE/Otsu reads of LcdOcrPipeline), with a crop like readCell's.
     */
    private suspend fun cellParts(image: android.graphics.Bitmap, ocr: MonoTableOcr, latin: com.google.mlkit.vision.text.TextRecognizer): JSONArray {
        val out = JSONArray()
        val anchors = ocr.anchors.values.toList()
        for (anchor in anchors) {
            val peers = anchors.filter { it.text.dropLast(1) == anchor.text.dropLast(1) }.sortedBy { it.x }
            val index = peers.indexOf(anchor)
            val half = maxOf(anchor.height * 3.0f, (anchor.right - anchor.left) * .85f)
            val l = maxOf(0f, anchor.x - half, if (index > 0) (peers[index - 1].x + anchor.x) / 2 else 0f)
            val r = minOf(1f, anchor.x + half, if (index + 1 < peers.size) (peers[index + 1].x + anchor.x) / 2 else 1f)
            val t = anchor.bottom + anchor.height * .03f
            val b = minOf(1f, anchor.bottom + anchor.height * 2.2f, Cp14TableReader.nextRowTop(anchor, anchors) ?: 1f)
            if (r <= l || b <= t) continue
            val x = (l * image.width).toInt(); val y = (t * image.height).toInt()
            val w = ((r - l) * image.width).toInt().coerceAtMost(image.width - x)
            val h = ((b - t) * image.height).toInt().coerceAtMost(image.height - y)
            if (w * 3 < 32 || h * 3 < 32) continue
            val crop = android.graphics.Bitmap.createBitmap(image, x, y, w, h)
            var mark = SystemClock.elapsedRealtime()
            fun lap(): Long { val now = SystemClock.elapsedRealtime(); return (now - mark).also { mark = now } }
            CaptureNumberCorrection.verifiedZero(crop, 3); val zero = lap()
            // The cached detector must answer exactly like the old one, on the crop and on a blurred copy of it.
            run {
                val clean = CaptureNumberCorrection.trimLcdNumber(crop)
                val px = IntArray(clean.width * clean.height); clean.getPixels(px, 0, clean.width, 0, 0, clean.width, clean.height)
                val blurred = px.copyOf()
                for (yy in 1 until clean.height - 1) for (xx in 1 until clean.width - 1) {
                    var r = 0; var g = 0; var bl = 0
                    for (dy in -1..1) for (dx in -1..1) { val c = px[(yy + dy) * clean.width + xx + dx]; r += c shr 16 and 255; g += c shr 8 and 255; bl += c and 255 }
                    blurred[yy * clean.width + xx] = (255 shl 24) or ((r / 9) shl 16) or ((g / 9) shl 8) or (bl / 9)
                }
                for (source in listOf(px, blurred)) for (raw in listOf("8", "88", "888", "8888", "88888", "888888", "080.0", "098", "189.0", "08.8")) {
                    val now = SlashedZeroDetector.correct(clean.width, clean.height, source, raw)
                    val before = SlashedZeroDetectorReference.correct(clean.width, clean.height, source, raw)
                    checks++
                    if (now != before) mismatches.add("${anchor.text} $raw now=$now before=$before")
                }
                if (clean !== crop) clean.recycle()
            }
            mark = SystemClock.elapsedRealtime()
            // Inside the zero check, cell by cell.
            val inside = JSONObject()
            run {
                val clean = CaptureNumberCorrection.trimLcdNumber(crop); inside.put("trim", lap())
                val px = IntArray(clean.width * clean.height); clean.getPixels(px, 0, clean.width, 0, 0, clean.width, clean.height)
                inside.put("size", "${clean.width}x${clean.height}")
                SelectedLcdPanel.normalize(clean.width, clean.height, px, 145); inside.put("normalize145", lap())
                SelectedLcdPanel.normalize(clean.width, clean.height, px, 205); inside.put("normalize205", lap())
                SevenSegmentVerifier.verify(clean.width, clean.height, px, "888"); inside.put("segments888", lap())
                ZeroFontTemplates.correct(clean.width, clean.height, px, "888", emptyList()); inside.put("fonts888", lap())
                SlashedZeroDetector.correct(clean.width, clean.height, px, "888"); inside.put("slashed888", lap())
                DigitNumberCorrection.analyze(clean.width, clean.height, px, "888"); inside.put("analyze888", lap())
                DigitNumberCorrection.analyzeStable(clean.width, clean.height, px, "888"); inside.put("stable888", lap())
                for (n in 1..6) { DigitNumberCorrection.analyzeStable(clean.width, clean.height, px, "8".repeat(n)); inside.put("stable$n", lap()) }
                if (clean !== crop) clean.recycle()
            }
            val enlarged = android.graphics.Bitmap.createScaledBitmap(crop, w * 3, h * 3, true); val scale = lap()
            LcdOcrPipeline.recognize(latin, enlarged); val read = lap()
            val passes = JSONObject()
            LcdOcrPipeline.run(crop, latin, selected = true, modes = 2, accept = { _, _, _, _, pass -> passes.put(pass, lap()) }, notice = {})
            out.put(JSONObject().put("key", anchor.text).put("crop", "${w}x$h").put("zeroMs", zero).put("scaleMs", scale)
                .put("enlargedReadMs", read).put("lcd", passes).put("inside", inside))
            enlarged.recycle(); crop.recycle()
        }
        return out
    }

    /** First vs later calls of fresh ML Kit clients on one photo: how much of the first photo's time is model loading. */
    fun warm(instrumentation: Instrumentation, target: Context) {
        val out = JSONArray()
        try {
            val file = File(target.filesDir, "cp14").listFiles { f -> f.isFile && f.name.endsWith(".jpg") }.orEmpty().maxByOrNull { it.lastModified() }!!
            val image = BitmapFactory.decodeFile(file.absolutePath)!!
            val tiny = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
            runBlocking {
                for (warmFirst in listOf(false, true, false, true)) {
                    val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
                    var mark = SystemClock.elapsedRealtime()
                    fun lap(): Long { val now = SystemClock.elapsedRealtime(); return (now - mark).also { mark = now } }
                    val row = JSONObject().put("warmFirst", warmFirst)
                    if (warmFirst) {
                        kotlinx.coroutines.coroutineScope {
                            val a = async { LcdOcrPipeline.recognize(korean, tiny) }
                            val b = async { LcdOcrPipeline.recognize(latin, tiny) }
                            a.await(); b.await()
                        }
                        row.put("warmMs", lap())
                    }
                    LcdOcrPipeline.recognize(korean, image); row.put("korean1", lap())
                    LcdOcrPipeline.recognize(latin, image); row.put("latin1", lap())
                    LcdOcrPipeline.recognize(korean, image); row.put("korean2", lap())
                    LcdOcrPipeline.recognize(latin, image); row.put("latin2", lap())
                    // Both engines at once, as the front passes could run.
                    kotlinx.coroutines.coroutineScope {
                        val a = async { LcdOcrPipeline.recognize(korean, image) }
                        val b = async { LcdOcrPipeline.recognize(latin, image) }
                        a.await(); b.await()
                    }
                    row.put("bothAtOnce", lap())
                    out.put(row); latin.close(); korean.close()
                    File(target.filesDir, "mono-timing.json").writeText(out.toString(2))
                }
            }
            instrumentation.finish(Activity.RESULT_OK, Bundle())
        } catch (e: Throwable) {
            instrumentation.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", e.stackTraceToString()) })
        }
    }

    /**
     * The photo loading of the capture screens (decode, rotate, then JPEG at 90 shrunk by .85 until under the
     * limit: 1.5MB for color, 6MB for mono) on the kept original photos, step by step.
     */
    fun load(instrumentation: Instrumentation, target: Context) {
        val out = JSONArray()
        try {
            val originals = File(target.filesDir, "hmi-originals").walkTopDown().filter { it.isFile && it.name.endsWith(".image") }.take(4).toList()
            for (file in originals) for ((limit, maxSide) in listOf(1_500_000 to 3200, 6_000_000 to 4200)) {
                var mark = SystemClock.elapsedRealtime()
                fun lap(): Long { val now = SystemClock.elapsedRealtime(); return (now - mark).also { mark = now } }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
                val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })!!
                val decode = lap()
                val rotation = androidx.exifinterface.media.ExifInterface(file.path).rotationDegrees
                val image = android.graphics.Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height,
                    android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }, true)
                val rotate = lap()
                var current = image; var rounds = 0; var bytes: ByteArray
                do {
                    bytes = java.io.ByteArrayOutputStream().use { o -> current.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, o); o.toByteArray() }
                    rounds++
                    if (bytes.size > limit) current = android.graphics.Bitmap.createScaledBitmap(current,
                        (current.width * .85f).toInt().coerceAtLeast(1), (current.height * .85f).toInt().coerceAtLeast(1), true)
                } while (bytes.size > limit)
                val compress = lap()
                out.put(JSONObject().put("file", file.parentFile!!.name.take(8)).put("limit", limit).put("size", "${bounds.outWidth}x${bounds.outHeight}")
                    .put("rotation", rotation).put("decodeMs", decode).put("rotateMs", rotate).put("compressMs", compress).put("rounds", rounds).put("bytes", bytes.size))
                File(target.filesDir, "mono-timing.json").writeText(out.toString(1))
            }
            instrumentation.finish(Activity.RESULT_OK, Bundle())
        } catch (e: Throwable) {
            instrumentation.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", e.stackTraceToString()) })
        }
    }

    fun run(instrumentation: Instrumentation, target: Context, limit: Int, skip: Set<String>) {
        val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        val report = JSONArray()
        try {
            val photos = File(target.filesDir, "cp14").listFiles { f -> f.isFile && f.name.endsWith(".jpg") }
                .orEmpty().sortedByDescending { it.lastModified() }.filter { f -> photoFilter == null || f.name.contains(photoFilter!!) }.take(limit)
            runBlocking {
                for (file in photos) {
                    val decodeStart = SystemClock.elapsedRealtime()
                    val image = BitmapFactory.decodeFile(file.absolutePath) ?: continue
                    val decodeMs = SystemClock.elapsedRealtime() - decodeStart
                    val runs = JSONArray()
                    var page = Cp14TableReader.INJECTION
                    val start = SystemClock.elapsedRealtime()
                    for (attempt in 0..1) {
                        val ocr = MonoTableOcr(image, page, Cp14TableReader.labelsFor(page).keys, target, skip)
                        val runStart = SystemClock.elapsedRealtime()
                        ocr.run(latin, korean, alive = { !ocr.wrongPage })
                        val decideStart = SystemClock.elapsedRealtime()
                        val decided = if (ocr.wrongPage) 0 else ocr.decideAll().size
                        runs.put(JSONObject().put("page", page).put("wrongPage", ocr.wrongPage)
                            .put("runMs", decideStart - runStart).put("decideMs", SystemClock.elapsedRealtime() - decideStart)
                            .put("filled", decided)
                            .put("values", if (ocr.wrongPage) JSONObject() else JSONObject(ocr.decideAll().mapValues { (_, d) -> d.value ?: ("?" + d.cell.value) }))
                            .put("laps", JSONArray(ocr.log.lines().filter { it.startsWith("[시간") || it.startsWith("[칸 픽셀]") }))
                            .put("cells", if (ocr.wrongPage || !cells) JSONArray() else cellParts(image, ocr, latin)))
                        val other = ocr.suggestedPage
                        if (!ocr.wrongPage || other == null || other == page) break
                        page = other
                    }
                    report.put(JSONObject().put("photo", file.name).put("detectorChecks", checks).put("detectorMismatches", JSONArray(mismatches)).put("width", image.width).put("height", image.height)
                        .put("decodeMs", decodeMs).put("totalMs", SystemClock.elapsedRealtime() - start).put("runs", runs))
                    image.recycle()
                    File(target.filesDir, "mono-timing.json").writeText(report.toString(2))
                    instrumentation.sendStatus(0, Bundle().apply { putString("stream", "${file.name} done\n") })
                }
            }
            instrumentation.finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "Saved mono-timing.json\n") })
        } catch (e: Throwable) {
            instrumentation.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", e.stackTraceToString()) })
        } finally {
            latin.close(); korean.close()
        }
    }
}
