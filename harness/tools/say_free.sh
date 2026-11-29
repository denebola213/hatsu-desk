#!/bin/sh
# 子エージェントを起動する前に、レビューが走っていないことを確かめる。
#
# なぜ要るか:
#   レビュー担当は1人・直列と決めたのに、実際には2人が同時に走り、
#   互いの指摘が見えないまま同じコミットに承認が重なった（PR #60）。
#   「文書に書く」「指示に書く」では守られなかった。起動の入口で止める。
#
# 使い方:
#   harness/tools/say_free.sh            # 0 なら誰も走っていない
#   harness/tools/say_free.sh --wait 60  # 最大60秒待つ
#
# 何を見るか:
#   ロック（review_once.py と同じファイル）が取れるか。
#   取れなければ、レビュー担当がまだ動いている。
set -u

here=$(cd "$(dirname "$0")" && pwd)
repo=$(git rev-parse --show-toplevel 2>/dev/null || echo hatsu-desk)
name=$(basename "$repo" | tr ' ' '_')
lock="${HATSU_REVIEW_LOCK_DIR:-/tmp}/hatsu-review-$name.lock"

wait_for=0
if [ "${1:-}" = --wait ] && [ -n "${2:-}" ]; then
  wait_for=$2
fi

python3 - "$lock" "$wait_for" <<'PY'
import fcntl
import sys
import time

path, wait_for = sys.argv[1], int(sys.argv[2])
with open(path, "w") as f:
    deadline = time.time() + wait_for
    while True:
        try:
            fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
            print("空いています。レビュー担当を1人だけ起動してよい。")
            sys.exit(0)
        except BlockingIOError:
            if time.time() >= deadline:
                print(
                    "レビュー担当がまだ走っています。直列に1人だけ。\n"
                    "  終わるのを待つか、その担当に続きをさせること。\n"
                    "  2人目を起動すると、互いの指摘が見えないまま\n"
                    "  同じコミットに承認が重なる（PR #60 で実際に起きた）。",
                    file=sys.stderr,
                )
                sys.exit(1)
            time.sleep(2)
PY
