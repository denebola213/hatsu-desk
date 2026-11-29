package net.st.hatsudesk.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import net.st.hatsudesk.core.parse.RankingOcr
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 画面B（プロデュース履歴の詳細）の読み取りを、実画像で確かめる（層3e）。
 *
 * 期待値は実画面を目で読んだ値（`学マス_ランキング詳細画面.png`、1080×2340）。
 * 画像が置かれていなければスキップする（ゲーム画像はリポジトリに置かない）。
 */
@RunWith(AndroidJUnit4::class)
class ScreenBTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val filesDir: File get() = context.filesDir

    /** 期待値: 実画面のパラメータと体力。 */
    private val expectedVo = 1810
    private val expectedDa = 2883
    private val expectedVi = 1740
    private val expectedHp = 38

    private fun screenCapture(name: String): File {
        val file = File(filesDir, "captures/$name")
        assumeTrue("$name が置かれていない", file.isFile)
        return file
    }

    @Test
    fun readsParamsAndHpFromTheRealScreen() {
        val image = screenCapture("ranking-detail.png")
        val read = readScreenB(context.assets, filesDir, image)
        writeReport(read)

        assertEquals("Vo", expectedVo, read.vo)
        assertEquals("Da", expectedDa, read.da)
        assertEquals("Vi", expectedVi, read.vi)
        assertEquals("体力", expectedHp, read.hp)
    }

    /**
     * 帯の既定値が実画面（1080×2340）に当たること。
     *
     * 読み取りが通るだけでは「たまたま別の場所を読んで合った」を排除できないので、
     * 帯の画素矩形そのものを検査する。比率なので他の解像度でも同じ画素に落ちる。
     */
    @Test
    fun defaultBandsLandOnTheMeasuredPixels() {
        val image = screenCapture("ranking-detail.png")
        val template = defaultScreenTemplate()
        val bounds = BitmapFactory.decodeFile(image.absolutePath)
            ?: throw IllegalStateException("画像を読めない")
        try {
            assertEquals("画面", "B", template.screen)
            val rects = template.params.map { toPixelRect(it, bounds.width, bounds.height) }
            // 実測: Vo は x 300..500, y 766..812（数字は 347..438, 772..806）
            // Da は x 541..670（左の「SS+」の「+」が 520..539 に入り
            // 「5」と誤読されたため右へずらした。層3e で実測。
            // 520 の帯では `52883` と読める（origin/main の APK でも再現）。
            // PR 本文「§#40 の実測値を修正する」に分離して申告）
            assertEquals(300, rects[0]!!.x)
            assertEquals(766, rects[0]!!.y)
            assertEquals(200, rects[0]!!.width)
            assertEquals(46, rects[0]!!.height)
            assertEquals(541, rects[1]!!.x)
            assertEquals(129, rects[1]!!.width)
            assertEquals(740, rects[2]!!.x)
            // 体力は行が少し下（数字の上端 795）
            assertEquals(940, toPixelRect(template.hp!!, bounds.width, bounds.height)!!.x)
        } finally {
            bounds.recycle()
        }
    }

    /** 未取得の検出: 読めた数が分かること（読めない帯は null のまま）。 */
    @Test
    fun countsWhatWasRead() {
        val image = screenCapture("ranking-detail.png")
        val read = readScreenB(context.assets, filesDir, image)
        assertEquals("Vo/Da/Vi/体力の4つ", 4, read.readCount)
    }

    /**
     * 画面A（ランキング）の既存の読み取りが壊れていないこと（M2-1 の受入条件）。
     *
     * 画面A の受入条件は「**行帯を自動検出して6行読める**」こと。なので検出を要求し、
     * 6行を主張する。期待値を「壊れていること」に書き換えて緑にしない。
     *
     * fixture は `ranking-detail2.png`（1080×2340 の画面A・実6行。
     * fixtures にある実画像）。`ranking.png` は M2-1 の前提（評価点列が検出帯
     * x 515..844 に収まる画面）を満たさない別画面のため使わない（Issue #44）。
     * 切り分け済み（2026-11-29）: `origin/main`（3985138）の APK を `ranking.png`
     * で層3eにかけても同じく `autoDetected=false` で行数 0。`TesseractOcr`／
     * `RowBandFinder`／`RankingOcr` はこの PR の差分で触っていない。
     * **差分が原因ではない。**
     *
     * 期待値は実画面を目で読んだ値（1位から 26547, 26216, 26201, 26197, 25950, 25892）。
     * もし `ranking-detail2.png` でも自動検出が効かなければ、それは M2-1 の実バグ。
     * その場合は期待値を緩めず、テストを赤のまま残して PR 本文に「M2-1 の回帰。
     * 原因は未特定」と明記し、判断をリーダーに上げる。
     */
    @Test
    fun rankingScreenStillReadsSixRows() {
        val image = screenCapture("ranking-detail2.png")
        val hint = loadOrCreate(filesDir).template
        val result = TesseractOcr.read(context.assets, filesDir, image, hint)
        val rows = RankingOcr.parseRows(result.template.firstRank, result.texts)
        writeRankingReport(result, rows)
        assertEquals("行帯の自動検出が効くこと", true, result.autoDetected)
        assertEquals("行数", 6, rows.size)
        // 実画面の6行（1位から。画像を目で読んだ実測）
        assertEquals(listOf(26547, 26216, 26201, 26197, 25950, 25892), rows.map { it.evalPoint })
    }

    private fun writeRankingReport(read: TesseractOcr.OcrRead, rows: List<net.st.hatsudesk.core.parse.RankingRow>) {
        val file = File(filesDir, "rankingA-report.txt")
        FileOutputStream(file).use { out ->
            out.write(
                (
                    "autoDetected=${read.autoDetected}\n" +
                        "firstRank=${read.template.firstRank}\n" +
                        "rowCount=${rows.size}\n" +
                        "evalPoints=${rows.map { it.evalPoint }}\n" +
                        "texts=${read.texts}\n"
                    ).toByteArray(),
            )
        }
    }

    private fun writeReport(read: ScreenRead) {
        val file = File(filesDir, "screenb-report.txt")
        FileOutputStream(file).use { out ->
            out.write(
                (
                    "vo=${read.vo}\nda=${read.da}\nvi=${read.vi}\nhp=${read.hp}\n" +
                        "total=${read.total}\nreadCount=${read.readCount}\n"
                    ).toByteArray(),
            )
        }
    }
}
