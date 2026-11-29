# ビルド環境 — Android ビルドコンテナ

2026-11-29 / 状態: 稼働確認済み（v4）

> v2 の変更: **常駐をやめ、`--rm` の都度起動にした**（ADR 0005）。v1 の「コンテナを常駐させて `podman exec` で駆動する」は誤っていた。イメージを AGP 9.5 / platform 37.2 に更新し、置き場をリポジトリへ移した。
>
> v3 の変更: **ビルドホストを特定のマシンに固定しない**（ADR 0014）。既定を fcos にし、`scripts/abuild.sh` が同期・実行・回収を担う。層2（画素→文字）もコンテナ内で回すようにした（ADR 0015）。
>
> v4 の変更: **層3 の既定の実行先をエミュレータにした**（ADR 0016）。ビルドイメージとは別タグで、KVM のあるホストで回す。実機は層3r と層4 にだけ要る。

Android のビルド環境を Hermes のコンテナに入れず、ビルドホスト上の専用イメージで動かす。Hermes 側からは SSH 越しに `podman run --rm` で駆動する。

## なぜ入れ子にしないか（実測）

Hermes のコンテナ内でコンテナを動かす案は、条件が足りない。

| 条件 | 結果 |
| --- | --- |
| podman / docker / buildah | どれも無い。ソケットも未マウント |
| ユーザー名前空間 | 作れる（`unshare(CLONE_NEWUSER\|CLONE_NEWNS\|CLONE_NEWPID)` が rc=0） |
| `/proc` のマウント | **不可**（`unshare -Urpf --mount-proc` が `mount /proc failed: Permission denied`） |
| `/dev/fuse` | 無い。fuse-overlayfs が使えず vfs 固定（レイヤを丸ごとコピー） |
| 能力 | `CAP_SYS_ADMIN` を含まない（実測値は ADR 0005）。seccomp フィルタ有効 |
| `sudo` | 通る。ただし bounding set に無い権限は得られない |

runc/crun は `/proc` のマウントと pivot_root を必要とするので、podman を入れてもコンテナは起動しない。user namespace の作成だけは成功するため、`unshare` の rc だけを見て「可能」と判断してはいけない。

Red Hat の podman-in-podman の記事が前提にする `--privileged`（または fuse デバイス＋unconfined な seccomp）を、この環境では満たせない。

## 構成（v4）

| 項目 | 値 |
| --- | --- |
| ホスト | SSH で届いて rootless podman が動く任意の Linux。既定は fcos（ADR 0014） |
| ランタイム | podman 6.1.3（rootless、overlay） |
| イメージ | `localhost/android-build:agp9.5-sdk37` 1.96GB（層2用に tesseract と python3-pil を含む） |
| ベース | `debian:bookworm-slim` + OpenJDK 17.0.21 |
| SDK | cmdline-tools 23.0.0、platform-tools 37.0.3、platforms android-36 / 37.0 / 37.2、build-tools 36.0.0 / 37.0.0 |
| Gradle | 9.6.0（イメージ内 `/opt/gradle`、wrapper も同版で生成） |
| 起動 | `--rm` の都度起動。常駐しない |
| エミュレータ | `localhost/android-emulator:api37-x86_64`（層3e。ビルドイメージとは別タグ） |
| マウント | プロジェクト → `/work`、名前付きボリューム `android-build-gradle` → `/gradle`、署名鍵 `~/.android/hatsu-desk` → `/root/.android` |

固定している値:

- cmdline-tools: `commandlinetools-linux-16111833_latest.zip` / SHA-1 `e025545c62a8e64c7559119566a569fb1dec5f60`
- Gradle: `gradle-9.6.0-bin.zip` / SHA-256 `bbaeb2fef8710818cf0e261201dab964c572f92b942812df0c3620d62a529a01`

## ファイル

