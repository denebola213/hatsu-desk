package net.st.hatsudesk.ocr

import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import net.st.hatsudesk.core.parse.BandHint
import net.st.hatsudesk.core.parse.BandRect
import net.st.hatsudesk.core.parse.CardDetail
import net.st.hatsudesk.core.parse.CardDetailParser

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
    val x = (band.x * imageWidth).roundToInt().coerceIn(0, imageWidth - 1)
    val y = (band.y * imageHeight).roundToInt().coerceIn(0, imageHeight - 1)
    val right = ((band.x + band.width) * imageWidth).roundToInt().coerceIn(x + 1, imageWidth)
    val bottom = ((band.y + band.height) * imageHeight).roundToInt().coerceIn(y + 1, imageHeight)
    return PixelRect(x = x, y = y, width = right - x, height = bottom - y)
}

/**
 * 画面B（プロデュース履歴の詳細）の読み取り領域。
 *
 * 実測は 1080×2340 の実キャプチャ `学マス_ランキング詳細画面.jpg`（2026-11-29）。
 * 画面A とは縦横比が違う（2410 ではなく 2340）ので、[RegionTemplate] とは別に持つ。
 *
 * - [params]: Vo / Da / Vi の**数値**を読む帯。順に左から並ぶ。
 * - [hp]: 体力の数値。
 * - [total]: チャレンジPアイテムの合計（`+90`）。読めなければ null でよい。
 * - [supports]: 編成サポート6枠（順に S1..S6）。2列×3行、全枠 288×162。
 * - [memories]: 編成メモリー4枠（順に M1..M4）。縦1列、全枠 227×128。
 *
 * 帯は 1080×2340 の比率で持つ。画面B は 1 枚撮れば足りる（スクロールしない位置に
 * パラメータと体力がある）ので、画面A のような自動検出は持たない。
 */
@Serializable
data class ScreenTemplate(
    val screen: String = "B",
    val referenceWidth: Int = 1080,
    val referenceHeight: Int = 2340,
    val params: List<RowBand> = emptyList(),
    val hp: RowBand? = null,
    val total: RowBand? = null,
    val supports: List<RowBand> = emptyList(),
    val memories: List<RowBand> = emptyList(),
)

/** 画面B の読み取り結果。読めなかった値は null（0 で埋めない）。 */
data class ScreenRead(
    val vo: Int? = null,
    val da: Int? = null,
    val vi: Int? = null,
    val hp: Int? = null,
    val total: Int? = null,
    /** 読めた帯の数。未取得の検出（画面B で何が取れたか）に使う。 */
    val readCount: Int = listOf(vo, da, vi, hp).count { it != null },
)

/**
 * 画面B の既定値。実画面 1080×2340 で測った画素を比率にしたもの。
 *
 * パラメータの文字の高さは約 34px、数字4桁で幅 91px。左右に 20px の余白を取ると
 * **等倍で 4 値とも読める**（拡大すると `2883` が `52883` になる）。
 */
fun defaultScreenTemplate(): ScreenTemplate {
    fun band(x: Int, y: Int, w: Int, h: Int) = RowBand(
        x = x.toDouble() / 1080,
        y = y.toDouble() / 2340,
        width = w.toDouble() / 1080,
        height = h.toDouble() / 2340,
    )
    return ScreenTemplate(
        params = listOf(
            // 数字だけを包む。左右の列が背景（白）になるまで外へ広げてある（実測: 端の濃い画素 0%）。
            // 左隣のランクアイコン（S+ / SS+ / S）と、上の色文字（ボーカル等）を巻き込まないこと。
            // #40 の 520..720 は「SS+」の「+」「S」を抱え、Tesseract が 2883 を 52883 と読んだ。
            band(332, 772, 129, 40), // Vo: 1810（桁は x 341..450。「0」は 427..450）
            band(541, 772, 119, 40), // Da: 2883（桁は x 546..654）
            band(751, 772, 120, 40), // Vi: 1740（桁は x 756..865）
        ),
        hp = band(940, 795, 120, 46), // 38
        total = band(640, 1100, 220, 60), // 合計 +90（未実測、要調整）
        // 編成サポート6枠。Issue #41 の実測（1080×2340 の画素）。
        // 2列×3行、全枠 288×162。順に S1..S6。
        supports = listOf(
            band(88, 1050, 288, 162), // S1（1行1列）
            band(392, 1050, 288, 162), // S2（1行2列）
            band(88, 1232, 288, 162), // S3（2行1列）
            band(392, 1232, 288, 162), // S4（2行2列）
            band(88, 1414, 288, 162), // S5（3行1列）
            band(392, 1414, 288, 162), // S6（3行2列、レンタル札あり）
        ),
        // 編成メモリー4枠。Issue #41 の実測。縦1列、全枠 227×128。順に M1..M4。
        memories = listOf(
            band(763, 1049, 227, 128), // M1
            band(763, 1182, 227, 128), // M2
            band(763, 1314, 227, 128), // M3
            band(763, 1446, 227, 128), // M4
        ),
    )
}


