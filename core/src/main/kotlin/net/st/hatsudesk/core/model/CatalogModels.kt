package net.st.hatsudesk.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `card_master` 表。`cards/<card_id>.json` の1ファイルの中身。
 *
 * カード辞書は端末で育つ。外部キーは持たず、欠けた参照は「未詳」として扱う（ADR 0004）。
 */
@Serializable
data class CardMaster(
    @SerialName("card_id") val cardId: String,
    val kind: String? = null,
    val name: String? = null,
    @SerialName("char_id") val charId: String? = null,
    val rarity: String? = null,
    @SerialName("lesson_type") val lessonType: String? = null,
    val probability: Double? = null,
    val attr: String? = null,
    val cost: Int? = null,
    val condition: String? = null,
    val source: String? = null,
    @SerialName("detail_ok") val detailOk: Boolean = false,
    // イベント名帯の原文（`CardDetail.eventName`）。構造化しない（設計 §8.5）。
    // 読めなかったら null（「未取得」）。空文字では書かず、旧形式の空文字が
    // 来たら null として読む（ADR 0023）。
    @Serializable(with = BlankAsNullStringSerializer::class)
    @SerialName("event_name") val eventName: String? = null,
    // イベント効果帯の原文（帯ごとに1件）。読めた帯だけを並べ、
    // 読めなかった帯を空文字で埋めない（ADR 0023）。
    val effects: List<String> = emptyList(),
    // アビリティ6セル帯の原文。読めたセルだけを並べる（ADR 0023）。
    val abilities: List<String> = emptyList(),
    // OCR の確率ラベル（大／中／小）。既存の `probability`（`Double?`、wiki 由来の
    // 数値）とは別物なので型を変えず、ラベル側を足す。
    @SerialName("probability_label") val probabilityLabel: String? = null,
)

/** `ranking` 表。公演 × シーズン × 難易度 × Pアイドル。 */
@Serializable
data class Ranking(
    val id: String,
    @SerialName("production_id") val productionId: String,
    val season: String? = null,
    val difficulty: String? = null,
    /** producer / p_idol */
    val kind: String? = null,
    @SerialName("p_idol_char_id") val pIdolCharId: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("captured_at") val capturedAt: String? = null,
)
