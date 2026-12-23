package com.bsd.akProd

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

internal class JournalEntrySheet(private val context: Context, parent: LinearLayout) {
    private val density = context.resources.displayMetrics.density
    private val viewport = dp(context.resources.configuration.screenWidthDp - 32)
    // Not named `width`: inside View.apply {} that name would resolve to the view's own (still 0) width.
    private val sheetWidth = if (viewport >= dp(688)) viewport else dp(16 * 54)
    private val table = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    /** The whole table at full width, for drawing it off screen (출력). */
    val view: LinearLayout get() = table

    init {
        parent.addView(HorizontalScrollView(context).apply {
            isFillViewport = true
            addView(table, FrameLayout.LayoutParams(sheetWidth, -2))
        }, LinearLayout.LayoutParams(-1, -2))
    }

    fun row() = LinearLayout(context).apply {
        isBaselineAligned = false
        table.addView(this, LinearLayout.LayoutParams(sheetWidth, -2))
    }

    /** A stack of rows that together occupy [span] columns of [row], used like an HTML rowspan. */
    fun group(row: LinearLayout, span: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        row.addView(this, LinearLayout.LayoutParams(0, -1, span.toFloat()))
    }

    fun subRow(group: LinearLayout): LinearLayout = LinearLayout(context).apply {
        isBaselineAligned = false
        group.addView(this, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    /** Colour key shown above the AKEP form: blue user input, yellow DB LOOKUP / direct input, grey CALCULATED. */
    fun legend(parent: LinearLayout) {
        val line = LinearLayout(context).apply {
            setPadding(0, dp(4), 0, dp(6))
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        for ((title, fill) in listOf(
            "노란색 · DB 조회 / 직접 입력" to LOOKUP, "회색 · 자동계산" to CALCULATED,
            "분홍색 · HMI 추출값" to HMIFILL, "초록색 · 키보드 입력" to TYPEDFILL
        )) line.addView(TextView(context).apply {
            text = title
            textSize = 11f
            setTextColor(INK)
            setPadding(dp(4), dp(1), dp(4), dp(1))
            setBackgroundColor(fill)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        for ((title, color) in listOf(
            "빨간 글씨 · 필수" to REQUIREDINK
        )) line.addView(TextView(context).apply {
            text = title
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color)
            setPadding(dp(4), dp(1), dp(4), dp(1))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
    }

    fun cell(row: LinearLayout, span: Int = 1, fill: Int = Color.WHITE): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(2), dp(3), dp(2))
            background = box(fill)
            row.addView(this, LinearLayout.LayoutParams(0, -1, span.toFloat()))
        }

    fun text(row: LinearLayout, value: String, span: Int = 1, fill: Int = HEADER, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            textSize = 12f
            setTextColor(INK)
            gravity = Gravity.CENTER
            minHeight = dp(26)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            cell(row, span, fill).addView(this, LinearLayout.LayoutParams(-1, -2))
        }

    fun box(fill: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(1).coerceAtLeast(1), 0xFFBAC8D5.toInt())
    }

    /** A cell that blocked saving: required or invalid, drawn with a thick red border until it is changed. */
    fun errorBox(fill: Int = BLANK) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(2).coerceAtLeast(2), REQUIREDINK)
    }

    private fun dp(value: Int) = (value * density).toInt()

    companion object {
        const val INK = 0xFF142638.toInt()
        /** Font color of required item names on the 등록 screen. */
        const val REQUIREDINK = 0xFFD32F2F.toInt()
        /** HMI 촬영 button tint. */
        const val HMIINK = 0xFFE65100.toInt()
        /** Input backgrounds on the 등록 screen: values from the HMI capture, values typed by keyboard. */
        const val HMIFILL = 0xFFFFD2D0.toInt()
        /** Inputs below the first 실측값 row that hold no HMI value. */
        const val BELOWFILL = 0xFFE8FFE8.toInt()
        /** The same inputs when they hold an HMI value. */
        const val BELOWHMIFILL = 0xFFFFFFE0.toInt()
        const val TYPEDFILL = 0xFFCDEBCF.toInt()
        /** Navy font of the values on those backgrounds. */
        const val MARKEDINK = 0xFF000080.toInt()
        const val HEADER = 0xFFE3EBF3.toInt()
        const val PREVIOUS = 0xFFF1F4F7.toInt()
        const val BLANK = 0xFFFCE2D2.toInt()
        const val MANUAL = 0xFFDCEAFB.toInt()
        const val LOOKUP = 0xFFFFF1B8.toInt()
        const val CALCULATED = 0xFFE7EAEE.toInt()
    }
}
