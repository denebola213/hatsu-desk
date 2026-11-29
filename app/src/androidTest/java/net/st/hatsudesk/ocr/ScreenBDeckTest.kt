package net.st.hatsudesk.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import net.st.hatsudesk.core.match.PerceptualHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 画面B の編成10枠（サポート6・メモリー4）を実画像で確かめる（層3e）。
 *
 * 期待値は Issue #41 の実測（1080×2340 の画素）。
 * 画像が置かれていなければスキップする（ゲーム画像はリポジトリに置かない）。
 */
@RunWith(AndroidJUnit4::class)
class ScreenBDeckTest {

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

    private fun pixels(bitmap: Bitmap): IntArray {
        val out = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(out, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return out
    }

    private val report = StringBuilder()

    private fun writeReport() {
        // 追記する（`verify-emulator.sh` 側で実行前に消している）。
        // テストごとに上書きすると、落ちたテストの後の分しか残らない。
        val file = File(filesDir, "deck-report.txt")
        FileOutputStream(file, true).use { out -> out.write(report.toString().toByteArray()) }
        report.clear()
    }

    /**
     * 10枠の矩形が実測（288×162／227×128、±2px）と合い、
     * 白紙・単色でないこと（空枠を既知カードと誤認しない合格ライン）。
     */
    @Test
    fun deckFramesHaveExpectedSizesAndContent() {
        val image = screenCapture("ranking-detail.png")
        val bitmap = loadBitmap(image)
        try {
            assumeTrue("実画面は 1080×2340", bitmap.width == 1080 && bitmap.height == 2340)
            val slots = deckSlots(defaultScreenTemplate(), bitmap.width, bitmap.height)
            assertEquals("編成10枠", 10, slots.size)
            report.append("frames(w=${bitmap.width},h=${bitmap.height}):\n")
            for (slot in slots) {
                val wantW = if (slot.kind == DeckKind.SUPPORT) 288 else 227
                val wantH = if (slot.kind == DeckKind.SUPPORT) 162 else 128
                assertTrue("${slot.id} の幅: ${slot.rect.width}", kotlin.math.abs(slot.rect.width - wantW) <= 2)
                assertTrue("${slot.id} の高さ: ${slot.rect.height}", kotlin.math.abs(slot.rect.height - wantH) <= 2)
                val frame = crop(bitmap, slot.rect)
                try {
                    val stats = DeckRecognizer.blankStats(pixels(frame))
                    report.append(
                        "  ${slot.id} rect=${slot.rect} white=${"%.3f".format(stats.whiteFraction)}" +
                            " var=${"%.0f".format(stats.variance)}\n",
                    )
                    assertFalse(
                        "${slot.id} が白紙・単色（埋まった枠のはず）: $stats",
                        DeckRecognizer.isBlank(stats),
                    )
                } finally {
                    frame.recycle()
                }
            }
        } finally {
            bitmap.recycle()
        }
        writeReport()
    }

    /**
     * ROI から pHash（64bit）＋色ヒストグラム（48bin）が例外なく出る。
     */
    @Test
    fun roiFeaturesCompute() {
        val image = screenCapture("ranking-detail.png")
        val bitmap = loadBitmap(image)
        try {
            assumeTrue("実画面は 1080×2340", bitmap.width == 1080 && bitmap.height == 2340)
            for (slot in deckSlots(defaultScreenTemplate(), bitmap.width, bitmap.height)) {
                val roiRect = (if (slot.kind == DeckKind.SUPPORT) supportRoiFor(slot.rect) else memoryRoiFor(slot.rect))
                    ?: throw IllegalStateException("${slot.id} の ROI が切れない")
                val roi = crop(bitmap, roiRect)
                try {
                    val feature = DeckRecognizer.feature(roi)
                    assertNotNull("${slot.id} の特徴が取れない", feature)
                    assertNotNull("${slot.id} の色ヒストグラムが無い", feature!!.histogram)
                    assertEquals("${slot.id} のヒストグラム", 48, feature.histogram!!.size)
                    report.append("  ${slot.id} roi=$roiRect hash=${java.lang.Long.toUnsignedString(feature.hash, 16)}\n")
                } finally {
                    roi.recycle()
                }
            }
        } finally {
            bitmap.recycle()
        }
        writeReport()
    }

    /**
     * サポート6枠は互いに別カード。既定閾値（acceptWithin=4）では
     * どれ同士も結び付かない（＝似た別カードに寄せない）。
     */
    @Test
    fun supportCardsAreDistinctFromEachOther() {
        val image = screenCapture("ranking-detail.png")
        val bitmap = loadBitmap(image)
        try {
            assumeTrue("実画面は 1080×2340", bitmap.width == 1080 && bitmap.height == 2340)
            val slots = deckSlots(defaultScreenTemplate(), bitmap.width, bitmap.height)
                .filter { it.kind == DeckKind.SUPPORT }
            val hashes = LinkedHashMap<String, Long>()
            for (slot in slots) {
                val roi = crop(bitmap, supportRoiFor(slot.rect)!!)
                try {
                    hashes[slot.id] = DeckRecognizer.feature(roi)!!.hash
                } finally {
                    roi.recycle()
                }
            }
            val ids = hashes.keys.toList()
            report.append("support-hamming:\n")
            var minDistance = Int.MAX_VALUE
            for (a in ids) {
                val row = ids.joinToString(" ") { b -> "%3d".format(PerceptualHash.hamming(hashes[a]!!, hashes[b]!!)) }
                report.append("  $a: $row\n")
                for (b in ids) {
                    if (a != b) minDistance = minOf(minDistance, PerceptualHash.hamming(hashes[a]!!, hashes[b]!!))
                }
            }
            report.append("  min-inter-card=$minDistance\n")
            // 別カード同士の最小距離は実測 13（層3e）。既定の受入幅 4 を十分上回ることを固定する
            assertTrue("別カード同士が近すぎる: $minDistance（実測13・既定 acceptWithin=4）", minDistance >= 13)

            // 辞書に6件とも入れたら、自分自身にだけ決まる（2番目との差 ≥ 3）
            // hash は符号なし16進で書く（`toString(16)` は負値を "-..." にする）
            val dictionary = DeckDictionary(
                templates = ids.map { id ->
                    DeckTemplate(id = "SP_$id", hashHex = java.lang.Long.toUnsignedString(hashes[id]!!, 16))
                },
            )
            for (slot in slots) {
                val roi = crop(bitmap, supportRoiFor(slot.rect)!!)
                try {
                    val read = DeckRecognizer.recognise(roi, dictionary)!!
                    assertEquals("${slot.id} が自分に決まらない: ${read.accepted}", "SP_${slot.id}", read.accepted)
                } finally {
                    roi.recycle()
                }
            }
        } finally {
            bitmap.recycle()
        }
        writeReport()
    }

    /**
     * 本番経路（`feature(bitmap)` 経由）の UNDETERMINED 分岐。
     *
     * 層1 は画素列で分岐を叩くが、ここでは合成 Bitmap を [DeckRecognizer.recogniseSlot]
     * に食わせて実際に動かす。白・単色グレー・黒のいずれも UNDETERMINED。
     * 逆に実画像の ROI は `roiFeaturesCompute` ですべて特徴が取れており
     * （＝UNDETERMINED にならない）、両側から本番経路を通している。
     */
    @Test
    fun blankBitmapSlotIsUndeterminedThroughRecogniseSlot() {
        val dictionary = DeckDictionary()
        val colors = listOf(
            "white" to 0xFFFFFFFF.toInt(),
            "gray" to 0xFFC8C8C8.toInt(),
            "black" to 0xFF000000.toInt(),
        )
        for ((name, color) in colors) {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                val slot = DeckSlot("S1", DeckKind.SUPPORT, PixelRect(0, 0, 64, 64))
                val result = DeckRecognizer.recogniseSlot(slot, bitmap, dictionary)
                assertEquals(
                    "$name が UNDETERMINED にならない: $result",
                    DeckOutcome.UNDETERMINED,
                    result.outcome,
                )
            } finally {
                bitmap.recycle()
            }
        }
    }

