package net.st.hatsudesk.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * コピー中に回転した場合の取りこぼしを塞ぐ。
 *
 * `takeShot` は Default 上で `layoutGeneration` を一度だけ確認する。その後 `copyToBitmap()`
 * の途中や main へ戻る前に回転が起きて世代が進んでも、返却済みの `Shot.Taken` をそのまま
 * 保存できてしまう（main に戻った後の `isCurrent()` は投影と FrameStore の世代しか見ない）。
 * 既存の `OverlayHiddenRotationTest` は verdict 前に同期で回転させるだけなので、この競合を
 * 捕まえない。ここでは verdict の後に世代を進め（コピー中の回転のふり）、保存より先の
 * 再確認（戻す直前）で破棄しなければならないことを固定する。再確認が無ければ 1 件目の
 * `SAMPLED` のまま保存に進んでしまう。コピー後の判定と後片付けは [settleCopiedShot] を
 * 通り、下の 3 件が保存・破棄・復帰の振る舞いを固定する（判定を外すと落ちる）。
 */
class CopyRaceRotationTest {

    private val rect = PixelRect(964, 819, 116, 116)
    private val imageWidth = 1080
    private val imageHeight = 2400
    private val clean = IntArray(rect.pixelCount) { 0xFF3A6EA5.toInt() }

    /** 世代を読むたびに値が変わり得るボタン。`copyToBitmap` の途中で回転したふりをする。 */
    private class RacingButton(var layoutGeneration: Long) {
        fun rotate() {
            layoutGeneration += 1
        }
    }

    /** 写し取った Bitmap の代わり。`recycle()` が呼ばれた回数だけ見る。 */
    private class FakeBitmap {
        var recycled = 0
            private set

        fun recycle() {
            recycled += 1
        }
    }

    /**
     * `Image.copyToBitmap()` のふり。`Bitmap.copyPixelsFromBuffer()` の中で回転が
     * 届いたことにする（配置世代を 1 から 2 へ進める）。
     */
    private fun copyAdvancingGeneration(button: RacingButton): FakeBitmap {
        button.rotate()
        return FakeBitmap()
    }

    @Test
    fun rotationDuringCopyIsDiscardedBeforeSave() {
        val button = RacingButton(1L)
        val geometry = CaptureGeometry(rect, 1L, imageWidth, imageHeight)
        val gate = VerifiedFrameGate(CapturePlan.forPress(hideCompletedAtNanos = 1_000_000_000), geometry)

        // takeShot 内の1回目の確認（Default 上）。まだ回転していないので通る。
        assertEquals(
            CandidateVerdict.SAMPLED,
            gate.verdict(button.layoutGeneration, imageWidth, imageHeight, clean),
        )

        // copyToBitmap() の途中や main へ戻る前に回転した。
        button.rotate()

        // 保存より先（戻す直前）の再確認。変わっていれば破棄しなければならない。
        assertFalse(
            "コピー中に回転したら保存してはならない",
            gate.stillCurrent(button.layoutGeneration, imageWidth, imageHeight),
        )
    }

    @Test
    fun noRotationDuringCopyKeepsTheShot() {
        val button = RacingButton(1L)
        val geometry = CaptureGeometry(rect, 1L, imageWidth, imageHeight)
        val gate = VerifiedFrameGate(CapturePlan.forPress(hideCompletedAtNanos = 1_000_000_000), geometry)

        assertEquals(
            CandidateVerdict.SAMPLED,
            gate.verdict(button.layoutGeneration, imageWidth, imageHeight, clean),
        )
        assertTrue(gate.stillCurrent(button.layoutGeneration, imageWidth, imageHeight))
    }

    @Test
    fun withoutOverlayThereIsNothingToRecheck() {
        // 隠すボタンが無い（オーバーレイ未許可）。確かめる相手が無いので通してよい。
        val gate = VerifiedFrameGate(CapturePlan.forPress(hideCompletedAtNanos = null), geometry = null)
        assertTrue(gate.stillCurrent(999L, imageWidth, imageHeight))
    }

