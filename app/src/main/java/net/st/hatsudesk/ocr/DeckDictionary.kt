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
 * 編成アイコン（サポート・メモリー）の辞書。
 *
 * 画面B の編成10枠を照合する。枠の切り出し位置は [ScreenTemplate] の
 * `supports` / `memories`、照合に使う範囲は [SUPPORT_ROI] / [MEMORY_ROI]。
 *
 * **アイコンの画像そのものは持たない。** 辞書に入れるのは 64bit のハッシュと
 * 48区分の色ヒストグラムだけで、数 KB。ゲームの絵をリポジトリにも APK にも入れない
 * という制約（Issue #30 §4）を、辞書の中身の側からも守る。
 * 正解ラベルは管理ID（`SP_SSR_xxxx` 形式）で書く。カード名の文字列は入れない。
 *
 * 辞書は端末で育つ（`filesDir/cards/deck.json`）。照合で決まらなかった枠は
 * [DeckOutcome.UNREGISTERED] として枠番号付きで残り、勝手に名前を付けない。
 */
@Serializable
data class DeckTemplate(
    /** 管理ID（`SP_SSR_xxxx` 形式）。カード名の文字列は入れない。 */
    val id: String,
    /** pHash（64bit）。Long のまま JSON に書くと読めないので文字列にする。 */
    @SerialName("hash") val hashHex: String,
    /** 色ヒストグラム（[ColorHistogram.size] 個、合計 1）。無彩色なら空。 */
    val histogram: List<Double> = emptyList(),
    /** 何枚の ROI から作ったか。1 なら実測1点（照合の信頼度が低い）。 */
    val samples: Int = 1,
)

@Serializable
data class DeckDictionary(
    val version: Int = 1,
    val templates: List<DeckTemplate> = emptyList(),
)

/** 辞書のファイル名（`filesDir/cards/` の下）。 */
const val DECK_DICTIONARY_FILE = "cards/deck.json"

internal val deckJsonForTest = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

/** 1枠の ROI から取り出した特徴。 */
data class DeckFeature(val hash: Long, val histogram: DoubleArray?) {
    fun toTemplate(id: String): DeckTemplate = DeckTemplate(
        id = id,
        // 符号なしで書く（`toString(16)` は負の hash を "-1" のように書き、
        // 読み側の `parseUnsignedLong` が落ちる）。
        hashHex = java.lang.Long.toUnsignedString(hash, 16),
        histogram = histogram?.toList() ?: emptyList(),
    )
}

/** 1枠の照合結果。`accepted` が非 null なら「読めた」。 */
data class DeckRead(
    val accepted: String?,
    val matches: List<ArtMatch>,
    val candidates: List<String>,
)

/** 枠の確定状態。「未取得」とは断定しない（実例が未観測のため）。 */
enum class DeckOutcome {
    /** 辞書の1件に決まった。 */
    MATCHED,

    /** どれにも似ていない（空枠の可能性を含む。要確認）。 */
    UNREGISTERED,

    /**
     * 判定できない（白紙・単色などで特徴が取れない）。
     * 「未取得」とは名指ししない。確認画面には [UNDETERMINED_LABEL] で出す。
     */
    UNDETERMINED,
}

/** 確認画面に出す文言（「未取得」とは名指ししない）。 */
const val UNDETERMINED_LABEL = "判定できません"

/**
 * 確認画面に出す一行。読めなかった枠が無ければ null。
 *
 * 例: `判定できません: S3, M2`。新しい画面は作らず、既存の確認画面
 * （`OcrConfirmScreen`）がこの文字列をそのまま出す。
 */
fun undeterminedSlotsLine(results: List<DeckSlotResult>): String? {
    val names = results
        .filter { it.outcome == DeckOutcome.UNDETERMINED }
        .map { it.slot }
    return if (names.isEmpty()) null else "$UNDETERMINED_LABEL: ${names.joinToString(", ")}"
}

/** 未登録の枠の出し方（`undeterminedSlotsLine` の流儀。件数を添える）。 */
private const val UNREGISTERED_LABEL = "未登録"

/**
 * 編成の読み取りで未登録だった枠の一行。例: `未登録: S3, S5（2件）`。
 *
 * 枠IDと件数だけで、画像パス・ハッシュは出さない。保存済みの run を見るときは
 * [storedUnregisteredLine]（`run.unregistered` から同じ形を作る）。
 */
