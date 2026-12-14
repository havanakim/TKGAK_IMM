package com.bsd.akProd

/**
 * Names the green header columns of a color HMI table when their titles were read only in part, and puts back a
 * 계량 column whose header box was not found.
 *
 * - A title with "방지" in it (흘림방지1, but also 방지1, 림방지, 흘림방지리 …) is 흘림방지1 when it stands left of the
 *   계량 columns and 흘림방지2 when it stands right of them, whatever digit was read.
 * - The active stage's header carries a red bar on top, and its green box is then sometimes missed. When two named
 *   계량 columns are further apart than adjacent ones, the missing 계량 columns between them are placed at even steps.
 */
internal object ColorHeaderColumns {
    data class Column(val left: Float, val top: Float, val right: Float, val bottom: Float, val stage: String?) {
        val centerX get() = (left + right) / 2
        val width get() = right - left
    }

    fun label(columns: List<Column>, titles: List<String>, page: String): List<Column> {
        if (page != Cp3TableReader.METERING) return columns
        val meters = columns.filter { it.stage?.startsWith("METER_") == true }
        if (meters.isEmpty()) return columns
        val firstMeter = meters.minOf { it.centerX }
        val lastMeter = meters.maxOf { it.centerX }
        val named = columns.mapIndexedTo(mutableListOf()) { i, column ->
            val title = titles.getOrNull(i).orEmpty()
            when {
                column.stage?.startsWith("METER_") == true -> column
                !title.contains("방지") && column.stage?.startsWith("SUCKBACK_") != true -> column
                column.centerX < firstMeter -> column.copy(stage = "SUCKBACK_1")
                column.centerX > lastMeter -> column.copy(stage = "SUCKBACK_2")
                else -> column
            }
        }
        val width = meters.map { it.width }.sorted()[meters.size / 2]

        val added = mutableListOf<Column>()
        val ordered = named.filter { it.stage?.startsWith("METER_") == true }.sortedBy { it.centerX }
        for ((a, b) in ordered.zipWithNext()) {
            val from = a.stage!!.substringAfterLast('_').toIntOrNull() ?: continue
            val to = b.stage!!.substringAfterLast('_').toIntOrNull() ?: continue
            val missing = to - from - 1
            if (missing <= 0) continue
            val step = (b.centerX - a.centerX) / (missing + 1)
            // Adjacent 계량 columns are about one header width apart; anything else is not a gap of whole columns.
            if (step < width * .85f || step > width * 1.5f) continue
            for (k in 1..missing) {
                val stage = "METER_${from + k}"
                if (named.any { it.stage == stage }) continue
                val center = a.centerX + step * k
                // A box was found there but its title was not read: name it rather than add a second one.
                val unnamed = named.indexOfFirst { it.stage == null && kotlin.math.abs(it.centerX - center) < width * .5f }
                if (unnamed >= 0) { named[unnamed] = named[unnamed].copy(stage = stage); continue }
                val t = k.toFloat() / (missing + 1)
                added += Column(center - width / 2, a.top + (b.top - a.top) * t, center + width / 2,
                    a.bottom + (b.bottom - a.bottom) * t, stage)
            }
        }
        return (named + added).sortedBy { it.centerX }
    }
}