/**
 * 照合 ROI の比（カード矩形に対する割合）。Issue #41 の実測。
 *
 * Lv の文字・タイプ円・虹帯を避け、カード内側の上部中央だけを切り出す。
 * 顔の切り出しはしない（顔位置はカードごとに違うため）。
 *
 * レンタル札は避けていない。設計案は「札は ROI の外」だったが、実測では
 * S6 の ROI に札が約3割混入する（ADR 0020）。札を避けて ROI を狭めると
 * S6 だけ切り出し範囲が変わり、他の5枠とハッシュを比べる意味が壊れるので、
 * 重なりを受け入れ、札の有無は枠の属性（`rentalOf`）として別途読む。
 */
val SUPPORT_ROI = RowBand(x = 0.10, y = 0.02, width = 0.80, height = 0.58)

/**
 * サポート枠の Lv 表示帯（カード矩形に対する割合）。実測で `Lv 60`＋特訓花4 は
 * 左下の y 0.52..0.91 にある。
 *
 * [SUPPORT_ROI] は下端 y 0.60 なので、**Lv 帯の上端 0.52 と 0.08 ぶん重なる**。
 * 重なりは意図的に認めている。Lv の文字は左寄り（カード内 x 0.0..0.45 程度）で、
 * ROI の照合に効くのは上部の絵柄であり、実測でも同じカードの距離 1〜3bit・
 * 別カード 13bit 以上が保てている（層3e）。
 *
 * この定数は「重なりがあること」を機械で見えるようにするために置いてある。
 * ROI を狭めると絵柄の情報が減り、広げると Lv が入る。触るときは層3e の
 * 自己一致距離を測り直すこと。
 */
val SUPPORT_LEVEL_BAND = RowBand(x = 0.0, y = 0.52, width = 0.77, height = 0.39)

/**
 * メモリー照合 ROI の第一候補（カード矩形に対する割合）。下段のスキル3連
 * （x 0.48..0.96、y 0.80..0.97）だけを見る。レベル・限界突破で変わらないのは
 * ここだけ。ただし同一スキル3連の別カードは区別できない（実測で確認）。
 */
val MEMORY_ROI = RowBand(x = 0.48, y = 0.80, width = 0.48, height = 0.17)

/**
 * レンタル札の検出帯（カード矩形に対する割合）。Issue #41 の実測では S6 の
 * 右上に鮮ピンク（255,50,129）のピル札が x 512..679・y 1414..1459 にある。
 * カード内で言うと x 0.42..1.0、y 0.0..0.28。余裕を見て y は 0.30 まで取る。
 */
val RENTAL_BAND = RowBand(x = 0.43, y = 0.0, width = 0.57, height = 0.30)

/** 編成枠の種別。 */
enum class DeckKind { SUPPORT, MEMORY }

/** 編成の1枠。照合の単位。 */
data class DeckSlot(val id: String, val kind: DeckKind, val rect: PixelRect)

/**
 * カード矩形の中から [roi] の割合で矩形を切り出す。カードの外には出ない。
 *
 * 幅・高さは最低 1px を確保する。null を返すのはカード自体が潰れているときだけ。
 */
fun roiRectFor(card: PixelRect, roi: RowBand): PixelRect? {
    if (card.width <= 0 || card.height <= 0) return null
    val x = card.x + (roi.x * card.width).toInt()
    val y = card.y + (roi.y * card.height).toInt()
    val right = card.x + ((roi.x + roi.width) * card.width).toInt()
    val bottom = card.y + ((roi.y + roi.height) * card.height).toInt()
    val clampedX = x.coerceIn(card.x, card.x + card.width - 1)
    val clampedY = y.coerceIn(card.y, card.y + card.height - 1)
    val clampedRight = right.coerceIn(clampedX + 1, card.x + card.width)
    val clampedBottom = bottom.coerceIn(clampedY + 1, card.y + card.height)
    return PixelRect(x = clampedX, y = clampedY, width = clampedRight - clampedX, height = clampedBottom - clampedY)
}

