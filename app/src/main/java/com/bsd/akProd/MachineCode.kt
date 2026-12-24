package com.bsd.akProd

/**
 * 사출기 호기 codes, the MES resource codes: CP CPS01~CPS16, PB PBS01~PBS12. They were C01~C16 up to app 1.3.61 and
 * P01~P16 up to 1.3.62; journals, 임시저장 and unsent captures kept on a tablet from then are read with their new code.
 */
internal object MachineCode {
    private const val OLD = "(?:C(?:0[1-9]|1[0-6])|P(?:0[1-9]|1[0-2]))"
    private val old = Regex(OLD)
    private val oldInJson = Regex("(\"(?:MACHINE|machine)\"\\s*:\\s*\")($OLD)\"")

    fun current(code: String): String =
        if (old.matches(code)) (if (code[0] == 'C') "CPS" else "PBS") + code.drop(1) else code

    /** [json] text with an old code of "MACHINE" / "machine" replaced; everything else stays as it is. */
    fun currentJson(json: String): String =
        oldInJson.replace(json) { "${it.groupValues[1]}${current(it.groupValues[2])}\"" }
}
