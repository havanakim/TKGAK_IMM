package com.bsd.akProd

import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat

internal class CaptureRegistrationLayout(activity: AppCompatActivity, private val form: LinearLayout) {
    private val widthDp = activity.resources.configuration.screenWidthDp
    private val density = activity.resources.displayMetrics.density
    private val split = widthDp >= 680
    private val formScroll = ScrollView(activity).apply { addView(form) }
    private val imagePanel = if (split) LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val padding = (12 * density).toInt()
        setPadding(padding, padding, padding, padding)
        addView(TextView(activity).apply {
            text = "HMI 이미지"
            textSize = 20f
            ViewCompat.setAccessibilityHeading(this, true)
        })
    } else form

    init {
        if (split) {
            activity.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                addView(imagePanel, LinearLayout.LayoutParams(0, -1, 1f))
                addView(formScroll, LinearLayout.LayoutParams(0, -1, 1f))
            })
        } else {
            activity.setContentView(formScroll)
        }
    }

    fun addPhotoSelector(selector: Spinner) {
        imagePanel.addView(selector, LinearLayout.LayoutParams(-1, -2))
    }

    fun addPreview(preview: CaptureRegionView) {
        val params = if (split) LinearLayout.LayoutParams(-1, 0, 1f)
        else LinearLayout.LayoutParams(-1, (350 * density).toInt())
        imagePanel.addView(preview, params)
    }

    fun fieldGrid() = FieldGrid(form.context, form, availableWidthPx =
        if (split) (widthDp * density / 2).toInt() else form.resources.displayMetrics.widthPixels)

    fun revealResults(anchor: View) {
        if (split) formScroll.post { formScroll.smoothScrollTo(0, anchor.top) }
    }
}
