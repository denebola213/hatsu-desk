package net.st.hatsudesk.ocr

import android.content.res.AssetManager
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Tesseract の学習データの配置（`:app` のアダプタ。`:core` には入れない。ADR 0013）。
 *
 * APK に同梱した `assets/tessdata/jpn.traineddata` を、Tesseract が読める
 * アプリ固有領域（`filesDir/tessdata/`）へ初回に展開する。録画・保存の経路には触らない。
 */
object TesseractDataSetup {

    const val ASSET_DIR = "tessdata"
    const val LANGUAGE = "jpn"

    /**
     * tessdata_fast の `jpn.traineddata`（ADR 0013）。
     * APK の assets と展開後の `filesDir/tessdata/` の両方でこの値であること。
     */
    const val JPN_SHA256 = "1f5de9236d2e85f5fdf4b3c500f2d4926f8d9449f28f5394472d9e8d83b91b4d"

    /** 展開先。`TessBaseAPI.init()` に渡す dataPath（配下に `tessdata/` を持つ）。 */
    fun tessDir(filesDir: File): File = File(filesDir, "tessdata")

    /** Android の入口。[AssetManager] から読む以外は純粋な [ensureInstalled] に寄せる。 */
    fun ensureInstalled(assets: AssetManager, filesDir: File): File =
        ensureInstalled(
            openAsset = { name -> assets.open("$ASSET_DIR/$name") },
            filesDir = filesDir,
        )

    /**
     * JVM テストで回せる本体。[AssetManager] を触らない。
     *
     * 未展開・または中身が壊れていれば（SHA-256 不一致）assets から書き直す。
     * 書き直した後も SHA-256 を確かめ、違えば例外にする（壊れた学習データで黙って読まない）。
     *
     * @return init() に渡せる dataPath（[tessDir] と同じ）。
     */
    fun ensureInstalled(openAsset: (String) -> InputStream, filesDir: File): File {
        val dir = tessDir(filesDir).apply { mkdirs() }
        val out = File(dir, "$LANGUAGE.traineddata")
        if (needsCopy(out)) {
            openAsset("$LANGUAGE.traineddata").use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
            val actual = sha256Hex(out.readBytes())
            check(actual == JPN_SHA256) { "学習データが壊れています (sha256=$actual)" }
        }
        return filesDir
    }

    /** 未展開、または中身が期待の SHA-256 と違えばコピーが必要。読めないファイルも書き直す。 */
    fun needsCopy(out: File): Boolean {
        if (!out.exists()) return true
        val actual = runCatching { sha256Hex(out.readBytes()) }.getOrNull() ?: return true
        return actual != JPN_SHA256
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** 初期化済みの TessBaseAPI を作る。重いので呼び出し側で使い回すこと。 */
    fun newApi(dataPath: File, language: String = LANGUAGE): TessBaseAPI =
        TessBaseAPI().also {
            check(it.init(dataPath.absolutePath, language)) {
                "Tesseract の初期化に失敗: $dataPath ($language)"
            }
        }
}
