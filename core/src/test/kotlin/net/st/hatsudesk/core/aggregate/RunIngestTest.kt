package net.st.hatsudesk.core.aggregate

import net.st.hatsudesk.core.model.Run
import net.st.hatsudesk.core.model.UnregisteredSlot
import net.st.hatsudesk.core.parse.RankingRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [RunIngest] のテスト（ADR 0013、設計 §8）。
 *
 * 変異に落ちることを狙って、件数だけでなく中身（id・順位・評価点・件数の厳密一致）まで
 * 確かめる。`skippedDuplicate` を見ないテストは「重複でも件数だけ水増し」の変異を
 * 逃すため、各系統で3つの数を同時に固定する。
 */
class RunIngestTest {

    private fun row(rank: Int, evalPoint: Int?, grade: String? = null): RankingRow =
        RankingRow(rank = rank, evalPoint = evalPoint, grade = grade)

    private fun existingRun(rankingId: String, rank: Int?, evalPoint: Int?): Run = Run(
        id = "$rankingId-r$rank-$evalPoint",
        rankingId = rankingId,
        sessionId = "session-old",
        rank = rank,
        evalPoint = evalPoint,
    )

    @Test
    fun `既存と3つ組が一致する行だけスキップする`() {
        val existing = listOf(existingRun("r1", 1, 26547))

        val result = RunIngest.collect(
            rankingId = "r1",
            sessionId = "s1",
            rows = listOf(row(1, 26547), row(2, 26342)),
            existing = existing,
        )

        assertEquals(1, result.runs.size)
        assertEquals(1, result.skippedDuplicate)
        assertEquals(0, result.skippedUnknown)
        assertEquals(2, result.runs.single().rank)
        assertEquals(26342, result.runs.single().evalPoint)
    }

    @Test
    fun `評価点が違えば別レコードで残す`() {
        val existing = listOf(existingRun("r1", 1, 26547))

        val result = RunIngest.collect(
            rankingId = "r1",
            sessionId = "s1",
            rows = listOf(row(1, 26548), row(1, 26547)),
            existing = existing,
        )

        // 26548 は新規、26547 は既存との重複。
        assertEquals(1, result.runs.size)
        assertEquals(1, result.skippedDuplicate)
        assertEquals(0, result.skippedUnknown)
        assertEquals(26548, result.runs.single().evalPoint)
        assertEquals(1, result.runs.single().rank)
    }

    @Test
    fun `評価点が不明な行は取り込まず件数で報告する`() {
        val result = RunIngest.collect(
            rankingId = "r1",
            sessionId = "s1",
            rows = listOf(row(1, null), row(2, 26342), row(3, null)),
            existing = emptyList(),
        )

        assertEquals(listOf(2), result.runs.map { it.rank })
        assertEquals(0, result.skippedDuplicate)
        assertEquals(2, result.skippedUnknown)
    }

    @Test
    fun `同じ入力の中の重複は先勝ちで1件だけ残す`() {
        val result = RunIngest.collect(
            rankingId = "r1",
            sessionId = "s1",
            rows = listOf(row(1, 26547), row(1, 26547), row(2, 26342)),
            existing = emptyList(),
        )

        assertEquals(2, result.runs.size)
        assertEquals(1, result.skippedDuplicate)
        assertEquals(0, result.skippedUnknown)
        assertEquals(listOf(26547, 26342), result.runs.map { it.evalPoint })
    }

    @Test
    fun `作ったrunはrankingとsessionを引き継ぎidが一意になる`() {
        val result = RunIngest.collect(
            rankingId = "r1",
            sessionId = "s1",
            rows = listOf(row(1, 26547, grade = "S4"), row(2, 26342)),
            existing = emptyList(),
        )

        assertTrue(result.runs.all { it.rankingId == "r1" })
        assertTrue(result.runs.all { it.sessionId == "s1" })
        assertEquals(result.runs.map { it.id }.toSet().size, result.runs.size)
        assertEquals("S4", result.runs.single { it.rank == 1 }.grade)
    }

    @Test
    fun `別ランキングの既存は重複にならない`() {
        val existing = listOf(existingRun("r-other", 1, 26547))

        val result = RunIngest.collect(
            rankingId = "r1",
            sessionId = "s1",
            rows = listOf(row(1, 26547)),
            existing = existing,
        )

        assertEquals(1, result.runs.size)
        assertEquals(0, result.skippedDuplicate)
        assertEquals(0, result.skippedUnknown)
    }

    @Test
    fun `未登録の枠は保存する全runに付く`() {
        val slots = listOf(
            UnregisteredSlot(slot = "S3", slotHash = "0123456789abcdef"),
            UnregisteredSlot(slot = "S5", slotHash = "fedcba9876543210"),
        )
        val result = RunIngest.collect(
            rankingId = "r1",
            sessionId = "s1",
            rows = listOf(row(1, 26547), row(2, 26342)),
            existing = emptyList(),
            unregistered = slots,
        )

        assertEquals(2, result.runs.size)
        assertTrue(result.runs.all { it.unregistered == slots })
        // 画像パスは持たない（枠IDとハッシュだけ）。
        assertTrue(result.runs.all { run -> run.unregistered.all { it.slot.isNotBlank() && it.slotHash.isNotBlank() } })
    }

    @Test
    fun `未登録を渡さなければ空のまま`() {
        val result = RunIngest.collect(
            rankingId = "r1",
            sessionId = "s1",
            rows = listOf(row(1, 26547)),
            existing = emptyList(),
        )

        assertEquals(emptyList(), result.runs.single().unregistered)
    }
}
