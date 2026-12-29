package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Test

class StageTableTest {
    @Test
    fun allStagesOnOneLineOnTheTablet() {
        assertEquals(7, StageTable.slotsFor(1280 / 2 - 26, 7))
        assertEquals(8, StageTable.slotsFor(1280 / 2 - 26, 8))
    }

    @Test
    fun narrowScreensContinueInAnotherBlock() {
        assertEquals(5, StageTable.slotsFor(832 / 2 - 14, 7))
        assertEquals(4, StageTable.slotsFor(384 - 14, 7))
        assertEquals(1, StageTable.slotsFor(60, 7))
    }
}
