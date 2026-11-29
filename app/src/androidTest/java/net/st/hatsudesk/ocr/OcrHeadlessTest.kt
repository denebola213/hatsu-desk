package net.st.hatsudesk.ocr

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import net.st.hatsudesk.core.aggregate.RunIngest
import net.st.hatsudesk.core.parse.RankingOcr
import net.st.hatsudesk.core.parse.RankingRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 実機で走る計測。**画面を出さず、タップもしない。**
 *
 * これが「端末のロックを解除しなくても進められる検証」の中核になる。
 * Tesseract の .so と学習データの展開、行帯の切り出し、文字候補の指定は
 * native と実ファイルに依存するので JVM では確かめられない。一方で、
 * それらは Activity も入力イベントも必要としない。したがって
 * instrumentation から直接叩けば、ロック画面が出ていても同じ結果になる。
 *
 * 画像はリポジトリに入れない（ゲーム画像を再配布しない）。実機の
 * `files/captures/headless.png` に置かれたときだけ読み取りを検査し、
 * 無いときはスキップする。
 */
@RunWith(AndroidJUnit4::class)
class OcrHeadlessTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val filesDir: File get() = context.filesDir

    /** 学習データが APK から展開され、大きさとハッシュが期待どおりであること。 */
    @Test
    fun tessdataIsInstalledWithExpectedDigest() {
        // ensureInstalled が返すのは init() に渡す dataPath（=filesDir そのもの）。
        // 学習データの実体はその下の tessdata/ にある。
        val dataPath = TesseractDataSetup.ensureInstalled(context.assets, filesDir)
        assertEquals("dataPath は filesDir", filesDir, dataPath)
        val jpn = File(TesseractDataSetup.tessDir(filesDir), "jpn.traineddata")
        assertTrue("jpn.traineddata が無い", jpn.isFile)
        assertEquals("jpn.traineddata の大きさ", 2_471_260L, jpn.length())
        assertEquals(
            "jpn.traineddata の SHA-256",
            "1f5de9236d2e85f5fdf4b3c500f2d4926f8d9449f28f5394472d9e8d83b91b4d",
            TesseractDataSetup.sha256Hex(jpn.readBytes()),
        )
    }

    /** regions.json が既定値で作られ、6行が画像内に収まっていること。 */
    @Test
    fun defaultRegionsCoverSixRowsInsideTheImage() {
        val loaded = loadOrCreate(filesDir)
        assertEquals(6, loaded.template.rows.size)
        for (band in loaded.template.rows) {
            assertTrue("x が範囲外", band.x >= 0.0 && band.x + band.width <= 1.0)
            assertTrue("y が範囲外", band.y >= 0.0 && band.y + band.height <= 1.0)
        }
    }

    /**
     * 実機の実キャプチャから評価点を読む。画像は run-as で置く:
     * `adb exec-out run-as net.st.hatsudesk cat files/captures/<name>.png > /tmp/a.png`
     * の逆で、`adb push /tmp/a.png` してから `run-as ... cp` する。
     */
    @Test
    fun readsEvalPointsFromThePlacedCapture() {
        val image = File(filesDir, "captures/headless.png")
        assumeTrue("headless.png が置かれていない", image.isFile)

        val template = loadOrCreate(filesDir).template
        val texts = TesseractOcr.readRows(context.assets, filesDir, image, template)
        val rows = RankingOcr.parseRows(template.firstRank, texts)

        // 「スキップされたのに OK と出た」を区別できるように、読んだ中身を残す。
        // 端末側で `run-as net.st.hatsudesk cat files/headless-report.txt` で見られる。
        File(filesDir, "headless-report.txt").writeText(
            buildString {
                appendLine("image=${image.name} size=${image.length()}")
                appendLine("template rows=${template.rows.size} firstRank=${template.firstRank}")
                texts.forEachIndexed { i, t -> appendLine("text[$i]=${t.trim()}") }
                rows.forEach { r -> appendLine("row rank=${r.rank} evalPoint=${r.evalPoint} grade=${r.grade}") }
            },
        )

        assertEquals("行数", 6, rows.size)
        assertEquals(
            "評価点",
            listOf(26547, 26342, 26216, 26201, 26197, 25950),
            rows.map { it.evalPoint },
        )
        assertEquals("順位", (1..6).toList(), rows.map { it.rank })
    }

    /** 同じ行を2回取り込んだら、2回目は全部重複として落ちること。 */
    @Test
    fun ingestingTheSameRowsTwiceDropsTheSecond() {
        val rows = listOf(
            RankingRow(rank = 1, evalPoint = 26547, grade = null),
            RankingRow(rank = 2, evalPoint = 26342, grade = null),
        )
        val first = RunIngest.collect("ranking-a", "session-1", rows, emptyList())
        assertEquals(2, first.runs.size)

        val second = RunIngest.collect("ranking-a", "session-2", rows, first.runs)
        assertEquals("2回目に保存される run", 0, second.runs.size)
        assertEquals("2回目の重複", 2, second.skippedDuplicate)
    }
}
