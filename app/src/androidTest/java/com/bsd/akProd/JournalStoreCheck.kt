package com.bsd.akProd

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import org.json.JSONObject

/**
 * `-e journal true`: a v1 journal DB (before the server table) is upgraded on a scratch file, never the app's own
 * journals, and save / delete / sent go through the pending states. Then the server is asked, read-only, whether
 * dbo.AKPROD_CPVC_JOURNAL exists yet.
 */
object JournalStoreCheck {
    fun run(test: Instrumentation, target: Context) {
        val report = StringBuilder()
        val name = "journal-check.db"
        try {
            target.deleteDatabase(name)
            SQLiteDatabase.openOrCreateDatabase(target.getDatabasePath(name), null).use { db ->
                db.execSQL("CREATE TABLE journal (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, work_date TEXT NOT NULL, machine TEXT NOT NULL, source TEXT, form TEXT NOT NULL, UNIQUE(owner, source))")
                db.execSQL("CREATE INDEX journal_date ON journal(owner, work_date, machine)")
                for (i in 1..2) db.execSQL("INSERT INTO journal(owner, work_date, machine, source, form) VALUES ('A1', '2026-12-1$i', '12', 'r$i:paired', ?)",
                    arrayOf(JSONObject().put("date", "2026-12-1$i").put("machine", "12").toString()))
                db.version = 1
            }
            val store = InjectionJournalStore(target, name)
            val unsent = store.unsent()
            check(unsent.size == 2 && unsent.all { it.entry.uid.length == 36 && !it.deleted }) { "migrated rows: $unsent" }
            check(unsent.map { it.entry.uid }.toSet().size == 2) { "uids not distinct" }
            check(store.list("A1", "", "").size == 2)
            report.append("migration ok: 2 journals pending with uids\n")

            unsent.forEach(store::sent)
            check(store.pendingCount() == 0) { "sent left ${store.pendingCount()}" }
            val first = store.list("A1", "2026-12-11", "").single()
            store.delete("A1", first.id)
            check(store.list("A1", "", "").size == 1 && store.registeredCaptureIds("A1") == setOf("r2"))
            val tombstone = store.unsent().single()
            check(tombstone.deleted && tombstone.entry.uid == first.uid)
            store.sent(tombstone)
            check(store.pendingCount() == 0 && store.unsent().isEmpty())
            report.append("delete ok: hidden at once, removed after upload\n")

            val again = store.save("A1", null, "r1:paired", JSONObject().put("date", "2026-12-11").put("machine", "12"))
            check(again.pending && again.uid != first.uid) { "re-register $again" }
            val adopted = store.adopt("A1", InjectionJournalStore.Entry(0, "r9:paired",
                JSONObject().put("date", "2026-12-13").put("machine", "7"), "A1", "11111111-2222-3333-4444-555555555555"))
            check(adopted.id > 0 && !adopted.pending && store.pendingCount() == 1)
            report.append("re-register and adopt ok\n")
            store.close(); target.deleteDatabase(name)

            val table = runCatching { DBHelper.openConnection().use { JournalServer.available(it) } }
            report.append("server table ${JournalServer.TABLE}: ${table.getOrNull() ?: ("error " + table.exceptionOrNull()?.message)}\n")
            test.finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "JOURNAL OK\n$report") })
        } catch (e: Throwable) {
            test.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", "JOURNAL FAILED\n$report${e.stackTraceToString()}") })
        }
    }
}
