package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/** HYUNDAI mono 설정 cells cut from the tablet photos (as TemperatureOcr does), at 120 px high: "000" and a 195. */
class MonoZerosGlyphTest {
    private fun cell(name: String): Triple<Int, Int, IntArray> {
        val src = checkNotNull(javaClass.classLoader!!.getResourceAsStream("zeros/$name")).use { ImageIO.read(it) }
        val w = (src.width * 120f / src.height).toInt()
        val scaled = BufferedImage(w, 120, BufferedImage.TYPE_INT_RGB)
        scaled.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(src, 0, 0, w, 120, null); dispose()
        }
        val gray = IntArray(w * 120) { i -> scaled.getRGB(i % w, i / w).let { p ->
            (((p shr 16) and 255) * 299 + ((p shr 8) and 255) * 587 + (p and 255) * 114) / 1000 } }
        return Triple(w, 120, gray)
    }

    private fun zeros(name: String, dark: Boolean = false): Boolean {
        val (w, h, gray) = cell(name)
        val why = StringBuilder()
        return SingleZeroGlyph.isZeros(w, h, gray, dark) { why.append(it).append("; ") }.also { println("$name dark=$dark $it $why") }
    }

    @Test
    fun slashedZerosOfUnusedHeaters() {
        for (name in listOf("mono_1210_000.png", "mono_1210_h4_000.png", "mono_1211_000.png", "pb_102301_000.png", "pb_102344_000.png", "dev_20261130_102301.png", "dev_20261130_102344.png"))
            { assertEquals(name, true, zeros(name)); assertEquals("$name (average over 128)", true, zeros(name, dark = true)) }
    }

    @Test
    fun aTemperatureIsNoZeros() {
        for (name in listOf("pb_102301_195.png", "pb_102344_195.png")) { assertEquals(name, false, zeros(name)); assertEquals(name, false, zeros(name, dark = true)) }
    }
}
