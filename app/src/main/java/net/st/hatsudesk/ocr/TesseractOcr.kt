package net.st.hatsudesk.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.IOException
import net.st.hatsudesk.core.parse.RowBandFinder
import net.st.hatsudesk.core.parse.WordBox

/**
 * Tesseract の読み取り（`:app` のアダプタ。`:core` には入れない。ADR 0013）。
 *
 * キャプチャ PNG から行帯を決め（設計 §6.1 の自動検出）、行ごとに OCR する。
 * 呼び出し側でバックグラウンド（`Dispatchers.Default` 推奨）から呼ぶ。数秒かかる。
 *
 * 行帯は2段で決める。
 * 1. `regions.json` の `autoDetect` が true なら、評価点の列を細く切って
 *    **1回だけ** OCR し、単語の箱から行の格子を決める（[RowBandFinder]）
 * 2. 検出できなければ `regions.json` の値をそのまま使う（逃げ道）
 */
object TesseractOcr {

    /**
     * 評価点の行に現れる文字だけ。丸数字（①〜⑨・⓪）と区切り、`pt`。
     * 実測でこの絞り込みが効く（[read] のコメント参照）。
     */
    internal const val EVAL_POINT_CHARS =
        "①②③④⑤⑥⑦⑧⑨⓪⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳0123456789,Ppt:"

    /**
     * 自動検出で OCR する帯を、`regions.json` の左右端からどれだけ広げるか（画像幅に対する比）。
     * 端末によって列の位置が少しずれても拾えるようにする。広げすぎるとカード絵の文字を拾う。
     */
    internal const val DETECT_MARGIN = 0.03

    /** 読み取りの結果。[autoDetected] が true なら [template] は画像から決めた行帯。 */
    data class OcrRead(
        val template: RegionTemplate,
        val autoDetected: Boolean,
        val texts: List<String>,
        /** 行ごとのグレード（読めなければ null）。[texts] と同じ長さ。 */
        val grades: List<GradeRead?> = List(texts.size) { null },
    )

    /**
     * @param filesDir 学習データの展開先（[TesseractDataSetup.ensureInstalled] が作る）。
     * @param image 読み取るキャプチャ PNG。
     * @param hint `regions.json` の定義（[loadOrCreate] の出力）。自動検出の手掛かりと逃げ道。
     *
     * テストでは叩かない（TessBaseAPI がネイティブを読むため）。
     */
    fun read(
        assets: android.content.res.AssetManager,
        filesDir: File,
        image: File,
        hint: RegionTemplate,
    ): OcrRead {
        val dataPath = TesseractDataSetup.ensureInstalled(assets, filesDir)
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val source = BitmapFactory.decodeFile(image.absolutePath, options)
            ?: throw IOException("画像を読めません: ${image.name}")
        try {
            val api = TesseractDataSetup.newApi(dataPath)
            try {
                // 評価点の行に現れる文字だけを候補にする。実測（同じ実画像の6行）で
                // 候補を絞ると 3/6 → 6/6 に改善した。絞らないと「⑥」が「3」や「う」、
                // 「⓪」が「0」や「。」に化ける。検出のパスでも同じ候補を使う。
                api.setVariable("tessedit_char_whitelist", EVAL_POINT_CHARS)
                val detected = if (hint.autoDetect) detectBands(api, source, hint) else null
                val template = detected ?: hint
                val texts = readRows(api, source, template)
                val grades = if (template.gradeBand != null) {
                    readGrades(source, template, GradeRecognizer.load(filesDir))
                } else {
                    List(texts.size) { null }
                }
                return OcrRead(
                    template = template,
                    autoDetected = detected != null,
                    texts = texts,
                    grades = grades,
                )
            } finally {
                api.recycle()
            }
        } finally {
            source.recycle()
        }
    }

