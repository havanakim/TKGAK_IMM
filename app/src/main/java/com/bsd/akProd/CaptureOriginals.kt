package com.bsd.akProd

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object CaptureOriginals {
    const val KEY = "ORIGINAL_IMAGE_ID"

    fun originalFor(preview: File) = File(preview.parentFile, "${preview.name}.original")

    fun copyOriginal(activity: AppCompatActivity, uri: Uri, preview: File) {
        val original = originalFor(preview)
        try {
            requireNotNull(activity.contentResolver.openInputStream(uri)) { "원본 사진을 열 수 없습니다." }
                .use { input -> original.outputStream().use { output -> input.copyTo(output) } }
            check(original.length() > 0) { "원본 사진이 비어 있습니다." }
        } catch (error: Exception) {
            original.delete()
            preview.delete()
            throw error
        }
    }

    /**
     * Keeps the last photo of a capture (the final one; earlier tries are not kept or uploaded) under [id].
     * A [hold] folder is left out of [uploadPending] until [release]: a 온도 photo waits for its journal's upload.
     */
    fun archive(root: File, id: String, previews: List<File>, hold: Boolean = false) {
        val originals = previews.map(::originalFor).filter(File::isFile).takeLast(1)
        if (originals.isEmpty()) return
        val destination = directory(root, id) ?: error("원본 사진 저장 번호를 확인하세요.")
        if (destination.isDirectory) return
        val temporary = File(destination.parentFile, ".${UUID.randomUUID()}")
        check(temporary.mkdirs()) { "원본 사진 폴더를 만들 수 없습니다." }
        try {
            originals.forEachIndexed { index, file ->
                file.copyTo(File(temporary, "${index + 1}.image"))
            }
            if (hold) File(temporary, HOLD).createNewFile()
            check(temporary.renameTo(destination) || destination.isDirectory) { "원본 사진을 보관하지 못했습니다." }
        } finally {
            temporary.deleteRecursively()
        }
    }

    /** Marks a photo folder whose files are already in the DB ([CaptureOriginalDb]). */
    private const val IN_DB = ".db"
    /** Marks a photo folder kept back from upload ([archive] with hold). */
    private const val HOLD = ".hold"

    /** Lets a held photo folder be uploaded. */
    fun release(root: File, id: String) {
        directory(root, id)?.let { File(it, HOLD).delete() }
    }

    /** Removes a held photo folder that was replaced before upload; an uploaded or released one stays. */
    fun discard(root: File, id: String) {
        val folder = directory(root, id) ?: return
        if (File(folder, HOLD).exists()) folder.deleteRecursively()
    }
    private val uploader = Executors.newSingleThreadExecutor { Thread(it, "original-photo-upload").apply { isDaemon = true } }
    private val queued = AtomicBoolean(false)
    /** Ids known to have photos in the DB, so screens do not ask again. */
    private val stored = ConcurrentHashMap.newKeySet<String>()

    /**
     * Uploads, in the background, every photo folder on this device that is not in the DB yet: the capture just
     * saved and any kept from before. Folders stay on the device as a cache. A failure is logged and retried next time.
     */
    fun uploadPending(root: File, user: String) {
        if (user.isBlank() || !queued.compareAndSet(false, true)) return
        uploader.execute {
            queued.set(false)
            val folders = File(root, "hmi-originals").listFiles()
                ?.filter { it.isDirectory && CaptureOriginalDb.uuid(it.name) != null && !File(it, IN_DB).exists() && !File(it, HOLD).exists() }
                .orEmpty()
            for (folder in folders) {
                val files = imagesIn(folder)
                if (files.isEmpty()) continue
                try {
                    if (!CaptureOriginalDb.upload(folder.name, user, files)) {
                        CaptureDbLog.write("original photo upload skipped: ${CaptureOriginalDb.TABLE} missing")
                        return@execute
                    }
                    File(folder, IN_DB).createNewFile()
                    stored += folder.name
                } catch (e: Exception) {
                    CaptureDbLog.write("original photo upload failed id=${folder.name} ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
    }

    /**
     * Adds a button for the photos of [payload]: from this device, or, when they are not here, from the DB on click.
     * A capture has [KEY] only when it was saved with photos.
     */
    fun showIfAvailable(activity: AppCompatActivity, payload: JSONObject, title: String = "추출 원본 사진",
                        addButton: (String, () -> Unit) -> Unit) {
        val id = payload.optString(KEY)
        val images = images(activity.filesDir, payload)
        if (images.isNotEmpty()) addButton("$title (${images.size}장)") { choose(activity, images) }
        else if (CaptureOriginalDb.uuid(id) != null) addButton(title) { fetch(activity, id) }
    }

    /** True if the photos of [payload] are on this device or in the DB. Queries the DB: call off the main thread. */
    fun hasImages(root: File, payload: JSONObject): Boolean {
        if (images(root, payload).isNotEmpty()) return true
        val id = CaptureOriginalDb.uuid(payload.optString(KEY)) ?: return false
        if (id in stored) return true
        return ((CaptureOriginalDb.counts(listOf(id))[id] ?: 0) > 0).also { if (it) stored += id }
    }

    private fun fetch(activity: AppCompatActivity, id: String) {
        val dialog = AlertDialog.Builder(activity).setTitle("추출 원본 사진")
            .setMessage("DB에서 원본 사진을 불러오는 중…").setNegativeButton("닫기", null).show()
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { cache(activity.filesDir, id) } }
            if (!dialog.isShowing) return@launch
            result.fold({ files ->
                if (files.isEmpty()) dialog.setMessage("DB와 이 기기에 원본 사진이 없습니다.")
                else { dialog.dismiss(); choose(activity, files) }
            }) { dialog.setMessage("원본 사진을 불러오지 못했습니다: ${it.message}") }
        }
    }

    /** Downloads the DB photos of [id] into this device's photo folder, which then serves later views. */
    private fun cache(root: File, id: String): List<File> {
        val destination = directory(root, id) ?: return emptyList()
        if (destination.isDirectory) imagesIn(destination).takeIf { it.isNotEmpty() }?.let { return it }
        destination.parentFile?.mkdirs()
        val temporary = File(destination.parentFile, ".${UUID.randomUUID()}")
        check(temporary.mkdirs()) { "원본 사진 폴더를 만들 수 없습니다." }
        try {
            if (CaptureOriginalDb.download(id, temporary) == 0) return emptyList()
            File(temporary, IN_DB).createNewFile()
            destination.deleteRecursively()
            check(temporary.renameTo(destination)) { "원본 사진을 보관하지 못했습니다." }
        } finally {
            temporary.deleteRecursively()
        }
        stored += id
        return imagesIn(destination)
    }

    private fun choose(activity: AppCompatActivity, images: List<File>) {
        if (images.size == 1) show(activity, images.first(), 1)
        else AlertDialog.Builder(activity).setTitle("추출 원본 사진")
            .setItems(Array(images.size) { "사진 ${it + 1}" }) { _, index -> show(activity, images[index], index + 1) }
            .setNegativeButton("닫기", null).show()
    }

    private fun images(root: File, payload: JSONObject): List<File> =
        directory(root, payload.optString(KEY))?.let(::imagesIn).orEmpty()

    private fun imagesIn(folder: File): List<File> = folder.listFiles()
        ?.filter { it.isFile && it.extension == "image" && it.length() > 0 }
        ?.sortedBy { it.nameWithoutExtension.toIntOrNull() ?: Int.MAX_VALUE }.orEmpty()

    private fun directory(root: File, id: String): File? =
        CaptureOriginalDb.uuid(id)?.let { File(File(root, "hmi-originals"), it) }
    private fun show(activity: AppCompatActivity, file: File, index: Int) {
        val preview = ImageView(activity).apply {
            adjustViewBounds = true
            contentDescription = "HMI 원본 사진 $index"
        }
        val dialog = AlertDialog.Builder(activity).setTitle("HMI 원본 사진 $index")
            .setView(preview).setPositiveButton("닫기", null).show()
        activity.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { runCatching { decode(file) }.getOrNull() }
            if (!dialog.isShowing) return@launch
            if (bitmap != null) preview.setImageBitmap(bitmap)
            else dialog.setTitle("원본 사진을 열 수 없습니다.")
        }
    }

    private fun decode(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("원본 사진을 열 수 없습니다.")
        val exif = ExifInterface(file)
        val matrix = Matrix().apply {
            postRotate(exif.rotationDegrees.toFloat())
            if (exif.isFlipped) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
