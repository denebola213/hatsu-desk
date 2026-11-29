package net.st.hatsudesk.ocr

import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import net.st.hatsudesk.core.parse.BandHint
import net.st.hatsudesk.core.parse.BandRect

/** 実測テンプレートの基準画面。`regions.json` の既定値もここから作る。 */
const val REFERENCE_WIDTH = 1080
const val REFERENCE_HEIGHT = 2410.0
const val REFERENCE_ROW_HEIGHT = 62.0

/** 行の間隔（基準画面での実測値）。 */
const val REFERENCE_PITCH = 216.0

/**
 * 読み取り行帯の矩形。画像の幅・高さに対する割合 (0..1) で持つ。
 *
 * 割合にしているのは、キャプチャの画素数が端末（投影開始時の画面サイズ）で変わるため。
 * 絶対画素で書くと 1080×2410 以外の端末でずれる。基準にした画面サイズは
 * [RegionTemplate.referenceWidth] / [RegionTemplate.referenceHeight] に残す（来歴用）。
 */
@Serializable
data class RowBand(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
)

/**
 * 画面A（ランキング一覧）の読み取り領域。`filesDir/regions.json` の中身。
 *
 * - [firstRank]: rows[0] が何位か。2ページ目以降を読むときはここをずらす。
 * - [rows]: 上から順の行帯。件数が「何行か」になる。順位は `firstRank + index`。
 * - [autoDetect]: true なら実行時に画像から行帯を決める（設計 §6.1）。[rows] は
 *   その手掛かり（ピッチ・高さ・左右端）と、検出に失敗したときの逃げ道に使う。
 *   false にすると [rows] をそのまま使う。
 * - [gradeBand]: 評価グレードのアイコンの帯（x・幅は画像比）。行の高さに対する
 *   割合で縦位置を持つので、行帯を検出で決めてもアイコンの位置が付いてくる。
 *   null なら「アイコンを読まない」（グレードは不明のまま）。
 *
 * **APK には焼き込まない。** アプリが既定値を持ち、無ければ書く。
 * この JSON を書き換えると読み取り位置が変わる。
 */
@Serializable
data class RegionTemplate(
    val screen: String = "A",
    val firstRank: Int = 1,
    val rows: List<RowBand> = emptyList(),
    val referenceWidth: Int = 1080,
    val referenceHeight: Int = 2410,
    val autoDetect: Boolean = true,
    val gradeBand: GradeBand? = null,
)

/**
 * グレードのアイコンの帯。
 *
 * [x] と [width] は画像の幅に対する比。[top] は**行帯の上端から**の、
 * 行の高さに対する比（[height] も同じ単位）。行の位置が検出でずれても、
 * アイコンは行に対して同じ位置にあるという前提をここに置く。
 *
 * 実測の 1080×2410 では、グレードのアイコンは評価点の左（順位の右）にあり、
 * 評価点の文字（高さ約 45px）と同じ高さに収まっている。既定値はその中心を
 * 覆う小さな箱で、アイコンの絵柄の差だけを見る（余白を入れすぎると行の地の
 * 色や名前の一部が混ざり、照合が鈍る）。
 */
@Serializable
data class GradeBand(
    val x: Double,
    val top: Double,
    val width: Double,
    val height: Double,
)

/** Bitmap に依存しない画素矩形。切り出し位置の計算は JVM テストで確かめる。 */
data class PixelRect(val x: Int, val y: Int, val width: Int, val height: Int)

/** 読み込んだ定義と、それが既定値かどうか（画面の案内に使う）。 */
data class LoadedTemplate(val template: RegionTemplate, val fromDefaults: Boolean)

private val regionsJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    // 既定値も書く。`autoDetect` のように「あとから端末で切り替える前提」の項目が
    // ファイルに出てこないと、切り替え口があることが分からない。
    encodeDefaults = true
}

const val REGIONS_FILE_NAME = "regions.json"

fun regionsFile(filesDir: File): File = File(filesDir, REGIONS_FILE_NAME)

/**
 * `filesDir/regions.json` の既定値。1080×2410 を基準にした6行。
 *
 * 実機で合わせるための出発点で、確定した正解ではない。行帯はランキングの
 * 1行（順位・評価点の帯）を覆う想定で、左右に少し余白を取っている。
 * 読みがずれたら JSON の数値を直接直す（APK の作り直しは要らない）。
 * 自動検出が外れたときはこの値がそのまま使われる。
 */
fun defaultTemplate(): RegionTemplate {
    // 実機（1080×2410 の実キャプチャ、20261129-112919-468.png）で測った値。
    // 評価点の文字列だけを含む帯にしてある（行全体を切るとアイコンや名前が混ざり、
    // 読み取りが崩れる）。文字の上端は 1161 から 216px 間隔、高さは約 62px。
    val x = 548.0 / REFERENCE_WIDTH
    val width = 264.0 / REFERENCE_WIDTH
    val height = REFERENCE_ROW_HEIGHT / REFERENCE_HEIGHT
    val tops = intArrayOf(1153, 1375, 1591, 1807, 2022, 2238)
    val rows = tops.map { top -> RowBand(x = x, y = top / REFERENCE_HEIGHT, width = width, height = height) }
    return RegionTemplate(
        screen = "A",
        firstRank = 1,
        rows = rows,
        // 評価点の帯のすぐ左にグレードのアイコンがある、という想定の初期値。
        // 行の高さ × 0.9 の正方形を、行の上端から 5% 下に置く。
        // 実機でアイコンを含むキャプチャが撮れたら、この値を測り直す。
        gradeBand = GradeBand(
            x = 470.0 / REFERENCE_WIDTH,
            top = 0.05,
            width = 72.0 / REFERENCE_WIDTH,
            height = (REFERENCE_ROW_HEIGHT * 0.9) / REFERENCE_ROW_HEIGHT,
        ),
    )
}

