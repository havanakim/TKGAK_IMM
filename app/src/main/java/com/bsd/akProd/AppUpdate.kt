package com.bsd.akProd

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * In-house updates without Google Play: scripts/publish-apk.ps1 puts a new APK into dbo.[TABLE]
 * (scripts/app-release-schema.sql). After login the app compares the newest active VERSION_CODE with its own, offers
 * the update, downloads the APK in 1 MB pieces (resuming a cut download), checks its SHA-256 and opens the Android
 * installer. Android asks the worker to allow installs from this app once, then to tap 설치 on every update.
 */
internal object AppUpdate {
    const val TABLE = "AKPROD_APP_RELEASE"
    private const val CHUNK = 1024 * 1024

    data class Release(val code: Int, val name: String, val bytes: Int, val sha256: String, val notes: String)

    /** The newest active release when it is newer than this app; null otherwise or while the table is missing. */
    fun newer(): Release? = DBHelper.openConnection().use { c ->
        val exists = c.createStatement().use { s ->
            s.queryTimeout = 10
            s.executeQuery("SELECT OBJECT_ID(N'dbo.$TABLE',N'U')").use { r -> r.next() && r.getObject(1) != null }
        }
        if (!exists) return null
        c.prepareStatement(
            "SELECT TOP (1) VERSION_CODE, VERSION_NAME, APK_BYTES, SHA256, NOTES FROM dbo.$TABLE WHERE ACTIVE = 1 ORDER BY VERSION_CODE DESC"
        ).use { s ->
            s.queryTimeout = 15
            s.executeQuery().use { r ->
                if (!r.next()) return null
                Release(r.getInt(1), r.getString(2).trim(), r.getInt(3), r.getString(4).trim().lowercase(), r.getString(5).orEmpty().trim())
                    .takeIf { it.code > BuildConfig.VERSION_CODE }
            }
        }
    }

    private fun file(activity: AppCompatActivity, release: Release) =
        File(File(activity.cacheDir, "updates").apply { mkdirs() }, "akprod-${release.code}.apk")

    /** Downloads [release] into the cache (continuing a partial file) and checks size and SHA-256. Blocking. */
    fun download(activity: AppCompatActivity, release: Release, progress: (Int) -> Unit): File {
        val target = file(activity, release)
        // Older downloads are of no use any more.
        target.parentFile?.listFiles()?.filter { it != target }?.forEach { it.delete() }
        if (target.length() > release.bytes) target.delete()
        DBHelper.openConnection().use { c ->
            RandomAccessFile(target, "rw").use { out ->
                var offset = out.length()
                out.seek(offset)
                while (offset < release.bytes) {
                    val piece = c.prepareStatement("SELECT SUBSTRING(APK, ?, ?) FROM dbo.$TABLE WHERE VERSION_CODE = ?").use { s ->
                        s.queryTimeout = 60
                        s.setLong(1, offset + 1); s.setInt(2, CHUNK); s.setInt(3, release.code)
                        s.executeQuery().use { r -> check(r.next()) { "업데이트 파일이 서버에서 삭제됐습니다." }; r.getBytes(1) }
                    }
                    check(piece != null && piece.isNotEmpty()) { "업데이트 파일을 끝까지 받지 못했습니다." }
                    out.write(piece)
                    offset += piece.size
                    progress((offset * 100 / release.bytes).toInt())
                }
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        target.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (target.length() != release.bytes.toLong() || sha != release.sha256) {
            target.delete()
            error("받은 업데이트 파일이 손상됐습니다. 다시 시도하세요.")
        }
        return target
    }

    /** Opens the installer for [apk], or first the setting that lets this app install updates. */
    fun install(activity: AppCompatActivity, apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity).setTitle("설치 허용 필요")
                .setMessage("처음 한 번만 필요합니다.\n다음 화면에서 '이 출처 허용'을 켜면 안드로이드가 앱을 다시 시작합니다.\n다시 로그인해 업데이트를 누르면 받아 둔 파일로 바로 설치합니다.")
                .setPositiveButton("설정 열기") { _, _ ->
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                }.setNegativeButton("나중에", null).show()
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.injection.photos", apk)
        activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    /**
     * Checks for an update and offers it. [quiet] (after login) says nothing when there is none or the server cannot
     * be reached; a tap on the version line reports either.
     */
    fun check(activity: AppCompatActivity, quiet: Boolean) {
        activity.lifecycleScope.launch {
            // A download of this version or an older one is installed already: free its space (about 200 MB).
            withContext(Dispatchers.IO) {
                File(activity.cacheDir, "updates").listFiles()?.filter {
                    (it.name.removePrefix("akprod-").removeSuffix(".apk").toIntOrNull() ?: 0) <= BuildConfig.VERSION_CODE
                }?.forEach { it.delete() }
            }
            val found = runCatching { withContext(Dispatchers.IO) { newer() } }
            if (activity.isFinishing) return@launch
            val release = found.getOrNull()
            when {
                release != null -> offer(activity, release)
                quiet -> Unit
                found.isFailure -> toast(activity, "업데이트 서버에 연결하지 못했습니다.")
                else -> toast(activity, "최신 버전입니다 (v${BuildConfig.VERSION_NAME}).")
            }
        }
    }

    private fun toast(activity: AppCompatActivity, text: String) =
        android.widget.Toast.makeText(activity, text, android.widget.Toast.LENGTH_LONG).show()

    private fun offer(activity: AppCompatActivity, release: Release) {
        val size = "%.0f MB".format(release.bytes / 1048576.0)
        AlertDialog.Builder(activity).setTitle("새 버전 v${release.name}")
            .setMessage(buildString {
                append("현재 v${BuildConfig.VERSION_NAME} → 새 버전 v${release.name} ($size)\n")
                if (release.notes.isNotBlank()) append("\n${release.notes}\n")
                append("\nWi-Fi가 잘 되는 곳에서 받으세요. 받는 중 끊기면 이어서 받습니다.")
            })
            .setNegativeButton("나중에", null)
            .setPositiveButton("업데이트") { _, _ -> start(activity, release) }
            .show()
    }

    private fun start(activity: AppCompatActivity, release: Release) {
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val text = TextView(activity).apply { text = "받는 중… 0%" }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
            addView(text); addView(bar)
        }
        val dialog = AlertDialog.Builder(activity).setTitle("업데이트 v${release.name}").setView(box)
            .setCancelable(false).setNegativeButton("중지", null).create()
        val job = activity.lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    val context = coroutineContext
                    download(activity, release) { percent ->
                        context.ensureActive() // 중지 stops after the current piece
                        activity.runOnUiThread { bar.progress = percent; text.text = "받는 중… $percent%" }
                    }
                }
                dialog.dismiss()
                install(activity, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dialog.dismiss()
                AlertDialog.Builder(activity).setTitle("업데이트 실패")
                    .setMessage((e.message ?: "업데이트를 받지 못했습니다.") + "\n다시 누르면 받은 데까지 이어서 받습니다.")
                    .setPositiveButton("다시") { _, _ -> start(activity, release) }
                    .setNegativeButton("닫기", null).show()
            }
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { job.cancel(); dialog.dismiss() }
        }
        dialog.show()
    }
}
