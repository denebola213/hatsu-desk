# 次セッション-start プロンプト

以下をそのまま次のセッションの最初のメッセージとして使う。

---

apps/hatsu-desk の `docs/handoff/README.md` と `docs/handoff/brief.md`、Issue **#79 / #81 / #50** から始めてください。

現在地は main `4766b22`（PR #80 まで）。M3 は #73 → #75 → #77 で閉じている。**PR #80 でハーネスに判断の門が入った**ので、作業の始め方と終え方が前回までと違います。まず現状確認だけをしてから動いてください。git の HEAD、開いている Issue、直近の PR を `harness/tools/gh` で確かめ、このプロンプトと違ったら文書より実物を正とします。

## 最初に読むもの

1. `docs/handoff/brief.md` — 指示台帳。裁定（A）・停止（S）・確認（C）が ID で並んでいる。**指示が来たらその場でこの表に足す**
2. `harness/skills/agent-dev-org/SKILL.md` の規則5〜7 — 台帳・停止と確認の二分・マイルストーンゲート
3. `docs/handoff/report-template.md` — 報告の型

## 新しく入った仕組み（知らないと詰まる）

- 報告は `docs/handoff/report-<M>.md` に書き、**台帳の全 ID を `## 指示の消化` に並べる**。1つでも落ちると「忘却」として門が落ちる
- 停止（S）の項目は、根拠に承認を書かない限り「完了」にできない（「独断」として落ちる）
- `python3 harness/tools/gate.py run` で門を手で回せる。マイルストーンは**枝名**で決まる（`feat/m4-*` → M4、番号の無い枝 → `default`＝台帳のみ検査）
- `git push` と `gh pr create` の直前に `milestone_guard.py` が自動で門を回す。落ちるとブロック文に**未決の停止項目が再掲される**ので、その場で台帳を読み直すことになる
- 逃げ道の `HARNESS_GATE=off` はゲート自体を直すときだけ。常用しない

前回 M4 でやらかしたのは「Tesseract では実現できない」を探索軸を閉じたつもりで確定し、Issue の推奨まで書き換えたこと。この門はその再発を止めるために入っている。

## 守る判断（ユーザーの明示的指示。上書きしない）

- **カード辞書の登録は人間がリリース時に行う。** エージェントは下準備（閾値の実測、ROI の作り直し、空枠の撮影、正解ラベルの対応表）まで
- **レビューは1本・直列。** 観点を変えるなら同じ担当に2周させる
- **マージ判断と再レビュー判断はリーダーが行う。** ただし自分で書いた PR は承認しない（`review_once.py` が名義と直列性を強制する）
- 人間の判断が必要な箇所は**箇条書き**で出す。些細な確認で止まらない

## 役割分担

リーダー（あなた）／設計／実装／レビューを分ける。受け渡しは Issue と PR だけ。子を起動する前に `harness/tools/check_brief.py <role> <file>` で必須項目を機械検査する。子は質問できないので、どの指示文にも「裁定が要る点は推測で進まず、PR を作らずに止めて報告する」を入れる。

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
- 画面A は `ranking-detail2.png`。`ranking.png` は Pアイドル選択画面なので fixture に使わない（Issue #43 で訂正済み）
- 実測メモ: `/workspace/scratch/m3-probe/MEASUREMENTS.md`（**ゲーム文言を含むのでリポジトリに置かない**）

## 検証

```
bash scripts/abuild.sh lint testDebugUnitTest assembleDebug   # ログへ落として exit code を見る
bash scripts/verify-emulator.sh                                # 層3e。API は API=26 で切替
python3 harness/tests/test_gate.py
python3 harness/tests/test_milestone_guard.py
python3 harness/tests/test_hooks.py
python3 harness/tests/test_review_policy.py
```

パイプ越しに `tail` すると exit code が偽になるので、必ずリダイレクトして判定する。件数は `*/build/test-results/*/*.xml` の合計で数える。

## 人間の判断が要る箇所（箇条書きで出す）

- **Issue #81 の2点**: 門番の残り3件を3つとも直すか、3番（否定形で承認が落ちる）だけ直すか。3番の直し方を文単位にするか、係り受けまで見るか
- **Issue #50 を進めるか**: 同一カードの自己一致。実画像（同一カードの対）がもう2〜3組必要で、調達は人間の仕事
- **空枠の見た目**: 実画面7枚に実例が無く、未取得の確定判定器は見送り中
- **数字専用の分類器を足すか**: M4 で独断しかけた論点。依存が増える
- **取り込み画面の実機確認をどの段で行うか**: 層3e は画面操作を自動化していない
- **辞書の登録そのもの**: リリース時、人間が行う

## 次にやるなら（優先順）

1. **Issue #81 の3番**（否定形の倒れ方）。門を外させる力が一番強い
2. **M4-0（#79）の続き**。前回の誤結論の反省として、未探索の軸を `docs/claims/` に書き、反証実験を1つ添えてから判定する
3. **実機確認**: 取り込み画面を1周（未登録の枠 → 詳細キャプチャ → 登録 → MATCHED 表示）
4. **未検証の穴**: API 26 での層3e、arm64、別解像度

## この環境固有の運用メモ

- `gh` は `harness/tools/gh` 経由。実体は `$HOME/.local/bin/gh`（`/usr/local/bin` には無い）。ラッパーは `GH_BIN` で上書きできる
- 鍵が `Permission denied` になったら SELinux の MCS カテゴリずれ。コンテナ再作成で起きる。ホスト（`ssh fcos`）で
  `sudo chcon -l s0 <hermes-home volume>/secrets/*.pem` を実行すると直る（実測: 2026-12-12 に一度発生、この方法で復旧）

---

# 現在地の整理（このプロンプトを作った時点の記録）

| 項目 | 値 |
| --- | --- |
| main | `4766b22`（PR #80 まで） |
| 開いている Issue | #79（M4-0）、#81（門番の残り3件）、#50（自己一致） |
| 層1 | M3-3 時点の実測 307件（`:core` 93 / `:app` 214）failures 0。**再測定すること** |
| 層3e | M3-3 時点 `OK (23 tests)`。**再測定すること** |
| APK | M3-3 時点 22,452,161 bytes、INTERNET なし。**再測定すること** |
| ハーネスのテスト | `test_gate` 8 / `test_milestone_guard` 12 / `test_hooks` 42 / `test_check_claim` 4 / `test_review_policy` 9 |
| レビュー | 1本・直列、`hatsu-desk-reviewer` 名義。判定期はリーダー。マージは `gh pr merge <n> --squash --delete-branch` のみ |
| マイルストーン | 枝名で決まる。`feat/m4-*` は報告書と claim が揃うまで push が止まる |
