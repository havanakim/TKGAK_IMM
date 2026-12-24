package com.bsd.akProd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

/**
 * 이전값: the latest journal of the same 호기·품목·규격 before a given 작성일·작성시간. Journals written with this app
 * are in dbo.AKPROD_CPVC_JOURNAL ([JournalServer]), those typed in on the AKEP web page in TB_CPVC_INJECTION_LOG
 * ([JournalPreviousValues]); saves of this tablet not uploaded yet only in [InjectionJournalStore].
 */
internal object JournalPreviousLookup {
    const val SERVER = "공정일지"
    const val AKEP = "AKEP"
    const val LOCAL = "기기 저장"

    /** [uid] and [requestId] name the journal being written, which is never its own 이전값. */
    data class Query(
        val machine: String, val date: String, val time: String, val item: String, val spec: String,
        val uid: String, val requestId: String
    )

    /** [failed]: a server did not answer, so a missing (or older) [prior] is not certain. */
    data class Result(val prior: JSONObject?, val origin: String, val failed: Boolean)

    private val clock = Regex("([01]?[0-9]|2[0-3]):[0-5][0-9]")

    /** HH:mm of [time], or [fallback] when it is blank or half typed. */
    fun clockOr(time: String, fallback: String): String =
        time.trim().takeIf(clock::matches)?.padStart(5, '0') ?: fallback

    private fun timestamp(form: JSONObject) = timestamp(form.optString("date"), form.optString("time"))

    fun timestamp(date: String, time: String) = date + " " + clockOr(time, "00:00")

    /** The most recent of [candidates] (origin to journal, timed by [at]); the first one named wins a tie. */
    fun <T : Any> latest(candidates: List<Pair<String, T?>>, at: (T) -> String): Pair<String, T>? =
        candidates.mapNotNull { (origin, form) -> form?.let { origin to it } }.maxByOrNull { at(it.second) }

    /** Whether the journal whose fields [read] returns is an 이전값 for [query]: same 호기·품목·규격, not later. */
    fun matches(query: Query, read: (String) -> String): Boolean {
        fun same(key: String, value: String) = read(key).trim().equals(value.trim(), ignoreCase = true)
        return same("machine", query.machine) && same("item", query.item) && same("spec", query.spec) &&
            timestamp(read("date"), read("time")) <= query.date + " " + clockOr(query.time, "23:59")
    }

    /** What the 등록 form needs of a journal, in the shape kept under "previousValues". */
    private fun values(form: JSONObject) = JSONObject()
        .put("date", form.optString("date")).put("time", form.optString("time"))
        .put("cycle", form.optString("cycle"))
        .put("measurements", form.optJSONObject("measurements") ?: JSONObject())

    suspend fun find(store: InjectionJournalStore, owner: String, query: Query): Result = coroutineScope {
        fun <T> attempt(name: String, block: () -> T) = runCatching(block).onFailure {
            if (it is CancellationException) throw it
            CaptureDbLog.write("previous values from $name failed ${it.javaClass.simpleName}: ${it.message}")
        }
        val server = async(Dispatchers.IO) { attempt(SERVER) { JournalServer.previous(query) } }
        val akep = async(Dispatchers.IO) {
            if (query.machine !in MachineNoPicker.numbers) kotlin.Result.success(null)
            else attempt(AKEP) {
                JournalPreviousValues.fromAkep(query.machine, query.date, query.item, query.spec, query.requestId)
            }
        }
        val fromServer = server.await()
        // Uploaded journals are read from the server; without it the tablet's own copies have to do.
        val local = async(Dispatchers.IO) { store.previous(owner, query, pendingOnly = fromServer.isSuccess) }
        val fromAkep = akep.await()
        val found = latest(listOf(
            LOCAL to local.await()?.let(::values),
            SERVER to fromServer.getOrNull()?.let(::values),
            AKEP to fromAkep.getOrNull()
        ), ::timestamp)
        Result(found?.second, found?.first ?: "서버", fromServer.isFailure || fromAkep.isFailure)
    }
}
