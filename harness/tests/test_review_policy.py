#!/usr/bin/env python3
"""レビューの「1人・直列・名義」と、指示の型の検査を固定する。

実際に起きた事故（PR #60 の19秒差承認2件、#42 の同コミット二重差し戻し、
実装担当がリーダーの裁定を独断で曲げた件）を、文書ではなく実行で防ぐ。
"""
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.join(os.path.dirname(HERE), "tools")


def run(script, args, env=None):
    e = dict(os.environ)
    e.update(env or {})
    return subprocess.run(
        [sys.executable, os.path.join(TOOLS, script)] + args,
        capture_output=True, text=True, env=e, timeout=120,
    )


class ReviewOnceTest(unittest.TestCase):
    def test_review_from_impl_credential_is_refused(self):
        r = run("review_once.py", ["pr", "review", "1", "--approve"],
                {"GH_APP_PROFILE": "impl", "GH_TOKEN": "x"})
        self.assertEqual(3, r.returncode, r.stderr)
        self.assertIn("GH_APP_PROFILE=review", r.stderr)

    def test_second_review_while_running_is_refused(self):
        import fcntl
        # ロック名はリポジトリのディレクトリ名から作られる（review_once.py と同じ規則）
        top = subprocess.run(["git", "rev-parse", "--show-toplevel"],
                             capture_output=True, text=True).stdout.strip()
        name = os.path.basename(top).replace(" ", "_")
        # review_once.py は LOCK_DIR（既定 /tmp）を使う。TMPDIR に引きずられない。
        lock_dir = os.environ.get("HATSU_REVIEW_LOCK_DIR", "/tmp")
        lock = os.path.join(lock_dir, f"hatsu-review-{name}.lock")
        with open(lock, "w") as f:
            fcntl.flock(f, fcntl.LOCK_EX)
            r = run("review_once.py", ["pr", "review", "1", "--approve"],
                    {"GH_APP_PROFILE": "review", "GH_TOKEN": "x"})
        self.assertEqual(3, r.returncode, r.stderr)
        self.assertIn("直列", r.stderr)

    def test_non_review_commands_pass_through(self):
        # レビュー以外は素通し（gh が無いので exec に失敗するが、門は通す）
        r = run("review_once.py", ["pr", "view", "1"], {"GH_TOKEN": "x"})
        self.assertNotEqual(3, r.returncode)

    def test_reviewer_name_comes_from_profile_not_api(self):
        # App トークンでは /user が 403 なので、名義は profile から決める。
        # これを外すと、同一担当の差し戻し→修正→承認が「別担当」で止まる（#65）。
        with open(os.path.join(TOOLS, "review_once.py"), encoding="utf-8") as f:
            src = f.read()
        self.assertIn("def expected_reviewer()", src)
        self.assertIn('HATSU_REVIEWER_LOGIN", "hatsu-desk-reviewer"', src)
        self.assertNotIn("api user", src)

    def test_same_reviewer_round_trip_is_not_blocked(self):
        # 差し戻し→修正→承認は同じ名義。other が空なら門を通す。
        # gh の exec は失敗するが、終了コード 3（門の拒否）にはならない。
        from unittest import mock
        import importlib.util
        path = os.path.join(TOOLS, "review_once.py")
        spec = importlib.util.spec_from_file_location("review_once", path)
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        with mock.patch.object(mod, "existing_reviews", return_value=[
            {"user": {"login": "hatsu-desk-reviewer[bot]"}, "state": "CHANGES_REQUESTED"},
        ]), mock.patch.object(mod.os, "execvp", side_effect=SystemExit(0)):
            with mock.patch.dict(os.environ, {"HATSU_REVIEW_LOCK_DIR": tempfile.mkdtemp()}):
                try:
                    mod.main()
                except SystemExit as e:
                    self.assertEqual(0, e.code)

    def test_bot_suffix_is_normalised(self):
        # GitHub App のレビュー名義には "[bot]" が付く（#65 の実測）。
        import importlib.util
        path = os.path.join(TOOLS, "review_once.py")
        spec = importlib.util.spec_from_file_location("review_once_bot", path)
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        self.assertEqual("hatsu-desk-reviewer", mod.review_login("hatsu-desk-reviewer[bot]"))
        self.assertEqual("hatsu-desk-reviewer", mod.review_login("hatsu-desk-reviewer"))


class CheckBriefTest(unittest.TestCase):
    def write(self, text):
        fd, path = tempfile.mkstemp(suffix=".txt")
        with os.fdopen(fd, "w") as f:
            f.write(text)
        return path

    def test_review_brief_missing_the_single_reviewer_line_is_refused(self):
        path = self.write(
            "PR #1 をレビュー。/workspace/apps/hatsu-desk。触ってはいけない: なし。"
            "返すもの: 判定。質問はできない。受入条件を1つずつ。自分で回して確かめる。"
            "マージしない。"
        )
        r = run("check_brief.py", ["review", path])
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("レビュー担当は1人", r.stderr)

    def test_complete_review_brief_passes(self):
        path = self.write(
            "PR #1 をレビュー。/workspace/apps/hatsu-desk。**レビュー担当はあなた1人**。"
            "触ってはいけない: INTERNET。返すもの: 判定と未検証。質問はできないので止まって報告。"
            "受入条件を1つずつ判定。自分で検証を回して確かめる。マージはしない。"
        )
        r = run("check_brief.py", ["review", path])
        self.assertEqual(0, r.returncode, r.stderr)

    def test_implement_brief_without_acceptance_criteria_is_refused(self):
        path = self.write(
            "Issue #1 を実装。/workspace/apps/hatsu-desk。触ってはいけない: なし。"
            "返すもの: PR。質問はできない。"
        )
        r = run("check_brief.py", ["implement", path])
        self.assertEqual(1, r.returncode)
        self.assertIn("受入条件", r.stderr)


if __name__ == "__main__":
    unittest.main(verbosity=2)
