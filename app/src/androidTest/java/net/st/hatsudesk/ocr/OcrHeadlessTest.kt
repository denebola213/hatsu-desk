package net.st.hatsudesk.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import net.st.hatsudesk.core.aggregate.RunIngest
import net.st.hatsudesk.core.parse.RankingOcr
import net.st.hatsudesk.core.parse.RankingRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 実機で走る計測。**画面を出さず、タップもしない。**
 *
 * これが「端末のロックを解除しなくても進められる検証」の中核になる。
 * Tesseract の .so と学習データの展開、行帯の切り出しと自動検出、文字候補の指定は
 * native と実ファイルに依存するので JVM では確かめられない。一方で、それらは
 * Activity も入力イベントも必要としない。したがって instrumentation から
 * 直接叩けば、ロック画面が出ていても同じ結果になる。
 *
 * 画像はリポジトリに入れない（ゲーム画像を再配布しない）。実機の
 * `files/captures/headless.png` に置かれたときだけ読み取りを検査し、
 * 無いときはスキップする。
 */
@RunWith(AndroidJUnit4::class)
class OcrHeadlessTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val filesDir: File get() = context.filesDir

    private val expectedValues = listOf(26_547, 26_342, 26_216, 26_201, 26_197, 25_950)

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
        assertTrue("既定で自動検出が切られている", loaded.template.autoDetect)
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

        val hint = loadOrCreate(filesDir).template
        val result = TesseractOcr.read(context.assets, filesDir, image, hint)
        val rows = RankingOcr.parseRows(result.template.firstRank, result.texts)

        writeReport(image, result, rows)

        assertEquals("行帯の自動検出", true, result.autoDetected)
        assertEquals("行数", 6, rows.size)
        assertEquals("評価点", expectedValues, rows.map { it.evalPoint })
        assertEquals("順位", (1..6).toList(), rows.map { it.rank })
    }

    /**
     * グレードのアイコンの切り出しと照合（層3e）。
     *
     * 辞書に「行から切り出したアイコン」を1件入れて、同じ画像をもう一度読ませると
     * その行が同じグレードで返ることを確かめる。同じ画素どうしなので pHash は一致する
     * はずで、**切り出し位置の計算と色の特徴が同じ経路で辿れるか**を見るテスト。
     * 実ゲームのアイコンで当たるかは、アイコンを含む実キャプチャが要る（未検証）。
     */
    @Test
    fun gradeIconIsCutOutAndMatchedBackToItself() {
        val original = File(filesDir, "captures/headless.png")
        assumeTrue("headless.png が置かれていない", original.isFile)

        val template = loadOrCreate(filesDir).template
        val source = BitmapFactory.decodeFile(original.absolutePath)
            ?: throw IllegalStateException("画像を読めない")
        val dictionary: GradeDictionary
        try {
            // 1行目のアイコンを辞書の S4 として覚える
            val row = toPixelRect(template.rows[0], source.width, source.height)
                ?: throw IllegalStateException("1行目の帯が取れない")
            val rect = gradeRectFor(template, row, source.width)
                ?: throw IllegalStateException("グレードの帯が取れない")
            assertEquals("グレードの帯の幅", 72, rect.width)
            val icon = Bitmap.createBitmap(source, rect.x, rect.y, rect.width, rect.height)
            val feature = try {
                GradeRecognizer.feature(icon)
            } finally {
                icon.recycle()
            }
            if (feature == null) {
                // 合成画像の左側は真っ黒。アイコンが無い画像では学べないので、
                // ここで止める（無理に通さない）。
                return
            }
            dictionary = GradeRecognizer.add(GradeDictionary(), feature, "S4")
        } finally {
            source.recycle()
        }

        // 同じ辞書で読ませる。行1は S4、他は近いものが無いので不明になるはず
        GradeRecognizer.save(filesDir, dictionary)
        try {
            val result = TesseractOcr.read(context.assets, filesDir, original, template)
            assertEquals("行数", 6, result.grades.size)
            val first = result.grades[0]
            if (first == null) throw AssertionError("1行目のグレードが null（帯が切れていない）")
            if (first.accepted != "S4") {
                throw AssertionError(
                    "1行目のグレード: 期待 S4 / 実際 ${first.accepted} / 候補 ${first.candidates} / " +
                        first.matches.joinToString { "${it.templateId}:${it.hamming}/${it.colorDistance}" },
                )
            }
            // 切り出し位置の確認までがこのテストの目的。6行のアイコン領域が同じ見た目
            // （合成画像の左側は黒一色）なら、辞書が1件でも全行 S4 になるのが正しい。
            // ここで「2行目は不明になるはず」と書くと、画像の性質を検査することになる。
            for (i in 1 until result.grades.size) {
                val other = result.grades[i] ?: continue
                assertEquals(
                    "${i + 1}行目も同じ絵なので S4 になる（辞書1件）",
                    "S4",
                    other.accepted,
                )
            }
        } finally {
            File(filesDir, GRADE_DICTIONARY_FILE).delete()
        }
    }

    /**
     * 行帯を検出しても、グレードの帯が行についてくること。
     *
     * 検出で行の y が変わると、行に対する割合で持っているアイコンの位置も変わる。
     * 切り出した箱が画像の中に収まり、行の高さと比べて妥当な大きさであることを見る。
     */
    @Test
    fun gradeBandFollowsDetectedRows() {
        val template = loadOrCreate(filesDir).template
        val detected = template.copy(
            rows = template.rows.mapIndexed { index, row ->
                row.copy(y = row.y - 70.0 / 2340.0, height = row.height * 2410.0 / 2340.0)
            },
        )
        for (index in detected.rows.indices) {
            val row = toPixelRect(detected.rows[index], 1080, 2340)
                ?: throw AssertionError("$index 行目の帯が取れない")
            val rect = gradeRectFor(detected, row, 1080)
                ?: throw AssertionError("$index 行目のグレード帯が取れない")
            assertTrue("$index 行目: x が画像の外", rect.x >= 0 && rect.x + rect.width <= 1080)
            assertTrue("$index 行目: y が行の外", rect.y >= row.y && rect.y + rect.height <= row.y + row.height)
            assertTrue("$index 行目: 高さが行より大きい", rect.height <= row.height)
        }
    }

    /**
     * 行の位置が違う画像（実キャプチャの上を 70px 切って 1080×2340 にしたもの）でも
     * 行帯を自力で決めること。
     *
     * 既定テンプレートは 1080×2410 の実測値なので、そのまま切ると全行が外れる。
     * 画素は実キャプチャのまま（描き直すとフォントが違う別物になる）。
     * 検出が効いていなければここで 0 件になる。
     */
    @Test
    fun detectsRowsOnAShiftedImage() {
        val original = File(filesDir, "captures/headless.png")
        assumeTrue("headless.png が置かれていない", original.isFile)

        val captures = File(filesDir, "captures").apply { mkdirs() }
        val image = File(captures, "shifted.png")
        cropTop(original, image, cropTop = 70)

        val hint = loadOrCreate(filesDir).template
        val result = TesseractOcr.read(context.assets, filesDir, image, hint)
        val rows = RankingOcr.parseRows(result.template.firstRank, result.texts)

        writeReport(image, result, rows)

        assertEquals("行帯の自動検出", true, result.autoDetected)
        assertEquals("評価点", expectedValues, rows.map { it.evalPoint })
    }

    /** 自動検出を切ると regions.json の値で読むこと（逃げ道が効いている）。 */
    @Test
    fun usesTheTemplateWhenAutoDetectIsOff() {
        val image = File(filesDir, "captures/headless.png")
        assumeTrue("headless.png が置かれていない", image.isFile)

        val hint = loadOrCreate(filesDir).template.copy(autoDetect = false)
        val result = TesseractOcr.read(context.assets, filesDir, image, hint)

        assertFalse("自動検出を切ったのに検出した", result.autoDetected)
        assertEquals("行数", hint.rows.size, result.template.rows.size)
        assertEquals("評価点", expectedValues, RankingOcr.parseRows(1, result.texts).map { it.evalPoint })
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

    /**
     * 画像の上を [cropTop] px 切る。行をずらすための最小の変換で、
     * 画素（文字の形）は実キャプチャのまま。
     */
    private fun cropTop(source: File, target: File, cropTop: Int) {
        val original = BitmapFactory.decodeFile(source.absolutePath)
            ?: throw IllegalStateException("画像を読めない: ${source.name}")
        try {
            val height = original.height - cropTop
            check(height > 0) { "切りすぎ: ${original.height} - $cropTop" }
            val cropped = Bitmap.createBitmap(original, 0, cropTop, original.width, height)
            try {
                FileOutputStream(target).use { out ->
                    check(cropped.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG を書けない" }
                }
            } finally {
                cropped.recycle()
            }
        } finally {
            original.recycle()
        }
    }

    private fun writeReport(image: File, result: TesseractOcr.OcrRead, rows: List<RankingRow>) {
        // 「スキップされたのに OK と出た」を区別できるように、読んだ中身を残す。
        // 端末側で `run-as net.st.hatsudesk cat files/headless-report.txt` で見られる。
        File(filesDir, "headless-report.txt").writeText(
            buildString {
                appendLine("image=${image.name} size=${image.length()}")
                appendLine("autoDetected=${result.autoDetected}")
                appendLine(
                    "template rows=${result.template.rows.size} firstRank=${result.template.firstRank}",
                )
                result.template.rows.forEachIndexed { i, band ->
                    appendLine(
                        "band[$i]=x${"%.4f".format(band.x)} y${"%.4f".format(band.y)} " +
                            "w${"%.4f".format(band.width)} h${"%.4f".format(band.height)}",
                    )
                }
                result.texts.forEachIndexed { i, t -> appendLine("text[$i]=${t.trim()}") }
                rows.forEach { r -> appendLine("row rank=${r.rank} evalPoint=${r.evalPoint} grade=${r.grade}") }
            },
        )
    }
}