| 置き場 | 中身 |
| --- | --- |
| `container/Containerfile`（リポジトリ内） | イメージ定義。版はここが唯一の出所 |
| `scripts/abuild.sh` | ビルド実行（`--rm`）。署名鍵の作成とマウントもここ |
| `scripts/check-no-internet.sh` | `INTERNET` 権限の混入検査 |
| `scripts/verify-image-ocr.sh` / `.py` | 層2（画素→文字）。コンテナ内で回す。端末を要さない（ADR 0015） |
| `scripts/verify-emulator.sh` | 層3e（instrumentation）。エミュレータを起動して回す。端末を要さない（ADR 0016） |
| `scripts/check-keystore-not-tracked.sh` | 署名鍵が git に入っていないことの検査（直接実行できる） |
| `scripts/test-abuild-keystore-guard.sh` | 鍵置き場のガードと鍵の権限のテスト（podman 不要） |
| ビルドホスト `~/.android/hatsu-desk/debug.keystore` | debug 署名鍵。**リポジトリの外**（下記） |

v1 では作業ディレクトリに仮置きしていたが、リポジトリへ移した。環境の再現単位を git のコミットに合わせるため。

## 使い方

```bash
# 開発機（Hermes でも手元でもよい）から。同期・実行・回収はスクリプトがやる
scripts/abuild.sh                      # assembleDebug（APK は dist/ に戻る）
scripts/abuild.sh lint testDebugUnitTest

# ホストを替える
ABUILD_HOST=local scripts/abuild.sh    # 手元に podman がある場合（同期しない）

# イメージを作り直す（ビルドホスト上で1回）
podman build --squash -t localhost/android-build:agp9.5-sdk37 container/
```

`--squash` は付けないと cmdline-tools の zip（172MB）が層に残る。

## ビルドホスト

要件は3つだけ。**SSH で入れる、rootless podman が動く、rsync がある。** イメージは各ホストで1回作る。

| 環境変数 | 既定 | 意味 |
| --- | --- | --- |
| `ABUILD_HOST` | `fcos` | SSH のホスト名。`local` で手元実行（同期しない） |
| `ABUILD_REMOTE_DIR` | `hz-work` | ビルドホスト側の同期先 |
| `ABUILD_IMAGE` | `localhost/android-build:agp9.5-sdk37` | 使うイメージ |
| `ABUILD_KEYSTORE_DIR` | `~/.android/hatsu-desk` | 署名鍵の置き場（**ビルドホスト上**のパス） |
| `ABUILD_SSH_CONFIG` | `~/.ssh/config` | ssh の設定ファイル |
| `ABUILD_FIXTURES` | （無し） | 層2の画像ディレクトリ（ビルドホスト上のパス） |
| `ABUILD_FIXTURE` | `$HERMES_HOME/fixtures/hatsu-desk/headless.png` | 層3e の実画像1枚（**Hermes 側**のパス。毎回ビルドホストへ転送） |
| `ABUILD_FIXTURE_REMOTE_DIR` | `hz-fixtures` | 転送先（`hz-work` とは分ける。同期の `--delete` で消えないように） |
| `ABUILD_EMULATOR_IMAGE` | `localhost/android-emulator:api37-x86_64` | 層3e のイメージ |

同期は `.git` `build` `.gradle` `.kotlin` `dist` を除いた片方向。成果物は APK を `dist/`、テスト結果を各モジュールの `build/test-results/` に戻し、件数を合計して出す。

## 署名鍵（debug.keystore）を持ち越す

`--rm` の都度起動なので、鍵をコンテナの中に作ると毎回別の鍵になり、APK の署名が変わる。すると `adb install -r` が `INSTALL_FAILED_UPDATE_INCOMPATIBLE` で落ち、uninstall → install で**端末のデータと SYSTEM_ALERT_WINDOW などの許可が消える**（Issue #17）。

鍵はホストの `~/.android/hatsu-desk/` に置き、コンテナの `ANDROID_USER_HOME`（`/root/.android`）に丸ごとマウントする。コンテナが消えても鍵はホストに残る。

