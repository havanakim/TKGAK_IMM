package com.bsd.akProd

/**
 * Which row of a 사출기 호기 a capture is saved into, and its 차수. 사출/보압 and 계량 share a row only when they belong
 * together: captured from the same 공정일지, or by the same 작업자 when no 공정일지 was open. A row another 작업자
 * started is never filled in or overwritten.
 */
internal object RoundAssignment {
    /**
     * A stored row of the same 호기. [filled]: it already holds the screen being saved, captured at [filledAt]
     * (the JSON's own CAPTURED_AT, "2026-12-24T09:44:03.708"). [day] is the row's date, "2026-12-24".
     */
    data class Row(val id: Long, val round: Int?, val user: String, val day: String, val filled: Boolean, val filledAt: String?)

    /** Save into the row [id], or insert a new row when it is null. */
    data class Place(val id: Long?, val round: Int?)

    /**
     * [rows] are the 호기's rows of the capture's date and the day before (a 공정일지 may be written across midnight).
     * [journalCapture] is the REQUEST_ID the open 공정일지 already took values from, blank if none yet, and null
     * when the capture was not started from a 공정일지.
     */
    fun place(rows: List<Row>, user: String, capturedAt: String, journalCapture: String?): Place {
        val day = capturedAt.take(10)
        val own = rows.filter { it.user.trim() == user.trim() }
        // The same request again, after an answer that never arrived.
        own.firstOrNull { it.filled && it.filledAt == capturedAt }?.let { return Place(it.id, it.round) }
        val shared = if (journalCapture != null) {
            // The other screen of this 공정일지, or the same screen taken again for it.
            own.firstOrNull { it.id.toString() == journalCapture }
        } else {
            own.filter { it.day == day && it.round != null }.maxByOrNull { it.round!! }?.takeIf { !it.filled }
        }
        if (shared != null) return Place(shared.id, shared.round)
        return Place(null, (rows.filter { it.day == day }.mapNotNull { it.round }.maxOrNull() ?: 0) + 1)
    }

    /** [json] with "ROUND" set to [round], right after "MACHINE". */
    fun withRound(json: String, round: Int): String {
        val bare = json.replaceFirst(Regex(",\\s*\"ROUND\"\\s*:\\s*(null|[0-9]+)"), "")
        val machine = checkNotNull(Regex("\"MACHINE\"\\s*:\\s*\"[^\"]*\"").find(bare)) { "사출기 호기가 없습니다." }
        return bare.replaceRange(machine.range, machine.value + ",\"ROUND\":$round")
    }
}
