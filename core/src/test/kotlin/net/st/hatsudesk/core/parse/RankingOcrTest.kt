package net.st.hatsudesk.core.parse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [RankingOcr] のテスト。
 *
 * 6行フィクスチャは実機（Pixel 10 Pro / API 37）で撮った 1080×2410 の
 * 画面Aのキャプチャ `20261129-112919-468.png` を
 * `tesseract -l jpn --psm 6`（5.5.0）でOCRした出力の verbatim。
 * 行帯は全幅・6分割で切り出した。画像自体はゲーム画面なので
 * リポジトリに入れず、テキストだけを固定する。
 * 期待値（上から）: 26547 / 26342 / 26216 / 26201 / 26197 / 25950、順位 1〜6。
 *
 * 丸数字の例 `②⑥,⑤④⑦pt` は ADR 0013 に記録された実測パターン
 *（5.5.4 での観測）。今回の 5.5.0 の実行では評価点には出ず、
 * 全画面出力の別箇所に `⑳` `⑥⑪` `⑨` が出たため、正規化の必要は同じ。
 */
class RankingOcrTest {

    // 実測の6行（verbatim。fx1..fx6）。
    private val screenALines = listOf(
        "( )        詳細履歴\nッ  二2 に、 26,547pr\n間し、 軍用*る@Foe     補",
        "        26.342pt",
        "③      5 ェノ  SS      議了|\n (縛 26,216pt\n0交4、チョコグラ",
        "4 論匠語り mems\nー はME 26,201pt\nーーー",
        "い              *和本\n26,197pi\nーー* で や ノア  バトルフェイス碧南   RA",
        "スへ、 の     25.950pt  る",
    )

    private val expectedPoints = listOf(26547, 26342, 26216, 26201, 26197, 25950)

    @Test
    fun `実画面の6行が期待の評価点と順位になる`() {
        val rows = RankingOcr.parseRows(screenALines)

        assertEquals(6, rows.size)
        assertEquals(expectedPoints, rows.map { it.evalPoint })
        assertEquals(listOf(1, 2, 3, 4, 5, 6), rows.map { it.rank })
    }

    @Test
    fun `実画面の6行はグレードが読めないので不明になる`() {
        // 3行目の `SS` は光沢アイコンの欠片で S4/SS+ のどちらにも寄る。
        // 推測で埋めず null にする。
        val rows = RankingOcr.parseRows(screenALines)

        assertTrue(rows.all { it.grade == null })
    }

    @Test
    fun `丸数字を含む行は数字に戻してパースする`() {
        // ADR 0013 の実測パターン。
        assertEquals(26547, RankingOcr.parseEvalPoint("②⑥,⑤④⑦pt"))
    }

    @Test
    fun `評価点が2語に割れた行はマージしてパースする`() {
        // 同じ行の近傍にある数値片。ADR 0013 の実測（先頭が離れて2語に割れる）。
        assertEquals(26547, RankingOcr.parseEvalPoint("②⑥. ⑤④⑦Ppt"))
        assertEquals(26547, RankingOcr.parseEvalPoint("26 547pt"))
        assertEquals(26342, RankingOcr.parseEvalPoint("26 342pr"))
    }

    @Test
    fun `全角とpt崩れを吸収する`() {
        assertEquals(26547, RankingOcr.parseEvalPoint("２６，５４７ｐｔ"))
        assertEquals(26342, RankingOcr.parseEvalPoint("26.342pt"))
        assertEquals(26197, RankingOcr.parseEvalPoint("26,197pi"))
        assertEquals(25950, RankingOcr.parseEvalPoint("25.950pt"))
        // 縦棒が `1` に化けた6桁は先頭を落とす（5桁しか出ないゲームの約束）。
        assertEquals(26216, RankingOcr.parseEvalPoint("126.216pt"))
    }

    @Test
    fun `読めない行はスキップし例外を投げない`() {
        val lines = listOf(
            screenALines[0],
            "詳細履歴\n圏外\nランキング情報がまだありません",
            screenALines[2],
        )

        val rows = RankingOcr.parseRows(lines)

        assertEquals(2, rows.size)
        // 順位は画面上の位置のまま（詰めない）。
        assertEquals(listOf(1, 3), rows.map { it.rank })
        assertEquals(listOf(26547, 26216), rows.map { it.evalPoint })
    }

    @Test
    fun `評価グレードは閉じた集合にだけ寄せる`() {
        assertEquals("S4", RankingOcr.parseGrade("S4 26,547pt"))
        assertEquals("SS+", RankingOcr.parseGrade("SS+ 26,342pt"))
        assertEquals("C++", RankingOcr.parseGrade("C++ 25,950pt"))
        assertEquals("S4", RankingOcr.parseGrade("Ｓ４ 26,547pt"))
        // 編集距離1で一意に決まるものは寄せる（`+` の1つ落と）。
        assertEquals("C++", RankingOcr.parseGrade("C+ 25,950pt"))
        // `SS` は S4 と SS+ のどちらにも1手で寄り、あいまいなので不明。
        assertNull(RankingOcr.parseGrade("SS 26,216pt"))
        // 集合外は不明。
        assertNull(RankingOcr.parseGrade("XYZ 26,216pt"))
    }

    @Test
    fun `重複キーは3つ組の一致で決まる`() {
        val key = RankingDedupKey(rankingId = "r1", rank = 1, evalPoint = 26547)

        // 同じ画面の二重取り込みは一致する。
        assertEquals(key, RankingDedupKey(rankingId = "r1", rank = 1, evalPoint = 26547))
        // スコアが動いた後の再取得は別レコード。
        assertNotEquals(key, RankingDedupKey(rankingId = "r1", rank = 1, evalPoint = 26548))
        // 順位が違えば別物。
        assertNotEquals(key, RankingDedupKey(rankingId = "r1", rank = 2, evalPoint = 26547))
        // ランキングが違えば別物。
        assertNotEquals(key, RankingDedupKey(rankingId = "r2", rank = 1, evalPoint = 26547))
    }

    @Test
    fun `重複キーは不明がある行からは作れない`() {
        val row = RankingRow(rank = 1, evalPoint = null, grade = null)

        assertNull(row.dedupKey("r1"))
        assertEquals(
            RankingDedupKey(rankingId = "r1", rank = 1, evalPoint = 26547),
            RankingRow(rank = 1, evalPoint = 26547, grade = null).dedupKey("r1"),
        )
    }
}
