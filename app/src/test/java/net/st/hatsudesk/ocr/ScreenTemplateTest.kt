package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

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

        // 実測: Vo の数字は x 341..420 / y 776..807。箱は数字の外側（端の濃い画素 0%）
        val vo = rectAt(template, 0, 1080, 2340)!!
        assertEquals(332, vo.x)
        assertEquals(772, vo.y)
        assertEquals(129, vo.width)
        assertEquals(40, vo.height)

        // Da の数字は x 546..627。左の「SS+」の「+」（x 520..539）を抱えないこと。
        // #40 の 520..720 は抱えて Tesseract が 52883 と読んだ（#45 で修正、今回は端を実測）。
        val da = rectAt(template, 1, 1080, 2340)!!
        assertEquals(541, da.x)
        assertEquals(119, da.width)
        assertEquals(751, rectAt(template, 2, 1080, 2340)!!.x)

        val hp = toPixelRect(template.hp!!, 1080, 2340)!!
        assertEquals(940, hp.x)
        assertEquals(795, hp.y)
    }

    /** 比率なので、同じ縦横比の別解像度でも同じ相対位置に落ちる。 */
    @Test
    fun bandsScaleWithTheImage() {
        val template = defaultScreenTemplate()
        val half = rectAt(template, 0, 540, 1170)!!
        // Vo の箱は 332,772,129,40（1080×2340）。半分の解像度では四捨五入で
        // 166, 386, 65, 20 になる。
        assertEquals(166, half.x)
        assertEquals(386, half.y)
        assertEquals(65, half.width)
        assertEquals(20, half.height)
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

    // ---- Issue #41: 編成10枠（層1） ----

    /** ±2px の往復を確かめる補助。比率→画素→比較。 */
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

    /** 編成10枠が Issue #41 の実測画素と一致する（1080×2340、±2px）。 */
    @Test
    fun deckFramesMatchTheMeasuredPixels() {
        val template = defaultScreenTemplate()
        assertEquals("支援6枠", 6, template.supports.size)
        assertEquals("記憶4枠", 4, template.memories.size)
        assertEquals(1080, template.referenceWidth)
        assertEquals(2340, template.referenceHeight)

        val expectedSupports = listOf(
            PixelRect(88, 1050, 288, 162), // S1
            PixelRect(392, 1050, 288, 162), // S2
            PixelRect(88, 1232, 288, 162), // S3
            PixelRect(392, 1232, 288, 162), // S4
            PixelRect(88, 1414, 288, 162), // S5
            PixelRect(392, 1414, 288, 162), // S6
        )
        template.supports.forEachIndexed { index, band ->
            assertRectNear(expectedSupports[index], toPixelRect(band, 1080, 2340))
        }
        val expectedMemories = listOf(
            PixelRect(763, 1049, 227, 128), // M1
            PixelRect(763, 1182, 227, 128), // M2
            PixelRect(763, 1314, 227, 128), // M3
            PixelRect(763, 1446, 227, 128), // M4
        )
        template.memories.forEachIndexed { index, band ->
            assertRectNear(expectedMemories[index], toPixelRect(band, 1080, 2340))
        }
    }

    /** 枠番号が S1..S6 / M1..M4 の順に付く。 */
    @Test
    fun deckSlotsAreNumbered() {
        val slots = deckSlots(defaultScreenTemplate(), 1080, 2340)
        assertEquals(
            listOf("S1", "S2", "S3", "S4", "S5", "S6", "M1", "M2", "M3", "M4"),
            slots.map { it.id },
        )
        assertTrue(slots.take(6).all { it.kind == DeckKind.SUPPORT })
        assertTrue(slots.drop(6).all { it.kind == DeckKind.MEMORY })
    }

    /** 照合 ROI がカード矩形の中に収まる（はみ出さない）。 */
    @Test
    fun deckRoisStayInsideTheirCards() {
        for (slot in deckSlots(defaultScreenTemplate(), 1080, 2340)) {
            val roi = (if (slot.kind == DeckKind.SUPPORT) supportRoiFor(slot.rect) else memoryRoiFor(slot.rect))
                ?: throw AssertionError("${slot.id} の ROI が切れない")
            assertTrue("${slot.id} の ROI が左にはみ出す", roi.x >= slot.rect.x)
            assertTrue("${slot.id} の ROI が上にはみ出す", roi.y >= slot.rect.y)
            assertTrue("${slot.id} の ROI が右にはみ出す", roi.x + roi.width <= slot.rect.x + slot.rect.width)
            assertTrue("${slot.id} の ROI が下にはみ出す", roi.y + roi.height <= slot.rect.y + slot.rect.height)
            assertTrue("${slot.id} の ROI が潰れている", roi.width >= 8 && roi.height >= 8)
        }
    }

    /** 比率なので、同じ縦横比の別解像度でも同じ相対位置に落ちる（編成枠）。 */
    @Test
    fun deckFramesScaleWithTheImage() {
        val slots = deckSlots(defaultScreenTemplate(), 540, 1170)
        assertEquals(10, slots.size)
        val s1 = slots[0]
        assertEquals("S1", s1.id)
        assertRectNear(PixelRect(44, 525, 144, 81), s1.rect)
        assertRectNear(PixelRect(381, 723, 113, 64), slots[9].rect) // M4
    }

    private fun intersects(a: PixelRect, b: PixelRect): Boolean =
        a.x < b.x + b.width && b.x < a.x + a.width &&
            a.y < b.y + b.height && b.y < a.y + a.height

    /**
     * ROI が既知のオーバーレイ（底辺の虹帯・右下のタイプ円）を避けている。
     *
     * 虹帯は y 0.90 以降、タイプ円は中心 (0.915, 0.765)・径 0.15W。
     * ROI（y 0.02..0.60）はどちらにも届かない。
     */
    @Test
    fun supportRoiAvoidsTheBottomBandAndTypeCircle() {
        val card = PixelRect(392, 1414, 288, 162) // S6 の実測矩形
        val roi = supportRoiFor(card)!!
        // 虹帯（下部35%＝y 0.65 以降）
        val rainbow = PixelRect(
            x = card.x,
            y = card.y + (0.65 * card.height).toInt(),
            width = card.width,
            height = card.height - (0.65 * card.height).toInt(),
        )
        assertTrue("ROI が虹帯に触れる", !intersects(roi, rainbow))
        // タイプ円（中心 0.915,0.765、半径 0.075W）
        val radius = (0.075 * card.width).toInt()
        val circle = PixelRect(
            x = card.x + (0.915 * card.width).toInt() - radius,
            y = card.y + (0.765 * card.height).toInt() - radius,
            width = radius * 2,
            height = radius * 2,
        )
        assertTrue("ROI がタイプ円に触れる", !intersects(roi, circle))
    }

    /**
     * サポート ROI は Lv 帯と**重なる**（実測の記録）。
     *
     * 設計案は「Lv は ROI の外」だったが、実測では `Lv 60`＋特訓花4 が y 0.52..0.91 に
     * あり、ROI の下端 y 0.60 と 0.08 ぶん重なる。実測では照合が壊れていない
     * （同一カード 1〜3bit、別カード 13bit 以上）ので重なりを認める。
     * このテストは重なりを固定し、黙って「避けた」ことにするのを防ぐ。
     * 重なりが意図せず広がったらここで落ちる。
     */
    @Test
    fun supportRoiOverlapsTheLevelBandByTheMeasuredAmount() {
        val card = PixelRect(88, 1050, 288, 162) // S1 の実測矩形
        val roi = supportRoiFor(card)!!
        val level = roiRectFor(card, SUPPORT_LEVEL_BAND)!!
        assertTrue("重なりが無い（定数が変わった？）", intersects(roi, level))

        // ROI 下端（カード内 y 0.60）を Lv 帯の上端（0.52）が越える量 = カード高の 8%
        val overlapPx = (roi.y + roi.height) - level.y
        val expected = (0.08 * card.height).toInt()
        assertTrue("重なりが想定 $expected px から外れた: $overlapPx", kotlin.math.abs(overlapPx - expected) <= 2)
        // Lv 帯のうち ROI に入るのは上端のごく一部で、帯の下半分は入らない
        assertTrue("Lv 帯を食いすぎている", roi.y + roi.height < level.y + level.height / 2)
    }

    /**
     * S6 のレンタル札は ROI の外に**収まっていない**（実測の記録）。
     *
     * 設計案は「札は ROI の外」と書いたが、実測では札（カード内 x 0.42..1.0、
     * y 0.0..0.28）と ROI（x 0.10..0.90、y 0.02..0.60）が重なる。
     * 実画像でも S6 の ROI の約3割が札の鮮ピンクだった（層3e）。
     * 札の有無は [DeckRecognizer.rentalFraction] で枠の属性として残す。
     * このテストは重なりを固定し、黙って「避けた」ことにするのを防ぐ。
     */
    @Test
    fun rentalTagOverlapsTheSupportRoiOnS6() {
        val card = PixelRect(392, 1414, 288, 162) // S6 の実測矩形
        val roi = supportRoiFor(card)!!
        val tag = rentalBandFor(card)!!
        assertTrue("前提が崩れた: 札の帯と ROI が重ならない", intersects(roi, tag))
    }

    /** メモリー ROI（スキル3連）がカードの下部に収まり、中央の箔と重ならない。 */
    @Test
    fun memoryRoiStaysInTheSkillStrip() {
        val card = PixelRect(763, 1049, 227, 128) // M1 の実測矩形
        val roi = memoryRoiFor(card)!!
        // ROI は y 0.80..0.97。中央（y 0.5 未満）には届かない
        assertTrue("ROI がカード中央に届く", roi.y >= card.y + (0.5 * card.height).toInt())
        // 左上のレアリティ紋（x 0.06..0.38、y 0.07..0.36）とも重ならない
        val emblem = PixelRect(
            x = card.x + (0.06 * card.width).toInt(),
            y = card.y + (0.07 * card.height).toInt(),
            width = (0.32 * card.width).toInt(),
            height = (0.29 * card.height).toInt(),
        )
        assertTrue("ROI がレアリティ紋に触れる", !intersects(roi, emblem))
    }
}
