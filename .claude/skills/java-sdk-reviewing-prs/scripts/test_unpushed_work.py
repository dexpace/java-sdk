"""Tests for unpushed_work.

Run: python3.14 -m unittest discover -s .claude/skills/java-sdk-reviewing-prs/scripts
"""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import unpushed_work

SCRIPT = Path(__file__).resolve().parent / "unpushed_work.py"
ENV = {**os.environ, "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1",
       "GIT_AUTHOR_NAME": "a", "GIT_AUTHOR_EMAIL": "a@example.com",
       "GIT_COMMITTER_NAME": "a", "GIT_COMMITTER_EMAIL": "a@example.com"}
ABSENT = "0123456789abcdef0123456789abcdef01234567"


class Repo:
    """A scratch repository under root, run with a fixed identity and no user configuration."""

    def __init__(self, root: Path, name: str = "repo", *init: str):
        self.root = root
        self.path = root / name
        self.path.mkdir()
        self.git("init", "-q", "-b", "main", *init)

    def git(self, *args, where=None):
        return subprocess.run(["git", *args], cwd=where or self.path, env=ENV, check=True,
                              capture_output=True, text=True).stdout.strip()

    def commit(self, subject, where=None):
        self.git("commit", "-q", "--allow-empty", "-m", subject,
                 where=self.root / where if where else None)

    def add(self, name, *args):
        self.git("worktree", "add", "-q", str(self.root / name), *args)

    def listed(self, head, branch, where=None):
        cwd = os.getcwd()
        os.chdir(where or self.path)
        try:
            with mock.patch.dict(os.environ, ENV):
                found = [os.fsdecode(f) for f in unpushed_work.unpushed(head, branch)]
        finally:
            os.chdir(cwd)
        return [f if f.startswith("refs/") else Path(f).name for f in found]

    def run(self, *args, cwd=None, env=None):
        return subprocess.run([sys.executable, str(SCRIPT), *args], cwd=cwd or self.path,
                              env=env or ENV, capture_output=True)


