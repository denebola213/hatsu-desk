#!/usr/bin/env python3
"""マイルストーンの門。報告を出す前に、忘却と独断を機械で検査する。

なぜ要るか:
    M4 では「Tesseract では実現できない」を独断で確定し、Issue の推奨まで
    書き換えた。原因は能力ではなく、探索軸を閉じたつもりになったこと。
    加えて、指示された裁定が途中で薄れる（忘却）と、止めるべき点を
    自分で決めて進む（独断）という2つの失敗が繰り返し出ている。
    どちらも文章の規律では止まらないので、報告の形を機械で縛る。

何を守るか:
    1. 忘却: 指示台帳（brief）の ID が1つでも報告に無ければ通さない。
    2. 独断: 停止（聞くこと）に分類した項目を、人間の承認なしに
       完了・決定にしたら通さない。
    3. 裁定変更: 変更点が「なし」以外なら、承認の記載を要求する。

使い方:
    gate.py brief  <brief.md>                     # 台帳の形を検査
    gate.py report <brief.md> <report.md>         # 網羅と独断を検査
    gate.py run [--repo R] [--milestone M4] [--json]
                                                  # マイルストーン一式
終了コード 0 = 通る / 1 = 止まる / 2 = 使い方

台帳の型:
    # 指示台帳: <名前>
    ## 裁定
    | ID | 指示 | 出所 |
    ## 停止
    | ID | 問い | なぜ止まるか |
    ## 確認
    | ID | 決めてよい範囲 |

報告の型:
    # 報告: <マイルストーン>
    ## 指示の消化
    | ID | 状態 | 根拠 |
    ## 裁定を変えた点
    なし
    ## 新しく自分で決めた点
    - ...
"""
from __future__ import annotations

import json
import re
import subprocess
import sys
from pathlib import Path

STATUS_OPEN = ("未決", "保留", "未着手", "todo")
APPROVED = re.compile(r"承認|approved|ユーザーok|user ok", re.I)
# 「承認は得ていない」「未承認」「承認待ち」を承認と読まない。
# 部分一致だけだと、否定形の根拠でも停止項目が通ってしまう（レビューで実測）。
NEGATED_APPROVAL = re.compile(
    r"未承認|承認なし|承認待ち|承認はない|承認(は|を)?(得|し)てい?な|not\s*approved|unapproved", re.I)
# #81-3: 文・節の区切りは句読点・括弧・改行。係り受け解析は行わない。
SEGMENT_RE = re.compile(r"[。．.！!？?、，,；;：:（）()\n]+")
SECTION_RE = re.compile(r"^##\s+(.+?)\s*$")
ROW_RE = re.compile(r"^\|(.+)\|\s*$")


def norm(s: str) -> str:
    return re.sub(r"[`*\s]", "", s)


def is_open(status: str) -> bool:
    """まだ決めていないと言い切れる状態か。

    「完了」だけでなく「対象外」も片付けたという主張なので、停止項目では
    どちらも承認を要求する。対象外を逃げ道にすると、全項目を対象外にすれば
    ゲートが無意味になる（レビューで実測）。
    """
    return any(k in status for k in STATUS_OPEN)


def approved(text: str) -> bool:
    """文・節単位で承認を判定する（#81-3）。

    1つの節に承認語と否定形が同居するときだけ否認する。別の節にある
    否定形は承認を打ち消さない。区切りは句読点・括弧・改行。
    係り受け解析や構文解析は行わない。
    """
    for seg in SEGMENT_RE.split(text):
        if APPROVED.search(seg) and not NEGATED_APPROVAL.search(seg):
            return True
    return False


def sections(text: str) -> dict[str, str]:
    """## 見出しで切る。見出し名は前方一致で引く。"""
    out, cur, buf = {}, None, []
    for line in text.splitlines():
        m = SECTION_RE.match(line)
        if m:
            if cur is not None:
                out[cur] = "\n".join(buf)
            cur, buf = m.group(1), []
        elif cur is not None:
            buf.append(line)
    if cur is not None:
        out[cur] = "\n".join(buf)
    return out


def get(sec: dict, key: str) -> str:
    for name, body in sec.items():
        if name.startswith(key):
            return body
    return ""


def table(body: str, min_cols: int) -> list[list[str]]:
    """| ... | 行を読む。区切り行とヘッダ行は落とす。"""
    rows = []
    for line in body.splitlines():
        m = ROW_RE.match(line.strip())
        if not m:
            continue
        cells = [c.strip() for c in m.group(1).split("|")]
        if len(cells) < min_cols:
            continue
        if set("".join(cells)) <= set("-: "):
            continue
        if cells[0].lower() in ("id", "項目"):
            continue
        rows.append(cells)
    return rows


