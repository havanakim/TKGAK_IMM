package com.bsd.akProd

import java.util.Locale

internal object JournalMeasurementKeys {
    private val stageCode = Regex("(?:IF|IP|IV|IT|HP|HT|HV|BP|RV|RP|S|H)[0-9]+")

    fun formKey(sourceKey: String): String {
        val key = sourceKey.trim().uppercase(Locale.ROOT)
        val colorKey = Cp3TableReader.storedKey(key)
        if (colorKey != key) return colorKey
        return when {
            key.startsWith("HOLD_") -> holdingKey(key) ?: sourceKey
            key.matches(Regex("MBP[1-3]")) -> key.removePrefix("M")
            key.matches(Regex("MR[1-3]")) -> "RV" + key.last()
            key == "MS5" -> "S5"
            key == "MS0" -> "S0"
            stageCode.matches(key) || key in setOf("NH", "MATERIAL") -> key
            else -> sourceKey
        }
    }

    private fun holdingKey(key: String): String? {
        val match = Regex("HOLD_([1-5])_(PRESSURE|TIME|SPEED)").matchEntire(key) ?: return null
        val (stage, column) = match.destructured
        val prefix = when (column) {
            "PRESSURE" -> "HP"
            "TIME" -> "HT"
            else -> "HV"
        }
        return "$prefix$stage"
    }
}
