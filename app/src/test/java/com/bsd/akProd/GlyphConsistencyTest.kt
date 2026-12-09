package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** PBI-IMM-02 (HYUNDAI 5단 사출 및 보압): slashed 0s read as 2/3/6 are corrected, real digits next to 0 are kept. */
class GlyphConsistencyTest {
    private fun crop(b: FloatArray): Triple<Int, Int, IntArray> {
        val image = ImageIO.read(File("src/androidTest/assets/pbfive1130/pbi02_104143.jpg"))
        val w = image.width; val h = image.height
        val l = (b[0] * w).toInt(); val t = (b[1] * h).toInt(); val r = (b[2] * w).toInt(); val bt = (b[3] * h).toInt()
        val px = IntArray((r - l) * (bt - t)); image.getRGB(l, t, r - l, bt - t, px, 0, r - l)
        return Triple(r - l, bt - t, px)
    }
    private fun correct(b: FloatArray, text: String) = crop(b).let { (w, h, px) -> GlyphConsistency.correct(w, h, px, text) }

    private val ht2 = floatArrayOf(.362f, .5478f, .435f, .5700f)
    private val ht1 = floatArrayOf(.435f, .5497f, .507f, .5720f)

    @Test
    fun slashedZeroReadAsTwoBecomesZero() {
        // HT2 000.0, read 200.0 twice.
        assertEquals("000.0", correct(ht2, "200.0"))
    }

    @Test
    fun eightShapedLikeTheCellsZerosBecomesZero() {
        // HT1 020.0 read 820.0: its "8" measures like the cell's own 0s on slash and middle bar.
        assertEquals("020.0", correct(ht1, "820.0"))
    }

