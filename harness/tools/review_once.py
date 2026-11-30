#!/usr/bin/env python3
"""レビューを「1人・直列」に強制する。

前提（決定）:
    レビュー担当は1人だけ。並列にしない。1本の PR を、順番に1人が見る。

何を守るか:
    1. **直列**: 同じリポジトリで同時に走るレビューを1つに絞る（flock）。
       2つ目は待つか、明示的に諦める。互いの指摘が見えないまま
       同じコミットに承認が重なる事故（PR #60 で 19 秒差の承認2件）を、
       検出ではなく**発生させない**ことで防ぐ。
    2. **名義**: レビューを投稿できるのは `GH_APP_PROFILE=review` のときだけ。
       実装用の資格で承認まで通せてしまうと「別名義で押す」ができ、
       1人で実装とレビューを兼ねたのと同じになる。
    3. **担当の連続性**: 同じ PR のレビューは同じ担当が続ける。
       別の名義のレビューが既にあれば止める（担当のすり替えを防ぐ）。

何をしないか:
    レビューが2件あることを検出して咎めることはしない。1人が直列に
    往復するのは正しい形（差し戻し→修正→承認）で、レビューの記録は
    そのたびに増える。件数ではなく「同時性」と「名義」を見る。

使い方:
    harness/tools/review_once.py pr review <番号> --approve
    → 呼び出しが `gh` の引数を受けて、条件を満たせば `gh` を exec する。
"""
import fcntl
import json
import os
import subprocess
import sys

# 同時レビューのロック。リポジトリごとに1つ。
LOCK_DIR = os.environ.get("HATSU_REVIEW_LOCK_DIR", "/tmp")


def fail(message: str) -> None:
    print("止めます: " + message, file=sys.stderr)
    sys.exit(3)


def expected_reviewer() -> str:
    """このリポジトリのレビュー担当名義。

    GitHub App の installation token では `/user` が 403 を返すため、
    API でログイン名を取れない（#65 で同一担当の再レビューが止まった原因）。
    名義は資格の切り替え（GH_APP_PROFILE）で決めるので、そちらを見る。
    """
    # App が投稿したレビューの名義には "[bot]" が付く（実測）。
    # 設定値は素の名前で持ち、比較するときだけサフィックスを除く。
    return os.environ.get("HATSU_REVIEWER_LOGIN", "hatsu-desk-reviewer")


def review_login(login: str) -> str:
    """GitHub App のレビュー名義から bot サフィックスを除く。"""
    return login[:-5] if login.endswith("[bot]") else login


def existing_reviews(pr: str) -> list:
    out = subprocess.run(
        ["gh", "api", f"repos/{{owner}}/{{repo}}/pulls/{pr}/reviews", "--paginate"],
        capture_output=True, text=True, timeout=120,
    )
    if out.returncode != 0:
        return []
    try:
        data = json.loads(out.stdout or "[]")
    except json.JSONDecodeError:
        return []
    return data if isinstance(data, list) else []


def main() -> int:
    argv = sys.argv[1:]
    is_review = len(argv) >= 3 and argv[0] == "pr" and argv[1] == "review"
    writes = any(a.split("=")[0] in ("--approve", "--request-changes", "--comment")
                 for a in argv[3:] if a.startswith("--"))

    if not (is_review and writes):
        os.execvp("gh", ["gh"] + argv)
        return 0

    # 1. 名義: レビューは review 用の資格でしか投稿できない。
    if os.environ.get("GH_APP_PROFILE", "impl") != "review":
        fail(
            "レビューの投稿は GH_APP_PROFILE=review で行うこと。\n"
            "  実装用の資格で承認まで通すと、1人で実装とレビューを兼ねたのと同じになる。\n"
            "  これが「別名義で押す」を許す抜け道だった。"
        )

    pr = argv[2]

    # 2. 直列: 同時に2つ目のレビューが走らないようロックを取る。
    #    ロックが取れなければ、他のレビューが走っている＝待つか諦める。
    #    ロックは API を叩くより先に取る（API の失敗で直列性が抜けないように）。
    repo_dir = subprocess.run(
        ["git", "rev-parse", "--show-toplevel"],
        capture_output=True, text=True, timeout=30,
    ).stdout.strip() or "hatsu-desk"
    lock_name = os.path.basename(repo_dir).replace(" ", "_")
    lock_path = os.path.join(LOCK_DIR, f"hatsu-review-{lock_name}.lock")
    lock = open(lock_path, "w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        fail(
            "他のレビューが走っている（ロック中）。レビューは1人・直列。\n"
            "  同時に走らせると互いの指摘が見えないまま同じコミットに承認が重なる。\n"
            "  終わるのを待ってから1本ずつ流すこと。"
        )

    # 3. 担当の連続性: この PR を別の名義が見ていたら、担当をすり替えない。
    #    名義は GH_APP_PROFILE で決まる（App トークンでは /user が 403 なので
    #    API のログイン名は使えない）。差し戻し→修正→承認は同じ名義なので通る。
    me = expected_reviewer()
    others = {
        review_login((r.get("user") or {}).get("login") or "?")
        for r in existing_reviews(pr)
        if review_login((r.get("user") or {}).get("login") or "") != me
    }
    if others:
        fail(
            f"PR #{pr} は別の担当が既に見ている（{', '.join(sorted(others))}）。\n"
            "  同じ PR のレビューは同じ担当が続けること。担当を替えると\n"
            "  前の指摘が引き継がれないまま、同じコミットに別の判断が重なる。"
        )

    os.execvp("gh", ["gh"] + argv)
    return 0


if __name__ == "__main__":
    sys.exit(main())