| 項目 | 値 |
| --- | --- |
| 置き場 | ビルドホスト `~/.android/hatsu-desk/debug.keystore`（`ABUILD_KEYSTORE_DIR` で変更可） |
| コンテナ内の見え方 | `/root/.android/debug.keystore` |
| 別名 | `androiddebugkey` |
| パスワード（store / key） | `android` / `android` |
| 鍵 | RSA 2048、有効 10000 日、`CN=Android Debug,O=Android,C=US` |
| 権限 | ディレクトリ `700`、`debug.keystore` `600` |
| git | 追跡しない（`.gitignore` の `*.keystore` / `*.jks` / `*.p12` / `*.pfx` / `/.android/`） |

鍵は debug 用の共有鍵なので秘密ではないが、リポジトリに入れると「どのビルドも同じ鍵」であることが repo の外から見えなくなる／別の用途に流用されうる。**入れない**運用にし、入っていないことを `scripts/check-keystore-not-tracked.sh` で検査する。

### 置き場のガード

`scripts/abuild.sh` は `ABUILD_KEYSTORE_DIR` が**リポジトリの中を指したら実行前に止まる**（`exit 1`）。

- 子孫（`$PWD/keystore` など）だけでなく、**リポジトリ直下と等しい場合も拒否する**。等値を許すと `-v "$KEYSTORE_DIR:/root/.android"` でリポジトリ全体がコンテナの `/root/.android` として RW マウントされる
- リポジトリを指すシンボリックリンクも、既存なら `realpath -e` で解決してから判定する
- 鍵を作ったあとは**新規生成・既存のどちらでも `debug.keystore` を `600`** にする（`keytool` は umask のまま 644 で作るため）

この判定と権限は `scripts/test-abuild-keystore-guard.sh` が固定する（`podman` をスタブに差し替えるので、イメージもコンテナも要らない）。

### 検査

```bash
scripts/check-keystore-not-tracked.sh     # 追跡・無視されていない鍵が無いこと
scripts/test-abuild-keystore-guard.sh     # 置き場のガードと権限
```

検査は追跡済みの鍵（`*.keystore` / `*.jks` / `*.p12` / `*.pfx`）と、作業ツリーにあって `.gitignore` で無視されていない鍵の両方を見る。追跡されていなければ `.gitignore` に載っていることまで確かめる（載っていない＝次の `git add .` で入りうる）。

### 作る（初回だけ）

`scripts/abuild.sh` が鍵の有無を見て、無ければ同じイメージの中で `keytool` で作る。手でやりたい場合・鍵を作り直したい場合は次を ビルドホスト で実行する（既存の鍵は上書きされるので、消す前に `cp` で退避する）。

```bash
mkdir -p ~/.android/hatsu-desk && chmod 700 ~/.android/hatsu-desk
podman run --rm -v "$HOME/.android/hatsu-desk:/root/.android:Z" \
  localhost/android-build:agp9.5-sdk37 \
  keytool -genkeypair -keystore /root/.android/debug.keystore \
    -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
```

鍵の指紋:

```bash
podman run --rm -v "$HOME/.android/hatsu-desk:/root/.android:Z" \
  localhost/android-build:agp9.5-sdk37 \
  keytool -list -v -keystore /root/.android/debug.keystore -storepass android \
  | grep -E 'SHA256:|Alias name:'
```

### 別マシンで同じ鍵にする（再現手順）

新しいビルド環境でも `install -r` で上書きできるようにするには、**同じ鍵**が要る。順番は次のどちらか。

1. **既存の鍵を配る（推奨・端末のデータが残る）**
   ```bash
   # 既存のビルドホストから
   scp <ビルドホスト>:~/.android/hatsu-desk/debug.keystore /tmp/debug.keystore
   # 新しいマシンで
   mkdir -p ~/.android/hatsu-desk && chmod 700 ~/.android/hatsu-desk
   install -m 600 /tmp/debug.keystore ~/.android/hatsu-desk/debug.keystore
   rm -f /tmp/debug.keystore
   ```
   置いたら `keytool -list -v` の `SHA256:` が元と一致することを確かめる。
