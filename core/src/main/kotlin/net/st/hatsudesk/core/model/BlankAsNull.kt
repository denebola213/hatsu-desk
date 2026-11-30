package net.st.hatsudesk.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * 空文字を null として読む `String?` の書式（`CardMaster.eventName` 用）。
 *
 * 読み取りで取れなかった帯は空文字で残さず null で持つ（ADR 0023）。書き込み側が
 * 空文字を書くことは無いが、旧形式（空文字で書かれた dev 用データ）が来たら null
 * として読む。書く側は null をそのまま書く（`explicitNulls = false` の store では
 * 省略され、読む側は既定の null に戻る）。
 */
object BlankAsNullStringSerializer : KSerializer<String?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("BlankAsNullString", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value)
    }

    override fun deserialize(decoder: Decoder): String? {
        if (!decoder.decodeNotNullMark()) {
            decoder.decodeNull()
            return null
        }
        return decoder.decodeString().ifBlank { null }
    }
}
