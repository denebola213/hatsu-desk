package net.st.hatsudesk.core.parse

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 行帯の自動検出（設計 §6.1「実行時に検出」）の検査。
 *
 * 実測値は 1080×2410 の実キャプチャで測ったもの: 評価点のグリフ上端 1161、
 * グリフ高さ 45、左右端 560 / 802、行間はおおむね 216（実測テンプレートは
 * 1153 から 216 間隔で高さ 62）。
 */
class RowBandFinderTest {

    private val measured = BandHint(rowHeight = 62, pitch = 216, rowCount = 6)

    private val values = listOf(26_547, 26_342, 26_216, 26_201, 26_197, 25_950)

    /** 実測のグリフ上端（1行目だけ間隔が 222 と測られている）。 */
    private val measuredTops = listOf(1161, 1383, 1599, 1815, 2030, 2246)

    private fun word(top: Int, text: String, left: Int = 560, right: Int = 802, height: Int = 45) =
        WordBox(text = text, left = left, top = top, right = right, bottom = top + height)

    private fun line(top: Int, value: Int) = word(top, "${value}pt")

    private fun measuredRows(): List<WordBox> =
        measuredTops.mapIndexed { index, top -> line(top, values[index]) }

    /** 帯がその行の文字を包んでいること（切り出しで文字が欠けない）。 */
    private fun assertContains(band: BandRect, glyph: WordBox, label: String) {
        assertTrue(band.y <= glyph.top, "$label: 帯の上が文字より下 (band.y=${band.y} glyph.top=${glyph.top})")
        assertTrue(
            band.y + band.height >= glyph.bottom,
            "$label: 帯の下が文字より上 (band.y+height=${band.y + band.height} glyph.bottom=${glyph.bottom})",
        )
        assertTrue(band.x <= glyph.left, "$label: 帯の左が文字より右 (band.x=${band.x} glyph.left=${glyph.left})")
        assertTrue(
            band.x + band.width >= glyph.right,
            "$label: 帯の右が文字より左 (band.x+width=${band.x + band.width} glyph.right=${glyph.right})",
        )
    }

    @Test
    fun detectsSixRowsFromMeasuredLayout() {
        val found = assertNotNull(RowBandFinder.find(measuredRows(), 1080, 2410, measured))

        assertEquals(6, found.rows.size)
        assertEquals(6, found.matchedRows)
        assertTrue(abs(found.pitch - 216) <= 1, "ピッチ ${found.pitch}")
        measuredRows().forEachIndexed { index, glyph ->
            assertContains(found.rows[index], glyph, "行${index + 1}")
        }
        // 実測テンプレート（x 548〜812、高さ 62）に数px で寄っていること
        assertTrue(abs(found.rows[0].x - 549) <= 3, "x=${found.rows[0].x}")
        assertTrue(abs(found.rows[0].width - 264) <= 3, "幅=${found.rows[0].width}")
        assertTrue(abs(found.rows[0].height - 59) <= 3, "高さ=${found.rows[0].height}")
    }

    /** 2語に割れた行（`26,547` と `pt`）を1行に戻すこと。 */
    @Test
    fun mergesWordsOnTheSameBaseline() {
        val words = measuredRows().filter { it.top != 1383 } + listOf(
            word(1383, "26,342", right = 760),
            word(1383, "pt", left = 770),
        )
        val found = assertNotNull(RowBandFinder.find(words, 1080, 2410, measured))
        assertEquals(6, found.matchedRows)
        assertContains(found.rows[1], word(1383, "26,342pt"), "行2")
    }

    /** 1行読めなくても、格子から帯を補間して6行を返すこと。 */
    @Test
    fun interpolatesAMissingRow() {
        val words = measuredRows().filter { it.top != 1599 }
        val found = assertNotNull(RowBandFinder.find(words, 1080, 2410, measured))
        assertEquals(6, found.rows.size)
        assertEquals(5, found.matchedRows)
        // 欠けた行は最上行と丸めたピッチから補間する（1161 + 2*217 = 1595 が上端）
        assertEquals(1587, found.rows[2].y, "補間した行の y")
    }

    /** 評価点として読めない行（見出し・接尾辞の無い数字）は候補にしない。 */
    @Test
    fun ignoresLinesThatAreNotEvalPoints() {
        val words = measuredRows() + listOf(
            word(1000, "RANK"),
            word(2100, "26197"),
        )
        val found = assertNotNull(RowBandFinder.find(words, 1080, 2410, measured))
        assertEquals(6, found.matchedRows)
        assertContains(found.rows[0], word(1161, "26547pt"), "行1")
    }

