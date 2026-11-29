#!/usr/bin/env bash
# 層2（画素 → 文字）をビルドホストのコンテナで回す。端末を要さない（ADR 0015）。
#
#   ABUILD_FIXTURES=/path/to/fixtures scripts/verify-image-ocr.sh
#   ABUILD_HOST=local ABUILD_FIXTURES=... scripts/verify-image-ocr.sh
#
# フィクスチャは**ビルドホスト上のパス**で渡す（リポジトリには置かない）。
# 画像が無ければスキップし、そのことを表示する。
set -euo pipefail

SELF_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJ="${ABUILD_PROJ:-$(cd "$SELF_DIR/.." && pwd)}"
HOST="${ABUILD_HOST:-fcos}"
REMOTE_DIR="${ABUILD_REMOTE_DIR:-hz-work}"
SSH_CONFIG="${ABUILD_SSH_CONFIG:-$HOME/.ssh/config}"
IMAGE="${ABUILD_IMAGE:-localhost/android-build:agp9.5-sdk37}"
FIXTURES="${ABUILD_FIXTURES:-}"

SSH=(ssh -F "$SSH_CONFIG" -o BatchMode=yes)

if [ -z "$FIXTURES" ]; then
  echo "ABUILD_FIXTURES を渡す（ビルドホスト上の画像ディレクトリ）" >&2
  exit 2
fi

if [ "$HOST" != "local" ]; then
  rsync -az --delete \
    --exclude .git --exclude build --exclude .gradle --exclude .kotlin --exclude dist \
    -e "ssh -F $SSH_CONFIG" "$PROJ/" "$HOST:$REMOTE_DIR/"
  "${SSH[@]}" "$HOST" \
    "cd $REMOTE_DIR && ABUILD_HOST=local ABUILD_FIXTURES=$(printf '%q' "$FIXTURES") bash scripts/verify-image-ocr.sh"
  exit $?
fi

if [ ! -d "$FIXTURES" ]; then
  echo "== 層2: フィクスチャが無いのでスキップ（$FIXTURES）=="
  exit 0
fi

# 学習データはアプリ同梱のものをそのまま使う（違いを持ち込まない）。
# 行帯はアプリと同じ自動検出（細い帯を1回 OCR → 単語ボックス → 格子当て）で決め、
# さらに縦横比の違う画像を実画像から作って、検出が効くことを確かめる（--synthetic）。
podman run --rm \
  -v "$PROJ:/work:Z" \
  -v "$FIXTURES:/fixtures:ro,z" \
  -w /work \
  "$IMAGE" \
  python3 scripts/verify-image-ocr.py \
    --fixtures /fixtures \
    --tessdata /work/app/src/main/assets/tessdata \
    --detect --synthetic
