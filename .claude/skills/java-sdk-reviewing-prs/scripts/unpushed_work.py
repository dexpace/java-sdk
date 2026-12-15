#!/usr/bin/env python3.14
# /// script
# requires-python = ">=3.14"
# ///
"""Print where this repository holds commits a pull request's head lacks: each checkout, and each
local branch no checkout has open, that is on the PR's branch whatever it holds beside the head, or
under any other name descends from the head. A checkout or branch at the head, behind it or off
another line is left out, and so is a checkout git marks prunable, whose directory is gone.

Usage: python3.14 .claude/skills/java-sdk-reviewing-prs/scripts/unpushed_work.py HEAD_SHA BRANCH

HEAD_SHA is the PR's head as a full commit hash, read without writing, as
git ls-remote https://github.com/dexpace/java-sdk refs/pull/<N>/head prints it, or before the PR
exists the branch's own head. BRANCH is the PR's head branch, without refs/heads/. A checkout is
printed as its path, a branch as its ref, one per line; a path is written as git stores it, so one
holding a space is whole. A head this repository does not hold can be compared with nothing here:
then each checkout and branch on BRANCH is printed unchecked, and a line on stderr says so. Reads
git worktree list, git for-each-ref, git cat-file and git merge-base alone, writing nothing.
Uncommitted edits are no commits, and are not read. Exit 0 having printed each, or none; 2 when it
cannot run.
"""
import argparse
import re
import subprocess
import sys
import traceback

FULL_HASH = re.compile(r"[0-9a-f]{40}|[0-9a-f]{64}")


def git(*args: str) -> subprocess.CompletedProcess[bytes]:
    """Run git with args, returning its result as bytes whatever its exit status."""
    return subprocess.run(["git", *args], capture_output=True)


def worktrees() -> list[dict[str, bytes]]:
    """Return each checkout git lists as a dict of its porcelain attributes (worktree, HEAD,
    branch, and detached, bare, locked or prunable where present), read NUL-separated and as
    bytes, so a path is whole whatever it holds."""
    out = subprocess.run(["git", "worktree", "list", "--porcelain", "-z"], capture_output=True,
                         check=True).stdout
    entries, entry = [], {}
    for field in out.split(b"\0"):
        if not field:
            if entry:
                entries.append(entry)
            entry = {}
            continue
        key, _, value = field.partition(b" ")
        entry[key.decode("ascii")] = value
    if entry:
        entries.append(entry)
    return entries


def branches() -> list[tuple[str, str]]:
    """Return each local branch as its full ref and the commit it names."""
    out = subprocess.run(["git", "for-each-ref", "--format=%(refname) %(objectname)", "refs/heads"],
                         capture_output=True, text=True, check=True).stdout
    return [tuple(line.split(" ", 1)) for line in out.splitlines()]


def holds(commit: str) -> bool:
    """Report whether this repository holds commit."""
    return git("cat-file", "-e", f"{commit}^{{commit}}").returncode == 0


def is_ancestor(older: str, newer: str) -> bool:
    """Report whether older is an ancestor of newer, or the same commit. A commit this repository
    does not hold is the ancestor of none and has none, so against a head it lacks, only the
    branch's name decides."""
    return git("merge-base", "--is-ancestor", older, newer).returncode == 0


def unpushed(head: str, branch: str) -> list[bytes]:
    """Return each checkout's path, then each unopened branch's ref, holding commits head lacks:
    on branch, or descending from head."""
    ref = f"refs/heads/{branch}"

    def lacks(commit: str, name: str) -> bool:
        return not is_ancestor(commit, head) and (name == ref or is_ancestor(head, commit))

    found, opened = [], set()
    for wt in worktrees():
        if "bare" in wt or "prunable" in wt:
            continue
        name = wt.get("branch", b"").decode()
        opened.add(name)
        if lacks(wt["HEAD"].decode("ascii"), name):
            found.append(wt["worktree"])
    for name, commit in branches():
        if name not in opened and lacks(commit, name):
            found.append(name.encode())
    return found


def parse(argv: list[str]) -> argparse.Namespace:
    p = argparse.ArgumentParser(description="List where a PR's unpushed work is held.")
    p.add_argument("head", help="the PR's head, a full commit hash")
    p.add_argument("branch", help="the PR's head branch, without refs/heads/")
    args = p.parse_args(argv)
    if not FULL_HASH.fullmatch(args.head):
        p.error(f"HEAD_SHA must be a full commit hash, not {args.head!r}")
    if not args.branch.strip() or args.branch != args.branch.strip():
        p.error(f"BRANCH must name a branch, not {args.branch!r}")
    return args


def main(argv: list[str] | None = None) -> int:
    args = parse(sys.argv[1:] if argv is None else argv)
    try:
        if not holds(args.head):
            print(f"unpushed_work: {args.head} is not in this repository; what is on "
                  f"{args.branch} is listed unchecked", file=sys.stderr)
        found = unpushed(args.head, args.branch)
    except (OSError, subprocess.CalledProcessError) as e:
        stderr = getattr(e, "stderr", b"") or b""
        print(f"unpushed_work: {stderr.decode(errors='replace').strip() or e}", file=sys.stderr)
        return 2
    for where in found:
        sys.stdout.buffer.write(where + b"\n")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception:  # a crash is no verdict: exit 2, never a code that means one
        traceback.print_exc()
        sys.exit(2)
