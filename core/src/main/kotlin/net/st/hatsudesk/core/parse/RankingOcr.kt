package net.st.hatsudesk.core.parse

import java.util.Locale

/**
 * 画面A（ランキング一覧）の OCR テキストを行単位で [RankingRow] に変換する。
 *
 * 入力は OCR エンジンが出した全画面の行の配列。`:app` 側が領域テンプレートで
 * 切り出した行ごとのテキストをそのまま渡す。OCR エンジンには触らない
 * （Tesseract のアダプタは `:app`、判断は ADR 0013）。
 *
 * 設計 §6・§7（v0.10）に従う:
 * - 対象は数字と固定語彙だけ。**プレイヤー名のフィールドは作らない**
 *   （抽出結果に含めない・重複判定に使わない。ADR 0013）。
 * - confidence が低い・取れないフィールドは null（「不明」）で返し、
 *   推測で埋めない。集計側が除外する。
 * - 読めない行はスキップし、例外を投げない。
 *
 * 実測の癖（Tesseract 5.5.x + `jpn`、1080×2410 の実画面。ADR 0013 と
 * `RankingOcrTest` のフィクスチャ取得時の実行で確認）:
 * - 評価点の数字が丸数字（①〜⑳）に化ける → [circledToHalf] で戻す。
 * - 評価点が2語に割れる（例: `②⑥.` と `⑤④⑦Ppt`）→ 行内の近傍の数値片を
 *   マージしてからパースする。
 * - 全角数字、カンマ、`P`/`p` の混入（`pr`/`pi`/`r` 等の `pt` 崩れ）。
 */
object RankingOcr {

    /**
     * 評価グレードの閉じた集合。設計 §2.2・§6 に出るものだけを持つ。
     * 知らない語は足さず、照合できないものは null にする。
     */
    val GRADES: Set<String> = setOf(
        "S4", "S4+", "S5",
        "SS+",
        "SSS+",
        "C++",
    )

    /**
     * OCR の生テキスト1行（ランキングの1行分。複数行でもよい）から
     * 1件をパースする。読めない行は null を返す。
     *
     * @param rank 画面上の位置から決まる順位（1始まり）。呼び出し側が付ける。
     */
    fun parseRow(rank: Int, text: String): RankingRow? {
        val evalPoint = parseEvalPoint(text) ?: return null
        return RankingRow(
            rank = rank,
            evalPoint = evalPoint,
            grade = parseGrade(text),
        )
    }

    /**
     * OCR の生テキスト（画面上の連続した行の配列）→ [RankingRow] のリスト。
     *
     * 順位は配列の位置からは決めない。呼び出し側がこの配列の先頭行の順位を
     * [firstRank] で渡し、各行の順位は `firstRank + index` で決まる。
     * 読めない行はスキップするが、後続の行の順位は詰めない
     *（例: 先頭順位1位の3行のうち2行目が読めなければ、結果の順位は 1, 3）。
     *
     * 背景: 配列の先頭が何位かはこの関数には分からない（ページングや部分読みで
     * 先頭が1位とは限らない）。`firstRank` を必須にして、呼び出し側に宣言させる。
     */
    fun parseRows(firstRank: Int, lines: List<String>): List<RankingRow> =
        lines.mapIndexedNotNull { index, line -> parseRow(firstRank + index, line) }

    /**
     * 評価点を抜く。pt っぽい接尾辞の直前の数値片を拾い、
     * 丸数字・全角・カンマ・空白割れを吸収してから整数化する。
     * 取れなければ null。
     */
    fun parseEvalPoint(text: String): Int? {
        val norm = circledToHalf(fullWidthToHalf(text))
        // pt 崩れの吸収（実測: `26,547pr` `26.342pt` `26,197pi` `25.950m`
        // `26.547r` `26 197/pt` `⑤④⑦Ppt`）。接尾辞の直前の数値片が本体で、
        // 行内の空白・カンマ割れはここでマージする。
        val anchor = Regex("""([\d\s.,、]*\d)\s*/?\s*(?:[pP]\s*){0,2}[tTrRiImMpP]\b""")
            .find(norm)
            ?: return null
        val digits = anchor.groups[1]!!.value
            // 改行・空白・区切りを残したまま、最後の数値片を取る。
            // 区切りとして扱うのは「別の語の数字と、崩れた小数点を分ける」ため。
            // ここで空白を落とすと `S4\n26,547` が `426,547` に繋がり、
            // `26 547pt` は 6桁として捨てられてしまう（どちらも実測である）。
        // 直前の語の数字を拾わないようにする（実測: グレード `S4` と評価点が同じ行に
        // 入ると `[4 26,547]` に当たる）。`26,547pt` は1片、`26.342pt` も1片、
        // `S4 26,547pt` は2片になるので、最後の片だけを本体とみなす。
        .let { raw ->
            val pieces = Regex("""\d+""").findAll(raw).map { it.value }.toList()
            when {
                pieces.isEmpty() -> ""
                pieces.size == 1 -> pieces[0]
                // 2片以上あるときは、後ろから繋いで 5桁を超えない最大の片を取る
                else -> {
                    var tail = pieces.last()
                    var i = pieces.size - 2
                    while (i >= 0 && (pieces[i] + tail).length <= 5) {
                        tail = pieces[i] + tail
                        i--
                    }
                    tail
                }
            }
        }
        val fixed = when {
            digits.length == 5 -> digits
            // 6桁は null（不明）で返す。このゲームの評価点は S5 帯の上限でも
            // 5桁（10万未満）に収まるため、6桁は `|26,216pt` の縦棒が `1` に
            // 化けた `126.216pt` のような OCR の誤読としか考えられない。
            // 先頭の `1` を落として 5桁に直すこともできるが、それが誤読でない
            // 本物の6桁だった場合に値を静かに歪めてしまう。推測で埋めず、
            // null にして集計側に除外させる（このファイル先頭の約束どおり）。
            digits.length == 6 -> return null
            else -> return null
        }
        return fixed.toIntOrNull()
    }

