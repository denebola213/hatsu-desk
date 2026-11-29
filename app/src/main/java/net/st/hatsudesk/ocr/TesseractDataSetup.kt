package net.st.hatsudesk.ocr

import android.content.res.AssetManager
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/**
 * spike/tesseract-size 用の小さなドライバ。
 *
 * APK に同梱した `assets/tessdata/` 内の学習データを、Tesseract が読める
 * アプリ固有領域（`filesDir/tessdata/`）へ書き出す。録画・保存の経路には触らない。
 */
object TesseractDataSetup {

    const val ASSET_DIR = "tessdata"
    const val LANGUAGE = "jpn"

    /** 展開先。TessBaseAPI.init() に渡す dataPath（配下に `tessdata/` を持つ）。 */
    fun tessDir(filesDir: File): File = File(filesDir, "tessdata")

    /**
     * 未展開の学習データがあれば assets からコピーする。
     * @return init() に渡せる dataPath（[tessDir] と同じ）。
     */
    fun ensureInstalled(assets: AssetManager, filesDir: File): File {
        val dir = tessDir(filesDir).apply { mkdirs() }
        for (name in assets.list(ASSET_DIR).orEmpty()) {
            val out = File(dir, name)
            if (!out.exists()) {
                assets.open("$ASSET_DIR/$name").use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        return filesDir
    }

    /** 初期化済みの TessBaseAPI を作る。重いので呼び出し側で使い回すこと。 */
    fun newApi(dataPath: File, language: String = LANGUAGE): TessBaseAPI =
        TessBaseAPI().also {
            check(it.init(dataPath.absolutePath, language)) {
                "Tesseract の初期化に失敗: $dataPath ($language)"
            }
        }
}
