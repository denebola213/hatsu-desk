package net.st.hatsudesk.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.st.hatsudesk.core.ingest.CardIngest
import net.st.hatsudesk.core.store.CaptureFile
import net.st.hatsudesk.core.store.CaptureStore
import net.st.hatsudesk.data.RunRepository
import net.st.hatsudesk.ingest.CardIngestSave
import net.st.hatsudesk.ingest.CardIngestState
import net.st.hatsudesk.ocr.DeckFeature
import net.st.hatsudesk.ocr.DeckKind
import net.st.hatsudesk.ocr.DeckOutcome
import net.st.hatsudesk.ocr.DeckRecognizer
import net.st.hatsudesk.ocr.DeckSlot
import net.st.hatsudesk.ocr.PixelRect
import net.st.hatsudesk.ocr.readCardDetail
import java.io.File

/**
 * 取り込み画面（Issue #77 の A）。未登録の枠に詳細を紐付けて辞書を育てる。
 *
 * 流れ: 対象の枠とハッシュ → 詳細のキャプチャを1枚選ぶ → 読み取り結果の
 * プレビュー（編集はしない）→ `card_id` を直せる → 「登録」で `CardMaster` と
 * 辞書1件を保存し、その枠が `MATCHED` になることを画面に出す。
 *
 * 状態遷移は [CardIngestState]（composable の外。JVM で回せる）。ここは表示と
 * I/O の結線だけを持つ（`OcrConfirmScreen` の流儀）。
 */
@Composable
fun CardIngestScreen(
    repository: RunRepository,
    filesDir: File,
    slotId: String,
    feature: DeckFeature,
    onBack: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var captures by remember { mutableStateOf<List<CaptureFile>>(emptyList()) }
    var capturesFailed by remember { mutableStateOf(false) }
    var selectedName by rememberSaveable(slotId) { mutableStateOf<String?>(null) }

    var session by remember(slotId, feature.hash) { mutableStateOf(CardIngestState(slotId, feature.hash)) }
    var reading by remember { mutableStateOf(false) }
    var readFailure by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveFailure by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        captures = runCatching { CaptureStore(filesDir.toPath()).list() }.getOrElse {
            capturesFailed = true
            emptyList()
        }
        if (selectedName == null) selectedName = captures.lastOrNull()?.name
    }

    fun startReading() {
        val name = selectedName ?: return
        scope.launch {
            reading = true
            readFailure = null
            try {
                val assets = context.assets
                val image = File(File(filesDir, "captures"), name)
                val read = withContext(Dispatchers.Default) {
                    readCardDetail(assets, filesDir, image)
                }
                session = session.withDetail(read.detail)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                readFailure = describeFailure(error)
            } finally {
                reading = false
            }
        }
    }

    fun register() {
        val master = session.buildMaster() ?: return
        scope.launch {
            saving = true
            saveFailure = null
            try {
                val dictionary = withContext(Dispatchers.IO) { DeckRecognizer.load(filesDir) }
                val next = CardIngestSave.save(
                    master = master,
                    dictionary = dictionary,
                    feature = feature,
                    writeCard = { repository.saveCard(it) },
                    writeDictionary = { current, slotFeature, cardId ->
                        withContext(Dispatchers.IO) {
                            DeckRecognizer.addAndSave(filesDir, current, slotFeature, cardId)
                        }
                    },
                    deleteCard = { repository.deleteCard(it) },
                )
                // 登録直後にその枠を照合し、MATCHED になることを画面に出す。
                // 特徴は取り込み元そのままなので `Bitmap` を作り直さない。
                val slot = DeckSlot(
                    id = slotId,
                    kind = if (slotId.startsWith("M")) DeckKind.MEMORY else DeckKind.SUPPORT,
                    rect = PixelRect(0, 0, 1, 1),
                )
                val hit = DeckRecognizer.recogniseSlotFromFeature(slot, feature, next)
                session = session.markSaved(
                    cardId = master.cardId,
                    matched = hit.outcome == DeckOutcome.MATCHED && hit.matchedId == master.cardId,
                )
                onSaved()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                saveFailure = describeFailure(error)
            } finally {
                saving = false
            }
        }
    }

    ScreenFrame(title = "取込", onBack = onBack) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                "未登録の枠に、詳細の読み取りを紐付けて辞書に登録します。",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))

            SectionTitle("枠")
            Field("枠", session.slotId)
            Field("ハッシュ", session.slotHashHex)

            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = session.cardId,
                onValueChange = { session = session.withCardId(it) },
                label = { Text("カード番号") },
                supportingText = { Text("既定値 ${CardIngest.defaultCardId(feature.hash)}。管理IDに差し替えられます") },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(12.dp))
            SectionTitle("詳細")
            if (capturesFailed) {
                Text("キャプチャの一覧を読めませんでした", style = MaterialTheme.typography.titleSmall)
            } else if (captures.isEmpty()) {
                Text("キャプチャがありません。投影タブで1枚保存してください。")
            } else {
                CapturePicker(
                    captures = captures,
                    selectedName = selectedName,
                    onSelect = { selectedName = it },
                )
            }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = ::startReading,
                enabled = !reading && !saving && selectedName != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (reading) "読み取り中" else "この詳細を読み取る") }

            readFailure?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text("読み取りに失敗しました", style = MaterialTheme.typography.titleSmall)
                Text(message, style = MaterialTheme.typography.bodySmall)
            }

            session.detail?.let { read ->
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                SectionTitle("読取結果")
                Text(
                    "保存される値をそのまま出します。ここでは直せません。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Field("レッスン種別", read.lessonType ?: "未取得")
                Field("確率", read.probability ?: "未取得")
                val master = session.buildMaster()
                Field("イベント名", master?.eventName?.takeIf { it.isNotBlank() } ?: "未取得")
                EffectsPreview("効果", master?.effects ?: emptyList())
                EffectsPreview("アビリティ", master?.abilities ?: emptyList())
            }

            Spacer(Modifier.height(12.dp))
            saveFailure?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text("保存に失敗しました", style = MaterialTheme.typography.titleSmall)
                Text(message, style = MaterialTheme.typography.bodySmall)
            }
            session.savedCardId?.let { cardId ->
                Spacer(Modifier.height(8.dp))
                Text(
                    if (session.matchedAfterSave) {
                        "登録しました（${session.slotId} は MATCHED）: $cardId"
                    } else {
                        "登録しましたが ${session.slotId} が MATCHED になりません: $cardId"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                Button(
                    enabled = !saving && !reading && session.detail != null,
                    onClick = ::register,
                ) {
                    Text(if (saving) "登録中" else "登録")
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onBack, enabled = !saving) { Text("やめる") }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun EffectsPreview(label: String, lines: List<String>) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        if (lines.isEmpty()) {
            Text("未取得", style = MaterialTheme.typography.bodyLarge)
        } else {
            lines.forEach { line ->
                Text(line, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
