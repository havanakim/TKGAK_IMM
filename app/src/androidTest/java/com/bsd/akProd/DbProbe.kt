package com.bsd.akProd

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.sql.Connection

/**
 * Where a DB upload from this tablet stalls: connect, a tiny query, then data of growing size sent to the server
 * and received from it, each timed, on the app's own connection settings. Read only (no table is written).
 * Run with -e dbprobe true; the steps go to files/db-probe.txt as they finish.
 */
object DbProbe {
    var sendSizes: List<Int>? = null
    var items = false
    /** 이전값 lookups to run: "호기|작성일|시간|품목|규격", separated by ";". */
    var previous: String? = null
    fun run(test: Instrumentation, target: Context) {
        val out = File(target.filesDir, "db-probe.txt").apply { writeText("") }
        fun line(text: String) = out.appendText(text + "\n")
        fun <T> step(name: String, block: () -> T): T? {
            val start = SystemClock.elapsedRealtime()
            return try {
                block().also { line("OK   ${SystemClock.elapsedRealtime() - start}ms $name ${it ?: ""}") }
            } catch (e: Throwable) {
                line("FAIL ${SystemClock.elapsedRealtime() - start}ms $name ${e.javaClass.simpleName}: ${e.message}")
                null
            }
        }
        val sizes = listOf(1_000, 10_000, 100_000, 1_000_000)
        try {
            previous?.let { queries ->
                val store = InjectionJournalStore(target)
                for (one in queries.split(';')) {
                    val (machine, date, time, item, spec) = one.split('|')
                    step("이전값 $one") {
                        val query = JournalPreviousLookup.Query(machine, date, time, item, spec, "", "")
                        val (prior, origin, failed) = kotlinx.coroutines.runBlocking { JournalPreviousLookup.find(store, "", query) }
                        val filled = prior?.optJSONObject("measurements")?.let { m -> m.keys().asSequence().count { m.optString(it).isNotBlank() } }
                        "=> $origin failed=$failed ${prior?.optString("date")} ${prior?.optString("time")} C/T ${prior?.optString("cycle")} 값 $filled"
                    }
                }
                line("DONE")
                test.finish(Activity.RESULT_OK, Bundle().apply { putString("stream", out.readText()) })
                return
            }
            if (items) {
                step("품목 목록 (JournalItemCatalog.load)") { JournalItemCatalog.load(target.assets).size }
                step("품목 목록 다시") { JournalItemCatalog.load(target.assets).size }
                line("DONE")
                test.finish(Activity.RESULT_OK, Bundle().apply { putString("stream", out.readText()) })
                return
            }
            for (direct in if (sendSizes != null) listOf(false) else listOf(false, true)) {
                line("== ${if (direct) "packetSize=512 (사진 업로드 설정)" else "기본 설정 (일지 업로드)"}")
                var c: Connection? = step("connect") { DBHelper.openConnection(directCapture = direct) }
                fun fresh() { runCatching { c?.close() }; c = step("reconnect") { DBHelper.openConnection(directCapture = direct) } }
                step("SELECT 1") { c!!.createStatement().use { s -> s.queryTimeout = 20; s.executeQuery("SELECT 1").use { r -> r.next(); r.getInt(1) } } }
                    ?: fresh()
                step("journal table check") { c!!.let { JournalServer.available(it) } } ?: fresh()
                for (n in (sendSizes ?: sizes)) {
                    step("send $n bytes") {
                        c!!.prepareStatement("SELECT DATALENGTH(?)").use { s ->
                            s.queryTimeout = 30; s.setString(1, "x".repeat(n))
                            s.executeQuery().use { r -> r.next(); r.getLong(1) }
                        }
                    } ?: fresh()
                }
                if (sendSizes == null) for (n in sizes) {
                    step("receive $n bytes") {
                        c!!.prepareStatement("SELECT REPLICATE(CONVERT(varchar(max), 'x'), ?)").use { s ->
                            s.queryTimeout = 30; s.setInt(1, n)
                            s.executeQuery().use { r -> r.next(); r.getString(1).length }
                        }
                    } ?: fresh()
                }
                runCatching { c?.close() }
            }
            line("DONE")
            test.finish(Activity.RESULT_OK, Bundle().apply { putString("stream", out.readText()) })
        } catch (e: Throwable) {
            line("DONE with ${e.javaClass.simpleName}: ${e.message}")
            test.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", out.readText()) })
        }
    }
}
