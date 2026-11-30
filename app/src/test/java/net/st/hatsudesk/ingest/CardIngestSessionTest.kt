package net.st.hatsudesk.ingest

import kotlinx.coroutines.runBlocking
import net.st.hatsudesk.core.ingest.CardIngest
import net.st.hatsudesk.core.model.CardMaster
import net.st.hatsudesk.core.parse.CardDetail
import net.st.hatsudesk.ocr.DeckDictionary
import net.st.hatsudesk.ocr.DeckFeature
import net.st.hatsudesk.ocr.DeckKind
import net.st.hatsudesk.ocr.DeckOutcome
import net.st.hatsudesk.ocr.DeckSlotResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 取り込み画面の状態機械（JVM 単体。`Bitmap` を使わない範囲）。
 *
 * 層3e では通せない UI の遷移（選択→読み取り→保存→照合）をここで固定し、
 * 層3e（`CardIngestRoundTripTest`）では実画像で同じ経路を通す（Issue #77）。
 */
class CardIngestSessionTest {

    private fun feature(hash: Long) = DeckFeature(hash = hash, histogram = null)

    private fun detail() = CardDetail(
        lessonType = "ボーカル",
        probability = "大",
        eventName = "event-a",
        effects = listOf("", "effect-2"),
        abilities = listOf("ab-1", ""),
    )

    private fun slot(id: String) = DeckSlotResult(slot = id, kind = DeckKind.SUPPORT, outcome = DeckOutcome.UNREGISTERED)

    @Test
    fun defaultCardIdComesFromTheSlotHash() {
        val state = CardIngestState(slotId = "S2", slotHash = 0x1234L)
        assertEquals("CD-0000000000001234", state.cardId)
        assertEquals("1234", state.slotHashHex)
        assertNull(state.detail)
        assertNull(state.buildMaster())
    }

    @Test
    fun blankCardIdFallsBackToTheDefault() {
        val state = CardIngestState(slotId = "S2", slotHash = 0x1234L, detail = detail())
            .withCardId("   ")
        assertEquals("CD-0000000000001234", state.effectiveCardId())
        assertEquals("CD-0000000000001234", state.buildMaster()?.cardId)
    }

    @Test
    fun editedCardIdIsUsedForSaving() {
        val state = CardIngestState(slotId = "S2", slotHash = 0x1234L, detail = detail())
            .withCardId("SP_SSR_0001")
        assertEquals("SP_SSR_0001", state.effectiveCardId())
        assertEquals("SP_SSR_0001", state.buildMaster()?.cardId)
    }

    @Test
    fun blankBandsAreDroppedBeforeSaving() {
        val master = CardIngestState(slotId = "S2", slotHash = 0x1234L, detail = detail()).buildMaster()
        // 読めなかった帯は空文字で残さない（プレビューと保存で同じ値を見る）。
        assertEquals(listOf("effect-2"), master?.effects)
        assertEquals(listOf("ab-1"), master?.abilities)
    }

    @Test
    fun savedStateKeepsTheMatchResult() {
        val state = CardIngestState(slotId = "S2", slotHash = 1L, detail = detail())
            .markSaved(cardId = "SP_SSR_0001", matched = true)
        assertEquals("SP_SSR_0001", state.savedCardId)
        assertTrue(state.matchedAfterSave)
    }

    @Test
    fun onlyUnregisteredSlotsAreRecordedWithoutImagePaths() {
        val matched = DeckSlotResult("S1", DeckKind.SUPPORT, DeckOutcome.MATCHED, matchedId = "SP_SSR_0001")
        val undetermined = DeckSlotResult("M1", DeckKind.MEMORY, DeckOutcome.UNDETERMINED)
        assertNull(unregisteredSlotOf(matched, 0x1111L))
        assertNull(unregisteredSlotOf(undetermined, null))
        assertNull(unregisteredSlotOf(slot("S3"), null))

        val kept = unregisteredSlotOf(slot("S3"), 0xABCDL)
        assertEquals("S3", kept?.slot)
        assertEquals("abcd", kept?.slotHash)
    }

    @Test
    fun dictionaryFailureRollsBackTheSavedCard() = runBlocking {
        val calls = mutableListOf<String>()
        val master: CardMaster = CardIngest.from(detail(), slotHash = 1L, cardId = "SP_SSR_0001")
        try {
            CardIngestSave.save(
                master = master,
                dictionary = DeckDictionary(),
                feature = feature(1L),
                writeCard = { calls.add("card:${it.cardId}") },
                writeDictionary = { _, _, _ ->
                    calls.add("dictionary")
                    throw IllegalStateException("辞書の書き込みに失敗")
                },
                deleteCard = { calls.add("delete:$it") },
            )
            fail("辞書の失敗が投げ直されない")
        } catch (e: IllegalStateException) {
            assertEquals("辞書の書き込みに失敗", e.message)
        }
        // card を書いてから辞書に行き、失敗では card を戻す（順序の固定）。
        assertEquals(listOf("card:SP_SSR_0001", "dictionary", "delete:SP_SSR_0001"), calls)
    }

    @Test
    fun successfulSaveKeepsTheCard() = runBlocking {
        val calls = mutableListOf<String>()
        val master: CardMaster = CardIngest.from(detail(), slotHash = 1L, cardId = "SP_SSR_0001")
        val next = CardIngestSave.save(
            master = master,
            dictionary = DeckDictionary(),
            feature = feature(1L),
            writeCard = { calls.add("card:${it.cardId}") },
            writeDictionary = { dictionary, slotFeature, id ->
                calls.add("dictionary:$id")
                dictionary.copy(templates = dictionary.templates + slotFeature.toTemplate(id))
            },
            deleteCard = { calls.add("delete:$it") },
        )
        assertEquals(listOf("card:SP_SSR_0001", "dictionary:SP_SSR_0001"), calls)
        assertEquals(listOf("SP_SSR_0001"), next.templates.map { it.id })
    }

    @Test
    fun cardFailureSkipsTheDictionary() = runBlocking {
        val calls = mutableListOf<String>()
        val master: CardMaster = CardIngest.from(detail(), slotHash = 1L, cardId = "SP_SSR_0001")
        try {
            CardIngestSave.save(
                master = master,
                dictionary = DeckDictionary(),
                feature = feature(1L),
                writeCard = { throw IllegalStateException("card の書き込みに失敗") },
                writeDictionary = { dictionary, _, _ ->
                    calls.add("dictionary")
                    dictionary
                },
                deleteCard = { calls.add("delete:$it") },
            )
            fail("card の失敗が投げ直されない")
        } catch (e: IllegalStateException) {
            assertEquals("card の書き込みに失敗", e.message)
        }
        assertTrue(calls.isEmpty())
        // card 自体が書けていないので後始末の削除は要らない。
        assertFalse(calls.any { it.startsWith("delete:") })
    }
}
