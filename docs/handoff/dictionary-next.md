# 引き継ぎ（辞書を入れる作業を別セッションで始める）

2026-11-29 時点。`docs/handoff/README.md`（`420a9f0`）の続き。**先に README を読むこと。** ここは「辞書を埋める」段だけを、実測済みの事実と落とし穴に絞って書く。

## 実物で確認した現在地（この文書を書いた時点で実行した結果）

| 項目 | 値 | 確認方法 |
| --- | --- | --- |
| main | `420a9f0`（PR #58 まで） | `git log --oneline -1 main` |
| テスト | ゲート表示は **270件** failures 0 errors 0 skipped 0（ソースの `@Test` は **269** ＝ `:core` 72 / `:app` 197。差1件は後述の stale XML） | `bash scripts/abuild.sh lint testDebugUnitTest assembleDebug` |
| 層3e | `OK (19 tests)`、`✓ OK (19 tests, 読み取り 6 行, API 37.0)` | `bash scripts/verify-emulator.sh`（単独実行） |
| APK | 22,402,950 bytes、INTERNET 権限なし | 上のゲート出力 |
| open の PR | 0件 | `gh pr list --state open` |
| open の Issue | #30（M2 本体）のみ。#41 は CLOSED | `gh issue view` |
| ADR | 0001〜0020 | `ls docs/adr/` |
| ローカルブランチ | main 以外に 8本（`docs/handoff-*` など）残骸あり | `git branch` |

注意: `abuild.sh` はテスト系タスク（`*testDebugUnitTest` を含む）を頼まれると `:core:test` を自動付加する（`:app` の `testDebugUnitTest` は `:core` の `test` を走らせないため。付加時は `== :core:test を足した…` を出力）。`core/build/test-results` を消してから `lint testDebugUnitTest assembleDebug` を回すと `:core` 85 / `:app` 202 = **287件** が出る。これを基準にし、古い `TEST-*.xml` が混ざった数字（270 など）は使わないこと。

## このセッションでやったこと（役割分担で回した）

人間の指示で、この段から**リーダー／設計／実装／レビューを別の子エージェントに分けた**。

| 役割 | やったこと | 結果 |
| --- | --- | --- |
| リーダー（私） | Issue #41 を起票、設計案の受入条件を2点差し替え、最終検証 | — |
| 設計 | 実画像から編成10枠の座標を実測し Issue #41 に書き戻し | サポート 2列×3行 288×162、メモリー 縦1列 227×128 |
| 実装 | PR #42 | 261件緑、層3e 17件 |
| レビュー1 | REQUEST_CHANGES | 負の hash の書式バグ、`Undetermined` 分岐が未実行 |
| レビュー2 | APPROVE（条件付き） | 閾値の根拠が片側だけと指摘 |
| 実装2 | PR #52 | `Undetermined` の実行と確認画面配線、270件/層3e 19件 |

**教訓（重要）**: レビューは1人では足りなかった。1人目は負の hash バグを捕まえ、2人目は「緑だが検査になっていないテスト」（`Undetermined` 分岐の呼び出し0件）を捕まえた。**見ている場所が違う。** 今後も2人以上にする。

もう1つ: 子は自己申告を過大に書く。実際、実装担当は「条件6を検証済み」と書いたが、`recogniseSlot` の `Undetermined` 分岐は**どこからも呼ばれていなかった**。リーダーは必ず `git log`・テスト出力・`gh pr view` で裏を取ること。

## 辞書を埋める前に知っておくこと（実測値。ここが本題）

辞書を入れれば当たる、ではない。**今の実装のままでは2つの理由で当たらない。**

