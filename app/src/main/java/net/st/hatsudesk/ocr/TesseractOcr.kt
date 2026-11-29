package net.st.hatsudesk.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.IOException

/**
 * Tesseract の読み取り（`:app` のアダプタ。`:core` には入れない。ADR 0013）。
 *
 * キャプチャ PNG を `regions.json` の行帯で切り出し、行ごとに OCR する。
 * 呼び出し側でバックグラウンド（`Dispatchers.Default` 推奨）から呼ぶ。数秒かかる。
 *
 * 戻り値は行帯と1対1の生テキスト（読めなかった行は空文字のまま残す）。
 * 順位は呼び出し側が `firstRank + index` で付けるので、ここでは詰めない
 * （`:core` の [RankingOcr.parseRows][net.st.hatsudesk.core.parse.RankingOcr.parseRows]
 * と同じ約束）。
 */
object TesseractOcr {

    /**
     * @param filesDir 学習データの展開先（[TesseractDataSetup.ensureInstalled] が作る）。
     * @param image 読み取るキャプチャ PNG。
     * @param template 行帯の定義（[loadOrCreate] の出力）。
     *
     * テストでは叩かない（TessBaseAPI がネイティブを読むため）。
     */
    fun readRows(
        assets: android.content.res.AssetManager,
        filesDir: File,
        image: File,
        template: RegionTemplate,
    ): List<String> {
        val dataPath = TesseractDataSetup.ensureInstalled(assets, filesDir)
        return readRowsWithPath(dataPath, image, template)
    }

    private fun readRowsWithPath(dataPath: File, image: File, template: RegionTemplate): List<String> {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val source = BitmapFactory.decodeFile(image.absolutePath, options)
            ?: throw IOException("画像を読めません: ${image.name}")
        try {
            val api = TesseractDataSetup.newApi(dataPath)
            try {
                // 行帯はランキングの1行＝1テキスト行なので、行単位で読む。
                // ずれて2行入った帯はここでは救わない（regions.json を直す）。
                api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
                return template.rows.map { band ->
                    val rect = toPixelRect(band, source.width, source.height)
                        ?: return@map ""
                    val row = RowCropper.cropAndScale(source, rect)
                    try {
                        api.setImage(row)
                        api.utF8Text.orEmpty()
                    } finally {
                        api.clear()
                        row.recycle()
                    }
                }
            } finally {
                api.recycle()
            }
        } finally {
            source.recycle()
        }
    }
}
