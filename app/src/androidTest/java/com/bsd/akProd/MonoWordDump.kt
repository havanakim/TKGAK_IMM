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
 * Runs the app's mono OCR (MonoTableOcr) on assets/holding1120 photos and compares with the
 * photo truth in assets/holding1120/truth.json. Never writes to DB.
 */
object MonoWordDump {
    fun run(runner: Instrumentation, assets: Context, target: Context, only: String? = null, skip: Set<String> = emptySet()) {
        val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        val report = JSONObject()
        val failures = mutableListOf<String>()
        try {
            val truth = JSONObject(assets.assets.open("holding1120/truth.json").bufferedReader().readText())
            JSONObject(assets.assets.open("metering1120/truth.json").bufferedReader().readText()).let { m -> m.keys().forEach { truth.put(it, m.get(it)) } }
            JSONObject(assets.assets.open("miracon1120/truth.json").bufferedReader().readText()).let { m -> m.keys().forEach { truth.put(it, m.get(it)) } }
            JSONObject(assets.assets.open("pbmeter1130/truth.json").bufferedReader().readText()).let { m -> m.keys().forEach { truth.put(it, m.get(it)) } }
            JSONObject(assets.assets.open("pbfive1130/truth.json").bufferedReader().readText()).let { m -> m.keys().forEach { truth.put(it, m.get(it)) } }
            JSONObject(assets.assets.open("pbinjection1127/truth.json").bufferedReader().readText()).let { m -> m.keys().forEach { truth.put(it, m.get(it)) } }
            JSONObject(assets.assets.open("pbmiracon1127/truth.json").bufferedReader().readText()).let { m -> m.keys().forEach { truth.put(it, m.get(it)) } }
            runBlocking {
                val photos = assets.assets.list("holding1120").orEmpty().filter { it.endsWith(".jpg") }.sorted().map { "holding1120/$it" } +
                    assets.assets.list("positions").orEmpty().sorted().map { "positions/$it" } +
                    assets.assets.list("metering1120").orEmpty().filter { it.endsWith(".jpg") }.sorted().map { "metering1120/$it" } +
                    assets.assets.list("miracon1120").orEmpty().filter { it.endsWith(".jpg") }.sorted().map { "miracon1120/$it" } +
                    // PB 6호기 (SPE-150) MIRACON-I 계량·배압 photos, read as the PB 계량/배압 menu reads them.
                    assets.assets.list("pbmiracon1127").orEmpty().filter { it.endsWith(".jpg") }.sorted().map { "pbmiracon1127/$it" } +
                    // PB 6호기 MIRACON-I 사출 및 보압 photos, read as the PB 사출/보압 menu reads them.
                    assets.assets.list("pbinjection1127").orEmpty().filter { it.endsWith(".jpg") }.sorted().map { "pbinjection1127/$it" } +
                    // PBI-IMM-02 HYUNDAI 5-stage 사출 및 보압, read as the PB 사출/보압 menu reads it.
                    assets.assets.list("pbfive1130").orEmpty().filter { it.endsWith(".jpg") }.sorted().map { "pbfive1130/$it" } +
                    // PBI-IMM-02 HYUNDAI 계량·배압 S5~S1, read as the PB 계량/배압 menu reads it.
                    assets.assets.list("pbmeter1130").orEmpty().filter { it.endsWith(".jpg") }.sorted().map { "pbmeter1130/$it" } +
                    // PBI-IMM-02 HYUNDAI 온도 설정: 현재 온도 NH, H4~H1 for the PB journal's 사출부 온도.
                    assets.assets.list("pbtemp1130").orEmpty().filter { it.endsWith(".jpg") }.sorted().map { "pbtemp1130/$it" }
                val temperatureTruth = JSONObject(assets.assets.open("pbtemp1130/truth.json").bufferedReader().readText())
                for (path in photos.filter { only == null || it.contains(only) }) {
                    val name = path.substringAfter("/")
                    if (path.startsWith("pbtemp1130")) {
                        val decoded = assets.assets.open(path).use { BitmapFactory.decodeStream(it)!! }
                        val rotation = assets.assets.open(path).use { androidx.exifinterface.media.ExifInterface(it).rotationDegrees }
                        val image = if (rotation == 0) decoded else android.graphics.Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height,
                            android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }, true).also { decoded.recycle() }
                        // The app reads a temperature photo only when the 사출 table reader finds no cell on it.
                        val table = MonoTableOcr(image, Cp14TableReader.INJECTION, Cp14TableReader.labelsFor(Cp14TableReader.INJECTION).keys, skip = skip)
                        table.run(latin, korean, alive = { !table.wrongPage })
                        if (table.candidates.isNotEmpty()) failures.add("$name 온도 화면인데 사출 칸 후보가 나옴: ${table.candidates.keys}")
                        val temperature = TemperatureOcr(image)
                        val read = temperature.read(latin)
                        val want = temperatureTruth.getJSONObject(name)
                        for (key in TemperatureReader.keys) {
                            val actual = read[key]
                            if (actual != want.optString(key)) failures.add("$name $key expected=${want.optString(key)} actual=$actual")
                        }
                        report.put(name, JSONObject().put("temperature", JSONObject(read)).put("log", temperature.log.toString()))
                        File(target.filesDir, "mono-word-dump.json").writeText(report.toString(1))
                        image.recycle()
                        runner.sendStatus(0, Bundle().apply { putString("stream", "$name done\n") })
                        continue
                    }
                    val page = when {
                        path.startsWith("metering1120") -> Cp14TableReader.METERING
                        path.startsWith("miracon1120") || path.startsWith("pbmiracon1127") -> Cp14TableReader.MIRACON
                        path.startsWith("pbinjection1127") -> Cp14TableReader.MIRACON_INJECTION
                        path.startsWith("pbmeter1130") -> Cp14TableReader.PB_METERING
                        else -> Cp14TableReader.INJECTION
                    }
                    val decoded = assets.assets.open(path).use { BitmapFactory.decodeStream(it)!! }
                    val rotation = assets.assets.open(path).use { androidx.exifinterface.media.ExifInterface(it).rotationDegrees }
                    val image = if (rotation == 0) decoded else android.graphics.Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height,
                        android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }, true).also { decoded.recycle() }
                    val ocr = MonoTableOcr(image, page, Cp14TableReader.labelsFor(page).keys, skip = skip)
                    ocr.run(latin, korean)
                    val decisions = ocr.decideAll()
                    val values = JSONObject()
                    val expected = truth.optJSONObject(name) ?: truth.getJSONObject(path.substringBefore("/") + "/*")
                    for (key in Cp14TableReader.labelsFor(page).keys) {
                        val decision = decisions[key]
                        val actual = decision?.value
                        values.put(key, JSONObject().put("value", actual ?: JSONObject.NULL)
                            .put("candidates", ocr.candidates[key]?.keys?.joinToString() ?: "")
                            .put("conflict", decision?.conflict?.joinToString() ?: ""))
                        val want = expected.optString(key)
                        if (actual != want) failures.add("$name $key expected=$want actual=$actual candidates=${ocr.candidates[key]?.keys}")
                    }
                    // Cells the registration screen would mark "move the cursor and add a photo".
                    val blankCursor = ocr.cursorCells.filter { it in Cp14TableReader.labelsFor(page) && decisions[it]?.value == null }
                    if (blankCursor.isNotEmpty()) runner.sendStatus(0, Bundle().apply { putString("stream", "$name 커서 칸 재촬영 안내: ${blankCursor.joinToString()}\n") })
                    report.put(name, JSONObject().put("headers", ocr.anchors.values.joinToString { "%s@%.4f,%.4f,%.4f,%.4f".format(it.text, it.left, it.top, it.right, it.bottom) })
                        .put("values", values).put("log", ocr.log.toString()))
                    // PB 사출 has two screens: read on the other one, the photo must be recognised as this one.
                    if (path.startsWith("pbinjection1127") || path.startsWith("pbfive1130") || path.startsWith("pbmeter1130") || path.startsWith("pbmiracon1127")) {
                        val other = when (page) {
                            Cp14TableReader.INJECTION -> Cp14TableReader.MIRACON_INJECTION
                            Cp14TableReader.MIRACON_INJECTION -> Cp14TableReader.INJECTION
                            Cp14TableReader.PB_METERING -> Cp14TableReader.MIRACON
                            else -> Cp14TableReader.PB_METERING
                        }
                        val probe = MonoTableOcr(image, other, Cp14TableReader.labelsFor(other).keys, skip = skip)
                        probe.run(latin, korean, alive = { !probe.wrongPage })
                        // In the PB 계량 menu the app maps the S5~S1 screen it suggests (METERING) to PB_METERING.
                        val suggested = if (page == Cp14TableReader.PB_METERING && probe.suggestedPage == Cp14TableReader.METERING) page else probe.suggestedPage
                        if (!probe.wrongPage || suggested != page)
                            failures.add("$name 화면 자동 인식 실패: $other 에서 wrongPage=${probe.wrongPage} suggested=${probe.suggestedPage}")
                    }
                    image.recycle()
                    File(target.filesDir, "mono-word-dump.json").writeText(report.toString(1))
                    runner.sendStatus(0, Bundle().apply { putString("stream", "$name done\n") })
                }
            }
            val summary = if (failures.isEmpty()) "All fields match photo truth\n" else failures.joinToString("\n", postfix = "\n")
            runner.finish(if (failures.isEmpty()) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                Bundle().apply { putString("stream", summary) })
        } catch (e: Throwable) {
            runner.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", e.stackTraceToString()) })
        } finally { latin.close(); korean.close() }
    }
}
