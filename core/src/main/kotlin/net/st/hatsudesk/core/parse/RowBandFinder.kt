package net.st.hatsudesk.core.parse

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * OCR が出した1語の箱（画像座標の px）。
 *
 * `:app` 側の Tesseract アダプタが `ResultIterator` から詰め替えて渡す。
 * ここには文字と位置だけを持ち、画像にもエンジンにも触らない（ADR 0007）。
 */
data class WordBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val height: Int get() = bottom - top
}

/** 行帯の矩形（画像座標の px）。 */
data class BandRect(val x: Int, val y: Int, val width: Int, val height: Int)

/**
 * 行帯を決める手掛かり。**比率ではなく、その画像での画素**で渡す。
 *
 * [rowHeight] は行帯の高さ（文字そのものではなく、上下の余白を含む帯）。
 * [pitch] は行の間隔。どちらも `regions.json` の基準画面から
 * 画像の幅比で拡大したものを `:app` が作る（設計 §6.1 の「基準線からの相対」）。
 * 幅で拡大するのは、ゲームの UI が dp 単位で組まれていて、同じ幅なら
 * 画素も同じになるため。縦横比が変わっても行の高さと間隔は変わらない、という前提。
 */
data class BandHint(
    val rowHeight: Int,
    val pitch: Int,
    val rowCount: Int,
)

/**
 * 検出の結果。[rows] の先頭が [BandHint.rowCount] 行ぶんの1行目にあたる。
 * [matchedRows] は実際に文字を読めた行数（帯の数ではない）。
 */
data class DetectedBands(
    val rows: List<BandRect>,
    val pitch: Int,
    val matchedRows: Int,
    val values: List<Int>,
)

/**
 * 行帯の自動検出（設計 §6.1「実行時に検出」）。
 *
 * 画素ではなく **OCR の単語ボックス**を使う。理由は3つ。
 * - 背景が明るい画面・暗い画面のどちらでも、Tesseract の2値化と行分割がそのまま効く
 * - 評価点の語（`26,547pt`）そのものを手掛かりにできるので、カード絵の明るい部分を拾わない
 * - 値の並び（降順）を検査に使える。格子が1行ずれていたら気づける
 *
 * 手順:
 * 1. 同じ高さにある語をまとめて行にする（`26,547` と `pt` に割れても1行に戻す）
 * 2. 評価点としてパースできる行だけを候補にする（[RankingOcr.parseEvalPoint]）
 * 3. 候補を等間隔の格子に当てる。ピッチは [BandHint.pitch] を種にして、
 *    当たった行の最小二乗で refine する
 * 4. 当たった行から文字の左右端を取り、余白を足して帯にする
 *
 * 当たらなければ null を返す（呼び出し側は `regions.json` の手動値に戻す）。
 * 検出は「上から数えて [BandHint.rowCount] 行」を返すので、画面上部の行が
 * 読めなかった場合は順位がずれる。既存の手動テンプレートと同じ制約。
 */
object RowBandFinder {

    /** 格子に乗ったと認める最小の行数。2行では直線が引けず、1行ずれを検出できない。 */
    const val MIN_MATCHED_ROWS = 3

    /** 左右の余白（文字の高さに対する比）。実測 1080×2410 で 12/10px。 */
    private const val PAD_X = 0.25

    /** 上端の余白。実測 8px（文字の高さ 45px）。 */
    private const val PAD_TOP = 0.18

    /** 下端の余白。実測 6px。 */
    private const val PAD_BOTTOM = 0.13

    /** 格子の許容誤差（ピッチに対する比）。実測では行の上端が ±1px で揃う。 */
    private const val LATTICE_TOLERANCE = 1.0 / 6.0

    /**
     * 検出する。当たらなければ null。
     *
     * @param words OCR の単語ボックス（画像座標。切り出した帯の座標なら、呼び出し側が戻しておく）
     */
    fun find(
        words: List<WordBox>,
        imageWidth: Int,
        imageHeight: Int,
        hint: BandHint,
    ): DetectedBands? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        if (hint.pitch <= 0 || hint.rowHeight <= 0 || hint.rowCount <= 0) return null

        val candidates = groupLines(words)
            .mapNotNull { line ->
                val value = RankingOcr.parseEvalPoint(line.text) ?: return@mapNotNull null
                // 帯の高さから極端に外れた語は、評価点の行ではない（見出し・別の列）
                if (line.height < hint.rowHeight * 0.3) return@mapNotNull null
                if (line.height > hint.rowHeight * 1.2) return@mapNotNull null
                Line(top = line.top, bottom = line.bottom, left = line.left, right = line.right, value = value)
            }
            .sortedBy { it.top }

        if (candidates.size < MIN_MATCHED_ROWS) return null

