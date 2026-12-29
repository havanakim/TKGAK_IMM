package com.bsd.akProd

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Input cells laid out like the HMI's own table: the stages (계량 1 …) across the top, the items (압력 …) down the
 * side. When the screen is too narrow for every stage, the rest follow in another block with its own header.
 */
internal class StageTable(
    context: Context,
    parent: LinearLayout,
    stages: Map<String, String>,
    rows: Map<String, String>,
    /** Stage columns per block; a block with fewer stages keeps the same column widths. */
    val slots: Int
) {
    /** The empty cell of each "STAGE_ROW" key, in screen order: left to right, then the next line. */
    val cells: Map<String, LinearLayout>

    init {
        val density = context.resources.displayMetrics.density
        val pad = (3 * density).toInt()
        fun line() = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = SIDE + slots
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        fun title(line: LinearLayout, value: String, weight: Float, side: Int) = line.addView(TextView(context).apply {
            text = value; textSize = 13f; setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL or side
            setPadding(pad, pad, pad, pad)
        }, LinearLayout.LayoutParams(0, -1, weight))
        cells = buildMap {
            for (block in stages.entries.chunked(slots)) {
                val head = line()
                title(head, "", SIDE, Gravity.START)
                block.forEach { title(head, it.value, 1f, Gravity.CENTER_HORIZONTAL) }
                for ((row, name) in rows) {
                    val line = line()
                    // The unit on its own line: "압력" over "(kgf/cm²)".
                    title(line, name.replace(" (", "\n("), SIDE, Gravity.START)
                    for (stage in block) put("${stage.key}_$row", LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(pad, 0, pad, pad)
                        line.addView(this, LinearLayout.LayoutParams(0, -1, 1f))
                    })
                }
            }
        }
    }

    companion object {
        /** Width of the item titles, in stage columns. */
        private const val SIDE = 1.2f
        /** Narrowest stage column that still shows a value such as 112.0. */
        private const val MIN_CELL_DP = 62

        /** How many of [stages] columns fit beside the item titles in [widthDp]. */
        fun slotsFor(widthDp: Int, stages: Int): Int =
            (widthDp / MIN_CELL_DP.toFloat() - SIDE).toInt().coerceIn(1, stages.coerceAtLeast(1))
    }
}
