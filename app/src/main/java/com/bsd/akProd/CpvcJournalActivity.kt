package com.bsd.akProd

import android.content.Intent
import android.app.DatePickerDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.graphics.Rect
import android.widget.Toast
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale

class CpvcJournalActivity : AppCompatActivity() {
    private val store by lazy { InjectionJournalStore(applicationContext) }
    private val owner get() = intent.getStringExtra("empNo").orEmpty()
    private lateinit var panel: LinearLayout
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView
    /** 조회 화면의 생산일자 (08시~다음날 07:59); blank: all days. */
    private var dateFilter = ProductionDay.at(Date())
    private var machineFilter = ""
    private var shiftFilter = ""
    private var busy = false
    private var listJob: Job? = null
    private var previousJob: Job? = null
    private var saveScreen: (Bundle) -> Unit = {}
    private val drafts by lazy { JournalDraftStore(applicationContext) }

    /* * 임시저장 of the open editor; [force] writes even when nothing changed since the last draft. */
    private var saveDraft: (force: Boolean) -> Boolean = { false }
    private var draftJob: Job? = null
    private var draftSoonJob: Job? = null
    private var refreshOnReturn = false

    // CP capture screens opened from here; a saved capture comes back as its REQUEST_ID.
    private val captureLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        result.data?.getStringExtra(CAPTURE_REQUEST_ID)?.takeIf { result.resultCode == RESULT_OK }
            ?.let(::showCapture)
        result.data?.getStringExtra(TemperatureCaptureActivity.VALUES)
            ?.takeIf { result.resultCode == RESULT_OK }?.let {
                applyTemperature(
                    JSONObject(it),
                    result.data?.getStringExtra(TemperatureCaptureActivity.SCREEN).orEmpty(),
                    result.data?.getStringExtra(TemperatureCaptureActivity.PHOTO_ID)
                )
            }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (owner.isBlank()) {
            finish()
            return
        }
        dateFilter = savedInstanceState?.getString("dateFilter") ?: dateFilter
        machineFilter = savedInstanceState?.getString("machineFilter").orEmpty()
        shiftFilter = savedInstanceState?.getString("shiftFilter").orEmpty()
        val savedForm = savedInstanceState?.getString("form")
        if (savedForm != null) {
            val form = JSONObject(savedForm)
            val id = savedInstanceState.getLong("id").takeIf { it > 0 }
            val source = savedInstanceState.getString("source")
            if (savedInstanceState.getBoolean("pendingSelection")) {
                captureList(form, pending = true)
            } else if (savedInstanceState.getBoolean("sourceSelection")) {
                sourceSelection(form.optString("date"), form.optString("machine"))
            } else if (savedInstanceState.getBoolean("detail")) {
                // A journal only on the server (another 사번's) has no row here: it comes back read-only.
                detail(id?.let(store::byId) ?: InjectionJournalStore.Entry(id ?: 0, source, form))
            } else {
                editor(form, id, source, draftChecked = true)
            }
        } else if (savedInstanceState == null && intent.hasExtra("capture")) {
            importCapture()
        } else if (intent.getStringExtra("screenType") == SCREEN_LIST) {
            list()
        } else if (intent.getStringExtra("screenType") == SCREEN_ENTRY) {
            manualEntry()
        } else {
            pendingCaptures()
        }
    }

    override fun onPause() {
        // Leaving the app, the screen turning off or a CP capture screen opening: keep what was typed.
        saveDraft(false)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveScreen(outState)
        outState.putString("dateFilter", dateFilter)
        outState.putString("machineFilter", machineFilter)
        outState.putString("shiftFilter", shiftFilter)
        super.onSaveInstanceState(outState)
    }

    private fun importCapture() {
        show("사출기 공정일지")
        button("목록") { list() }
        openPairedSource(intent.getStringExtra("requestId").orEmpty())
    }

    private fun openPairedSource(
        requestId: String, selectedPair: CaptureSaveRepository.JournalSourcePair? = null
    ) {
        val source = "$requestId:paired"
        runTask({
            // Registered before, on this tablet or on another one (then copied here to edit).
            val existing = store.fromSource(owner, source) ?: runCatching { JournalServer.fromSource(owner, source) }
                .getOrNull()?.let { store.adopt(owner, it) }
            if (existing != null) return@runTask existing
            val pair = selectedPair ?: CaptureSaveRepository.journalSourcePair(owner, requestId)
            checkNotNull(pair) { "같은 작업일·호기·차수의 사출·보압과 계량·흘림방지 자료를 모두 저장하세요." }
            val problem = sourceProblem(pair.injection, pair.metering)
            check(problem == null) { problem.orEmpty() }
            InjectionJournalStore.Entry(0, source, pairedDraft(pair))
        }) { entry ->
            editor(entry.form, entry.id.takeIf { it > 0 }, entry.source, draftNow = entry.id <= 0)
        }
    }

    private fun pairedDraft(pair: CaptureSaveRepository.JournalSourcePair): JSONObject =
        captureDraft(pair.injection, pair.metering)

    /** Journal draft from a capture row; either screen may be missing when only one has been saved yet. */
    private fun captureDraft(
        injection: CaptureSaveRepository.JournalSource?,
        metering: CaptureSaveRepository.JournalSource?
    ): JSONObject {
        val first = injection?.payload()
        val second = metering?.payload()
        val lead = requireNotNull(first ?: second) { "추출자료가 없습니다." }
        val time = lead.optString("CAPTURED_AT")
        val measurements = JSONObject()
        val labels = JSONObject()
        val textFields = JSONObject()
        val sourceFields = listOf(JSONArray(), JSONArray())
        val draft = JSONObject().put("date", time.take(10)).put("time", time.drop(11).take(5))
            .put("machine", lead.optString("MACHINE")).put("round", lead.optString("ROUND"))
            .put("requestId", (injection ?: metering)!!.id)
            .put(CaptureOriginals.KEY, first?.optString(CaptureOriginals.KEY).orEmpty())
            .put(meteringImageKey, second?.optString(CaptureOriginals.KEY).orEmpty())
            .put("measurements", measurements).put("labels", labels).put("textFields", textFields)
            .put("injectionFields", sourceFields[0]).put("meteringFields", sourceFields[1])
        val basicKeys = mapOf(
            "ITEM_NAME" to "item",
            "SPEC" to "spec",
            "CAVITY" to "cavity",
            "CYCLE_TIME" to "cycle",
            "SHOT_WEIGHT" to "shot",
            "PRODUCT_WEIGHT" to "product",
            "NOTE" to "remarks"
        )
        var count = 0
        for ((index, payload) in listOf(first, second).withIndex()) {
            if (payload == null) continue
            val color = payload.optString("HMI") == CaptureSaveRepository.HMI_COLOR
            val page = payload.optString("SCREEN_TYPE").ifBlank {
                if (color) Cp3TableReader.INJECTION else Cp14TableReader.LEGACY
            }
            val manualFields = if (color) emptyList() else PbJournal.manualFields(page)
            val textKeys = manualFields.filterNot { it.numeric }.map { it.key }.toSet()
            val sourceLabels = if (color) {
                Cp3TableReader.labelsFor(page).mapKeys { (key, _) -> Cp3TableReader.storedKey(key) }
            } else {
                Cp14TableReader.labelsFor(page) + manualFields.associate { it.key to it.label }
            }
            val rawFields = payload.getJSONObject("FIELDS")
            for (key in rawFields.keys()) {
                if (rawFields.isNull(key)) continue
                val value = rawFields.optString(key)
                if (value.isBlank()) continue
                if (value.toBigDecimalOrNull() != null) count++
                val basicKey = basicKeys[key]
                if (basicKey != null) {
                    if (!draft.has(basicKey)) draft.put(basicKey, value)
                    if (value.toBigDecimalOrNull() != null) sourceFields[index].put(basicKey)
                    continue
                }
                val formKey = JournalMeasurementKeys.formKey(key)
                val label = sourceLabels[key] ?: sourceLabels[formKey] ?: key
                val duplicate = measurements.has(formKey)
                if (duplicate && measurements.optString(formKey) == value) {
                    sourceFields[index].put(formKey)
                    continue
                }
                val target = if (duplicate) {
                    if (index == 1) "metering_$key" else key
                } else formKey
                measurements.put(target, value)
                sourceFields[index].put(target)
                labels.put(target, if (duplicate) "계량 · $label" else label)
                if (key in textKeys) textFields.put(target, true)
            }
        }
        measurements.optString("CT_COOL").takeIf { it.isNotBlank() }
            ?.let { measurements.put("CT_COOL", oneDecimal(it)) }
        // 흘림방지 위치: 흘림방지2 위치 − 계량5 위치 (S5), both from the 계량·흘림방지(c) screen.
        suckBackPosition(measurements)?.let {
            measurements.put(SUCK_BACK_POSITION, it)
            labels.put(SUCK_BACK_POSITION, "흘림방지 위치 (mm)")
            sourceFields[1].put(SUCK_BACK_POSITION)
        }
        draft.put("sourceMeasurementCount", count)
        return draft
    }

    /**
     * A CP capture saved from the HMI button came back: when the 공정일지 form is open, its extracted values are
     * merged into the form, which is drawn again. Other screens refresh themselves (see onRestart).
     */
    private fun showCapture(requestId: String) {
        val state = Bundle().also(saveScreen)
        val saved = state.getString("form") ?: return
        if (listOf("pendingSelection", "sourceSelection", "detail").any(state::getBoolean)) return
        val id = state.getLong("id").takeIf { it > 0 }
        val form = JSONObject(saved)
        runTask({ checkNotNull(CaptureSaveRepository.journalCandidate(requestId)) { "저장한 추출자료를 찾을 수 없습니다." } }) { row ->
            val capture = captureDraft(row.injection, row.metering)
            val machine = form.optString("machine")
            if (machine.isNotBlank() && capture.optString("machine")
                    .let { it.isNotBlank() && it != machine }
            ) {
                status.text =
                    "추출자료 호기(${capture.optString("machine")})가 일지 호기($machine)와 달라 반영하지 않았습니다."
                return@runTask
            }
            val source = state.getString("source")?.takeIf(String::isNotBlank)
                ?: if (id == null) "$requestId:paired" else null
            val previousSource = state.getString("source")?.takeIf(String::isNotBlank)
            // A blank journal that takes in a capture is kept under that capture's source from now on.
            if (JournalDraftStore.key(id, previousSource) != JournalDraftStore.key(id, source)) {
                drafts.delete(owner, id, previousSource)
            }
            editor(mergeCapture(form, capture), id, source, draftChecked = true, draftNow = true)
            status.text = "HMI 추출자료 ${requestId}번 값을 반영하고 임시저장했습니다."
        }
    }

    /**
     * [form] with the values of [capture]: extracted measurements and HMI fields replace what is there (they are
     * pink again, no longer "typed"); 품목·규격·캐비티·특이사항 are only filled when empty. 작성일·호기 stay.
     */
    /**
     * 현재 온도 from the 온도(c)/(m) screen into the open form: 사출부 온도 NH·H4~H1 and 유온온도, shown in the HMI color
     * ("temperatureFields") until changed by hand.
     */
    private fun applyTemperature(values: JSONObject, screen: String, photoId: String? = null) {
        val state = Bundle().also(saveScreen)
        val saved = state.getString("form") ?: return
        if (listOf("pendingSelection", "sourceSelection", "detail").any(state::getBoolean)) return
        val id = state.getLong("id").takeIf { it > 0 }
        val form = JSONObject(saved)
        val measurements =
            form.optJSONObject("measurements") ?: JSONObject().also { form.put("measurements", it) }
        val setpoints =
            form.optJSONObject(SET_POINTS) ?: JSONObject().also { form.put(SET_POINTS, it) }
        val keys = values.keys().asSequence().toList()
        // 현재 온도 → measurements (실측값); 설정온도 (SP_NH …, colored screen) → the s.p row.
        keys.forEach { key ->
            if (key.startsWith(ColorTemperatureReader.SET_POINT)) {
                setpoints.put(
                    key.removePrefix(ColorTemperatureReader.SET_POINT), values.getString(key)
                )
            } else measurements.put(key, values.getString(key))
        }
        val typed =
            form.optJSONArray("typedFields")?.let { a -> (0 until a.length()).map(a::optString) }
                .orEmpty() - keys.toSet()
        form.put("typedFields", JSONArray(typed))
        val hmi = form.optJSONArray("temperatureFields")
            ?.let { a -> (0 until a.length()).map(a::optString) }.orEmpty()
        form.put("temperatureFields", JSONArray((hmi + keys).distinct()))
        // The 온도 photo stays with the journal; a new capture replaces the earlier one, whose photo (still held
        // back from upload) is dropped, so only the final 온도 photo is uploaded with the journal.
        if (photoId != null) {
            form.optString(temperatureImageKey).takeIf { it.isNotBlank() && it != photoId }
                ?.let { CaptureOriginals.discard(filesDir, it) }
            form.put(temperatureImageKey, photoId)
        }
        editor(form, id, state.getString("source")?.takeIf(String::isNotBlank), draftChecked = true, draftNow = true)
        // The values themselves show in the form, in the HMI color; listing them here took several lines on a phone.
        status.text = "$screen 온도 ${keys.size}개를 반영하고 임시저장했습니다."
    }

    private fun mergeCapture(form: JSONObject, capture: JSONObject): JSONObject {
        val merged = JSONObject(form.toString())
        fun objectOf(name: String) =
            merged.optJSONObject(name) ?: JSONObject().also { merged.put(name, it) }

        fun keysOf(array: JSONArray?) =
            array?.let { (0 until it.length()).map(it::optString) }.orEmpty()

        val typed = keysOf(merged.optJSONArray("typedFields")).toMutableSet()
        for (name in listOf("measurements", "labels", "textFields")) {
            val into = objectOf(name)
            val from = capture.optJSONObject(name) ?: continue
            for (key in from.keys()) {
                into.put(key, from.get(key))
                if (name == "measurements") typed -= key
            }
        }
        for (name in listOf("injectionFields", "meteringFields")) {
            val fields = capture.optJSONArray(name) ?: continue
            if (fields.length() == 0) continue
            merged.put(name, fields)
            for (key in keysOf(fields)) {
                typed -= key
                if (capture.has(key)) merged.put(key, capture.get(key))
            }
        }
        for (key in listOf("item", "spec", "cavity", "cycle", "shot", "product", "remarks")) {
            if (merged.optString(key).isBlank() && capture.optString(key).isNotBlank()) merged.put(
                key, capture.get(key)
            )
        }
        for (key in listOf(
            "requestId", "round", "sourceMeasurementCount", CaptureOriginals.KEY, meteringImageKey
        )) {
            if (capture.optString(key).isNotBlank()) merged.put(key, capture.get(key))
        }
        return merged.put("typedFields", JSONArray(typed.sorted()))
    }

    private fun sourceProblem(
        injection: CaptureSaveRepository.JournalSource?,
        metering: CaptureSaveRepository.JournalSource?
    ): String? {
        val parts = listOf("사출·보압" to injection, "계량·흘림방지" to metering)
        val issues = mutableListOf<String>()
        val types = mutableSetOf<String>()
        for ((name, source) in parts) {
            if (source == null) {
                issues += "$name 추출자료 없음"
                continue
            }
            val payload = source.payload()
            payload.optString("HMI").takeIf(String::isNotBlank)?.let(types::add)
            val values = payload.getJSONObject("FIELDS")
            if (values.keys().asSequence().none { key ->
                    !values.isNull(key) && values.optString(key).toBigDecimalOrNull() != null
                }) issues += "$name 추출값 없음"
            if (!CaptureOriginals.hasImages(filesDir, payload)) issues += "$name 원본 사진 없음(기기·DB)"
        }
        if (types.size > 1) issues += "두 화면의 HMI 종류가 다름"
        return issues.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun hasRequiredPair(pair: CaptureSaveRepository.JournalSourcePair): Boolean =
        sourceProblem(pair.injection, pair.metering) == null

    private fun journalMeasurements(saved: JSONObject?): JSONObject {
        if (saved == null) return JSONObject()
        val values = JSONObject(saved.toString())
        for (key in saved.keys()) {
            val formKey = JournalMeasurementKeys.formKey(key)
            if (formKey == key || saved.isNull(key)) continue
            val value = saved.optString(key)
            if (values.optString(formKey).isBlank()) values.put(formKey, value)
            if (values.optString(formKey) == value) values.remove(key)
        }
        return values
    }

    private fun showSourcePhotos(
        form: JSONObject,
        add: (String, () -> Unit) -> Unit = { title, click -> button(title, click) }
    ) {
        val metering = form.optString(meteringImageKey)
        CaptureOriginals.showIfAvailable(
            this, form, if (metering.isBlank()) "추출 원본 사진" else "사출·보압 원본", add
        )
        if (metering.isNotBlank()) {
            val image = JSONObject().put(CaptureOriginals.KEY, metering)
            CaptureOriginals.showIfAvailable(this, image, "계량·흘림방지 원본", add)
        }
        form.optString(temperatureImageKey).takeIf(String::isNotBlank)?.let {
            CaptureOriginals.showIfAvailable(
                this, JSONObject().put(CaptureOriginals.KEY, it), "온도 원본", add
            )
        }
    }


    private fun sourceSelection(initialDate: String, initialMachine: String) {
        show("사출공정 등록")
        label("같은 작업일·호기·차수에 사출·보압과 계량·흘림방지 추출값 및 원본 사진이 모두 있어야 합니다.")
        val date = field("작업일 (YYYY/MM/DD)", initialDate.replace('-', '/'))
        button("달력에서 작업일 선택") { pickWorkDate(date) }
        val machine = choose("호기", listOf("") + machines, initialMachine, "선택")
        fun selection() = JSONObject().put("date", date.text.toString().trim().replace('/', '-'))
            .put("machine", machine())
        saveScreen = {
            saveForm(it, selection(), null, null)
            it.putBoolean("sourceSelection", true)
        }
        button("추출자료 조회") {
            val draft = selection()
            when {
                !validDate(draft.optString("date")) -> status.text = "작업일을 YYYY/MM/DD 형식으로 입력하세요."
                draft.optString("machine") !in machines -> status.text = "호기를 선택하세요."
                else -> captureList(draft)
            }
        }
        button("공정일지 목록") { list() }
    }

    /** Pending OCR captures, by default from the day before today through today. */
    private fun pendingCaptures() = captureList(
        JSONObject().put("date", daysFromToday(-1)).put("dateTo", today()).put("machine", ""),
        pending = true
    )

    private fun captureList(draft: JSONObject, offset: Int = 0, pending: Boolean = false) {
        val day = draft.getString("date")
        val dayTo = draft.optString("dateTo").ifBlank { day }
        val machine = draft.getString("machine")
        show(if (pending) "공정일지 미작성 OCR 자료" else "추출자료 선택")
        if (pending) {
            titleButton("HMI 데이타 추출") { hmiMenu(history = false) }
            titleButton("HMI 추출 조회") { hmiMenu(history = true) }
            titleButton("공정일지 등록") { manualEntry() }
        }
        saveScreen = {
            saveForm(it, draft, null, null)
            it.putBoolean(if (pending) "pendingSelection" else "sourceSelection", true)
        }
        if (pending) {
            val filter = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFFF6F9FC.toInt())
                    setStroke(dp(1), 0xFFBAC8D5.toInt())
                }
                panel.addView(
                    this,
                    LinearLayout.LayoutParams(-1, -2)
                        .apply { topMargin = dp(6); bottomMargin = dp(8) })
            }

            fun dateField(value: String) = EditText(this).apply {
                setText(value.replace('-', '/'))
                textSize = 14f
                isSingleLine = true
                filter.addView(this, LinearLayout.LayoutParams(dp(150), -2))
            }
            label("조회일자", filter).apply { textSize = 13f; setPadding(dp(8), 0, dp(6), 0) }
            val from = dateField(day)
            compactButton("달력", filter) { pickWorkDate(from) }
            label("~", filter).apply { textSize = 14f; setPadding(dp(10), 0, dp(10), 0) }
            val to = dateField(dayTo)
            compactButton("달력", filter) { pickWorkDate(to) }
            compactButton("조회", filter) {
                val start = from.text.toString().trim().replace('/', '-')
                val end = to.text.toString().trim().replace('/', '-')
                when {
                    !validDate(start) || !validDate(end) -> status.text =
                        "조회일자를 YYYY/MM/DD 형식으로 입력하세요."

                    start > end -> status.text = "조회 시작일이 종료일보다 늦습니다."
                    else -> captureList(
                        JSONObject(draft.toString()).put("date", start).put("dateTo", end), 0, true
                    )
                }
            }
            if (machine.isNotBlank()) label("호기 $machine")
        } else label("작업일 ${day.replace('-', '/')} · 호기 ${machine.ifBlank { "전체" }}")
        button("작성한 공정일지 조회") { list() }
        runTask({
            val page = CaptureSaveRepository.journalSources(owner, day, dayTo, machine, offset)
            val registered = store.registeredCaptureIds(owner) +
                runCatching { JournalServer.registeredCaptureIds(owner) }.getOrDefault(emptySet())
            page.sources.filterNot { it.id in registered }
                .map { it to sourceProblem(it.injection, it.metering) } to page.hasMore
        }) { (sources, hasMore) ->
            if (sources.isEmpty()) label("이 페이지에 공정일지 미작성 추출자료가 없습니다.")
            for ((row, problem) in sources) {
                val device = CaptureSaveRepository.deviceLabel(row.device, row.round) ?: machine
                val summary = "$device · ${row.capturedAt.take(19)} · 번호 ${row.id}"
                val pair = row.pair()
                if (problem == null && pair != null) {
                    button("$summary\n사출·보압 + 계량·흘림방지 · 등록") {
                        val recordedMachine =
                            row.device.takeIf { it in machines } ?: row.injection?.payload()
                                ?.optString("MACHINE")?.takeIf { it in machines }
                        if (recordedMachine == null) {
                            status.text = "추출자료의 사출기 호기를 확인할 수 없습니다."
                        } else openPairedSource(pair.injection.id, pair)
                    }
                } else {
                    label("$summary\n등록 대기 · $problem").setPadding(dp(8), dp(8), dp(8), dp(8))
                }
            }
            if (offset > 0) button("이전 페이지") { captureList(draft, offset - 20, pending) }
            if (hasMore) button("다음 페이지") { captureList(draft, offset + 20, pending) }
        }
    }

    /** Opens the 조회 screen with [entry] shown in the detail panel under the list, like AKEP #cpvcDetail. */
    private fun detail(entry: InjectionJournalStore.Entry) {
        dateFilter = productionDate(entry.form)
        list(selected = entry)
    }

    // Laid out like AKEP "CPVC 사출 공정 조회": filter bar, result table, then the selected journal below.
    private fun list(message: String = "", selected: InjectionJournalStore.Entry? = null) {
        show("CPVC 사출 공정 조회")
        val nav = LinearLayout(this).apply {
            gravity = Gravity.END
            panel.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        compactButton("미작성 OCR 자료", nav) { pendingCaptures() }
        compactButton("공정일지 등록", nav) { manualEntry() }
        val saved = drafts.list(owner)
        if (saved.isNotEmpty()) compactButton("임시저장 ${saved.size}건", nav) { openDraft() }

        val filter = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFF6F9FC.toInt())
                setStroke(dp(1), 0xFFBAC8D5.toInt())
            }
            panel.addView(
                this,
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(8) })
        }

        fun caption(text: String) = label(text, filter).apply {
            textSize = 13f
            setPadding(dp(8), 0, dp(4), 0)
        }
        caption("생산일자")
        val date = EditText(this).apply {
            setText(dateFilter.replace('-', '/'))
            hint = "전체"
            textSize = 14f
            isSingleLine = true
            filter.addView(this, LinearLayout.LayoutParams(dp(150), -2))
        }
        compactButton("달력", filter) { pickWorkDate(date) }
        caption("호기")
        val machine =
            choose("호기", listOf("") + machines, machineFilter, "전체", filter, showLabel = false)
        filter.getChildAt(filter.childCount - 1).layoutParams =
            LinearLayout.LayoutParams(dp(130), -2)
        caption("근무조")
        val shift = choose(
            "근무조",
            listOf("", "A", "B", "C", "D"),
            shiftFilter,
            "전체",
            filter,
            display = { shiftLabel(it) },
            showLabel = false
        )
        filter.getChildAt(filter.childCount - 1).layoutParams =
            LinearLayout.LayoutParams(dp(110), -2)
        compactButton("조회", filter) {
            val day = date.text.toString().trim().replace('/', '-')
            if (day.isNotEmpty() && !validDate(day)) {
                status.text = "생산일자를 YYYY/MM/DD 형식으로 입력하세요. 빈칸은 전체입니다."
                return@compactButton
            }
            dateFilter = day
            machineFilter = machine()
            shiftFilter = shift()
            list()
        }

        val listHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            panel.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val detailHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            panel.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        val day = dateFilter
        val selectedMachine = machineFilter
        val selectedShift = shiftFilter
        status.text = "목록 조회 중…"
        listJob = lifecycleScope.launch {
            try {
                val (all, fromServer) = withContext(Dispatchers.IO) { journalRows(day, selectedMachine) }
                val rows = all.filter { selectedShift.isBlank() || it.form.optString("shift") == selectedShift }
                val waiting = withContext(Dispatchers.IO) { store.pendingCount() }
                status.text = listOf(
                    message,
                    if (fromServer) "" else "서버에 연결하지 못해 이 태블릿에 저장한 본인 일지만 표시합니다.",
                    if (waiting > 0) "서버 등록 대기 ${waiting}건${if (JournalSync.batchMode(applicationContext)) " · 네트워크가 느려 5분마다 일괄 업로드합니다" else ""}." else ""
                ).filter(String::isNotBlank).joinToString("\n")
                if (waiting > 0) compactButton("대기 ${waiting}건 지금 서버 등록", nav) { uploadNow(selected) }
                val sheet = JournalEntrySheet(this@CpvcJournalActivity, listHost)
                val head = sheet.row()
                for ((title, span) in listOf(
                    "생산일자" to 2,
                    "측정시간" to 1,
                    "호기" to 1,
                    "근무조" to 1,
                    "품목" to 3,
                    "제품코드" to 2,
                    "등록자" to 2,
                    "사출·보압\n원본" to 1,
                    "계량·흘림방지\n원본" to 1,
                    "온도\n원본" to 1,
                    "상세" to 1,
                    "삭제" to 1
                )) sheet.text(head, title, span)
                if (rows.isEmpty()) {
                    sheet.text(sheet.row(), "조회된 공정일지가 없습니다.", 17, Color.WHITE, false)
                }
                for (entry in rows) {
                    val form = entry.form
                    val fill =
                        if (selected != null && sameJournal(entry, selected)) JournalEntrySheet.MANUAL else Color.WHITE
                    val row = sheet.row()
                    sheet.text(row, form.optString("date"), 2, fill, false)
                    sheet.text(row, form.optString("time"), 1, fill, false)
                    sheet.text(row, form.optString("machine"), 1, fill, false)
                    sheet.text(row, shiftLabel(form.optString("shift")), 1, fill, false)
                    sheet.text(
                        row,
                        listOf(
                            form.optString("item"),
                            form.optString("spec")
                        ).filter(String::isNotBlank).joinToString(" / "),
                        3,
                        fill,
                        false
                    ).gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    // 제품코드: kept with the journal, or (older journals) found from 품목·규격.
                    sheet.text(row, form.optString(PRODUCT_CODE).ifBlank {
                        JournalItemCatalog.codeFor(assets, form.optString("item"), form.optString("spec"))
                    }.ifBlank { "—" }, 2, fill, false)
                    sheet.text(row, form.optString("writerName").ifBlank { entry.owner.ifBlank { owner } } +
                        if (entry.pending) "\n(서버 대기)" else "", 2, fill, false)
                    // Original photos: the injection capture lives on the form, metering and 온도 under their own keys.
                    val metering = form.optString(meteringImageKey)
                    val temperature = form.optString(temperatureImageKey)
                    for (photos in listOf(
                        form,
                        metering.takeIf(String::isNotBlank)
                            ?.let { JSONObject().put(CaptureOriginals.KEY, it) },
                        temperature.takeIf(String::isNotBlank)
                            ?.let { JSONObject().put(CaptureOriginals.KEY, it) })) {
                        val cell = sheet.cell(row, 1, fill)
                        if (photos != null) CaptureOriginals.showIfAvailable(
                            this@CpvcJournalActivity, photos
                        ) { _, open ->
                            compactButton("보기", cell, open).fillCell()
                        }
                        if (cell.childCount == 0) label("—", cell).apply {
                            textSize = 12f; gravity = Gravity.CENTER
                        }
                    }
                    sheet.text(row, "상세", 1, fill, false).apply {
                        setTextColor(0xFF1565C0.toInt())
                        paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                        setOnClickListener { if (!busy) showDetail(detailHost, entry) }
                    }
                    if (canDelete(entry)) compactButton(
                        "삭제", sheet.cell(row, 1, fill)
                    ) { confirmDelete(entry) }.fillCell()
                    else sheet.text(row, "—", 1, fill, false)
                }
                val current =
                    selected?.let { chosen -> rows.firstOrNull { sameJournal(it, chosen) } ?: chosen }
                if (current != null) showDetail(detailHost, current)
                // Saves waiting for the server go up now unless the network was slow (then the 5-minute batch does it).
                if (waiting > 0 && !JournalSync.batchMode(applicationContext)) {
                    val report = withContext(Dispatchers.IO) { JournalSync.push(applicationContext, interactive = true) }
                    if (report.sent > 0) list(listOf(message, syncNote(report)).filter(String::isNotBlank).joinToString("\n"), selected)
                    else syncNote(report).takeIf(String::isNotBlank)?.let { status.text = it }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                status.text = "공정일지 목록을 조회하지 못했습니다. 조회를 다시 눌러 주세요."
            }
        }
    }

    /**
     * Journals for the 조회 list: every 사번's from the server, with this tablet's saves not uploaded yet in place of
     * (or added to) the server copy and its deletes not uploaded yet left out. Without the server: this tablet's own
     * journals only (second value false). Runs on the IO thread.
     */
    private fun journalRows(day: String, machine: String): Pair<List<InjectionJournalStore.Entry>, Boolean> {
        val local = store.list(owner, day, machine)
        val server = runCatching { JournalServer.search(day, machine) }
            .onFailure { CaptureDbLog.write("journal list from server failed ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull() ?: return local.sortedWith(listOrder) to false
        val unsent = store.unsent()
        val unsentIds = unsent.map { it.entry.uid }.toSet()
        val localById = local.associateBy { it.uid }
        fun matches(form: JSONObject) = (day.isEmpty() || productionDate(form) == day) &&
            (machine.isEmpty() || form.optString("machine") == machine)
        val rows = server.filter { it.uid !in unsentIds }.map { localById[it.uid] ?: it } +
            unsent.filter { !it.deleted && matches(it.entry.form) }.map { it.entry }
        return rows.sortedWith(listOrder) to true
    }

    /** 조회 목록 순서: 호기, 생산일자(측정일), 측정시간 오름차순. 시간이 없는 일지는 그 날짜의 맨 뒤. */
    private val listOrder = compareBy<InjectionJournalStore.Entry>(
        { it.form.optString("machine").trim() },
        { it.form.optString("date") },
        { it.form.optString("time").trim().ifEmpty { "99:99" }.padStart(5, '0') }
    )

    private fun productionDate(form: JSONObject) =
        ProductionDay.of(form.optString("date"), form.optString("time"))

    private fun sameJournal(a: InjectionJournalStore.Entry, b: InjectionJournalStore.Entry) =
        if (a.uid.isNotBlank() && b.uid.isNotBlank()) a.uid == b.uid else a.id > 0 && a.id == b.id

    private fun syncNote(report: JournalSync.Report): String = when {
        report.missingTable -> "서버 공정일지 테이블이 없어 이 태블릿에 보관합니다(대기 ${report.left}건)."
        report.busy -> "서버 등록 중입니다."
        report.left == 0 && report.sent > 0 -> "서버 등록을 마쳤습니다(${report.sent}건)."
        report.slow -> "네트워크가 느려 5분마다 일괄 업로드합니다(대기 ${report.left}건)."
        report.error != null -> "서버 등록에 실패했습니다. 5분마다 다시 올립니다(대기 ${report.left}건)."
        else -> ""
    }

    /** 대기 n건 지금 서버 등록: sends everything waiting now, even in batch mode. */
    private fun uploadNow(selected: InjectionJournalStore.Entry?) {
        runTask({ JournalSync.push(applicationContext, interactive = false) }) { report ->
            list(syncNote(report), selected)
        }
    }

    /** Only the registrant (the 사번 that saved the journal) may edit or delete it. */
    private fun canDelete(entry: InjectionJournalStore.Entry) =
        entry.owner.isNotBlank() && entry.owner == owner

    /** The registrant's journal with its row on this tablet: one saved on another tablet is copied here first. */
    private fun local(entry: InjectionJournalStore.Entry) =
        if (entry.id > 0) entry else store.adopt(owner, entry)

    private fun confirmDelete(entry: InjectionJournalStore.Entry) {
        if (!canDelete(entry)) {
            status.text = "등록자만 삭제할 수 있습니다."
            return
        }
        AlertDialog.Builder(this).setTitle("공정일지 삭제").setMessage("선택한 일지를 삭제하시겠습니까?\n서버에서도 삭제되어 다른 사람의 조회에서도 사라집니다.")
            .setNegativeButton("취소", null).setPositiveButton("삭제") { _, _ ->
                runTask({ store.delete(owner, local(entry).id) }) {
                    list("공정일지를 삭제했습니다.")
                }
            }.show()
    }

    /** Read-only journal in the AKEP form layout, rendered into [host] under the result table. */
    private fun showDetail(host: LinearLayout, entry: InjectionJournalStore.Entry) {
        val form = entry.form
        saveScreen = { saveForm(it, form, entry.id, entry.source, detail = true) }
        host.removeAllViews()
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            host.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        label("CPVC 사출 공정", header).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        var printable: View? = null
        compactButton("출력", header) { printJournal(form, printable) }
        if (canDelete(entry)) compactButton("수정", header) {
            if (entry.id > 0) editor(form, entry.id, entry.source)
            else runTask({ local(entry) }) { mine -> editor(mine.form, mine.id, mine.source) }
        }
        if (canDelete(entry)) compactButton("삭제", header) { confirmDelete(entry) }
        val info = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            host.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val source =
            form.optString("requestId").takeIf(String::isNotBlank)?.let { " · 수집 자료 $it" }.orEmpty()
        label("등록자 ${form.optString("writerName").ifBlank { owner }}$source", info).apply {
            textSize = 13f
            setPadding(0, 0, dp(12), 0)
        }
        val previousStatus = label("", info).apply { textSize = 13f }
        val photos =
            LinearLayout(this).apply { host.addView(this, LinearLayout.LayoutParams(-1, -2)) }
        showSourcePhotos(form) { title, click -> compactButton(title, photos, click) }

        val sheet = JournalEntrySheet(this, host)
        printable = sheet.view
        val measurements = journalMeasurements(form.optJSONObject("measurements"))
        val labels = form.optJSONObject("labels") ?: JSONObject()
        fun value(key: String) = form.optString(key).ifBlank { measurements.optString(key) }
        fun show(row: LinearLayout, text: String, span: Int = 1, fill: Int = Color.WHITE) =
            sheet.text(row, text.ifBlank { "—" }, span, fill, bold = text.isNotBlank())

        val previous = linkedMapOf<String, TextView>()
        val placed = mutableSetOf<String>()

        val basic = sheet.row()
        sheet.text(basic, "기본정보")
        val basicRows = sheet.group(basic, 15)
        val first = sheet.subRow(basicRows)
        sheet.text(first, "근무조", 2)
        show(first, shiftLabel(form.optString("shift")))
        sheet.text(first, "작성일")
        show(first, form.optString("date").replace('-', '/'), 3)
        sheet.text(first, "작성시간 (24h)", 2)
        show(first, form.optString("time"), 2)
        sheet.text(first, "등록분류", 2)
        show(first, form.optString("registrationType"), 2)
        val second = sheet.subRow(basicRows)
        sheet.text(second, "호기")
        show(second, form.optString("machine"))
        sheet.text(second, "품목")
        show(second, form.optString("item"), 5)
        sheet.text(second, "규격")
        show(second, form.optString("spec"), 2)
        sheet.text(second, "제품코드")
        show(second, form.optString(PRODUCT_CODE).ifBlank {
            JournalItemCatalog.codeFor(assets, form.optString("item"), form.optString("spec"))
        }).cellWeight(1.5f)
        sheet.text(second, "캐비티수")
        show(second, form.optString("cavity")).cellWeight(0.5f)

        fun valueRows(
            title: String,
            columns: Map<String, String>,
            bands: List<Pair<String?, Int>> = emptyList()
        ) {
            val headings = sheetHeader(sheet, title, columns, bands)
            // s.p row (사출부 온도 설정온도) above 이전값, as on the paper form.
            val setpoints = form.optJSONObject(SET_POINTS) ?: JSONObject()
            val sp = if (columns.keys.any { it in setPointColumns }) sheet.row()
                .also { sheet.text(it, "설정온도") } else null
            val prior = sheet.row()
            sheet.text(prior, "이전값")
            val actual = sheet.row()
            sheet.text(actual, "실측값")
            for (key in columns.keys) {
                if (sp != null) {
                    if (key in setPointColumns) show(sp, setpoints.optString(key)) else sheet.text(
                        sp, "", 1, Color.WHITE, false
                    )
                }
                previous[key] =
                    sheet.text(prior, "—", fill = JournalEntrySheet.PREVIOUS, bold = false)
                show(actual, value(key))
                placed += key
            }
            val remaining = 15 - columns.size
            if (remaining > 0) {
                sheet.text(headings, "", remaining)
                if (sp != null) sheet.text(sp, "", remaining, Color.WHITE, false)
                sheet.text(prior, "", remaining, JournalEntrySheet.PREVIOUS, false)
                sheet.text(actual, "", remaining, Color.WHITE, false)
            }
        }
        for (block in sheetBlocks) valueRows(block.title, block.columns, block.bands)

        val totals = JournalTotals { key ->
            value(key).toBigDecimalOrNull()
                ?.let { if (key == "shot" || key == "product") it.movePointLeft(3) else it }
        }
        val timeRow = sheet.row()
        val timeRows = sheet.group(timeRow, 6)
        val timeHead = sheet.subRow(timeRows)
        sheet.text(timeHead, "시간 (초)")
        timeColumns.values.forEach { sheet.text(timeHead, it) }
        val timePrior = sheet.subRow(timeRows)
        sheet.text(timePrior, "이전값")
        val timeActual = sheet.subRow(timeRows)
        sheet.text(timeActual, "실측값")
        for (key in timeColumns.keys) {
            previous[key] =
                sheet.text(timePrior, "—", fill = JournalEntrySheet.PREVIOUS, bold = false)
            show(timeActual, value(key))
            placed += key
        }
        val extraRows = sheet.group(timeRow, 10)
        val extraTop = sheet.subRow(extraRows)
        for ((key, title) in extraTopColumns) {
            sheet.text(extraTop, title)
            show(extraTop, value(key))
            placed += key
        }
        sheet.text(extraTop, "개당 C/T (실측)")
        show(
            extraTop,
            JournalTotals.display(totals.ct ?: BigDecimal.ZERO, 2),
            fill = JournalEntrySheet.CALCULATED
        )
        val extraBottom = sheet.subRow(extraRows)
        for ((key, title) in extraBottomColumns) {
            sheet.text(extraBottom, title)
            show(extraBottom, value(key))
            placed += key
        }
        sheet.text(extraBottom, "개당 C/T (표준)")
        show(extraBottom, form.optString("standardCt"))

        val others = measurements.keys().asSequence().filter {
                it !in placed && it != "PRODUCT_WEIGHT" && measurements.optString(it).isNotBlank()
            }.toList()
        for (keys in others.chunked(15)) valueRows(
            "기타 측정값", keys.associateWith { labels.optString(it, it) })

        val bottom = sheet.row()
        sheet.text(bottom, "중량 (g)")
        val weight = sheet.group(bottom, 5)
        for ((left, right) in weightRows) {
            val row = sheet.subRow(weight)
            sheet.text(row, left.second, 2)
            show(row, totals.text(left.first))
            sheet.text(row, right.second)
            show(row, totals.text(right.first))
        }
        sheet.text(bottom, "특이사항")
        show(bottom, form.optString("remarks"), 9).gravity = Gravity.TOP or Gravity.START

        fun showPrior(prior: JSONObject?) {
            val priorValues = journalMeasurements(prior?.optJSONObject("measurements"))
            previous.forEach { (key, view) ->
                view.text = (prior?.optString(key).orEmpty()
                    .ifBlank { priorValues.optString(key) }).ifBlank { "—" }
            }
        }
        // 이전값 saved with the journal (as shown on the entry form when it was saved) take precedence;
        // journals saved before that was kept are looked up now. So are those saved as "none on AKEP": until 1.3.57
        // only AKEP's own table was searched, not the journals of this app.
        val stored = form.optJSONObject(PREVIOUS_VALUES)
        if (stored != null && (stored.optBoolean("found") || stored.optString("origin") != "AKEP")) {
            val origin = stored.optString("origin").ifBlank { "AKEP" }
            if (stored.optBoolean("found")) {
                previousStatus.text = "이전값 (저장 시 $origin) · ${
                    stored.optString("date").replace('-', '/')
                } ${stored.optString("time")}"
                showPrior(stored)
            } else {
                previousStatus.text = "저장 시 ${origin}에 이전 일지가 없었습니다."
                showPrior(null)
            }
        } else loadPrevious(
            form.optString("machine"),
            form.optString("date"),
            form.optString("time"),
            form.optString("item"),
            form.optString("spec"),
            form.optString("requestId"),
            { entry.uid },
            previousStatus,
            showValues = ::showPrior
        )
        scroll.post { scroll.smoothScrollTo(0, host.top) }
    }

    /** Prints the shown journal on A4 landscape (printer or PDF) through the Android print dialog. */
    private fun printJournal(form: JSONObject, sheet: View?) {
        val date = form.optString("date")
        val machine = form.optString("machine")
        val shift = shiftLabel(form.optString("shift"))
        val item = listOf(form.optString("item"), form.optString("spec")).filter(String::isNotBlank)
            .joinToString(" / ")
        val subtitle = listOf(
            "작성일 ${date.replace('-', '/')} ${form.optString("time")}".trim(),
            "호기 $machine",
            "근무조 $shift",
            item,
            "등록자 ${form.optString("writerName").ifBlank { owner }}"
        ).filter(String::isNotBlank).joinToString("  ·  ")
        val job =
            listOf("CPVC사출공정", date, machine, shift).filter(String::isNotBlank).joinToString("_")
        val started = sheet != null && runCatching {
            JournalPrint.print(this, job, "CPVC 사출 공정", subtitle, sheet)
        }.getOrDefault(false)
        if (!started) status.text = "출력할 화면을 준비하지 못했습니다. 잠시 후 다시 눌러 주세요."
    }

    /** Header rows of one form block; returns the row that carries the column headings. */
    private fun sheetHeader(
        sheet: JournalEntrySheet,
        title: String,
        columns: Map<String, String>,
        bands: List<Pair<String?, Int>>
    ): LinearLayout {
        val headings = sheet.row()
        sheet.text(headings, title)
        if (bands.isEmpty()) columns.values.forEach { sheet.text(headings, it) }
        else {
            val names = columns.values.iterator()
            for ((band, span) in bands) {
                if (band == null) repeat(span) { sheet.text(headings, names.next()) }
                else {
                    val stack = sheet.group(headings, span)
                    sheet.text(sheet.subRow(stack), band, span)
                    val below = sheet.subRow(stack)
                    repeat(span) { sheet.text(below, names.next()) }
                }
            }
        }
        return headings
    }

    /** Puts a compact button at the right end of the screen title row. */
    /**
     * The CP HMI capture menus (moved here from the main menu; PB stays there): registration when [history] is
     * false, otherwise their saved-data lists. [journalCapture] is the capture the open form already holds. Coming back refreshes the pending list.
     */
    private fun hmiMenu(history: Boolean, machine: String = "", journalCapture: String = "") {
        // Top row 컬러, bottom row 모노; each row 사출 → 계량 → 온도.
        val color = listOf(
            Triple(
                "사출/보압(c)",
                if (history) Cp3HistoryActivity::class.java else Cp3Activity::class.java,
                ""
            ), Triple(
                "계량/흘림방지(c)",
                if (history) Cp3HistoryActivity::class.java else ColoredMeteringActivity::class.java,
                if (history) Cp3TableReader.METERING else ""
            )
        ) + if (history) emptyList() else listOf(
            // 온도 screens fill the open form directly (사출부 온도 NH·H4~H1, 유온온도); they keep no capture history.
            Triple("온도(c)", TemperatureCaptureActivity::class.java, TemperatureCaptureActivity.COLOR)
        )
        val mono = listOf(
            Triple(
                "사출/보압(m)",
                if (history) Cp14HistoryActivity::class.java else Cp14Activity::class.java,
                ""
            ), Triple(
                "계량/배압(m)",
                if (history) Cp14HistoryActivity::class.java else Cp14Activity::class.java,
                Cp14TableReader.METERING
            )
        ) + if (history) emptyList() else listOf(
            Triple("온도(m)", TemperatureCaptureActivity::class.java, TemperatureCaptureActivity.MONO)
        )
        lateinit var dialog: AlertDialog
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        // From the form's HMI button a 호기 is known: CPS01~CPS06·CPS16 have the color HMI, the others the mono one.
        val rows = listOf(color to R.color.tkg_green, mono to R.color.mono_gray).let { both ->
            when {
                machine.isBlank() -> both
                machine in colorHmiMachines -> both.take(1)
                else -> both.drop(1)
            }
        }
        rows.forEach { (menus, tint) ->
            val row = LinearLayout(this)
            menus.forEach { (title, target, screenType) ->
                row.addView(Button(this).apply {
                    text = title
                    textSize = 13f
                    isAllCaps = false
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(dp(4), 0, dp(4), 0)
                    backgroundTintList = ColorStateList.valueOf(
                        androidx.core.content.ContextCompat.getColor(this@CpvcJournalActivity, tint)
                    )
                    setTextColor(Color.WHITE)
                    setOnClickListener {
                        dialog.dismiss()
                        refreshOnReturn = true
                        captureLauncher.launch(Intent(this@CpvcJournalActivity, target).apply {
                            putExtra("empNo", owner)
                            putExtra("empName", intent.getStringExtra("empName").orEmpty())
                            putExtra("fromMenu", history)
                            putExtra(FROM_JOURNAL, true)
                            if (machine.isNotBlank()) {
                                putExtra(MACHINE_NO, machine)
                                putExtra(JOURNAL_CAPTURE, journalCapture)
                            }
                            putExtra("screenType", screenType)
                        })
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        dialog = AlertDialog.Builder(this).setTitle(if (history) "HMI 추출 조회" else "HMI 데이타 추출")
            .setView(grid).setNegativeButton("닫기", null).show()
    }

    override fun onRestart() {
        super.onRestart()
        if (refreshOnReturn) {
            refreshOnReturn = false
            val state = Bundle().also(saveScreen)
            if (state.getBoolean("pendingSelection")) state.getString("form")
                ?.let { captureList(JSONObject(it), pending = true) }
        }
    }

    /** Adds a small button at the right of the screen title; later calls add to the same row. */
    private fun titleButton(title: String, click: () -> Unit) {
        val row = (panel.getChildAt(0) as? LinearLayout)?.takeIf { it.tag == "titleRow" } ?: run {
            val heading = panel.getChildAt(0)
            panel.removeViewAt(0)
            LinearLayout(this).apply {
                tag = "titleRow"
                gravity = Gravity.CENTER_VERTICAL
                addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
                panel.addView(this, 0, LinearLayout.LayoutParams(-1, -2))
            }
        }
        compactButton(title, row, click)
    }

    private fun compactButton(title: String, container: LinearLayout, click: () -> Unit) =
        Button(this).apply {
            text = title
            textSize = 12f
            isAllCaps = false
            minHeight = dp(36)
            minimumHeight = dp(36)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { if (!busy) click() }
            container.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }

    /** As wide as its list cell with the title on one line: on a phone the usual padding left no room for it. */
    private fun Button.fillCell() {
        maxLines = 1
        setPadding(0, 0, 0, 0)
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    /** Shows the 이전값 of the same 호기·품목·규격 ([JournalPreviousLookup]) and reports a definite answer to [loaded]. */
    private fun loadPrevious(
        machine: String,
        date: String,
        time: String,
        item: String,
        spec: String,
        requestId: String,
        uid: () -> String,
        notice: TextView,
        loaded: (JSONObject?, String) -> Unit = { _, _ -> },
        showValues: (JSONObject?) -> Unit
    ) {
        previousJob?.cancel()
        showValues(null)
        if (machine.isBlank() || !validDate(date) || item.isBlank() || spec.isBlank()) {
            notice.text = "호기·품목·규격을 입력하면 이전값이 표시됩니다."
            return
        }
        notice.text = "이전값 조회 중…"
        previousJob = lifecycleScope.launch {
            delay(250)
            try {
                val (prior, origin, failed) = withContext(Dispatchers.IO) {
                    JournalPreviousLookup.find(
                        store, owner,
                        JournalPreviousLookup.Query(machine, date, time, item, spec, uid(), requestId)
                    )
                }
                notice.text = when {
                    prior != null -> "이전값 ($origin) · ${
                        prior.optString("date").replace('-', '/')
                    } ${prior.optString("time")}" + if (failed) " · 서버 일부 조회 실패" else ""

                    failed -> "이전값 조회에 실패했습니다. 네트워크 연결을 확인하세요."
                    else -> "같은 호기·품목·규격의 이전 일지가 없습니다."
                }
                // Only a definite answer replaces the 이전값 kept with the journal; a failed lookup keeps it.
                if (prior != null || !failed) loaded(prior, origin)
                showValues(prior)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notice.text = "이전값을 조회하지 못했습니다."
            }
        }
    }

    /** Blank journal typed in by hand, without an OCR capture behind it. */
    private fun manualEntry() {
        val saved = drafts.list(owner)
        val blank = {
            editor(
                JSONObject().put(MANUAL, true).put("date", today())
                    .put("time", SimpleDateFormat("HH:mm", Locale.US).format(Date())),
                draftChecked = true
            )
        }
        // The blank form opens behind; 임시저장 journals of this 사번 are offered over it first.
        blank()
        if (saved.isEmpty()) return
        lateinit var ask: () -> Unit
        // The blank form shares its 임시저장 slot with a hand-written draft, so starting over drops that one.
        fun fresh() {
            if (drafts.find(owner, null, null) == null) return
            AlertDialog.Builder(this).setCancelable(false)
                .setMessage("직접 작성 중이던 임시저장 내용은 삭제됩니다. 새로 작성하시겠습니까?")
                .setNegativeButton("돌아가기") { _, _ -> ask() }
                .setPositiveButton("새로 작성") { _, _ -> drafts.delete(owner, null, null) }.show()
        }
        ask = { draftPicker(cancelable = false, closeTitle = "새로 작성", onClose = ::fresh) }
        ask()
    }

    /** One line naming a 임시저장 journal (작성일 · 호기 · 근무조 · 품목) and a second with when it was kept. */
    private fun draftName(draft: JournalDraftStore.Draft): String {
        val form = draft.form
        val machine = form.optString("machine").let { if (it.isBlank()) "" else "${it}호기" }
        val title = listOf(
            form.optString("date").replace('-', '/'),
            machine,
            shiftLabel(form.optString("shift")),
            form.optString("item")
        ).filter(String::isNotBlank).joinToString(" · ").ifBlank { "작성 중 일지" }
        val time = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(draft.savedAt))
        return "$title\n${if (draft.id != null) "수정" else "신규"} · 임시저장 $time"
    }

    /** Lists this 사번's 임시저장 journals; choosing one reopens it as it was left. */
    private fun openDraft() {
        if (drafts.list(owner).isEmpty()) {
            list("임시저장된 공정일지가 없습니다.")
            return
        }
        draftPicker(cancelable = true, closeTitle = "닫기") { list() }
    }

    /**
     * This 사번's 임시저장 journals (only the 사번's own are kept here), newest first: touching one reopens it,
     * its 삭제 button drops it after a confirmation. [onClose] runs on [closeTitle] or once the last one is deleted.
     */
    private fun draftPicker(cancelable: Boolean, closeTitle: String, onClose: () -> Unit) {
        val saved = drafts.list(owner).toMutableList()
        if (saved.isEmpty()) {
            onClose()
            return
        }
        lateinit var dialog: AlertDialog
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        fun title() = if (saved.size == 1) "임시저장된 공정일지 · 불러오시겠습니까?"
        else "임시저장 ${saved.size}건 · 불러올 일지를 선택하세요"
        for (draft in saved.toList()) {
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            row.addView(TextView(this).apply {
                text = draftName(draft)
                textSize = 15f
                setTextColor(JournalEntrySheet.INK)
                setPadding(dp(4), dp(8), dp(8), dp(8))
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener {
                    dialog.dismiss()
                    editor(draft.form, draft.id, draft.source, draftChecked = true)
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply {
                text = "불러오기"
                isAllCaps = false
                setOnClickListener {
                    dialog.dismiss()
                    editor(draft.form, draft.id, draft.source, draftChecked = true)
                }
            })
            row.addView(Button(this).apply {
                text = "삭제"
                isAllCaps = false
                setTextColor(JournalEntrySheet.REQUIREDINK)
                setOnClickListener {
                    AlertDialog.Builder(this@CpvcJournalActivity)
                        .setMessage("${draftName(draft)}\n\n이 임시저장 내용을 삭제하시겠습니까? 삭제하면 되돌릴 수 없습니다.")
                        .setNegativeButton("취소", null).setPositiveButton("삭제") { _, _ ->
                            drafts.delete(owner, draft.id, draft.source)
                            saved.remove(draft)
                            rows.removeView(row)
                            if (saved.isEmpty()) {
                                dialog.dismiss()
                                onClose()
                            } else dialog.setTitle(title())
                        }.show()
                }
            })
            rows.addView(row)
        }
        dialog = AlertDialog.Builder(this).setTitle(title()).setCancelable(cancelable)
            .setView(ScrollView(this).apply { addView(rows) })
            .setNegativeButton(closeTitle) { _, _ -> onClose() }.create()
        if (cancelable) dialog.setOnCancelListener { onClose() }
        dialog.show()
    }

    private fun editor(
        original: JSONObject,
        id: Long? = null,
        source: String? = null,
        draftChecked: Boolean = false,
        // HMI 추출값 just brought in: kept as 임시저장 at once, before anything is typed.
        draftNow: Boolean = false
    ) {
        // A manual (blank) new journal has no capture source, so 호기·작성일·품목 stay editable.
        val manual = id == null && original.optBoolean(MANUAL)
        if (id == null && source.isNullOrBlank() && !manual) {
            sourceSelection(
                original.optString("date").ifBlank(::today), original.optString("machine")
            )
            return
        }
        // A draft left for this journal (crash, closed app, failed save) is offered before starting over.
        val draft = if (draftChecked) null else drafts.find(owner, id, source)
        if (draft != null) {
            val time = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(draft.savedAt))
            AlertDialog.Builder(this).setTitle("임시저장된 작성 내용")
                .setMessage("$time 에 임시저장된 작성 내용이 있습니다. 불러오시겠습니까?\n새로 작성하면 임시저장 내용은 삭제됩니다.")
                .setCancelable(false).setPositiveButton("불러오기") { _, _ ->
                    editor(
                        draft.form, id, source, draftChecked = true
                    )
                }.setNegativeButton("새로 작성") { _, _ ->
                    drafts.delete(owner, id, source)
                    editor(original, id, source, draftChecked = true, draftNow = draftNow)
                }.show()
            return
        }
        show(if (id == null) "CPVC 사출 공정 등록" else "사출 공정 수정")
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            panel.addView(this)
        }
        // To the left of the buttons, one below the other: source summary and 이전값 notice. Messages get a full-width
        // line under them. Side by side, a long message (HMI·온도 반영) squeezed its neighbours into tall columns.
        val sourceInfo = original.optString("requestId").takeIf(String::isNotBlank)?.let {
            val count = original.optInt("sourceMeasurementCount", -1)
            if (count >= 0) "추출자료 $it · 실측값 ${count}개 반영" else "선택한 추출자료 번호 $it"
        }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            toolbar.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        if (sourceInfo != null) label(sourceInfo, info).apply {
            textSize = 14f
            setPadding(0, 0, dp(12), 0)
        }
        // Messages (호기를 먼저 선택하세요 …): the line is gone while there is none.
        (status.parent as? ViewGroup)?.removeView(status)
        panel.addView(status, LinearLayout.LayoutParams(-1, -2))
        status.textSize = 14f
        val previousStatus = label("", info).apply { textSize = 14f }
        fun action(title: String, click: () -> Unit) = Button(this).apply {
            text = title
            setOnClickListener { if (!busy) click() }
            toolbar.addView(this)
        }
        action("저장 취소") {
            AlertDialog.Builder(this).setMessage("작성 중인 변경을 취소하시겠습니까?\n임시저장한 내용도 삭제됩니다.")
                .setNegativeButton("계속 작성", null).setPositiveButton("취소") { _, _ ->
                    saveDraft = { false }
                    drafts.delete(owner, id, source)
                    if (id == null) list() else detail(store.byId(id) ?: InjectionJournalStore.Entry(id, source, original))
                }.show()
        }
        val saveButton = action("업로드(Upload)") {}.apply {
            // Green with white bold text, so the button that sends the journal stands out.
            isAllCaps = false
            backgroundTintList = ColorStateList.valueOf(0xFF2E7D32.toInt())
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }
        val detailTable = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(detailTable, LinearLayout.LayoutParams(-1, -2))
        val sheet = JournalEntrySheet(this, detailTable)
        val fields = linkedMapOf<String, () -> String>()
        val edits = linkedMapOf<String, EditText>()
        val lookupInputs = mutableListOf<EditText>()
        val previousBasic = linkedMapOf<String, TextView>()
        val previousMeasurements = linkedMapOf<String, TextView>()
        val measurements = journalMeasurements(original.optJSONObject("measurements"))
        var material = measurements.optString("MATERIAL")
        val materialOptions = (listOf(
            "한화",
            "세끼스이",
            "가네까",
            "가오싱"
        ) + listOf(material).filter(String::isNotBlank)).distinct()
        val cpvc = manual || original.optString("machine") in MachineNoPicker.numbers
        var catalogItemSelected = original.optBoolean("catalogItemSelected")
        lateinit var machineSelector: Spinner
        // Input backgrounds: values taken from the HMI capture are pink until changed; values typed by keyboard
        // are green and stay so after saving ("typedFields"); values filled by a lookup (품목 선택) keep the cell's fill.
        val hmiKeys =
            listOf("injectionFields", "meteringFields", "temperatureFields").flatMap { name ->
                original.optJSONArray(name)
                    ?.let { array -> (0 until array.length()).map(array::optString) }.orEmpty()
            }.toSet()
        val typedKeys = original.optJSONArray("typedFields")
            ?.let { array -> (0 until array.length()).map(array::optString) }.orEmpty()
            .toMutableSet()
        var filling = false
        // Per input key: its control, its name in save messages, and how to redraw it without the error border.
        val controls = linkedMapOf<String, View>()
        val titles = mutableMapOf<String, String>()
        val markers = mutableMapOf<String, () -> Unit>()
        // Fill of the inputs being built (blank or looked up): white at the top, the HMI pink for the first 실측값 row,
        // light green for everything below it (light yellow there once an HMI value is in).
        var cellFill = Color.WHITE
        fun sheetEdit(
            cell: LinearLayout,
            key: String,
            title: String,
            initial: String,
            type: Int,
            filled: Int = cellFill
        ) = EditText(this).apply {
            this.id = View.generateViewId()
            contentDescription = title
            controls[key] = this
            titles.getOrPut(key) { title.substringBefore(" (") }
            inputType = type
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = dp(32)
            setPadding(dp(2), dp(3), dp(2), dp(3))
            setTypeface(typeface, Typeface.BOLD)
            setSingleLine(type and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0)
            fun mark() {
                error = null
                background = sheet.box(
                    when {
                        text.isBlank() -> filled
                        key in typedKeys -> JournalEntrySheet.TYPEDFILL
                        key in hmiKeys && filled == JournalEntrySheet.BELOWFILL -> JournalEntrySheet.BELOWHMIFILL
                        key in hmiKeys -> JournalEntrySheet.HMIFILL
                        else -> filled
                    }
                )
                setTextColor(
                    if (key in typedKeys || key in hmiKeys) JournalEntrySheet.MARKEDINK else JournalEntrySheet.INK
                )
            }
            setText(initial)
            mark()
            markers[key] = ::mark
            doAfterTextChanged {
                if (hasFocus() && !filling) typedKeys += key
                else if (filling) typedKeys -= key
                mark()
            }
            cell.addView(this, LinearLayout.LayoutParams(-1, -2))
        }

        fun TextView.required() = apply { setTextColor(JournalEntrySheet.REQUIREDINK) }
        fun input(
            cell: LinearLayout,
            key: String,
            title: String,
            type: Int = InputType.TYPE_CLASS_TEXT,
            caption: Boolean = true
        ) {
            val initial = original.optString(key).ifBlank {
                if (key == "product") original.optJSONObject("measurements")
                    ?.optString("PRODUCT_WEIGHT").orEmpty() else ""
            }
            // Weights are entered in grams (one decimal). shot/product are stored in grams already;
            // standardWeight/insertUnitWeight stay stored in kilograms, so they convert both ways.
            val grams = key == "shot" || key == "product"
            val storedKilograms = key == "standardWeight" || key == "insertUnitWeight"
            val display = when {
                key == "date" -> initial.replace('-', '/')
                grams -> initial.toBigDecimalOrNull()?.setScale(1, RoundingMode.HALF_UP)
                    ?.toPlainString() ?: initial

                storedKilograms -> initial.toBigDecimalOrNull()?.movePointRight(3)
                    ?.setScale(1, RoundingMode.HALF_UP)?.toPlainString() ?: initial

                else -> initial
            }
            if (caption) label(title, cell).apply {
                textSize = 12f
                if (key == "remarks") setTextColor(JournalEntrySheet.INK)
            }
            val view = sheetEdit(
                cell,
                key,
                title,
                display,
                type
            )
            edits[key] = view
            if (key in listOf("date", "time", "item", "spec")) lookupInputs += view
            fields[key] = {
                val entered = view.text.toString().trim()
                when {
                    key == "date" -> entered.replace('/', '-')
                    storedKilograms -> entered.toBigDecimalOrNull()?.movePointLeft(3)
                        ?.stripTrailingZeros()?.toPlainString() ?: entered

                    else -> entered
                }
            }
        }

        fun pick(
            cell: LinearLayout,
            key: String,
            title: String,
            options: List<String>,
            initial: String = original.optString(key)
        ) {
            val choices = listOf("") + options
            fields[key] = choose(
                title,
                choices,
                initial,
                "선택",
                cell,
                display = { value -> if (key == "shift") shiftLabel(value) else value },
                showLabel = false,
                boldValue = true
            )
            val spinner = cell.getChildAt(cell.childCount - 1) as Spinner
            spinner.minimumHeight = dp(32)
            fun mark() {
                spinner.background = sheet.box(Color.WHITE)
            }
            mark()
            controls[key] = spinner
            titles[key] = title
            markers[key] = ::mark
            if (key == "machine") machineSelector = spinner
            else spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?, view: View?, position: Int, id: Long
                ) = mark()

                override fun onNothingSelected(parent: AdapterView<*>?) = mark()
            }
        }

        val basic = sheet.row()
        sheet.text(basic, "기본정보")
        val basicRows = sheet.group(basic, 15)
        val first = sheet.subRow(basicRows)
        sheet.text(first, "근무조", 2).required()
        pick(sheet.cell(first), "shift", "근무조", listOf("A", "B", "C", "D"))
        sheet.text(first, "작성일").required()
        val dateCell = sheet.cell(first, 3)
        val dateControls =
            LinearLayout(this).apply { dateCell.addView(this, LinearLayout.LayoutParams(-1, -2)) }
        // 작성일 takes about two thirds of its cell, the 달력 button the rest.
        val dateInput = LinearLayout(this).apply {
            dateControls.addView(
                this, LinearLayout.LayoutParams(0, -2, 0.65f)
            )
        }
        input(dateInput, "date", "작성일 (YYYY/MM/DD)", caption = false)
        edits.getValue("date").textSize = 14f
        dateControls.addView(Button(this).apply {
            text = "달력"
            textSize = 11f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(32)
            minimumHeight = dp(32)
            setPadding(dp(4), 0, dp(4), 0)
            isEnabled = id != null || manual
            setOnClickListener { pickWorkDate(edits.getValue("date")) }
        }, LinearLayout.LayoutParams(0, -2, 0.35f))
        sheet.text(first, "작성시간 (24h)").required().cellWeight(1.5f)
        val timeCell = sheet.cell(first).apply { cellWeight(1.1f) }
        input(timeCell, "time", "작성시간 (24h)", caption = false)
        edits.getValue("time").textSize = 14f
        sheet.text(first, "등록분류").required()
        val typeCell = sheet.cell(first).apply { cellWeight(1.4f) }
        pick(typeCell, "registrationType", "등록분류", listOf("양산품", "초도품", "4M"))
        // 제품코드 (품번) comes with the 품목 chosen from the catalog; it is not typed.
        sheet.text(first, "제품코드")
        input(sheet.cell(first, 2), PRODUCT_CODE, "제품코드", caption = false)

        val second = sheet.subRow(basicRows)
        sheet.text(second, "호기").required()
        pick(sheet.cell(second), "machine", "호기", machines)
        sheet.text(second, "품목").required()
        val itemCell = sheet.cell(second, 5)
        input(itemCell, "item", "품목", caption = false)
        // The 품목 input shares its cell with the 품목 선택 button on one line.
        val itemLine = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        edits.getValue("item").let { itemInput ->
            itemCell.removeView(itemInput)
            itemLine.addView(itemInput, LinearLayout.LayoutParams(0, -2, 1f))
        }
        itemCell.addView(itemLine, LinearLayout.LayoutParams(-1, -2))
        sheet.text(second, "규격").required()
        input(sheet.cell(second, 2), "spec", "규격", caption = false)
        edits.getValue(PRODUCT_CODE).apply {
            textSize = 12f
            isFocusable = false
            isCursorVisible = false
            // A journal written before 제품코드 was kept gets it from its 품목·규격 when opened.
            if (text.isBlank()) {
                val item = original.optString("item")
                val spec = original.optString("spec")
                if (item.isNotBlank() && spec.isNotBlank()) setText(JournalItemCatalog.codeFor(assets, item, spec))
            }
        }
        // The catalog's 캐비티수 shows in the title, "캐비티수:(4)"; the input is only what the operator types.
        val cavityTitle = sheet.text(second, "캐비티수").apply { cellWeight(1.7f) }
        var standardCavity = ""
        fun showStandardCavity(value: String) {
            standardCavity = value
            cavityTitle.text = if (value.isBlank()) "캐비티수" else "캐비티수:($value)"
        }
        showStandardCavity(original.optString(STANDARD_CAVITY).ifBlank {
            JournalItemCatalog.cavityFor(assets, original.optString("item"), original.optString("spec"))
        })
        fields[STANDARD_CAVITY] = { standardCavity }
        val cavityCell = sheet.cell(second).apply { cellWeight(2.3f) }
        input(cavityCell, "cavity", "캐비티수", InputType.TYPE_CLASS_NUMBER, caption = false)
        // The capture round is submitted with the journal but does not occupy a column in the printed form.
        fields["round"] = { original.optString("round") }

        val materialButton = Button(this).apply {
            text = material.ifBlank { "선택" }
            textSize = 12f
            minHeight = dp(32)
            minimumHeight = dp(32)
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            background = sheet.box(JournalEntrySheet.BELOWFILL)
            setTextColor(JournalEntrySheet.INK)
            contentDescription = "원료명 선택"
            setTypeface(typeface, Typeface.BOLD)
        }

        fun selectMaterial() {
            selectOption("원료명 선택", materialOptions) { selected ->
                material = selected
                materialButton.text = selected
                materialButton.background = sheet.box(JournalEntrySheet.BELOWFILL)
                status.text = ""
            }
        }
        materialButton.setOnClickListener { if (!busy) selectMaterial() }
        if (material.isNotBlank()) materialButton.background = sheet.box(JournalEntrySheet.BELOWFILL)
        controls["MATERIAL"] = materialButton
        titles["MATERIAL"] = "원료명"
        markers["MATERIAL"] = {
            materialButton.background =
                sheet.box(JournalEntrySheet.BELOWFILL)
        }
        if (id == null && !manual) {
            machineSelector.isEnabled = false
            edits.getValue("date").apply {
                isFocusable = false
                isCursorVisible = false
            }
        }
        if (id == null && cpvc && !manual) {
            for (key in listOf("item", "spec")) edits.getValue(key).apply {
                isFocusable = false
                isCursorVisible = false
            }
        }
        var itemCatalog: List<JournalItemCatalog.Item>? = null
        fun selectItem(items: List<JournalItemCatalog.Item>) {
            if (items.isEmpty()) {
                status.text = "AKEP 품목 마스터와 CPVC 규격 정보에 일치하는 활성 품목이 없습니다."
                return
            }
            val categories = items.groupBy { it.category }
            selectOption("품목", categories.keys.toList()) { category ->
                val details = categories.getValue(category).groupBy { it.detail }
                selectOption("상세품목", details.keys.toList()) { detail ->
                    val bySpec = details.getValue(detail).associateBy { it.spec }
                    selectOption("규격", bySpec.keys.toList()) { spec ->
                        val item = bySpec.getValue(spec)
                        catalogItemSelected = true
                        filling = true
                        edits.getValue("item").setText("$category / $detail")
                        edits.getValue("spec").setText(spec)
                        edits.getValue(PRODUCT_CODE).setText(item.code)
                        showStandardCavity(item.cavity)
                        edits.getValue("cavity").setText("")
                        edits.getValue("standardCt")
                            .setText(item.standardCt?.takeIf { it.signum() > 0 }
                                ?.setScale(2, RoundingMode.HALF_UP)?.toPlainString().orEmpty())
                        edits.getValue("standardWeight").setText(
                            item.standardWeight.setScale(1, RoundingMode.HALF_UP).toPlainString()
                        )
                        edits.getValue("insertUnitWeight").setText(
                            item.insertWeight.setScale(1, RoundingMode.HALF_UP).toPlainString()
                        )
                        filling = false
                    }
                }
            }
        }
        if (cpvc) {
            val openItems = {
                val cached = itemCatalog
                if (cached != null) selectItem(cached) else runTask({ JournalItemCatalog.load(assets) }) { items ->
                    itemCatalog = items
                    selectItem(items)
                }
            }
            if (id == null && !manual) edits.getValue("item").apply {
                hint = "품목 선택"
                setOnClickListener { if (!busy) openItems() }
            } else compactButton("품목 선택", itemLine) { openItems() }.apply {
                (layoutParams as LinearLayout.LayoutParams).apply {
                    marginEnd = 0; marginStart = dp(4)
                    // 20% wider than the button would be by its text and padding.
                    width = ((paint.measureText(text.toString()) + paddingLeft + paddingRight) * 1.2f).toInt()
                }
            }
        }
        // HMI sits right of 품목 선택 in its own color; it opens a CP capture screen and this form stays as it is
        // and is shown again on return.
        compactButton("HMI", itemLine) {
            // The capture screen opens with this 호기 chosen; 사출 and 계량 of this form share a 차수.
            val chosen = fields.getValue("machine")()
            if (chosen !in machines) {
                status.text = "사출기 호기를 먼저 선택하세요."
                machineSelector.performClick()
            } else hmiMenu(
                history = false, machine = chosen, journalCapture = original.optString("requestId")
            )
        }.apply {
            backgroundTintList = ColorStateList.valueOf(JournalEntrySheet.HMIINK)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            // Large: the 품목 input gives up 40% of its line to it (품목 text is short, "분류 / 상세").
            textSize = 18f
            minHeight = dp(48)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(0, -2, .65f).apply { marginEnd = 0; marginStart = dp(6) }
        }
        val labels = original.optJSONObject("labels") ?: JSONObject()
        // Source photo and extracted-value buttons share one compact row under the form.
        var bottomRow: LinearLayout? = null
        fun smallButton(title: String, click: () -> Unit) {
            val row = bottomRow ?: LinearLayout(this).apply {
                setPadding(0, dp(8), 0, 0)
                panel.addView(this, LinearLayout.LayoutParams(-1, -2))
                bottomRow = this
            }
            row.addView(Button(this).apply {
                text = title
                textSize = 12f
                isAllCaps = false
                minHeight = dp(36)
                minimumHeight = dp(36)
                setPadding(dp(8), 0, dp(8), 0)
                setOnClickListener { if (!busy) click() }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        }
        panel.isFocusableInTouchMode = true
        panel.requestFocus()

        val textFields = original.optJSONObject("textFields") ?: JSONObject()
        val measurementInputs = linkedMapOf<String, EditText>()
        val setPointInputs = linkedMapOf<String, EditText>()
        val placed = mutableSetOf<String>()
        fun measurement(cell: LinearLayout, key: String, title: String) {
            val type = if (key in textMeasurements || textFields.optBoolean(key)) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            } else number
            val view = sheetEdit(cell, key, title, measurements.optString(key), type)
            measurementInputs[key] = view
            edits[key] = view
            placed += key
        }

        fun block(
            title: String,
            columns: Map<String, String>,
            bands: List<Pair<String?, Int>> = emptyList()
        ) {
            val headings = sheetHeader(sheet, title, columns, bands)
            // s.p row (사출부 온도 설정온도) above 이전값, as on the paper form; filled by 온도(c) or typed.
            val sp = if (columns.keys.any { it in setPointColumns }) sheet.row()
                .also { sheet.text(it, "설정온도") } else null
            val previous = sheet.row()
            sheet.text(previous, "이전값")
            val actual = sheet.row()
            sheet.text(actual, "실측값")
            for ((key, name) in columns) {
                if (sp != null) {
                    if (key in setPointColumns) {
                        val spKey = ColorTemperatureReader.SET_POINT + key
                        setPointInputs[key] = sheetEdit(
                            sheet.cell(sp),
                            spKey,
                            "$name 설정온도",
                            original.optJSONObject(SET_POINTS)?.optString(key).orEmpty(),
                            number,
                            Color.WHITE
                        )
                    } else sheet.text(sp, "", 1, Color.WHITE, false)
                }
                val prior =
                    sheet.text(previous, "—", fill = JournalEntrySheet.PREVIOUS, bold = false)
                val cell = sheet.cell(actual)
                if (key == "cycle") {
                    previousBasic[key] = prior
                    input(cell, key, name, number, caption = false)
                } else {
                    previousMeasurements[key] = prior
                    measurement(cell, key, name)
                }
            }
            val remaining = 15 - columns.size
            if (remaining > 0) {
                sheet.text(headings, "", remaining)
                if (sp != null) sheet.text(sp, "", remaining, Color.WHITE, false)
                sheet.text(previous, "", remaining, JournalEntrySheet.PREVIOUS, false)
                sheet.text(actual, "", remaining, Color.WHITE, false)
            }
        }

        for ((index, spec) in sheetBlocks.withIndex()) {
            cellFill = if (index == 0) JournalEntrySheet.HMIFILL else JournalEntrySheet.BELOWFILL
            block(spec.title, spec.columns, spec.bands)
        }
        // Time rows take the left 6 columns; the two extra-condition rows share the remaining 10 columns.
        val times = timeColumns
        val timeRow = sheet.row()
        val timeRows = sheet.group(timeRow, 6)
        val timeHead = sheet.subRow(timeRows)
        sheet.text(timeHead, "시간 (초)")
        times.values.forEach { sheet.text(timeHead, it) }
        val timePrior = sheet.subRow(timeRows)
        sheet.text(timePrior, "이전값")
        val timeActual = sheet.subRow(timeRows)
        sheet.text(timeActual, "실측값")
        for ((key, title) in times) {
            previousMeasurements[key] =
                sheet.text(timePrior, "—", fill = JournalEntrySheet.PREVIOUS, bold = false)
            measurement(sheet.cell(timeActual), key, title)
        }
        val extraRows = sheet.group(timeRow, 10)
        val extraTop = sheet.subRow(extraRows)
        val extraBottom = sheet.subRow(extraRows)
        for ((key, title) in extraTopColumns) {
            sheet.text(extraTop, title)
            measurement(sheet.cell(extraTop), key, title)
        }
        sheet.text(extraTop, "개당 C/T (실측)")
        val actualCt = sheet.text(extraTop, "—", fill = JournalEntrySheet.CALCULATED, bold = false)
        for ((key, title) in extraBottomColumns) {
            sheet.text(extraBottom, title).apply { if (key == "MATERIAL") required() }
            if (key == "MATERIAL") {
                sheet.cell(extraBottom).addView(materialButton, LinearLayout.LayoutParams(-1, -2))
                placed += key
            } else measurement(sheet.cell(extraBottom), key, title)
        }
        sheet.text(extraBottom, "개당 C/T (표준)")
        input(sheet.cell(extraBottom), "standardCt", "개당 C/T (표준)", number, caption = false)

        val remaining =
            measurements.keys().asSequence().filter { it !in placed && it != "PRODUCT_WEIGHT" }
                .toList()
        for (keys in remaining.chunked(15)) {
            block("기타 측정값", keys.associateWith { labels.optString(it, it) })
        }

        val bottom = sheet.row()
        sheet.text(bottom, "중량 (g)")
        val weight = sheet.group(bottom, 5)
        val remarks = sheet.cell(bottom, 10)
        input(
            remarks,
            "remarks",
            "특이사항",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            caption = false
        )
        edits.getValue("remarks")
            .apply { gravity = Gravity.TOP or Gravity.START; minLines = 6; hint = "특이사항" }
        val outputs = linkedMapOf<String, TextView>()
        for ((left, right) in weightRows) {
            val row = sheet.subRow(weight)
            for ((index, entry) in listOf(left, right).withIndex()) {
                val (key, title) = entry
                sheet.text(row, title, if (index == 0) 2 else 1)
                if (key in listOf("shot", "product", "standardWeight")) {
                    input(sheet.cell(row), key, title, number, caption = false)
                } else {
                    outputs[key] =
                        sheet.text(row, "—", fill = JournalEntrySheet.CALCULATED, bold = false)
                }
            }
        }
        val insertRow = sheet.row()
        sheet.text(insertRow, "개당 인서트 중량 (g)", 3)
        input(
            sheet.cell(insertRow, 2), "insertUnitWeight", "개당 인서트 중량 (g)", number, caption = false
        )
        sheet.text(insertRow, "", 11)
        // Not shown on the form: the value still comes from 품목 선택 and feeds 총인서트 (g).
        insertRow.visibility = View.GONE
        edits.getValue("insertUnitWeight").isFocusable = false
        showSourcePhotos(original, ::smallButton)

        fun calculate() {
            val totals = JournalTotals { key ->
                edits[key]?.text?.toString()?.trim()?.toBigDecimalOrNull()
                    ?.let { if (key in JournalTotals.gramInputs) it.movePointLeft(3) else it }
            }
            actualCt.text = JournalTotals.display(totals.ct ?: BigDecimal.ZERO, 2)
            for (key in outputs.keys) outputs.getValue(key).text = totals.text(key)
        }
        edits.values.forEach { it.doAfterTextChanged { calculate() } }
        calculate()

        // Keyboard "다음" jumps over filled cells to the next blank input, wrapping to the top.
        val blankChain =
            edits.values.filter { it.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0 }
        for ((index, view) in blankChain.withIndex()) {
            view.imeOptions = EditorInfo.IME_ACTION_NEXT
            view.setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_NEXT && action != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
                val target =
                    (blankChain.drop(index + 1) + blankChain.take(index)).firstOrNull { it.isEnabled && it.isFocusable && it.text.isBlank() }
                if (target != null) target.requestFocus()
                else {
                    view.clearFocus()
                    getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(
                        view.windowToken, 0
                    )
                    status.text = "입력할 공란이 없습니다."
                }
                true
            }
        }

        fun showPrevious(form: JSONObject?) {
            val values = journalMeasurements(form?.optJSONObject("measurements"))
            previousBasic.forEach { (key, view) ->
                view.text = form?.optString(key).orEmpty().ifBlank { "—" }
            }
            previousMeasurements.forEach { (key, view) ->
                view.text = values.optString(key).ifBlank { "—" }
            }
        }

        // 이전값 found for the current 호기·작성일·시간·품목·규격, saved with the journal so 상세조회 shows the
        // same values later. Until a lookup answers (or when it fails) the journal keeps what it had.
        var previousSnapshot: JSONObject? = null
        var previousOrigin = ""
        var previousKnown = false
        fun refreshPrevious() {
            previousKnown = false
            loadPrevious(
                fields.getValue("machine")(),
                fields.getValue("date")(),
                fields.getValue("time")(),
                fields.getValue("item")(),
                fields.getValue("spec")(),
                original.optString("requestId"),
                { id?.let(store::byId)?.uid.orEmpty() },
                previousStatus,
                loaded = { prior, origin ->
                    previousSnapshot = prior
                    previousOrigin = origin
                    previousKnown = true
                },
                showValues = ::showPrevious
            )
        }
        lookupInputs.forEach { it.doAfterTextChanged { refreshPrevious() } }
        machineSelector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                markers["machine"]?.invoke()
                refreshPrevious()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = refreshPrevious()
        }
        refreshPrevious()

        fun currentForm(): JSONObject = JSONObject(original.toString()).apply {
            fields.forEach { (key, read) -> put(key, read()) }
            put(SET_POINTS, JSONObject().apply {
                setPointInputs.forEach { (key, view) ->
                    view.text.toString().trim().takeIf(String::isNotEmpty)?.let { put(key, it) }
                }
            })
            if (previousKnown) put(
                PREVIOUS_VALUES,
                (previousSnapshot?.let { JSONObject(it.toString()).put("found", true) }
                    ?: JSONObject().put("found", false)).put("origin", previousOrigin))
            put("catalogItemSelected", catalogItemSelected)
            put("typedFields", JSONArray(typedKeys.sorted()))
            if (optString("writerName").isBlank()) put(
                "writerName", intent.getStringExtra("empName").orEmpty()
            )
            put("measurements", JSONObject().apply {
                measurementInputs.forEach { (key, view) -> put(key, view.text.toString().trim()) }
                put("MATERIAL", material)
            })
        }
        saveScreen = { saveForm(it, currentForm(), id, source) }
        // 임시저장: written every few seconds while something changed, when the app is left and on each save
        // attempt, so a crash or a save lost on a Wi-Fi dead spot keeps the form. Opening alone writes nothing, except
        // when HMI 추출값 were just brought in (draftNow).
        // The 이전값 snapshot arrives a moment after the form opens; it alone does not count as a change.
        fun draftKey() = currentForm().apply { remove(PREVIOUS_VALUES) }.toString()
        var lastDraft = draftKey()
        saveDraft = { force ->
            val now = draftKey()
            if (force || now != lastDraft) {
                drafts.save(owner, id, source, currentForm())
                lastDraft = now
                true
            } else false
        }
        if (draftNow) runCatching { saveDraft(true) }
        draftJob = lifecycleScope.launch {
            while (true) {
                delay(5_000)
                runCatching { saveDraft(false) }
            }
        }
        // A value typed or filled into any input (사진 인식 included) or picked in a dropdown is kept a moment
        // later, without waiting for the 5-second pass; quick typing writes once, after the last keystroke.
        fun draftSoon() {
            draftSoonJob?.cancel()
            draftSoonJob = lifecycleScope.launch {
                delay(700)
                runCatching { saveDraft(false) }
            }
        }
        fun watchInputs(view: View) {
            if (view is EditText) view.doAfterTextChanged { draftSoon() }
            else if (view is Spinner) {
                // Each dropdown keeps its own listener (marking, 이전값 lookup); the draft rides along.
                val own = view.onItemSelectedListener
                view.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                        own?.onItemSelected(parent, v, position, id)
                        draftSoon()
                    }

                    override fun onNothingSelected(parent: AdapterView<*>?) {
                        own?.onNothingSelected(parent)
                        draftSoon()
                    }
                }
            } else if (view is ViewGroup) for (i in 0 until view.childCount) watchInputs(view.getChildAt(i))
        }
        watchInputs(panel)
        saveButton.setOnClickListener {
            if (busy) return@setOnClickListener
            saveDraft(false)
            val result = currentForm()
            if (id == null && !manual && listOf("date", "machine", "round").any {
                    result.optString(
                        it
                    ) != original.optString(it)
                }) {
                status.text = "작업일·호기·차수를 바꾸려면 해당 조건의 추출자료를 선택하세요."
                scroll.smoothScrollTo(0, 0)
                return@setOnClickListener
            }
            // Every item that blocks saving, in form order: key → name shown to the user.
            val problems = linkedMapOf<String, String>()
            fun need(key: String, ok: Boolean, hint: String = "") {
                if (!ok && key !in problems) problems[key] =
                    titles[key].orEmpty().ifBlank { key } + hint
            }

            fun text(key: String) = result.optString(key).trim()
            need("shift", text("shift").isNotBlank())
            need(
                "date", validDate(text("date")), if (text("date").isBlank()) "" else "(YYYY/MM/DD)"
            )
            need(
                "time",
                Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]").matches(text("time")),
                if (text("time").isBlank()) "" else "(HH:mm)"
            )
            if (id == null) need("registrationType", text("registrationType").isNotBlank())
            need("machine", text("machine") in machines)
            need("item", text("item").isNotBlank())
            if (id == null && cpvc && !manual) need("item", catalogItemSelected, "(품목 선택)")
            need("spec", text("spec").isNotBlank())
            if (id == null) need("MATERIAL", material.isNotBlank())
            need(
                "cavity",
                text("cavity").let { it.isEmpty() || (it.toIntOrNull() ?: 0) > 0 },
                "(양의 정수)"
            )
            for (key in listOf(
                "cycle", "standardCt", "shot", "product", "standardWeight", "insertUnitWeight"
            )) {
                need(
                    key, text(key).let {
                        it.isEmpty() || (it.toBigDecimalOrNull()?.signum() ?: -1) >= 0
                    }, "(0 이상 숫자)"
                )
            }
            for ((key, view) in setPointInputs) {
                need(
                    ColorTemperatureReader.SET_POINT + key,
                    view.text.toString().trim()
                        .let { it.isEmpty() || it.toBigDecimalOrNull() != null },
                    "(숫자)"
                )
            }
            for ((key, view) in measurementInputs) {
                if (key in textMeasurements || textFields.optBoolean(key)) continue
                need(
                    key,
                    view.text.toString().trim()
                        .let { it.isEmpty() || it.toBigDecimalOrNull() != null },
                    "(숫자)"
                )
            }
            val round = text("round")
            val badRound = round.isNotEmpty() && (round.toIntOrNull() ?: 0) <= 0
            if (problems.isNotEmpty() || badRound) {
                // Redraw last attempt's marks, then outline every cell that blocks saving in red.
                markers.values.forEach { it() }
                for (key in problems.keys) {
                    val control = controls[key] ?: continue
                    control.background = sheet.errorBox()
                    if (control is EditText) control.error = "${problems.getValue(key)} 확인"
                }
                val names = problems.values.toMutableList().apply { if (badRound) add("차수(추출자료)") }
                val message = "저장할 수 없습니다. 빨간 테두리 항목을 확인하세요: ${names.joinToString(", ")}"
                status.text = message
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                val first = problems.keys.firstNotNullOfOrNull { controls[it] }
                if (first == null) scroll.smoothScrollTo(0, 0)
                else {
                    first.requestRectangleOnScreen(Rect(0, 0, first.width, first.height), false)
                    if (first is EditText && first.isFocusable) first.requestFocus()
                }
                return@setOnClickListener
            }
            runTask({
                if (id == null && !manual) {
                    val pair = CaptureSaveRepository.journalSourcePair(
                        owner, original.getString("requestId")
                    )
                    check(
                        pair != null && hasRequiredPair(pair) && pair.injection.payload()
                            .optString(CaptureOriginals.KEY) == original.optString(
                            CaptureOriginals.KEY
                        ) && pair.metering.payload()
                            .optString(CaptureOriginals.KEY) == original.optString(
                            meteringImageKey
                        )
                    ) {
                        "추출자료가 변경됐거나 원본 사진이 없습니다. 두 화면의 자료를 다시 선택하세요."
                    }
                }
                store.save(owner, id, source, result)
            }) { _ ->
                saveDraft = { false }
                drafts.delete(owner, id, source)
                // The journal's final 온도 photo is uploaded now; replaced ones were dropped before.
                result.optString(temperatureImageKey).takeIf(String::isNotBlank)?.let {
                    CaptureOriginals.release(filesDir, it)
                    CaptureOriginals.uploadPending(filesDir, owner)
                }
                dateFilter = ProductionDay.at(Date())
                machineFilter = ""
                list("공정일지를 저장했습니다.")
            }
        }
    }

    private fun saveForm(
        state: Bundle, form: JSONObject, id: Long?, source: String?, detail: Boolean = false
    ) {
        state.putString("form", form.toString())
        if (id != null) state.putLong("id", id)
        state.putString("source", source)
        state.putBoolean("detail", detail)
    }

    private fun show(title: String) {
        listJob?.cancel()
        previousJob?.cancel()
        saveScreen = {}
        saveDraft = { false }
        draftJob?.cancel()
        draftSoonJob?.cancel()
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, padding)
        }
        scroll = ScrollView(this).apply { addView(panel) }
        setContentView(scroll)
        label(title).textSize = 22f
        // The status line only takes space while it has a message.
        status = label("").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
            doAfterTextChanged { visibility = if (it.isNullOrBlank()) View.GONE else View.VISIBLE }
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    /** Sets the share of its row taken by the sheet cell holding this view (or by this cell itself). */
    private fun View.cellWeight(value: Float) {
        val cell = if (this is LinearLayout) this else parent as View
        (cell.layoutParams as LinearLayout.LayoutParams).weight = value
    }

    private fun selectOption(title: String, options: List<String>, select: (String) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setItems(options.toTypedArray()) { _, index -> select(options[index]) }
            .setNegativeButton("취소", null).show()
    }

    private fun pickWorkDate(field: EditText) {
        val calendar = Calendar.getInstance()
        val value = field.text.toString().trim().replace('/', '-')
        if (validDate(value)) SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(value)
            ?.let { calendar.time = it }
        DatePickerDialog(
            this,
            { _, year, month, day ->
                field.setText(String.format(Locale.US, "%04d/%02d/%02d", year, month + 1, day))
            },
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH),
            calendar.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun choose(
        title: String,
        values: List<String>,
        initial: String,
        placeholder: String,
        container: LinearLayout = panel,
        highlighted: Boolean = false,
        display: (String) -> String = { it },
        showLabel: Boolean = true,
        boldValue: Boolean = false
    ): () -> String {
        val spinner = Spinner(this).apply {
            id = View.generateViewId()
            adapter = object : ArrayAdapter<String>(
                this@CpvcJournalActivity,
                android.R.layout.simple_spinner_item,
                values.map { if (it.isBlank()) placeholder else display(it) }) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    super.getView(position, convertView, parent).also { view ->
                        if (highlighted && view is TextView) view.setTextColor(JournalEntrySheet.INK)
                        if (boldValue && view is TextView) view.setTypeface(
                            view.typeface, Typeface.BOLD
                        )
                    }
            }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            if (highlighted) minimumHeight = dp(48)
            setSelection(values.indexOf(initial).coerceAtLeast(0))
        }
        if (!showLabel) spinner.contentDescription = title
        else label(title, container).apply {
            labelFor = spinner.id
            if (highlighted) {
                setTextColor(JournalEntrySheet.INK)
                setTypeface(typeface, Typeface.BOLD)
            }
        }
        if (highlighted) {
            container.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFDCEEFF.toInt())
                setStroke(dp(1), 0xFF3E7DB7.toInt())
                cornerRadius = dp(6).toFloat()
            }
        }
        container.addView(spinner, LinearLayout.LayoutParams(-1, -2))
        return { values[spinner.selectedItemPosition.coerceAtLeast(0)] }
    }

    private fun label(value: String, container: LinearLayout = panel) = TextView(this).apply {
        text = value
        textSize = 16f
        container.addView(this)
    }

    private fun field(
        title: String,
        initial: String,
        type: Int = InputType.TYPE_CLASS_TEXT,
        container: LinearLayout = panel
    ): EditText {
        val caption = label(title, container)
        return EditText(this).apply {
            id = View.generateViewId()
            caption.labelFor = id
            inputType = type
            setText(initial)
            container.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun button(title: String, click: () -> Unit) = Button(this).apply {
        text = title
        setOnClickListener { if (!busy) click() }
        panel.addView(this)
    }

    private fun <T> runTask(work: () -> T, complete: (T) -> Unit) {
        if (busy) return
        busy = true
        status.text = "처리 중…"
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { work() }
                busy = false
                status.text = ""
                complete(result)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                busy = false
                status.text = error.message ?: "공정일지 처리에 실패했습니다."
                scroll.smoothScrollTo(0, 0)
            }
        }
    }

    companion object {
        /** Main-menu `screenType` that opens the 조회 screen instead of pending OCR captures. */
        const val SCREEN_LIST = "journalList"

        /** Opens the blank 공정일지 등록 form directly (main menu "사출기 공정일지 등록"). */
        const val SCREEN_ENTRY = "journalEntry"

        /** Set when a CP capture or history screen was opened from the 공정일지 등록 screen, so it returns there. */
        const val FROM_JOURNAL = "fromJournal"

        /** 사출기 호기 the CP capture screen starts with. */
        const val MACHINE_NO = "machineNo"
        /** REQUEST_ID the open form already took values from, blank if none; see [RoundAssignment.place]. */
        const val JOURNAL_CAPTURE = "journalCapture"

        /** REQUEST_ID a CP capture screen returns to the 공정일지 screen after saving. */
        const val CAPTURE_REQUEST_ID = "captureRequestId"

        /** Form flag for a journal started blank by hand instead of from an OCR capture. */
        private const val MANUAL = "manual"

        /** Form key of the s.p row: 설정온도 of the heaters NH, H4~H1 (from the colored 온도 screen or typed). */
        private const val SET_POINTS = "setpoints"
        private val setPointColumns = TemperatureReader.keys.toSet()

        /** Form key of the 이전값 shown while the journal was written: its date/time/cycle/measurements + found. */
        private const val PREVIOUS_VALUES = "previousValues"

        /**
         * 흘림방지 위치 (mm). Colored 계량·흘림방지 screen: 흘림방지2 위치 − 계량5 위치. Mono 계량·배압 및 흘림방지 screen:
         * 흘림 방지 설정 "2 : 계량 이후" as shown ([Cp14TableReader.SUCK_BACK]).
         */
        internal const val SUCK_BACK_POSITION = "SUCKBACK_POS"

        /** 냉각 and 흘림방지 위치 from an HMI screen are shown with one decimal (65.0, 3.5). */
        internal fun oneDecimal(value: String) =
            value.toBigDecimalOrNull()?.setScale(1, java.math.RoundingMode.HALF_UP)?.toPlainString()
                ?: value

        internal fun suckBackPosition(measurements: JSONObject): String? {
            val meter = measurements.optString("S5").toBigDecimalOrNull()
            measurements.optString("SUCKBACK_2_POSITION").toBigDecimalOrNull()?.let { suckBack ->
                if (meter != null) return oneDecimal(suckBack.subtract(meter).toPlainString())
            }
            return measurements.optString(Cp14TableReader.SUCK_BACK)
                .takeIf { it.toBigDecimalOrNull() != null }?.let(::oneDecimal)
        }

        private fun shiftLabel(value: String) =
            if (value in listOf("A", "B", "C", "D", "1", "2", "3")) "${value}조" else value

        private const val meteringImageKey = "METERING_ORIGINAL_IMAGE_ID"
        /** 제품코드 (품번) of the 품목 chosen from the catalog. */
        private const val PRODUCT_CODE = "productCode"
        /** 캐비티수 of the 품목 in the catalog, shown in the title of the 캐비티수 input; "cavity" is the typed one. */
        private const val STANDARD_CAVITY = "standardCavity"
        /** 사출기 with a color HMI screen; every other CP 사출기 has a mono one. */
        private val colorHmiMachines = setOf("CPS01", "CPS02", "CPS03", "CPS04", "CPS05", "CPS06", "CPS16")
        private const val temperatureImageKey = "TEMPERATURE_ORIGINAL_IMAGE_ID"
        private val machines = MachineNoPicker.numbers + MachineNoPicker.pbNumbers
        private val conditionColumns = linkedMapOf(
            "CT_INJECT" to "사출",
            "CT_COOL" to "냉각",
            "cycle" to "C/T",
            "NH" to "노즐 (NH)",
            "H4" to "H4",
            "H3" to "H3",
            "H2" to "H2",
            "H1" to "H1",
            "HP1" to "보압 (HP1)",
            "HT1" to "보압시간 (HT1)",
            "HOLD_GAUGE" to "실보압 (게이지)",
            "WATER_TEMP" to "온수기 앞(조작)",
            "WATER_TEMP_REAR" to "온수기 뒤(반조작)",
            "METER_TIME" to "계량시간 (초)",
            "HOPPER_DRYER" to "호퍼온도 (℃)"
        )

        // Measurements that accept text: material name, and humidity which the hygrometer can show as "LO".
        private val textMeasurements = setOf("MATERIAL", "HUMIDITY")

        private fun stageColumns(vararg prefixes: String) = linkedMapOf<String, String>().apply {
            for (prefix in prefixes) for (stage in 5 downTo 1) {
                val key = "$prefix$stage"
                put(
                    key, when (prefix) {
                        "IF" -> "$key ≤ IF${stage - 1}"
                        "S" -> "$key → S${stage - 1}"
                        else -> key
                    }
                )
            }
        }

        /** One AKEP form block; a band without a name keeps its single heading across both header rows. */
        private class SheetBlock(
            val title: String,
            val columns: Map<String, String>,
            val bands: List<Pair<String?, Int>> = emptyList()
        )

        private val sheetBlocks = listOf(
            SheetBlock(
                "공정조건", conditionColumns, listOf(
                    "C/T s.p ± 20초" to 3,
                    "사출부 온도 s.p ± 10℃" to 5,
                    null to 3,
                    "온수기 (℃)" to 2,
                    null to 2
                )
            ), SheetBlock(
                "사출속도 및 압력", stageColumns("IF", "IP", "IV"), listOf(
                    "위치 (mm)" to 5, "압력 (kg/㎠)" to 5, "속도 (%)" to 5
                )
            ), SheetBlock("계량/배압 및 속도", stageColumns("S", "BP", "RV"))
        )

        // Stored under IT1..IT5, but the AKEP form heads these columns IP5..IP1.
        private val timeColumns =
            stageColumns("IT").mapValues { (key, _) -> key.replaceFirst("IT", "IP") }
        private val extraTopColumns = linkedMapOf(
            "ROBOT_DWELL" to "직교체류시간 (초)",
            "REMAIN_DIST" to "잔량거리 (mm)",
            "HUMIDITY" to "습도 (%)",
            SUCK_BACK_POSITION to "흘림방지 위치 (mm)"
        )
        private val extraBottomColumns = linkedMapOf(
            "OIL_TEMP" to "유온온도 (℃)", "MATERIAL" to "원료명", "ROOM_TEMP" to "온도 (℃)",
            "HOT_WATER_CHAMBER_TEMP" to "온수챔버온도 (℃)"
        )
        private val weightRows = listOf(
            ("shot" to "총중량 (g)") to ("insertShot" to "총인서트 (g)"),
            ("product" to "제품총중량 (g)") to ("runner" to "총런너 (g)"),
            ("actualWeight" to "개당중량 (g)") to ("standardWeight" to "개당표준 (g)"),
            ("difference" to "중량차이 (g)") to ("change" to "증감율 (%)")
        )

        private val number =
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED

        private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        private fun daysFromToday(days: Int) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(
                Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, days) }.time
            )

        private fun validDate(value: String) =
            Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value) && runCatching {
                SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(value)
            }.isSuccess

        internal fun openCapture(activity: AppCompatActivity, requestId: String, payload: String) {
            activity.startActivity(Intent(activity, CpvcJournalActivity::class.java).apply {
                putExtra("empNo", activity.intent.getStringExtra("empNo"))
                putExtra("requestId", requestId)
                putExtra("capture", payload)
            })
        }

        internal fun offerAfterCapture(
            activity: AppCompatActivity,
            requestId: String?,
            payload: String,
            openHistory: () -> Unit
        ) {
            if (requestId.isNullOrBlank()) {
                openHistory()
                return
            }
            // Opened from the 공정일지 screen: go straight back so it can show the saved values.
            if (activity.intent.getBooleanExtra(FROM_JOURNAL, false)) {
                activity.setResult(
                    AppCompatActivity.RESULT_OK, Intent().putExtra(CAPTURE_REQUEST_ID, requestId)
                )
                activity.finish()
                return
            }
            AlertDialog.Builder(activity).setTitle("측정자료 저장 완료")
                .setPositiveButton("공정일지 작성") { _, _ -> openCapture(activity, requestId, payload) }
                .setNegativeButton("측정자료 조회") { _, _ -> openHistory() }.show()
        }
    }
}
