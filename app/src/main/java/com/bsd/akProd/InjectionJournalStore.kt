package com.bsd.akProd

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

internal class InjectionJournalStore(context: Context) :
    SQLiteOpenHelper(context, "injection-journal.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE journal (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                owner TEXT NOT NULL,
                work_date TEXT NOT NULL,
                machine TEXT NOT NULL,
                source TEXT,
                form TEXT NOT NULL,
                UNIQUE(owner, source)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX journal_date ON journal(owner, work_date, machine)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("지원하지 않는 공정일지 DB 버전입니다.")
    }

    /** [owner] is the registrant's 사번; blank when the entry was rebuilt from saved screen state. */
    data class Entry(val id: Long, val source: String?, val form: JSONObject, val owner: String = "")

    fun list(owner: String, date: String, machine: String): List<Entry> {
        val conditions = mutableListOf("owner = ?")
        val arguments = mutableListOf(owner)
        if (date.isNotEmpty()) {
            conditions += "work_date = ?"
            arguments += date
        }
        if (machine.isNotEmpty()) {
            conditions += "machine = ?"
            arguments += machine
        }
        return query(conditions.joinToString(" AND "), arguments.toTypedArray())
    }

    fun fromSource(owner: String, source: String): Entry? =
        query("owner = ? AND source = ?", arrayOf(owner, source)).firstOrNull()

    fun registeredCaptureIds(owner: String): Set<String> = readableDatabase.query(
        "journal", arrayOf("source"), "owner = ? AND source IS NOT NULL", arrayOf(owner),
        null, null, null
    ).use { rows ->
        buildSet {
            while (rows.moveToNext()) add(rows.getString(0).substringBefore(':'))
        }
    }

    fun previous(owner: String, machine: String, date: String, item: String, spec: String,
                 currentId: Long?): JSONObject? = readableDatabase.query(
        "journal", arrayOf("form"),
        if (currentId == null) "owner = ? AND machine = ? AND work_date <= ?"
        else "owner = ? AND machine = ? AND work_date <= ? AND id < ?",
        if (currentId == null) arrayOf(owner, machine, date) else arrayOf(owner, machine, date, currentId.toString()),
        null, null, "work_date DESC, id DESC"
    ).use { rows ->
        while (rows.moveToNext()) {
            val form = JSONObject(rows.getString(0))
            if (form.optString("item").trim().equals(item, ignoreCase = true) &&
                form.optString("spec").trim().equals(spec, ignoreCase = true)) return@use form
        }
        null
    }

    private fun query(where: String, arguments: Array<String>): List<Entry> =
        readableDatabase.query("journal", arrayOf("id", "source", "form", "owner"), where, arguments,
            null, null, "work_date DESC, id DESC").use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(Entry(rows.getLong(0), rows.getString(1), JSONObject(rows.getString(2)), rows.getString(3)))
                }
            }
        }

    fun save(owner: String, id: Long?, source: String?, form: JSONObject): Entry {
        val values = ContentValues().apply {
            put("owner", owner)
            put("work_date", form.getString("date"))
            put("machine", form.getString("machine"))
            put("source", source)
            put("form", form.toString())
        }
        if (id != null) {
            check(writableDatabase.update("journal", values, "owner = ? AND id = ?",
                arrayOf(owner, id.toString())) == 1) { "수정할 일지를 찾을 수 없습니다." }
            return Entry(id, source, form, owner)
        }
        val inserted = writableDatabase.insertWithOnConflict("journal", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted != -1L) return Entry(inserted, source, form, owner)
        return checkNotNull(source?.let { fromSource(owner, it) }) { "공정일지를 저장하지 못했습니다." }
    }

    fun delete(owner: String, id: Long) {
        check(writableDatabase.delete("journal", "owner = ? AND id = ?",
            arrayOf(owner, id.toString())) == 1) { "삭제할 일지를 찾을 수 없습니다." }
    }
}
