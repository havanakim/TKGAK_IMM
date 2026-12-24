package com.bsd.akProd

import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * 사출기 호기 (CPS01~CPS16) and today's 차수 of a CP registration screen. Opened from the 공정일지 form the 호기 is
 * [given] and neither is shown; without it (HMI 데이타 추출 from the 추출자료 list) only the 호기 is chosen here, with
 * no default. The 차수 is numbered by the save itself ([RoundAssignment]) and never shown.
 */
class MachineNoPicker(
    private val activity: AppCompatActivity,
    viewId: Int,
    prefix: String = "CPS",
    given: String?,
    state: Bundle?
) {
    companion object {
        /** CP 사출기 CPS01~CPS16. */
        val numbers = numbers("CPS")
        /** PB 사출기 PBS01~PBS12. */
        val pbNumbers = numbers("PBS", 12)
        fun numbers(prefix: String, count: Int = 16) = (1..count).map { "$prefix%02d".format(it) }
        private const val MACHINE = "machineNo"
    }

    private val numbers = if (prefix == "PBS") pbNumbers else numbers(prefix)
    private val given = given?.takeIf { it in numbers }

    /** Whether the operator has to choose the 호기, so [spinner] belongs on the screen. */
    val visible = this.given == null

    val spinner = Spinner(activity).apply {
        id = viewId
        adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("사출기 호기 선택") + numbers)
    }

    var value: String? = null
        private set

    init {
        value = state?.getString(MACHINE) ?: this.given
        spinner.setSelection(value?.let { numbers.indexOf(it) + 1 } ?: 0)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                value = if (position > 0) numbers[position - 1] else null
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    /** Whether a 호기 is known; otherwise asks for it. */
    fun ensureChosen(): Boolean {
        if (value != null) return true
        Toast.makeText(activity, "사출기 호기를 먼저 선택하세요.", Toast.LENGTH_LONG).show()
        spinner.requestFocus(); spinner.performClick()
        return false
    }

    /** A new registration on the same screen: the [given] 호기 again, otherwise to be chosen anew. */
    fun restart() {
        value = given
        spinner.setSelection(given?.let { numbers.indexOf(it) + 1 } ?: 0)
    }

    fun save(out: Bundle) {
        out.putString(MACHINE, value)
    }
}
