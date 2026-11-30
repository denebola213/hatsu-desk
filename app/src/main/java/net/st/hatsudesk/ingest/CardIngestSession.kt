package net.st.hatsudesk.ingest

import net.st.hatsudesk.core.ingest.CardIngest
import net.st.hatsudesk.core.model.CardMaster
import net.st.hatsudesk.core.model.UnregisteredSlot
import net.st.hatsudesk.core.parse.CardDetail
import net.st.hatsudesk.ocr.DeckDictionary
import net.st.hatsudesk.ocr.DeckFeature
import net.st.hatsudesk.ocr.DeckOutcome
import net.st.hatsudesk.ocr.DeckSlotResult

/**
 * 取り込み画面の状態機械（Issue #77 の A・D）。
 *
 * composable に状態遷移を埋めない（裁定2）。`Bitmap` を引数に取らず、
 * [DeckFeature]（編成の枠）と [CardDetail]（詳細の読み取り）を受けるので、
 * JVM の単体テストで選択→読み取り→保存→照合の経路を回せる。
 */
data class CardIngestState(
    /** 取り込む枠（S1..S6 / M1..M4）。 */
    val slotId: String,
    /** 枠 ROI の pHash。既定の `card_id` と表示の出所。 */
    val slotHash: Long,
    /** 詳細の読み取り結果。まだ読んでいなければ null。 */
    val detail: CardDetail? = null,
    /** 編集中の `card_id`。人が差し替えられる（空欄は既定値に戻る）。 */
    val cardId: String = CardIngest.defaultCardId(slotHash),
    /** 登録後に決まった `card_id`。未登録なら null。 */
    val savedCardId: String? = null,
    /** 登録直後にその枠が `MATCHED` になったか。 */
    val matchedAfterSave: Boolean = false,
) {
    /** 表示用のハッシュ（符号なし16進）。 */
    val slotHashHex: String get() = java.lang.Long.toUnsignedString(slotHash, 16)

    /** 実際に保存する `card_id`（空欄は既定値）。 */
    fun effectiveCardId(): String = cardId.ifBlank { CardIngest.defaultCardId(slotHash) }

    fun withDetail(read: CardDetail): CardIngestState = copy(detail = read)

    fun withCardId(edited: String): CardIngestState = copy(cardId = edited)

    /** [detail] が無ければ null（読み取り前の登録はしない）。 */
    fun buildMaster(): CardMaster? =
        detail?.let { CardIngest.from(it, slotHash, effectiveCardId()) }

    fun markSaved(cardId: String, matched: Boolean): CardIngestState =
        copy(savedCardId = cardId, matchedAfterSave = matched)
}

/**
 * `UNREGISTERED` の枠を run に残す1件に変える。特徴が取れない枠
 * （`UNDETERMINED` 相当）は null（記録しない）。
 */
fun unregisteredSlotOf(result: DeckSlotResult, hash: Long?): UnregisteredSlot? {
    if (result.outcome != DeckOutcome.UNREGISTERED) return null
    if (hash == null) return null
    return UnregisteredSlot(
        slot = result.slot,
        slotHash = java.lang.Long.toUnsignedString(hash, 16),
    )
}

/**
 * 取り込みの保存（`CardMaster` → 辞書の順。ADR 0023）。
 *
 * 辞書の書き込みに失敗したら、残った card を [deleteCard] で戻してから
 * 投げ直す（辞書だけ・card だけの半端を残さない）。書き込みは呼び出し側の
 * ラムダに寄せ、ここでは順序と後始末だけを固定する（JVM で回せる）。
 */
object CardIngestSave {
    suspend fun save(
        master: CardMaster,
        dictionary: DeckDictionary,
        feature: DeckFeature,
        writeCard: suspend (CardMaster) -> Unit,
        writeDictionary: suspend (DeckDictionary, DeckFeature, String) -> DeckDictionary,
        deleteCard: suspend (String) -> Unit,
    ): DeckDictionary {
        writeCard(master)
        try {
            return writeDictionary(dictionary, feature, master.cardId)
        } catch (error: Throwable) {
            runCatching { deleteCard(master.cardId) }
            throw error
        }
    }
}
