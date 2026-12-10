package com.bsd.akProd

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import android.view.View
import android.view.ViewGroup
import java.io.FileOutputStream

/**
 * Prints a rendered journal sheet through the Android print framework (printer or "PDF로 저장").
 * The sheet is drawn to a bitmap, scaled to the page width and split between its rows across pages.
 */
internal object JournalPrint {

    fun print(context: Context, jobName: String, title: String, subtitle: String, sheet: View): Boolean {
        if (sheet.width <= 0 || sheet.height <= 0) return false
        val bitmap = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            sheet.draw(this)
        }
        // Row bottoms of the table, so a page never cuts through a row.
        val breaks = (sheet as? ViewGroup)?.let { group ->
            (0 until group.childCount).map { group.getChildAt(it).bottom }.filter { it > 0 }
        }.orEmpty().ifEmpty { listOf(sheet.height) }
        val manager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val attributes = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4.asLandscape())
            .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
            .build()
        manager.print(jobName, Adapter(context, jobName, title, subtitle, bitmap, breaks), attributes)
        return true
    }

    private class Adapter(
        private val context: Context,
        private val fileName: String,
        private val title: String,
        private val subtitle: String,
        private val bitmap: Bitmap,
        private val breaks: List<Int>,
    ) : PrintDocumentAdapter() {
        private var attributes: PrintAttributes? = null
        /** Bitmap row ranges [start, end) that go on each page. */
        private var pages: List<IntRange> = emptyList()
        private var scale = 1f

        override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes,
                              cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?) {
            if (cancellationSignal?.isCanceled == true) {
                callback.onLayoutCancelled()
                return
            }
            attributes = newAttributes
            val probe = PrintedPdfDocument(context, newAttributes)
            val info = probe.pageContentRect
            probe.close()
            val contentWidth = info.width() - MARGIN * 2
            scale = contentWidth / bitmap.width.toFloat()
            val result = mutableListOf<IntRange>()
            var start = 0
            while (start < bitmap.height) {
                // The first page also carries the 결재란, so less of the sheet fits under its header.
                val header = if (result.isEmpty()) FIRST_HEADER else HEADER
                val pageRows = ((info.height() - MARGIN * 2 - header) / scale).toInt().coerceAtLeast(1)
                val limit = start + pageRows
                // Last row bottom that still fits; fall back to a hard cut for a row taller than a page.
                val end = breaks.lastOrNull { it in (start + 1)..limit }
                    ?: minOf(limit, bitmap.height)
                result += start until end
                start = end
            }
            pages = result
            val docInfo = PrintDocumentInfo.Builder("$fileName.pdf")
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(pages.size)
                .build()
            callback.onLayoutFinished(docInfo, newAttributes != oldAttributes)
        }

        override fun onWrite(pageRanges: Array<out PageRange>, destination: ParcelFileDescriptor,
                             cancellationSignal: CancellationSignal?, callback: WriteResultCallback) {
            val pdf = attributes?.let { PrintedPdfDocument(context, it) }
                ?: return callback.onWriteFailed("인쇄 준비가 되지 않았습니다.")
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                color = Color.BLACK
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 9f
                color = Color.DKGRAY
            }
            val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
            try {
                pages.forEachIndexed { index, rows ->
                    if (cancellationSignal?.isCanceled == true) {
                        callback.onWriteCancelled()
                        return
                    }
                    val page = pdf.startPage(index)
                    val canvas = page.canvas
                    val rect = pdf.pageContentRect
                    val left = rect.left + MARGIN
                    val top = rect.top + MARGIN
                    val right = rect.right - MARGIN
                    val header = if (index == 0) FIRST_HEADER else HEADER
                    canvas.drawText(title, left, top + 14f, titlePaint)
                    canvas.drawText(subtitle, left, top + header - 10f, textPaint)
                    val pageNo = "${index + 1} / ${pages.size}"
                    if (index == 0) approvalBox(canvas, right, top)
                    else canvas.drawText(pageNo, right - textPaint.measureText(pageNo), top + header - 10f, textPaint)
                    val source = Rect(0, rows.first, bitmap.width, rows.last + 1)
                    val target = RectF(left, top + header, left + bitmap.width * scale,
                        top + header + source.height() * scale)
                    canvas.drawBitmap(bitmap, source, target, imagePaint)
                    pdf.finishPage(page)
                }
                FileOutputStream(destination.fileDescriptor).use { pdf.writeTo(it) }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (error: Exception) {
                callback.onWriteFailed(error.message)
            } finally {
                pdf.close()
            }
        }

        override fun onFinish() {
            bitmap.recycle()
        }
    }

    /** 결재란 like the paper 공정관리일지: a vertical "결재" label, then 담당 · 검토 · 승인 with blank sign boxes. */
    private fun approvalBox(canvas: Canvas, right: Float, top: Float) {
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
            color = Color.BLACK
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 9f
            color = Color.BLACK
            textAlign = Paint.Align.CENTER
        }
        val titles = listOf("담당", "검토", "승인")
        val left = right - APPROVAL_LABEL - APPROVAL_CELL * titles.size
        val bottom = top + APPROVAL_HEIGHT
        val split = top + APPROVAL_TITLE
        canvas.drawRect(left, top, right, bottom, line)
        canvas.drawLine(left + APPROVAL_LABEL, top, left + APPROVAL_LABEL, bottom, line)
        canvas.drawLine(left + APPROVAL_LABEL, split, right, split, line)
        val labelX = left + APPROVAL_LABEL / 2
        val middle = (top + bottom) / 2
        canvas.drawText("결", labelX, middle - 3f, text)
        canvas.drawText("재", labelX, middle + 9f, text)
        titles.forEachIndexed { index, title ->
            val cellLeft = left + APPROVAL_LABEL + APPROVAL_CELL * index
            if (index > 0) canvas.drawLine(cellLeft, top, cellLeft, bottom, line)
            canvas.drawText(title, cellLeft + APPROVAL_CELL / 2, split - 4f, text)
        }
    }

    private const val MARGIN = 18f
    private const val HEADER = 38f
    private const val APPROVAL_LABEL = 18f
    private const val APPROVAL_CELL = 62f
    private const val APPROVAL_TITLE = 15f
    private const val APPROVAL_HEIGHT = 58f
    /** First-page header: title and info line beside the 결재란, plus a gap before the sheet. */
    private const val FIRST_HEADER = APPROVAL_HEIGHT + 8f
}