class UnpushedWorkTest(unittest.TestCase):
    """A repository whose PR head has a parent, and a checkout or branch in each state one can be
    in against the head: each row names it, the branch the PR is read under, and whether it is
    listed."""

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.root = Path(self.dir.name)
        r = self.repo = Repo(self.root)
        r.commit("a")
        r.commit("b")
        self.head = r.git("rev-parse", "HEAD")
        r.git("switch", "-q", "--detach")
        # On a branch: behind the head with a commit of its own, ahead of it, at it, behind it,
        # and diverged on a branch whose name ends as another's does.
        r.add("diverged", "-b", "d", "HEAD~1")
        r.commit("own", "diverged")
        r.add("ahead", "-b", "a", self.head)
        r.commit("more", "ahead")
        r.add("at", "-b", "t", self.head)
        r.add("behind", "-b", "bh", "HEAD~1")
        r.add("xd", "-b", "x/d", "HEAD~1")
        r.commit("own too", "xd")
        # Detached at the head and behind it, and a line the head is not on.
        r.add("detached-at", "--detach", self.head)
        r.add("detached-behind", "--detach", "HEAD~1")
        r.add("unrelated", "-b", "u", "HEAD~1")
        r.commit("other line", "unrelated")
        # A path holding a space, and a checkout whose directory is gone.
        r.add("with space", "-b", "s", self.head)
        r.commit("spaced", "with space")
        r.add("gone", "-b", "g", self.head)
        r.commit("lost", "gone")
        shutil.rmtree(self.root / "gone")
        # Branches no checkout has open: one past the head, one diverged from it.
        for name, start in (("nb", self.head), ("nd", "HEAD~1")):
            r.add("scratch", "-b", name, start)
            r.commit("unopened", "scratch")
            r.git("worktree", "remove", str(self.root / "scratch"))

    def test_each_state_against_the_head(self):
        rows = [
            # On the PR's branch, a checkout or branch holding a commit the head lacks is listed,
            # ahead of the head or diverged from it; under another name, only one descending is.
            ("diverged", "d", True),
            ("diverged", "feat", False),
            ("xd", "d", False),
            ("ahead", "a", True),
            ("ahead", "feat", True),
            ("with space", "feat", True),
            ("refs/heads/nb", "feat", True),
            ("refs/heads/nd", "nd", True),
            ("refs/heads/nd", "feat", False),
            # Holding nothing the head lacks, on the branch or not, is left out.
            ("at", "t", False),
            ("behind", "bh", False),
            ("detached-at", "feat", False),
            ("detached-behind", "feat", False),
            ("repo", "feat", False),
            ("refs/heads/main", "main", False),
            # Another line, and a checkout whose directory is gone, its branch read as a branch.
            ("unrelated", "feat", False),
            ("gone", "g", False),
            ("refs/heads/g", "feat", True),
        ]
        for name, branch, want in rows:
            with self.subTest(where=name, branch=branch):
                self.assertEqual(name in self.repo.listed(self.head, branch), want)

    def test_a_head_the_repository_lacks_lists_the_branch_unchecked(self):
        self.assertEqual(self.repo.listed(ABSENT, "d"), ["diverged"])
        self.assertEqual(self.repo.listed(ABSENT, "t"), ["at"])
        self.assertEqual(self.repo.listed(ABSENT, "feat"), [])
        r = self.repo.run(ABSENT, "t")
        self.assertEqual((r.returncode, r.stdout), (0, str((self.root / "at").resolve()).encode() + b"\n"))
        self.assertIn(b"is not in this repository", r.stderr)

    def test_the_command_prints_each_path_whole_and_exits_zero(self):
        r = self.repo.run(self.head, "feat")
        self.assertEqual((r.returncode, r.stderr), (0, b""))
        want = [str((self.root / n).resolve()) for n in ("ahead", "with space")]
        want += ["refs/heads/g", "refs/heads/nb"]
        self.assertEqual(sorted(r.stdout.decode().splitlines()), sorted(want))

    @unittest.skipUnless(sys.platform == "linux", "a file name need not be UTF-8 on Linux alone")
    def test_a_path_that_is_no_utf_8_is_printed_as_stored(self):
        odd = os.fsdecode(b"odd\xff")
        self.repo.add(odd, "-b", "o", self.head)
        self.repo.commit("odd", odd)
        r = self.repo.run(self.head, "o")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn(os.fsencode(self.root.resolve() / odd) + b"\n", r.stdout)

    @unittest.skipUnless(sys.platform == "linux", "a ref name need not be UTF-8 on Linux alone")
    def test_a_branch_name_that_is_no_utf_8_is_read_as_stored(self):
        ahead = self.repo.git("rev-parse", "a")
        self.repo.git("branch", os.fsdecode(b"ahead\xff"), ahead)
        self.repo.git("branch", os.fsdecode(b"old\xfe"), "HEAD~1")
        found = self.repo.listed(self.head, "feat")
        self.assertIn(os.fsdecode(b"refs/heads/ahead\xff"), found)
        self.assertNotIn(os.fsdecode(b"refs/heads/old\xfe"), found)
        r = self.repo.run(self.head, "feat")
        self.assertEqual((r.returncode, r.stderr), (0, b""))
        self.assertIn(b"refs/heads/ahead\xff\n", r.stdout)
        # Read under a BRANCH that is no UTF-8, unopened and then opened in a checkout.
        odd = os.fsdecode(b"d\xff")
        self.repo.git("branch", odd, self.repo.git("rev-parse", "d"))
        self.assertIn(os.fsdecode(b"refs/heads/d\xff"), self.repo.listed(self.head, odd))
        self.repo.add("odd-branch", odd)
        found = self.repo.listed(self.head, odd)
        self.assertIn("odd-branch", found)
        self.assertNotIn(os.fsdecode(b"refs/heads/d\xff"), found)

    def test_a_checkout_on_a_branch_with_no_commit_holds_none(self):
        empty = Repo(self.root, "empty")
        empty.git("fetch", "-q", str(self.repo.path), self.head)
        self.assertEqual(empty.listed(self.head, "main"), [])

    def test_a_bare_repository_lists_its_linked_checkouts(self):
        bare = Repo(self.root, "bare.git", "--bare")
        bare.git("fetch", "-q", str(self.repo.path), f"{self.head}:refs/heads/main")
        bare.add("linked", "-b", "l", self.head)
        bare.commit("linked work", "linked")
        sub = self.root / "linked" / "sub"
        sub.mkdir()
        self.assertEqual(bare.listed(self.head, "feat", where=sub), ["linked"])
        self.assertEqual(bare.listed(self.head, "feat", where=bare.path), ["linked"])

    def test_a_bad_argument_or_no_repository_exits_two(self):
        outside = {**ENV, "GIT_CEILING_DIRECTORIES": str(self.root.parent)}
        rows = [
            (["x"], None), (["x", "feat"], None), ([self.head[:7], "feat"], None),
            (["a" * 64, "feat"], None), ([self.head, ""], None), ([self.head, " "], None),
            ([self.head, "feat "], None), ([self.head, "a..b"], None), ([self.head, "x~1"], None),
            ([self.head, "refs/heads/d"], None), ([self.head, "HEAD"], None),
            ([self.head, "@{-1}"], None), ([self.head, "feat"], self.root),
        ]
        for args, cwd in rows:
            with self.subTest(args=args, cwd=cwd):
                r = self.repo.run(*args, cwd=cwd, env=outside)
                self.assertEqual(r.returncode, 2, r.stdout + r.stderr)
                self.assertNotIn(b"Traceback", r.stderr)
                self.assertNotIn(b"listed unchecked", r.stderr)
        r = self.repo.run(self.head, "feat", cwd=self.root, env=outside)
        self.assertIn(b"not a git repository", r.stderr)
        r = self.repo.run(self.head, "feat", env={**ENV, "PATH": str(self.root)})
        self.assertEqual(r.returncode, 2, r.stdout + r.stderr)
        self.assertNotIn(b"Traceback", r.stderr)


if __name__ == "__main__":
    unittest.main()