| 項目 | 実測 | 帰結 |
| --- | --- | --- |
| サポートの別カード間距離 | 最小 13 bit（S1〜S6 は6枚とも別カード） | `acceptWithin=4` / `minGap=3` で誤受理しない。**辞書を入れれば当たる見込み** |
| メモリーの距離 | **別カード同士**で同一スキル帯 1〜3 bit、別帯 17〜18 bit | **M1/M2/M3 は別カードなのに距離1〜3。カードを特定できない**。ROI がスキル構成を見ているだけ。同一カードのペアは実画面に無く未測定 |
| 同一カードの距離（近い側） | **未測定** | 実画面に同じカードのペアが1組も無い。`acceptWithin=4` の根拠が無い |
| レンタル札の ROI 混入（S6） | **ROI の鮮ピンク率 0.295**（他枠 ≤0.001）。札の帯そのものは 0.637 | 札あり／なしで同一カードが別物に見える恐れ。ADR 0020 で「重なりを認めて固定」 |
| 空枠の実例 | **7枚中 0枚** | 「未取得」と名指しする判定器は作れない。今は「判定できません」＋枠番号まで |

`memory` の ROI を作り直さない限り、メモリーの照合は辞書を入れても意味がない。**先に ROI を直す。**

## 順序（この順で。飛ばすと後で測り直しになる）

1. **メモリーの ROI を作り直す。** イラスト中央（`x 0.10 / y 0.10 / w 0.55 / h 0.45` あたり）を候補に、実画面の M1〜M4 で「別カードが離れるか」を測る。今の ROI は距離 1〜3 で分離不能。**ここが辞書より先**
2. **同じカードを2枚撮る。** 近い側（`acceptWithin`）を測る唯一の方法。別のプロデュース履歴、または同じカードのレンタル版と通常版。**これが無いと閾値は片手落ちのまま**
3. **正解ラベルを人手で付ける（ユーザーがリリース時に行う。エージェントはやらない）。** https://seesaawiki.jp/gakumasu/ のサポートカード一覧に**カード名・管理ID（`SP_SSR_0119` 形式）・サムネイル（160×90）** が並ぶ。実画面の各枠を目視で突き合わせ、**管理ID だけで登録する**。カード名・画像はリポジトリにも APK にも入れない（辞書は `filesDir` の JSON）
4. **空枠の実画面を撮る。** 無いと「未取得」の名指しは実装できない
5. **レンタル版と通常版の距離を測る。** S6 の1枚しか実例が無い。2枚揃った時点で「札あり／なしを同一視できるか」を決める

## 触ってはいけないもの（不変）

- `INTERNET` を宣言しない（`scripts/abuild.sh` が機械検査）
- プレイヤー名をデータとして持たない（実画像に写っていても書かない）
- ゲーム画像・カード辞書を APK にもリポジトリにも入れない
- ゲームの操作・自動タップ・`AccessibilityService` は実装しない
- `:core` に `android.*`（`BannedApiTest` / `NoAndroidDependencyTest`）
- seesaawiki の**画像を取り込まない**。使うのはラベル（名前・管理ID）だけ

## 回し方（このセッションで確立した手順）

- ブランチは `git checkout -b feat/xxx origin/main`。main へ直接 push は App の権限で 422 になる
- ビルドは `bash scripts/abuild.sh <tasks>`。**`| tail` に繋ぐと exit code が偽になる**。`> /tmp/log 2>&1; echo exit=$?` で取る
- 層3e は `bash scripts/verify-emulator.sh` を**単独で**走らせる。同じ `hz-work` で並行すると結果が食い違う
- 実画像は `/home/hermeswebui/.hermes/fixtures/hatsu-desk/screens/*.png`（1080×2340）。`verify-emulator.sh` が名前そのままで端末へ入れる
- PR は `GH_APP_PROFILE=impl ./harness/tools/gh pr create`、承認は `GH_APP_PROFILE=review`。**自分が作者の PR は自分で承認できない**
- マージ後は `main` で `abuild.sh` と `verify-emulator.sh` の両方を回して確認する

## 未検証のまま残っていること

- 別解像度・別端末での座標の当たり（1080×2340 のみ実測）
- 暗いゲーム画面での読み取り（明るいランキング画面しか通していない）
- 画面A の自動検出は `ranking-detail2.png` fixture で `autoDetected=true`・6行期待値に確定済み（`ScreenBTest.rankingScreenStillReadsSixRows`、Issue #43）。`ranking.png` はPアイドル選択画面のため画面A の fixture に使わない
- 画面B の合計（`+90`）帯は仮置きのまま未実測
- チャレンジPアイテム・最終所持Pアイテムの矩形は未実測（今回の対象外）