2. **新しく作る（端末のデータは消える）**
   `scripts/abuild.sh` を 1 回走らせれば作られる。ただし鍵が違うので、その端末に入っている旧アプリは一度 uninstall が要る（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。以後は安定する。

鍵はどのマシンでも `~/.android/hatsu-desk/debug.keystore` に置く。このパスを変えた場合は `ABUILD_KEYSTORE_DIR` を両方のマシンで同じに設定する。

### 署名が変わっていないことの確認

```bash
scripts/abuild.sh assembleDebug          # 1 回目
cp app/build/outputs/apk/debug/app-debug.apk /tmp/apk1.apk
scripts/abuild.sh clean assembleDebug    # 2 回目（鍵が残っているかを見る）
# apksigner は build-tools の中にあり、イメージの PATH には無い
podman run --rm -v "$PWD:/work:Z" -w /work localhost/android-build:agp9.5-sdk37 bash -lc '
  apksigner=$(ls -1 /opt/android-sdk/build-tools/*/apksigner | sort -V | tail -1)
  "$apksigner" verify --print-certs app/build/outputs/apk/debug/app-debug.apk
'
```

`certificate SHA-256 digest` が 1 回目と 2 回目で一致すればよい（build-tools 37 の apksigner は `V2 Signer: certificate SHA-256 digest: ...` と出す）。`scripts/abuild.sh` もビルドの最後にこの行を出す。

実機での `adb install -r` は端末を占有するので、このリポジトリのビルド検証では自動化しない（`install -r` が通ればデータは残る、という ADB の仕様に依拠する）。

## 層2（画素 → 文字）を回す

端末を使わずに、行帯の切り出しと文字候補の当たりを見る（ADR 0015）。アプリ同梱の `jpn.traineddata` をそのまま使う。

```bash
ABUILD_FIXTURES=/path/on/build/host/fixtures scripts/verify-image-ocr.sh
```

フィクスチャは `<name>.png` と `<name>.expected`（1行1件、上から順）。`.expected` が無ければ読んだ値を表示するだけで合否を出さない。画像が無ければスキップし、そのことを表示する。

- `tesseract` はコンテナ内の 5.3.0。アプリの Tesseract4Android とは**別の engine** なので、これは近似（同じ学習データで近い版）
- SELinux が有効なホストでは `:z` 無しの bind mount が `Permission denied` になる。読めないディレクトリは「空」ではなく**エラー**で落とす

スクリプトは常に `--detect --synthetic` を付けて回す（ADR 0017）。

- `--detect`: アプリと同じ2段で行帯を決める。評価点の列を1回 OCR（PSM 6）→ 単語ボックス → ピッチの格子当て。当たらなければ `regions.json` の値で読む
- `--synthetic`: 実画像から**縦横比だけが違う**画像を作り、自動検出で読む。上を 70px 切る（1080×2340）／下に 100px 足す（1080×2510）／1080×2340 に縮める、の3つ
- `--parity`（既定で常に実行）: `core/src/test/resources/rowband-parity.json` を Kotlin と Python の両方が読み、同じ帯を出すことを検査する。移植がずれるとここで落ちる

実測（2026-11-29）:

| 条件 | 検出あり | 検出なし（旧来の固定テンプレート） |
| --- | --- | --- |
| 1080×2410（実画像） | 6/6 | 6/6 |
| 上を70px 切る（1080×2340） | **6/6** | **1/6**（行が 70px 上へずれる） |
| 下に100px 足す（1080×2510） | **6/6** | **0/6**（比率で帯が上へずれる） |
| 1080×2340 に縮める | 6/6 | 6/6（**比率が変わらないので検出の検査にならない**） |

「縮めた画像」だけでは縦横比が変わらないため、検出の可否を分けられない。切る・足すが本題。


## エミュレータ（層3e）

