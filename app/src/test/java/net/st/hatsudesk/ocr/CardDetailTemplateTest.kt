package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * サポートカード詳細の帯の計算（JVM のみ。Bitmap を要さない部分）。
 *
 * 実画面 1080×2340 で測った画素が、比率を経由しても同じ画素に戻ることを確かめる。
 * 期待値にゲームの固有名詞は書かない（座標だけ）。
 */
class CardDetailTemplateTest {

    private fun assertRectNear(expected: PixelRect, actual: PixelRect?, tolerance: Int = 2) {
        val rect = actual ?: throw AssertionError("帯が画像の外: 期待=$expected")
        fun near(name: String, want: Int, got: Int) {
            assertTrue("$name がずれた: 期待=$want 実測=$got", abs(want - got) <= tolerance)
        }
        near("x", expected.x, rect.x)
        near("y", expected.y, rect.y)
        near("width", expected.width, rect.width)
        near("height", expected.height, rect.height)
    }

    @Test
    fun defaultsMatchTheMeasuredPixelsOnTheRealScreen() {
        val template = defaultCardDetailTemplate()
        assertEquals("D", template.screen)
        assertEquals(1080, template.referenceWidth)
        assertEquals(2340, template.referenceHeight)

        // 層2 の CLI 実測（1080×2340 の画素）。
        assertRectNear(PixelRect(20, 710, 1040, 55), toPixelRect(template.support, 1080, 2340))
        assertEquals(2, template.effects.size)
        assertRectNear(PixelRect(440, 910, 620, 55), toPixelRect(template.effects[0], 1080, 2340))
        assertRectNear(PixelRect(440, 1075, 620, 50), toPixelRect(template.effects[1], 1080, 2340))
        assertRectNear(PixelRect(40, 1110, 430, 55), toPixelRect(template.eventName!!, 1080, 2340))

        // アビリティ6セル（行優先: 1行目左・右、2行目左・右、3行目左・右）。
        assertEquals(6, template.abilities.size)
        val expected = listOf(
            PixelRect(20, 1310, 520, 90),
            PixelRect(545, 1310, 510, 90),
            PixelRect(20, 1450, 520, 130),
            PixelRect(545, 1450, 510, 130),
            PixelRect(20, 1620, 520, 130),
            PixelRect(545, 1620, 510, 130),
        )
        template.abilities.forEachIndexed { index, band ->
            assertRectNear(expected[index], toPixelRect(band, 1080, 2340))
        }
    }

    /** 比率なので、同じ縦横比の別解像度でも同じ相対位置に落ちる。 */
    @Test
    fun bandsScaleWithTheImage() {
        val template = defaultCardDetailTemplate()
        val half = toPixelRect(template.support, 540, 1170)!!
        // サポート帯は 20,710,1040,55（1080×2340）。半分の解像度では
        // 10, 355, 520, 27〜28 になる（27.5 の丸めは浮動小数点の誤差で割れる）。
        assertRectNear(PixelRect(10, 355, 520, 28), half, tolerance = 1)
    }

    /** 画面A・B と基準画面を取り違えない（D は B と同じ 1080×2340）。 */
    @Test
    fun detailSharesTheReferenceSizeOfScreenB() {
        val template = defaultCardDetailTemplate()
        assertEquals(defaultScreenTemplate().referenceWidth, template.referenceWidth)
        assertEquals(defaultScreenTemplate().referenceHeight, template.referenceHeight)
        assertEquals("B", defaultScreenTemplate().screen)
        assertEquals("D", template.screen)
    }

    /** 空の読み取りは不明のまま（null・空で埋めない）。 */
    @Test
    fun emptyReadStaysUnknown() {
        val read = CardDetailRead()
        assertTrue(read.detail.lessonType == null)
        assertTrue(read.detail.probability == null)
        assertTrue(read.detail.eventName.isEmpty())
        assertTrue(read.detail.effects.isEmpty())
        assertTrue(read.detail.abilities.isEmpty())
    }
}