    /**
     * 画像から行帯を決める。決まらなければ null（呼び出し側が `regions.json` に戻す）。
     *
     * 評価点の列だけを縦に切って PSM 6 で1回読み、単語の箱を [RowBandFinder] に渡す。
     * 列全体ではなく「評価点の列」に絞るのは、カード絵や名前の文字を拾わないため。
     */
    private fun detectBands(api: TessBaseAPI, source: Bitmap, hint: RegionTemplate): RegionTemplate? {
        val first = hint.rows.firstOrNull() ?: return null
        val left = ((first.x - DETECT_MARGIN) * source.width).toInt().coerceIn(0, source.width - 1)
        val right = ((first.x + first.width + DETECT_MARGIN) * source.width)
            .toInt().coerceIn(left + 1, source.width)
        if (right - left < 8 || source.height < 8) return null

        val strip = Bitmap.createBitmap(source, left, 0, right - left, source.height)
        val words: List<WordBox>
        try {
            // 縦に並んだ数字の列なので、行単位ではなくブロックとして読む
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)
            api.setImage(strip)
            // resultIterator は「認識後」の結果を返す。先に1回認識させる
            // （TessBaseAPI は getUTF8Text や meanConfidence で初めて認識する）。
            api.meanConfidence()
            words = collectWords(api, offsetX = left)
        } catch (error: RuntimeException) {
            return null
        } finally {
            strip.recycle()
        }
        val found = RowBandFinder.find(
            words = words,
            imageWidth = source.width,
            imageHeight = source.height,
            hint = bandHintFor(hint, source.width),
        ) ?: return null
        return templateFromDetected(hint, found.rows, source.width, source.height)
    }

    /** 認識結果の単語の箱を集める。座標は [offsetX] だけ元画像に戻す。 */
    private fun collectWords(api: TessBaseAPI, offsetX: Int): List<WordBox> {
        val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
        val iterator = api.resultIterator ?: return emptyList()
        val words = mutableListOf<WordBox>()
        try {
            iterator.begin()
            do {
                val text = iterator.getUTF8Text(level)?.trim().orEmpty()
                if (text.isEmpty()) continue
                val box = iterator.getBoundingBox(level)
                if (box == null || box.size < 4) continue
                words.add(
                    WordBox(
                        text = text,
                        left = box[0] + offsetX,
                        top = box[1],
                        right = box[2] + offsetX,
                        bottom = box[3],
                    ),
                )
            } while (iterator.next(level))
        } finally {
            iterator.delete()
        }
        return words
    }

    /**
     * 行ごとにグレードのアイコンを切り出して照合する。Tesseract は使わない。
     *
     * 辞書が空なら全行 null（まだ何も学んでいない）。行の数だけ切り出すが、
     * 1件あたりは 64×64 程度なので軽い。
     */
    private fun readGrades(
        source: Bitmap,
        template: RegionTemplate,
        dictionary: GradeDictionary,
    ): List<GradeRead?> = template.rows.map { band ->
        val row = toPixelRect(band, source.width, source.height)
        val rect = row?.let { gradeRectFor(template, it, source.width) }
        if (rect == null) {
            null
        } else {
            val icon = Bitmap.createBitmap(source, rect.x, rect.y, rect.width, rect.height)
            try {
                GradeRecognizer.recognise(icon, dictionary)
            } finally {
                icon.recycle()
            }
        }
    }

    /** 数字だけを読むときの候補。画面B のパラメータ・体力に使う。 */
    internal const val DIGITS_CHARS = "0123456789"

    /**
     * 帯を1つ切り出して数字として読む。連続した数字以外は捨てる。
     *
     * 画面B のパラメータは「1810」のような4桁の整数で、`+` や `pt` は付かない。
     * 読めなかった（数字が1つも無い）ときは null を返す。**0 で埋めない**のは、
     * 未取得と「0 という値」を取り違えないため。
     *
     * 拡大はしない（実測: 等倍が最も安定。2倍で `2883` が `52883` になる）。
     */
    fun readDigits(
        assets: android.content.res.AssetManager,
        filesDir: File,
        source: Bitmap,
        rect: PixelRect,
    ): Int? {
        if (rect.width < 8 || rect.height < 8) return null
        val dataPath = TesseractDataSetup.ensureInstalled(assets, filesDir)
        val api = TesseractDataSetup.newApi(dataPath)
        val crop = Bitmap.createBitmap(source, rect.x, rect.y, rect.width, rect.height)
        return try {
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
            api.setVariable("tessedit_char_whitelist", DIGITS_CHARS)
            api.setImage(crop)
            val text = api.utF8Text.orEmpty()
            val digits = text.filter { it in '0'..'9' }
            if (digits.isEmpty()) null else digits.toIntOrNull()
        } catch (error: RuntimeException) {
            null
        } finally {
            api.clear()
            crop.recycle()
        }
    }

    /**
     * 日本語の帯を1行として読む。サポートカード詳細の帯用。
     *
     * 層2 の CLI 実測（`jpn` fast、PSM 7・2倍・前処理なし）と同じ条件にする。
     * 読めなかった（空）ときは空文字を返す。**null にしない**のは、
     * 帯の位置（何番目の帯か）を呼び出し側で保つため。詰める・捨てる判断は
     * [CardDetailParser][net.st.hatsudesk.core.parse.CardDetailParser] の側に寄せる。
     */
    fun readTextLine(
        assets: android.content.res.AssetManager,
        filesDir: File,
        source: Bitmap,
        rect: PixelRect,
    ): String {
        if (rect.width < 8 || rect.height < 8) return ""
        val dataPath = TesseractDataSetup.ensureInstalled(assets, filesDir)
        val api = TesseractDataSetup.newApi(dataPath)
        return try {
            readBand(api, source, rect, TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
        } catch (error: RuntimeException) {
            ""
        } finally {
            api.recycle()
        }
    }

    /**
     * 日本語のセルをブロックとして読む。1セルが複数行に割れる帯用
     * （M3-1 のアビリティ6セル。層2 の実測では PSM 6・2倍で読めた）。
     * 行は改行で区切って返す。失敗・空読みは空文字。
     */
    fun readTextBlock(
        assets: android.content.res.AssetManager,
        filesDir: File,
        source: Bitmap,
        rect: PixelRect,
    ): String {
        if (rect.width < 8 || rect.height < 8) return ""
        val dataPath = TesseractDataSetup.ensureInstalled(assets, filesDir)
        val api = TesseractDataSetup.newApi(dataPath)
        return try {
            readBand(api, source, rect, TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)
        } catch (error: RuntimeException) {
            ""
        } finally {
            api.recycle()
        }
    }

    /**
     * 帯を切り出して2倍に拡大し、[mode] で読む。[readTextLine] / [readTextBlock] と
     * [readCardDetail][net.st.hatsudesk.ocr.readCardDetail] の共通本体。
     * 後者は1枚で10帯読むので、API 初期化を使い回すためこちらを直接使う。
     */
    internal fun readBand(
        api: TessBaseAPI,
        source: Bitmap,
        rect: PixelRect,
        mode: Int,
    ): String {
        val crop = Bitmap.createBitmap(source, rect.x, rect.y, rect.width, rect.height)
        val scaled = Bitmap.createScaledBitmap(crop, rect.width * 2, rect.height * 2, true)
        crop.recycle()
        try {
            api.setPageSegMode(mode)
            api.setImage(scaled)
            return api.utF8Text.orEmpty()
        } finally {
            api.clear()
            scaled.recycle()
        }
    }

    /**
     * 行帯ごとに読み取る。戻り値は行帯と1対1の生テキスト（読めなかった行は空文字のまま残す）。
     * 順位は呼び出し側が `firstRank + index` で付けるので、ここでは詰めない
     * （`:core` の [RankingOcr.parseRows][net.st.hatsudesk.core.parse.RankingOcr.parseRows]
     * と同じ約束）。
     */
    private fun readRows(api: TessBaseAPI, source: Bitmap, template: RegionTemplate): List<String> {
        // 行帯はランキングの1行＝1テキスト行なので、行単位で読む。
        // ずれて2行入った帯はここでは救わない（regions.json か検出を直す）。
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
    }
}
