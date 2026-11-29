package net.st.hatsudesk.core.match

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * pHash と照合の単体テスト。画像は JPEG を持たず、画素をその場で作る。
 *
 * 「形」と「色」を別々に試せるよう、[blocks] で四角の配置、
 * [ring] で外枠だけ、[sprite] で簡単な模様を作る。
 */
class PerceptualHashTest {

    private companion object {
        const val SIZE = 64
    }

    /** [blocks] の矩形（x0,y0,x1,y1）を白、他を黒で塗った画像。 */
    private fun blocks(vararg rect: IntArray, w: Int = SIZE, h: Int = SIZE): IntArray {
        val pixels = IntArray(w * h) { 0xFF000000.toInt() }
        for (r in rect) {
            for (y in r[1] until r[3]) {
                for (x in r[0] until r[2]) {
                    pixels[y * w + x] = 0xFFFFFFFF.toInt()
                }
            }
        }
        return pixels
    }

    /** 外枠だけ白い四角（中央は黒）。 */
    private fun ring(): IntArray = blocks(
        intArrayOf(8, 8, 56, 14),
        intArrayOf(8, 50, 56, 56),
        intArrayOf(8, 14, 14, 50),
        intArrayOf(50, 14, 56, 50),
    )

    private fun hashOf(pixels: IntArray, w: Int = SIZE, h: Int = SIZE): Long =
        PerceptualHash.hashImage(PerceptualHash.toLuma(pixels), w, h)

    /** 中心に 1つだけ四角がある画像。 */
    private fun centerBlock(): IntArray = blocks(intArrayOf(20, 20, 44, 44))

    /** 左上に1つだけ四角がある画像。 */
    private fun cornerBlock(): IntArray = blocks(intArrayOf(4, 4, 20, 20))

    @Test
    fun identicalImagesHaveZeroDistance() {
        val a = hashOf(centerBlock())
        val b = hashOf(centerBlock())
        assertEquals(0, PerceptualHash.hamming(a, b))
        assertTrue(PerceptualHash.sameImage(a, b))
    }

    @Test
    fun differentShapesAreDifferent() {
        val a = hashOf(centerBlock())
        val b = hashOf(cornerBlock())
        val distance = PerceptualHash.hamming(a, b)
        assertTrue(distance > PerceptualHash.SAME, "距離 $distance は近すぎる")
    }

    @Test
    fun brightnessShiftKeepsTheHash() {
        // 平均を引いてから DCT するので、コントラストが保たれていれば同じハッシュになる。
        // 明るくしつつ黒を少し持ち上げる（実画像の黒が 0 でない場合に近い）
        val base = blocks(intArrayOf(20, 20, 44, 44))
        val brighter = IntArray(base.size) { i ->
            val lum = (base[i] and 0xFF)
            val lifted = (lum * 0.9 + 20).toInt().coerceIn(0, 255)
            (0xFF shl 24) or (lifted shl 16) or (lifted shl 8) or lifted
        }
        val distance = PerceptualHash.hamming(hashOf(base), hashOf(brighter))
        assertEquals(0, distance, "明るさを変えただけで崩れてはいけない（距離 $distance）")
    }

    @Test
    fun halfBrightnessDoesNotBreakIt() {
        // 平均を引くので、単純な明るさの変化は消える（境界の丸めで1bit は許す）
        val base = blocks(intArrayOf(20, 20, 44, 44))
        val dim = IntArray(base.size) { i ->
            val lum = (base[i] and 0xFF) / 2
            (0xFF shl 24) or (lum shl 16) or (lum shl 8) or lum
        }
        val distance = PerceptualHash.hamming(hashOf(base), hashOf(dim))
        assertTrue(distance <= 1, "明るさを半分にしただけで崩れた（距離 $distance）")
    }

    @Test
    fun scalingDoesNotBreakTheHash() {
        // 同じ絵を別の大きさで作る（128 と 64）。boxResample が吸収する
        val small = centerBlock()
        val large = blocks(intArrayOf(40, 40, 88, 88), w = 128, h = 128)
        val a = hashOf(small)
        val b = PerceptualHash.hashImage(PerceptualHash.toLuma(large), 128, 128)
        assertTrue(
            PerceptualHash.hamming(a, b) <= PerceptualHash.SAME,
            "縮尺で崩れた: ${PerceptualHash.hamming(a, b)}",
        )
    }

    @Test
    fun luminanceUsesBt601Weights() {
        val red = PerceptualHash.toLuma(intArrayOf(0xFFFF0000.toInt()))[0]
        val green = PerceptualHash.toLuma(intArrayOf(0xFF00FF00.toInt()))[0]
        val blue = PerceptualHash.toLuma(intArrayOf(0xFF0000FF.toInt()))[0]
        assertEquals(76, red)
        assertEquals(149, green)
        assertEquals(29, blue)
    }

