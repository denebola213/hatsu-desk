package net.st.hatsudesk.core.aggregate

import net.st.hatsudesk.core.model.Run
import net.st.hatsudesk.core.model.UnregisteredSlot
import net.st.hatsudesk.core.parse.RankingDedupKey
import net.st.hatsudesk.core.parse.RankingRow

/**
 * 取り込みの結果。[runs] だけを保存すればよく、スキップした行は件数で報告する。
 *
 * @property runs 保存すべき [Run]。重複・不明は含まない。
 * @property skippedDuplicate 重複で捨てた行数（既存と一致＋同じ入力内の二重）。
 * @property skippedUnknown 評価点が不明で捨てた行数。キーが作れないため取り込まない。
 */
data class IngestResult(
    val runs: List<Run>,
    val skippedDuplicate: Int,
    val skippedUnknown: Int,
)

/**
 * 画面Aの1画面分（[RankingRow] のリスト）を取り込む純関数（ADR 0013、設計 §8）。
 *
 * - `(ranking_id, rank, eval_point)` が [existing]（呼び出し側がストアから渡す
 *   既存の run）のいずれかと一致する行は、同じ画面の二重取り込みとして捨てる。
 *   ストアの探索はここではしない。
 * - `eval_point` が違えばスコア更新後の再取得として別レコードで残す（上書きしない）。
 * - `evalPoint` が null の行はキーが作れないので取り込まず、件数だけ報告する。
 * - 同じ入力の中での重複も捨てる（先勝ち）。
 */
object RunIngest {

    /**
     * @param rankingId 取り込んだランキングの id。全行・全 run に付く。
     * @param sessionId 取り込みセッションの id。全 run に付く。
     * @param rows 画面上の順位が付いた行。[RankingOcr.parseRows] の出力。
     * @param existing 既存の run（ストアから呼び出し側が渡す）。重複判定にだけ使う。
     * @param unregistered 同じ画像の編成読み取りで `UNREGISTERED` になった枠。
     *   保存する全 run に付ける（枠IDとハッシュだけ。画像パスは持たない）。
     */
    fun collect(
        rankingId: String,
        sessionId: String,
        rows: List<RankingRow>,
        existing: Collection<Run>,
        unregistered: List<UnregisteredSlot> = emptyList(),
    ): IngestResult {
        val seen = existing.mapNotNullTo(mutableSetOf()) { run ->
            val point = run.evalPoint ?: return@mapNotNullTo null
            val rank = run.rank ?: return@mapNotNullTo null
            RankingDedupKey(rankingId = run.rankingId, rank = rank, evalPoint = point)
        }
        val runs = mutableListOf<Run>()
        var skippedDuplicate = 0
        var skippedUnknown = 0
        for (row in rows) {
            val key = row.dedupKey(rankingId)
            if (key == null) {
                skippedUnknown++
                continue
            }
            if (!seen.add(key)) {
                skippedDuplicate++
                continue
            }
            runs.add(
                Run(
                    id = "$rankingId-r${row.rank}-${row.evalPoint}",
                    rankingId = rankingId,
                    sessionId = sessionId,
                    rank = row.rank,
                    grade = row.grade,
                    evalPoint = row.evalPoint,
                    unregistered = unregistered.toList(),
                ),
            )
        }
        return IngestResult(
            runs = runs,
            skippedDuplicate = skippedDuplicate,
            skippedUnknown = skippedUnknown,
        )
    }
}
