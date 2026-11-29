#!/usr/bin/env bash
# 層3e（エミュレータ）をビルドホストで回す。端末を要さない（ADR 0016）。
#
#   scripts/verify-emulator.sh                    # API 37
#   API=26 scripts/verify-emulator.sh             # API 26（minSdk の下限）
#   ABUILD_HOST=local scripts/verify-emulator.sh  # 手元の podman で
#   ABUILD_FIXTURE=/path/on/build-host/headless.png scripts/verify-emulator.sh
#       → 画像を渡すと読み取りまで検査する。パスは**ビルドホスト上のもの**
#         （リポジトリには置かない）
#       注意: 評価点の列が `26,547pt` のように pt を伴う画像でないと、
#       OCR が数字を読めても RankingOcr.parseRows が行を作れず赤になる（実測）。
#       合成画像を作るときは pt を入れる。実キャプチャは元から入っている。
#
# 前提: ビルドホストに /dev/kvm があり、エミュレータのイメージがビルド済み。
#   podman build -t localhost/android-emulator:api37-x86_64 container/emulator/
#
# 終了コード: 0 = OK / 1 = 検査に失敗 / 2 = 準備で停止 / 3 = スキップ（KVM なし）
set -euo pipefail

SELF_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJ="${ABUILD_PROJ:-$(cd "$SELF_DIR/.." && pwd)}"
HOST="${ABUILD_HOST:-fcos}"
REMOTE_DIR="${ABUILD_REMOTE_DIR:-hz-work}"
SSH_CONFIG="${ABUILD_SSH_CONFIG:-$HOME/.ssh/config}"
IMAGE="${ABUILD_EMULATOR_IMAGE:-localhost/android-emulator:api37-x86_64}"
API="${API:-37.0}"
FIXTURE="${ABUILD_FIXTURE:-}"
ABIS="${ABUILD_ABIS:-arm64-v8a,x86_64}"

SSH=(ssh -F "$SSH_CONFIG" -o BatchMode=yes)

run_remote() { "${SSH[@]}" "$HOST" "$1"; }

if [[ "$HOST" == "local" ]]; then
  RHOME="$HOME"
  [[ -c /dev/kvm ]] || { echo "skip: /dev/kvm が無い（層3e は回せない）" >&2; exit 3; }
else
  RHOME=$(run_remote 'echo $HOME')
  # KVM の無いホストでは層3e は回せない。黙って緑にせずスキップと出す（ADR 0016）。
  run_remote 'test -c /dev/kvm' || { echo "skip: $HOST に /dev/kvm が無い（層3e は回せない）" >&2; exit 3; }
  # イメージが無ければ作り方を出す（勝手に 11GB 級のビルドを始めない）
  if ! run_remote "podman image exists '$IMAGE'"; then
    echo "エミュレータのイメージが無い: $IMAGE" >&2
    echo "  $HOST で: podman build -t $IMAGE container/emulator/" >&2
    exit 2
  fi
fi

# 検証用に x86_64 を足してビルドする。製品の ABI は arm64-v8a のまま（ADR 0013 / 0016）。
echo "== ビルド（abi=$ABIS）"
bash "$PROJ/scripts/abuild.sh" :app:assembleDebug :app:assembleDebugAndroidTest "-Phatsu.abis=$ABIS"

CMD=(podman run --rm --device /dev/kvm -e "API=$API"
     -v "$RHOME/$REMOTE_DIR/app/build/outputs/apk/debug/app-debug.apk:/work/app-debug.apk:Z"
     -v "$RHOME/$REMOTE_DIR/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk:/work/app-debug-androidTest.apk:Z")
# フィクスチャは**ビルドホスト上のパス**。~ や相対パスを据え置くと podman が
# ボリューム名として解釈して落ちる（実測: `fixtures/x.png` で
# "creating named volume" エラー）。リモートのホーム基準の絶対パスに直し、
# 存在も先に確かめる。
if [[ -n "$FIXTURE" ]]; then
  FIXTURE="${FIXTURE/#\~/$RHOME}"
  [[ "$FIXTURE" == /* ]] || FIXTURE="$RHOME/$FIXTURE"
  if [[ "$HOST" == "local" ]]; then
    [[ -f "$FIXTURE" ]] || { echo "フィクスチャが無い: $FIXTURE" >&2; exit 2; }
  else
    run_remote "test -f $(printf '%q' "$FIXTURE")" \
      || { echo "ビルドホストにフィクスチャが無い: $FIXTURE" >&2; exit 2; }
  fi
  CMD+=(-v "$FIXTURE:/work/headless.png:ro,Z")
fi
CMD+=("$IMAGE")

if [[ "$HOST" == "local" ]]; then
  "${CMD[@]}"
else
  run_remote "$(printf '%q ' "${CMD[@]}")"
fi
