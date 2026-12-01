# 次セッション-start プロンプト

以下をそのまま次のセッションの最初のメッセージとして使う。

---

apps/hatsu-desk の `docs/handoff/README.md`、`docs/handoff/dictionary-next.md` と Issue #50 から始めてください。

現在地は main `ce2ee81`。**M3 は #73 → #75 → #77 で一通り閉じた**（詳細の読み取り、辞書への登録、取り込み画面と未登録の記録）。層1 は **307件** failures 0、層3e は **`OK (23 tests)`**、APK 22,452,161 bytes、署名 `a1f13856…`。開いている Issue は #50 だけ。

次のセッションでは、まず現状確認だけをしてから動いてください。git の HEAD、開いている Issue、直近の PR の状態を `harness/tools/gh` で確かめ、このプロンプトの記述と違ったら文書より実物を正として扱ってください。

## 守る判断（ユーザーの明示的指示。上書きしない）

- **カード辞書の登録は人間がリリース時に行う。エージェントは辞書を埋めない。** エージェントがやるのは下準備（閾値の実測、ROI の作り直し、空枠の撮影、正解ラベルの対応表を用意すること）まで。「次は辞書を埋める」と書くときは実行主体が人間だと明記する
- **レビューは1本・直列。** 複数レビュアーを並走させない。観点を変えるなら同じ担当に2周させる
- **マージ判断と再レビュー判断はリーダー（あなた）が行う。** 子の判定に納得できなければ、別の子を新規に走らせるのでなく `GH_APP_PROFILE=review` でリーダーが差し戻し／承認を出す（同じ名義なので門を通る）。ただしリーダーが自分でコードを書いた PR は承認しない
- 人間の判断が必要な箇所は**箇条書き**で出す。些細な確認で止まらない

## 役割分担

リーダー（あなた）／設計／実装／レビューを分ける。受け渡しは Issue と PR だけ。子を起動する前に `harness/tools/check_brief.py <role> <file>` で必須項目を機械検査する。レビューは `harness/tools/say_free.sh` で空きを確認し、`review_once.py`（`gh` ラッパー経由）で名義と直列性を強制する。詳細は `harness/skills/agent-dev-org/SKILL.md`。

子は質問できない。裁定が要る点が出たら、推測で進めず PR を作らずに止めて報告させる（どの指示文にもこの一文を入れる）。

## 触ってはいけない

- `INTERNET` を宣言しない（`scripts/abuild.sh` が検査）
- プレイヤー名をデータとして持たない
- ゲーム画像・カード辞書・カード名を APK やリポジトリに入れない
- ゲームの操作・自動タップ・`AccessibilityService` による読み取り
- `:core` に `android.*`（`BannedApiTest` / `NoAndroidDependencyTest`）
- seesaawiki の画像を取り込まない（ラベルだけを使う）

## 実画像の置き場所

- 元: `${HERMES_HOME}/fixtures/hatsu-desk/screens/*.png`（7枚、リポジトリ外）
- 確認用コピー: `/workspace/scratch/hatsu-desk-screens/`
- **画面A は `ranking-detail2.png`。`ranking.png` は Pアイドルを選択する画面で、画面A の fixture には使わない**（Issue #43 で訂正済み）
- 実測メモ: `/workspace/scratch/m3-probe/MEASUREMENTS.md`（**ゲーム文言を含むのでリポジトリに置かない**）

## 検証

```
bash scripts/abuild.sh lint testDebugUnitTest assembleDebug   # ログへ落として exit code を見る
bash scripts/verify-emulator.sh                                # 層3e。API は API=26 で切替
```

パイプ越しに `tail` すると exit code が偽になるので、必ずリダイレクトして判定する。`abuild.sh` はテスト系タスクを頼まれると `:core:test` を自動付加する（`:app` のテストは `:core` を走らせないため）。件数は `*/build/test-results/*/*.xml` の合計で数える。

## 人間の判断が要る箇所（箇条書きで出す）

- **辞書の登録そのもの**（リリース時、人間が行う）。取り込み画面（M3-3）から、未登録の枠に詳細キャプチャを紐付けて登録できる。`card_id` は既定 `CD-<hash16>` で、seesaawiki の管理IDに差し替えられる
- Issue #50（同一カードの自己一致を測る）を進めるか。**同一カードが詳細と編成の両方に写っている組を1つ見つけて実測済み**（素の切り出しで距離19、窓を合わせて7、別カードは探索しても10〜12）。切り出し規則の一般化には実画像（同一カードの対）がもう2〜3組要る。詳細は #50 のコメント2本
- 空枠の見た目（実画面7枚に実例が無く、未取得の確定判定器は見送り中）
- 実機での手触りが未確認（取り込み画面は状態機械のテスト＋層3e で通しており、Compose の操作テストは無い）

## 次にやるなら（優先順）

1. **実機確認**: 取り込み画面を実機で1周（未登録の枠 → 詳細キャプチャ → 登録 → MATCHED 表示）。層3e では画面操作を自動化していない
2. **未検証の穴**: API 26 での層3e、arm64（`ABI=arm64-v8a`）、別解像度の端末で帯が外れないか
3. **レビューの持ち越し**（受入条件外、PR #78 の品質提案）: `CardIngestSave` の削除失敗時の挙動を ADR に明記、null の encode→decode 一致の直接 assert、層3e が実の保存経路（`CardIngestSave`）を通っていない点の結合（q4）
4. **ハーネス**: 成果物の rsync-back に `--delete` を入れて古い XML の残留を断つ。リリース前は `--rerun-tasks` で実走させる（FROM-CACHE の緑を当てにしない）
5. Issue #50 を進めるなら、実画像の追加が先（エージェントだけでは閉じない）

---

# 現在地の整理（このプロンプトを作った時点の記録）

| 項目 | 値 |
| --- | --- |
| main | `ce2ee81`（M3-3 まで） |
| 開いている Issue | #50 のみ |
| 層1 | 307件（`:core` 93 / `:app` 214）failures 0 |
| 層3e | `OK (23 tests)`（ScreenBDeckTest / ScreenBTest / OcrHeadlessTest / CardDetailTest / CardIngestRoundTripTest） |
| APK | 22,452,161 bytes、INTERNET なし |
| ADR | 0001〜0023 |
| レビュー | 1本・直列。`hatsu-desk-reviewer` 名義。判定期はリーダー |
| M3 の PR | #74（詳細の読み取り）/ #76（辞書への登録）/ #78（取り込み画面・未登録の記録） |