fun unregisteredSlotsLine(results: List<DeckSlotResult>): String? =
    unregisteredLine(results.filter { it.outcome == DeckOutcome.UNREGISTERED }.map { it.slot })

/**
 * 保存済みの `run.unregistered` から同じ一行を作る。キャプチャを消しても
 * 壊れない（画像パスを持たないため）。
 */
fun storedUnregisteredLine(slots: List<String>): String? = unregisteredLine(slots)

private fun unregisteredLine(names: List<String>): String? {
    if (names.isEmpty()) return null
    return "$UNREGISTERED_LABEL: ${names.joinToString(", ")}（${names.size}件）"
}

/** 1枠ぶんの読み取り結果。枠番号（S1..S6 / M1..M4）付き。 */
data class DeckSlotResult(
    val slot: String,
    val kind: DeckKind,
    val outcome: DeckOutcome,
    /** [DeckOutcome.MATCHED] のときだけ非 null（管理ID）。 */
    val matchedId: String? = null,
    /**
     * レンタル札の有無。true = 札あり、false = 札なし、null = 判定できない
     * （メモリー枠など、札の付かない枠も null）。
     */
    val rental: Boolean? = null,
)

/**
 * 白紙・単色の度合い。`pixels` は ARGB の画素列。
 *
 * - [whiteFraction]: 輝度 250 以上の画素の割合。白紙の枠はここが ~1 になる。
 * - [variance]: 輝度の分散。単色の枠はここが ~0 になる。
 */
data class BlankStats(val whiteFraction: Double, val variance: Double)

object DeckRecognizer {

    /**
     * 白とみなす輝度。実画面の埋まった枠の ROI は白率 0.08 未満だったので、
     * 0.90 という境は余裕がある（層3e の実測）。
     */
    const val WHITE_LUMA = 250

    /** 白率がこれ以上なら「白紙」として照合に回さない。 */
    const val BLANK_WHITE_FRACTION = 0.90

    /**
     * 分散がこれ以下なら「単色」として照合に回さない。
     * 実画面の埋まった枠の ROI は分散 1900 以上だった（層3e の実測）。
     */
    const val BLANK_MAX_VARIANCE = 100.0

    /**
     * レンタル札とみなす鮮ピンクの割合（[rentalBandFor] の帯の中）。
     * 実画面では S6 が 0.6 超、他の5枠が 0.00 だった（層3e の実測）。
     */
    const val RENTAL_MAGENTA_FRACTION = 0.15

    /**
     * [roi] の特徴を取る。ARGB の画素を取り出して `:core` に渡すだけで、
     * 計算はすべて `:core` 側（ADR 0007）。
     *
     * 白紙・単色の ROI は null（[DeckOutcome.UNDETERMINED] 相当）。
     * 中身は [featureFromPixels]。null 判定の分岐は [recogniseSlotFromFeature] で
     * JVM のテストから直接叩ける。
     */
    fun feature(roi: Bitmap): DeckFeature? {
        val w = roi.width
        val h = roi.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        roi.getPixels(pixels, 0, w, 0, 0, w, h)
        return featureFromPixels(pixels, w, h)
    }

    /**
     * 画素列から特徴を取る。`Bitmap` を通さないので JVM のテストで叩ける。
     * 白紙・単色なら null（[DeckOutcome.UNDETERMINED] 相当）。
     */
    fun featureFromPixels(pixels: IntArray, width: Int, height: Int): DeckFeature? {
        if (isBlank(pixels)) return null
        val luma = PerceptualHash.toLuma(pixels)
        return DeckFeature(
            hash = PerceptualHash.hashImage(luma, width, height),
            histogram = ColorHistogram.of(pixels),
        )
    }

    /** 白紙・単色か。空枠を既知カードと誤認しないための合格ライン。 */
    fun isBlank(pixels: IntArray): Boolean = isBlank(blankStats(pixels))

