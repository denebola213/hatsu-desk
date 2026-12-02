#!/usr/bin/env python3
"""milestone_guard.py の回帰テスト。

フックは「止めたい操作だけを止める」必要がある。止めすぎるとゲートごと
無効化され、止め漏らすと規則が文書と同じになる。両方を固定する。

python3 harness/tests/test_milestone_guard.py
"""
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent   # リポジトリ直下
HOOK = ROOT / "harness" / "hooks" / "milestone_guard.py"


def make_repo() -> Path:
    """ゲートが必ず落ちる使い捨てリポジトリ（台帳が無い）。"""
    d = Path(tempfile.mkdtemp(prefix="guard-test-"))
    repo = d / "repo"
    repo.mkdir()
    subprocess.run(["git", "init", "-q", str(repo)], check=True)
    (repo / "harness").symlink_to(ROOT / "harness")
    return repo


def fire(repo: Path, command: str, tool: str = "terminal", env_extra=None):
    payload = {"tool_name": tool, "tool_input": {"command": command}, "cwd": str(repo)}
    env = dict(os.environ)
    env.pop("HARNESS_GATE", None)
    env.update(env_extra or {})
    p = subprocess.run([sys.executable, str(HOOK)], input=json.dumps(payload),
                       capture_output=True, text=True, timeout=120, env=env)
    try:
        return json.loads(p.stdout.strip() or "{}"), p
    except json.JSONDecodeError:
        return {"_unparsable": p.stdout[:200]}, p


CASES = [
    # (説明, コマンド, 期待, tool/env)
    ("push を止める", "git push origin main", "block", {}),
    ("push -u も止める", "git push -u origin feat/x", "block", {}),
    ("git -C 付きでも止める", "git -C . push", "block", {}),
    ("pr create を止める", "gh pr create --base main", "block", {}),
    ("pr merge を止める", "gh pr merge 80 --squash", "block", {}),
    # レビューは止めない。止めるとレビュー担当がゲート落ち中の枝で何もできなくなる。
    ("pr review は通す", "gh pr review 80 --approve", "allow", {}),
    ("pr view は通す", "gh pr view 80", "allow", {}),
    ("git log は通す", "git log --oneline -3", "allow", {}),
    ("git commit は通す", "git commit -m x", "allow", {}),
    ("文字列の中の push は拾わない", "python3 -c \"print('git push')\"", "allow", {}),
    ("terminal 以外は見ない", "git push", "allow", {"tool": "read_file"}),
    ("HARNESS_GATE=off で外れる", "git push origin main", "allow",
     {"env_extra": {"HARNESS_GATE": "off"}}),
]


def main() -> int:
    repo = make_repo()
    fails = 0
    for label, cmd, want, extra in CASES:
        out, p = fire(repo, cmd, extra.get("tool", "terminal"), extra.get("env_extra"))
        got = "block" if out.get("decision") == "block" else "allow"
        ok = got == want
        fails += 0 if ok else 1
        print(f"{'OK ' if ok else 'NG '} {label:26s} {got:5s} (want {want}) rc={p.returncode}")
        if not ok:
            print("      stdout:", p.stdout[:200])
            print("      stderr:", p.stderr.strip()[:200])
    print(f"\n{len(CASES) - fails}/{len(CASES)} passed")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