/**
 * グレードのアイコンの帯を、1行ぶんの画素矩形にする。
 *
 * [row] は検出済み（または `regions.json` の）行帯の画素矩形。縦位置を**行に対する
 * 割合**で持っているので、行が検出で動いてもアイコンが付いてくる。
 * 有効な [GradeBand] が無ければ null（グレードは読まない）。
 */
fun gradeRectFor(template: RegionTemplate, row: PixelRect, imageWidth: Int): PixelRect? {
    val band = template.gradeBand ?: return null
    if (imageWidth <= 0 || row.width <= 0 || row.height <= 0) return null
    val x = (band.x * imageWidth).toInt().coerceIn(0, imageWidth - 1)
    val right = ((band.x + band.width) * imageWidth).toInt().coerceIn(x + 1, imageWidth)
    val top = (row.y + band.top * row.height).toInt().coerceIn(0, row.y + row.height - 1)
    val bottom = (row.y + (band.top + band.height) * row.height)
        .toInt()
        .coerceIn(top + 1, row.y + row.height)
    if (right - x < 8 || bottom - top < 8) return null
    return PixelRect(x = x, y = top, width = right - x, height = bottom - top)
}

/**
 * 行帯の自動検出の手掛かり（設計 §6.1）。`regions.json` の基準画面から、
 * **画像の幅比**で拡大したピッチと高さを返す。
 *
 * ゲームの UI は dp 単位で組まれているので、幅が同じなら画素も同じになる。
 * 縦横比が変わっても1行の高さと間隔は変わらない、という前提をここに置く。
 * 外れたら [RowBandFinder][net.st.hatsudesk.core.parse.RowBandFinder] が
 * 格子に乗らず null を返し、`regions.json` の手動値に戻る。
 */
fun bandHintFor(template: RegionTemplate, imageWidth: Int): BandHint {
    val referenceWidth = template.referenceWidth.takeIf { it > 0 } ?: REFERENCE_WIDTH
    val referenceHeight = (template.referenceHeight.takeIf { it > 0 } ?: REFERENCE_HEIGHT.toInt()).toDouble()
    val scale = imageWidth.toDouble() / referenceWidth
    val rows = template.rows
    val rowHeight = (rows.firstOrNull()?.height ?: (REFERENCE_ROW_HEIGHT / referenceHeight)) *
        referenceHeight * scale
    val pitch = if (rows.size >= 2) {
        (rows[1].y - rows[0].y) * referenceHeight * scale
    } else {
        REFERENCE_PITCH * scale
    }
    return BandHint(
        rowHeight = max(1, rowHeight.roundToInt()),
        pitch = max(1, pitch.roundToInt()),
        rowCount = rows.size.coerceAtLeast(1),
    )
}

/**
 * 検出した画素矩形を、画面サイズに対する比率の [RegionTemplate] に戻す。
 * [hint] の `screen` と `firstRank` は引き継ぐ（検出は位置だけを決める）。
 */
fun templateFromDetected(
    hint: RegionTemplate,
    rows: List<BandRect>,
    imageWidth: Int,
    imageHeight: Int,
): RegionTemplate? {
    if (imageWidth <= 0 || imageHeight <= 0 || rows.isEmpty()) return null
    val w = imageWidth.toDouble()
    val h = imageHeight.toDouble()
    return hint.copy(
        rows = rows.map { rect ->
            RowBand(
                x = rect.x / w,
                y = rect.y / h,
                width = rect.width / w,
                height = rect.height / h,
            )
        },
    )
}

/**
 * 行帯を画素矩形にする。画像の外にはみ出したら中に収める。
 *
 * 幅・高さは最低 1px を確保する（`coerceIn` の下限が `x + 1` / `y + 1`）ので、
 * ここが null を返すのは画像サイズが 0 以下のときだけ。潰れた帯は
 * 「読まない」のではなく「1px で読む」になる。帯が小さすぎる場合は
 * `regions.json` を直す前提（設計 §6.1）。
 */
fun toPixelRect(band: RowBand, imageWidth: Int, imageHeight: Int): PixelRect? {
    if (imageWidth <= 0 || imageHeight <= 0) return null
    val x = (band.x * imageWidth).toInt().coerceIn(0, imageWidth - 1)
    val y = (band.y * imageHeight).toInt().coerceIn(0, imageHeight - 1)
    val right = ((band.x + band.width) * imageWidth).toInt().coerceIn(x + 1, imageWidth)
    val bottom = ((band.y + band.height) * imageHeight).toInt().coerceIn(y + 1, imageHeight)
    return PixelRect(x = x, y = y, width = right - x, height = bottom - y)
}

/**
 * 定義を読む。無ければ既定値を書いて返す。
 * 壊れていて読めないときは既定値を返し、ファイルは残す（利用者が直した値を消さない）。
 */
fun loadOrCreate(filesDir: File): LoadedTemplate {
    val file = regionsFile(filesDir)
    if (!file.exists()) {
        val defaults = defaultTemplate()
        file.writeText(regionsJson.encodeToString(RegionTemplate.serializer(), defaults))
        return LoadedTemplate(template = defaults, fromDefaults = true)
    }
    val parsed = runCatching {
        regionsJson.decodeFromString(RegionTemplate.serializer(), file.readText())
    }.getOrNull()
    if (parsed == null || parsed.rows.isEmpty() || parsed.firstRank < 1) {
        return LoadedTemplate(template = defaultTemplate(), fromDefaults = true)
    }
    return LoadedTemplate(template = parsed, fromDefaults = false)
}