    /** 読めた行が2行以下では直線を引けない。検出しない（手動値に戻す）。 */
    @Test
    fun rejectsFewerThanThreeRows() {
        val words = listOf(line(1161, values[0]), line(1377, values[1]))
        assertNull(RowBandFinder.find(words, 1080, 2410, measured))
    }

    /** 評価点が昇順（＝格子が1行ずれている）なら検出しない。 */
    @Test
    fun rejectsOutOfOrderValues() {
        val words = values.reversed().mapIndexed { index, value -> line(1161 + 216 * index, value) }
        assertNull(RowBandFinder.find(words, 1080, 2410, measured))
    }

    /** 幅が 4/3 倍の端末（1440×3213）でも、比率で同じ帯になること。 */
    @Test
    fun detectsOnAWiderImage() {
        val scale = 1440.0 / 1080.0
        val width = 1440
        val height = (2410 * scale).toInt()
        val glyphHeight = (45 * scale).toInt()
        val pitch = (216 * scale).toInt()
        val words = measuredTops.mapIndexed { index, top ->
            val scaled = (top * scale).toInt()
            word(
                scaled,
                "${values[index]}pt",
                left = (560 * scale).toInt(),
                right = (802 * scale).toInt(),
                height = glyphHeight,
            )
        }
        val hint = BandHint(rowHeight = (62 * scale).toInt(), pitch = pitch, rowCount = 6)
        val found = assertNotNull(RowBandFinder.find(words, width, height, hint))
        assertEquals(6, found.rows.size)
        assertEquals(549.0 / 1080.0, found.rows[0].x.toDouble() / width, 0.006)
        assertEquals(1153.0 / 2410.0, found.rows[0].y.toDouble() / height, 0.006)
    }

    /** 1行おきにしか読めなくても、実際のピッチを復元して6行を返すこと。 */
    @Test
    fun recoversPitchFromEveryOtherRow() {
        val words = (0 until 3).map { line(1161 + 432 * it, values[it * 2]) }
        val found = assertNotNull(RowBandFinder.find(words, 1080, 2410, measured))
        assertEquals(6, found.rows.size)
        assertTrue(abs(found.pitch - 216) <= 1, "ピッチ ${found.pitch}")
    }

    /** 画像サイズが無い・ヒントが壊れている場合は検出しない。 */
    @Test
    fun rejectsBrokenInputs() {
        assertNull(RowBandFinder.find(measuredRows(), 0, 2410, measured))
        assertNull(RowBandFinder.find(emptyList(), 1080, 2410, measured))
        assertNull(RowBandFinder.find(measuredRows(), 1080, 2410, measured.copy(pitch = 0)))
        assertNull(RowBandFinder.find(measuredRows(), 1080, 2410, measured.copy(rowCount = 0)))
    }

    /**
     * 層2（`scripts/verify-image-ocr.py`）の移植と同じ入力・同じ出力であること。
     * 同じ JSON を Python 側も読み、帯が1px でもずれたら層2の自己検査が落ちる。
     */
    @Test
    fun matchesTheSharedParityFixture() {
        val text = checkNotNull(javaClass.classLoader?.getResourceAsStream("rowband-parity.json"))
            .bufferedReader().use { it.readText() }
        val root = Json.parseToJsonElement(text).jsonObject
        val hintNode = root.getValue("hint").jsonObject
        val words = root.getValue("words").jsonArray.map { element ->
            val w = element.jsonObject
            WordBox(
                text = w.getValue("text").jsonPrimitive.content,
                left = w.getValue("left").jsonPrimitive.int,
                top = w.getValue("top").jsonPrimitive.int,
                right = w.getValue("right").jsonPrimitive.int,
                bottom = w.getValue("bottom").jsonPrimitive.int,
            )
        }
        val expected = root.getValue("expected").jsonArray.map { element ->
            val r = element.jsonObject
            BandRect(
                x = r.getValue("x").jsonPrimitive.int,
                y = r.getValue("y").jsonPrimitive.int,
                width = r.getValue("width").jsonPrimitive.int,
                height = r.getValue("height").jsonPrimitive.int,
            )
        }
        val found = assertNotNull(
            RowBandFinder.find(
                words = words,
                imageWidth = root.getValue("imageWidth").jsonPrimitive.int,
                imageHeight = root.getValue("imageHeight").jsonPrimitive.int,
                hint = BandHint(
                    rowHeight = hintNode.getValue("rowHeight").jsonPrimitive.int,
                    pitch = hintNode.getValue("pitch").jsonPrimitive.int,
                    rowCount = hintNode.getValue("rowCount").jsonPrimitive.int,
                ),
            ),
        )
        assertEquals(expected, found.rows)
    }
}
