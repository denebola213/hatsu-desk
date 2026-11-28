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
 * `SAMPLED` のまま保存に進んでしまう。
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
}
