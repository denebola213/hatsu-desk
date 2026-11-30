package net.st.hatsudesk.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.st.hatsudesk.core.aggregate.RunIngest
import net.st.hatsudesk.ocr.DeckFeature
import net.st.hatsudesk.ocr.DeckKind
import net.st.hatsudesk.ocr.DeckOutcome
import net.st.hatsudesk.ocr.DeckRecognizer
import net.st.hatsudesk.ocr.DeckSlotResult
import net.st.hatsudesk.ocr.deckSlots
import net.st.hatsudesk.ocr.defaultScreenTemplate
import net.st.hatsudesk.ocr.memoryRoiFor
import net.st.hatsudesk.ocr.supportRoiFor
import net.st.hatsudesk.ocr.undeterminedSlotsLine
import net.st.hatsudesk.ocr.unregisteredSlotsLine
import net.st.hatsudesk.core.model.RunDocument
import net.st.hatsudesk.core.store.CaptureFile
import net.st.hatsudesk.core.store.CaptureStore
import net.st.hatsudesk.data.RunRepository
import net.st.hatsudesk.ocr.LoadedTemplate
import net.st.hatsudesk.ocr.OcrConfirmRow
import net.st.hatsudesk.ocr.PointEdit
import net.st.hatsudesk.core.parse.RankingOcr
import net.st.hatsudesk.ocr.GradeEdit
import net.st.hatsudesk.ocr.TesseractOcr
import net.st.hatsudesk.ocr.resolveGrade
import net.st.hatsudesk.ocr.applyEdits
import net.st.hatsudesk.ocr.loadOrCreate
import net.st.hatsudesk.ocr.resolvePoint
import net.st.hatsudesk.ocr.toConfirmRows
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * 読み取りの確認画面。投影タブは変えず、ここから入る（設計 §4 は不変）。
 *
 * 流れ: 直近のキャプチャ PNG（または指定の1枚）→ `regions.json` の行帯で切り出し →
 * 行ごとに Tesseract → [確認・修正][OcrConfirmRow] → [RunIngest] で保存。
 *
 * - 抽出した行を並べ、評価点は直せる。読めた行は「読めた」、読めなかった行は「不明」。
 * - 直さずに保存もできる（編集欄の初期値は読めた値）。
 * - 保存・重複・不明の件数を出す。
 */
