package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 画面B の帯の計算（JVM のみ。Bitmap を要さない部分）。
 *
 * 実画面 1080×2340 で測った画素が、比率を経由しても同じ画素に戻ることを確かめる。
 */
class ScreenTemplateTest {

    private fun rectAt(template: ScreenTemplate, index: Int, w: Int, h: Int): PixelRect? =
        toPixelRect(template.params[index], w, h)

    @Test
    fun defaultsMatchTheMeasuredPixelsOnTheRealScreen() {
        val template = defaultScreenTemplate()
        assertEquals("B", template.screen)
        assertEquals(1080, template.referenceWidth)
        assertEquals(2340, template.referenceHeight)

        // 実測: Vo は x 300..500 / y 766..812
        val vo = rectAt(template, 0, 1080, 2340)!!
        assertEquals(300, vo.x)
        assertEquals(766, vo.y)
        assertEquals(200, vo.width)
        assertEquals(46, vo.height)

        // Da は 541。520 だと左に「SS+」の「+」が入り、52883 と読める（実測）
        assertEquals(541, rectAt(template, 1, 1080, 2340)!!.x)
        assertEquals(740, rectAt(template, 2, 1080, 2340)!!.x)

        val hp = toPixelRect(template.hp!!, 1080, 2340)!!
        assertEquals(940, hp.x)
        assertEquals(795, hp.y)
    }

    /** 比率なので、同じ縦横比の別解像度でも同じ相対位置に落ちる。 */
    @Test
    fun bandsScaleWithTheImage() {
        val template = defaultScreenTemplate()
        val half = rectAt(template, 0, 540, 1170)!!
        assertEquals(150, half.x)
        assertEquals(383, half.y)
        assertEquals(100, half.width)
        assertEquals(23, half.height)
    }

    /** 画像の外を指す帯でも落ちず、画像の中に収まる。 */
    @Test
    fun outOfBoundsBandsAreClampedInside() {
        val template = defaultScreenTemplate().copy(
            params = listOf(RowBand(x = 0.95, y = 0.98, width = 0.2, height = 0.2)),
        )
        val rect = toPixelRect(template.params[0], 1080, 2340)!!
        // x = 0.95 * 1080 = 1026（画像の中）。右端は画像の端で止まる
        assertEquals(1026, rect.x)
        assertEquals(1080, rect.x + rect.width)
        assertEquals(2340, rect.y + rect.height)
        // 幅は画像の端までしか取れない（0.2 * 1080 = 216 ではない）
        assertEquals(54, rect.width)
    }

    /** 読めなかった値を 0 で埋めない（未取得と「0」を取り違えない）。 */
    @Test
    fun unreadValuesStayNull() {
        val read = ScreenRead(vo = 1810, da = null, vi = 1740, hp = null)
        assertNull(read.da)
        assertNull(read.hp)
        assertEquals("読めた数は Vo/Vi の2つ", 2, read.readCount)
        assertEquals(0, ScreenRead().readCount)
    }

    /** 画面A と画面B で基準画面が違うこと（縦横比の取り違えを防ぐ）。 */
    @Test
    fun screenBDoesNotShareTheReferenceHeightOfScreenA() {
        assertEquals(2410, REFERENCE_HEIGHT.toInt())
        assertEquals(2340, defaultScreenTemplate().referenceHeight)
    }
}
