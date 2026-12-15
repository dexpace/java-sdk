# Commits, PR text and scope

How to meet `CLAUDE.md`'s commit, PR and tracker rules, which neither CI nor `./gradlew build`
reads.

## State a deliberate limitation at the code or rule that has it
`limitation-stated-where-it-lives`

- **Rule.** A limit left out of scope, a library limitation relied on, a known defect whose
  reproducer is removed, or a part of an issue declined is stated in a comment at the function or
  call that has it, or in the skill rule prescribing it, naming the issue filed for it
  (`references/commits-and-prs.md#limitation-searched-on-what-it-names`), and in the PR body, in the
  same commit (`CLAUDE.md`, "Commits & pull requests"). A partly addressed issue is referenced, not
  closed.
- **Why.** A limitation recorded only in a PR body, commit or tracker was invisible to the function's
  next editor (dexpace/morphic#239, dexpace/morphic#270). A
  skill rule named one of two gaps its PR body recorded (dexpace/morphic#1153).
- **Probe.** Quote, from where the Rule places it, the sentence stating each limitation the body or
  commits state; an issue number alone is none.

## Search the tracker on what a limitation names
`limitation-searched-on-what-it-names`

- **Rule.** Search for each limitation a body states on the tool or behaviour it names, not on the
  construct the change decides, and have it cite what turns up or say no issue exists. An issue it
  names takes `references/commits-and-prs.md#limitation-names-a-filed-issue`.
- **Why.** A gap in morphic's `--explain` read as a decision while dexpace/morphic#693 tracked it,
  which searches on the construct do not return (dexpace/morphic#1191).
- **Probe.** List each limitation beside its
  `gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "<tool or behaviour>"`.

## Name a limitation's issue by a number the tracker holds
`limitation-names-a-filed-issue`

- **Rule.** Each issue a stated limitation names is `#` and digits, filed before the push. A
  placeholder for one still to file is filed first, and its number replaces it in the
  comment, the rule and the body.
- **Why.** dexpace/morphic#1498 named `#NEW-CATCHALL` in a doc comment, a normative Status line and
  its body, and six days on no such issue existed, every check green: morphic's link test reads no
  `#` before letters (dexpace/morphic#1659).
- **Probe.** `gh issue view <N> -R dexpace/java-sdk --json url --jq .url` prints an `/issues/` URL
  for each issue a limitation names, where a pull request's number prints `/pull/`, and the push
  checklist's `cs` grep prints no `#` before capitals.

## Read a branch's own commits against the branch it targets
`own-commits-against-the-base`

- **Rule.** A branch's own subjects are those on its first-parent line that neither `origin/main`
  nor the branch it targets reaches, merges left out, as `subjects.py --base origin/<base>` reads
  them; its artifact grep reads every commit those two lack, merges included, as a default squash
  pastes them. A branch that left a stack also passes its former base's tip as a `--base`; the
  artifact grep does not.
- **Why.** Reading `origin/main..HEAD`, the checklist flagged a base PR's subject over the cap
  under a stacked PR's number (dexpace/morphic#1332), and a branch that left a stack read 55
  commits as its own, of which 7 were (dexpace/morphic#1351), and one started on a moved `main`
  read `main`'s commits as its own (dexpace/morphic#1522 at `b4795b61a`).
- **Probe.** `git rev-list --count --first-parent --no-merges HEAD --not origin/main origin/<base>`
  matches the count `subjects.py` prints.

## Refuse what lands or a push adds, and disclose a pushed subject breaking the rules
`pushed-subject-is-disclosed`

- **Rule.** The push checklist passes the branch as pushed, `subjects.py --pushed origin/<branch>`,
  and a review the head it fetched. `subjects.py` counts its commits as the branch's own
  (`references/commits-and-prs.md#own-commits-against-the-base`), printing a finding on one as a
  `pushed commit`, and refuses only the title, what the push adds and a branch's one commit, whose
  subject lands until a second lands the title: a pushed commit is never rewritten. The body names
  each pushed commit printed.
- **Why.** Once a 73-character subject was pushed on dexpace/morphic#1689, the checklist refused
  every later push, so each round's fixes went up outside it, skipping the skills lint it gates
  (dexpace/morphic#1697).
- **Probe.** With a pushed subject over the cap and a later commit, `subjects.py --pushed` exits 0,
  printing a `pushed commit`; with that commit alone, it exits 1.

## Judge a pushed commit body as pushed, and the landing body at merge
`body-lands-at-merge`

- **Rule.** A pushed commit body that a later commit makes stale is no finding: the branch is never
  rewritten, and the body that lands is the one set at merge, which edits a stale body out of the
  default paste.
- **Why.** The repository's setting pastes every branch body while merges set their own, and a
  pushed body cannot change: `1b22933d` on dexpace/morphic#1233 went stale, and a review had to
  work out whether to report it.
- **Probe.** `git log -25 --first-parent --format=%b origin/main` shows the bodies merges set, and
  `gh api repos/dexpace/java-sdk --jq .squash_merge_commit_message` what an unedited squash pastes.

## Keep scratch notes out of the tree and the diff to in-scope files
`diff-contains-only-in-scope-files`

- **Rule.** Session plans and working notes are ignored before the first commit that would add
  them, and every changed path belongs to the PR's stated scope.
- **Why.** Plans and temporary rewrite notes were committed toward main (dexpace/morphic#5,
  dexpace/morphic#119).
- **Probe.** `git diff --stat origin/main...HEAD`, matching each path to the PR title, and
  `git diff --name-only --diff-filter=A origin/main...HEAD -- docs | grep -iE 'plan|notes|rewrite|superpowers'`.

## Add no label to a PR an agent opens or updates
`pr-takes-no-labels`

- **Rule.** A PR an agent opens or updates takes no `--label`: labels are an issue's, set as
  `CLAUDE.md`'s "Filing issues" says. A label the maintainer sets on a PR stays.
- **Why.** A labelled pull request shows in the label listings issue triage reads, and with no rule
  saying otherwise, dexpace/morphic#1691 was opened with an issue's labels (dexpace/morphic#1693).
- **Probe.** `gh pr view <N> -R dexpace/java-sdk --json labels --jq '.labels | length'` prints 0
  for a PR an agent opened; the maintainer labelled #550 themselves.

## Settle a PR's scope before its second review round
`scope-settled-by-the-second-round`

- **Rule.** From a PR's second review round, an issue joins it only when its fix changes the PR's
  own mechanism, bar a stacked child's issues a landing PR carries
  (`references/closing-issues.md#closing-keywords`). Any other goes in a PR of its own, reviewed
  alongside and converging on its own.
- **Why.** dexpace/morphic#1532 took on six more issues during its review, and four of its seventh
  round's six findings sat in their content (dexpace/morphic#1532).
- **Probe.** For each issue, bar a stacked child's, that a closing keyword in the body names and the
  body as the PR opened did not, the body names the change its fix makes to the PR's mechanism. The
  opening body is the `diff` that
  `gh api graphql -f query='{repository(owner:"dexpace",name:"java-sdk"){pullRequest(number:<N>){userContentEdits(last:1){nodes{diff}}}}}'`
  prints, or the body itself when it prints none; `closingIssuesReferences` is empty on a stacked
  PR.

## Probe a change to an ignore rule at base and head
`ignore-rule-both-ways`

- **Rule.** Remove an ignore rule only after confirming local tools no longer generate those paths,
  and add one only after confirming it hides nothing meant to be committed.
- **Why.** A removed `.claude/` ignore entry had to be restored (dexpace/morphic#324), and an added
  one had to become `.claude/*` with an exception before the skills could be committed
  (dexpace/morphic#97, dexpace/morphic#1143).
- **Probe.** For a removed `.gitignore` line, `git status --ignored` before and after. For an added
  one, `git add -A --dry-run` and `git check-ignore -v <path>` at base and head over planted paths,
  one a tool documents as committable among them.

## Check recorded decisions before changing code, pinning test controls or filing issues
`follow-recorded-decisions`

- **Rule.** Before changing or adding a line a decision may cover, search the tracker as
  `CLAUDE.md`'s "A line you were forced onto" does, for the file, symbol or construct, and follow
  the decision or state the departure in code and PR body. Search too for each behaviour the PR's tests pin as correct or as a control, and read
  `docs/product-spec.md` before filing an issue questioning one. A recorded blocking edge must not
  contradict why the item was split out.
- **Why.** Changes settled questions issues had framed (dexpace/morphic#404, dexpace/morphic#379,
  dexpace/morphic#158); a pointer a closed issue had ruled out was written beside a component
  (dexpace/morphic#296, dexpace/morphic#107); a test pinned as a control what an open issue called
  a defect (dexpace/morphic#542, dexpace/morphic#534).
- **Probe.** That search's hits, each cited in the PR body.

## Keep in the change a reversal its own new check forces
`forced-reversal-stays-in-the-change`

- **Rule.** When a change's own new check or invariant forces a recorded decision to flip, and the
  record asks for no change of its own, the reversal stays in that change, not in a prerequisite
  PR, cited at the line it changes and in the PR body, each with a reason that holds on its own.
  Any other departure takes `references/commits-and-prs.md#follow-recorded-decisions`.
- **Why.** dexpace/morphic#2149's new reachability check forced it to move a schema keyed `""` out
  of the anonymous namespace dexpace/morphic#405 had recorded; a review asked for that reversal as a
  prerequisite PR, and the maintainer kept it in dexpace/morphic#2149 (dexpace/morphic#2149).
- **Probe.** `gh pr view <N> -R dexpace/java-sdk --json body --jq .body | grep -n '#<decision>'` and
  `git grep -n '#<decision>'` each print the cited reversal.

## Commit only the files you meant to
`commit-only-what-you-meant`

- **Rule.** Write a command's output to a temporary path, keep probes and scratch files outside the
  tree, and read `git status --untracked-files=all` before committing.
- **Why.** Morphic's `go build` writes its binary into the working directory, one `git add -A` from
  a commit (dexpace/morphic#828).

## Gate a commit or push on each check's exit status
`gate-by-exit-status`

- **Rule.** A check meant to stop a commit or push gates it by its exit status, in one command:
  `check > log 2>&1 && git commit ...`. Never pipe a gating check into `tail` or `grep`, chain it
  with `;` or a newline, or print a length and commit on the same line: a pipeline's status is its
  last stage's, and a printed number or finding gates nothing. A check with hits to justify, such as
  an artifact grep, is read in full; the push runs behind the checks exiting non-zero on a hit.
- **Why.** Over-cap subjects and lint and architecture-test failures were committed past checks
  that printed them, one exiting 0 (dexpace/morphic#1007, dexpace/morphic#1005,
  dexpace/morphic#1046, dexpace/morphic#1141, dexpace/morphic#1147, dexpace/morphic#1153,
  dexpace/morphic#1402).
- **Probe.** Plant a failure the check must catch and run `<check> && echo pushed`: nothing
  prints.

## Build each commit of a split from whole file states, and test each
`split-into-tested-commits`

- **Rule.** When a finished diff becomes several commits, build each commit's tree from whole file
  states rather than hunk subsets, check that the last tree equals the working tree, and run
  `./gradlew :<module>:check` for each touched module, and Upkeep's checks
  (`.claude/skills/java-sdk-curating-skills/SKILL.md`) for one touching `.claude/skills`, in a
  detached worktree of each commit. A test-first commit's new test alone may fail there.
- **Why.** Hunk subsets applied with `git apply --unidiff-zero` produced trees that did not parse
  (dexpace/morphic#948); a helper split from its caller failed a whole-tree check on two trees
  (dexpace/morphic#1141).
- **Probe.** `git worktree add --detach <dir> <commit>` for each commit, then
  `./gradlew :<module>:check` there for each touched module and, for a commit touching
  `.claude/skills`, Upkeep's checks, and
  `git diff <last commit>` in the working tree prints nothing.

## Edit a posted PR or issue body from its live copy
`edit-body-from-live-copy`

- **Rule.** Build an edited PR or issue body from the live one, not a draft, after fetching a
  PR's branch for others' work: fetch the body by
  `gh pr view <N> -R dexpace/java-sdk --json body --template '{{.body}}'` (`gh issue view`), which
  adds no newline, and send it, behind
  `references/commits-and-prs.md#send-only-what-the-fetch-produced`, by
  `gh api -X PATCH repos/dexpace/java-sdk/pulls/<N> -F body=@<file>` (`issues/<N>`), not `--input`,
  which sends the file as the request. Anchor a scripted edit on the text as written, line breaks
  included; an absent anchor stops it.
- **Why.** A body rebuilt from a stale draft erased another author's rewrite
  (dexpace/morphic#1143); `gh pr edit` applied a body, never exiting (dexpace/morphic#724).
  `--jq .body` appends a newline, so 26 blank lines gathered, one per edit (dexpace/morphic#1143).
- **Probe.** Fetch it back the same way and `cmp` it with the file sent.

## State the head in a PR body, and each round's fixes in its commits
`body-states-the-head`

- **Rule.** A PR body states the head: its Summary and Test plan as they now hold, rewritten in
  place when a commit changes what they say. What a review round fixed is told in that round's
  commit messages, never appended to the body as a log of rounds.
- **Why.** dexpace/morphic#1522's body gained a paragraph per review round saying what it fixed,
  which each later round's reader re-read and re-checked against the tree (dexpace/morphic#1530).
- **Probe.** Read `gh pr view <N> -R dexpace/java-sdk --json body --jq .body`: each sentence holds
  of the head, and none tells what a round or an earlier commit changed, bar what
  `references/commits-and-prs.md#earlier-tree-names-its-commit` allows.

## A sentence about an earlier tree names its commit
`earlier-tree-names-its-commit`

- **Rule.** A body sentence saying what a named commit's tree does under a named plant, as a Test
  plan's before and after does to show a test bites, holds of the head as a fact about that commit
  and remains true. One naming no commit, as "before X" does, names it or says what the head's tree
  shows.
- **Why.** "Before the severity assertion both stayed green" left a review to rank it or pass it,
  and 6 of the last 60 merged bodies held the form (dexpace/morphic#1514, dexpace/morphic#1595).
- **Probe.** For each such sentence, its plant rerun at the commit it names.

## Send only a body the fetch produced
`send-only-what-the-fetch-produced`

- **Rule.** Gate a body's send on its fetch in one command, keeping the fetched copy to restore
  from: a failed fetch leaves an empty or partial file, and sending it replaces the description:
  `f=$(mktemp) && gh pr view <N> -R dexpace/java-sdk --json body --template '{{.body}}' > "$f" && test -s "$f" && [ "$(grep -c '^Closes #' "$f")" -eq <its Closes count> ] && cp "$f" "$f.orig" && <edit "$f"> && <greps> && gh api -X PATCH repos/dexpace/java-sdk/pulls/<N> -F body=@"$f"`,
  its `<greps>` those `references/commits-and-prs.md#grep-an-edited-body-before-its-send` gives.
- **Why.** A timed-out fetch left an empty file that a send outside the `&&` chain put on
  dexpace/morphic#1322, and a fetch from a removed worktree wrote one on dexpace/morphic#1219.
- **Probe.** With `<N>` set to 0, the command stops at the fetch and sends nothing.

## Grep an edited body before its send
`grep-an-edited-body-before-its-send`

- **Rule.** An edited body's send runs behind the push checklist's greps over the edited file, with
  its `allowed`, `pat` and `cs`,
  `! grep -viE "${allowed:?}" "$f" | grep -niE "${pat:?}" && ! grep -viE "${allowed:?}" "$f" | grep -nE "${cs:?}"`,
  as `references/commits-and-prs.md#send-only-what-the-fetch-produced` chains them: an edit made
  once the push lands brings text the checklist never read.
- **Why.** The checklist grepped the body that the edit after the push replaced, so a sentence
  written for that push reached the live body unread (dexpace/morphic#1589).
- **Probe.** An edit adding a line the pattern holds stops the chain before its send.

## A conflicting PR gets no CI run
`conflicting-pr-has-no-run`

- **Rule.** After a push, read `mergeable` beside the checks: GitHub starts no `pull_request` run
  for a PR it cannot merge, so an empty check list with `CONFLICTING` is no run, and the next step
  is to merge `main`, not to wait. The newest run is then for an older commit, and says nothing of
  the head.
- **Why.** A wait for dexpace/morphic#1210's checks ran nine minutes after dexpace/morphic#1238
  landed a conflicting edit, with no run to wait for and the newest run on the commit before the
  head (dexpace/morphic#1210).
- **Probe.** `gh pr view <N> -R dexpace/java-sdk --json mergeable,statusCheckRollup --jq '{m:.mergeable,n:(.statusCheckRollup|length)}'`.

## Read a CI job's log with `gh run view`, and check its size
`read-a-ci-jobs-log`

- **Rule.** Read a job's log with `gh run view <run> -R dexpace/java-sdk --log --job <job>`, the
  job's id from `gh run view <run> -R dexpace/java-sdk --json jobs`. Mid-run, only the REST read
  returns a finished job's log:
  `gh api <path> > f || gh api --allow-escape-sequences <path> > f; test -s f`, `<path>` being
  `repos/dexpace/java-sdk/actions/jobs/<job>/logs`, as some `gh` versions need the flag and gh
  2.89.0 refuses it. An empty file is no count of zero.
- **Why.** A review reading statement counts and `(cached)` lines found no rule naming the command,
  and the obvious one wrote 0 bytes to its file; mid-run, `gh run view` refused a finished job's
  log (dexpace/morphic#1602).
- **Probe.** `gh run view <run> -R dexpace/java-sdk --log --job <job> | wc -c` prints more than 0.

## Re-read the prose when a review round changes the design
`reread-prose-after-a-redesign`

- **Rule.** After a round changes the design, re-read against the new design the whole doc comment
  of every function whose contract changed, the commit messages, the PR body from its first
  sentence, the normative rule for the behaviour, and the neighbours' cross-references (the same,
  beside, above) around anything inserted. Read your own earlier rewrites as unreviewed.
- **Why.** A final round found five stale sentences the redesign never touched
  (dexpace/morphic#541); a stated limit falsified universals in other packages
  (dexpace/morphic#562); a fix left the normative rule stating the old bound (dexpace/morphic#1140).
- **Probe.** `git grep -n` each changed contract's old wording and number, and the issue a limit
  cites.