def parse_brief(path: Path) -> tuple[dict, list[str]]:
    """台帳を読む。戻り値 (items, problems)。items[ID] = {kind, text, ...}"""
    problems = []
    if not path.exists():
        return {}, [f"指示台帳が無い: {path}"]
    sec = sections(path.read_text(encoding="utf-8"))
    items: dict[str, dict] = {}

    if not re.search(r"^#\s*指示台帳", path.read_text(encoding="utf-8"), re.M):
        problems.append("見出しが `# 指示台帳: <名前>` ではない")

    specs = (("裁定", 3, "decree"), ("停止", 3, "stop"), ("確認", 2, "confirm"))
    for key, cols, kind in specs:
        body = get(sec, key)
        if not body.strip():
            problems.append(f"節が無いか空: ## {key}")
            continue
        for cells in table(body, cols):
            ident = norm(cells[0])
            if not re.fullmatch(r"[ASC]\d+", ident):
                problems.append(f"{key}: ID が `A1`/`S1`/`C1` 形式でない: {cells[0]}")
                continue
            if ident in items:
                problems.append(f"ID が重複: {ident}")
                continue
            items[ident] = {"kind": kind, "text": cells[1]}
            if kind == "stop":
                reason = cells[2] if len(cells) > 2 else ""
                if len(norm(reason)) < 4:
                    problems.append(f"{ident}: 停止の理由（なぜ止まるか）が無い")
                items[ident]["reason"] = reason
    if not items:
        problems.append("項目が1つも無い")
    return items, problems


def parse_report(path: Path) -> tuple[dict[str, str], dict, list[str]]:
    """報告を読む。戻り値 (status_by_id, extra, problems)。"""
    problems = []
    if not path.exists():
        return {}, {}, [f"報告が無い: {path}"]
    text = path.read_text(encoding="utf-8")
    sec = sections(text)
    if not re.search(r"^#\s*報告", text, re.M):
        problems.append("見出しが `# 報告: <マイルストーン>` ではない")

    body = get(sec, "指示の消化")
    if not body.strip():
        problems.append("節が無いか空: ## 指示の消化")
    status: dict[str, str] = {}
    evidence: dict[str, str] = {}
    for cells in table(body, 3):
        ident = norm(cells[0])
        status[ident] = cells[1]
        evidence[ident] = cells[2] if len(cells) > 2 else ""

    extra = {
        "changed": get(sec, "裁定を変えた").strip(),
        "decided": get(sec, "新しく自分で決めた").strip(),
    }
    for key, label in (("changed", "裁定を変えた点"), ("decided", "新しく自分で決めた点")):
        if label not in " ".join(sec.keys()):
            problems.append(f"節が無い: ## {label}（無ければ「なし」と書く）")
    return status, {"extra": extra, "evidence": evidence}, problems


def check_report(items: dict, status: dict, ctx: dict, extra_problems: list) -> tuple[list[str], list[str]]:
    """網羅と独断を検査する。戻り値 (problems, warnings)。"""
    problems, warnings = list(extra_problems), []
    evidence = ctx.get("evidence", {})
    extra = ctx.get("extra", {})

    missing = [i for i in items if i not in status]
    if missing:
        problems.append(
            "報告に無い指示がある（忘却）: " + ", ".join(missing) +
            "\n    → 台帳の全 ID を `## 指示の消化` に書き、状態と根拠を付ける"
            "\n    → 対応していないなら状態を「未決」にして残す")

    unknown = [i for i in status if i not in items]
    if unknown:
        warnings.append("台帳に無い ID が報告にある: " + ", ".join(unknown))

    for ident, item in items.items():
        st = status.get(ident, "")
        ev = evidence.get(ident, "")
        if item["kind"] == "stop":
            if not is_open(st) and not approved(st + " " + ev):
                problems.append(
                    f"{ident} は停止項目なのに、承認の記載なしで「{st}」になっている（独断）"
                    f"\n    → 問い: {item.get('reason', '')[:60]}"
                    "\n    → 人間の承認を得たなら根拠に「ユーザー承認」と書く。"
                    "無いなら状態を「未決」に戻して質問として残す")

    changed = extra.get("changed", "")
    if changed and not re.fullmatch(r"(なし|無し|none|-|—)", changed.strip()):
        if not approved(changed):
            problems.append(
                "裁定を変えた点が「なし」以外なのに、承認の記載が無い"
                "\n    → 変更案として併記し、確定は人間に返す")

    decided = extra.get("decided", "")
    if decided and not re.fullmatch(r"(なし|無し|none|-|—)", decided.strip()):
        if len(norm(decided)) < 6:
            warnings.append("「新しく自分で決めた点」が短すぎる（何をどう決めたか書く）")

    return problems, warnings


def row(name: str, ok: bool, note: str = "") -> dict:
    return {"check": name, "ok": ok, "note": note}


# ------------------------------------------------------------------ run
def resolve_milestone(repo: Path) -> str:
    """枝名で決める。`feat/m4-ocr` なら M4。番号が無ければ default。

    グローバルな「現在のマイルストーン」ファイルは持たない。並行する枝があると
    古い pin が別作業の push を止めてしまい、誤検知でゲートが無効化される。
    """
    try:
        branch = subprocess.run(["git", "-C", str(repo), "rev-parse", "--abbrev-ref", "HEAD"],
                                capture_output=True, text=True, timeout=10).stdout.strip()
    except Exception:
        branch = ""
    m = re.search(r"(?:^|[/_-])m(\d+)(?:[/_.-]|$)", branch.lower())
    return f"M{m.group(1)}" if m else "default"


