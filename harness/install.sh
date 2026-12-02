#!/usr/bin/env bash
# harness を Hermes に取り付ける。リポジトリが正で、Hermes の data dir へは symlink で入れる。
# 何度実行しても同じ状態になる。
#
#   使い方: harness/install.sh [HERMES_HOME]
#
# HERMES_HOME を省いた場合は $HERMES_HOME → $HOME/.hermes → $XDG_CONFIG_HOME/hermes の順に探す。
# 見つからない場合は引数で渡す。
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
HARNESS="$REPO/harness"

resolve_home() {
  for c in "${1:-}" "${HERMES_HOME:-}" "$HOME/.hermes" "${XDG_CONFIG_HOME:-$HOME/.config}/hermes"; do
    if [ -n "$c" ] && [ -f "$c/config.yaml" ]; then echo "$c"; return; fi
  done
  echo "HERMES_HOME を特定できない。引数か HERMES_HOME で渡す" >&2; exit 1
}
HH="$(resolve_home "${1:-}")"
echo "repo=$REPO"
echo "hermes_home=$HH"

chmod +x "$HARNESS"/hooks/*.py

# 1) フックのスクリプト
mkdir -p "$HH/agent-hooks"
for f in "$HARNESS"/hooks/*.py; do
  ln -sfn "$f" "$HH/agent-hooks/$(basename "$f")"
done
ln -sfn "$HARNESS/hooks/policy.json" "$HH/agent-hooks/policy.json"

# 2) スキル
mkdir -p "$HH/skills/software-development"
ln -sfn "$HARNESS/skills/agent-dev-org" "$HH/skills/software-development/agent-dev-org"

# 3) ローカル専用の policy 上書き（git 管理外）。絶対パスはここにだけ書く
LOCAL_POLICY="$HARNESS/hooks/policy.local.json"
python3 - "$LOCAL_POLICY" "$REPO" "$HH" <<'PY'
import json, os, shutil, sys
out, repo, hh = sys.argv[1:4]
home = os.path.join(hh, "home")
policy = {
    "protected_repos": [repo, os.path.join(home, "dev", "hatsu-desk")],
    "tools": {
        "gh": shutil.which("gh") or os.path.join(home, ".local", "bin", "gh"),
        "adb": shutil.which("adb") or os.path.join(home, "opt", "platform-tools", "adb"),
    },
}
with open(out, "w", encoding="utf-8") as f:
    json.dump(policy, f, ensure_ascii=False, indent=2)
    f.write("\n")
print("policy.local.json を書いた:", out)
PY

# 4) hooks ブロック（既にあれば触らない）
if grep -q '^hooks:' "$HH/config.yaml"; then
  echo "config.yaml に hooks: があるため追記しない（手で確認する）"
else
  cp "$HH/config.yaml" "$HH/config.yaml.bak-$(date +%Y%m%d%H%M%S)"
  cat >> "$HH/config.yaml" <<YAML

# --- harness/install.sh が追記。ここから下は harness が管理する ---
hooks:
  pre_tool_call:
    - matcher: "terminal"
      command: "$HH/agent-hooks/git_guard.py"
      timeout: 20
      fail_closed: true
    - matcher: "terminal"
      command: "$HH/agent-hooks/adb_guard.py"
      timeout: 15
      fail_closed: true
    - matcher: "terminal"
      command: "$HH/agent-hooks/milestone_guard.py"
      timeout: 150
      fail_closed: true
  post_tool_call:
    - matcher: "terminal"
      command: "$HH/agent-hooks/audit_log.py"
      timeout: 5
# --- ここまで ---
YAML
  echo "config.yaml に hooks を追記した"
fi

# 5) 同意（gateway は対話プロンプトを出さないので明示的に許可する）
AL="$HH/shell-hooks-allowlist.json"
python3 - "$AL" "$HH/agent-hooks" <<'PY'
import json, sys
from pathlib import Path
path, hooks = Path(sys.argv[1]), Path(sys.argv[2])
want = [
    ("pre_tool_call", str(hooks / "git_guard.py")),
    ("pre_tool_call", str(hooks / "adb_guard.py")),
    ("pre_tool_call", str(hooks / "milestone_guard.py")),
    ("post_tool_call", str(hooks / "audit_log.py")),
]
data = {"approvals": []}
if path.exists():
    try:
        data = json.loads(path.read_text())
    except Exception:
        data = {"approvals": []}
cur = {(a["event"], a["command"]) for a in data.get("approvals", [])}
for e, c in want:
    if (e, c) not in cur:
        data.setdefault("approvals", []).append({"event": e, "command": c})
path.write_text(json.dumps(data, indent=2) + "\n")
print("allowlist:", len(data["approvals"]), "entries")
PY

# 5) git の pre-push と credential helper
#    リポジトリの外に実体を置く。ブランチを切り替えるとリポジトリ内のパスは
#    消えることがあり、その状態で push すると資格の取得ごと壊れるため。
BIN="$HERMES_HOME/bin"
GHK="$HERMES_HOME/githooks"
mkdir -p "$BIN" "$GHK"
cp "$HARNESS/tools/git-credential-app.sh" "$HARNESS/tools/gh-app-token.py" "$HARNESS/tools/gh" "$BIN/"
cp "$HARNESS/githooks/pre-push" "$GHK/"
chmod +x "$BIN"/* "$GHK"/*
git -C "$REPO" config core.hooksPath "$GHK"
git -C "$REPO" config --unset-all credential.helper 2>/dev/null || true
git -C "$REPO" config --add credential.helper "$BIN/git-credential-app.sh"
echo "core.hooksPath=$(git -C "$REPO" config core.hooksPath)"
echo "credential.helper=$(git -C "$REPO" config --get-all credential.helper | tr '\n' ' ')"

echo "== verify =="
HERMES_BIN="$(command -v hermes || echo /app/venv/bin/hermes)"
"$HERMES_BIN" hooks list 2>&1 | tail -12
