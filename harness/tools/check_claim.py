#!/usr/bin/env python3
"""「実現できない」という結論を、渡す前に機械で検査する。

なぜ要るか:
    M4（サポート詳細の Lv 読み取り）で、192通りの探索を回して
    「Tesseract では実現できない」と結論し、専用の数字分類器を作る案まで
    書いた。実際の障害は**前処理**（明るいイラストから白文字を分離できて
    いない）で、言語データを変えても直らなかった。前処理という軸は
    探索表にあったが、値が「思いついた3つ」で閉じていなかった。
    閉じていない軸での失敗は「未探索」であって「不可能」ではない。

何を守るか:
    1. 能力の主張（できない・無理・対象外）には、探索した軸と
       **軸が閉じているか**を書かせる。閉じていない軸が1つでもあれば、
       判定を「保留」に落とさない限り通さない。
    2. 否定する最小の実験を1つ書かせる。書けなければ、その主張は
       まだ検証可能な形になっていない。

使い方:
    python3 harness/tools/check_claim.py <claim.md>
    終了コード 0 = 主張してよい / 1 = 主張できない（理由を stderr に出す）

claim.md の型:
    # 主張: <一文>
    ## 型
    能力 | 仕様 | 実装 | 環境
    ## 探索した軸
    | 軸 | 値の集合 | 閉じている | 試行数 |
    ## 未探索の軸
    - ...
    ## 反証実験
    <この主張を否定する最小の実験>
    ## 判定
    不可能 | 対象外 | 保留 | 可能
"""
import re
import sys
from pathlib import Path

NEGATIVE = re.compile(r"不可能|対象外|実装しない|無理|不可|できない")
SECTIONS = ("型", "探索した軸", "未探索の軸", "反証実験", "判定")


def split_sections(text: str) -> dict:
    """見出し（##）で切る。見出し名は前方一致で拾う。"""
    out, cur, buf = {}, None, []
    for line in text.splitlines():
        m = re.match(r"^##\s+(.+?)\s*$", line)
        if m:
            if cur is not None:
                out[cur] = "\n".join(buf)
            cur, buf = m.group(1), []
        elif cur is not None:
            buf.append(line)
    if cur is not None:
        out[cur] = "\n".join(buf)
    return out


def find(sections: dict, key: str) -> str:
    for name, body in sections.items():
        if name.startswith(key):
            return body
    return ""


def parse_axes(body: str) -> list:
    """| 軸 | 値の集合 | 閉じている | 試行数 | を読む。"""
    rows = []
    for line in body.splitlines():
        if not line.strip().startswith("|"):
            continue
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if len(cells) < 4 or set(cells[0]) <= set("-: "):
            continue
        if cells[0] in ("軸", "axis"):
            continue
        # 値の列には `a|b` のような縦棒が入る（コード片・正規表現）。
        # 先頭を軸、末尾2つを 閉じている／試行数 として読み、間を値にする。
        rows.append({
            "axis": cells[0],
            "values": "|".join(cells[1:-2]),
            "closed": bool(re.match(r"^(はい|yes|true|閉)", cells[-2], re.I)),
            "trials": cells[-1],
        })
    return rows


def main() -> int:
    if len(sys.argv) < 2:
        print("使い方: check_claim.py <claim.md>", file=sys.stderr)
        return 2
    path = Path(sys.argv[1])
    if not path.exists():
        print(f"無い: {path}", file=sys.stderr)
        return 2
    text = path.read_text(encoding="utf-8")
    sec = split_sections(text)

    claim = re.search(r"^#\s*主張[:：]\s*(.+)$", text, re.M)
    if not claim:
        print("主張が無い: `# 主張: <一文>` で書く", file=sys.stderr)
        return 1

    verdict = find(sec, "判定").strip()
    if not verdict:
        print("判定が無い: 不可能 / 対象外 / 保留 / 可能 のどれかを書く", file=sys.stderr)
        return 1
    negative = bool(NEGATIVE.search(verdict))

    axes = parse_axes(find(sec, "探索した軸"))
    if not axes:
        print("探索した軸が無い: 何をどこまで試したかを表で書く", file=sys.stderr)
        return 1

    unexplored = [ln.strip(" -・\t") for ln in find(sec, "未探索の軸").splitlines()
                  if ln.strip(" -・\t") and not ln.strip().startswith("#")]
    if unexplored and unexplored != ["なし"]:
        unexplored = [u for u in unexplored if u != "なし"]
    else:
        unexplored = []

    rationale = find(sec, "反証実験").strip()
    problems = []

    open_axes = [a["axis"] for a in axes if not a["closed"]]
    thin = [a["axis"] for a in axes if a["trials"].strip() in ("1", "1回", "1通り")]
    n_trials = 0
    for a in axes:
        m = re.search(r"\d+", a["trials"])
        if m:
            n_trials = max(n_trials, int(m.group()))

    if negative and open_axes:
        problems.append(
            "閉じていない軸がある: " + ", ".join(open_axes) +
            "\n    → その軸での失敗は『未探索』であって『不可能』ではない。"
            "\n    → 判定を『保留』にし、未探索の軸に『次に何を試すか』を書くか、"
            "軸の値集合を閉じてから主張する")
    if negative and unexplored:
        problems.append("未探索の軸が残っている: " + "; ".join(unexplored[:4]) +
                        f"（{len(unexplored)}件）")
    if not rationale:
        problems.append("反証実験が無い: この主張を否定する最小の実験を1つ書く")
    elif len(rationale) < 15:
        problems.append("反証実験が短すぎる（何をどう測れば否定できるかを書く）")
    if negative and n_trials and n_trials < 3:
        problems.append(f"試行が浅い（最大 {n_trials} 通り）。1条件1回では軸を閉じたことにならない")

    if problems:
        print(f"主張できません: {claim.group(1)[:60]}", file=sys.stderr)
        for p in problems:
            print("  - " + p, file=sys.stderr)
        return 1

    warn = ""
    if thin:
        warn = f"（注意: {', '.join(thin)} は1試行のみ）"
    print(f"ok: {verdict.strip()[:20]} / 軸 {len(axes)}本 / 最大試行 {n_trials} 通り{warn}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
