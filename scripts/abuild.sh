#!/usr/bin/env bash
# Android ビルドを、SSH で届くホストの rootless podman で回す。
#
#   scripts/abuild.sh                      # assembleDebug（既定ホスト fcos）
#   scripts/abuild.sh lint testDebugUnitTest
#   ABUILD_HOST=<別ホスト> scripts/abuild.sh  # ホストは差し替えられる
#   ABUILD_HOST=local scripts/abuild.sh    # 手元に podman がある場合
#
# 特定のマシンに依存しない。SSH で届いて podman が動けば、どのホストでも同じ。
# 常駐させない。毎回 --rm で起動し、Gradle のキャッシュだけ名前付きボリュームに残す。
# 常駐させると、イメージを更新しても古いコンテナが動き続けて新しい版が使われない。
#
# 署名鍵（debug.keystore）はビルドホストのリポジトリ外に置き、コンテナの /root/.android に
# マウントする。コンテナと一緒に鍵が消えると APK の署名が毎回変わり、`adb install -r` が
# INSTALL_FAILED_UPDATE_INCOMPATIBLE で落ちて端末のデータと許可が消える（Issue #17）。
# 置き場は ABUILD_KEYSTORE_DIR で変えられる。
set -euo pipefail

SELF_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJ="${ABUILD_PROJ:-$(cd "$SELF_DIR/.." && pwd)}"
HOST="${ABUILD_HOST:-fcos}"
REMOTE_DIR="${ABUILD_REMOTE_DIR:-hz-work}"
SSH_CONFIG="${ABUILD_SSH_CONFIG:-$HOME/.ssh/config}"
SSH=(ssh -F "$SSH_CONFIG" -o BatchMode=yes)

TASKS=("$@")
[ ${#TASKS[@]} -eq 0 ] && TASKS=(assembleDebug)

# :app の testDebugUnitTest は :core の test を走らせないので、頼まれたときだけ :core:test を足す。
HAS_APP_TEST=0; HAS_CORE_TEST=0
for t in "${TASKS[@]}"; do
  case "$t" in *testDebugUnitTest*) HAS_APP_TEST=1;; esac
  case "$t" in :core:test|test|:core:testDebugUnitTest) HAS_CORE_TEST=1;; esac
done
if [ "$HAS_APP_TEST" -eq 1 ] && [ "$HAS_CORE_TEST" -eq 0 ]; then
  TASKS+=(":core:test")
  echo "== :core:test を足した（:app のテストは :core を走らせない）"
fi

# --- リモートモード: 同期してビルドホストの自分自身を local モードで呼ぶ ---
if [ "$HOST" != "local" ]; then
  echo "== 同期: $PROJ -> $HOST:$REMOTE_DIR"
  rsync -az --delete \
    --exclude .git --exclude build --exclude .gradle --exclude .kotlin --exclude dist \
    -e "ssh -F $SSH_CONFIG" "$PROJ/" "$HOST:$REMOTE_DIR/"

  echo "== ビルド: $HOST（rootless podman, --rm）"
  # ssh は引数を空白で連結するので、タスク名は %q で包む。
  Q=()
  for t in "${TASKS[@]}"; do Q+=("$(printf '%q' "$t")"); done
  "${SSH[@]}" "$HOST" \
    "cd $REMOTE_DIR && ABUILD_HOST=local bash scripts/abuild.sh ${Q[*]}"

  # 成果物とテスト結果だけ手元へ戻す。同期は片方向にして、生成物で作業ツリーを汚さない。
  mkdir -p "$PROJ/dist"
  APK="app/build/outputs/apk/debug/app-debug.apk"
  if "${SSH[@]}" "$HOST" "test -f $REMOTE_DIR/$APK"; then
    rsync -az -e "ssh -F $SSH_CONFIG" "$HOST:$REMOTE_DIR/$APK" "$PROJ/dist/"
    echo "== APK: dist/app-debug.apk ($(wc -c < "$PROJ/dist/app-debug.apk") bytes)"
  fi
  for m in app core; do
    if "${SSH[@]}" "$HOST" "test -d $REMOTE_DIR/$m/build/test-results"; then
      mkdir -p "$PROJ/$m/build"
      rsync -az -e "ssh -F $SSH_CONFIG" \
        "$HOST:$REMOTE_DIR/$m/build/test-results/" "$PROJ/$m/build/test-results/"
    fi
  done

  # 件数は stdout ではなくレポートから数える（Gradle の要約は skipped を出さないことがある）。
  python3 - "$PROJ" <<'PY'
