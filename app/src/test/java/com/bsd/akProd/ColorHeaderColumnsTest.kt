package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Test

class ColorHeaderColumnsTest {
    private val m = Cp3TableReader.METERING
    private fun col(left: Float, stage: String?) = ColorHeaderColumns.Column(left, .23f, left + .06f, .26f, stage)

    /** 12-14 10:33: 계량3 carried the red active bar and its box was missed; both 흘림방지 titles were cut short. */
    @Test fun missingActiveMeterAndCutSuckBackTitles() {
        val columns = listOf(col(.225f, null), col(.325f, "METER_1"), col(.39f, "METER_2"),
            col(.52f, "METER_4"), col(.585f, "METER_5"), col(.68f, null))
        val titles = listOf("방지1", "계랑1", "게량2", "계량4", "게량5", "림방지")
        val labeled = ColorHeaderColumns.label(columns, titles, m)
        assertEquals(listOf("SUCKBACK_1", "METER_1", "METER_2", "METER_3", "METER_4", "METER_5", "SUCKBACK_2"),
            labeled.map { it.stage })
        assertEquals(.455f, labeled[3].left, .001f)
    }

    /** 12-14 10:39: the 계량3 box was found but its title read empty; it is named, not doubled. */
    @Test fun unreadMeterTitleIsNamedNotAdded() {
        val columns = listOf(col(.2f, "SUCKBACK_1"), col(.3f, "METER_1"), col(.37f, "METER_2"), col(.44f, null),
            col(.51f, "METER_4"), col(.58f, "METER_5"), col(.7f, null))
        val labeled = ColorHeaderColumns.label(columns, listOf("흘림방지1", "계량1", "계량2", "", "계량4", "계량5", "흘림방지기"), m)
        assertEquals(listOf("SUCKBACK_1", "METER_1", "METER_2", "METER_3", "METER_4", "METER_5", "SUCKBACK_2"),
            labeled.map { it.stage })
    }

    /** "을림방지1" read on the right-hand box is still 흘림방지2. */
    @Test fun suckBackSideFollowsPosition() {
        val labeled = ColorHeaderColumns.label(listOf(col(.1f, "SUCKBACK_1"), col(.3f, "METER_1"), col(.36f, "METER_2"),
            col(.6f, "SUCKBACK_1")), listOf("흘림방지1", "계량1", "계량2", "을림방지1"), m)
        assertEquals(listOf("SUCKBACK_1", "METER_1", "METER_2", "SUCKBACK_2"), labeled.map { it.stage })
    }

    /** A wide gap (흘림방지1 → 계량2) is not filled, and the 사출 page is left as read. */
    @Test fun onlyMeterGapsOfWholeColumnsAreFilled() {
        val far = ColorHeaderColumns.label(listOf(col(.1f, "METER_1"), col(.5f, "METER_2"), col(.56f, "METER_4")),
            listOf("계량1", "계량2", "계량4"), m)
        assertEquals(listOf("METER_1", "METER_2", "METER_4"), far.map { it.stage })
        val injection = listOf(col(.1f, null), col(.2f, "INJECT_5"))
        assertEquals(injection, ColorHeaderColumns.label(injection, listOf("방지", "사출5"), Cp3TableReader.INJECTION))
    }
}
