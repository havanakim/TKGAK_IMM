package com.bsd.akProd

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File

/**
 * 온도(c)/(m) on real photos: every photo of assets/<folder> read by [TemperatureOcr] as the capture screen does,
 * compared with truth.json ({"photo.jpg": {"color": bool, "values": {key: value}}}). Run with -e temperature <folder>.
 */
object TemperaturePhotoCheck {
    fun run(test: Instrumentation, assets: Context, target: Context, folder: String) {
        val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        val truth = JSONObject(assets.assets.open("$folder/truth.json").bufferedReader().use { it.readText() })
        val report = StringBuilder()
        val failures = mutableListOf<String>()
        try {
            runBlocking {
                for (name in truth.keys()) {
                    val entry = truth.getJSONObject(name)
                    // Older folders (pbtemp1130) hold mono heater values directly: {"photo.jpg": {"NH": …}}.
                    if (!entry.has("values")) {
                        val values = JSONObject(entry.toString())
                        entry.keys().asSequence().toList().forEach { entry.remove(it) }
                        entry.put("color", false).put("values", values)
                    }
                    val color = entry.optBoolean("color")
                    val path = "$folder/$name"
                    val decoded = assets.assets.open(path).use { checkNotNull(BitmapFactory.decodeStream(it)) }
                    val rotation = assets.assets.open(path).use { ExifInterface(it).rotationDegrees }
                    val image = if (rotation == 0) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height,
                        Matrix().apply { postRotate(rotation.toFloat()) }, true)
                    val ocr = TemperatureOcr(image, color)
                    ocr.onZeroCheck = { key, cell -> File(target.filesDir, "temperature-zero-${name.substringBefore('.')}-$key.png")
                        .outputStream().use { cell.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                    val read = ocr.read(latin, korean = if (color) null else korean)
                    report.append("== $name (${if (color) "컬러" else "모노"})\n").append(ocr.log)
                    if (color) {
                        // Words of the table area (original photo), to see what a missed cell was read as.
                        val text = LcdOcrPipeline.recognize(latin, image)
                        // The cell boxes re-read when missed, saved as PNGs to look at.
                        val all = text.textBlocks.flatMap { b -> b.lines.flatMap { it.elements } }.mapNotNull { e ->
                            e.boundingBox?.let { r -> Cp14TableReader.Word(e.text, r.left.toFloat() / image.width, r.top.toFloat() / image.height,
                                r.right.toFloat() / image.width, r.bottom.toFloat() / image.height) }
                        }
                        ColorTemperatureReader.cellBoxes(all).forEach { (key, b) ->
                            val l = (b.left * image.width).toInt(); val t = (b.top * image.height).toInt()
                            val crop = Bitmap.createBitmap(image, l, t, (b.right * image.width).toInt() - l, (b.bottom * image.height).toInt() - t)
                            File(target.filesDir, "temperature-cell-$key.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                        text.textBlocks.flatMap { b -> b.lines.flatMap { it.elements } }.mapNotNull { e ->
                            e.boundingBox?.let { r -> Triple(e.text, r.exactCenterX() / image.width, r.exactCenterY() / image.height) to r }
                        }.filter { (t, _) -> t.third in 0.36f..0.52f }.sortedWith(compareBy({ (it.first.third * 50).toInt() }, { it.first.second }))
                            .forEach { (t, r) -> report.append("  [단어] '%s' x=%.3f y=%.3f h=%.3f\n".format(t.first, t.second, t.third, r.height().toFloat() / image.height)) }
                    }
                    if (!color) {
                        // Heater headers and numbers as read on the original, to see what a missed cell was read as.
                        val text = LcdOcrPipeline.recognize(latin, image)
                        val all = text.textBlocks.flatMap { b -> b.lines.flatMap { it.elements } }.mapNotNull { e ->
                            e.boundingBox?.let { r -> Cp14TableReader.Word(e.text, r.left.toFloat() / image.width, r.top.toFloat() / image.height,
                                r.right.toFloat() / image.width, r.bottom.toFloat() / image.height) }
                        }
                        TemperatureReader.cellBoxes(all).forEach { (key, b) ->
                            val l = (b.left * image.width).toInt(); val t = (b.top * image.height).toInt()
                            val crop = Bitmap.createBitmap(image, l, t, (b.right * image.width).toInt() - l, (b.bottom * image.height).toInt() - t)
                            File(target.filesDir, "temperature-cell-${name.substringBefore('.')}-$key.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                        text.textBlocks.flatMap { b -> b.lines.flatMap { it.elements } }.mapNotNull { e ->
                            e.boundingBox?.let { r -> e.text to r }
                        }.filter { (t, _) -> t.trim().matches(Regex("[0-9OoBSIl|]{2,4}|N[HN]|[HN][1-4Il|]")) }
                            .sortedWith(compareBy({ (it.second.exactCenterY() / image.height * 50).toInt() }, { it.second.exactCenterX() }))
                            .forEach { (t, r) -> report.append("  [단어] '%s' x=%.3f y=%.3f h=%.3f\n".format(t,
                                r.exactCenterX() / image.width, r.exactCenterY() / image.height, r.height().toFloat() / image.height)) }
                    }
                    val expected = entry.getJSONObject("values")
                    for (key in expected.keys()) {
                        if (read[key] != expected.getString(key)) failures += "$name $key expected=${expected.getString(key)} actual=${read[key]}"
                    }
                }
            }
            val text = report.append("\n실패 ${failures.size}건\n").append(failures.joinToString("\n")).toString()
            File(target.filesDir, "temperature-photo-check.txt").writeText(text)
            test.finish(if (failures.isEmpty()) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                Bundle().apply { putString("stream", text + "\n") })
        } catch (e: Throwable) {
            test.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", report.toString() + e.stackTraceToString()) })
        }
    }
}
