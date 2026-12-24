package com.bsd.akProd

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.util.UUID

/**
 * Journals saved on this tablet. Every save is kept here first and marked pending; [JournalSync] uploads pending
 * rows to the server table (scripts/cpvc-journal-schema.sql) and marks them synced. A delete is kept as a pending
 * tombstone until the server has it too. The 조회 list reads the server and falls back to these rows offline.
 */
internal class InjectionJournalStore(context: Context, name: String = "injection-journal.db") :
    SQLiteOpenHelper(context, name, null, 4) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE journal (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                owner TEXT NOT NULL,
                work_date TEXT NOT NULL,
                machine TEXT NOT NULL,
                source TEXT,
                form TEXT NOT NULL,
                uid TEXT,
                updated_at INTEGER NOT NULL DEFAULT 0,
                pending INTEGER NOT NULL DEFAULT 1,
                deleted INTEGER NOT NULL DEFAULT 0,
                UNIQUE(owner, source)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX journal_date ON journal(owner, work_date, machine)")
        db.execSQL("CREATE UNIQUE INDEX journal_uid ON journal(uid)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..3 && newVersion == 4) { "지원하지 않는 공정일지 DB 버전입니다." }
        if (oldVersion < 2) addServerColumns(db)
        renameMachines(db)
    }

    private fun addServerColumns(db: SQLiteDatabase) {
        // Journals saved before the server table: each gets its server id and is uploaded once.
        db.execSQL("ALTER TABLE journal ADD COLUMN uid TEXT")
        db.execSQL("ALTER TABLE journal ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE journal ADD COLUMN pending INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE journal ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
        val now = System.currentTimeMillis()
        db.rawQuery("SELECT id FROM journal", null).use { rows ->
            while (rows.moveToNext()) db.execSQL(
                "UPDATE journal SET uid = ?, updated_at = ? WHERE id = ?",
                arrayOf<Any>(UUID.randomUUID().toString(), now, rows.getLong(0))
            )
        }
        db.execSQL("CREATE UNIQUE INDEX journal_uid ON journal(uid)")
    }

    /**
     * C01~C16 became CPS01~CPS16 and P01~P12 PBS01~PBS12 (scripts/cps- and pbs-machine-code.sql on the server). updated_at and pending
     * stay, so nothing is sent again only because of this.
     */
    private fun renameMachines(db: SQLiteDatabase) {
        db.rawQuery("SELECT id, machine, form FROM journal", null).use { rows ->
            while (rows.moveToNext()) db.execSQL(
                "UPDATE journal SET machine = ?, form = ? WHERE id = ?",
                arrayOf<Any>(MachineCode.current(rows.getString(1)), MachineCode.currentJson(rows.getString(2)), rows.getLong(0))
            )
        }
    }

    /**
     * [owner] is the registrant's 사번; blank when the entry was rebuilt from saved screen state. [id] is the row on
     * this tablet, 0 for a journal only on the server. [pending] means it has not reached the server yet.
     */
    data class Entry(
        val id: Long, val source: String?, val form: JSONObject, val owner: String = "",
        val uid: String = "", val pending: Boolean = false
    )

    /** A row [JournalSync] still has to send: a save, or a delete when [deleted]. */
    data class Upload(val entry: Entry, val updatedAt: Long, val deleted: Boolean)

    /** [date] is a 생산일자 ([ProductionDay]): journals before 08:00 of the next calendar day belong to it. */
    fun list(owner: String, date: String, machine: String): List<Entry> {
        val conditions = mutableListOf("owner = ?", "deleted = 0")
        val arguments = mutableListOf(owner)
        if (date.isNotEmpty()) {
            conditions += "work_date IN (?, ?)"
            arguments += date
            arguments += ProductionDay.next(date)
        }
        if (machine.isNotEmpty()) {
            conditions += "machine = ?"
            arguments += machine
        }
        return query(conditions.joinToString(" AND "), arguments.toTypedArray()).filter {
            date.isEmpty() || ProductionDay.of(it.form.optString("date"), it.form.optString("time")) == date
        }
    }

    /** Journals of this tablet not on the server yet, every 사번's: saved ones to show, deleted ones to hide. */
    fun unsent(): List<Upload> = readableDatabase.query(
        "journal", COLUMNS + arrayOf("updated_at", "deleted"), "pending = 1", null, null, null, "id"
    ).use { rows -> buildList { while (rows.moveToNext()) add(Upload(entry(rows), rows.getLong(6), rows.getInt(7) == 1)) } }

    fun pendingCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM journal WHERE pending = 1", null)
        .use { it.moveToFirst(); it.getInt(0) }

    /** The server has [upload]: a save is marked synced, a delete is removed. A newer local edit stays pending. */
    fun sent(upload: Upload) {
        val arguments = arrayOf(upload.entry.uid, upload.updatedAt.toString())
        if (upload.deleted) writableDatabase.delete("journal", "uid = ? AND updated_at = ? AND deleted = 1", arguments)
        else writableDatabase.update("journal", ContentValues().apply { put("pending", 0) },
            "uid = ? AND updated_at = ?", arguments)
    }

    fun byId(id: Long): Entry? = query("id = ? AND deleted = 0", arrayOf(id.toString())).firstOrNull()

    fun fromSource(owner: String, source: String): Entry? =
        query("owner = ? AND source = ? AND deleted = 0", arrayOf(owner, source)).firstOrNull()

    fun registeredCaptureIds(owner: String): Set<String> = readableDatabase.query(
        "journal", arrayOf("source"), "owner = ? AND source IS NOT NULL AND deleted = 0", arrayOf(owner),
        null, null, null
    ).use { rows ->
        buildSet {
            while (rows.moveToNext()) add(rows.getString(0).substringBefore(':'))
        }
    }

    /**
     * Copies a server journal of [owner] (saved on another tablet) here so it can be edited; returns it with its row
     * id. A row already here for the same uid is returned as it is.
     */
    fun adopt(owner: String, entry: Entry): Entry {
        require(entry.owner == owner && entry.uid.isNotBlank()) { "등록자만 수정할 수 있습니다." }
        query("uid = ? AND deleted = 0", arrayOf(entry.uid)).firstOrNull()?.let { return it }
        val values = ContentValues().apply {
            put("owner", owner)
            put("work_date", entry.form.getString("date"))
            put("machine", entry.form.getString("machine"))
            put("source", entry.source)
            put("form", entry.form.toString())
            put("uid", entry.uid)
            put("updated_at", System.currentTimeMillis())
            put("pending", 0)
        }
        // The same capture registered here under another uid would break UNIQUE(owner, source): that one wins.
        val id = writableDatabase.insertWithOnConflict("journal", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (id != -1L) return entry.copy(id = id, pending = false)
        return checkNotNull(entry.source?.let { fromSource(owner, it) }) { "공정일지를 불러오지 못했습니다." }
    }

    /**
     * The latest journal of [owner] on this tablet that is an 이전값 for [query]; with [pendingOnly] only those the
     * server does not have yet.
     */
    fun previous(owner: String, query: JournalPreviousLookup.Query, pendingOnly: Boolean): JSONObject? = query(
        "owner = ? AND machine = ? AND work_date <= ? AND deleted = 0" + if (pendingOnly) " AND pending = 1" else "",
        arrayOf(owner, query.machine, query.date)
    ).filter { (it.uid.isBlank() || it.uid != query.uid) && JournalPreviousLookup.matches(query, it.form::optString) }
        .maxByOrNull { JournalPreviousLookup.timestamp(it.form.optString("date"), it.form.optString("time")) }?.form

    private fun entry(rows: android.database.Cursor) = Entry(
        rows.getLong(0), rows.getString(1), JSONObject(rows.getString(2)), rows.getString(3),
        rows.getString(4).orEmpty(), rows.getInt(5) == 1
    )

    private fun query(where: String, arguments: Array<String>): List<Entry> =
        readableDatabase.query("journal", COLUMNS, where, arguments,
            null, null, "work_date DESC, id DESC").use { rows ->
            buildList { while (rows.moveToNext()) add(entry(rows)) }
        }

    fun save(owner: String, id: Long?, source: String?, form: JSONObject): Entry {
        val values = ContentValues().apply {
            put("owner", owner)
            put("work_date", form.getString("date"))
            put("machine", form.getString("machine"))
            put("source", source)
            put("form", form.toString())
            put("updated_at", System.currentTimeMillis())
            put("pending", 1)
        }
        if (id != null) {
            check(writableDatabase.update("journal", values, "owner = ? AND id = ? AND deleted = 0",
                arrayOf(owner, id.toString())) == 1) { "수정할 일지를 찾을 수 없습니다." }
            return checkNotNull(byId(id))
        }
        val uid = UUID.randomUUID().toString()
        values.put("uid", uid)
        val inserted = writableDatabase.insertWithOnConflict("journal", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted != -1L) return Entry(inserted, source, form, owner, uid, true)
        return checkNotNull(source?.let { fromSource(owner, it) }) { "공정일지를 저장하지 못했습니다." }
    }

    /** Hides the journal here at once; the row stays as a pending delete until the server has it. */
    fun delete(owner: String, id: Long) {
        val values = ContentValues().apply {
            put("deleted", 1); put("pending", 1); put("updated_at", System.currentTimeMillis())
            // Frees UNIQUE(owner, source) so the same capture can be registered again.
            putNull("source")
        }
        check(writableDatabase.update("journal", values, "owner = ? AND id = ? AND deleted = 0",
            arrayOf(owner, id.toString())) == 1) { "삭제할 일지를 찾을 수 없습니다." }
    }

    private companion object {
        val COLUMNS = arrayOf("id", "source", "form", "owner", "uid", "pending")
    }
}