        val tolerance = max(2.0, hint.pitch * LATTICE_TOLERANCE)
        var best: Map<Int, Line>? = null
        for (anchor in candidates) {
            val picked = sortedMapOf<Int, Line>()
            for (candidate in candidates) {
                val k = ((candidate.top - anchor.top).toDouble() / hint.pitch).roundToInt()
                val target = anchor.top + k * hint.pitch
                if (abs((candidate.top - target).toDouble()) > tolerance) continue
                val existing = picked[k]
                // 同じ格子位置に2行来たら、格子に近い方を残す
                if (existing == null ||
                    abs((candidate.top - target).toDouble()) < abs((existing.top - target).toDouble())
                ) {
                    picked[k] = candidate
                }
            }
            if (picked.size < MIN_MATCHED_ROWS) continue
            if (best == null || picked.size > best!!.size) best = picked
        }
        val lattice = best ?: return null

        val ks = lattice.keys.toList()
        val tops = lattice.values.map { it.top.toDouble() }
        val kMean = ks.average()
        val tMean = tops.average()
        var num = 0.0
        var den = 0.0
        for (i in ks.indices) {
            num += (ks[i] - kMean) * (tops[i] - tMean)
            den += (ks[i] - kMean) * (ks[i] - kMean)
        }
        if (den <= 0.0) return null
        val pitch = num / den
        if (pitch < hint.pitch * 0.6 || pitch > hint.pitch * 1.6) return null

        // 順位が下がるほど評価点は下がる（同値はありうる）。格子が1行ずれていればここで落ちる。
        val ordered = ks.map { lattice[it]!! }
        if (ordered.zipWithNext().any { (upper, lower) -> lower.value > upper.value }) return null

        val glyphHeight = median(ordered.map { it.height })
        if (glyphHeight < hint.rowHeight * 0.3 || glyphHeight > hint.rowHeight * 1.2) return null

        val padX = max(1, (glyphHeight * PAD_X).roundToInt())
        val padTop = max(1, (glyphHeight * PAD_TOP).roundToInt())
        val padBottom = max(1, (glyphHeight * PAD_BOTTOM).roundToInt())
        val left = ordered.minOf { it.left } - padX
        val right = ordered.maxOf { it.right } + padX
        val bandHeight = (glyphHeight + padTop + padBottom).coerceAtLeast(1)

        // 読めた行は実測の上端をそのまま使う（回帰の誤差で文字の端を削らない）。
        // 読めなかった行だけ、最上行と丸めたピッチから補間する。
        val firstK = ks.min()
        val pitchInt = max(1, pitch.roundToInt())
        val referenceTop = lattice[firstK]!!.top

        val rows = (0 until hint.rowCount).map { index ->
            val k = firstK + index
            val glyphTop = lattice[k]?.top ?: (referenceTop + index * pitchInt)
            val x0 = left.coerceIn(0, imageWidth - 1)
            val x1 = right.coerceIn(x0 + 1, imageWidth)
            val y0 = (glyphTop - padTop).coerceIn(0, imageHeight - 1)
            val y1 = (y0 + bandHeight).coerceIn(y0 + 1, imageHeight)
            BandRect(x = x0, y = y0, width = x1 - x0, height = y1 - y0)
        }
        return DetectedBands(
            rows = rows,
            pitch = pitch.roundToInt(),
            matchedRows = ordered.size,
            values = ordered.map { it.value },
        )
    }

    /** 同じ高さにある語を1行にまとめる。縦の重なりが短い方の高さの半分以上なら同じ行。 */
    private fun groupLines(words: List<WordBox>): List<TextLine> {
        val sorted = words
            .filter { it.text.isNotBlank() && it.height > 0 && it.right > it.left }
            .sortedWith(compareBy({ it.top }, { it.left }))
        val groups = mutableListOf<MutableList<WordBox>>()
        for (word in sorted) {
            val current = groups.lastOrNull()
            if (current != null && verticalOverlap(current, word) >= 0.5) {
                current.add(word)
            } else {
                groups.add(mutableListOf(word))
            }
        }
        return groups.map { group ->
            TextLine(
                top = group.minOf { it.top },
                bottom = group.maxOf { it.bottom },
                left = group.minOf { it.left },
                right = group.maxOf { it.right },
                text = group.sortedBy { it.left }.joinToString(" ") { it.text },
            )
        }
    }

    private fun verticalOverlap(line: List<WordBox>, word: WordBox): Double {
        val top = max(line.minOf { it.top }, word.top)
        val bottom = min(line.maxOf { it.bottom }, word.bottom)
        val overlap = bottom - top
        if (overlap <= 0) return 0.0
        val shortest = min(line.minOf { it.height }, word.height).coerceAtLeast(1)
        return overlap.toDouble() / shortest
    }

    private fun median(values: List<Int>): Int {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    /** 同じ高さにある語をまとめた1行（まだ評価点として解釈していない）。 */
    private data class TextLine(
        val top: Int,
        val bottom: Int,
        val left: Int,
        val right: Int,
        val text: String,
    ) {
        val height: Int get() = bottom - top
    }

    /** 評価点として読めた行。 */
    private data class Line(
        val top: Int,
        val bottom: Int,
        val left: Int,
        val right: Int,
        val value: Int,
    ) {
        val height: Int get() = bottom - top
    }
}
