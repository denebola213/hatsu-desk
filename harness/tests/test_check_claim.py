#!/usr/bin/env python3
"""check_claim.py の回帰テスト。

M4 で実際に出した「Tesseract では実現できない」を、そのまま回帰として固定する。
この主張は通ってはいけない。
python3 harness/tests/test_check_claim.py
"""
import subprocess
import sys
from pathlib import Path

TOOL = Path(__file__).resolve().parent.parent / "tools" / "check_claim.py"
FIX = Path(__file__).resolve().parent / "fixtures" / "claims"


def run(name):
    p = subprocess.run([sys.executable, str(TOOL), str(FIX / name)],
                       capture_output=True, text=True, timeout=30)
    return p.returncode, p.stdout, p.stderr


CASES = [
    # (ファイル, 期待する exit, stderr に必ず含む語)
    ("m4-before.md", 1, ["閉じていない軸", "前処理"]),
    ("m4-after.md", 0, []),
    ("closed.md", 0, []),
    ("no-rationale.md", 1, ["反証実験"]),
]


def main() -> int:
    fails = 0
    for name, want_code, want_words in CASES:
        code, out, err = run(name)
        ok = code == want_code
        missing = [w for w in want_words if w not in err]
        if missing:
            ok = False
        mark = "OK " if ok else "NG "
        if not ok:
            fails += 1
        print(f"{mark} {name:16s} exit={code} (want {want_code})"
              + (f"  欠け: {missing}" if missing else ""))
        if not ok or code != 0:
            body = (err or out).strip().splitlines()
            for line in body[:5]:
                print("      " + line)
    print(f"\n{len(CASES) - fails}/{len(CASES)} passed")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