層3 の既定の実行先は実機ではなくエミュレータ（ADR 0016）。実機が要るのは層3r（同じテストを arm64 で）と層4（目視・投影の同意・fixture の作成）だけ。

| 項目 | 値 |
| --- | --- |
| イメージ | `localhost/android-emulator:api37-x86_64`（`--rm`、ビルドイメージとは別タグ） |
| 中身 | cmdline-tools、platform-tools、emulator、システムイメージ `system-images;android-37.0;aosp_atd;x86_64` と `android-26;default;x86_64` |
| 大きさ | 8.04GB（API 26 を落とすと 3.2GB 減る。`--build-arg API26=0`） |
| API | 26 と 37。26 は minSdk の下限で、これまで実機1台では確かめられなかった |
| 前提 | ビルドホストに `/dev/kvm`（rootless podman では `--device /dev/kvm` で通す） |
| 起動 | `-no-window -gpu off -no-snapshot -no-audio`。実測 13秒（API 37）/ 10秒（API 26）。`swiftshader_indirect` はこの構成でセグフォルトする |
| 接続 | コンテナ内の `adb` が `emulator-5554` を見る。ホストの adb は使わない |

**x86_64 の `.so` は近似である。** Tesseract4Android 4.9.0 の AAR は `arm64-v8a` / `armeabi-v7a` / `x86` / `x86_64` を同梱しており、エミュレータで動くのは x86_64。実機の arm64 とは別バイナリなので、**層3e が緑でも arm64 が正しいことは保証しない**。層3e が見るのは Android 実行環境での統合（tessdata の展開、JNI のロード、保存経路）と API 水準の差。ABI そのものは層3r で見る。

検証用の APK は x86_64 を含める（debug のみ）。製品の ABI 構成（`arm64-v8a` のみ）は変えない。

**実画像は必須。** 画像を渡さずに回すと、読み取りの経路が確かめられないまま `OK (4 tests)` が出る。層3e の価値はそこにあるので、無ければ準備で停止する（終了コード 2、ビルドもしない）。

画像は**リポジトリにもビルドホストにも常設しない**。Hermes 側の `$HERMES_HOME/fixtures/hatsu-desk/` で別管理し、`verify-emulator.sh` が毎回ビルドホストの `hz-fixtures/` へ送ってからマウントする。`hz-work` に置くと `abuild.sh` の `rsync --delete` で消える（実測）。

画像を作るのは層4（人間）。ゲーム画面を撮る操作は自動化しない（ADR 0001）。

`scripts/verify-emulator.sh` の終了コードは、合格 0 / 不合格 1 / 準備の失敗 2 / **KVM が無くスキップ 3**。スキップを成功と同じ 0 にしない。既定ゲートでは 3 を「未検証」として扱い、緑と区別する。

イメージは Google 公式の SDK から組む。第三者のエミュレータイメージは使わない（中身を追えないため）。

## 検証結果

2026-11-29 / **ビルドホストを fcos に移して実測（ADR 0014・0015）。**

| 項目 | 実測 |
| --- | --- |
| イメージのビルド | 1分11秒（fcos、podman 6.1.3、`--squash`）→ 1.96GB |
| 初回 `assembleDebug`（キャッシュ空） | 1分33秒、APK 22,337,355 bytes |
| 2回目以降 `assembleDebug`（キャッシュ温） | 4秒 |
| `lint testDebugUnitTest` | 45秒、**183件 failures=0 errors=0 skipped=0** |
| 署名証明書 SHA-256 | `a1f13856…`（従来のホストでの値と一致。鍵をバイト単位で移したため） |
| APK の ABI | `arm64-v8a` のみ（5 個の .so） |
| `INTERNET` 権限 | 無し |
| 層2（`verify-image-ocr.sh`） | 合成フィクスチャ6行すべて一致。期待値を1行わざと外すと **exit 1** |
| 同期 | リポジトリ 16MB 程度。rsync で1秒未満 |
| 層3e（`verify-emulator.sh`） | 通しで 23秒。API 37 と 26 で `OK (4 tests)`、画像つきで6行すべて一致 |
| 層3e の APK | 22,337,355 → 30,353,430 bytes（+7.6MiB、x86_64 を足した検証用） |
| エミュレータのイメージ | 8.04GB、ビルド 2分15秒 |