/** サポート枠の照合 ROI。 */
fun supportRoiFor(card: PixelRect): PixelRect? = roiRectFor(card, SUPPORT_ROI)

/** メモリー枠の照合 ROI（スキル3連）。 */
fun memoryRoiFor(card: PixelRect): PixelRect? = roiRectFor(card, MEMORY_ROI)

/** レンタル札の検出帯。 */
fun rentalBandFor(card: PixelRect): PixelRect? = roiRectFor(card, RENTAL_BAND)

/**
 * テンプレートの編成10枠を画素矩形にする。順に S1..S6、M1..M4。
 *
 * 画面外にはみ出す帯は [toPixelRect] が中に収める。画像サイズが 0 以下なら空。
 */
fun deckSlots(template: ScreenTemplate, imageWidth: Int, imageHeight: Int): List<DeckSlot> {
    if (imageWidth <= 0 || imageHeight <= 0) return emptyList()
    val supports = template.supports.mapIndexedNotNull { index, band ->
        toPixelRect(band, imageWidth, imageHeight)?.let { rect ->
            DeckSlot(id = "S${index + 1}", kind = DeckKind.SUPPORT, rect = rect)
        }
    }
    val memories = template.memories.mapIndexedNotNull { index, band ->
        toPixelRect(band, imageWidth, imageHeight)?.let { rect ->
            DeckSlot(id = "M${index + 1}", kind = DeckKind.MEMORY, rect = rect)
        }
    }
    return supports + memories
}

/**
 * 画面B の読み取りを実行し、name ごとの結果を返す。
 *
 * 画面A と違い、**拡大しない**。実測でパラメータの数字は等倍が最も安定し、
 * 2倍以上にすると `2883` が `52883` になる（数字の間の隙間が背景と混ざる）。
 * 文字の高さは 34px あり、画面A の評価点（45px）と同程度なので等倍で足りる。
 */
