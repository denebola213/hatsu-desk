package net.st.hatsudesk.ocr

import android.graphics.Bitmap

/**
 * 行帯の切り出し。**拡大はしない（等倍）。**
 *
 * 実測（1080×2410 の実キャプチャで、行帯を評価点の文字だけに絞った上で
 * 等倍・2倍・3倍・4倍を比べた）では、等倍が最も崩れず、2倍以上は
 * 文字の間隔が伸びて丸数字の判別が悪化した。行帯を絞る前の 2倍は
 * 行全体（アイコン・名前入り）を切っていたための妥協で、もう要らない。
 * 実機で足りなければこの定数だけ変える（`regions.json` の対象外）。
 */
object RowCropper {

    const val UPSCALE = 1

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
