---
name: agent-dev-org
description: "Use when running the role-split dev workflow (design→issue→PR→review→QA)."
when_to_use: 設計・実装・レビュー・QAを役割として分けて開発を回すとき。Issue と PR を唯一の受け渡しにして、各役割をサブエージェントに割り当てるとき。
version: 1.0.0
author: Hermes Agent
license: MIT
metadata:
  hermes:
    tags: [workflow, multi-agent, github, hooks, review, qa]
---

# 役割分担の開発フロー

人間 → リーダー → 各担当。受け渡しは GitHub の Issue と PR だけを使う。会話の中だけで決めたことは、Issue に書かれていない限り存在しないものとして扱う。

## 役割と成果物

| 役割 | 入力 | 成果物 | 完了条件 |
| --- | --- | --- | --- |
| リーダー | 人間の依頼 | Issue の割り当て、担当への指示 | 依頼が Issue になっている |
| 設計 | 依頼 | 設計文書＋Issue（受入条件つき） | 受入条件が検証可能な形で書かれている |
| 実装 | Issue | PR | Issue の受入条件をすべて満たし、検証ログがある |
| レビュー | PR | 承認または差し戻し | 受入条件を1つずつ確認した記録がある |
| QA | main | Issue（不具合・設計との乖離） | 再現手順が書かれている |

リーダーは自分でコードを書かない。設計と実装を同じ担当にしない。レビューは実装者と別の担当が行う。

## 流れ

```mermaid
flowchart LR
  H[人間] --> L[リーダー]
  L --> D[設計]
  D -->|Issue| I[実装]
  I -->|PR| R[レビュー]
  R -->|承認| M[main]
  R -->|差し戻し| I
  M --> Q[QA]
  Q -->|Issue| L
```

## ゲートは3層

| 層 | 守るもの | 実装 | 強さ |
| --- | --- | --- | --- |
| サーバー | main へ直接入れない・承認1件必須・force push 不可・管理者も迂回不可 | GitHub のブランチ保護 | 書き方を変えても通らない |
| 認証 | エージェントが main を触れない | 管理者トークンを外し、GitHub App の installation token で動く | 権限が無いので不可能 |
| ローカル | 事故の予防 | `hooks/*.py`（pre_tool_call）、`githooks/pre-push` | 書き方を変えれば通る |

**ローカルのフックは安全装置ではない。** コマンド文字列を見て判断する以上、`git -C`、変数展開、別経路で抜けられる。レビューで2回、実際に抜けられた。だから main の防衛はサーバーと認証に置き、フックは「うっかり main を触る」事故を減らすためだけに使う。名前も安全装置とは呼ばない。

回帰テスト（`python3 harness/tests/test_hooks.py`、36本）は既知の書き方に対する回帰であって、健全性の証明ではない。

### サーバー側

public リポジトリでブランチ保護を有効にしてある（private の無料枠では API が 403 になる）。`enforce_admins=true`（管理者も迂回不可）、承認1件必須、linear history、force push と削除の禁止、会話の解決必須。

### 認証側

エージェントは管理者トークンを持たない。`gh auth logout` 済みで、`harness/tools/gh` と `git-credential-app.sh` が App の installation token を都度発行する。App には Contents / Issues / Pull requests / Workflows の書き込みだけを与え、Administration は与えない。**main への ref 更新は 422 で拒否される**（実測）。

トークン発行は PyJWT も cryptography も使わず、JWT の署名を openssl に任せる。

### ローカル側

| 止めるもの | 実装 |
| --- | --- |
| main 直 push・force push・main 上での commit | `githooks/pre-push`（git 自身が呼ぶ）と `hooks/git_guard.py` |
| レビュー前マージ | `git_guard.py`（承認マーカーをコメントで確認） |
| 領域外タップ | `adb_guard.py`（`assets/regions.json` の矩形のみ） |
| 画面の自動操作 | `adb_guard.py`（`input text/keyevent`、`monkey`、`sendevent`） |
| 他パッケージの画面読取 | `adb_guard.py`（前面が自パッケージのときだけ `uiautomator dump`） |

`regions.json` が空のあいだは、すべてのタップが止まる。座標は数字リテラルしか受け付けない。

## 承認とマージ

PR は実装用 App 名義で作る。**自分が作者の PR は自分で承認できない**（GitHub の仕様）。そこでレビュー用の App を別に置く。

| 役割 | 権限 | 鍵 |
| --- | --- | --- |
| 実装 | contents: write / pull_requests: write | `~/.hermes/secrets/gh-app.pem` |
| レビュー | contents: write / pull_requests: write | `~/.hermes/secrets/gh-review.pem` |

**App の承認が保護の承認数に数えられる条件は `contents: write`。** 読み取り専用だと承認は記録されるが数えられず、マージは `405 At least 1 approving review is required by reviewers with write access` で弾かれる（実測）。write に変えた直後から同じ承認が数えられ、`mergeable_state` が `blocked` から `clean` に変わった。

