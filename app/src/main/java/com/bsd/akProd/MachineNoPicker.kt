package com.bsd.akProd

import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 사출기 호기 (C01~C16) and today's 차수 of a CP registration screen. Opened from the 공정일지 form the 호기 is
 * [given] and neither is shown; without it (HMI 데이타 추출 from the 추출자료 list) only the 호기 is chosen here, with
 * no default. The 차수 is always numbered automatically ([CaptureSaveRepository.nextRound] for [column]) and never shown.
 */
class MachineNoPicker(
    private val activity: AppCompatActivity,
    viewId: Int,
    prefix: String = "C",
    given: String?,
    state: Bundle?,
    private val column: () -> String
) {
    companion object {
        /** CP 사출기 C01~C16. */
        val numbers = numbers("C")
        /** PB 사출기 P01~P16. */
        val pbNumbers = numbers("P")
        fun numbers(prefix: String) = (1..16).map { "$prefix%02d".format(it) }
        private const val MACHINE = "machineNo"
        private const val ROUND = "roundNo"
    }

    private val numbers = numbers(prefix)
    private val given = given?.takeIf { it in numbers }

    /** Whether the operator has to choose the 호기, so [spinner] belongs on the screen. */
    val visible = this.given == null

    val spinner = Spinner(activity).apply {
        id = viewId
        adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("사출기 호기 선택") + numbers)
    }

    var value: String? = null
        private set

    /** 차수 of this registration; null until the server has answered. */
    var round: Int? = null
        private set

    private var lookup: Job? = null
    private var waiting: (() -> Unit)? = null

    init {
        value = state?.getString(MACHINE) ?: this.given
        round = state?.getInt(ROUND)?.takeIf { it > 0 }
        spinner.setSelection(value?.let { numbers.indexOf(it) + 1 } ?: 0)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = if (position > 0) numbers[position - 1] else null
                if (chosen != value) assign(chosen)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        if (value != null && round == null) assign(value)
    }

    /** Makes [machine] the 호기 and asks the server for its next 차수. */
    private fun assign(machine: String?) {
        lookup?.cancel()
        value = machine
        round = null
        if (machine == null) {
            waiting = null
            return
        }
        lookup = activity.lifecycleScope.launch {
            val next = withContext(Dispatchers.IO) {
                runCatching { CaptureSaveRepository.nextRound(machine, column()) }
            }
            val then = waiting
            waiting = null
            next.onSuccess {
                round = it
                then?.invoke()
            }.onFailure {
                CaptureDbLog.write("next round failed ${it.javaClass.simpleName}: ${it.message}")
                // Asked again by the next touch on a button; only somebody waiting for it has to know.
                if (then != null) Toast.makeText(
                    activity, "서버에서 등록 번호를 받지 못했습니다. 네트워크 연결을 확인하고 다시 눌러 주세요.", Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Runs [action] once 호기 and 차수 are known: now, after the 차수 arrives, or not at all without a 호기. */
    fun whenReady(action: () -> Unit) {
        val machine = value
        if (machine == null) {
            Toast.makeText(activity, "사출기 호기를 먼저 선택하세요.", Toast.LENGTH_LONG).show()
            spinner.requestFocus(); spinner.performClick()
            return
        }
        if (round != null) {
            action()
            return
        }
        waiting = action
        if (lookup?.isActive != true) assign(machine)
    }

    /** A new registration on the same screen: the [given] 호기 again with a new 차수, otherwise to be chosen anew. */
    fun restart() {
        waiting = null
        assign(given)
        spinner.setSelection(given?.let { numbers.indexOf(it) + 1 } ?: 0)
    }

    fun save(out: Bundle) {
        out.putString(MACHINE, value)
        out.putInt(ROUND, round ?: 0)
    }
}
