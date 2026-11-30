# ADR 0023: 取り込み画面の未取得の表現と保存の順序

- 状態: 採用（2026-11-30）
- 関連: Issue #77、ADR 0009（辞書は詳細撮影で育てる）・ADR 0021（カード名は辞書の鍵にしない）・ADR 0022（紐付けは人が枠を選ぶ）、設計 §8・§13 の M3

## 背景

M3-2（#75）で保存層ができたが、未取得の帯をどう持つかは決めていなかった
（`CardMaster.eventName` は空文字既定、`effects` / `abilities` は位置を保つため
空文字セルを残す）。M3-3（#77）で人が画面から登録する段になり、表示の
「未取得」と保存の形を先に決める必要がある。あわせて、辞書の書き込みが
半端に残る経路（`addAndSave` の直接上書き）と、未登録の枠をどこに残すかも
片付ける。

## 決定

1. **未取得は `null` で表す。** `CardMaster.eventName` を `String?` にし、
   読めなかったら `null`（`""` にしない）。`effects` / `abilities` は読めた
   セルだけを並べ、欠けたセルを空文字で埋めない。読み取り側（`CardDetail`・
   `CardDetailParser`）は位置を保つまま変えない。位置の詰めは辞書の材料に
   する段（`CardIngest.from`）で落とす。画面は `null`・空・空リストを
   「未取得」と出す。
2. **旧形式の `""` は `null` として読む。** まだ実運用の保存データは無いが、
   dev 用に書かれた `cards/*.json` が `""` のまま残っている可能性がある。
   書式（`BlankAsNullStringSerializer`）が `""`・空白だけを `null` に寄せる。
   移行作業は要らない。書く側が `""` を書くことは無い（層1 で固定）。
3. **UI の状態遷移は composable に埋めない。** `CardIngestState`
   （選択中の枠・詳細キャプチャの読み取り結果・`card_id` の編集値・保存結果）と
   保存の順序（`CardIngestSave.save`）を `Bitmap` を取らない形に切り出し、
   JVM の単体テストで回す。画面（`CardIngestScreen`）は表示と I/O の結線だけ
   を持つ（`OcrConfirmScreen` の流儀: `remember` + `mutableStateOf`、
   `LoadState`、`LoadingPane` / `ErrorPane`）。
4. **画面は装飾を足さない。** 影・カード・常設ヘッダーを使わず、既存の罫線
   （`HorizontalDivider`・`SectionTitle`）と余白で階層を作る。選択 UI は
   `CapturePicker` を流用する。
5. **保存は `CardMaster` → `DeckRecognizer.addAndSave` の順。** 辞書の1件は
   `card_id` を指すので、card が無い辞書だけの状態を作らない。先に `card` を
   書き、辞書の書き込みに失敗したら書いた card を消してから投げ直す
   （`DocumentStore.deleteCard`。無ければ何もしない）。`card` 自体の書き込みに
   失敗したら辞書には触らない。両ファイルの `id` は保存する `CardMaster`
   の1値から取るのでずれない（`card_id` の空欄は既定値に戻る）。
6. **`addAndSave` の保存は一時ファイル＋rename にする。**
   `DocumentStore.writeAtomically` と同じ考え方（同一ディレクトリの temp に
   書いて `REPLACE_EXISTING` で置換。`ATOMIC_MOVE` が無い環境は通常の移動）。
   置換の前後で temp が残らないことを層1 で固定する。
7. **未登録の記録は枠IDとハッシュだけ。** `run.unregistered`
   （`UnregisteredSlot(slot, slot_hash)`、画像パスを持たない）。既定は空なので
   旧 JSON はそのまま読める（層1 で固定）。編成の読み取りで `UNREGISTERED`
   になった枠を、同じ画像の保存時に全 run に付ける。表示は
   `未登録: S3, S5（2件）`（`undeterminedSlotsLine` の流儀。件数を添える）。
   読み取り時の行と保存済み run の行は同じ形（`storedUnregisteredLine`）。

## 影響

- `CardMaster.eventName` を読む側は `String?` として扱う（`?: "未取得"`・
  `isNullOrBlank`）。`""` 比較はしない。
- 取り込み画面の入口は `OcrConfirmScreen` の未登録の枠（`この枠にカードを
  登録する`）。登録後はその枠が `MATCHED` になることを画面に出す。
- `run` の表示（構成詳細）に `未登録の枠` が出る。キャプチャを消しても残る。

## 戻す基準

実画面で「未取得」と名指しできる帯の実例が出たら（空枠の実例待ちは ADR 0020）、
`UNDETERMINED` との分け方をこの ADR に実測を追記して見直す。
