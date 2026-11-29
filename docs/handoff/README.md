# hatsu-desk 引き継ぎ（M2 を別セッションで始めるための整理）

2026-11-29 時点。**この文書は「次に触る人」が最初に読むもの。** 設計は `docs/design/01-ranking-deck-viewer.md`（v0.11）、決定は `docs/adr/` が正で、ここは現在地と手順だけをまとめる。

## 1. 現在地

| 項目 | 値 |
| --- | --- |
| main | `ea9f2e7`（PR #53 まで。M2-1 行帯検出 / M2-2 グレード / M2-3 画面B パラメータ / M2-4 編成照合） |
| テスト | **270件**（`:core` 73 / `:app` 197）failures 0 errors 0 skipped 0 |
| 実機 | API 37 / 1080×2410 の1台。無線と USB の2経路で見える（同時接続は不可。**現在は未接続**） |
| 実機で確認済み | 画面Aの6行読み取り（26,547 / 26,342 / 26,216 / 26,201 / 26,197 / 25,950）、保存6件、同じ画像の再保存は重複6件、ロック中でも instrumentation が通る |
| 層3e（エミュレータ） | API 37 で `OK (18 tests)`（ScreenBDeckTest 6 / ScreenBTest 4 / OcrHeadlessTest 8）。実画像で Vo=1810 / Da=2883 / Vi=1740 / 体力=38、編成10枠の切り出しとハッシュ算出が一致 |
| APK | 22,402,950 bytes（Tesseract arm64 で +8.75MiB）、権限増加なし、署名 `a1f13856…`（`~/.android/hatsu-desk/debug.keystore`、**ビルド環境の外に置いてある**） |
| open の Issue | #30（M2 本体） |

M0（手入力・一覧）と M1（投影・取得ボタン・画面Aの取り込み）は終わっている。**M2 の中身は「画面Bの読み取り」と「M1 から持ち越した2点」**（グレード、行帯の自動検出）。

**行帯の自動検出は M2-1 として完了**（ADR 0017）。評価点の列を1回 OCR して単語の箱を取り、`regions.json` の基準画面から幅比で拡大したピッチの格子に当てる。当たらなければ JSON の値に戻る。残るのは**実ゲーム画面での検出**（縦横比の違う実画面をまだ撮っていない）。

**グレードは M2-2 として実装済み**（ADR 0018）。行の左隣を `gradeBand`（行の高さに対する割合）で切り出し、文字として読めたものを優先、無ければ pHash（`core/.../match/PerceptualHash.kt`）で辞書と照合する。候補は常に残し、確認画面で選び直せる。**辞書（テンプレート）と実画像のアイコンが未整備**なので、実ゲームでの当たりは未検証。

**画面B のパラメータは M2-3 として実装済み**（ADR 0019）。実画面7枚（1080×2340）が入ったので、座標の推測をやめて実測で決めた。Vo/Da/Vi と体力の4値は**等倍**で読める（拡大すると `2883` が `52883` になる）。帯の座標は #45 で修正済み（Da は x 541..670。最初の実測が隣の文字を巻き込んでいた）。

**編成の照合は M2-4 として実装済み**（ADR 0020）。サポート6枠（2列×3行、288×162）とメモリー4枠（縦1列、227×128）を実測で固定し、カード上部中央（下部35%は Lv・タイプ円・虹帯で汚れている）を ROI にして pHash＋色で照合する。**辞書に実カードが入っていない**ので、カード名が当たるかは未検証。同じカードのペアが実画面に無いため、`acceptWithin`（近いはずの側）は測れていない。空枠の実例も7枚中0枚で、「空枠を既知カードと誤認しない」ところまでを合格ラインにした。

## 2. 決めたことで、蒸し返さなくてよいもの

