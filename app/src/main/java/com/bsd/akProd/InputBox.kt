package com.bsd.akProd

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.EditText

/**
 * Bordered box look for the capture screens' value inputs. After a photo has been read, an empty box is
 * filled yellow so the missing values stand out; it turns back to white as soon as a value is entered.
 */
internal object InputBox {
    private val BORDER = Color.parseColor("#8C8C8C")
    private val FILLED = Color.WHITE
    private val BLANK = Color.parseColor("#FEF2BB")
    private val NOT_APPLICABLE = Color.parseColor("#F1F1F4")

    /** Gives [input] the bordered white box. */
    fun style(input: EditText) {
        val density = input.resources.displayMetrics.density
        input.background = GradientDrawable().apply {
            setColor(FILLED)
            setStroke((1 * density).toInt().coerceAtLeast(1), BORDER)
            cornerRadius = 4 * density
        }
        val h = (6 * density).toInt()
        val v = (8 * density).toInt()
        input.setPadding(h, v, h, v)
    }

    /**
     * Yellow when [highlight] (a photo was read) and [input] is empty; grey when the item does not apply
     * (해당없음 or 표시없음); otherwise white.
     */
    fun mark(input: EditText, highlight: Boolean, notApplicable: Boolean) {
        val fill = when {
            notApplicable -> NOT_APPLICABLE
            highlight && input.text.isBlank() -> BLANK
            else -> FILLED
        }
        (input.background as? GradientDrawable)?.setColor(fill)
    }
}
