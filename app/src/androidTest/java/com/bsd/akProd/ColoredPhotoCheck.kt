package com.bsd.akProd

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Bundle
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File

/**
 * Reads assets/<folder> color HMI photos exactly as the color menu (Cp3Activity) does — [ColoredHmiOcr.read] alone —
 * and compares with <folder>/truth.json ("page" plus every cell shown). A blank is reported; a wrong value fails.
 */
object ColoredPhotoCheck {
    fun run(test: Instrumentation, assets: Context, target: Context, folder: String) {
        val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val report = JSONObject(); val wrong = mutableListOf<String>(); val blank = mutableListOf<String>()
        try {
            val truth = JSONObject(assets.assets.open("$folder/truth.json").bufferedReader().readText())
            runBlocking {
                for (name in truth.keys().asSequence().toList().sorted()) {
                    val want = truth.getJSONObject(name); val page = want.getString("page")
                    val path = "$folder/$name"
                    val decoded = assets.assets.open(path).use { BitmapFactory.decodeStream(it)!! }
                    val rotation = assets.assets.open(path).use { androidx.exifinterface.media.ExifInterface(it).rotationDegrees }
                    val image = if (rotation == 0) decoded else android.graphics.Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height,
                        android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }, true).also { decoded.recycle() }
                    val result = ColoredHmiOcr.read(image, page, korean, latin)
                    val values = result.values.filterKeys { it !in Cp3TableReader.disabledFor(page) }
                    want.keys().asSequence().filter { it != "page" }.forEach { key ->
                        val actual = values[key]
                        if (actual == null) blank.add("$name $key expected=${want.getString(key)} blank")
                        else if (actual != want.getString(key)) wrong.add("$name $key expected=${want.getString(key)} actual=$actual")
                    }
                    values.keys.filter { !want.has(it) }.forEach { wrong.add("$name $it not on screen actual=${values[it]}") }
                    val filled = want.keys().asSequence().count { it != "page" && values[it] == want.optString(it) }
                    report.put(name, JSONObject().put("values", JSONObject(values)).put("review", result.review.joinToString()).put("details", result.details))
                    File(target.filesDir, "colored-photo-check.json").writeText(report.toString(1))
                    image.recycle()
                    test.sendStatus(0, Bundle().apply { putString("stream", "$name $filled/${want.length() - 1} correct\n") })
                }
            }
            val summary = (wrong.map { "WRONG $it" } + blank).joinToString("\n", postfix = "\n")
            test.finish(if (wrong.isEmpty()) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply { putString("stream", summary) })
        } catch (e: Throwable) {
            test.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", e.stackTraceToString()) })
        } finally { korean.close(); latin.close() }
    }
}
