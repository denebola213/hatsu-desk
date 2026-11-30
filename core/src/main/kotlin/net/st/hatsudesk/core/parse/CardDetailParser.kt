package net.st.hatsudesk.core.parse

/**
 * サポートカード詳細画面の OCR テキストを [CardDetail] に変換する。
 *
 * 入力は `:app` 側が帯テンプレートで切り出した帯ごとの原文（1帯ぶんの文字列）。
 * OCR エンジンには触らない（Tesseract のアダプタは `:app`、判断は ADR 0013）。
 *
 * 設計 §2 の D-3（サポートカード詳細）に従う:
 * - 対象は閉じた語彙（レッスン種別・確率）だけ。**カード名・レアリティ・Lv は
 *   読めない前提なので扱わない**（Issue #73、ADR 0021）。
 * - 本文（イベント名・効果・アビリティ）は構造化しない。帯の行をそのまま並べる
 *   （設計 §8.5）。呼び出し側が原文を残し、辞書育成の材料にする。
 * - 語彙に寄らないものは null（「不明」）で返し、推測で埋めない。集計側が除外する。
 * - 読めない帯（空文字）は詰めず、位置のまま残す。後続の帯の順序がずれないようにする
 *   （[RankingOcr.parseRows] と違い、ここでは行番号＝帯番号が意味を持つ）。
 *
 * 照合の流儀は [RankingOcr.parseGrade] と同じで、完全一致か編集距離1で
 * 一意に決まるものだけ返し、あいまい・不一致は null にする。
 */
object CardDetailParser {

    /**
     * レッスン種別の閉じた集合。設計 §2 の D-3 に出る3語だけを持つ。
     * 知らない語は足さず、照合できないものは null にする。
     */
    val LESSON_TYPES: Set<String> = setOf("ボーカル", "ダンス", "ビジュアル")

    /**
     * 確率の閉じた集合。「確率」の直後の1文字で読む。単体では意味をなさない
     * 1文字語彙なので、[parseProbability] は必ず「確率」と組で探す。
     */
    val PROBABILITIES: Set<String> = setOf("大", "中", "小")

    /** 「確率」の後に挟まることがある区切り（実測: `確率大` が基本だが `:` を読むことがある）。 */
    private val PROBABILITY_SEPARATORS: Set<Char> = setOf(':', '：', '・', '/', '／', '|')

    /**
     * 帯ごとの原文から詳細1件を作る。
     *
     * @param supportLine スキルカードサポート帯の原文（レッスン種別と確率を含む行）。
     * @param eventName イベント名帯の原文。そのまま残す（構造化しない）。
     * @param effectLines イベント効果帯の原文（帯ごとに1件。読めなかった帯は空文字のまま）。
     * @param abilityCells アビリティ6セル帯の原文（セルごとに1件。順に A1..A6）。
     */
    fun parse(
        supportLine: String,
        eventName: String,
        effectLines: List<String>,
        abilityCells: List<String>,
    ): CardDetail = CardDetail(
        lessonType = parseLessonType(supportLine),
        probability = parseProbability(supportLine),
        eventName = eventName.trim(),
        effects = effectLines.map { cleanCell(it) },
        abilities = abilityCells.map { cleanCell(it) },
    )

    /**
     * レッスン種別を閉じた集合 [LESSON_TYPES] に寄せる。
     *
     * 空白を除いた全文を窓で走査し、完全一致か編集距離1で一意に決まる語だけ返す。
     * あいまい（2語以上に寄る）・不一致は null（不明）にする。
     */
    fun parseLessonType(text: String): String? {
        val flat = RankingOcr.fullWidthToHalf(RankingOcr.circledToHalf(text))
            .filterNot { it.isWhitespace() }
        if (flat.isEmpty()) return null
        var best: String? = null
        var bestDist = Int.MAX_VALUE
        var tied = false
        for (lesson in LESSON_TYPES) {
            val dist = minWindowDistance(flat, lesson)
            if (dist < bestDist) {
                bestDist = dist
                best = lesson
                tied = false
            } else if (dist == bestDist) {
                tied = true
            }
        }
        if (bestDist > 1 || tied) return null
        return best
    }

    /**
     * 確率を閉じた集合 [PROBABILITIES] に寄せる。
     *
     * 「確率」（完全一致か編集距離1）の直後の区切りを飛ばした1文字が
     * [PROBABILITIES] のいずれかに完全一致したときだけ返す。1文字語彙は
     * 編集距離で寄せると何にでも当たるので、ここでは寄せない。
     * 「確率」が無い・直後が語彙外なら null（不明）にする。
     */
    fun parseProbability(text: String): String? {
        val flat = RankingOcr.fullWidthToHalf(RankingOcr.circledToHalf(text))
            .filterNot { it.isWhitespace() }
        if (flat.isEmpty()) return null
        val keyword = "確率"
        for (start in 0..flat.length - keyword.length) {
            val window = flat.substring(start, start + keyword.length)
            if (editDistance(window, keyword) > 1) continue
            var next = start + keyword.length
            while (next < flat.length && flat[next] in PROBABILITY_SEPARATORS) next++
            val mark = flat.getOrNull(next)?.toString() ?: return null
            // 「確率」の直後が語彙外なら、この窓は誤読とみなして次を探す。
            // 推測で埋めず、最後まで無ければ null。
            if (mark in PROBABILITIES) return mark
        }
        return null
    }

    /**
     * 1帯ぶんの原文を1行に整える。セル内が複数行に割れた読みは ` / ` で繋ぐ
     * （層2 の CLI 実測と同じ区切り。人が読める形にするため）。
     * 空白だけの帯は空文字のまま残す（位置を詰めない）。
     */
    fun cleanCell(text: String): String =
        text.split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" / ")

    /**
     * [text] の中で [word] との編集距離が最小の窓の距離を返す。
     * 照合できない（text が word より短い）ときは Int.MAX_VALUE。
     */
    private fun minWindowDistance(text: String, word: String): Int {
        if (text.length < word.length) return Int.MAX_VALUE
        var best = Int.MAX_VALUE
        for (start in 0..text.length - word.length) {
            val dist = editDistance(text.substring(start, start + word.length), word)
            if (dist < best) {
                best = dist
                if (best == 0) return 0
            }
        }
        return best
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
 * サポートカード詳細の読み取り結果。設計 §2 の D-3 のうち M3-1 の範囲。
 *
 * 取れなかった値は null・空文字（「不明」）。0 や空の語彙で埋めない。
 * **カード名・レアリティ・Lv のフィールドは無い**（読めない前提。ADR 0021）。
 * 本文（イベント名・効果・アビリティ）は構造化せず、帯の行のまま持つ（設計 §8.5）。
 */
data class CardDetail(
    /** レッスン種別（ボーカル／ダンス／ビジュアル）。不明は null。 */
    val lessonType: String?,
    /** 確率（大／中／小）。不明は null。 */
    val probability: String?,
    /** イベント名帯の原文。読めなければ空文字。 */
    val eventName: String,
    /** イベント効果帯の原文（帯ごとに1件）。読めなかった帯は空文字のまま。 */
    val effects: List<String>,
    /** アビリティ6セル帯の原文（セルごとに1件。順に A1..A6）。 */
    val abilities: List<String>,
)
