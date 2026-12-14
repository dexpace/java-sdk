---
name: java-sdk-shipping-prs
description: Use when committing in this repository, writing or editing a commit message or a PR title or body, opening or updating a pull request, merging main into a branch, or splitting a change into commits.
---

# Shipping java-sdk changes

`CLAUDE.md`'s "Commits & pull requests" section is the rule; this skill meets it before review.

## Before each commit

- Work in your own worktree, checking `git branch --show-current` before committing: others move a
  shared checkout's branch.
- Gate the commit on each check's exit status, in one command
  (`references/commits-and-prs.md#gate-by-exit-status`).
- `git status --untracked-files=all` lists only what you meant to add
  (`references/commits-and-prs.md#commit-only-what-you-meant`).
- A removed or changed public or protected declaration in a published module, or an abstract
  member added to a public interface or abstract class, makes the change breaking
  (`java-sdk-changing-the-public-api`).

## Before each push

Run from the repository root; with no `origin`, fetch by
`.claude/skills/java-sdk-reviewing-prs/references/rounds.md#review-without-origin` instead. N is the
PR's number, or before it exists one past
`gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1' --jq '.[0].number'`. `<base>` is the
branch it targets (`gh pr view N --repo=dexpace/java-sdk --json baseRefName --jq .baseRefName`).

```bash
allowed='^([0-9a-f]+:|\+)?(co-authored-by:.*(cl[a]ude|anthr[o]pic)|cl[a]ude-session:|(🤖 )?generated with \[cl[a]ude code\]\(https://cl[a]ude\.com/cl[a]ude-code\)$|https://cl[a]ude\.ai/code/session_[[:alnum:]]+$)'
pat='cl[a]ude\.(ai|com)/|(^|[^.])cl[a]ude([^./a-z]|$)|anthr[o]pic|chatg[p]t|(the|this|your) bri[e]f([^a-z]|$)|scr[a]tchpad|sub[a]gent|coordi[n]ator|/h[o]me/[a-z]|/p[r]ivate/(tmp|var)|remedi[a]tion|audit sw[e]ep'
cs='/U[s]ers/[^/[:space:]]+/|(^|[^[:alnum:]_%-])([ABCDHLMV][1-9][0-9]?|B[0]|S[0-9]\.[0-9]+)([^[:alnum:]_]|$)|(^|[^[:alnum:]_-])([[:upper:]]-[[:upper:]][0-9]+|T-[[:upper:]]|(BUG|DEC|DOC|SPEC)-[[:upper:][:digit:]]+)([^[:alnum:]_-]|$)|(^|[^A-Za-z0-9&])#[A-Z][A-Z0-9_-]+([^A-Za-z0-9]|$)|into[[:space:]]HEAD$'
git status --short --untracked-files=all
git fetch origin main <base> && {
for b in main <base>; do git merge-tree --write-tree "origin/$b" HEAD >/dev/null || echo "conflicts with $b"; done
o=$(mktemp)
{ git log --format='@%h%n%B' HEAD --not "origin/<base>" origin/main | awk '/^@[0-9a-f]+$/{c=substr($(0),2);next}{print(c":"$(0))}'
  git diff "origin/<base>"...HEAD | grep '^+'; } | grep -viE "${allowed:?}" > "$o"
grep -niE "${pat:?}" "$o"; grep -nE "${cs:?}" "$o"
}
```

`git status` is empty, as the push carries HEAD; judge each hit. Grep the PR's text alike
(`gh pr view N --repo=dexpace/java-sdk --json title,body --jq '.title, .body'`).

With every hit fixed or justified, push behind touched modules' `ktlintCheck`, `detekt` and
`apiCheck` (all modules' for a build file), Upkeep's checks
(`.claude/skills/java-sdk-curating-skills/SKILL.md`) and the subject check
(`references/commits-and-prs.md#pushed-subject-is-disclosed`), each gating by exit status.
`<title>` serves until the PR opens.

```bash
t=$(gh pr view N --repo=dexpace/java-sdk --json title --jq .title 2>/dev/null) || t="<title>"
h=$(gh pr view N --repo=dexpace/java-sdk --json headRefName --jq .headRefName 2>/dev/null) || h=$(git branch --show-current)
git diff --name-only "origin/<base>"...HEAD | while read -r p; do case $p in
  sdk-*/*) m=${p%%/*}; echo ":${m}:ktlintCheck :${m}:detekt"
    grep -q "ignoredProjects += \"${m}\"" build.gradle.kts || echo ":${m}:apiCheck";;
  *.gradle.kts|gradle*|build-logic/*|config/*|.editorconfig) echo ktlintCheck detekt apiCheck;;
esac; done | sort -u | xargs -r ./gradlew &&
  <Upkeep's checks> &&
  python3.14 .claude/skills/java-sdk-shipping-prs/scripts/subjects.py --base "origin/<base>" --pushed "origin/$h" N "$t" &&
  git push origin "HEAD:refs/heads/${h:?name the branch}"
```

Read CI by `references/commits-and-prs.md#conflicting-pr-has-no-run`.

## Merging main in

Merge a stacked branch's base, then `origin/main`, measuring a side branch first
(`references/merging-main.md#measure-a-side-branch-before-merging-it`). Read
`references/merging-main.md` before resolving a conflict, and rerun what the merge can break
(`references/merging-main.md#merge-main-first`,
`references/merging-main.md#merged-code-meets-a-changed-type`).

## Before the first push

Give the branch the review's first round yourself, in full (`java-sdk-reviewing-prs`);
the opened PR's review is its second. Check
`references/commits-and-prs.md#limitation-stated-where-it-lives`, and read each closing issue whole
(`references/closing-issues.md#closing-issue-read-whole`).

## PR text

The body states the head (`references/commits-and-prs.md#body-states-the-head`); no labels
(`references/commits-and-prs.md#pr-takes-no-labels`). Execute behavioural claims on the final tree
(`.claude/skills/java-sdk-verifying-changes/references/claims.md#pr-claims-match-evidence`), and edit
from the live copy (`references/commits-and-prs.md#edit-pr-body-from-live-copy`).

## References

- `references/commits-and-prs.md`: commit and PR text, scope, recorded decisions,
  `.gitignore`, splitting commits, CI logs.
- `references/closing-issues.md`: closing issues.
- `references/merging-main.md`: merging `main` in, rewording unpushed commits,
  trial merges, losing neither side.
