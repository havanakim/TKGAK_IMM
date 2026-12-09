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

    fun archive(root: File, id: String, previews: List<File>) {
        val originals = previews.map(::originalFor).filter(File::isFile)
        if (originals.isEmpty()) return
        val destination = directory(root, id) ?: error("원본 사진 저장 번호를 확인하세요.")
        if (destination.isDirectory) return
        val temporary = File(destination.parentFile, ".${UUID.randomUUID()}")
        check(temporary.mkdirs()) { "원본 사진 폴더를 만들 수 없습니다." }
        try {
            originals.forEachIndexed { index, file ->
                file.copyTo(File(temporary, "${index + 1}.image"))
            }
            check(temporary.renameTo(destination) || destination.isDirectory) { "원본 사진을 보관하지 못했습니다." }
        } finally {
            temporary.deleteRecursively()
        }
    }

    fun showIfAvailable(activity: AppCompatActivity, payload: JSONObject, title: String = "추출 원본 사진",
                        addButton: (String, () -> Unit) -> Unit) {
        val images = images(activity.filesDir, payload)
        if (images.isEmpty()) return
        addButton("$title (${images.size}장)") {
            if (images.size == 1) show(activity, images.first(), 1)
            else AlertDialog.Builder(activity).setTitle("추출 원본 사진")
                .setItems(Array(images.size) { "사진 ${it + 1}" }) { _, index -> show(activity, images[index], index + 1) }
                .setNegativeButton("닫기", null).show()
        }
    }

    fun hasImages(root: File, payload: JSONObject): Boolean = images(root, payload).isNotEmpty()

    private fun images(root: File, payload: JSONObject): List<File> =
        directory(root, payload.optString(KEY))?.listFiles()
            ?.filter { it.isFile && it.extension == "image" && it.length() > 0 }
            ?.sortedBy { it.name }.orEmpty()

    private fun directory(root: File, id: String): File? {
        val uuid = runCatching { UUID.fromString(id).toString() }.getOrNull()
        return if (uuid == id) File(File(root, "hmi-originals"), id) else null
    }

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
