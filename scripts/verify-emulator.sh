#!/usr/bin/env bash
# 層3e（エミュレータ）をビルドホストで回す。端末を要さない（ADR 0016）。
#
#   scripts/verify-emulator.sh                    # API 37
#   API=26 scripts/verify-emulator.sh             # API 26（minSdk の下限）
#   ABUILD_HOST=local scripts/verify-emulator.sh  # 手元の podman で
#   ABUILD_FIXTURE=/path/to/headless.png scripts/verify-emulator.sh
#       → 実画像は**必須**。既定は Hermes 側の
#         ${HERMES_HOME:-~/.hermes}/fixtures/hatsu-desk/headless.png
#         （リポジトリには置かない。ビルドホストへは毎回転送する）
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
# 実画像の置き場。Hermes の data dir 配下で別管理し、リポジトリには置かない。
# HOME が data dir の中にある配置（HOME=$HERMES_HOME/home）でも当たるよう候補を辿る。
resolve_fixture() {
  local c
  for c in "${HERMES_HOME:-}/fixtures/hatsu-desk/headless.png" \
           "$HOME/.hermes/fixtures/hatsu-desk/headless.png" \
           "$(dirname "$HOME")/.hermes/fixtures/hatsu-desk/headless.png"; do
    [[ -n "$c" && -f "$c" ]] && { printf '%s\n' "$c"; return 0; }
  done
  return 1
}
# 明示された値は上書きしない（間違ったパスを黙って既定で埋めない）
if [[ -n "${ABUILD_FIXTURE:-}" ]]; then
  FIXTURE="$ABUILD_FIXTURE"
else
  FIXTURE="$(resolve_fixture || true)"
fi
REMOTE_FIXTURE_DIR="${ABUILD_FIXTURE_REMOTE_DIR:-hz-fixtures}"
# 画面ごとの実画像（画面B など）。1枚ではなく名前で複数扱う。
SCREEN_DIR="${ABUILD_SCREEN_DIR:-$(dirname "$(dirname "$FIXTURE")")/hatsu-desk/screens}"
REMOTE_SCREEN_DIR="${ABUILD_SCREEN_REMOTE_DIR:-hz-screens}"
ABIS="${ABUILD_ABIS:-arm64-v8a,x86_64}"

# 実画像は git 管理外なので、指紋で同一性を固定する。黙って別の画像で緑にしない。
FIXTURE_SUM_FILE="$PROJ/scripts/fixture-headless.sha256"
check_fixture_sum() {
  [[ -f "$FIXTURE" ]] || return 0   # 不在は後段で「必須」として止める
  local want got
  want=$(awk '$2 == "headless.png" {print $1; exit}' "$FIXTURE_SUM_FILE" 2>/dev/null)
  if [[ -z "$want" ]]; then
    echo "指紋が未記録: $FIXTURE_SUM_FILE" >&2
    echo "  sha256sum \"$FIXTURE\" の1列目を headless.png の行に書く" >&2
    exit 2
  fi
  got=$(sha256sum "$FIXTURE" | awk '{print $1}')
  if [[ "$want" != "$got" ]]; then
    echo "実画像が記録と違う: $FIXTURE" >&2
    echo "  記録: $want" >&2
    echo "  実測: $got" >&2
    echo "  画像を意図して替えたなら $FIXTURE_SUM_FILE を更新する" >&2
    exit 2
  fi
}
check_fixture_sum

SSH=(ssh -F "$SSH_CONFIG" -o BatchMode=yes)

run_remote() { "${SSH[@]}" "$HOST" "$1"; }

if [[ "$HOST" == "local" ]]; then
  RHOME="$HOME"
  [[ -c /dev/kvm ]] || { echo "skip: /dev/kvm が無い（層3e は回せない）" >&2; exit 3; }
