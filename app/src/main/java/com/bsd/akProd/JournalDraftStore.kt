package com.bsd.akProd

import android.content.Context
import org.json.JSONObject

/**
 * 임시저장: the journal being written, kept on this device so it survives a crash, the app being closed
 * or a save that failed on a Wi-Fi dead spot. One draft per journal target and per 사번:
 * an existing journal ("id:<id>"), a new journal from a capture (its source) or a blank new journal ("manual").
 */
internal class JournalDraftStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cpvc-journal-drafts", Context.MODE_PRIVATE)

    class Draft(val key: String, val id: Long?, val source: String?, val form: JSONObject, val savedAt: Long)

    fun save(owner: String, id: Long?, source: String?, form: JSONObject) {
        val key = key(id, source)
        val all = read(owner)
        all.put(key, JSONObject()
            .put("id", id ?: 0L)
            .put("source", source.orEmpty())
            .put("form", form)
            .put("savedAt", System.currentTimeMillis()))
        prefs.edit().putString(owner, all.toString()).commit()
    }

    fun find(owner: String, id: Long?, source: String?): Draft? =
        read(owner).optJSONObject(key(id, source))?.let { parse(key(id, source), it) }

    /** Every draft of [owner], newest first. */
    fun list(owner: String): List<Draft> {
        val all = read(owner)
        return all.keys().asSequence().mapNotNull { key -> all.optJSONObject(key)?.let { parse(key, it) } }
            .sortedByDescending { it.savedAt }.toList()
    }

    fun delete(owner: String, id: Long?, source: String?) {
        val all = read(owner)
        if (all.remove(key(id, source)) != null) prefs.edit().putString(owner, all.toString()).commit()
    }

    private fun read(owner: String) = prefs.getString(owner, null)
        ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    private fun parse(key: String, value: JSONObject): Draft? {
        val form = value.optJSONObject("form") ?: return null
        // A draft from before the CPS and PBS codes.
        form.optString("machine").let { if (it.isNotEmpty()) form.put("machine", MachineCode.current(it)) }
        return Draft(key, value.optLong("id").takeIf { it > 0 }, value.optString("source").ifBlank { null },
            form, value.optLong("savedAt"))
    }

    companion object {
        fun key(id: Long?, source: String?) = when {
            id != null -> "id:$id"
            !source.isNullOrBlank() -> "source:$source"
            else -> "manual"
        }
    }
}