| ADR | 決定 | 効いている範囲 |
| --- | --- | --- |
| 0001 | スクリーンショットを共有しない | 抽出はすべて端末内 |
| 0002 | 録画＋オーバーレイの取得ボタン | 取り込み経路 |
| 0003 | 集計は「サポートの組み合わせ」で見る（単体採用率は使わない） | M5 の集計設計 |
| 0004 | 保存は文書指向（JSON をファイルに置く） | `:core` のストア |
| 0005 | ビルドは rootless podman のコンテナ | ビルドホストの `scripts/abuild.sh` |
| 0006 | 評価点は「観測値」として持つ | `run.eval_point` |
| 0007 | `:core` と `:app` を分ける | テストの層 |
| **0008** | ~~ML Kit の日本語 bundled~~ → **0013 で置換**。ADR 0008 は履歴として読むだけ | — |
| 0009 | カード辞書は詳細撮影で育てる | M3 |
| 0010 | `INTERNET` を宣言しない（`abuild.sh` が merged manifest を検査） | 全依存の採否 |
| 0011 | `:core` は Android の API 面に収める（`Files.readString` などを使わない） | `:core` |
| 0012 | 焼き付きは `FLAG_SECURE` の黒矩形で検出する（隠す用途には使えない） | 取得ボタン |
| 0013 | OCR は Tesseract4Android＋`jpn` fast、`arm64-v8a` のみ。**プレイヤー名はデータとして持たない**。重複は `(ranking_id, rank, eval_point)` で、`eval_point` が違えば別レコード | 読み取りと取り込み |
| **0017** | **行帯は実行時に決める**。評価点の列を1回 OCR（PSM 6）して単語ボックスを取り、`regions.json` の基準画面から幅比で拡大したピッチの格子に当てる。当たらなければ JSON の値（`autoDetect: false` で固定可） | 画面Aの読み取り |

## 3. 破ってはいけない制約

- **`INTERNET` を宣言しない。** 依存を足す前に `aapt2 dump permissions` で merged manifest を見る（ML Kit はこれで落ちた）
- **プレイヤー名をデータとして持たない。** 抽出結果にも重複キーにも入れない。元画像に写るのは構わない（画像の保存挙動は変えない）
- **ゲーム画像・カード辞書をリポジトリにも APK にも入れない**（テストの材料は OCR のテキストだけ）
- **ゲームの操作・自動タップ・`AccessibilityService` による画面読み取り・通信傍受を実装しない。** エージェントが触ってよいのは自アプリの UI と、`am instrument` / `uiautomator dump` / `screencap` / `logcat` / `run-as` だけ
- **投影の同意（MediaProjection）は押さない。** 所有者の明示がある端末に限り `appops set <pkg> PROJECT_MEDIA allow` で飛ばせる（この端末は許可済み）

## 4. 開発の回し方

**ビルドは必ずビルドホストで。** エージェントのコンテナに JDK・SDK・podman・adb は無い。

```bash
# 1) 送る
rsync -az --delete \
  --exclude .git --exclude build --exclude .gradle --exclude .kotlin ./ <ビルドホスト>:hz-work/
# 2) ビルド・テスト
ssh <ビルドホスト> \
  'cd ~/hz-work && bash scripts/abuild.sh :core:test :app:testDebugUnitTest --rerun-tasks'
# 3) 件数は stdout ではなくレポートから数える
#    */build/test-results/*/*.xml の tests / failures / errors / skipped を合計
```

- **ssh 越しの複数行はファイルにしてから流す。** クォートを重ねると `hostname contains invalid characters` や `unmatched "` で落ちる。`bash -s` に食わせるのも駄目（PATH が最小になり `adb` が見つからず、しかも無言で成功する）
- **`.so` を触る変更は `assembleDebug` を流し直す。** 単体テストは APK を作らないので、古い APK を入れて測る事故が起きる（実測あり）
- push は GitHub App の token を `http.extraheader` で直接付ける:
  ```bash
  TOK=$(printf 'protocol=https\nhost=github.com\n\n' | harness/tools/git-credential-app.sh get | sed -n 's/password=//p')
  AUTH=$(printf 'x-access-token:%s' "$TOK" | base64 -w0)
  git -c http.extraheader="Authorization: Basic $AUTH" push origin HEAD:<branch>
  ```
- **PR は main へ。Approve はレビュー用 App、squash は実装用 App**（`GH_APP_PROFILE=review|impl` で `harness/tools/gh` を呼ぶ）。ブランチ保護で 1 approve が要る

## 5. 検証（ロック解除なしで回す）

設計 §13.5 の4層。**人間の操作が要るのは最下層だけ。**

