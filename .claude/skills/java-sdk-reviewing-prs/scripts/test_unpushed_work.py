"""Tests for unpushed_work.

Run: python3.14 -m unittest discover -s .claude/skills/java-sdk-reviewing-prs/scripts
"""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from pathlib import Path

import unpushed_work

SCRIPT = Path(__file__).resolve().parent / "unpushed_work.py"
ENV = {**os.environ, "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1",
       "GIT_AUTHOR_NAME": "a", "GIT_AUTHOR_EMAIL": "a@example.com",
       "GIT_COMMITTER_NAME": "a", "GIT_COMMITTER_EMAIL": "a@example.com"}


class UnpushedWorkTest(unittest.TestCase):
    """One repository whose PR head p has a parent, and a checkout in each state a checkout can be
    in against p: each row names the checkout, the branch the PR is read under, and whether the
    script lists it."""

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.root = Path(self.dir.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.git("init", "-q", "-b", "main")
        self.commit("a")
        self.commit("b")
        self.head = self.rev("HEAD")
        self.git("switch", "-q", "--detach")
        # On a branch: behind p with a commit of its own, ahead of p, at p, behind p.
        self.add("diverged", "-b", "d", "HEAD~1")
        self.commit("own", "diverged")
        self.add("ahead", "-b", "a", self.head)
        self.commit("more", "ahead")
        self.add("at", "-b", "t", self.head)
        self.add("behind", "-b", "bh", "HEAD~1")
        # Detached at p and behind it, and a line p is not on.
        self.add("detached-at", "--detach", self.head)
        self.add("detached-behind", "--detach", "HEAD~1")
        self.add("unrelated", "-b", "u", "HEAD~1")
        self.commit("other line", "unrelated")
        # A path holding a space, and a checkout whose directory is gone.
        self.add("with space", "-b", "s", self.head)
        self.commit("spaced", "with space")
        self.add("gone", "-b", "g", self.head)
        self.commit("lost", "gone")
        shutil.rmtree(self.root / "gone")

    def git(self, *args, where=None):
        out = subprocess.run(["git", *args], cwd=where or self.repo, env=ENV, check=True,
                             capture_output=True, text=True)
        return out.stdout.strip()

    def commit(self, subject, where=None):
        self.git("commit", "-q", "--allow-empty", "-m", subject,
                 where=self.root / where if where else None)

    def rev(self, ref):
        return self.git("rev-parse", ref)

    def add(self, name, *args):
        self.git("worktree", "add", "-q", str(self.root / name), *args)

    def listed(self, head, branch):
        cwd = os.getcwd()
        os.chdir(self.repo)
        try:
            with mock.patch.dict(os.environ, ENV):
                return [Path(p).name for p in unpushed_work.unpushed(head, branch)]
        finally:
            os.chdir(cwd)

    def test_each_checkout_state_against_the_head(self):
        rows = [
            # A checkout on the PR's branch holding a commit the head lacks is listed, ahead of
            # it or diverged from it; under another name, only one descending from the head is.
            ("diverged", "d", True),
            ("diverged", "feat", False),
            ("ahead", "a", True),
            ("ahead", "feat", True),
            ("with space", "feat", True),
            # A checkout holding nothing the head lacks is left out, on the branch or not.
            ("at", "t", False),
            ("behind", "bh", False),
            ("detached-at", "feat", False),
            ("detached-behind", "feat", False),
            ("repo", "feat", False),
            # Another line, and a checkout whose directory is gone.
            ("unrelated", "feat", False),
            ("gone", "g", False),
        ]
        for name, branch, want in rows:
            with self.subTest(checkout=name, branch=branch):
                self.assertEqual(name in self.listed(self.head, branch), want)

    def test_a_head_the_repository_lacks_leaves_the_branch_alone(self):
        absent = "0123456789abcdef0123456789abcdef01234567"
        self.assertEqual(self.listed(absent, "d"), ["diverged"])
        self.assertEqual(self.listed(absent, "feat"), [])

    def test_the_command_prints_each_path_whole_and_exits_zero(self):
        r = subprocess.run([sys.executable, str(SCRIPT), self.head, "feat"], cwd=self.repo,
                           env=ENV, capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(sorted(r.stdout.splitlines()),
                         sorted(str((self.root / n).resolve()) for n in ("ahead", "with space")))

    def test_a_missing_argument_or_repository_exits_two(self):
        for args, cwd in ((["x"], self.repo), (["", "feat"], self.repo),
                          ([self.head, "feat"], self.root)):
            with self.subTest(args=args, cwd=cwd):
                r = subprocess.run([sys.executable, str(SCRIPT), *args], cwd=cwd, env=ENV,
                                   capture_output=True, text=True)
                self.assertEqual(r.returncode, 2, r.stdout + r.stderr)


if __name__ == "__main__":
    unittest.main()