@Composable
fun OcrConfirmScreen(
    repository: RunRepository,
    filesDir: File,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    onIngest: (slotId: String, feature: DeckFeature) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var captures by remember { mutableStateOf<List<CaptureFile>>(emptyList()) }
    var capturesFailed by remember { mutableStateOf(false) }
    var selectedName by rememberSaveable { mutableStateOf<String?>(null) }
    var template by remember { mutableStateOf<LoadedTemplate?>(null) }

    var reading by remember { mutableStateOf(false) }
    var readFailure by remember { mutableStateOf<String?>(null) }
    var rows by remember { mutableStateOf<List<OcrConfirmRow>>(emptyList()) }
    var hasRead by remember { mutableStateOf(false) }
    var readInfo by remember { mutableStateOf<TesseractOcr.OcrRead?>(null) }
    // 編成枠の読み取り結果（未登録の枠の入口と、保存時の記録に使う）。空なら未読。
    var deckResults by remember { mutableStateOf<List<DeckSlotResult>>(emptyList()) }
    // 枠ごとの特徴（取り込み画面へ渡す。白紙・単色で取れない枠は null）。
    var deckFeatures by remember { mutableStateOf<Map<String, DeckFeature?>>(emptyMap()) }

    var rankingId by rememberSaveable { mutableStateOf("") }
    var editInvalid by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailure by remember { mutableStateOf<String?>(null) }
    var saveResult by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        captures = runCatching { CaptureStore(filesDir.toPath()).list() }.getOrElse {
            capturesFailed = true
            emptyList()
        }
        if (selectedName == null) selectedName = captures.lastOrNull()?.name
        template = runCatching {
            withContext(Dispatchers.IO) { loadOrCreate(filesDir) }
        }.getOrNull()
    }

    fun startReading() {
        val current = template?.template ?: return
        val name = selectedName ?: return
        scope.launch {
            reading = true
            readFailure = null
            saveResult = null
            try {
                val assets = context.assets
                val image = File(File(filesDir, "captures"), name)
                val result = withContext(Dispatchers.Default) {
                    TesseractOcr.read(assets, filesDir, image, current)
                }
                readInfo = result
                rows = toConfirmRows(result.template.firstRank, result)
                hasRead = true
                // 編成枠も同じ画像から読む。失敗しても行の読み取りは残す。
                val deck = withContext(Dispatchers.Default) { readDeckSlots(image, filesDir) }
                deckResults = deck.results
                deckFeatures = deck.features
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                readFailure = describeFailure(error)
            } finally {
                reading = false
            }
        }
    }

    fun save() {
        val edited = applyEdits(rows)
        if (edited == null) {
            editInvalid = true
            saveFailure = null
            return
        }
        editInvalid = false
        scope.launch {
            saving = true
            saveFailure = null
            try {
                val existing = withContext(Dispatchers.IO) { repository.loadAllRuns() }
                val result = RunIngest.collect(
                    rankingId = rankingId.trim(),
                    sessionId = newOcrSessionId(),
                    rows = edited,
                    existing = existing,
                    unregistered = unregisteredOf(deckResults, deckFeatures),
                )
                withContext(Dispatchers.IO) {
                    result.runs.forEach { run -> repository.save(RunDocument(run = run)) }
                }
                saveResult = "保存${result.runs.size}件・重複${result.skippedDuplicate}件・不明${result.skippedUnknown}件"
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

    ScreenFrame(title = "読取", onBack = onBack) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                "キャプチャからランキングを読み取ります。保存する前に、評価点は直せます。",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))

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

            template?.let { loaded ->
                Spacer(Modifier.height(8.dp))
                Text(describeTemplate(loaded), style = MaterialTheme.typography.bodySmall)
            }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = ::startReading,
                enabled = !reading && selectedName != null && template != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (reading) "読み取り中" else "この画像を読み取る") }

            readFailure?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text("読み取りに失敗しました", style = MaterialTheme.typography.titleSmall)
                Text(message, style = MaterialTheme.typography.bodySmall)
            }

            if (hasRead) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                SectionTitle("確認")
                readInfo?.let { info ->
                    Text(describeRead(info), style = MaterialTheme.typography.bodySmall)
                }
                undeterminedSlotsLine(deckResults)?.let { line ->
                    Text(line, style = MaterialTheme.typography.titleSmall)
                }
                unregisteredSlotsLine(deckResults)?.let { line ->
                    Text(line, style = MaterialTheme.typography.titleSmall)
                }
                deckResults
                    .filter { it.outcome == DeckOutcome.UNREGISTERED }
                    .forEach { result ->
                        val feature = deckFeatures[result.slot] ?: return@forEach
                        TextButton(onClick = { onIngest(result.slot, feature) }) {
                            Text("この枠（${result.slot}）にカードを登録する")
                        }
                    }
                Text(
                    "評価点が読めなかった行は「不明」。埋めれば保存できます。空欄のままは不明として数えます。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                rows.forEachIndexed { index, row ->
                    OcrRowEditor(
                        row = row,
                        onEdit = { edited ->
                            rows = rows.toMutableList().also { it[index] = row.copy(editedPoint = edited) }
                        },
                        onGradeEdit = { edited ->
                            rows = rows.toMutableList().also { it[index] = row.copy(editedGrade = edited) }
                        },
                    )
                    if (index < rows.lastIndex) HorizontalDivider()
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = rankingId,
                    onValueChange = { rankingId = it },
                    label = { Text("ランキング") },
                    supportingText = { Text("公演・シーズン・難易度などをまとめた識別子") },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (editInvalid) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "評価点に数字でない文字があります。直してから保存してください。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                saveFailure?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text("保存に失敗しました", style = MaterialTheme.typography.titleSmall)
                    Text(message, style = MaterialTheme.typography.bodySmall)
                }
                saveResult?.let { result ->
                    Spacer(Modifier.height(8.dp))
                    Text(result, style = MaterialTheme.typography.titleSmall)
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth()) {
                    Button(enabled = !saving && !reading, onClick = ::save) {
                        Text(if (saving) "保存中" else "保存")
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onBack, enabled = !saving) { Text("やめる") }
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@Composable
internal fun CapturePicker(captures: List<CaptureFile>, selectedName: String?, onSelect: (String) -> Unit) {
    Text("画像（新しい順）", style = MaterialTheme.typography.labelMedium)
    Spacer(Modifier.height(4.dp))
    // 件数は 1000 件以下を想定しているが、一覧に出すのは直近の20件に絞る。
    captures.takeLast(20).reversed().forEach { file ->
        val selected = file.name == selectedName
        TextButton(onClick = { onSelect(file.name) }) {
            Text((if (selected) "● " else "○ ") + file.name)
        }
    }
}

@Composable
private fun OcrRowEditor(row: OcrConfirmRow, onEdit: (String) -> Unit, onGradeEdit: (String) -> Unit) {
    val known = row.evalPoint != null
    val invalid = resolvePoint(row.editedPoint) is PointEdit.Invalid
    val gradeInvalid = resolveGrade(row.editedGrade) is GradeEdit.Invalid
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${row.rank}位",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (known) "読めた" else "不明",
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = row.editedPoint,
            onValueChange = onEdit,
            label = { Text("評価点") },
            isError = invalid,
            supportingText = if (invalid) {
                { Text("数字で入れてください（空欄は不明）") }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = row.editedGrade,
            onValueChange = onGradeEdit,
            label = { Text("グレード") },
            isError = gradeInvalid,
            supportingText = {
                Text(
                    when {
                        gradeInvalid -> "候補は ${RankingOcr.GRADES.joinToString(" / ")} です（空欄は不明）"
                        row.gradeCandidates.isEmpty() && row.grade == null -> "アイコンから読めませんでした"
                        else -> "読めた候補: ${row.gradeCandidates.joinToString(" / ")}"
                    },
                )
            },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        if (row.ocrText.isNotBlank()) {
            Text("原文: ${row.ocrText.trim()}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun newOcrSessionId(): String {
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    val suffix = UUID.randomUUID().toString().replace("-", "").take(6)
    return "ocr-$stamp-$suffix"
}

/** 読み取り前の案内。行帯をどう決めるか（自動・手動）を隠さない。 */
private fun describeTemplate(loaded: LoadedTemplate): String {
    val template = loaded.template
    val manual = "先頭${template.firstRank}位・${template.rows.size}行"
    return when {
        template.autoDetect && loaded.fromDefaults ->
            "読み取り位置は画像から自動で決めます（外れたら既定値の${manual}を使います）"
        template.autoDetect ->
            "読み取り位置は画像から自動で決めます（外れたら files/regions.json の${manual}）"
        loaded.fromDefaults ->
            "読み取り位置は既定値で固定（自動検出は切。files/regions.json を直すと変わります）"
        else ->
            "読み取り位置は files/regions.json で固定（$manual）"
    }
}

/** 読み取り後に出す。行帯が自動で決まったのか、JSON の値だったのか。 */
private fun describeRead(result: TesseractOcr.OcrRead): String =
    if (result.autoDetected) {
        "行帯は画像から決めました（${result.template.rows.size}行）"
    } else {
        "行帯は files/regions.json（先頭${result.template.firstRank}位・${result.template.rows.size}行）"
    }

/**
 * 同じ画像から編成10枠を読む。結果と枠ごとの特徴を返す。
 *
 * 失敗（画像が画面Bでない・辞書が無い・枠が切れない）のいずれも空
 * （行の読み取りは残す）。ROI の座標は変えない
 * （ADR 0020 の裁定: 重なりを受け入れる）。
 */
private data class DeckRead(
    val results: List<DeckSlotResult>,
    val features: Map<String, DeckFeature?>,
)

private fun readDeckSlots(image: File, filesDir: File): DeckRead = runCatching {
    val bitmap = BitmapFactory.decodeFile(image.absolutePath) ?: return DeckRead(emptyList(), emptyMap())
    try {
        val dictionary = DeckRecognizer.load(filesDir)
        val slots = deckSlots(defaultScreenTemplate(), bitmap.width, bitmap.height)
        val features = mutableMapOf<String, DeckFeature?>()
        val results = slots.map { slot ->
            fun undetermined(): DeckSlotResult {
                features[slot.id] = null
                return DeckSlotResult(
                    slot = slot.id,
                    kind = slot.kind,
                    outcome = DeckOutcome.UNDETERMINED,
                )
            }
            val roiRect = if (slot.kind == DeckKind.SUPPORT) {
                supportRoiFor(slot.rect)
            } else {
                memoryRoiFor(slot.rect)
            } ?: return@map undetermined()
            if (roiRect.width < 8 || roiRect.height < 8) {
                return@map undetermined()
            }
            val roi = runCatching {
                Bitmap.createBitmap(bitmap, roiRect.x, roiRect.y, roiRect.width, roiRect.height)
            }.getOrNull() ?: return@map undetermined()
            try {
                // 特徴は取り込み画面へ渡すのでここで掴み、照合は
                // `recogniseSlot` と同じ分岐（`recogniseSlotFromFeature`）に回す。
                val feature = DeckRecognizer.feature(roi)
                features[slot.id] = feature
                DeckRecognizer.recogniseSlotFromFeature(slot, feature, dictionary)
            } finally {
                if (roi !== bitmap) roi.recycle()
            }
        }
        DeckRead(results, features)
    } finally {
        bitmap.recycle()
    }
}.getOrDefault(DeckRead(emptyList(), emptyMap()))

/**
 * 保存時に run に残す未登録の枠。枠IDとハッシュだけで、画像パスを持たない。
 */
private fun unregisteredOf(
    results: List<DeckSlotResult>,
    features: Map<String, DeckFeature?>,
): List<net.st.hatsudesk.core.model.UnregisteredSlot> = results.mapNotNull { result ->
    net.st.hatsudesk.ingest.unregisteredSlotOf(result, features[result.slot]?.hash)
}
