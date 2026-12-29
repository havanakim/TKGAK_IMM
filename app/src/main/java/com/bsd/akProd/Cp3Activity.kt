package com.bsd.akProd

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

open class Cp3Activity : AppCompatActivity() {
    protected open val registrationPage: String = Cp3TableReader.INJECTION
    private data class Photo(val file: File, val loadedAt: String, var ocr: String = "")

    private val photos = mutableListOf<Photo>()
    private val fields = linkedMapOf<String, EditText>()
    private val absent = linkedMapOf<String, CheckBox>()
    private val editing = mutableListOf<android.view.View>()
    private val korean by lazy {
        TextRecognition.getClient(
            KoreanTextRecognizerOptions.Builder().build()
        )
    }
    private val latin by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private lateinit var body: LinearLayout
    private lateinit var preview: CaptureRegionView
    private lateinit var status: TextView
    private lateinit var saveStatus: TextView
    private lateinit var registrationLayout: CaptureRegistrationLayout
    private lateinit var photoSelector: Spinner
    private lateinit var machine: MachineNoPicker
    private var cameraUri: Uri? = null
    private var requestId = UUID.randomUUID().toString()
    private var capturedAt = ""
    private var busy = false
    private var pending = false
    private var saved = false
    private var restoring = false
    private val recordPage get()=registrationPage
    private fun activeLabels()=Cp3TableReader.labelsFor(recordPage)
    private fun disabledFields()=Cp3TableReader.disabledFor(recordPage)
    private fun selectableLabels()=activeLabels().filterKeys { it !in disabledFields() }
    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) cameraUri?.let(::loadPhoto)
    }
    private val gallery =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(::loadPhoto) }
    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchCamera() else message("카메라 권한을 허용하거나 사진 선택을 이용하세요.")
        }

    private fun now() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }.format(Date())

    @SuppressLint("ResourceType")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(
            20,
            20,
            20,
            20
        )
        }
        registrationLayout = CaptureRegistrationLayout(this, body)
        label((if(recordPage==Cp3TableReader.METERING) "계량·흘림방지(color)" else "사출·보압(color)")+" · 수치 등록 (v${BuildConfig.VERSION_NAME})", 22f)
        label(
            "작업자: ${intent.getStringExtra("empName").orEmpty()} (${
                intent.getStringExtra("empNo").orEmpty()
            })"
        )
        label("전체 사진 또는 좌측/우측 확대 사진을 추가하면 같은 건에 값을 모읍니다. 동일 시점의 설정 화면만 함께 등록하세요.")
        label(if(recordPage==Cp3TableReader.METERING) "계량 1→2→3→4→5: 압력·속도·위치·배압 / 흘림방지1·2: 압력·속도·위치. 표시 없는 배압은 입력할 수 없습니다."
            else "보압 3→2→1: 압력·속도·시간 / 사출 5→4→3→2→1: 압력·속도·시간·위치")
        // 호기 comes with the 공정일지 form; it is asked for only when unknown. The 차수 is numbered by the save itself.
        machine = MachineNoPicker(this, 23500, "CPS", intent.getStringExtra(CpvcJournalActivity.MACHINE_NO), state)
        if (machine.visible) {
            label("사출기 호기")
            body.addView(machine.spinner, LinearLayout.LayoutParams(-1, -2)); editing.add(machine.spinner)
        }
        // Photo buttons as on the 온도 screen: 촬영 and 사진 선택 side by side (up to 5 photos per capture).
        actionRow("촬영" to {
            if (canEdit() && machine.ensureChosen()) {
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED
                ) launchCamera()
                else permission.launch(Manifest.permission.CAMERA)
            }
        }, "사진 선택" to { if (canEdit() && machine.ensureChosen()) gallery.launch("image/*") })
        photoSelector = Spinner(this)
        registrationLayout.addPhotoSelector(photoSelector)
        photoSelector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long
            ) {
                if (!busy) showPhoto(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        preview = CaptureRegionView(this).apply {
            regions.clear(); contentDescription = "CP3 등록 사진과 인식한 수치 위치"
        }
        registrationLayout.addPreview(preview)
        // The photo only shows where values were read; no area is dragged on it.
        preview.isEnabled = false
        status = label("사진을 추가하세요. 사진에서 비어 있는 칸과 숫자 0을 구분합니다.")
        // 계량·흘림방지 is laid out like the HMI itself: the stages across the top, 압력·속도·위치·배압 down the side,
        // then 냉각시간 in the same column widths.
        val table = if (recordPage == Cp3TableReader.METERING) registrationLayout.stageTable(
            Cp3TableReader.meteringStages.associateWith(Cp3TableReader::stageName), Cp3TableReader.meteringRows
        ) else null
        val coolTable = table?.let {
            registrationLayout.stageTable(
                mapOf(Cp3TableReader.COOL to Cp3TableReader.stageName(Cp3TableReader.COOL)),
                mapOf("TIME" to activeLabels().getValue(Cp3TableReader.COOL_TIME).substringAfter(" · ")), it.slots
            )
        }
        val tableCells = table?.cells.orEmpty() + coolTable?.cells.orEmpty()
        Cp3TableReader.groupsFor(recordPage).forEach { stage ->
            val grid = if (table == null) registrationLayout.fieldGrid(Cp3TableReader.stageName(stage)) else null
            activeLabels().filterKeys { it.startsWith(stage + "_") }
                .forEach { (key, title) ->
                    val cell = grid?.cell(title.substringAfter(" · ")) ?: tableCells.getValue(key)
                    val input = EditText(this).apply {
                        id = 21000 + fields.size; isSingleLine = true
                        inputType =
                            android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                        hint = "입력"; textSize = 15f; gravity = android.view.Gravity.CENTER
                        contentDescription = title
                    }
                    InputBox.style(input)
                    fields[key] = input; cell.addView(input, LinearLayout.LayoutParams(-1, -2))
                    if(key in disabledFields()) { input.isEnabled=false; input.hint="해당없음"; if (table != null) input.textSize = 11f }
                    else editing.add(input)
                    input.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(
                            s: CharSequence?,
                            start: Int,
                            count: Int,
                            after: Int
                        ) {
                        }

                        override fun onTextChanged(
                            s: CharSequence?,
                            start: Int,
                            before: Int,
                            count: Int
                        ) {
                        }

                        override fun afterTextChanged(s: Editable?) = markInput(key)
                    })
                    if (key in Cp3TableReader.blankAllowed && key !in disabledFields()) {
                        val check = CheckBox(this).apply {
                            id = 22000 + absent.size; text = "표시없음"; textSize = 12f
                            contentDescription = "사진에서 표시 없음 (0과 다름)"
                        }
                        absent[key] = check; cell.addView(check); editing.add(check)
                        check.setOnCheckedChangeListener { _, checked ->
                            if (checked) {
                                input.setText(""); input.error = null
                            }
                            input.isEnabled = !checked && !pending && !saved && !busy
                            markInput(key)
                        }
                    }
                }
        }
        // Stages with the same items share one title line.
        registrationLayout.compactTitles()
        // The keyboard's 다음 goes to the next cell beside it, in screen order.
        FieldGrid.chainNext(if (table == null) fields.values.toList() else tableCells.keys.map(fields::getValue))
        // Bottom buttons side by side: 일지에 반영 on the left, 닫기 on the right. A new capture starts by closing
        // this screen and opening it again.
        actionRow("일지에 반영" to { save() }, "닫기" to { finish() })
        saveStatus = label("서버에는 수치만 등록합니다. 000·000.0은 숫자 0이며, 빈 항목은 null로 등록합니다.")
        // Both text models load now, while the camera is being opened, instead of on the first photo.
        lifecycleScope.launch {
            val blank = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                runCatching { LcdOcrPipeline.recognize(korean, blank) }; runCatching { LcdOcrPipeline.recognize(latin, blank) }
            } finally {
                blank.recycle()
            }
        }
        requestId = state?.getString("requestId") ?: requestId
        capturedAt = state?.getString("capturedAt").orEmpty()
        pending = state?.getBoolean("pending") ?: false
        saved = state?.getBoolean("saved") ?: false
        cameraUri = state?.getString("cameraUri")?.let(Uri::parse)
        state?.getString("photos")?.let { serialized ->
            val array = JSONArray(serialized)
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i);
                val file = File(item.getString("file"))
                if (file.isFile) photos.add(
                    Photo(
                        file,
                        item.getString("loadedAt"),
                        item.optString("ocr")
                    )
                )
            }
        }
        if (state == null && CapturePendingArchive.archiveActive(
                this,
                "cp3_pending",
                draftKey()
            )
        ) message("이전 미확인 자료는 보관함으로 옮겼습니다.")
        updatePhotoSelector()
        status.text = when {
            saved -> "등록 완료"; pending -> "등록 결과를 확인하지 못했습니다. 공정일지의 HMI 추출 조회에서 확인한 뒤, 없을 때만 다시 등록하세요."; else -> "사진 ${photos.size}장 · 인식값을 확인하세요."
        }
    }

    override fun onPostCreate(state: Bundle?) {
        super.onPostCreate(state); setBusy(false)
    }

    private fun label(value: String, size: Float = 16f) =
        TextView(this).apply { text = value; textSize = size; body.addView(this) }

    private fun message(value: String) {
        Toast.makeText(this, value, Toast.LENGTH_LONG).show()
    }

    private fun actionRow(vararg actions: Pair<String, () -> Unit>) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.forEach { (title, action) ->
            row.addView(Button(this).apply {
                text = title; isAllCaps = false; textSize = 14f
                setOnClickListener { if (!busy) action() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
        body.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun canEdit(): Boolean {
        if (pending || saved) {
            message("등록 결과를 재확인하거나 화면을 닫고 다시 여세요."); return false
        }
        return !busy
    }

    /** Yellow while [key]'s box is empty after a photo was read; white once it has a value. */
    private fun markInput(key: String) {
        val input = fields[key] ?: return
        InputBox.mark(input, highlight = photos.isNotEmpty(),
            notApplicable = key in disabledFields() || absent[key]?.isChecked == true)
    }

    private fun setBusy(value: Boolean) {
        fields.keys.forEach(::markInput)
        busy = value
        editing.forEach { it.isEnabled = !value && !pending && !saved }
        absent.forEach { (key, check) -> if (check.isChecked) fields[key]?.isEnabled = false }
        photoSelector.isEnabled = !value
    }

    private fun launchCamera() {
        runCatching {
            val dir = File(cacheDir, "injection").apply { mkdirs() }
            cameraUri = FileProvider.getUriForFile(
                this,
                "$packageName.injection.photos",
                File.createTempFile("cp3_camera_", ".jpg", dir)
            )
            camera.launch(cameraUri!!)
        }.onFailure { message("카메라를 실행할 수 없습니다. 사진 선택을 이용하세요.") }
    }


    private fun updatePhotoSelector(selected: Int = photos.lastIndex) {
        photoSelector.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            photos.mapIndexed { index, photo -> "사진 ${index + 1} · ${photo.loadedAt}" })
        if (photos.isNotEmpty()) {
            val index = selected.coerceIn(0, photos.lastIndex)
            photoSelector.setSelection(index); showPhoto(index)
        } else {
            preview.bitmap = null; preview.regions.clear(); preview.invalidate()
        }
    }

    private fun showPhoto(index: Int) {
        if (index !in photos.indices) return
        preview.bitmap = BitmapFactory.decodeFile(photos[index].file.absolutePath)
        preview.regions.clear(); preview.invalidate()
    }

    private fun loadPhoto(uri: Uri) {
        if (!canEdit()) return
        if (photos.size >= 5) {
            message("한 건당 최대 5장입니다."); return
        }
        setBusy(true)
        val loaded = now()
        lifecycleScope.launch {
            try {
                val image = withContext(Dispatchers.IO) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri)!!
                        .use { BitmapFactory.decodeStream(it, null, bounds) }
                    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "사진을 읽을 수 없습니다." }
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 3200) sample *= 2
                    val decoded = contentResolver.openInputStream(uri)!!.use {
                        BitmapFactory.decodeStream(
                            it,
                            null,
                            BitmapFactory.Options().apply { inSampleSize = sample })
                    } ?: error("사진을 읽을 수 없습니다.")
                    val exif = contentResolver.openInputStream(uri)!!.use { ExifInterface(it) }
                    val matrix = Matrix().apply {
                        postRotate(exif.rotationDegrees.toFloat()); if (exif.isFlipped) postScale(
                        -1f,
                        1f
                    )
                    }
                    Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                }
                val file = withContext(Dispatchers.IO) {
                    var current = image
                    var bytes: ByteArray
                    do {
                        bytes = ByteArrayOutputStream().use { output ->
                            current.compress(
                                Bitmap.CompressFormat.JPEG,
                                90,
                                output
                            ); output.toByteArray()
                        }
                        if (bytes.size > 1_500_000) current = Bitmap.createScaledBitmap(
                            current,
                            (current.width * .85f).toInt().coerceAtLeast(1),
                            (current.height * .85f).toInt().coerceAtLeast(1),
                            true
                        )
                    } while (bytes.size > 1_500_000)
                    File.createTempFile(
                        "cp3_photo_",
                        ".jpg",
                        File(filesDir, "cp3").apply { mkdirs() }).apply {
                        writeBytes(bytes)
                        CaptureOriginals.copyOriginal(this@Cp3Activity, uri, this)
                    }
                }
                val photo = Photo(file, loaded)
                photos.add(photo)
                if (capturedAt.isBlank()) capturedAt = loaded
                updatePhotoSelector()
                preview.bitmap = image
                readTable(image, photo)
            } catch (e: Exception) {
                status.text = e.message ?: "사진 처리 실패"; setBusy(false)
            }
        }
    }

    private fun words(text: Text, width: Int, height: Int) =
        text.textBlocks.flatMap { block -> block.lines.flatMap { it.elements } }
            .mapNotNull { element ->
                element.boundingBox?.let { b ->
                    Cp3TableReader.Word(
                        element.text,
                        b.left.toFloat() / width,
                        b.top.toFloat() / height,
                        b.right.toFloat() / width,
                        b.bottom.toFloat() / height
                    )
                }
            }

    private fun readTable(image: Bitmap,photo: Photo) {
        status.text="녹색 헤더와 상단 데이터 칸을 찾는 중…"
        lifecycleScope.launch {
            try {
                val result=withContext(Dispatchers.Default) { ColoredHmiOcr.read(image,recordPage,korean,latin) }
                photo.ocr=result.details
                result.values.filterKeys { it !in disabledFields() }.forEach { (key,value) ->
                    val input=fields[key] ?: return@forEach
                    if(input.text.isBlank()) { input.setText(Cp3TableReader.shown(key,value)); input.error=if(key in result.review) "화면 줄무늬로 0·8·9 확인이 필요합니다." else null }
                    else if(Cp3TableReader.number(input.text.toString())!=value) input.error="추가 사진의 값 ${value}과 다릅니다. 확인하세요."
                }
                disabledFields().forEach { fields[it]?.apply { setText(""); isEnabled=false } }
                preview.regions.putAll(result.regions); preview.invalidate()
                val count=fields.count { it.key !in disabledFields() && it.value.text.isNotBlank() }
                status.text="상단 표 ${result.values.size}개 인식 · $count/${selectableLabels().size}개 입력 · 숫자 확인 ${result.review.size}개. 누락된 칸은 영역을 선택해 다시 읽거나 직접 입력하세요."
                File(filesDir,"last-colored-ocr.json").writeText(JSONObject().put("version",BuildConfig.VERSION_NAME).put("page",recordPage).put("values",JSONObject(result.values)).put("details",result.details).toString(2))
            } catch(e:Exception) { status.text="상단 표 인식 실패: ${e.message}" }
            finally { setBusy(false) }
        }
    }
    private fun readLegacyTable(image: Bitmap, photo: Photo) {
        val candidates = linkedMapOf<String, MutableMap<String, Pair<Cp3TableReader.Cell, Int>>>()
        val zeroCorrected = mutableSetOf<String>()
        val segmentReview = mutableSetOf<String>()
        val lcdNotices = mutableSetOf<String>()
        val beforeZeroCorrection = mutableMapOf<String, MutableSet<String>>()
        val afterZeroCorrection = mutableMapOf<String, MutableSet<String>>()
        val anchors = linkedMapOf<String, Cp3TableReader.Word>()
        val rowWords = mutableListOf<Cp3TableReader.Word>()
        fun accept(
            text: Text, width: Int = image.width, height: Int = image.height,
            roi: RectF = RectF(0f, 0f, 1f, 1f), pass: String = "원본"
        ) {
            val tokens = words(text, width, height).map { word ->
                word.copy(
                    left = roi.left + word.left * roi.width(),
                    top = roi.top + word.top * roi.height(),
                    right = roi.left + word.right * roi.width(),
                    bottom = roi.top + word.bottom * roi.height()
                )
            }
            photo.ocr += "[인식 경로] $pass\n"
            rowWords.addAll(tokens.filter { it.text.trim() in setOf("압력", "속도", "시간", "위치", "배압") })
            val parsed = Cp3TableReader.read(tokens + anchors.values + rowWords.distinct(),recordPage)
            parsed.headers.forEach { anchors[it.text] = it }
            photo.ocr += "[표 인식]\n" + parsed.cells.entries.joinToString("\n") { (key, cell) -> "${activeLabels()[key]}=${cell.value}" } + "\n"
            parsed.cells.forEach { (key, original) ->
                val glyphs = original.words
                val corrected = CaptureNumberCorrection.correct(
                    image,
                    glyphs.minOf { it.left },
                    glyphs.minOf { it.top },
                    glyphs.maxOf { it.right },
                    glyphs.maxOf { it.bottom },
                    glyphs.joinToString("") { it.text }
                )
                val cell = if (corrected != null) {
                    zeroCorrected.add(key)
                    beforeZeroCorrection.getOrPut(key) { mutableSetOf() }.add(original.value)
                    Cp3TableReader.number(corrected)
                        ?.let { afterZeroCorrection.getOrPut(key) { mutableSetOf() }.add(it) }
                    photo.ocr += "[0/8/9 형태 보정] $key : " + original.value + " -> " + corrected + "\n"
                    original.copy(value = Cp3TableReader.number(corrected) ?: original.value)
                } else original
                if (CaptureNumberCorrection.needsSegmentReview(
                        image,
                        glyphs.minOf { it.left },
                        glyphs.minOf { it.top },
                        glyphs.maxOf { it.right },
                        glyphs.maxOf { it.bottom },
                        corrected ?: glyphs.joinToString("") { it.text })
                ) segmentReview.add(key)
                val votes = candidates.getOrPut(key) { linkedMapOf() }
                votes[cell.value] = cell to ((votes[cell.value]?.second ?: 0) + 1)
            }
        }

        fun finish() {
            candidates.forEach { (key, options) ->
                val verified =
                    options.filterKeys { it in afterZeroCorrection[key].orEmpty() }.values
                val chosen =
                    (if (verified.isNotEmpty()) verified else options.values).maxBy { it.second }.first
                val input = fields.getValue(key)
                val current = input.text.toString().trim()
                val tokens = chosen.words
                preview.regions[key] = RectF(
                    (tokens.minOf { it.left } - .004f).coerceAtLeast(0f),
                    (tokens.minOf { it.top } - .004f).coerceAtLeast(0f),
                    (tokens.maxOf { it.right } + .004f).coerceAtMost(1f),
                    (tokens.maxOf { it.bottom } + .004f).coerceAtMost(1f)
                )
                if (options.size > 1) {
                    input.error =
                        "인식 후보 충돌: " + options.keys.joinToString(" / ") + ". 사진과 확인해 직접 입력하세요."
                    return@forEach
                }
                if (absent[key]?.isChecked == true) input.error =
                    "사진에서 ${chosen.value}이 인식되었습니다. 표시 없음을 확인하세요."
                else if (current.isBlank()) {
                    input.setText(Cp3TableReader.shown(key, chosen.value))
                    input.error = if (key in zeroCorrected) "사진의 0/8/9 형태를 보정했습니다. 값을 확인하세요."
                    else if (key in segmentReview) "0/8/9 세그먼트가 불명확합니다. 사진과 확인하세요." else null
                } else if (key in zeroCorrected && (Cp3TableReader.number(current)
                        ?.let { it in beforeZeroCorrection[key].orEmpty() } == true)
                ) {
                    input.setText(Cp3TableReader.shown(key, chosen.value))
                    input.error = "사진의 0/8/9 형태로 재보정했습니다. 값을 확인하세요."
                } else if (Cp3TableReader.number(current) != chosen.value) {
                    input.error = "추가 사진의 값 ${chosen.value}과 기존 값이 다릅니다. 직접 확인하세요."
                }
            }
            preview.invalidate()
            val count =
                fields.count { it.value.text.isNotBlank() || absent[it.key]?.isChecked == true }
            status.text =
                "이번 사진 ${candidates.size}개 인식 · 사진 ${photos.size}장 · ${count}/${activeLabels().size}개 확인. 빈칸과 소수점을 확인하세요."
            registrationLayout.revealResults(status)
            setBusy(false)
        }

        fun readLcd() {
            lifecycleScope.launch {
                try {
                    LcdOcrPipeline.run(
                        image,
                        latin,
                        korean,
                        accept = { text, w, h, roi, pass -> accept(text, w, h, roi, pass) },
                        notice = { lcdNotices.add(it); photo.ocr += "[LCD 처리] $it\n" })
                    if (!isDestroyed) {
                        finish()
                        if (lcdNotices.isNotEmpty()) status.append("\n" + lcdNotices.joinToString("\n"))
                    }
                } finally {
                    if (!isDestroyed) setBusy(false)
                }
            }
        }
        status.text = "CP3 단계 제목과 표의 행·열을 분석하는 중…"
        korean.process(InputImage.fromBitmap(image, 0)).addOnSuccessListener { accept(it) }
            .addOnCompleteListener {
                if (isDestroyed) return@addOnCompleteListener
                val contrast =
                    Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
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
                Canvas(contrast).drawBitmap(
                    image,
                    0f,
                    0f,
                    Paint().apply { colorFilter = ColorMatrixColorFilter(gray) })
                latin.process(InputImage.fromBitmap(contrast, 0))
                    .addOnSuccessListener { accept(it) }
                    .addOnCompleteListener { contrast.recycle(); if (!isDestroyed) readLcd() }
            }
    }

    private fun save() {
        if (busy) return
        if (saved) {
            message("등록 완료된 건입니다. 새 건은 화면을 닫고 다시 여세요."); return
        }
        val user = intent.getStringExtra("empNo").orEmpty()
        val values = fields.mapValues { it.value.text.toString().trim() }
        val absentKeys = absent.filterValues { it.isChecked }.keys
        try {
            require(user.isNotBlank()) { "다시 로그인하세요." }
            require(machine.value != null) { "사출기 호기를 선택하세요." }
            Cp3TableReader.validate(values, absentKeys,recordPage)
        } catch (e: Exception) {
            saveStatus.text = e.message ?: "입력값을 확인하세요."
            message(saveStatus.text.toString()); return
        }
        if (capturedAt.isBlank()) capturedAt =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US).format(Date())
        val storedFields = JSONObject().apply {
            CaptureFieldValues.nullableValues(
                activeLabels().keys,
                values,
                absentKeys,
                Cp3TableReader::number
            )
                // 사출 1~5 are saved as IP/IV/IT/IF + stage (e.g. INJECT_5_PRESSURE → IP5).
                .forEach { (key, value) -> put(Cp3TableReader.storedKey(key), value ?: JSONObject.NULL) }
        }
        // Both color menus (사출/보압 JSON1, 계량/흘림방지 JSON2): "HMI":"C" first, without SCREEN and NOT_DISPLAYED.
        val sourcePreviews = photos.map { it.file }
        val data = JSONObject().apply {
            put("HMI", CaptureSaveRepository.HMI_COLOR).put("MACHINE", machine.value)
            put("SCREEN_TYPE", recordPage)
            if (sourcePreviews.any { CaptureOriginals.originalFor(it).isFile }) put(CaptureOriginals.KEY, requestId)
            put("CAPTURED_AT", capturedAt).put("FIELDS", storedFields)
        }.toString()
        val draft = JSONObject().put("requestId", requestId).put("capturedAt", capturedAt)
            .put("values", JSONObject(values)).put("absent", JSONArray(absentKeys.toList()))
            .put("photos", photosJson()).put("machineNo", machine.value)
        val savedRequestId = requestId
        val journalCapture = intent.getStringExtra(CpvcJournalActivity.JOURNAL_CAPTURE)
        val savedCapturedAt = capturedAt
        val draftText = draft.toString()
        val pendingPrefs = getSharedPreferences("cp3_pending", MODE_PRIVATE)
        val pendingKey = draftKey()
        val wasPending = pending
        pending = true; setBusy(true)
        saveStatus.text = "등록 요청을 기기에 보관하는 중…"
        lifecycleScope.launch {
            var timer: kotlinx.coroutines.Job? = null
            var work: CaptureSaveWorker.Work? = null
            try {
                val retained = withContext(Dispatchers.IO) {
                    pendingPrefs.edit().putString(pendingKey, draftText).commit()
                }
                if (!retained) {
                    pending = wasPending
                    error("등록 준비 정보를 저장하지 못했습니다. 기기 저장공간을 확인하세요.")
                }
                val task = CaptureSaveWorker.submit("Cp3:" + savedRequestId) { task ->
                    task.phase.set("HMI 원본 사진을 보관하는 중")
                    CaptureOriginals.archive(filesDir, savedRequestId, sourcePreviews)
                    task.savedId.set(Cp3Repository.save(
                        hmiColor = recordPage == Cp3TableReader.INJECTION,
                        savedRequestId,
                        user,
                        savedCapturedAt,
                        data,
                        journalCapture
                    ) { task.phase.set(it) }.toString())
                }
                work = task
                timer = launch {
                    var elapsed = 0
                    while (true) {
                        saveStatus.text = "${task.phase.get()} · ${elapsed}초"
                        kotlinx.coroutines.delay(1000); elapsed++
                    }
                }
                kotlinx.coroutines.withTimeout(35_000) {
                    kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                        task.result.whenComplete { _, failure ->
                            if (continuation.isActive) {
                                if (failure == null) continuation.resumeWith(Result.success(Unit))
                                else continuation.resumeWith(Result.failure(failure))
                            }
                        }
                    }
                }
                pending = false; saved = true
                sourcePreviews.forEach { CaptureOriginals.originalFor(it).delete() }
                CaptureOriginals.uploadPending(filesDir, user)
                CapturePendingArchive.removeSaved(
                    this@Cp3Activity,
                    "cp3_pending",
                    pendingKey,
                    savedRequestId
                )
                status.text = "CP_Colored 수치 등록 완료 · 요청 번호 ${work?.savedId?.get().orEmpty()}"
                saveStatus.text = status.text
                message("등록 완료")
                val sourceId = work?.savedId?.get()
                CpvcJournalActivity.offerAfterCapture(this@Cp3Activity, sourceId, data) { openHistory(sourceId) }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                work?.allowRetry()
                saveStatus.text = "35초 안에 저장 응답을 받지 못했습니다.\n마지막 단계: ${
                    work?.phase?.get().orEmpty()
                }\n요청: $savedRequestId\n서버에서 처리 중이거나 이미 저장됐을 수 있습니다. 사진과 입력은 보관했습니다. 다시 등록하면 중복 저장되므로 공정일지의 HMI 추출 조회에서 먼저 확인하세요."
                status.text = saveStatus.text
                message("저장 응답 지연. 등록 버튼 아래의 마지막 단계를 확인하세요.")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                saveStatus.text =
                    "등록 결과를 확인하지 못했습니다.\n${e.message ?: "DB 오류"}\n요청: $savedRequestId\n입력은 보관했습니다. 공정일지의 HMI 추출 조회에서 확인한 뒤 다시 등록하세요."
                status.text = saveStatus.text
                message("저장 확인 실패. 등록 버튼 아래의 오류 내용을 확인하세요.")
            } finally {
                timer?.cancel(); if (!isDestroyed) setBusy(false)
            }
        }
    }

    private fun openHistory(id: String? = null) {
        runCatching {
            startActivity(Intent(this, Cp3HistoryActivity::class.java).apply {
                putExtra("empNo", this@Cp3Activity.intent.getStringExtra("empNo"))
                putExtra("empName", this@Cp3Activity.intent.getStringExtra("empName"))
                putExtra(CpvcJournalActivity.FROM_JOURNAL, this@Cp3Activity.intent.getBooleanExtra(CpvcJournalActivity.FROM_JOURNAL, false))
                putExtra("screenType",recordPage)
                if (id != null) putExtra("requestId", id)
            })
        }.onFailure { message("조회 화면을 열지 못했습니다. 공정일지의 HMI 추출 조회에서 확인하세요.") }
    }


    private fun draftKey() = "user." + intent.getStringExtra("empNo").orEmpty() + if(recordPage==Cp3TableReader.METERING) ".metering" else ""
    private fun photosJson() = JSONArray().apply {
        photos.forEach {
            put(
                JSONObject().put("file", it.file.absolutePath).put("loadedAt", it.loadedAt)
                    .put("ocr", it.ocr)
            )
        }
    }


    private fun reset() {
        if (!pending) photos.forEach { CaptureOriginals.originalFor(it.file).delete() }
        restoring = true
        fields.values.forEach { it.setText(""); it.error = null }
        machine.restart()
        absent.values.forEach { it.isChecked = false }
        photos.clear(); pending = false; saved = false; capturedAt = ""; cameraUri =
            null; requestId = UUID.randomUUID().toString()
        preview.bitmap =
            null; preview.regions.clear(); updatePhotoSelector()
        status.text = "새 사진을 추가하세요."; restoring = false; setBusy(false)
    }

    override fun onSaveInstanceState(out: Bundle) {
        machine.save(out)
        out.putString("requestId", requestId); out.putString("capturedAt", capturedAt)
        out.putString("cameraUri", cameraUri?.toString()); out.putBoolean(
            "pending",
            pending
        ); out.putBoolean("saved", saved)
        out.putString("photos", photosJson().toString())
        super.onSaveInstanceState(out)
    }

    override fun onDestroy() {
        korean.close(); latin.close(); super.onDestroy()
    }
}