def run_milestone(repo: Path, milestone: str) -> tuple[list[dict], list[str]]:
    conf_path = repo / "harness" / "milestones.json"
    if not conf_path.exists():
        return [row("config", False, f"harness/milestones.json が無い")], []
    conf = json.loads(conf_path.read_text(encoding="utf-8"))
    spec = conf.get(milestone) or conf.get("default") or {}
    rows: list[dict] = []
    stops: list[str] = []

    brief_path = repo / spec.get("brief", "docs/handoff/brief.md")
    report_cfg = spec.get("report")

    items, problems = parse_brief(brief_path)
    rows.append(row("brief", not problems, "; ".join(problems[:2])))
    if problems:
        return rows, stops

    stops = [f"{i}: {v['text'][:50]}" for i, v in items.items() if v["kind"] == "stop"]

    if not report_cfg:
        rows.append(row("report", True, "未指定（台帳のみ検査）"))
        status, ctx, rprobs = {}, {}, []
    else:
        status, ctx, rprobs = parse_report(repo / report_cfg)
    problems, warnings = check_report(items, status, ctx, rprobs)
    if report_cfg:
        rows.append(row("report", not problems, "; ".join(problems[:2])))

    claim = spec.get("claim")
    if claim:
        p = repo / claim
        if not p.exists():
            rows.append(row("claim", False, f"無い: {claim}"))
        else:
            cp = subprocess.run([sys.executable, str(repo / "harness" / "tools" / "check_claim.py"), str(p)],
                                capture_output=True, text=True, timeout=60)
            rows.append(row("claim", cp.returncode == 0, (cp.stderr or cp.stdout).strip()[:120]))

    for pattern in spec.get("artifacts", []) or []:
        hits = sorted(repo.glob(pattern))
        rows.append(row(f"artifact:{pattern}", bool(hits), f"{len(hits)} 件"))

    for cmd in spec.get("tests", []) or []:
        cp = subprocess.run(cmd, cwd=str(repo), capture_output=True, text=True, timeout=900)
        tail = (cp.stdout or cp.stderr).strip().splitlines()
        rows.append(row("test:" + " ".join(cmd[-2:]), cp.returncode == 0,
                        tail[-1][:100] if tail else ""))

    return rows, stops


def main() -> int:
    args = sys.argv[1:]
    if not args:
        print(__doc__.split("使い方:")[1].split("台帳の型")[0].strip(), file=sys.stderr)
        return 2

    if args[0] == "brief":
        items, problems = parse_brief(Path(args[1]))
        if problems:
            print("台帳が通らない:", file=sys.stderr)
            for p in problems:
                print("  - " + p, file=sys.stderr)
            return 1
        print(f"ok: {len(items)} 項目（裁定 {sum(1 for v in items.values() if v['kind']=='decree')}"
              f" / 停止 {sum(1 for v in items.values() if v['kind']=='stop')}"
              f" / 確認 {sum(1 for v in items.values() if v['kind']=='confirm')}）")
        return 0

    if args[0] == "report":
        if len(args) < 3:
            print("使い方: gate.py report <brief.md> <report.md>", file=sys.stderr)
            return 2
        items, ip = parse_brief(Path(args[1]))
        status, ctx, rp = parse_report(Path(args[2]))
        problems, warnings = check_report(items, status, ctx, ip + rp)
        for w in warnings:
            print("注意: " + w)
        if problems:
            print("報告を通せません:", file=sys.stderr)
            for p in problems:
                for ln in p.splitlines():
                    print("  - " + ln if ln is p.splitlines()[0] else "    " + ln, file=sys.stderr)
            return 1
        print(f"ok: 台帳 {len(items)} 項目すべて報告にある")
        return 0

    if args[0] == "run":
        repo, milestone, as_json = Path("."), None, "--json" in args
        for i, a in enumerate(args):
            if a == "--repo" and i + 1 < len(args):
                repo = Path(args[i + 1])
            if a == "--milestone" and i + 1 < len(args):
                milestone = args[i + 1]
        repo = repo.resolve()
        milestone = milestone or resolve_milestone(repo)
        rows, stops = run_milestone(repo, milestone)
        ok = all(r["ok"] for r in rows)
        if as_json:
            print(json.dumps({"milestone": milestone, "ok": ok, "checks": rows, "stops": stops},
                             ensure_ascii=False))
            return 0 if ok else 1
        print(f"マイルストーン {milestone}")
        for r in rows:
            print(f"  {'OK ' if r['ok'] else 'NG '} {r['check']:34s} {r['note']}")
        if not ok and stops:
            print("\n未決のまま残っている問い（勝手に決めない）:")
            for s in stops:
                print("  - " + s)
        return 0 if ok else 1

    print(f"知らない副命令: {args[0]}", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
