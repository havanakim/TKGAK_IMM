package com.bsd.akProd

import android.app.Activity
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 사출기 호기 (C01~C16) chooser for the CP registration screens. There is deliberately no default:
 * every new registration starts unselected so the operator must pick the machine before adding photos.
 */
class MachineNoPicker(private val activity: Activity, viewId: Int, prefix: String = "C") {
    companion object {
        /** CP 사출기 C01~C16. */
        val numbers = numbers("C")
        /** PB 사출기 P01~P16. */
        val pbNumbers = numbers("P")
        fun numbers(prefix: String) = (1..16).map { "$prefix%02d".format(it) }
    }

    private val numbers = numbers(prefix)

    val spinner = Spinner(activity).apply {
        id = viewId
        adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("사출기 호기 선택") + numbers)
    }

    var value: String?
        get() = spinner.selectedItemPosition.takeIf { it > 0 }?.let { numbers[it - 1] }
        set(number) {
            // Set by the screen (a restored draft or a reset), not chosen by the operator: keep the 차수 as it is.
            handled = number
            spinner.setSelection(number?.let { numbers.indexOf(it) + 1 }?.takeIf { it > 0 } ?: 0)
        }

    private var handled: String? = null

    /** Chooses [number] as if the operator had, so [autoRound] assigns its 차수. Unknown numbers are ignored. */
    fun choose(number: String) {
        val position = numbers.indexOf(number) + 1
        if (position > 0) spinner.setSelection(position)
    }

    fun clear() {
        value = null
    }

    /**
     * When the operator chooses a 호기, fills [round] with its next 차수 for today
     * ([CaptureSaveRepository.nextRound] for the screen's [column]). The 차수 can still be changed by hand.
     */
    fun autoRound(round: RoundNoPicker, column: () -> String) {
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?,
                                        position: Int, id: Long) {
                val chosen = value
                if (chosen == handled) return
                handled = chosen
                round.value = null
                if (chosen == null) return
                val owner = activity as? androidx.appcompat.app.AppCompatActivity ?: return
                val target = column()
                owner.lifecycleScope.launch {
                    val next = withContext(Dispatchers.IO) {
                        runCatching { CaptureSaveRepository.nextRound(chosen, target) }
                    }
                    if (value != chosen) return@launch
                    next.onSuccess {
                        round.value = it
                        Toast.makeText(activity, "$chosen 오늘 ${it}차로 지정했습니다.", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(activity, "차수를 불러오지 못했습니다. 직접 선택하세요.", Toast.LENGTH_LONG).show()
                    }
                }
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
    }

    /** True when a machine is chosen; otherwise tells the operator and opens the list. */
    fun ensureSelected(): Boolean {
        if (value != null) return true
        Toast.makeText(activity, "사출기 호기를 먼저 선택하세요.", Toast.LENGTH_LONG).show()
        spinner.requestFocus(); spinner.performClick()
        return false
    }
}

/**
 * 차수 (1차, 2차, 3차 …, increasing), filled in from the 사출기 호기 by [MachineNoPicker.autoRound]. It has no
 * default, so every new registration must pick it before adding photos.
 */
class RoundNoPicker(private val activity: Activity, viewId: Int) {
    companion object {
        const val MAX = 30
        val rounds = (1..MAX).toList()
    }

    val spinner = Spinner(activity).apply {
        id = viewId
        adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("차수 선택") + rounds.map { "${it}차" })
    }

    var value: Int?
        get() = spinner.selectedItemPosition.takeIf { it > 0 }?.let { rounds[it - 1] }
        set(round) = spinner.setSelection(round?.takeIf { it in 1..MAX } ?: 0)

    fun clear() {
        value = null
    }

    fun ensureSelected(): Boolean {
        if (value != null) return true
        Toast.makeText(activity, "차수를 먼저 선택하세요.", Toast.LENGTH_LONG).show()
        spinner.requestFocus(); spinner.performClick()
        return false
    }
}