fun readScreenB(
    assets: android.content.res.AssetManager,
    filesDir: File,
    image: File,
    template: ScreenTemplate = defaultScreenTemplate(),
): ScreenRead {
    val bitmap = android.graphics.BitmapFactory.decodeFile(image.absolutePath) ?: return ScreenRead()
    try {
        val w = bitmap.width
        val h = bitmap.height
        fun read(band: RowBand?): Int? {
            if (band == null) return null
            val rect = toPixelRect(band, w, h) ?: return null
            if (rect.width < 8 || rect.height < 8) return null
            return TesseractOcr.readDigits(assets, filesDir, bitmap, rect)
        }
        val params = template.params.map { read(it) }
        return ScreenRead(
            vo = params.getOrNull(0),
            da = params.getOrNull(1),
            vi = params.getOrNull(2),
            hp = read(template.hp),
            total = read(template.total),
        )
    } finally {
        bitmap.recycle()
    }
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

/**
 * サポートカード詳細画面の読み取り領域（M3-1）。
 *
 * 実測は 1080×2340 の実キャプチャ `support-detail.png`（層2 の Tesseract CLI）。
 * 画面A・B とは別画面なので、[RegionTemplate] / [ScreenTemplate] とは別に持つ。
 *
 * - [support]: スキルカードサポート帯（レッスン種別と確率）。1行帯で PSM 7。
 * - [effects]: イベント効果帯。2行それぞれを1帯で PSM 7。
 *   2行目はイベント名と同じ y 帯にあるが、x で分ける（左が名・右が効果）。
 * - [eventName]: イベント名帯。1帯で PSM 7。本文としてそのまま残す。
 * - [abilities]: サポートアビリティ6セル。2列×3行の順（A1..A6 は行優先:
 *   1行目左・右、2行目左・右、3行目左・右）。1セルが2〜3行に割れるので
 *   セル全体を切って PSM 6 で読む（行帯に切らない）。
 *
 * 帯は 1080×2340 の比率で持つ。カード名・レアリティ・Lv の帯は無い
 * （白フチ文字で読めない前提。ADR 0021）。
 */
@Serializable
data class CardDetailTemplate(
    val screen: String = "D",
    val referenceWidth: Int = 1080,
    val referenceHeight: Int = 2340,
    val support: RowBand = RowBand(0.0, 0.0, 0.0, 0.0),
    val effects: List<RowBand> = emptyList(),
    val eventName: RowBand? = null,
    val abilities: List<RowBand> = emptyList(),
)

/** サポートカード詳細の読み取り結果。判断は `:core` の [CardDetail] が持つ。 */
data class CardDetailRead(
    val detail: CardDetail = CardDetail(null, null, "", emptyList(), emptyList()),
)

/**
 * サポートカード詳細の既定値。実画面 1080×2340 で測った画素を比率にしたもの。
 *
 * 画素の実測（層2 の CLI、PSM 7・2倍・前処理なしで読めた y。括弧内は帯の高さ）:
 * - サポート帯は x 20..1060、y 710..765（h55）。y 705 では左端が崩れ、710 で完全。
 * - 効果1行目は x 440..1060、y 910..965（h55）。y 905 では上の罫に掛かり崩れる。
 * - 効果2行目は x 440..1060、y 1075..1125（h50）。
 * - イベント名は x 40..470、y 1110..1165（h55）。y 1095 では読めず、1110・1120 で完全。
 * - アビリティは左 x 20..540 / 右 x 545..1055。行は y 1310..1400（h90）、
 *   y 1450..1580（h130）、y 1620..1750（h130）。セル内が2〜3行に割れるので
 *   行ではなくセル全体を切る（層2 の走査で1行帯 h60 では上下の行が混ざる）。
 *
 * 帯の位置は目視の見積より 60〜150px 下にあった（実測で決める。目視で決めない）。
 */
fun defaultCardDetailTemplate(): CardDetailTemplate {
    fun band(x: Int, y: Int, w: Int, h: Int) = RowBand(
        x = x.toDouble() / 1080,
        y = y.toDouble() / 2340,
        width = w.toDouble() / 1080,
        height = h.toDouble() / 2340,
    )
    return CardDetailTemplate(
        support = band(20, 710, 1040, 55),
        effects = listOf(
            band(440, 910, 620, 55), // 効果1行目
            band(440, 1075, 620, 50), // 効果2行目（イベント名と同じ y 帯の右側）
        ),
        eventName = band(40, 1110, 430, 55),
        abilities = listOf(
            band(20, 1310, 520, 90), // A1（1行目左）
            band(545, 1310, 510, 90), // A2（1行目右）
            band(20, 1450, 520, 130), // A3（2行目左）
            band(545, 1450, 510, 130), // A4（2行目右）
            band(20, 1620, 520, 130), // A5（3行目左）
            band(545, 1620, 510, 130), // A6（3行目右）
        ),
    )
}

/**
 * サポートカード詳細の読み取りを実行する。
 *
 * 画面B と違い、**2倍に拡大して読む**。層2 の CLI 実測では等倍で日本語が崩れ、
 * 2倍・PSM 7（行帯）/ PSM 6（セル）で読めた。拡大は帯ごとに行う
 * （[TesseractOcr.readBand]。画面全体の拡大は要らない）。
 *
 * Tesseract の初期化は1枚ぶん使い回す（10帯あるので帯ごとに作ると遅い）。
 * 判断（語彙の寄せ）は `:core` の [CardDetailParser] に寄せ、ここでは原文を保つ。
 */
fun readCardDetail(
    assets: android.content.res.AssetManager,
    filesDir: File,
    image: File,
    template: CardDetailTemplate = defaultCardDetailTemplate(),
): CardDetailRead {
    val bitmap = android.graphics.BitmapFactory.decodeFile(image.absolutePath) ?: return CardDetailRead()
    try {
        val w = bitmap.width
        val h = bitmap.height
        val dataPath = TesseractDataSetup.ensureInstalled(assets, filesDir)
        val api = TesseractDataSetup.newApi(dataPath)
        try {
            val lineMode = com.googlecode.tesseract.android.TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
            val blockMode = com.googlecode.tesseract.android.TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
            fun line(band: RowBand?): String {
                val rect = band?.let { toPixelRect(it, w, h) } ?: return ""
                if (rect.width < 8 || rect.height < 8) return ""
                return runCatching { TesseractOcr.readBand(api, bitmap, rect, lineMode) }.getOrDefault("")
            }
            fun cell(band: RowBand): String {
                val rect = toPixelRect(band, w, h) ?: return ""
                if (rect.width < 8 || rect.height < 8) return ""
                return runCatching { TesseractOcr.readBand(api, bitmap, rect, blockMode) }.getOrDefault("")
            }
            val support = line(template.support)
            val effects = template.effects.map { line(it) }
            val eventName = line(template.eventName)
            val abilities = template.abilities.map { cell(it) }
            return CardDetailRead(
                detail = CardDetailParser.parse(
                    supportLine = support,
                    eventName = eventName,
                    effectLines = effects,
                    abilityCells = abilities,
                ),
            )
        } finally {
            api.recycle()
        }
    } finally {
        bitmap.recycle()
    }
}