    /**
     * メモリーのスキル3連の自己一致。M1/M2/M3 は同じ並び（距離 ~0）、
     * M4 だけ違う並び（距離が maxHits=8 の外）。
     *
     * 注意: これは「同じスキルセット」を測っている。M1/M2/M3 は別カードなので、
     * スキル帯の ROI はカードの特定には使えない（実測で確認。PR 本文に記録）。
     */
    @Test
    fun memorySkillStripsSelfMatch() {
        val image = screenCapture("ranking-detail.png")
        val bitmap = loadBitmap(image)
        try {
            assumeTrue("実画面は 1080×2340", bitmap.width == 1080 && bitmap.height == 2340)
            val slots = deckSlots(defaultScreenTemplate(), bitmap.width, bitmap.height)
                .filter { it.kind == DeckKind.MEMORY }
            val hashes = LinkedHashMap<String, Long>()
            val colors = LinkedHashMap<String, DoubleArray?>()
            for (slot in slots) {
                val roi = crop(bitmap, memoryRoiFor(slot.rect)!!)
                try {
                    val feature = DeckRecognizer.feature(roi)!!
                    hashes[slot.id] = feature.hash
                    colors[slot.id] = feature.histogram
                } finally {
                    roi.recycle()
                }
            }
            val ids = hashes.keys.toList()
            report.append("memory-hamming:\n")
            for (a in ids) {
                val row = ids.joinToString(" ") { b -> "%3d".format(PerceptualHash.hamming(hashes[a]!!, hashes[b]!!)) }
                report.append("  $a: $row\n")
            }
            val sameStrip = PerceptualHash.hamming(hashes["M1"]!!, hashes["M2"]!!)
            val sameStrip2 = PerceptualHash.hamming(hashes["M2"]!!, hashes["M3"]!!)
            val differentStrip = PerceptualHash.hamming(hashes["M1"]!!, hashes["M4"]!!)
            report.append("  same-strip(M1-M2)=$sameStrip same-strip(M2-M3)=$sameStrip2 different(M1-M4)=$differentStrip\n")
            assertTrue("同じスキル帯が離れすぎ: $sameStrip", sameStrip <= 4)
            assertTrue("同じスキル帯が離れすぎ: $sameStrip2", sameStrip2 <= 4)
            assertTrue("違うスキル帯が近すぎる: $differentStrip", differentStrip > 8)

            // 同じ帯が辞書に2件あると、どちらか決められず未登録（安全側に倒れる）
            val dictionary = DeckDictionary(
                templates = listOf(
                    DeckTemplate(id = "MEM_M1", hashHex = java.lang.Long.toUnsignedString(hashes["M1"]!!, 16)),
                    DeckTemplate(id = "MEM_M2", hashHex = java.lang.Long.toUnsignedString(hashes["M2"]!!, 16)),
                ),
            )
            val roi = crop(bitmap, memoryRoiFor(slots[0].rect)!!)
            try {
                val read = DeckRecognizer.recognise(roi, dictionary)!!
                assertNull("同じ帯が2件あるのに決めた: ${read.accepted}", read.accepted)
            } finally {
                roi.recycle()
            }
        } finally {
            bitmap.recycle()
        }
        writeReport()
    }

