package com.bsd.akProd

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Weight and C/T figures derived from a CPVC journal, shared by the entry form and the read-only view.
 * [amount] returns the value of a form key in kilograms (shot/product) or as entered (everything else).
 */
internal class JournalTotals(private val amount: (String) -> BigDecimal?) {
    private fun positive(key: String) = amount(key)?.takeIf { it >= BigDecimal.ZERO }

    val cavity = positive("cavity")?.takeIf { it > BigDecimal.ZERO }
    val shot = positive("shot")
    val product = positive("product")
    val standard = positive("standardWeight")
    val insert = cavity?.let { positive("insertUnitWeight")?.multiply(it) }
    val runner = if (shot != null && product != null && shot >= product) shot - product else null
    private val net = if (shot != null && insert != null && shot >= insert) shot - insert else null
    val perUnit = if (net != null && cavity != null) net.divide(cavity, 10, RoundingMode.HALF_UP) else null
    val difference = if (perUnit != null && standard != null) perUnit - standard else null
    val change = if (difference != null && standard != null && standard > BigDecimal.ZERO) {
        (difference * BigDecimal(100)).divide(standard, 2, RoundingMode.HALF_UP)
    } else null
    /** 개당 C/T (실측): (C/T + 직교체류시간) ÷ 캐비티수. A blank C/T is taken as 사출 + 냉각 when both are there. */
    val ct: BigDecimal? = run {
        val inject = positive("CT_INJECT")
        val cool = positive("CT_COOL")
        val cycle = positive("cycle") ?: if (inject != null && cool != null) inject + cool else null
        if (cycle == null || cavity == null) null
        else (cycle + (positive("ROBOT_DWELL") ?: BigDecimal.ZERO)).divide(cavity, 2, RoundingMode.HALF_UP)
    }

    /** Display text for a weight-table key: weights in grams with one decimal, 증감율 in %. */
    fun text(key: String): String = when (key) {
        "shot" -> grams(shot)
        "product" -> grams(product)
        "standardWeight" -> grams(standard)
        "insertShot" -> grams(insert)
        "runner" -> grams(runner)
        "actualWeight" -> grams(perUnit)
        "difference" -> grams(difference)
        "change" -> display(change, 2)
        else -> "—"
    }

    companion object {
        /** Keys whose form input is in grams while [JournalTotals] works in kilograms. */
        val gramInputs = setOf("shot", "product", "standardWeight", "insertUnitWeight")

        fun display(value: BigDecimal?, scale: Int = 4): String =
            value?.setScale(scale, RoundingMode.HALF_UP)?.toPlainString() ?: "—"

        /** A weight held in kilograms, shown in grams with one decimal. */
        fun grams(kilograms: BigDecimal?): String = display(kilograms?.movePointRight(3), 1)
    }
}
