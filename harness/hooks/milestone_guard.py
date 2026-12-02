#!/usr/bin/env python3
"""pre_tool_call: push / PR 作成・マージの直前にマイルストーンゲートを通す。

なぜ要るか:
    規律を SKILL.md に書いても守られなかった（M4）。文書は読まれるが、
    作業の途中で薄れる。止めたい瞬間は決まっている（履歴に残る操作）ので、
    そこだけ機械で塞ぐ。

何をするか:
    1. `gate.py run` を回し、通らなければブロックする。
    2. ブロックするとき、未決の「停止（聞くこと）」を一緒に返す。
       これが忘却対策の本体で、指示台帳を毎回その場で読み直させる。

逃げ道:
    HARNESS_GATE=off のときは何もしない（ゲート自体の開発用）。
    `--no-verify` では外れない（これは git のフックではなく Hermes のフック）。
"""
import json
import os
import re
import subprocess
import sys
from pathlib import Path

TRIGGER = re.compile(
    r"(?:^|[;&|]\s*)(?:git\s+(?:-\S+\s+\S+\s+)*push"
    r"|gh\s+pr\s+(?:create|merge))", re.M)

TIMEOUT = 120


def repo_root(text: str, cwd: str) -> Path | None:
    """cwd（またはコマンド中の -C パス）から git の root を引く。"""
    base = cwd or os.getcwd()
    m = re.search(r"git\s+-C\s+(\S+)", text)
    if m:
        p = os.path.expanduser(m.group(1).strip("'\""))
        base = p if os.path.isabs(p) else os.path.join(base, p)
    try:
        out = subprocess.run(["git", "-C", base, "rev-parse", "--show-toplevel"],
                             capture_output=True, text=True, timeout=10)
        if out.returncode == 0 and out.stdout.strip():
            return Path(out.stdout.strip())
    except Exception:
        pass
    return None


def block(reason: str) -> None:
    print(json.dumps({"decision": "block", "reason": reason}, ensure_ascii=False))


def main() -> None:
    if os.environ.get("HARNESS_GATE", "").lower() in ("off", "0", "false"):
        print("{}")
        return
    try:
        payload = json.load(sys.stdin)
    except Exception:
        print("{}")
        return

    tool = payload.get("tool_name") or ""
    inp = payload.get("tool_input") or {}
    text = inp.get("command") or ""
    if tool != "terminal" or not TRIGGER.search(text):
        print("{}")
        return

    root = repo_root(text, payload.get("cwd") or "")
    if root is None:
        print("{}")
        return
    gate = root / "harness" / "tools" / "gate.py"
    if not gate.exists():
        print("{}")
        return

    try:
        p = subprocess.run([sys.executable, str(gate), "run", "--repo", str(root), "--json"],
                           capture_output=True, text=True, timeout=TIMEOUT)
    except subprocess.TimeoutExpired:
        block("マイルストーンゲートが時間内に終わらない（120秒）。"
              "`python3 harness/tools/gate.py run` を手で走らせ、結果を確かめてから再実行する。")
        return

    try:
        res = json.loads(p.stdout.strip().splitlines()[-1])
    except Exception:
        block("マイルストーンゲートの出力を読めなかった。"
              f"手で `python3 harness/tools/gate.py run --repo {root}` を走らせて確認する。\n"
              f"stderr: {(p.stderr or '')[:200]}")
        return

    if res.get("ok"):
        print("{}")
        return

    lines = [f"マイルストーン {res.get('milestone')} のゲートが通っていません。コミット/PR は止めます。"]
    for c in res.get("checks", []):
        if not c["ok"]:
            lines.append(f"  NG {c['check']}: {c['note']}")
    stops = res.get("stops") or []
    if stops:
        lines.append("")
        lines.append("未決のまま残っている問い（勝手に決めず、質問として出す）:")
        for s in stops:
            lines.append("  - " + s)
    lines.append("")
    lines.append("直し方: 報告 `docs/handoff/report-<M>.md` の `## 指示の消化` に"
                 "台帳の全 ID を書き、状態と根拠を付ける。停止項目は承認が無い限り「未決」に戻す。")
    lines.append("確認: python3 harness/tools/gate.py run")
    block("\n".join(lines))


if __name__ == "__main__":
    main()