| 層 | 走る場所 | 何を確かめる | コマンド |
| --- | --- | --- | --- |
| 1 | ビルドホストの JVM | 解析・重複キー・取り込み・画素計算・状態遷移 | `bash scripts/abuild.sh :core:test :app:testDebugUnitTest` |
| 2 | ビルドホストの Tesseract CLI | 行帯の検出・切り出しと文字候補の当たり | `ABUILD_FIXTURES=<dir> bash scripts/verify-image-ocr.sh`（既定で `--detect --synthetic`、1080×2340 の合成も回る） |
| 3 | エミュレータ（層3e・既定）／実機（層3r） | native Tesseract・学習データの SHA-256・実 PNG の読み取り・自動検出・取り込み | `bash scripts/verify-emulator.sh`（KVM が要る）／`DEVICE=<addr> bash scripts/verify-device.sh [画像]` |
| 4 | 端末で人間 | 投影の同意、新しい画面の撮影、見た目 | — |

層3は `am instrument` を直接叩くので**ロック画面が出ていても走る**（実測: `isKeyguardShowing=true` で 4件 0.41秒）。結果は `files/headless-report.txt` に原文と解析結果を書く。

**検証の落とし穴（全部実測して踏んだ）**

- `am instrument` は**失敗しても終了コード 0** のことがある。`OK (n tests)` / `FAILURES!!!` を文字列で見る
- `adb install` が**返ってこない**ことがある（21分ハング）。`adb push` → `pm install -r -t` は1〜2秒
- 休止（Doze）中は `pm install` が空応答で落ちる。`input keyevent 224`（点灯のみ）して再試行
- 画面を消している間は `input` が効かない（検証の層3は画面を使わないので無関係）
- `uiautomator dump` は**見えている範囲しか返さない**。IME が開いていると下のボタンが出てこない（`dumpsys input_method` で確認 → `keyevent 4` で閉じる → bounds を取り直す）
- タップ座標をスクショの目視で決めない。`uiautomator dump` の bounds を使う（実測で 80〜130px 外れる）
- `uiautomator dump` を並行で叩くと端末側が落ちる（`UiAutomationService already registered`）。1台1タスクで直列に

## 6. 未検証・残っている穴

- **API 26〜36 での動作**（層3e は API 26 と 37 だけ。実機は 37）
- **暗いゲーム画面での読み取り**（通したのは明るいランキング画面だけ。輝度閾値 3.0 が「撮れませんでした」を頻発させないか）
- **実ゲーム画面での行帯の自動検出**（縦横比の違う実画面 `ranking.png` は、M2-1 の前提＝評価点列が検出帯に収まる、を満たさない別画面だった。今は `autoDetected=false` を記録する形で緑を保ち、正しい fixture が来たら6行の期待値に戻す。テストの `assertFalse` が戻し忘れを知らせる）
- **2ページ目以降の読み取り UI**（`regions.json` の `firstRank` を書き換えれば読めるが画面から触れない）
- ~~評価グレードは読んでない~~ → **読む（M2-2）**。ただし辞書が未整備なので、実ゲームのアイコンで当たるかは未検証（ADR 0018）
- **グレードの辞書（テンプレート）が無い**。実キャプチャから切り出して `filesDir` に貯める手段はあるが、正解ラベル付きの実画像が要る
- **画面B の実画面は 1080×2340 の1枚だけ**（別端末・別解像度では未検証）。合計（`+90`）の帯は未実測の仮置き
- **編成の辞書に実カードが入っていない**。同じカードのペアが実画面に無く、`acceptWithin`（近いはずの側）は未測定。辞書を整備するときに必ず測り直す（ADR 0009）
- **メモリーの ROI（下段のスキル3連）はカードを特定できない**。別カードの M1/M2/M3 が距離1〜3で、スキル構成を見ているだけ。カード特定には別の ROI が要る
- **空枠の実例が無い**（7枚中0枚）。「空枠を既知カードと誤認しない」までは検証済み。名指しで「未取得」と確定する判定器は実例待ち
- **レンタル札がサポート ROI に約3割かかる**（S6）。ROI は動かさず、札の有無は枠の属性として読む（ADR 0020）。同じカードのレンタル版と通常版が別カード扱いにならないかは未測定
- **実画像の置き場**: `${HERMES_HOME}/fixtures/hatsu-desk/screens/*.png`。`ADB` で端末へは名前そのままで入る（`files/captures/`）。リポジトリには置かない
- 行帯の検出は `regions.json` の**左右端**を種にする（列の位置そのものは探さない）。幅が同じで列が動く端末は `DETECT_MARGIN`（3%）の範囲でしか吸収できない
- `uiautomator dump` の二重起動クラッシュ、`connectedDebugAndroidTest` は使っていない（`am instrument` を直接叩く方が速い）

