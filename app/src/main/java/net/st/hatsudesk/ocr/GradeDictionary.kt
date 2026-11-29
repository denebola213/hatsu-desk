package net.st.hatsudesk.ocr

import android.graphics.Bitmap
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import net.st.hatsudesk.core.match.ArtMatch
import net.st.hatsudesk.core.match.ArtMatcher
import net.st.hatsudesk.core.match.ArtTemplate
import net.st.hatsudesk.core.match.ColorHistogram
import net.st.hatsudesk.core.match.PerceptualHash

/**
 * 評価グレードのアイコンの辞書。
 *
 * グレードは文字ではなくアイコンなので OCR では読めない（設計 §6.1）。行の左にある
 * アイコンを切り出し、pHash と色で既知のグレード（`S4` `SS+` など）と照合する。
 *
 * **アイコンの画像そのものは持たない。** 辞書に入れるのは 64bit のハッシュと
 * 48区分の色ヒストグラムだけで、数 KB。ゲームの絵をリポジトリにも APK にも入れない
 * という制約（Issue #30 §4）を、辞書の中身の側からも守る。
 *
 * 辞書は端末で育つ（`filesDir/cards/grades.json`）。照合で決まらなかったアイコンは
 * [unresolved] に残るだけで、勝手に名前を付けない（設計 §6「未知は未登録として残す」）。
 */
@Serializable
data class GradeTemplate(
    /** `S4` `SS+` `C++` など、[RankingOcr.GRADES][net.st.hatsudesk.core.parse.RankingOcr.GRADES] の語。 */
    val grade: String,
    /** pHash（64bit）。Long のまま JSON に書くと読めないので文字列にする。 */
    @SerialName("hash") val hashHex: String,
    /** 色ヒストグラム（[ColorHistogram.size] 個、合計 1）。無彩色のアイコンなら空。 */
    val histogram: List<Double> = emptyList(),
    /** 何枚のアイコンから作ったか。1 なら実測1点（照合の信頼度が低い）。 */
    val samples: Int = 1,
)

@Serializable
data class GradeDictionary(
    val version: Int = 1,
    val templates: List<GradeTemplate> = emptyList(),
)

/** 辞書のファイル名（`filesDir/cards/` の下）。 */
const val GRADE_DICTIONARY_FILE = "cards/grades.json"

internal val gradeJsonForTest = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

/** 1行のアイコンから取り出した特徴。 */
data class IconFeature(val hash: Long, val histogram: DoubleArray?) {
    fun toTemplate(grade: String): GradeTemplate = GradeTemplate(
        grade = grade,
        // 符号なしで書く（`toString(16)` は負の hash を "-1..." のように書き、
        // 読み側の `parseUnsignedLong` が NumberFormatException で落ちる）。
        hashHex = java.lang.Long.toUnsignedString(hash, 16),
        histogram = histogram?.toList() ?: emptyList(),
    )
}

/** アイコンの照合結果。[accepted] が非 null なら「読めた」。 */
data class GradeRead(
    val accepted: String?,
    val matches: List<ArtMatch>,
    val candidates: List<String>,
)

object GradeRecognizer {

    /**
     * [icon] の特徴を取る。ARGB の画素を取り出して `:core` に渡すだけで、
     * 計算はすべて `:core` 側（ADR 0007）。
     */
    fun feature(icon: Bitmap): IconFeature? {
        val w = icon.width
        val h = icon.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        icon.getPixels(pixels, 0, w, 0, 0, w, h)
        // 真っ黒（未取得・焼き付きで塗り潰された枠）は特徴を持たない
        if (pixels.all { (it and 0xFFFFFF) == 0 }) return null
        val luma = PerceptualHash.toLuma(pixels)
        return IconFeature(
            hash = PerceptualHash.hashImage(luma, w, h),
            histogram = ColorHistogram.of(pixels),
        )
    }

    /**
     * 辞書と照合する。候補は常に返し（確認画面で選び直せるように）、
     * 「読めた」と言えるのは十分に離れた1件だけ（[ArtMatcher.acceptSingle]）。
     */
    fun recognise(icon: Bitmap, dictionary: GradeDictionary): GradeRead? {
        val feature = feature(icon) ?: return null
        return recogniseWith(feature, dictionary)
    }

    /**
     * 特徴から照合する。`Bitmap` を経由しないので JVM のテストから叩ける
     * （[feature] だけが Android に依存する）。
     */
    fun recogniseWith(feature: IconFeature, dictionary: GradeDictionary): GradeRead {
        val templates = dictionary.templates.map { template ->
            ArtTemplate(
                id = template.grade,
                hash = hexToLong(template.hashHex),
                histogram = template.histogram.takeIf { it.size == ColorHistogram.size }?.toDoubleArray(),
            )
        }
        val matches = ArtMatcher.find(
            hash = feature.hash,
            histogram = feature.histogram,
            templates = templates,
            maxHits = PerceptualHash.SAME,
            limit = 3,
        )
        return GradeRead(
            accepted = ArtMatcher.acceptSingle(matches),
            matches = matches,
            candidates = matches.map { it.templateId },
        )
    }

    /** テスト用: [Bitmap] を通さずに特徴を作る（[feature] と同じ形）。 */
    internal fun featureOf(iconHash: Long, histogram: DoubleArray?): IconFeature =
        IconFeature(hash = iconHash, histogram = histogram)

    /** テスト用: 辞書を直接組み立てる（`hashHex` の往復を挟まない）。 */
    internal fun dictionaryOf(recogniser: List<Pair<String, Long>>): GradeDictionary =
        GradeDictionary(
            templates = recogniser.map { (grade, hash) ->
                GradeTemplate(grade, java.lang.Long.toUnsignedString(hash, 16))
            },
        )

    /**
     * 16進の文字列 → 64bit。**[符号なし]**で読む。
     *
     * `String.toLong(16)` は最上位ビットが立つと符号付きとして解釈できずに
     * 例外を投げる（`A000000000000000` など）。pHash の 64bit にはそのような値が
     * 普通に出るので、`java.lang.Long.parseUnsignedLong` を使う。
     */
    internal fun hexToLong(hex: String): Long = java.lang.Long.parseUnsignedLong(hex, 16)

    fun load(filesDir: File): GradeDictionary {
        val file = File(filesDir, GRADE_DICTIONARY_FILE)
        if (!file.exists()) return GradeDictionary()
        return runCatching {
            gradeJsonForTest.decodeFromString(GradeDictionary.serializer(), file.readText())
        }.getOrDefault(GradeDictionary())
    }

    fun save(filesDir: File, dictionary: GradeDictionary) {
        val file = File(filesDir, GRADE_DICTIONARY_FILE)
        file.parentFile?.mkdirs()
        file.writeText(gradeJsonForTest.encodeToString(GradeDictionary.serializer(), dictionary))
    }

    /**
     * 1件を辞書に足す。同じグレードが既にあれば、ハッシュを平均せず**代表を差し替える**
     * （pHash の平均は意味を持たない）。枚数だけ数える。
     */
    fun add(dictionary: GradeDictionary, feature: IconFeature, grade: String): GradeDictionary {
        val existing = dictionary.templates.firstOrNull { it.grade == grade }
        val template = feature.toTemplate(grade).copy(samples = (existing?.samples ?: 0) + 1)
        val others = dictionary.templates.filter { it.grade != grade }
        return dictionary.copy(templates = (others + template).sortedBy { it.grade })
    }
}
