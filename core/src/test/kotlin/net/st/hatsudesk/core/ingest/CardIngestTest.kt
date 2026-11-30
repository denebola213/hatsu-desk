package net.st.hatsudesk.core.ingest

import kotlinx.serialization.json.Json
import net.st.hatsudesk.core.model.CardMaster
import net.st.hatsudesk.core.parse.CardDetail
import net.st.hatsudesk.core.store.DocumentStore
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [CardIngest] のテスト。
 *
 * 期待値にゲームの固有名詞（カード名・イベント名・効果文）は書かない。
 * 語彙と構造だけを検査し、本文の帯は明らかに合成と分かる ASCII で渡す。
 */
class CardIngestTest {

    private val tempDirs = mutableListOf<java.nio.file.Path>()

    private fun newRoot(): java.nio.file.Path {
        val dir = createTempDirectory(prefix = "card-ingest-test-")
        tempDirs.add(dir)
        return dir
    }

    @AfterTest
    fun cleanUp() {
        for (dir in tempDirs) {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
        tempDirs.clear()
    }

    private fun detail() = CardDetail(
        lessonType = "ボーカル",
        probability = "大",
        eventName = "event-a",
        effects = listOf("effect-1", "effect-2"),
        abilities = listOf("ab-1", "ab-2", "ab-3", "ab-4", "ab-5", "ab-6"),
    )

    @Test
    fun `詳細と枠ハッシュからカードを作る`() {
        val master = CardIngest.from(detail(), slotHash = 0x1234L)
        assertEquals("CD-0000000000001234", master.cardId)
        assertEquals("ボーカル", master.lessonType)
        // OCR のラベルは数値の probability には入れない。
        assertNull(master.probability)
        assertEquals("大", master.probabilityLabel)
        assertEquals("event-a", master.eventName)
        assertEquals(listOf("effect-1", "effect-2"), master.effects)
        assertEquals(listOf("ab-1", "ab-2", "ab-3", "ab-4", "ab-5", "ab-6"), master.abilities)
        assertTrue(master.detailOk)
    }

    @Test
    fun `既定のcard_idは16桁の16進で人が差し替えられる`() {
        // 0詰め（小さいハッシュでも桁が揃う）。
        assertEquals("CD-0000000000000001", CardIngest.defaultCardId(1L))
        // 最上位ビットの立つハッシュも符号なし16桁。
        assertEquals("ffffffffffffffff", CardIngest.defaultCardId(-1L).removePrefix("CD-"))
        assertTrue(CardIngest.defaultCardId(-1L).matches(Regex("CD-[0-9a-f]{16}")))
        // カード名を鍵にしない（読めない前提。ADR 0021）。
        // 同じ詳細でも枠が違えば別 id（別画面の撮り直しは人の紐付けで直す。ADR 0022）。
        val a = CardIngest.from(detail(), slotHash = 0x1111L)
        val b = CardIngest.from(detail(), slotHash = 0x2222L)
        assertTrue(a.cardId != b.cardId)
    }

    @Test
    fun `既定のcard_idは保存できる形で往復する`() {
        val store = DocumentStore(newRoot())
        val master = CardIngest.from(detail(), slotHash = 0xABCDL)
        // requireSafeId を通る（`/` `\` を含まず、空でない）。通らなければここで落ちる。
        store.saveCard(master)
        assertEquals(master, store.loadCard(master.cardId))
    }

    @Test
    fun `人が付けたcard_idで差し替えられる`() {
        val master = CardIngest.from(detail(), slotHash = 0x1111L, cardId = "SP_SSR_0001")
        assertEquals("SP_SSR_0001", master.cardId)
    }

    @Test
    fun `既存のcards JSONは欠けたまま読めて既定で埋まる`() {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        // 新しいキーの無い旧形式（M3-1 までの cards/<id>.json 相当）。
        val old = """{"card_id":"card-1","kind":"support","name":"x","detail_ok":true}"""
        val back = json.decodeFromString(CardMaster.serializer(), old)
        assertEquals("card-1", back.cardId)
        assertNull(back.eventName)
        assertEquals(emptyList(), back.effects)
        assertEquals(emptyList(), back.abilities)
        assertNull(back.probabilityLabel)
    }

    @Test
    fun `旧形式の空文字のevent_nameはnullとして読む`() {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        val old = """{"card_id":"card-1","event_name":"","detail_ok":true}"""
        val back = json.decodeFromString(CardMaster.serializer(), old)
        assertNull(back.eventName)
    }

    @Test
    fun `読めなかった帯は空文字で残さない`() {
        val sparse = detail().copy(eventName = "  ", effects = listOf("", "effect-2", " "), abilities = listOf("ab-1", ""))
        val master = CardIngest.from(sparse, slotHash = 0x1234L)
        assertNull(master.eventName)
        assertEquals(listOf("effect-2"), master.effects)
        assertEquals(listOf("ab-1"), master.abilities)
    }

    @Test
    fun `書き出したJSONに空文字のevent_nameは無い`() {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        val sparse = detail().copy(eventName = "", effects = emptyList(), abilities = emptyList())
        val text = json.encodeToString(CardMaster.serializer(), CardIngest.from(sparse, slotHash = 1L))
        assertTrue("\"event_name\":\"\"" !in text)
    }

    @Test
    fun `新しいフィールドはJSONで往復する`() {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        val master = CardIngest.from(detail(), slotHash = 0x1234L)
        val text = json.encodeToString(CardMaster.serializer(), master)
        assertTrue(text.contains("\"event_name\""))
        assertTrue(text.contains("\"probability_label\""))
        assertEquals(master, json.decodeFromString(CardMaster.serializer(), text))
    }
}
