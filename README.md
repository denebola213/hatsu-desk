# hatsu-desk

学園アイドルマスターのランキング／プロデュース履歴から、上位プレイヤーの構成を端末内に貯めて一覧・集計する Android アプリ。

- **通信しない。** merged manifest に `INTERNET` が無いことをビルドで検査する（ADR 0010）。サーバーを持たない。
- **操作は人間が行う。** 自動タップ、アクセシビリティサービスによる画面読取、メモリ読取、通信傍受は実装しない。
- **画像を再配布しない。** カード辞書はアプリに同梱せず、利用者の端末で育つ。

設計と ADR は [docs/](docs/README.md) にある。設計の変更は PR でレビューする。

## ビルド

ビルド環境はコンテナ。SSH で届くビルドホストの rootless podman で動かし、都度起動する（常駐させない）。既定のホストは fcos で、`ABUILD_HOST` で差し替えられる（ADR 0014）。同期・実行・回収はスクリプトが行う。

Hermes 自身はコンテナの中で動いており、その内側に入れ子で podman を置くことはできない。実測で、コンテナの権限に `CAP_SYS_ADMIN` が無く、`/dev/fuse` も無いため、`unshare` で user namespace は作れても `mount /proc` が `Permission denied` になる。runc/crun はそこを必要とするので、podman を入れてもコンテナは起動しない。よって 1 段目のホストに置く。

```bash
scripts/abuild.sh                # assembleDebug（APK は dist/ に戻る）
scripts/abuild.sh lint testDebugUnitTest
ABUILD_HOST=local scripts/abuild.sh   # 手元に podman がある場合
```

イメージを作り直すとき:

```bash
podman build --squash -t localhost/android-build:agp9.5-sdk37 container/
```

### 固定している版

| 要素 | 版 | 根拠 |
| --- | --- | --- |
| AGP | 9.5.0 | 現行 stable |
| Gradle | 9.6.0 | AGP 9.5 の要件 |
| JDK | 17 | AGP 9.x の要件 |
| Kotlin（AGP 内蔵） | 2.2.10 | AGP 9.5 が同梱 |
| build-tools | 37.0.0 | compileSdk 37 に合わせて固定（AGP 9.5 の既定は 36.0.0） |
| compileSdk / targetSdk | 37 / 36 | androidx.core 1.19 が compileSdk 37 を要求 |
| minSdk | 26 | |

**AGP 9 では `org.jetbrains.kotlin.android` を手で適用しない。** AGP が Kotlin コンパイルを内蔵しており、手で当てると二重適用で失敗する（`ApplicationExtensionImpl cannot be cast to BaseExtension`）。Compose のコンパイラプラグインだけを当てる。

## 実機へ

```bash
adb install -r dist/app-debug.apk
```

## 検査

```bash
scripts/check-no-internet.sh --merged   # 通信権限の混入を落とす
```

## 検証

**既定のゲートは端末を要さない**（ADR 0015 / 0016）。ビルドも検証も、SSH で届いて rootless podman が動くホストで回す（ADR 0014）。

```bash
scripts/abuild.sh lint testDebugUnitTest    # 層1: JVM（解析・重複・取り込み・保存）
ABUILD_FIXTURES=<画像のディレクトリ> \
  scripts/verify-image-ocr.sh               # 層2: 画素→文字（画像があるとき）
scripts/verify-emulator.sh                  # 層3e: エミュレータで instrumentation
API=26 scripts/verify-emulator.sh           #      minSdk の下限でも同じ
```

**層3e は実画像が要る。** 既定は `$HERMES_HOME/fixtures/hatsu-desk/headless.png`（リポジトリにもビルドホストにも置かない）。無ければビルドの前に止まる。実機が要るのは層4（目視・投影の同意）と画像の作成だけ。同じ instrumentation を実機で回す層3r は `DEVICE` を明示したときだけ走る。

層3e は x86_64、実機は arm64 で、`.so` が別物である点は近似として扱う（ADR 0016）。

## 検証端末

| 項目 | 値 |
| --- | --- |
| Android | API 37（17） |
| 画面 | 1080x2410 |
| 接続 | ワイヤレスデバッグ常時 ON、`adb connect <端末のIP>:<接続ポート>` |

接続ポートは再起動で変わる。ペアリングは端末ごとに1回だけ（鍵は `~/.android/adbkey`）。`adb pair` のペア用ポートと `adb connect` の接続用ポートは別物。