    /**
     * **コピーの途中で回転したら、保存せずに捨てて戻す。**
     *
     * `takeShot` の世代確認（`verdict`）は通った後、`copyToBitmap()` の中で世代が
     * 1 から 2 へ進む。`CaptureController` はコピーの後に読んだ世代で
     * [settleCopiedShot] を通し、保存（`store.save`）へ進まず、写しを `recycle()` し、
     * ボタンを `show()` で戻し、回転の一言を出す。この判定を外す（常に保存へ進む）
     * と、この試験が落ちる。
     */
    @Test
    fun rotationDuringCopyAbortsBeforeSave() {
        val button = RacingButton(1L)
        val geometry = CaptureGeometry(rect, 1L, imageWidth, imageHeight)
        val gate = VerifiedFrameGate(CapturePlan.forPress(hideCompletedAtNanos = 1_000_000_000), geometry)

        // takeShot 内の1回目の確認（Default 上）。まだ回転していないので通る。
        assertEquals(
            CandidateVerdict.SAMPLED,
            gate.verdict(button.layoutGeneration, imageWidth, imageHeight, clean),
        )

        // copyToBitmap() の途中や main へ戻る前に回転した。
        val copied = copyAdvancingGeneration(button)

        // Controller と同じ順序：コピーの後に読んだ世代で確かめ、保存より先に中止する。
        var saves = 0
        var restored = 0
        val reported = mutableListOf<String>()
        val outcome = settleCopiedShot(
            snapshot = copied,
            gate = gate,
            layoutGeneration = button.layoutGeneration,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            recycle = { it.recycle() },
            restore = { restored += 1 },
            reportRotated = { reported += "画面が回転したため保存しませんでした" },
        )
        // Controller は ROTATED で `storeFrame` の前に戻る。CURRENT のときだけ保存へ進む。
        if (outcome == CopySettleOutcome.CURRENT) saves += 1

        assertEquals(CopySettleOutcome.ROTATED, outcome)
        assertEquals("コピー中に回転した写しを保存してはならない", 0, saves)
        assertEquals(1, copied.recycled)
        assertEquals(1, restored)
        assertEquals(listOf("画面が回転したため保存しませんでした"), reported)
    }

    /**
     * 回転が無ければ保存へ進む。写しは捨てず、ボタンは戻し、回転の一言は出さない。
     * 上の試験の対照。判定を常に中止側へ倒す変異もここで落ちる。
     */
    @Test
    fun noRotationDuringCopyProceedsToSave() {
        val button = RacingButton(1L)
        val geometry = CaptureGeometry(rect, 1L, imageWidth, imageHeight)
        val gate = VerifiedFrameGate(CapturePlan.forPress(hideCompletedAtNanos = 1_000_000_000), geometry)
        assertEquals(
            CandidateVerdict.SAMPLED,
            gate.verdict(button.layoutGeneration, imageWidth, imageHeight, clean),
        )

        // 回転なし：コピーは世代を進めない。
        val copied = FakeBitmap()

        var saves = 0
        var restored = 0
        val reported = mutableListOf<String>()
        val outcome = settleCopiedShot(
            snapshot = copied,
            gate = gate,
            layoutGeneration = button.layoutGeneration,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            recycle = { it.recycle() },
            restore = { restored += 1 },
            reportRotated = { reported += "画面が回転したため保存しませんでした" },
        )
        if (outcome == CopySettleOutcome.CURRENT) saves += 1

        assertEquals(CopySettleOutcome.CURRENT, outcome)
        assertEquals(1, saves)
        assertEquals(0, copied.recycled)
        assertEquals(1, restored)
        assertTrue(reported.isEmpty())
    }

    /**
     * 候補が無くても、回転していたらボタンは戻し、一言は出す。捨てる写しが無いので
     * `recycle()` は呼ばれない（null のまま落ちない）。
     */
    @Test
    fun rotationWithoutSnapshotStillRestoresAndReports() {
        val geometry = CaptureGeometry(rect, 1L, imageWidth, imageHeight)
        val gate = VerifiedFrameGate(CapturePlan.forPress(hideCompletedAtNanos = 1_000_000_000), geometry)

        var recycled = 0
        var restored = 0
        val reported = mutableListOf<String>()
        val outcome = settleCopiedShot<FakeBitmap>(
            snapshot = null,
            gate = gate,
            layoutGeneration = 2L,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            recycle = { recycled += 1 },
            restore = { restored += 1 },
            reportRotated = { reported += "画面が回転したため保存しませんでした" },
        )

        assertEquals(CopySettleOutcome.ROTATED, outcome)
        assertEquals(0, recycled)
        assertEquals(1, restored)
        assertEquals(1, reported.size)
    }
}