else
  RHOME=$(run_remote 'echo $HOME')
  # KVM の無いホストでは層3e は回せない。黙って緑にせずスキップと出す（ADR 0016）。
  run_remote 'test -c /dev/kvm' || { echo "skip: $HOST に /dev/kvm が無い（層3e は回せない）" >&2; exit 3; }
  # イメージが無ければ作り方を出す（勝手に数 GB 級のビルドを始めない）
  if ! run_remote "podman image exists '$IMAGE'"; then
    echo "エミュレータのイメージが無い: $IMAGE" >&2
    echo "  $HOST で: podman build -t $IMAGE container/emulator/" >&2
    exit 2
  fi
fi

# 実画像は必須。無いまま緑にすると、既定ゲートが層1だけになる（ADR 0016）。
# ビルドの前に確かめる（数分かけてビルドしてから落ちないように）。
if [[ "$HOST" == "local" ]]; then
  [[ -f "$FIXTURE" ]] || { echo "実画像が無い: $FIXTURE（必須。ABUILD_FIXTURE で指定する）" >&2; exit 2; }
  REMOTE_FIXTURE="$FIXTURE"
else
  # Hermes 側の画像をビルドホストへ送る。プロジェクトの同期先（hz-work）には
  # 置かない。abuild.sh の rsync --delete で消えるため（実測）。~ や相対パスを
  # podman に渡すとボリューム名として解釈されて落ちるので、絶対パスにする。
  [[ -f "$FIXTURE" ]] || { echo "実画像が無い（Hermes 側）: $FIXTURE（必須。ABUILD_FIXTURE で指定する）" >&2; exit 2; }
  run_remote "mkdir -p '$RHOME/$REMOTE_FIXTURE_DIR'"
  rsync -az -e "ssh -F $SSH_CONFIG" "$FIXTURE" "$HOST:$REMOTE_FIXTURE_DIR/headless.png"
  REMOTE_FIXTURE="$RHOME/$REMOTE_FIXTURE_DIR/headless.png"
  # 画面B など他の実画面。<dir>/ 直下の *.png を名前そのままで送る。
  # 画面A の headless.png と衝突しないよう、こちらは別のディレクトリに置く。
  if [[ -d "$SCREEN_DIR" ]]; then
    run_remote "mkdir -p '$RHOME/$REMOTE_SCREEN_DIR'"
    rsync -az --exclude '.*' -e "ssh -F $SSH_CONFIG" "$SCREEN_DIR/"*.png \
      "$HOST:$REMOTE_SCREEN_DIR/" 2>/dev/null || true
    SCREEN_COUNT=$(run_remote "ls -1 '$RHOME/$REMOTE_SCREEN_DIR'/*.png 2>/dev/null | wc -l")
    [[ "$SCREEN_COUNT" -gt 0 ]] && echo "== 画面の実画像: $SCREEN_COUNT 枚（$REMOTE_SCREEN_DIR）"
  fi
fi

# 検証用に x86_64 を足してビルドする。製品の ABI は arm64-v8a のまま（ADR 0013 / 0016）。
echo "== ビルド（abi=$ABIS）"
bash "$PROJ/scripts/abuild.sh" :app:assembleDebug :app:assembleDebugAndroidTest "-Phatsu.abis=$ABIS"

# コンテナのスクリプトはイメージに焼き込まれている。作業ツリーの版で上書きして、
# 編集がビルドし直しなしで効くようにする（焼き込まれた版と取り違える事故を防ぐ）。
CMD=(podman run --rm --device /dev/kvm -e "API=$API"
     -v "$RHOME/$REMOTE_DIR/container/emulator/run-layer3e.sh:/run-layer3e.sh:ro,Z"
     -v "$RHOME/$REMOTE_DIR/app/build/outputs/apk/debug/app-debug.apk:/work/app-debug.apk:Z"
     -v "$RHOME/$REMOTE_DIR/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk:/work/app-debug-androidTest.apk:Z"
     -v "$REMOTE_FIXTURE:/work/headless.png:ro,Z"
     -v "$RHOME/$REMOTE_SCREEN_DIR:/work/screens:ro,Z"
     "$IMAGE")

if [[ "$HOST" == "local" ]]; then
  "${CMD[@]}"
else
  run_remote "$(printf '%q ' "${CMD[@]}")"
fi
