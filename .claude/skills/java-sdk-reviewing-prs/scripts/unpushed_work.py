#!/usr/bin/env python3.14
# /// script
# requires-python = ">=3.14"
# ///
"""Print the path of each checkout of the repository holding commits a pull request's head lacks:
one on the PR's branch, whatever it holds beside the head, or one under any other name whose HEAD
descends from the head. A checkout at the head, behind it or off another line is left out, and so
is one git marks prunable, whose directory is gone.

Usage: python3.14 .claude/skills/java-sdk-reviewing-prs/scripts/unpushed_work.py HEAD_SHA BRANCH

HEAD_SHA is the PR's head, read without writing, as
git ls-remote https://github.com/dexpace/java-sdk refs/pull/<N>/head prints it, or before the PR
exists the branch's own head. BRANCH is the PR's head branch, without refs/heads/. A head this
repository does not hold descends from nothing here, so only checkouts on BRANCH are listed then.
Reads git worktree list and git merge-base alone, writing nothing. Exit 0 having printed each
path, one per line, or none; 2 when it cannot run.
"""
import argparse
import subprocess
import sys
import traceback


def git(*args: str) -> subprocess.CompletedProcess[str]:
    """Run git with args, returning its result whatever its exit status."""
    return subprocess.run(["git", *args], capture_output=True, text=True)


def worktrees() -> list[dict[str, str]]:
    """Return each checkout git lists as a dict of its porcelain attributes: worktree, HEAD,
    branch, and detached, bare or prunable where present. Read NUL-separated, so a path holding
    a space or a newline is whole."""
    out = subprocess.run(["git", "worktree", "list", "--porcelain", "-z"],
                         capture_output=True, text=True, check=True).stdout
    entries, entry = [], {}
    for field in out.split("\0"):
        if not field:
            if entry:
                entries.append(entry)
            entry = {}
            continue
        key, _, value = field.partition(" ")
        entry[key] = value
    if entry:
        entries.append(entry)
    return entries


def is_ancestor(older: str, newer: str) -> bool:
    """Report whether older is an ancestor of newer, or the same commit. A commit this
    repository does not hold is the ancestor of none and has none."""
    return git("merge-base", "--is-ancestor", older, newer).returncode == 0


def unpushed(head: str, branch: str) -> list[str]:
    """Return the path of each checkout holding commits head lacks, on branch or descending from
    head, in the order git lists them."""
    found = []
    for wt in worktrees():
        at = wt.get("HEAD")
        if not at or "prunable" in wt or "bare" in wt or is_ancestor(at, head):
            continue
        if wt.get("branch") == f"refs/heads/{branch}" or is_ancestor(head, at):
            found.append(wt["worktree"])
    return found


def parse(argv: list[str]) -> argparse.Namespace:
    p = argparse.ArgumentParser(description="List checkouts holding work a PR's head lacks.")
    p.add_argument("head", help="the PR's head commit")
    p.add_argument("branch", help="the PR's head branch, without refs/heads/")
    args = p.parse_args(argv)
    if not args.head.strip() or not args.branch.strip():
        p.error("HEAD_SHA and BRANCH must name something")
    return args


def main(argv: list[str] | None = None) -> int:
    args = parse(sys.argv[1:] if argv is None else argv)
    try:
        paths = unpushed(args.head, args.branch)
    except (OSError, subprocess.CalledProcessError) as e:
        print(f"unpushed_work: {getattr(e, 'stderr', '').strip() or e}", file=sys.stderr)
        return 2
    for path in paths:
        print(path)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception:  # a crash is no verdict: exit 2, never a code that means one
        traceback.print_exc()
        sys.exit(2)
