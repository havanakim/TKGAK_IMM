package com.bsd.akProd

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * HMI 온도 화면 수치 추출, opened from the journal's HMI menu as 온도(c) (colored screen) or 온도(m) (HYUNDAI mono
 * 온도 설정 screen). A photo of the screen fills the 현재 온도 of NH, H4~H1 and the oil (Oil / 작동유); the values are
 * checked and corrected here, then handed back to the journal form ([VALUES]) for its 사출부 온도 and 유온온도.
 */
class TemperatureCaptureActivity : AppCompatActivity() {
    private val color get() = intent.getStringExtra("screenType") == COLOR
    private val latin by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val korean by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }
    private lateinit var preview: CaptureRegionView
    private lateinit var status: TextView
    private val inputs = linkedMapOf<String, EditText>()
    private var cameraUri: Uri? = null
    private var busy = false
    /** The photo as taken or picked, kept as "<name>.original" beside [photoPreview] until 일지에 반영 archives it. */
    private var photoPreview: File? = null

    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) cameraUri?.let(::loadPhoto)
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(::loadPhoto) }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera() else status.text = "카메라 권한을 허용하거나 사진 선택을 이용하세요."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The text models load now, while the camera is being opened, instead of on the first photo.
        lifecycleScope.launch {
            val blank = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                runCatching { LcdOcrPipeline.recognize(latin, blank) }
                if (!color) runCatching { LcdOcrPipeline.recognize(korean, blank) }
            } finally {
                blank.recycle()
            }
        }
        val padding = dp(16)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, padding)
        }
        // Like the other HMI capture screens: on a wide screen the photo on the left, the read values on the right.
        val layout = CaptureRegistrationLayout(this, panel)
        panel.addView(TextView(this).apply {
            text = "${if (color) "온도(c)" else "온도(m)"} · 수치 추출 (v${BuildConfig.VERSION_NAME})"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        })
        val machine = intent.getStringExtra(CpvcJournalActivity.MACHINE_NO).orEmpty()
        panel.addView(TextView(this).apply {
            text = listOfNotNull(machine.takeIf(String::isNotBlank)?.let { "${it}호기" },
                if (color) "컬러 HMI 온도 화면: 현재온도 줄(Nozzle·H4~H1·Oil 위)을 읽습니다. Oil → 유온온도"
                else "현대 온도 설정 화면: 히터 현재·설정 온도와 작동유 현재 온도를 읽습니다. 작동유 → 유온온도").joinToString(" · ")
            textSize = 14f
            setPadding(0, dp(4), 0, dp(8))
        })
        val photoRow = LinearLayout(this).apply { panel.addView(this) }
        fun button(title: String, row: LinearLayout, click: () -> Unit) = Button(this).apply {
            text = title
            isAllCaps = false
            setOnClickListener { if (!busy) click() }
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        }
        button("촬영", photoRow) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchCamera()
            } else permission.launch(Manifest.permission.CAMERA)
        }
        button("사진 선택", photoRow) { gallery.launch("image/*") }
        status = TextView(this).apply {
            text = "온도 화면을 촬영하거나 사진을 선택하세요."
            textSize = 14f
            setPadding(0, dp(8), 0, dp(8))
            panel.addView(this)
        }
        preview = CaptureRegionView(this).apply {
            isEnabled = false
            contentDescription = "온도 화면 사진"
            layout.addPreview(this)
        }
        val grid = LinearLayout(this).apply {
            setPadding(0, dp(12), 0, dp(4))
            panel.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        fun field(row: LinearLayout, key: String?, title: String) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                row.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
            }
            if (key == null) return
            cell.addView(TextView(this).apply {
                text = title
                textSize = 12f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
            })
            inputs[key] = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                gravity = Gravity.CENTER
                textSize = 16f
                hint = "—"
                cell.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
        }
        // 현재 온도 → the journal's 실측값 row (this shift's journal); 설정온도 (colored screen) → its s.p row.
        panel.addView(TextView(this).apply { text = "현재 온도 → 일지 실측값"; textSize = 13f; setPadding(0, dp(12), 0, 0) },
            panel.indexOfChild(grid))
        for ((key, title) in labels) field(grid, key, title)
        run {
            panel.addView(TextView(this).apply { text = "설정온도 → 일지 s.p 행"; textSize = 13f; setPadding(0, dp(8), 0, 0) })
            val setGrid = LinearLayout(this).apply { panel.addView(this, LinearLayout.LayoutParams(-1, -2)) }
            for (key in TemperatureReader.keys) field(setGrid, ColorTemperatureReader.SET_POINT + key, labels.getValue(key))
            field(setGrid, null, "")
        }
        val actions = LinearLayout(this).apply {
            setPadding(0, dp(12), 0, 0)
            panel.addView(this)
        }
        FieldGrid.chainNext(inputs.values.toList())
        // Same labels and order as the HMI capture screens: 일지에 반영 on the left, 닫기 on the right.
        button("일지에 반영", actions) { applyToJournal() }
        button("닫기", actions) { finish() }
        savedInstanceState?.getString("values")?.let { saved ->
            val values = JSONObject(saved)
            inputs.forEach { (key, input) -> input.setText(values.optString(key)) }
        }
        cameraUri = savedInstanceState?.getString("cameraUri")?.let(Uri::parse)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("values", JSONObject().apply { inputs.forEach { (k, v) -> put(k, v.text.toString()) } }.toString())
        cameraUri?.let { outState.putString("cameraUri", it.toString()) }
        super.onSaveInstanceState(outState)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun title(key: String) = if (key.startsWith(ColorTemperatureReader.SET_POINT))
        labels.getValue(key.removePrefix(ColorTemperatureReader.SET_POINT)) + " 설정" else labels.getValue(key)

    private fun launchCamera() {
        runCatching {
            val dir = File(cacheDir, "injection").apply { mkdirs() }
            cameraUri = FileProvider.getUriForFile(this, "$packageName.injection.photos",
                File.createTempFile("temperature_camera_", ".jpg", dir))
            camera.launch(cameraUri!!)
        }.onFailure { status.text = "카메라를 실행할 수 없습니다. 사진 선택을 이용하세요." }
    }

    private fun loadPhoto(uri: Uri) {
        busy = true
        status.text = "온도 화면을 읽는 중…"
        lifecycleScope.launch {
            var image: Bitmap? = null
            try {
                // The original is copied while the photo is decoded.
                val kept = async(Dispatchers.IO) { keepOriginal(uri) }
                image = withContext(Dispatchers.IO) { decode(uri) }
                kept.await()
                preview.bitmap = image
                val read = TemperatureOcr(image, color).read(latin, korean = if (color) null else korean)
                if (read.isEmpty()) {
                    status.text = "온도 화면의 ${if (color) "Nozzle·H4~H1·Oil" else "NH·H4~H1"} 머리글이나 현재 온도를 찾지 못했습니다. " +
                        "표가 화면 가운데 오도록 다시 촬영하거나 값을 직접 입력하세요."
                    return@launch
                }
                read.forEach { (key, value) ->
                    inputs[key]?.apply {
                        setText(value)
                        setTextColor(HMI_INK)
                    }
                }
                val missing = inputs.keys.filter { it !in read }.map(::title)
                status.text = "온도 ${read.size}개를 읽었습니다. 사진과 확인한 뒤 '일지에 반영'을 누르세요." +
                    if (missing.isEmpty()) "" else "\n읽지 못한 칸: ${missing.joinToString()} (직접 입력하세요)"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                status.text = error.message ?: "사진을 읽지 못했습니다."
            } finally {
                busy = false
            }
        }
    }

    /** Copies the photo's bytes as the original to keep; a later photo replaces the earlier one. */
    private fun keepOriginal(uri: Uri) {
        photoPreview?.let { CaptureOriginals.originalFor(it).delete() }
        val dir = File(cacheDir, "temperature").apply { mkdirs() }
        val preview = File(dir, "temperature_${System.currentTimeMillis()}.jpg")
        val original = CaptureOriginals.originalFor(preview)
        contentResolver.openInputStream(uri)!!.use { input -> original.outputStream().use { input.copyTo(it) } }
        photoPreview = preview.takeIf { original.length() > 0 }
    }

    /** The photo upright (EXIF) and at most 4200 px on its long side, like the other HMI capture screens. */
    private fun decode(uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "사진을 읽을 수 없습니다." }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4200) sample *= 2
        val decoded = contentResolver.openInputStream(uri)!!.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("사진을 읽을 수 없습니다.")
        val exif = contentResolver.openInputStream(uri)!!.use { ExifInterface(it) }
        val matrix = Matrix().apply {
            postRotate(exif.rotationDegrees.toFloat())
            if (exif.isFlipped) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    }

    private fun applyToJournal() {
        val values = JSONObject()
        for ((key, input) in inputs) {
            val text = input.text.toString().trim()
            if (text.isEmpty()) continue
            val number = Cp14TableReader.number(text)
            if (number == null) {
                input.error = "숫자로 입력하세요."
                input.requestFocus()
                status.text = "${title(key)} 값을 숫자로 입력하세요."
                return
            }
            values.put(key, number)
        }
        if (values.length() == 0) {
            status.text = "반영할 온도가 없습니다. 사진을 읽거나 값을 입력하세요."
            return
        }
        // The photo goes with the journal: archived under a new id and held back, so only the photo the journal
        // finally keeps is uploaded to the photo table, when the journal is uploaded.
        val photoId = photoPreview?.takeIf { CaptureOriginals.originalFor(it).isFile }?.let { preview ->
            runCatching {
                val id = java.util.UUID.randomUUID().toString()
                CaptureOriginals.archive(filesDir, id, listOf(preview), hold = true)
                CaptureOriginals.originalFor(preview).delete()
                id
            }.getOrNull()
        }
        setResult(RESULT_OK, Intent().putExtra(VALUES, values.toString()).putExtra(SCREEN, if (color) "온도(c)" else "온도(m)")
            .apply { if (photoId != null) putExtra(PHOTO_ID, photoId) })
        finish()
    }

    companion object {
        /** Result extra: JSON of journal keys (NH, H4~H1, OIL_TEMP) to the 현재 온도 read or typed. */
        const val VALUES = "temperatureValues"
        /** Result extra: the menu title the values came from, for the journal's status line. */
        const val SCREEN = "temperatureScreen"
        /** Result extra: [CaptureOriginals.KEY] id of the 온도 photo, kept with the journal for 상세조회. */
        const val PHOTO_ID = "temperaturePhotoId"
        const val COLOR = "color"
        const val MONO = "mono"
        private val HMI_INK = Color.rgb(0xE6, 0x51, 0x00)
        private val labels = linkedMapOf("NH" to "노즐(NH)", "H4" to "H4", "H3" to "H3", "H2" to "H2", "H1" to "H1",
            TemperatureReader.OIL to "유온온도")
    }
}