    /**
     * レンタル札は S6 だけ。札帯の鮮ピンク率で枠の属性として残る。
     */
    @Test
    fun rentalTagIsDetectedOnlyOnS6() {
        val image = screenCapture("ranking-detail.png")
        val bitmap = loadBitmap(image)
        try {
            assumeTrue("実画面は 1080×2340", bitmap.width == 1080 && bitmap.height == 2340)
            val slots = deckSlots(defaultScreenTemplate(), bitmap.width, bitmap.height)
                .filter { it.kind == DeckKind.SUPPORT }
            report.append("rental-magenta:\n")
            for (slot in slots) {
                val band = rentalBandFor(slot.rect)!!
                val tag = crop(bitmap, band)
                try {
                    val fraction = DeckRecognizer.rentalFraction(pixels(tag))
                    report.append("  ${slot.id}: ${"%.3f".format(fraction)}\n")
                    if (slot.id == "S6") {
                        assertTrue("S6 の札が読めない: $fraction", DeckRecognizer.isRental(pixels(tag)))
                    } else {
                        assertFalse(
                            "${slot.id} に札が誤検出: $fraction",
                            DeckRecognizer.isRental(pixels(tag)),
                        )
                    }
                } finally {
                    tag.recycle()
                }
            }
        } finally {
            bitmap.recycle()
        }
        writeReport()
    }
}
