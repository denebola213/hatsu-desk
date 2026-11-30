package net.st.hatsudesk.ocr

import android.content.Context
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import net.st.hatsudesk.core.parse.CardDetailParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * サポートカード詳細の読み取りを、実画像で確かめる（層3e）。
 *
 * 期待値は語彙と構造だけにする。カード名・イベント名・効果文は
 * リポジトリに書かないので、原文の一致は検査しない。
 * 原文は端末の `files/detail-report.txt` に落として人が見る。
 *
 * 画像が置かれていなければスキップする（ゲーム画像はリポジトリに置かない）。
 */
@RunWith(AndroidJUnit4::class)
class CardDetailTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val filesDir: File get() = context.filesDir

    private fun screenCapture(name: String): File {
        val file = File(filesDir, "captures/$name")
        assumeTrue("$name が置かれていない", file.isFile)
        return file
    }

    private val report = StringBuilder()

    private fun writeReport() {
        // 追記する（`verify-emulator.sh` 側で実行前に消している）。
        // テストごとに上書きすると、落ちたテストの後の分しか残らない。
        val file = File(filesDir, "detail-report.txt")
        FileOutputStream(file, true).use { out -> out.write(report.toString().toByteArray()) }
        report.clear()
    }

    /**
     * 実画像を通して、レッスン種別・確率が語彙に寄り、
     * アビリティ6件・効果2件以上が空でなく読めること。
     */
    @Test
    fun readsDetailFromTheRealScreen() {
        val image = screenCapture("support-detail.png")
        val read = readCardDetail(context.assets, filesDir, image)
        val detail = read.detail
        try {
            assumeTrue(
                "実画面は 1080×2340",
                BitmapFactory.decodeFile(image.absolutePath)?.let {
                    val size = it.width to it.height
                    it.recycle()
                    size == (1080 to 2340)
                } == true,
            )
            report.append("lessonType=${detail.lessonType}\n")
            report.append("probability=${detail.probability}\n")
            report.append("eventName.length=${detail.eventName.length}\n")
            detail.effects.forEachIndexed { index, line ->
                report.append("effect[$index] len=${line.length} ${preview(line)}\n")
            }
            detail.abilities.forEachIndexed { index, cell ->
                report.append("ability[$index] len=${cell.length} ${preview(cell)}\n")
            }

            assertTrue(
                "レッスン種別が語彙に寄らない: ${detail.lessonType}",
                detail.lessonType in CardDetailParser.LESSON_TYPES,
            )
            assertTrue(
                "確率が語彙に寄らない: ${detail.probability}",
                detail.probability in CardDetailParser.PROBABILITIES,
            )
            assertEquals("アビリティは6セル", 6, detail.abilities.size)
            assertTrue(
                "アビリティに空のセルがある: ${detail.abilities}",
                detail.abilities.all { it.isNotBlank() },
            )
            assertTrue(
                "効果が2件読めない: ${detail.effects}",
                detail.effects.count { it.isNotBlank() } >= 2,
            )
        } finally {
            writeReport()
        }
    }

    /**
     * 帯の既定値が実画面（1080×2340）の実測画素に当たること。
     *
     * 読み取りが通るだけでは「たまたま別の場所を読んで合った」を排除できないので、
     * 帯の画素矩形そのものを検査する（層1 の画素テストと同じ値を端末側でも固定する）。
     */
    @Test
    fun defaultBandsLandOnTheMeasuredPixels() {
        val image = screenCapture("support-detail.png")
        val template = defaultCardDetailTemplate()
        val bounds = BitmapFactory.decodeFile(image.absolutePath)
            ?: throw IllegalStateException("画像を読めない")
        try {
            assumeTrue("実画面は 1080×2340", bounds.width == 1080 && bounds.height == 2340)
            assertEquals("画面", "D", template.screen)
            val support = toPixelRect(template.support, bounds.width, bounds.height)!!
            assertEquals(20, support.x)
            assertEquals(710, support.y)
            assertEquals(1040, support.width)
            assertEquals(55, support.height)
            // 効果2行目はイベント名と同じ y 帯の右側（x で分ける）。
            // 実測: 効果2行目は y 1075..1125、イベント名は y 1110..1165。
            // 帯としては y が 15px 重なるが、本文の行自体は x で分かれている。
            val effect2 = toPixelRect(template.effects[1], bounds.width, bounds.height)!!
            val event = toPixelRect(template.eventName!!, bounds.width, bounds.height)!!
            assertEquals(440, effect2.x)
            assertEquals(1075, effect2.y)
            assertEquals(620, effect2.width)
            assertEquals(50, effect2.height)
            assertEquals(40, event.x)
            assertEquals(1110, event.y)
            assertTrue(
                "効果2行目はイベント名の右にある: $effect2 vs $event",
                effect2.x >= event.x + event.width - 30,
            )
            assertEquals("アビリティは6セル", 6, template.abilities.size)
            report.append("bands: support=$support effect2=$effect2 event=$event\n")
        } finally {
            bounds.recycle()
            writeReport()
        }
    }

    /**
     * レポートに原文の断片を残す（人が目で確かめる用）。全文は書かない。
     * 端末内のファイルなのでリポジトリには入らないが、ログに固有名詞が
     * そのまま流れないよう先頭だけにする。
     */
    private fun preview(text: String): String {
        val head = text.take(8).replace("\n", " ")
        return "head=$head"
    }
}
