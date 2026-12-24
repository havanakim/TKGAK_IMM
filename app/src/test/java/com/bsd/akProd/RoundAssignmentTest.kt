package com.bsd.akProd

import com.bsd.akProd.RoundAssignment.Place
import com.bsd.akProd.RoundAssignment.Row
import org.junit.Assert.assertEquals
import org.junit.Test

class RoundAssignmentTest {
    private val now = "2026-12-24T09:44:03.708"
    private fun row(id: Long, round: Int?, user: String, filled: Boolean, at: String? = null, day: String = "2026-12-24") =
        Row(id, round, user, day, filled, at)
    private fun place(rows: List<Row>, journal: String?, at: String = now) = RoundAssignment.place(rows, "A", at, journal)

    @Test fun firstCaptureOfTheDayIsOne() {
        assertEquals(Place(null, 1), place(emptyList(), ""))
        assertEquals(Place(null, 1), place(listOf(row(1, 5, "A", true, day = "2026-12-23")), null))
    }

    /** CPS01 on 2026-12-24: B's 2차 had only 계량, so A's 사출 went into it and A's 계량 became 3차. */
    @Test fun bothScreensOfAJournalShareANewRoundBesideAnotherWorkersHalfRow() {
        val other = row(155, 2, "B", filled = false)
        assertEquals(Place(null, 3), place(listOf(other), ""))
        val injection = row(157, 3, "A", filled = false)
        assertEquals(Place(157, 3), place(listOf(other.copy(filled = true), injection), "157"))
        // Also when B numbered another one in between.
        assertEquals(Place(157, 3), place(listOf(injection, row(158, 4, "B", true)), "157"))
    }

    @Test fun anotherWorkersCaptureIsNeverUsed() {
        assertEquals(Place(null, 3), place(listOf(row(155, 2, "B", filled = false)), "155"))
        assertEquals(Place(null, 3), place(listOf(row(155, 2, "B", filled = false)), null))
    }

    @Test fun takingAScreenAgainForTheSameJournalKeepsItsRound() {
        assertEquals(Place(157, 3), place(listOf(row(157, 3, "A", true, "2026-12-24T09:40:00.000")), "157"))
    }

    @Test fun aNewJournalDoesNotContinueAnOlderOne() {
        assertEquals(Place(null, 4), place(listOf(row(157, 3, "A", filled = false)), ""))
    }

    @Test fun aJournalWrittenAcrossMidnightStaysInItsRow() {
        val before = row(150, 6, "A", filled = false, day = "2026-12-23")
        assertEquals(Place(150, 6), place(listOf(before), "150"))
    }

    @Test fun withoutAJournalTheOwnLatestHalfRowIsCompleted() {
        val rows = listOf(row(1, 1, "A", false), row(2, 2, "A ", false), row(3, 3, "B", false))
        assertEquals(Place(2, 2), place(rows, null))
        assertEquals(Place(null, 4), place(rows.map { if (it.id == 2L) it.copy(filled = true) else it }, null))
    }

    @Test fun sendingTheSameRequestAgainFindsItsRow() {
        val rows = listOf(row(157, 3, "A", true, now), row(158, 4, "B", true))
        assertEquals(Place(157, 3), place(rows, ""))
        assertEquals(Place(157, 3), place(rows, null))
    }

    @Test fun roundIsWrittenAfterTheMachine() {
        assertEquals("""{"HMI":"C","MACHINE":"CPS01","ROUND":3,"FIELDS":{}}""",
            RoundAssignment.withRound("""{"HMI":"C","MACHINE":"CPS01","FIELDS":{}}""", 3))
        assertEquals("""{"MACHINE":"CPS01","ROUND":3,"FIELDS":{}}""",
            RoundAssignment.withRound("""{"MACHINE":"CPS01","ROUND":2,"FIELDS":{}}""", 3))
    }
}
