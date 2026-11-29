# 設計文書

hatsu-desk の設計と ADR。**このディレクトリが正**で、変更は PR でレビューする。

## 文書

- [設計 v0.11](design/01-ranking-deck-viewer.md) — 現在の姿。上書きして育てる
- [引き継ぎ（M2 を始める人向け）](handoff/README.md) — 現在地・制約・検証の回し方・落とし穴
- [ビルド環境](build-environment.md) — コンテナと固定している版
- [M2 の Issue 下書き](handoff/m2-issue.md) — スコープと受入条件

## ADR

追記のみ。方針を変えるときは新しい ADR を起こし、古いものは「置換」に指定する。過去の ADR は書き換えない。

| # | 決定 |
| --- | --- |
| [0001](adr/0001-no-screenshot-share.md) | 収集の主経路にスクショ共有を用いない（一部置換） |
| [0002](adr/0002-recording-and-overlay-button.md) | 取得は画面録画とオーバーレイボタンを既定にする（焼き付き対策は ADR 0012 で一部置換） |
| [0003](adr/0003-support-by-combination.md) | サポートは組み合わせで集計する |
| [0004](adr/0004-document-oriented-storage.md) | 永続化は文書指向にする |
| [0005](adr/0005-build-in-rootless-podman.md) | ビルド環境はホストの rootless podman に置き、常駐させない |
| [0006](adr/0006-eval-point-as-observed.md) | 評価点は再計算せず、画面の % は保存しない |
| [0007](adr/0007-split-core-and-app.md) | モジュールを `:core` と `:app` に分ける |
| [0008](adr/0008-mlkit-bundled-japanese.md) | OCR は ML Kit の日本語 bundled を使う（ADR 0013 で置換） |
| [0009](adr/0009-card-dictionary-grown-by-capture.md) | カード辞書は同梱せず、詳細撮影で育てる |
| [0010](adr/0010-enforce-no-internet.md) | 通信権限を持たないことをビルドで強制する |
| [0011](adr/0011-core-stays-within-android-api.md) | `:core` で使う JDK API を Android の API 水準に収める |
| [0012](adr/0012-overlay-burn-in-black-marker.md) | オーバーレイの焼き付きは `FLAG_SECURE` の黒い印と hide で排除する |
| [0013](adr/0013-tesseract-no-player-names.md) | OCR は Tesseract＋`jpn` fast を使い、プレイヤー名をデータとして持たない |
| [0014](adr/0014-build-host-is-portable.md) | ビルドホストは固定しない（既定 fcos、`ABUILD_HOST` で差し替え） |
| [0015](adr/0015-default-gate-without-device.md) | 既定の検証は端末を要さない層1・層2で回す |
| [0016](adr/0016-verify-on-emulator.md) | 層3は実機ではなくエミュレータ（層3e）で回し、既定ゲートに含める |
| [0017](adr/0017-detect-row-bands-at-runtime.md) | 行帯は実行時に画像から決める（評価点の列を1回 OCR し、単語ボックスをピッチの格子に当てる） |
| [0018](adr/0018-grade-by-text-then-icon-hash.md) | 評価グレードは文字優先、アイコンは pHash＋色で照合し、決められなければ決めない |
| [0019](adr/0019-screen-b-params-measured.md) | 画面B のパラメータは実画面 1080×2340 の実測値を既定にし、等倍で読む |
| [0020](adr/0020-deck-roi-overlaps-rental-badge.md) | レンタル札はサポート ROI と重なる。照合から除かず属性として残す |

## 読み方

- 設計書は現在の姿だけを持つ。改訂の理由は冒頭の1行と ADR に置く
- ADR は「文脈・決定・理由・影響・戻す基準」で書く。戻す基準が無い決定は書かない
- 数字は実測か出典を添える。推定は推定と書く
- 図は Mermaid で書く
