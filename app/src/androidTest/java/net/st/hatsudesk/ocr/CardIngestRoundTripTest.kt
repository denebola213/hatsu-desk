package net.st.hatsudesk.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import net.st.hatsudesk.core.ingest.CardIngest
import net.st.hatsudesk.core.match.PerceptualHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 詳細から辞書へ登録し、編成の照合に効くことを実画像で確かめる（層3e）。
 *
 * 編成 `ranking-detail.png` の S2 の ROI ハッシュで辞書1件を作り、
 * `recogniseSlot` に S2 を渡すと `MATCHED`（`matchedId` が `card_id` と一致）、
 * 別の枠（S1）を渡すと `MATCHED` にならない。
 *
 * 辞書はテスト内で組み立て、端末の `files/` に書いた一時ファイルは消す。
 * リポジトリに辞書 JSON は置かない。
 *
 * 期待値は語彙と構造だけにする。カード名・イベント名・効果文は
 * リポジトリに書かないので、原文の一致は検査しない。
 * 原文は端末の `files/ingest-report.txt` に長さだけ落として人が見る。
 */
@RunWith(AndroidJUnit4::class)
class CardIngestRoundTripTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val filesDir: File get() = context.filesDir

    private fun screenCapture(name: String): File {
        val file = File(filesDir, "captures/$name")
        assumeTrue("$name が置かれていない", file.isFile)
        return file
    }

    private fun loadBitmap(image: File): Bitmap =
        BitmapFactory.decodeFile(image.absolutePath) ?: throw IllegalStateException("画像を読めない")

    private fun crop(image: Bitmap, rect: PixelRect): Bitmap {
        assertTrue("幅が無い: $rect", rect.width > 0)
        assertTrue("高さが無い: $rect", rect.height > 0)
        return Bitmap.createBitmap(image, rect.x, rect.y, rect.width, rect.height)
    }

    private val report = StringBuilder()

    private fun writeReport() {
        // 追記する（`verify-emulator.sh` 側で実行前に消している）。
        val file = File(filesDir, "ingest-report.txt")
        FileOutputStream(file, true).use { out -> out.write(report.toString().toByteArray()) }
        report.clear()
    }

    @Test
    fun detailRoundTripsIntoDictionaryAndMatchesItsOwnSlot() {
        val deckImage = screenCapture("ranking-detail.png")
        val detailImage = screenCapture("support-detail.png")
        val bitmap = loadBitmap(deckImage)
        // 端末の一時置き場。辞書 JSON はリポジトリに置かず、消す。
        val tmpDir = File(filesDir, "card-ingest-tmp")
        try {
            assumeTrue("実画面は 1080×2340", bitmap.width == 1080 && bitmap.height == 2340)
            val slots = deckSlots(defaultScreenTemplate(), bitmap.width, bitmap.height)
            val s1 = slots.first { it.id == "S1" && it.kind == DeckKind.SUPPORT }
            val s2 = slots.first { it.id == "S2" && it.kind == DeckKind.SUPPORT }

            // 詳細を読む（M3-1 の経路。`readBand` 一本化の後も同じ結果になること）。
            val read = readCardDetail(context.assets, filesDir, detailImage)
            report.append("lessonType=${read.detail.lessonType}\n")
            report.append("probability=${read.detail.probability}\n")
            report.append("eventName.length=${read.detail.eventName.length}\n")
            report.append("effects=${read.detail.effects.map { it.length }}\n")
            report.append("abilities=${read.detail.abilities.map { it.length }}\n")

            // S2 の ROI ハッシュで辞書1件を作る（`CardIngest` + `DeckRecognizer.add`）。
            val s2Roi = crop(bitmap, supportRoiFor(s2.rect)!!)
            val s1Roi = crop(bitmap, supportRoiFor(s1.rect)!!)
            try {
                val feature = DeckRecognizer.feature(s2Roi)
                assertNotNull("S2 の特徴が取れない", feature)
                val master = CardIngest.from(read.detail, feature!!.hash)
                report.append("cardId=${master.cardId}\n")
                report.append(
                    "hash=${java.lang.Long.toUnsignedString(feature.hash, 16)}\n",
                )
                val dictionary = DeckRecognizer.addAndSave(tmpDir, DeckDictionary(), feature, master.cardId)
                val loaded = DeckRecognizer.load(tmpDir)
                assertEquals("保存した辞書が戻らない", dictionary, loaded)

                // 自分の枠は MATCHED（id 一致）。
                val hit = DeckRecognizer.recogniseSlot(s2, s2Roi, loaded)
                report.append("S2 outcome=${hit.outcome} matchedId=${hit.matchedId}\n")
                assertEquals("S2 が MATCHED にならない: $hit", DeckOutcome.MATCHED, hit.outcome)
                assertEquals(
                    "S2 の matchedId が card_id と一致しない",
                    master.cardId,
                    hit.matchedId,
                )

                // 別の枠は MATCHED にならない（似た別カードに寄せない）。
                val other = DeckRecognizer.recogniseSlot(s1, s1Roi, loaded)
                val distance = PerceptualHash.hamming(
                    DeckRecognizer.feature(s1Roi)!!.hash,
                    feature.hash,
                )
                report.append("S1 outcome=${other.outcome} hammingToS2=$distance\n")
                assertEquals(
                    "S1 が MATCHED になった（別枠: hamming=$distance）: $other",
                    DeckOutcome.UNREGISTERED,
                    other.outcome,
                )
            } finally {
                s2Roi.recycle()
                s1Roi.recycle()
            }
        } finally {
            bitmap.recycle()
            tmpDir.deleteRecursively()
            assertTrue("一時辞書が残った", !tmpDir.exists())
            writeReport()
        }
    }

    /**
     * 対称確認（Issue #77 の受入5）。S1 の ROI で辞書を作れば S1 が `MATCHED`・
     * S2 が `MATCHED` にならない（S2 自己一致の自明性を打ち消す）。
     *
     * `card_id` は人が差し替えた値にし、辞書の `id` と一致することを見る
     * （受入2 の辞書側。`cards/<id>.json` 側は層1 の `CardIngestSessionTest` と
     * `CardIngest.from` の往復で固定する）。
     */
    @Test
    fun mirroredSlotDoesNotMatchTheOtherSlot() {
        val deckImage = screenCapture("ranking-detail.png")
        val detailImage = screenCapture("support-detail.png")
        val bitmap = loadBitmap(deckImage)
        val tmpDir = File(filesDir, "card-ingest-mirror-tmp")
        try {
            assumeTrue("実画面は 1080×2340", bitmap.width == 1080 && bitmap.height == 2340)
            val slots = deckSlots(defaultScreenTemplate(), bitmap.width, bitmap.height)
            val s1 = slots.first { it.id == "S1" && it.kind == DeckKind.SUPPORT }
            val s2 = slots.first { it.id == "S2" && it.kind == DeckKind.SUPPORT }

            val read = readCardDetail(context.assets, filesDir, detailImage)
            val s1Roi = crop(bitmap, supportRoiFor(s1.rect)!!)
            val s2Roi = crop(bitmap, supportRoiFor(s2.rect)!!)
            try {
                val feature = DeckRecognizer.feature(s1Roi)
                assertNotNull("S1 の特徴が取れない", feature)
                // 人が差し替えた `card_id`（管理IDの形。カード名は入れない）。
                val master = CardIngest.from(read.detail, feature!!.hash, cardId = "SP_SSR_0001")
                val dictionary = DeckRecognizer.addAndSave(tmpDir, DeckDictionary(), feature, master.cardId)
                val loaded = DeckRecognizer.load(tmpDir)
                assertEquals("辞書の id が card_id と一致しない", master.cardId, loaded.templates.single().id)

                val hit = DeckRecognizer.recogniseSlot(s1, s1Roi, loaded)
                report.append("mirror S1 outcome=${hit.outcome} matchedId=${hit.matchedId}\n")
                assertEquals("S1 が MATCHED にならない: $hit", DeckOutcome.MATCHED, hit.outcome)
                assertEquals(master.cardId, hit.matchedId)

                val other = DeckRecognizer.recogniseSlot(s2, s2Roi, loaded)
                report.append("mirror S2 outcome=${other.outcome}\n")
                assertEquals(
                    "S2 が MATCHED になった（S1 の辞書）: $other",
                    DeckOutcome.UNREGISTERED,
                    other.outcome,
                )
            } finally {
                s1Roi.recycle()
                s2Roi.recycle()
            }
        } finally {
            bitmap.recycle()
            tmpDir.deleteRecursively()
            assertTrue("一時辞書が残った", !tmpDir.exists())
            writeReport()
        }
    }
}