層2の画像はリポジトリに置いていない（ゲーム画像を再配布しない）。実走したのは、行帯の位置に数字を描いた合成画像で、切り出しと OCR の経路が端末なしで通ることの確認。**実画面での精度は層3r（実機）で見る。**

2026-11-28 / 署名鍵の共有（Issue #17）を入れた状態で `clean assembleDebug` を 2 回。署名証明書 `SHA-256` は 2 回とも `a1f13856cc97ec86ed9c51b3f0a3bffbe2708a335a93f6153b4d27c8dd6c3833`、APK の `sha256sum` も一致した。鍵の mtime とハッシュは 2 回目で変わらず（＝作り直されていない）。修正前の `abuild.sh` で同じことをすると 2 回で別の指紋（`1689b10a…` / `8d169554…`）になった。

2026-11-28 / PR #23 の指摘対応（リポジトリ直下の拒否・鍵の `600`・`*.pfx` の検査）を入れて `clean assembleDebug` を 2 回。署名証明書 `SHA-256` は 2 回とも `a1f13856cc97ec86ed9c51b3f0a3bffbe2708a335a93f6153b4d27c8dd6c3833`、APK の `sha256sum` も 2 回とも `ab0f0428…` で一致した。鍵は 1 回目で `644 → 600` になり、2 回目も `600` のまま（`== debug keystore を作る ==` はどちらにも出ない＝作り直されていない）。`ABUILD_KEYSTORE_DIR=$PWD` は `exit 1`、`scripts/check-keystore-not-tracked.sh` は直接実行で `OK`、`scripts/test-abuild-keystore-guard.sh` は 9 件すべて ok。

`assembleDebug` が 21 秒で通り、APK が出た。

```
BUILD SUCCESSFUL in 21s
app/build/outputs/apk/debug/app-debug.apk  13M
```

`aapt2 dump permissions` の出力は `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` のみで、`INTERNET` は無い。`aapt2 dump badging` は `compileSdkVersion='37'`、`platformBuildVersionName='17'`、`application-label:'構成ビューア'`。

## 注意

- **`buildToolsVersion` を明示する。** AGP の既定はイメージに無い版を指すことがあり、その場合ビルド時に SDK へ取りに行く。その層はイメージに残らないので毎回取り直しになる。プロジェクト側で書き、イメージにも既定版を入れる
- **AGP 9 では `org.jetbrains.kotlin.android` を手で適用しない。** AGP が Kotlin を内蔵しており、手で当てると `ApplicationExtensionImpl cannot be cast to BaseExtension` で落ちる。Compose のコンパイラプラグインだけを当てる
- **`compileSdk = 37` は `android-37.0` を指す。** compose 1.13 は 37.1 以上を要求するので `compileSdkMinor = 2` を併記する
- Gradle はイメージにも入れてある（wrapper 生成とフォールバック用）。プロジェクトでは wrapper を使う
- `sdkmanager` は「Android CLI へ移行せよ」という警告を出す。動作に影響はない
- rootless podman なので、コンテナ内の root はホストの一般ユーザーに写像される
- **手で rsync するときは除外を必ず付ける。** `--exclude build` を忘れると、手元の古い APK（例: ABI を絞る前の 13MB 版）がビルドホストの成果物を上書きし、新しいビルドを測ったつもりで古い APK を回収する（実測で踏んだ）。同期は `scripts/abuild.sh` に任せる
- **ビルドホストが落ちても移せる。** `ABUILD_HOST` の1行で別ホストに切り替わる（ADR 0014）。ただし署名鍵を移さないと署名が変わり、`install -r` が落ちる
