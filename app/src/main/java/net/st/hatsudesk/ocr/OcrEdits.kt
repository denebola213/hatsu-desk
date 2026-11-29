package net.st.hatsudesk.ocr

import net.st.hatsudesk.core.parse.RankingOcr
import net.st.hatsudesk.core.parse.RankingRow

/**
 * 確認画面の1行。OCR の結果に、利用者が直した評価点の素文字列を持つ。
 *
 * - [ocrText]: その行帯から読んだ生テキスト（順位付け前の原文。表示用）。
 * - [evalPoint]: OCR から取れた評価点（読めなければ null＝「不明」）。
 * - [grade]: OCR から取れたグレード（読めなければ null）。確認画面では表示だけ。
 * - [editedPoint]: 評価点の編集欄。初期値は読めた値・不明は空欄。
 */
data class OcrConfirmRow(
    val rank: Int,
    val ocrText: String,
    val evalPoint: Int?,
    val grade: String?,
    val editedPoint: String,
)

/** 編集欄の解釈。空欄は「不明」。数値でなければ保存させない。 */
sealed interface PointEdit {
    data object Unknown : PointEdit
    data class Value(val value: Int) : PointEdit
    data object Invalid : PointEdit
}

/**
 * OCR の生テキストを確認画面の初期行にする。行帯と1対1（詰めない）で、
 * 順位は `firstRank + index`。読めない行も空行として並べるので、後続の順位はずれない
 * （`:core` の [RankingOcr.parseRows] が読めない行を飛ばすのと違い、ここでは
 * 利用者が埋められるよう残す。保存時に読めなかった行は [RunIngest][net.st.hatsudesk.core.aggregate.RunIngest]
 * が件数で報告する）。
 *
 * 編集欄には読めた値をそのまま入れるので、直さずに保存できる。
 * 不明の行は空欄（利用者が埋められる）。
 */
fun toConfirmRows(firstRank: Int, ocrTexts: List<String>): List<OcrConfirmRow> =
    ocrTexts.mapIndexed { index, text ->
        val rank = firstRank + index
        val parsed = RankingOcr.parseRow(rank, text)
        OcrConfirmRow(
            rank = rank,
            ocrText = text,
            evalPoint = parsed?.evalPoint,
            grade = parsed?.grade,
            editedPoint = parsed?.evalPoint?.toString().orEmpty(),
        )
    }

/** 編集欄の文字列を評価点にする。空・空白のみは「不明」。0 は 0 のまま残す。 */
fun resolvePoint(raw: String): PointEdit {
    val text = raw.trim()
    if (text.isEmpty()) return PointEdit.Unknown
    val value = text.toIntOrNull() ?: return PointEdit.Invalid
    if (value < 0) return PointEdit.Invalid
    return PointEdit.Value(value)
}

/**
 * 編集を保存用の行にする。数値でない欄が1件でもあれば null を返し、
 * 画面は保存しない（黙って「不明」に落とさない。手入力と同じ方針）。
 */
fun applyEdits(rows: List<OcrConfirmRow>): List<RankingRow>? {
    val out = ArrayList<RankingRow>(rows.size)
    for (row in rows) {
        when (val edit = resolvePoint(row.editedPoint)) {
            PointEdit.Unknown -> out += RankingRow(rank = row.rank, evalPoint = null, grade = row.grade)
            is PointEdit.Value -> out += RankingRow(rank = row.rank, evalPoint = edit.value, grade = row.grade)
            PointEdit.Invalid -> return null
        }
    }
    return out
}
