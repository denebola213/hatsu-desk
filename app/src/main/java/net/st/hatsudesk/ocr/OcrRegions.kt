package net.st.hatsudesk.ocr

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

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
)

/** Bitmap に依存しない画素矩形。切り出し位置の計算は JVM テストで確かめる。 */
data class PixelRect(val x: Int, val y: Int, val width: Int, val height: Int)

/** 読み込んだ定義と、それが既定値かどうか（画面の案内に使う）。 */
data class LoadedTemplate(val template: RegionTemplate, val fromDefaults: Boolean)

private val regionsJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
}

const val REGIONS_FILE_NAME = "regions.json"

fun regionsFile(filesDir: File): File = File(filesDir, REGIONS_FILE_NAME)

/**
 * `filesDir/regions.json` の既定値。1080×2410 を基準にした6行。
 *
 * 実機で合わせるための出発点で、確定した正解ではない。行帯はランキングの
 * 1行（順位・評価点の帯）を覆う想定で、左右に少し余白を取っている。
 * 読みがずれたら JSON の数値を直接直す（APK の作り直しは要らない）。
 */
fun defaultTemplate(): RegionTemplate {
    // 実機（1080×2410 の実キャプチャ、20261129-112919-468.png）で測った値。
    // 評価点の文字列だけを含む帯にしてある（行全体を切るとアイコンや名前が混ざり、
    // 読み取りが崩れる）。文字の上端は 1161 から 216px 間隔、高さは約 62px。
    val x = 548.0 / 1080
    val width = 264.0 / 1080
    val height = 62.0 / 2410
    val tops = intArrayOf(1153, 1375, 1591, 1807, 2022, 2238)
    val rows = tops.map { top -> RowBand(x = x, y = top / 2410.0, width = width, height = height) }
    return RegionTemplate(screen = "A", firstRank = 1, rows = rows)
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
