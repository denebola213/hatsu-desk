package net.st.hatsudesk.core.ingest

import net.st.hatsudesk.core.model.CardMaster
import net.st.hatsudesk.core.parse.CardDetail

/**
 * 詳細の読み取り（[CardDetail]）＋編成の枠ハッシュから辞書の材料を作る（純関数）。
 *
 * `:core` は `DeckTemplate` を知らない（`:app` にある。ADR 0007）。ここが返すのは
 * [CardMaster] だけ。辞書への追加は `:app` 側で
 * `DeckRecognizer.add(dictionary, feature, cardId)` を呼ぶ。`:core` に双子を作らない。
 *
 * `card_id` の既定値は `CD-` + 枠ハッシュの16進16桁（0詰め・小文字）。
 * カード名を鍵にしないのは、名前が読めない前提だから（ADR 0021）。同じカードを
 * 別画面から撮ると別 id になりうるので、人は差し替えられる前提の値として扱う。
 * 英数と `-` だけなので `DocumentStore.requireSafeId` を通る（`/` `\` を含まない）。
 */
object CardIngest {

    /** 枠ハッシュから既定の `card_id` を作る。 */
    fun defaultCardId(slotHash: Long): String =
        "CD-" + java.lang.Long.toUnsignedString(slotHash, 16).padStart(16, '0')

    /**
     * [detail] と枠ハッシュから [CardMaster] を作る。
     *
     * - `lessonType` はそのまま写す。`probability`（OCR の大／中／小）は数値の
     *   [CardMaster.probability] には入れず、[CardMaster.probabilityLabel] に入れる。
     * - 本文（イベント名・効果・アビリティ）は帯の行のまま持つ（設計 §8.5）。
     * - 読めなかった帯は null・空リストで表す。`eventName` の空文字は null にし、
     *   `effects` / `abilities` の空文字セルは落とす（空文字で埋めない。ADR 0023）。
     * - `cardId` を渡さなければ [defaultCardId]。人が差し替えられる前提の既定値。
     */
    fun from(
        detail: CardDetail,
        slotHash: Long,
        cardId: String = defaultCardId(slotHash),
    ): CardMaster = CardMaster(
        cardId = cardId,
        lessonType = detail.lessonType,
        probabilityLabel = detail.probability,
        eventName = detail.eventName.ifBlank { null },
        effects = detail.effects.filter { it.isNotBlank() },
        abilities = detail.abilities.filter { it.isNotBlank() },
        source = "detail",
        detailOk = true,
    )
}