    @Test
    fun boxResampleAveragesInsteadOfPickingIt() {
        // 左半分白・右半分黒の 8x8 を 2x2 に縮める → 左列 255、右列 0
        val pixels = IntArray(64) { i ->
            if ((i % 8) < 4) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        }
        val gray = PerceptualHash.toLuma(pixels)
        val small = PerceptualHash.boxResample(gray, 8, 8, 2)
        assertEquals(255.0, small[0])
        assertEquals(255.0, small[2])
        assertEquals(0.0, small[1])
        assertEquals(0.0, small[3])
    }

    @Test
    fun histogramSeparatesColorsThatShareAShape() {
        val shape = centerBlock()
        val red = IntArray(shape.size) { i ->
            if (shape[i] == 0xFF000000.toInt()) shape[i] else 0xFFFF0000.toInt()
        }
        val blue = IntArray(shape.size) { i ->
            if (shape[i] == 0xFF000000.toInt()) shape[i] else 0xFF0000FF.toInt()
        }
        val redHist = assertNotNull(ColorHistogram.of(red))
        val blueHist = assertNotNull(ColorHistogram.of(blue))
        // 形は同じでも、輝度が違えば pHash は少しだけ変わる（赤 76 / 青 29）。
        // 色ヒストグラムは「ほぼ色の違いだけ」を大きく見る、という対比
        assertTrue(PerceptualHash.hamming(hashOf(red), hashOf(blue)) <= 8)
        assertTrue(
            ColorHistogram.distance(redHist, blueHist) > 0.9,
            "色の距離が小さい: ${ColorHistogram.distance(redHist, blueHist)}",
        )
    }

    @Test
    fun blackImageHasNoHistogram() {
        assertNull(ColorHistogram.of(IntArray(64) { 0xFF000000.toInt() }))
    }

    @Test
    fun achromaticPixelsLandInTheZeroSaturationBin() {
        val gray = IntArray(64) { 0xFF808080.toInt() }
        val hist = assertNotNull(ColorHistogram.of(gray))
        // S=0 なので H によらず 0 番目の彩度区分に入る（合計 1 になる）
        var sum = 0.0
        for (bin in ColorHistogram.achromaticBins) sum += hist[bin]
        assertEquals(1.0, sum, 1e-9)
    }

    @Test
    fun findSortsByShapeThenColor() {
        val liked = hashOf(centerBlock())
        val other = hashOf(cornerBlock())
        val hist = assertNotNull(ColorHistogram.of(centerBlock()))
        val templates = listOf(
            ArtTemplate("other", other, hist),
            ArtTemplate("liked", liked, hist),
        )
        val matches = ArtMatcher.find(liked, hist, templates, maxHits = 0)
        assertEquals(listOf("liked", "other"), matches.map { it.templateId })
        assertEquals(0, matches[0].hamming)
    }

    @Test
    fun findDropsCandidatesBeyondTheTolerance() {
        val liked = hashOf(centerBlock())
        val other = hashOf(cornerBlock())
        val templates = listOf(ArtTemplate("other", other, null))
        val matches = ArtMatcher.find(liked, null, templates, maxHits = PerceptualHash.SAME)
        assertTrue(matches.isEmpty(), "遠い候補が残った: ${matches.map { it.hamming }}")
    }

    @Test
    fun acceptSingleRefusesWhenTwoCandidatesAreClose() {
        val near1 = ArtMatch("a", hamming = 1, colorDistance = 0.0)
        val near2 = ArtMatch("b", hamming = 2, colorDistance = 0.0)
        assertNull(ArtMatcher.acceptSingle(listOf(near1, near2)), "僅差の2件は決めてはいけない")
    }

    @Test
    fun acceptSingleTakesTheClearWinner() {
        val best = ArtMatch("a", hamming = 0, colorDistance = 0.0)
        val next = ArtMatch("b", hamming = 9, colorDistance = 0.0)
        assertEquals("a", ArtMatcher.acceptSingle(listOf(best, next)))
    }

    @Test
    fun acceptSingleRefusesAFarMatch() {
        assertNull(ArtMatcher.acceptSingle(listOf(ArtMatch("a", hamming = 12, colorDistance = 0.0))))
    }

    @Test
    fun ringAndBlockAreDifferentAtTheSameArea() {
        // 線の箱と塗りの箱。pHash は低周波しか見ないので、この程度の差は
        // 距離に出るが閾値（8）以内に収まることもある。ここでは「違う」ことだけ見る。
        val distance = PerceptualHash.hamming(hashOf(ring()), hashOf(centerBlock()))
        assertTrue(distance > 0, "形が違うのにハッシュが同一")
    }
}