## 7. ファイルの地図

| 場所 | 中身 |
| --- | --- |
| `core/.../parse/RankingOcr.kt` | OCR テキスト → `RankingRow`（丸数字・全角・行割れの吸収、6桁は不明として捨てる） |
| `core/.../parse/RowBandFinder.kt` | 単語ボックス → 行帯（格子当て・補間・誤検出の判定）。ADR 0017 |
| `core/src/test/resources/rowband-parity.json` | 上の移植（層2 の Python）と帯が一致することの検査データ |
| `core/.../match/PerceptualHash.kt` | pHash（低周波 8×8、`EPSILON` 超の係数の中央値を境にビット化）と `ArtMatcher`。ADR 0018 |
| `core/.../match/ColorHistogram.kt` | 色ヒストグラム（12×4=48 bin）と `acceptSingle`（僅差なら決めない） |
| `core/.../aggregate/RunIngest.kt` | 取り込みと重複判定（`(ranking_id, rank, eval_point)`） |
| `core/.../model/` | `Run` など（`producerId` は削除済み） |
| `app/.../ocr/TesseractOcr.kt` | Tesseract のアダプタ。行帯の検出（`detectBands`）と行の読み取り。`EVAL_POINT_CHARS` と PSM |
| `app/.../ocr/OcrRegions.kt` | 画面A: `regions.json` の読み書きと既定値、`bandHintFor`、`gradeBand`。画面B: `ScreenTemplate` / `ScreenRead` / `defaultScreenTemplate()` / `readScreenB()` |
| `app/src/androidTest/.../ScreenBTest.kt` | 実画像での画面B（Vo/Da/Vi/体力）。1080×2340 のランキング画面で自動検出も見る |
| `app/.../ocr/GradeDictionary.kt` / `GradeRecognizer.kt` | グレード辞書（端末内 JSON）と、Bitmap ↔ 特徴の橋渡し・判定。ADR 0018 |
| `app/.../ocr/OcrEdits.kt` | 確認画面の行モデル。評価点とグレードの編集・検証（語彙外は保存しない） |
| `app/.../ocr/RowCropper.kt` | 行帯の切り出し（等倍。拡大はしない） |
| `app/.../ui/OcrConfirmScreen.kt` | 読み取り結果の確認・編集・保存 |
| `app/.../capture/` | 投影・取得ボタン・焼き付き検出（M1） |
| `app/src/androidTest/.../OcrHeadlessTest.kt` | 実機の UI なし検証（層3） |
| `scripts/verify-device.sh` | 層3を1コマンドで回す（合否を文字列で判定、終了コード 0/1/2） |
| `scripts/abuild.sh` | ビルドラッパー（末尾で `INTERNET` を検査） |

## 8. ブランチと作業ツリーの棚卸し

- **作業ツリーは main の1つだけ**にした。以前の検証用ツリー13個は削除済み
- **リモートに残っているブランチは歴史**（squash 済みの `feat/*` `docs/*` `m1/*` `harness/*`、計測用の `spike/mlkit-size` `spike/tesseract-size`）。消しても内容は main にあるが、`spike/*` は実測の証跡なので残してある
- 新しく切るときは `origin/main` から。**作業ブランチ名は `feat/m2-<内容>`**

## 9. 次の一手（M2 の順序）

1. ~~**行帯の自動検出**~~ → **完了**（ADR 0017）。層1・層2・層3e（API 26/37）で緑。残るのは実ゲーム画面での確認だけ（§6）
2. ~~**グレード**~~ → **実装済み**（ADR 0018）。文字優先＋pHash／色ヒストグラム。残るのは**辞書づくりと実画像での判別**（実キャプチャが要る）
3. **画面B**。~~パラメータ3値~~ → **完了**（ADR 0019）。次は**編成のタイル切り出し**（サポート6・メモリー4・アイテム）。実画面 `ranking-detail.png` に座標が写っているので、アイコンの箱を実測して `ScreenTemplate` に足す。照合の道具（pHash・色）は #38 で作ってある
4. 各段で `verify-emulator.sh` の instrumentation に項目を足し、**層3で回る形を崩さない**（実機は層3r として残す。ADR 0015）

設計を変えるときは、設計書（`docs/design/`）を上書きして育て、決定は ADR に追記する（既存 ADR は書き換えない）。
