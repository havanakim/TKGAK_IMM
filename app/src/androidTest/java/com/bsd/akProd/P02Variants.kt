package com.bsd.akProd

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File

/** Diagnostic: the PBI-IMM-02 사출 photo re-encoded and scaled, as other phones and messengers deliver it. */
object P02Variants {
    fun run(runner: Instrumentation, assets: Context, target: Context, photo: String) {
        val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        val out = StringBuilder()
        try {
            runBlocking {
                val base = assets.assets.open(photo).use { BitmapFactory.decodeStream(it)!! }
                out.append("base ${base.width}x${base.height}\n")
                fun jpeg(b: Bitmap, q: Int): Bitmap { val bytes = ByteArrayOutputStream().use { b.compress(Bitmap.CompressFormat.JPEG, q, it); it.toByteArray() }; return BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                val variants = listOf<Pair<String, () -> Bitmap>>(
                    "q90" to { jpeg(base, 90) }, "q95" to { jpeg(base, 95) }, "q80" to { jpeg(base, 80) }, "q70" to { jpeg(base, 70) },
                    "s0.9" to { Bitmap.createScaledBitmap(base, base.width * 9 / 10, base.height * 9 / 10, true) },
                    "s0.75" to { Bitmap.createScaledBitmap(base, base.width * 3 / 4, base.height * 3 / 4, true) },
                    "s0.5" to { Bitmap.createScaledBitmap(base, base.width / 2, base.height / 2, true) },
                    "1500" to { jpeg(Bitmap.createScaledBitmap(base, 1500, 1500 * base.height / base.width, true), 85) })
                for ((name, make) in variants) {
                    val image = make()
                    val ocr = MonoTableOcr(image, Cp14TableReader.INJECTION, Cp14TableReader.labelsFor(Cp14TableReader.INJECTION).keys, target)
                    ocr.run(latin, korean)
                    val d = ocr.decideAll()
                    val line = "$name ${image.width}x${image.height} HT1=${d["HT1"]?.value} cand=${ocr.candidates["HT1"]?.keys} HP1=${d["HP1"]?.value} " +
                        "wrong=" + mapOf("HT5" to "0", "HT4" to "0", "HT3" to "0", "HT2" to "0", "HT1" to "20", "HP1" to "40", "HP2" to "0").filter { (k, v) -> d[k]?.value != null && d[k]?.value != v }.keys
                    out.append(line + "\n")
                    File(target.filesDir, "p02-$name.log").writeText(ocr.log.toString())
                    runner.sendStatus(0, Bundle().apply { putString("stream", line + "\n") })
                    image.recycle()
                }
            }
            runner.finish(Activity.RESULT_OK, Bundle().apply { putString("stream", out.toString()) })
        } catch (e: Throwable) {
            runner.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", e.stackTraceToString()) })
        } finally { latin.close(); korean.close() }
    }
}
