package net.st.hatsudesk.core.parse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [CardDetailParser] のテスト。
 *
 * 期待値にゲームの固有名詞（カード名・イベント名・効果文）は書かない。
 * 語彙（レッスン種別・確率）と構造（件数・空でないこと）だけを検査し、
 * 本文の帯は明らかに合成と分かる ASCII で渡す。
 */
class CardDetailParserTest {

    @Test
    fun `レッスン種別の3語彙がそのまま読める`() {
        assertEquals("ボーカル", CardDetailParser.parseLessonType("x ボーカルレッスン y 確率大 z"))
        assertEquals("ダンス", CardDetailParser.parseLessonType("x ダンスレッスン y 確率中 z"))
        assertEquals("ビジュアル", CardDetailParser.parseLessonType("x ビジュアルレッスン y 確率小 z"))
    }

    @Test
    fun `レッスン種別は1文字の誤読まで許す`() {
        // 実測の OCR 崩れ（長音や濁点の化け）に相当する1手違い。
        assertEquals("ボーカル", CardDetailParser.parseLessonType("x ボオカルレッスン y 確率大 z"))
        assertEquals("ダンス", CardDetailParser.parseLessonType("x ダンスレッスソ y 確率中 z"))
    }

    @Test
    fun `レッスン種別は語彙外なら推測せずnull`() {
        assertNull(CardDetailParser.parseLessonType(""))
        assertNull(CardDetailParser.parseLessonType("x y z"))
        // 2語に寄ると決められない（推測で埋めない）。
        assertNull(CardDetailParser.parseLessonType("ボーカル ダンス"))
    }

    @Test
    fun `確率は確率の直後の1文字だけ読む`() {
        assertEquals("大", CardDetailParser.parseProbability("x ボーカルレッスン y 確率大 z"))
        assertEquals("中", CardDetailParser.parseProbability("x ダンスレッスン y 確率中 z"))
        assertEquals("小", CardDetailParser.parseProbability("x ビジュアルレッスン y 確率小 z"))
    }

    @Test
    fun `確率は1文字語彙なので寄せない`() {
        // 「確率」が無ければ、文中に大中小があっても読まない。
        assertNull(CardDetailParser.parseProbability("大 中 小"))
        // 直後が語彙外なら null（似た字に寄せない）。
        assertNull(CardDetailParser.parseProbability("確率x"))
        assertNull(CardDetailParser.parseProbability(""))
    }

    @Test
    fun `本文は構造化せず帯のまま並べる`() {
        val read = CardDetailParser.parse(
            supportLine = "x ボーカルレッスン y 確率大 z",
            eventName = "event-a",
            effectLines = listOf("effect-1", "effect-2"),
            abilityCells = listOf("ab-1", "ab-2", "ab-3", "ab-4", "ab-5", "ab-6"),
        )
        assertEquals("ボーカル", read.lessonType)
        assertEquals("大", read.probability)
        assertEquals("event-a", read.eventName)
        assertEquals(listOf("effect-1", "effect-2"), read.effects)
        assertEquals(listOf("ab-1", "ab-2", "ab-3", "ab-4", "ab-5", "ab-6"), read.abilities)
    }

    @Test
    fun `セルの複数行は区切りで繋ぎ空の帯は位置のまま残す`() {
        // 1セルが2〜3行に割れる実測（M3-1 のアビリティ帯）に対応する。
        assertEquals("line-1 / line-2", CardDetailParser.cleanCell("line-1\nline-2"))
        val read = CardDetailParser.parse(
            supportLine = "",
            eventName = "  event-a  ",
            effectLines = listOf("effect-1", "   "),
            abilityCells = listOf("", "ab-2", "", "", "", ""),
        )
        assertNull(read.lessonType)
        assertNull(read.probability)
        assertEquals("event-a", read.eventName)
        // 空の帯は詰めない（後続の帯番号がずれない）。
        assertEquals(2, read.effects.size)
        assertEquals(6, read.abilities.size)
        assertEquals("ab-2", read.abilities[1])
        assertTrue(read.abilities[0].isEmpty())
    }
}
