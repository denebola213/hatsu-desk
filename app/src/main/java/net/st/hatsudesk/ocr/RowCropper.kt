package net.st.hatsudesk.ocr

import android.graphics.Bitmap

/**
 * 行帯の切り出しと拡大。
 *
 * **拡大率は2倍。** 実測（ADR 0013 の spike：Tesseract 5.5.x＋`jpn` で
 * 1080×2410 の実画面）では、等倍より拡大した方が評価点の行が読めた。
 * 3倍は処理時間と一時メモリが増えるだけで、行帯（高さ 200px 前後→2倍で
 * 400px 超）が Tesseract の LSTM に入るには2倍で十分なため、2倍を選ぶ。
 * 実機で足りなければこの定数だけ変える（`regions.json` の対象外）。
 */
object RowCropper {

    const val UPSCALE = 2

    /**
     * [rect] を切り出し、[UPSCALE] 倍（[scale] 指定時はその倍率）に拡大する。
     * 呼び出し側が持ち主になる（使い終わったら `recycle()`）。
     */
    fun cropAndScale(source: Bitmap, rect: PixelRect, scale: Int = UPSCALE): Bitmap {
        val cropped = Bitmap.createBitmap(source, rect.x, rect.y, rect.width, rect.height)
        if (scale == 1) return cropped
        try {
            val scaled = Bitmap.createScaledBitmap(
                cropped,
                rect.width * scale,
                rect.height * scale,
                true,
            )
            cropped.recycle()
            return scaled
        } catch (error: Throwable) {
            cropped.recycle()
            throw error
        }
    }
}
