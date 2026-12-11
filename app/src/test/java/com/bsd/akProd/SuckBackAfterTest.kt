package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 계량·배압 및 흘림방지 (mono): 흘림 방지 설정 "2 : 계량 이후 : YES: 001.0 mm" → [Cp14TableReader.SUCK_BACK]. */
class SuckBackAfterTest {
    private fun w(text: String, left: Float, top: Float, right: Float, h: Float = .02f) =
        Cp14TableReader.Word(text, left, top, right, top + h)

    private val lines = listOf(
        w("1", .20f, .60f, .21f), w("계량", .24f, .60f, .30f), w("이전", .31f, .60f, .37f), w(":", .40f, .60f, .41f),
        w("NO:", .46f, .60f, .52f), w("000.0", .53f, .60f, .63f), w("mm", .64f, .60f, .68f),
        w("2", .20f, .625f, .21f), w("계량", .24f, .625f, .30f), w("이후", .31f, .625f, .37f), w(":", .40f, .625f, .41f),
        w("YES:", .44f, .625f, .52f), w("001.0", .53f, .625f, .63f), w("mm", .64f, .625f, .68f),
        w("3", .20f, .65f, .21f), w("흘림방지", .24f, .65f, .34f), w("속도", .35f, .65f, .40f), w("40.0", .55f, .65f, .63f)
    )

    @Test
    fun valueOfTheSecondLine() {
        assertEquals("1", Cp14TableReader.suckBackAfter(lines)?.value)
    }

    @Test
    fun secondLineAloneFoundByItsKoreanLabel() {
        val only = lines.filterNot { it.text == "NO:" }
        assertEquals("1", Cp14TableReader.suckBackAfter(only)?.value)
    }

    @Test
    fun firstLineAloneIsNotTaken() {
        // Only "NO: 000.0" (계량 이전) read: no second marker and no 이후 on its line.
        val first = lines.filter { it.top < .61f }
        assertNull(Cp14TableReader.suckBackAfter(first))
    }

    @Test
    fun valueReadInPieces() {
        val pieces = lines.filterNot { it.text == "001.0" } + w("001", .53f, .625f, .59f) + w(".0", .595f, .625f, .63f)
        assertEquals("1", Cp14TableReader.suckBackAfter(pieces)?.value)
    }

    @Test
    fun readAsPartOfTheMeteringScreen() {
        val cells = Cp14TableReader.read(lines, Cp14TableReader.METERING).cells
        assertEquals("1", cells[Cp14TableReader.SUCK_BACK]?.value)
        assertNull(Cp14TableReader.read(lines, Cp14TableReader.INJECTION).cells[Cp14TableReader.SUCK_BACK])
    }
}

/** 계량·배압 및 흘림방지 (mono): "냉각 시간 065.0 021.5 sec" → [Cp14TableReader.COOL_TIME] = the left value. */
class CoolTimeTest {
    private fun w(text: String, left: Float, top: Float, right: Float, h: Float = .02f) =
        Cp14TableReader.Word(text, left, top, right, top + h)

    private val latin = listOf(
        w("0.0", .55f, .50f, .60f), w("0.0", .65f, .50f, .70f), w("sec", .75f, .50f, .79f),
        w("065.0", .53f, .53f, .60f), w("021.5", .63f, .53f, .70f), w("sec", .75f, .53f, .79f),
        w("000.0", .53f, .56f, .60f), w("000.0", .63f, .56f, .70f), w("sec", .75f, .56f, .79f)
    )

    @Test
    fun leftValueOfTheMiddleSecRow() {
        assertEquals("65", Cp14TableReader.coolTime(latin)?.value)
    }

    @Test
    fun leftValueRightOfTheKoreanLabel() {
        val korean = listOf(w("냉각", .20f, .53f, .26f), w("시간", .27f, .53f, .33f), w("065.0", .53f, .53f, .60f), w("021.5", .63f, .53f, .70f))
        assertNull(Cp14TableReader.coolTime(korean.filterNot { it.text == "065.0" }))
        assertNull(Cp14TableReader.coolTime(korean.map { if (it.text == "065.0") it.copy(text = "865") else it }))
        assertEquals("65", Cp14TableReader.coolTime(korean)?.value)
    }

    @Test
    fun aRowWithOneNumberIsNotTaken() {
        assertNull(Cp14TableReader.coolTime(latin.filterNot { it.text == "065.0" }))
    }

    @Test
    fun rowFoundFourLinesAboveTheSuckBackMarkers() {
        val words = listOf(
            w("NO:", .40f, .70f, .45f), w("000.0", .47f, .70f, .54f),
            w("YES:", .39f, .725f, .45f), w("001.0", .47f, .725f, .54f),
            w("000.0", .55f, .65f, .62f), w("000.0", .66f, .65f, .73f),
            w("070.0", .55f, .625f, .62f), w("034.3", .66f, .625f, .73f)
        )
        val label = Cp14TableReader.coolLabelFromMarkers(words)!!
        assertEquals("70", Cp14TableReader.coolTime(words + label)?.value)
    }

    @Test
    fun readAsPartOfTheMeteringScreen() {
        assertEquals("65", Cp14TableReader.read(latin, Cp14TableReader.METERING).cells[Cp14TableReader.COOL_TIME]?.value)
    }
}