- 権限を変えてもインストールに反映されないことがある。App の JWT で `/app/installations/<id>` を引き、`permissions.contents` を見る
- マージは実装用 App が実行する
- 鍵が同じ FS にあるため**分離は名目**。実装側の資格で承認もできる。事故と取り違えを減らす仕組みであって、意図的な迂回は防げない
- 資格は `GH_APP_PROFILE=review` で切り替える

## 境界（ここは動かさない）

- エージェントは**自アプリの UI**を操作してよい。タップは `regions.json` に宣言された矩形の中だけ
- ゲーム画面の操作、`AccessibilityService`、メモリ読取、通信傍受は行わない
- MediaProjection の同意は人間が押す
- `INTERNET` 権限を宣言しない。`scripts/check-no-internet.sh` で機械的に検査する

テストのためにゲームを前面に出すことはあるが、それは「自アプリのオーバーレイを検証する」場合に限る。ゲームを進める操作はしない。

## レビューは1人で足りない

実際に3本走らせると判定が割れた（承認1・差し戻し2）。差し戻しの指摘は「緑だが検査になっていないテスト」で、
実装者もリーダーも見落としていた。レビューを1本だけにするなら、次の観点を必ず指示に入れる。

- **条件を満たしたと書いてある箇所が、実際にコード上で実行されているか**。分岐が呼び出し0件なら、それは未検証であって合格ではない
- テストが**構築上必ず通る形**（実装の出力をそのまま期待値にする、同一画像から辞書を作って自分に当てる）になっていないか
- 失敗を**期待値に合わせ直して緑にしていない**か。合わせるなら「検証にならない」と明記し、正しい入力が来たら赤になる仕掛けを残すか
- 未達の自己申告が、実際の受入条件の番号と対応しているか

リーダー（親）の仕事は、子の「完了しました」を信じないこと。PR 本文・Issue・実測値の三者が食い違っていないかを見る。
子は `gh` の呼び出しに失敗しても「完了」と報告することがある（PATH の問題で `FileNotFoundError` を出した例がある）。
PR の存在とマージ可否は親が `gh` で直接確認する。

## サブエージェントに渡すときの型

`delegate_task` の子は会話を共有しない。次を必ず入れる。

1. リポジトリの絶対パスと、作業するブランチ名
2. 対象 Issue 番号と、そこに書かれた受入条件の全文
3. 触ってよいファイル、触ってはいけないファイル
4. 完了時に返すもの（PR 番号、検証コマンドの出力、未解決点）
5. 「質問できない」前提で、曖昧なら止まって報告する指示

子の報告は自己申告なので、PR の存在と CI の結果はリーダーが `gh` で確認する。

### レビューは2人以上にする

1人では足りない。実例（hatsu-desk #42）: 1人目は負の hash の書式バグ（`toString(16)` が `-1...` を書き、読む側の `parseUnsignedLong` が落ちる）を捕まえ、2人目は「緑だが検査になっていないテスト」（`Undetermined` 分岐が呼び出し0件）を捕まえた。**見ている場所が違う。** 着眼点を変えて2人以上に頼む（1人目=正しさ、2人目=テストが検査になっているか）。

### 受入条件は子に落とさせない

設計の子は平気で条件を削る。実例: 「空枠の実例が無いので専用検出器を作らない」と書き、親 Issue の受入条件を落とした。**条件を削る判断はリーダーがやる。** 子が「未観測なので作らない」と書いたら、条件を「実例が無くても検証できる合格ライン」に組み直す（例: 空枠を名指しできなくても「空枠を既知カードと誤認しない」は検証できる）。

### 自己申告は過大になる

「条件6を検証済み」と書いても、当該の分岐がどこからも呼ばれていないことがある。リーダーは `git log`・テスト出力・`gh pr view`・ソースの `@Test` 件数で裏を取る。テスト件数はゲート表示と `grep -c "@Test"` がずれることがある（`rsync` に `--delete` が無いと、ソースが消えた古い `TEST-*.xml` が集計に混ざる）。**

### 並行に走らせるとビルドホストが壊れる

子を同じビルドホストで並行に走らせると、`hz-work` を取り合って `Could not set process working directory to '/work': Permission denied` で落ちる。原因は SELinux ラベル（`container_file_t` が剥がれる）か所有者の変化。`:Z` 付きで1回マウントすれば戻る。子には `ABUILD_REMOTE_DIR` で別ディレクトリを渡す。

## QA の点検項目

定期実行で次を見て、崩れていれば Issue を立てる。

- `main` がビルドできる（`scripts/abuild.sh assembleDebug`）
- `scripts/check-no-internet.sh` が通る
- `assets/regions.json` と画面の実測がずれていない（未確定項目の再確認）
- 放置された PR（7日以上）と、受入条件が空の Issue
- 設計文書と実装の食い違い（設計に無い機能が入っていないか）

## 失敗の扱い

- フックに止められたら、迂回せずに理由を読む。迂回が必要なら人間に判断を仰ぐ
- レビューで差し戻されたら、Issue の受入条件に戻る。PR の上で条件を足さない
- 役割を飛ばしたくなったら、それは Issue の粒度が大きすぎる合図