    /**
     * 評価グレードを閉じた集合 [GRADES] に寄せる。
     * 完全一致か、編集距離1で一意に決まるものだけ返し、
     * あいまい・不一致は null（不明）にする。
     */
    fun parseGrade(text: String): String? {
        val norm = circledToHalf(fullWidthToHalf(text)).uppercase(Locale.ROOT)
        val tokens = norm.split(Regex("""[^A-Z0-9+]+""")).filter { it.isNotEmpty() }
        var best: String? = null
        var bestDist = Int.MAX_VALUE
        var tied = false
        for (token in tokens) {
            if (token.length > 5) continue
            // 数字だけのトークンはグレードではありえない（集合の全要素が
            // 英字を含む）。`25` が `S5` に1手で寄る誤爆をここで消す。
            if (token.none { it in 'A'..'Z' }) continue
            for (grade in GRADES) {
                val d = editDistance(token, grade)
                if (d < bestDist) {
                    bestDist = d
                    best = grade
                    tied = false
                } else if (d == bestDist && best != grade) {
                    tied = true
                }
            }
            // 完全一致があればそのトークンで確定（追加の推測をしない）。
            if (bestDist == 0) return best
        }
        if (bestDist > 1 || tied) return null
        return best
    }

    /** 丸数字（①〜⑳、㉑〜㉰、㊱〜㊿）→ 半角数字。 */
    fun circledToHalf(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s) {
            out.append(
                when (c) {
                    // '①'..'⑳' は char 順に 1..20 と並ぶ。
                    in '①'..'⑳' -> (c - '①' + 1).toString()
                    in '㉑'..'㉰' -> (c - '㉑' + 21).toString()
                    in '㊱'..'㊿' -> (c - '㊱' + 31).toString()
                    else -> c.toString()
                },
            )
        }
        return out.toString()
    }

    /** 全角の英数字・記号 → 半角。カンマ等の区切りは後段で無視する。 */
    fun fullWidthToHalf(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s) {
            out.append(
                when (c) {
                    in '０'..'９' -> '0' + (c - '０')
                    in 'Ａ'..'Ｚ' -> 'A' + (c - 'Ａ')
                    in 'ａ'..'ｚ' -> 'a' + (c - 'ａ')
                    '＋' -> '+'
                    '，' -> ','
                    '．' -> '.'
                    '（' -> '('
                    '）' -> ')'
                    '　' -> ' '
                    else -> c
                },
            )
        }
        return out.toString()
    }

    private fun editDistance(a: String, b: String): Int {
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                curr[j] = minOf(
                    prev[j] + 1,
                    curr[j - 1] + 1,
                    prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1,
                )
            }
            prev.indices.forEach { prev[it] = curr[it] }
        }
        return prev[b.length]
    }
}

/**
 * 画面Aの1行分。設計 §8 の `run` のうち L0（順位・評価・Pt）だけを持つ。
 *
 * 取れなかった値は null（「不明」）。0 で埋めない。
 * **プレイヤー名のフィールドは無い**（ADR 0013）。
 * アイドル（どの子のランキングか）のフィールドも無い。アイドルは行ではなく
 * ランキングの文脈で決まる値で、`ranking_id` の側が持つ。行に持たせると
 * 同じ画面の全行に同じ値が重複し、食い違いの元になるので持たせない。
 */
data class RankingRow(
    /** 順位。呼び出し側が画面上の位置から付ける（[RankingOcr.parseRows] の firstRank 起点）。 */
    val rank: Int,
    /** 評価点（Pt）。不明は null。 */
    val evalPoint: Int?,
    /** 評価グレード（S4 / SS+ / C++ 等）。不明は null。 */
    val grade: String?,
) {
    /**
     * 重複判定のキー（設計 §8、ADR 0013）。
     * 順位か評価点が不明な行はキーを作れないので null。
     */
    fun dedupKey(rankingId: String): RankingDedupKey? {
        val point = evalPoint ?: return null
        return RankingDedupKey(rankingId = rankingId, rank = rank, evalPoint = point)
    }
}

/**
 * 重複判定のキー。`(ranking_id, rank, eval_point)` の一致で
 * 同じ画面の二重取り込みとして捨て、`eval_point` が違えば
 * スコア更新後の再取得として別レコードで残す（ADR 0013）。
 */
data class RankingDedupKey(
    val rankingId: String,
    val rank: Int,
    val evalPoint: Int,
)
