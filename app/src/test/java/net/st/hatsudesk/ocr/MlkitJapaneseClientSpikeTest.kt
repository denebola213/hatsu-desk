package net.st.hatsudesk.ocr

import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import org.junit.Assert.assertNotNull
import org.junit.Ignore
import org.junit.Test

/**
 * spike/mlkit-size 用の最小ドライバ。UI・抽出ロジックは作らない。
 *
 * 実測結果: 素の JVM ユニットテストでは生成できない。
 * TextRecognition.getClient() が MlKitContext を要求し、
 * "java.lang.IllegalStateException: MlKitContext has not been initialized"
 * で落ちる。MlKitContext はアプリ起動時 (ContentProvider) に初期化されるため、
 * 生成の確認には実機または instrumented test が必要 (本 spike では未実施)。
 */
class MlkitJapaneseClientSpikeTest {

    @Ignore("Requires Android runtime: MlKitContext is not initialized in plain JVM tests")
    @Test
    fun `generate Japanese recognizer client`() {
        val client = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        assertNotNull(client)
        client.close()
    }
}