import glob, sys, xml.etree.ElementTree as ET
tests = fails = errors = skipped = 0
for f in glob.glob(sys.argv[1] + "/*/build/test-results/**/TEST-*.xml", recursive=True):
    root = ET.parse(f).getroot()
    tests += int(root.get("tests", 0)); fails += int(root.get("failures", 0))
    errors += int(root.get("errors", 0)); skipped += int(root.get("skipped", 0))
if tests:
    print(f"== テスト: {tests}件 failures={fails} errors={errors} skipped={skipped}")
PY
  exit 0
fi

# --- ここから local モード（ビルドホスト上で走る） ---
IMAGE="${ABUILD_IMAGE:-localhost/android-build:agp9.5-sdk37}"
KEYSTORE_DIR="${ABUILD_KEYSTORE_DIR:-$HOME/.android/hatsu-desk}"

# 鍵はリポジトリの外に置く。コンテナの ANDROID_USER_HOME=/root/.android に
# このディレクトリを丸ごと当てるので、鍵は $KEYSTORE_DIR/debug.keystore に残る。
# realpath -m はディレクトリが未作成でも正規化する（作成前に判定したい）。
KEYSTORE_REAL="$(realpath -m "$KEYSTORE_DIR")"
PROJ_REAL="$(realpath -m "$PROJ")"
# 既にあればシンボリックリンクも解決する（リポジトリを指すリンクを外から渡されても防ぐ）。
if [ -e "$KEYSTORE_DIR" ]; then
  KEYSTORE_REAL="$(realpath -e "$KEYSTORE_DIR")"
fi

# 子孫だけでなく**等しい場合も**拒否する。等値を許すとリポジトリ全体が
# コンテナの /root/.android として RW マウントされ、鍵置き場のつもりで
# 作業ツリーを丸ごと渡すことになる。
case "$KEYSTORE_REAL" in
  "$PROJ_REAL" | "$PROJ_REAL"/*)
    echo "NG: 鍵の置き場がリポジトリの中: $KEYSTORE_DIR" >&2
    exit 1
    ;;
esac
mkdir -p "$KEYSTORE_DIR"
chmod 700 "$KEYSTORE_DIR"

# 鍵が無ければ作る。別名・パスワード・鍵長・有効期限は AGP の既定
# （androiddebugkey / android / RSA 2048 / 10000 日）に合わせる。
# ホストに keytool を要求しないよう、同じイメージの中で作る。
if [ ! -f "$KEYSTORE_DIR/debug.keystore" ]; then
  echo "== debug keystore を作る: $KEYSTORE_DIR/debug.keystore =="
  podman run --rm \
    -v "$KEYSTORE_DIR:/root/.android:Z" \
    "$IMAGE" \
    keytool -genkeypair \
      -keystore /root/.android/debug.keystore \
      -storepass android -keypass android \
      -alias androiddebugkey \
      -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=Android Debug,O=Android,C=US"
fi

# 新規生成・既存のどちらでも 600 にする。鍵は本人だけが読めればよい。
# keytool は umask のまま（644）で作るので、生成直後と旧版が残した既存鍵の
# 両方をここで締める。ディレクトリは 700 なので、鍵単体も 600 に揃える。
chmod 600 "$KEYSTORE_DIR/debug.keystore"

podman run --rm \
  -v "$PROJ:/work:Z" \
  -v android-build-gradle:/gradle \
  -v "$KEYSTORE_DIR:/root/.android:Z" \
  -w /work \
  "$IMAGE" \
  bash -lc "gradle --no-daemon --console=plain ${TASKS[*]}"

# ビルドが通っても、通信権限が混入していれば成果物にしない（ADR 0010）。
# ここが失敗すると set -e でスクリプト全体が失敗する。
echo "== INTERNET 権限の検査 =="
bash "$PROJ/scripts/check-no-internet.sh" --merged

# 署名が今の鍵のものかを毎回出す。2 回続けてビルドして、この値が変わっていたら
# 鍵が別物になっている（＝また install -r が通らなくなる）。
# apksigner は build-tools の中にあり、イメージの PATH には入っていない。
APK="app/build/outputs/apk/debug/app-debug.apk"
if [ -f "$PROJ/$APK" ]; then
  echo "== 署名証明書 =="
  podman run --rm -v "$PROJ:/work:Z" -w /work "$IMAGE" bash -lc '
    apksigner=$(ls -1 /opt/android-sdk/build-tools/*/apksigner | sort -V | tail -1)
    "$apksigner" verify --print-certs "$1" \
      | grep -E "certificate (DN|SHA-256 digest)"
  ' _ "$APK"
fi