    @Test
    fun realEightBesideAFaintZeroStays() {
        // PBI 계량 S1 108.0 (photo stored sideways): its 8 resembled the faint 0 after the point but not the slashed 0
        // before it; an 8 must match every 0 of its cell, and each must show its slash.
        val src = ImageIO.read(File("src/androidTest/assets/pbmeter1130/20261130_102244.jpg"))
        val img = java.awt.image.BufferedImage(src.height, src.width, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (y in 0 until src.height) for (x in 0 until src.width) img.setRGB(src.height - 1 - y, x, src.getRGB(x, y))
        val b = floatArrayOf(.5290f, .4117f, .5807f, .4238f)
        val digitPx = (b[3] - b[1]) * img.height
        val l = (b[0] * img.width - digitPx * .5f).toInt(); val r = (b[2] * img.width + digitPx * .5f).toInt()
        val t = (b[1] * img.height - digitPx * .25f).toInt(); val bt = (b[3] * img.height + digitPx * .25f).toInt()
        val px = IntArray((r - l) * (bt - t)); img.getRGB(l, t, r - l, bt - t, px, 0, r - l)
        assertNull(GlyphConsistency.correct(r - l, bt - t, px, "108.0"))
    }

    @Test
    fun realEightsNextToZeroStay() {
        // PB 6호기 BP 08, S5 080.0, IP4 038: a real 8 has a clearly stronger middle bar than the 0 beside it.
        for ((photo, box, text) in listOf(
            Triple("pbmiracon1127/pb6_0522.jpg", floatArrayOf(.3693f, .4275f, .3893f, .4370f), "08"),
            Triple("pbmiracon1127/pb6_0522.jpg", floatArrayOf(.3180f, .4925f, .3713f, .5020f), "080.0"),
            Triple("pbinjection1127/pb6inj_9.jpg", floatArrayOf(.2673f, .3640f, .3120f, .3795f), "038"))) {
            val image = ImageIO.read(File("src/androidTest/assets/$photo"))
            val w = image.width; val h = image.height
            val padY = (box[3] - box[1]) * .25f; val padX = (box[3] - box[1]) * .3f
            val l = ((box[0] - padX) * w).toInt(); val r = ((box[2] + padX) * w).toInt()
            val t = ((box[1] - padY) * h).toInt(); val b = ((box[3] + padY) * h).toInt()
            val px = IntArray((r - l) * (b - t)); image.getRGB(l, t, r - l, b - t, px, 0, r - l)
            assertNull("$photo $text", GlyphConsistency.correct(r - l, b - t, px, text))
        }
    }

    @Test
    fun realDigitsNextToZeroStay() {
        assertNull(correct(ht1, "020.0"))
        assertNull(correct(floatArrayOf(.150f, .4423f, .215f, .4573f), "032"))
        assertNull(correct(floatArrayOf(.222f, .4423f, .287f, .4573f), "036"))
        // A real 8 resembles a slashed 0 on the grid; its middle bar (no slash) keeps it.
        assertNull(correct(floatArrayOf(.294f, .4423f, .359f, .4573f), "038"))
    }

    @Test
    fun cursorBoxOnlyWhereTheCursorIs() {
        // HP1 040 in the cursor box at the end of a wide cell crop; IP1/IV1 bold digits with the ▓ marker are not boxes.
        assertNotNull(crop(floatArrayOf(.435f, .5188f, .507f, .5381f)).let { (w, h, px) -> CursorCell.box(w, h, px) })
        assertNull(crop(floatArrayOf(.430f, .4400f, .510f, .4620f)).let { (w, h, px) -> CursorCell.box(w, h, px) })
        assertNull(crop(floatArrayOf(.430f, .4660f, .510f, .4890f)).let { (w, h, px) -> CursorCell.box(w, h, px) })
        assertNull(crop(ht1).let { (w, h, px) -> CursorCell.box(w, h, px) })
    }

    /** The app's crop for an OCR box (half a digit height each side, a quarter above and below). */
    private fun appCrop(b: FloatArray, text: String): String? {
        val image = ImageIO.read(File("src/androidTest/assets/pbfive1130/pbi02_104143.jpg"))
        val digitPx = (b[3] - b[1]) * image.height
        val l = (b[0] * image.width - digitPx * .5f).toInt(); val r = (b[2] * image.width + digitPx * .5f).toInt()
        val t = (b[1] * image.height - digitPx * .25f).toInt(); val bt = (b[3] * image.height + digitPx * .25f).toInt()
        val px = IntArray((r - l) * (bt - t)); image.getRGB(l, t, r - l, bt - t, px, 0, r - l)
        return GlyphConsistency.correct(r - l, bt - t, px, text)
    }

    @Test
    fun twoLikeTheCellsZerosIsZeroWithoutASlash() {
        // HT3 000.0 read 200.9 → 200.0 on a re-encoded copy: the "2" matches the cell's 0s at 0.89, slash only 0.40.
        assertEquals("000.0", appCrop(floatArrayOf(.3007f, .5517f, .3511f, .5622f), "200.0"))
        assertEquals("000.0", appCrop(floatArrayOf(.2290f, .5520f, .2803f, .5620f), "200.0")) // HT4, slash 0.34
    }

    @Test
    fun realTwosThreesAndSixesBesideZerosStay() {
        // Real digits next to 0s on the same screen resemble those 0s at 0.72 at most.
        assertNull(appCrop(floatArrayOf(.4453f, .5530f, .4967f, .5645f), "020.0")) // HT1
        assertNull(appCrop(floatArrayOf(.1967f, .4115f, .2490f, .4245f), "022.0")) // IF4
        assertNull(appCrop(floatArrayOf(.2693f, .4115f, .3207f, .4245f), "032.0")) // IF3
        assertNull(appCrop(floatArrayOf(.3417f, .4115f, .3930f, .4245f), "042.0")) // IF2
        assertNull(appCrop(floatArrayOf(.1660f, .4437f, .1980f, .4532f), "032")) // IP5
        assertNull(appCrop(floatArrayOf(.2389f, .4442f, .2693f, .4536f), "036")) // IP4
    }

    @Test
    fun smallRealTwoBesideItsZeroStays() {
        // CP 계량 BP5 20 on a 1500x2000 photo: the 2 resembles the cell's 0 at 0.85 (slash 0.45) but its upper-left wall is
        // open (0.40 lit); it was read 00 twice and filled 0.
        val image = ImageIO.read(File("src/androidTest/assets/metering1120/m1116_093140.jpg"))
        for (b in listOf(floatArrayOf(.3060f, .4665f, .3293f, .4790f), floatArrayOf(.3920f, .4675f, .4160f, .4800f),
                floatArrayOf(.5653f, .4700f, .5893f, .4820f), floatArrayOf(.6540f, .4710f, .6807f, .4830f))) {
            val digitPx = (b[3] - b[1]) * image.height
            val l = (b[0] * image.width - digitPx * .5f).toInt(); val r = (b[2] * image.width + digitPx * .5f).toInt()
            val t = (b[1] * image.height - digitPx * .25f).toInt(); val bt = (b[3] * image.height + digitPx * .25f).toInt()
            val px = IntArray((r - l) * (bt - t)); image.getRGB(l, t, r - l, bt - t, px, 0, r - l)
            assertNull(GlyphConsistency.correct(r - l, bt - t, px, "20"))
        }
    }
}
