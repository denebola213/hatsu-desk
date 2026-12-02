#!/usr/bin/env python3
"""gate.py の回帰テスト。

M4 で実際に起きた2つの失敗を、そのまま回帰として固定する。
- 指示が報告から落ちる（忘却）
- 停止項目を承認なしで完了にする（独断）
python3 harness/tests/test_gate.py
"""
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOOL = ROOT / "tools" / "gate.py"
FIX = Path(__file__).resolve().parent / "fixtures" / "gate"


def run(*args):
    p = subprocess.run([sys.executable, str(TOOL), *args],
                       capture_output=True, text=True, timeout=60)
    return p.returncode, p.stdout, p.stderr


BRIEF = str(FIX / "brief-good.md")

CASES = [
    # (説明, 引数, 期待 exit, stderr に必ず含む語)
    ("台帳 good", ["brief", BRIEF], 0, []),
    ("台帳 bad", ["brief", str(FIX / "brief-bad.md")], 1, ["重複", "理由"]),
    ("報告 good", ["report", BRIEF, str(FIX / "report-good.md")], 0, []),
    ("報告 忘却", ["report", BRIEF, str(FIX / "report-forgot.md")], 1, ["忘却", "A2"]),
    ("報告 独断", ["report", BRIEF, str(FIX / "report-decided.md")], 1, ["独断", "承認"]),
    # レビューで見つかった抜け道2つ。ここが素通りするとゲートの意味が無くなる。
    ("報告 対象外", ["report", BRIEF, str(FIX / "report-exempt.md")], 1, ["独断", "S1"]),
    ("報告 否定形", ["report", BRIEF, str(FIX / "report-negated.md")], 1, ["独断", "S1"]),
    # 止めるだけの門は壊れている。通る側も固定する。
    ("報告 承認済", ["report", BRIEF, str(FIX / "report-approved.md")], 0, []),
]


def main() -> int:
    fails = 0
    for label, args, want, words in CASES:
        code, out, err = run(*args)
        blob = out + err
        missing = [w for w in words if w not in blob]
        ok = code == want and not missing
        fails += 0 if ok else 1
        print(f"{'OK ' if ok else 'NG '} {label:10s} exit={code} (want {want})"
              + (f"  欠け: {missing}" if missing else ""))
        if not ok:
            for line in blob.strip().splitlines()[:6]:
                print("      " + line)
    print(f"\n{len(CASES) - fails}/{len(CASES)} passed")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
