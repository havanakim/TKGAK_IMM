package com.bsd.akProd

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Uploads journals saved on this tablet ([InjectionJournalStore] pending rows) to [JournalServer].
 *
 * Right after a save the upload is tried at once. When the network is slow (weak link, slow DB round trip or a slow
 * row) it stops and the tablet switches to batch mode for 15 minutes: what is left is uploaded together by
 * [JournalUploadWorker] every 15 minutes while a network is connected, so nobody waits on a save. Each batch run sends
 * everything pending and ends batch mode when the network has become fast again.
 */
internal object JournalSync {
    private const val PREFS = "journal-sync"
    private const val BATCH_UNTIL = "batchUntil"
    private const val WORK = "journal-upload"
    private val lock = ReentrantLock()

    // Limits for an upload right after a save; beyond them the network counts as slow.
    private const val MIN_LINK_KBPS = 1000
    private const val SLOW_ROUND_TRIP_MS = 2000L
    private const val SLOW_ROW_MS = 4000L
    private const val INTERACTIVE_BUDGET_MS = 15000L
    private const val BATCH_HOLD_MS = 15 * 60 * 1000L

    data class Report(
        val sent: Int, val left: Int, val slow: Boolean = false,
        val missingTable: Boolean = false, val busy: Boolean = false, val error: String? = null
    )

    /** True while the tablet uploads in batch (the network was found slow in the last 15 minutes). */
    fun batchMode(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(BATCH_UNTIL, 0) > System.currentTimeMillis()

    private fun setBatch(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(BATCH_UNTIL, if (on) System.currentTimeMillis() + BATCH_HOLD_MS else 0).apply()
    }

    /** Downstream bandwidth the system reports for the active network, or null when unknown. */
    private fun linkKbps(context: Context): Int? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return 0
        return caps.linkDownstreamBandwidthKbps.takeIf { caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
    }

    /** Starts the 15-minute batch upload (kept across restarts; runs only with a network). UPDATE moves a tablet still on the old hourly schedule to this one. */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<JournalUploadWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * Uploads pending journals; blocking, call off the main thread. [interactive] (right after a save or on the
     * 조회 screen) skips the upload in batch mode and stops as soon as the network proves slow; the 15-minute batch
     * sends everything.
     */
    fun push(context: Context, interactive: Boolean): Report {
        val store = InjectionJournalStore(context.applicationContext)
        if (!lock.tryLock()) return Report(0, store.pendingCount(), busy = true)
        try {
            val uploads = store.unsent()
            if (uploads.isEmpty()) return Report(0, 0)
            if (interactive && batchMode(context)) return Report(0, uploads.size, slow = true)
            val link = linkKbps(context)
            if (link == 0) return Report(0, uploads.size, error = "네트워크에 연결되지 않았습니다.")
            if (interactive && link != null && link < MIN_LINK_KBPS) {
                setBatch(context, true); return Report(0, uploads.size, slow = true)
            }
            val started = SystemClock.elapsedRealtime()
            var sent = 0
            var slow = false
            try {
                DBHelper.openConnection().use { c ->
                    if (!JournalServer.available(c)) return Report(0, uploads.size, missingTable = true)
                    val roundTrip = SystemClock.elapsedRealtime() - started
                    if (roundTrip > SLOW_ROUND_TRIP_MS) slow = true
                    for (upload in uploads) {
                        if (interactive && slow) break
                        val rowStart = SystemClock.elapsedRealtime()
                        JournalServer.write(c, upload)
                        store.sent(upload)
                        sent++
                        val now = SystemClock.elapsedRealtime()
                        if (now - rowStart > SLOW_ROW_MS || now - started > INTERACTIVE_BUDGET_MS) slow = true
                    }
                }
            } catch (e: Exception) {
                CaptureDbLog.write("journal upload failed sent=$sent ${e.javaClass.simpleName}: ${e.message}")
                setBatch(context, true)
                return Report(sent, uploads.size - sent, slow = true, error = e.message)
            }
            setBatch(context, slow)
            CaptureDbLog.write("journal upload sent=$sent left=${uploads.size - sent} slow=$slow ms=${SystemClock.elapsedRealtime() - started}")
            return Report(sent, uploads.size - sent, slow = slow)
        } finally {
            lock.unlock()
        }
    }
}

/** The 15-minute batch upload of [JournalSync]. */
class JournalUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val report = JournalSync.push(applicationContext, interactive = false)
        if (report.error != null && report.left > 0) Result.retry() else Result.success()
    }
}