    /** [BlankStats] を数える（`Bitmap` を通さないので JVM テストで叩ける）。 */
    fun blankStats(pixels: IntArray): BlankStats {
        if (pixels.isEmpty()) return BlankStats(whiteFraction = 0.0, variance = 0.0)
        var white = 0
        var sum = 0L
        for (p in pixels) {
            val luma = (PerceptualHash.LUMA_R * ((p shr 16) and 0xFF) +
                PerceptualHash.LUMA_G * ((p shr 8) and 0xFF) +
                PerceptualHash.LUMA_B * (p and 0xFF)).toInt()
            if (luma >= WHITE_LUMA) white++
            sum += luma
        }
        val mean = sum.toDouble() / pixels.size
        var spread = 0.0
        for (p in pixels) {
            val luma = (PerceptualHash.LUMA_R * ((p shr 16) and 0xFF) +
                PerceptualHash.LUMA_G * ((p shr 8) and 0xFF) +
                PerceptualHash.LUMA_B * (p and 0xFF))
            val diff = luma - mean
            spread += diff * diff
        }
        return BlankStats(
            whiteFraction = white.toDouble() / pixels.size,
            variance = spread / pixels.size,
        )
    }

    fun isBlank(stats: BlankStats): Boolean =
        stats.whiteFraction >= BLANK_WHITE_FRACTION || stats.variance <= BLANK_MAX_VARIANCE

