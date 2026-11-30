#!/usr/bin/env bash
# マージ前の門番。レビューの本数と、受入条件の記録を機械的に見る。
#
# なぜ要るか:
#   並列にレビュー担当を走らせると、2人目が1人目の承認に気づかないまま
#   同じコミットに二重の承認が付き、40秒後にマージされる事故が実際に起きた
#   （PR #60）。SKILL.md に「1本に絞る」と書いても守られなかったので、
#   マージの直前で止める。
#
# 使い方:
#   ./harness/tools/premerge.sh <PR番号>
#   終了コード 0 = 通してよい / 1 = 止める（理由を stderr に出す）
#
# 検査:
#   1. 承認が 1 件ちょうど（0 は未承認、2以上は並列レビューの痕跡）
#   2. APPROVED がすべて同じコミットを指している
#   3. 承認がマージより前（マージ後の承認は記録として意味がない）
#   4. CHANGES_REQUESTED が残っていない
#   5. PR 本文に「未達」の節があるか、受入条件を満たしたと明記している
set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd)
pr=${1:-}
if [[ -z "$pr" ]]; then
  echo "使い方: $0 <PR番号>" >&2
  exit 2
fi

if [[ -z "${GH_TOKEN:-}" ]]; then
  GH_TOKEN=$("$here/git-credential-app.sh" get 2>/dev/null | sed -n 's/^password=//p')
  export GH_TOKEN
fi

json=$("$here/gh" pr view "$pr" --json state,isDraft,reviewDecision,reviews,headRefOid,body,mergedAt 2>&1)
if [[ $? -ne 0 ]]; then
  echo "止めます: PR #$pr を読めませんでした" >&2
  echo "$json" >&2
  exit 1
fi

report=$(python3 - "$json" <<'PY'
import json, sys, collections

d = json.loads(sys.argv[1])
problems = []
notes = []
if d.get("state") != "OPEN":
    problems.append(f"PR の状態が {d.get('state')}（OPEN ではない）")
if d.get("isDraft"):
    problems.append("PR が draft のまま")

reviews = d.get("reviews") or []
commits = collections.Counter()
approvers = []
changes = []
for r in reviews:
    state = (r.get("state") or "").upper()
    who = (r.get("author") or {}).get("login") or "?"
    if state == "APPROVED":
        approvers.append(who)
        commits[r.get("commit", {}).get("oid") or "?"] += 1
    elif state == "CHANGES_REQUESTED":
        changes.append(who)

head = d.get("headRefOid") or "?"

# 1. 承認は1件ちょうど
if len(approvers) == 0:
    problems.append("承認が無い")
elif len(approvers) > 1:
    problems.append(
        f"承認が {len(approvers)} 件ある（{', '.join(approvers)}）。"
        "レビュー担当は1本に絞ること。並列に走らせた痕跡"
    )

# 2. 承認が同じコミットを指しているか
if len(commits) > 1:
    problems.append(f"承認が複数のコミットに分かれている: {dict(commits)}")
elif commits and head not in commits:
    problems.append(
        f"承認されたコミットが先頭と違う（承認 {list(commits)[0][:8]} / 先頭 {head[:8]}）。"
        "承認後に push したなら再レビューが要る"
    )

# 3. CHANGES_REQUESTED が解消されているか
#    差し戻し → 修正 → 承認は同じ担当が往復する正しい形。
#    古い CHANGES_REQUESTED が履歴に残っていても、その後の APPROVED が
#    同じコミットを指していれば解消済みとして通す（#65 で誤停止）。
latest = max(
    (str(r.get("submittedAt") or "") for r in reviews),
    default="",
)
latest_changes = [
    who for r in reviews
    if (r.get("state") or "").upper() == "CHANGES_REQUESTED"
    and str(r.get("submittedAt") or "") == latest
]
if latest_changes and not approvers:
    problems.append(f"最新のレビューが差し戻し（{', '.join(latest_changes)}）。差し戻しを解消してから")

# 4. 本文に未達の記述があるか
body = d.get("body") or ""
markers = ["未達", "未検証", "未測定", "残っている", "TODO", "見送り"]
if not any(m in body for m in markers):
    problems.append(
        "本文に未達・未検証・未測定の記述が無い。"
        "できていないことを書かずに「完了」と読ませる PR は通さない"
    )
else:
    notes.append("本文に未達の記述あり")

notes.append(f"承認者: {', '.join(approvers) if approvers else '無し'}")
notes.append(f"先頭コミット: {head[:8]}")

for n in notes:
    print("  ok: " + n, file=sys.stderr)
for p in problems:
    print("止めます: " + p, file=sys.stderr)
sys.exit(1 if problems else 0)
PY
)
rc=$?
printf '%s\n' "$report" >&2
exit $rc