    /**
     * 札の帯（[rentalBandFor] で切り出した範囲）の鮮ピンクの割合。
     * S6 のレンタル札は (255,50,129) のピル型。`pixels` は ARGB の画素列。
     */
    fun rentalFraction(pixels: IntArray): Double {
        if (pixels.isEmpty()) return 0.0
        var magenta = 0
        for (p in pixels) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            if (r > 150 && b > 120 && g < 150 && (r - g) > 60) magenta++
        }
        return magenta.toDouble() / pixels.size
    }

    /** レンタル札があるか。帯が取れなければ null（unknown）。 */
    fun isRental(pixels: IntArray): Boolean = rentalFraction(pixels) > RENTAL_MAGENTA_FRACTION

    /**
     * カード1枚ぶんの [card] からレンタル札の有無を読む。
     * メモリー枠には札が付かない想定なので、サポート枠だけに使う。
     * 帯が切り出せなければ null。
     */
    fun rentalOf(card: Bitmap): Boolean? {
        val band = rentalBandFor(PixelRect(0, 0, card.width, card.height)) ?: return null
        if (band.width < 8 || band.height < 8) return null
        val cropped = runCatching {
            Bitmap.createBitmap(card, band.x, band.y, band.width, band.height)
        }.getOrNull() ?: return null
        try {
            val pixels = IntArray(cropped.width * cropped.height)
            cropped.getPixels(pixels, 0, cropped.width, 0, 0, cropped.width, cropped.height)
            return isRental(pixels)
        } finally {
            if (cropped !== card) cropped.recycle()
        }
    }

    /**
     * 1枠を照合する。白紙・単色なら照合に回さず [DeckOutcome.UNDETERMINED]。
     * 候補に届かない枠は「似た別カードに寄せず」[DeckOutcome.UNREGISTERED]。
     *
     * 中身は [recogniseSlotFromFeature]。白紙・単色の分岐は `Bitmap` なしで
     * JVM のテストから直接叩ける。
     */
    fun recogniseSlot(
        slot: DeckSlot,
        roi: Bitmap,
        dictionary: DeckDictionary,
        acceptWithin: Int = 4,
        minGap: Int = 3,
    ): DeckSlotResult = recogniseSlotFromFeature(
        slot = slot,
        feature = feature(roi),
        dictionary = dictionary,
        acceptWithin = acceptWithin,
        minGap = minGap,
    )

    /**
     * [recogniseSlot] の本体。`feature` が null（白紙・単色で特徴が取れない）
     * なら [DeckOutcome.UNDETERMINED]。`Bitmap` を通さないので JVM のテストで
     * 白・単色グレー・黒の画素列からこの分岐を直接実行できる。
     */
    fun recogniseSlotFromFeature(
        slot: DeckSlot,
        feature: DeckFeature?,
        dictionary: DeckDictionary,
        acceptWithin: Int = 4,
        minGap: Int = 3,
    ): DeckSlotResult {
        val read = feature?.let { recogniseWith(it, dictionary, acceptWithin, minGap) }
            ?: return DeckSlotResult(
                slot = slot.id,
                kind = slot.kind,
                outcome = DeckOutcome.UNDETERMINED,
            )
        return if (read.accepted != null) {
            DeckSlotResult(
                slot = slot.id,
                kind = slot.kind,
                outcome = DeckOutcome.MATCHED,
                matchedId = read.accepted,
            )
        } else {
            DeckSlotResult(
                slot = slot.id,
                kind = slot.kind,
                outcome = DeckOutcome.UNREGISTERED,
            )
        }
    }

    /**
     * 辞書と照合する。候補は常に返し（確認画面で選び直せるように）、
     * 「読めた」と言えるのは十分に離れた1件だけ（[ArtMatcher.acceptSingle]）。
     */
    fun recognise(roi: Bitmap, dictionary: DeckDictionary): DeckRead? {
        val feature = feature(roi) ?: return null
        return recogniseWith(feature, dictionary)
    }

    /**
     * 特徴から照合する。`Bitmap` を経由しないので JVM のテストで叩ける
     * （[feature] だけが Android に依存する）。
     */
    fun recogniseWith(
        feature: DeckFeature,
        dictionary: DeckDictionary,
        acceptWithin: Int = 4,
        minGap: Int = 3,
    ): DeckRead {
        val templates = dictionary.templates.map { template ->
            ArtTemplate(
                id = template.id,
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
        return DeckRead(
            accepted = ArtMatcher.acceptSingle(matches, acceptWithin, minGap),
            matches = matches,
            candidates = matches.map { it.templateId },
        )
    }

    /** テスト用: `Bitmap` を通さずに特徴を作る（[feature] と同じ形）。 */
    internal fun featureOf(deckHash: Long, histogram: DoubleArray?): DeckFeature =
        DeckFeature(hash = deckHash, histogram = histogram)

    /** テスト用: 辞書を直接組み立てる（`hashHex` の往復を挟まない）。符号なしで書く。 */
    internal fun dictionaryOf(entries: List<Pair<String, Long>>): DeckDictionary =
        DeckDictionary(templates = entries.map { (id, hash) ->
            DeckTemplate(id, java.lang.Long.toUnsignedString(hash, 16))
        })

    /**
     * 16進の文字列 → 64bit。**[符号なし]**で読む。
     *
     * `String.toLong(16)` は最上位ビットが立つと符号付きとして解釈できずに
     * 例外を投げる（`A000000000000000` など）。pHash の 64bit にはそのような値が
     * 普通に出るので、`java.lang.Long.parseUnsignedLong` を使う。
     */
    internal fun hexToLong(hex: String): Long = java.lang.Long.parseUnsignedLong(hex, 16)

    fun load(filesDir: File): DeckDictionary {
        val file = File(filesDir, DECK_DICTIONARY_FILE)
        if (!file.exists()) return DeckDictionary()
        return runCatching {
            deckJsonForTest.decodeFromString(DeckDictionary.serializer(), file.readText())
        }.getOrDefault(DeckDictionary())
    }

    fun save(filesDir: File, dictionary: DeckDictionary) {
        val file = File(filesDir, DECK_DICTIONARY_FILE)
        file.parentFile?.mkdirs()
        // 書き込み途中で落ちても辞書が半端にならないよう、一時ファイルに書いて
        // rename で置き換える（`:core` の `DocumentStore.writeAtomically` と同じ考え方）。
        val temp = File.createTempFile(".${file.name}.", ".tmp", file.parentFile)
        try {
            temp.writeText(deckJsonForTest.encodeToString(DeckDictionary.serializer(), dictionary))
            try {
                java.nio.file.Files.move(
                    temp.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                // temp と file は同一ディレクトリなので通常は起きないが、環境次第で落とさない。
                java.nio.file.Files.move(
                    temp.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            temp.delete()
        }
    }

    /**
     * 1件を足してそのまま保存する（辞書育成の本番経路）。同じ管理IDなら
     * [add] の規則で上書き（重複なし・`samples` 加算）してから書く。
     *
     * @return 保存した後の辞書（[add] の戻りと同じ）。
     */
    fun addAndSave(
        filesDir: File,
        dictionary: DeckDictionary,
        feature: DeckFeature,
        id: String,
    ): DeckDictionary {
        val next = add(dictionary, feature, id)
        save(filesDir, next)
        return next
    }

    /**
     * 1件を辞書に足す。同じ管理IDが既にあれば、ハッシュを平均せず**代表を差し替える**
     * （pHash の平均は意味を持たない）。枚数だけ数える。
     */
    fun add(dictionary: DeckDictionary, feature: DeckFeature, id: String): DeckDictionary {
        val existing = dictionary.templates.firstOrNull { it.id == id }
        val template = feature.toTemplate(id).copy(samples = (existing?.samples ?: 0) + 1)
        val others = dictionary.templates.filter { it.id != id }
        return dictionary.copy(templates = (others + template).sortedBy { it.id })
    }
}
