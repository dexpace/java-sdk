# Later rounds

What a round reads from the third on, when it questions earlier fix text
(`references/later-rounds.md#question-the-fixed-text-first`), narrows to fixes, widens on a miss,
or settles a repeat SDK code mechanism (`references/later-rounds.md#mechanism-found-twice-gets-a-sweep`),
each from the reports `references/later-rounds.md#keep-each-rounds-report` keeps, what a hand-off
between rounds rechecks, and when the main session compacts. `references/rounds.md` says how a round runs and when the
loop ends.

## Keep each round's report where the next round reads it
`keep-each-rounds-report`

- **Rule.** Each round appends its report, first line included, to
  `"$(git rev-parse --path-format=absolute --git-common-dir)/java-sdk-review/<N>.md"` in the
  checkout the main session started from, not a review clone: each of its worktrees shares it, and
  no commit carries it. A later round's main session reads it before
  choosing what the round reads, its reader getting only what
  `references/readers.md#fresh-reader-for-the-second-round` allows. A round finding no report there
  reads the whole change as the first two rounds do, saying why.
- **Why.** A round of dexpace/morphic#1647, after rounds whose fixes were on the branch, found no
  comment, review, body line, ref or file holding their reports, so neither `<merged>` nor whether
  its `issue:` sat in a filled cell could be told (dexpace/morphic#1649).
- **Probe.** The file's last `Round` line names the round before, its `merged` commit one
  `git cat-file -t` finds.

## Compact the main session only at a clean round boundary
`compact-at-a-round-boundary`

- **Rule.** Compact the main session, or ask whoever drives it to, at a clean round boundary, before
  its window's limit compacts it wherever it is, and never mid-fix or mid-disproof. A clean
  boundary has the fixes pushed, the body updated, the next reader dispatched and the round's state
  written to the file `references/later-rounds.md#keep-each-rounds-report` names. After compacting,
  treat the summary as unverified, re-reading the round's report, the PR body and the saved state
  before acting on it.
- **Why.** dexpace/morphic#1532's main session reached 962k tokens before compacting on its own,
  and its summary carried two wrong figures forward as settled, the open PRs sharing a file and a
  token count doubled by counting transcript records, with no sign either was unchecked
  (dexpace/morphic#1532, dexpace/morphic#1542).
- **Probe.** The first calls after a compaction read those three.

## Recheck what a round's fixes can move before the next hand-off
`author-pass-before-hand-off`

- **Rule.** Before each hand-off, on the fix commit: rerun each plant whose verdict
  `.claude/skills/java-sdk-verifying-changes/references/mutation.md#verdict-outlives-unchanged-files`
  does not carry across the fixes; derive each number the PR body states from a command run
  there, its output kept beside the body draft
  (`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#body-states-the-head`); and
  rerun the trial merges
  `.claude/skills/java-sdk-shipping-prs/references/merging-main.md#trial-merge-open-prs` and
  `.claude/skills/java-sdk-shipping-prs/references/merging-main.md#trial-merge-lints-the-skills`
  call for.
- **Why.** dexpace/morphic#1532's seventh-round findings sat in the sixth round's fixes, body or
  commits: a rewritten test passed a mutant stopping a scan at a file's first citing line,
  and the body counted 14 open PRs sharing a file, not six. Trial merges rerun after a fix found a
  conflict it gave an open PR (dexpace/morphic#1532).
- **Probe.** The round's saved state (`references/later-rounds.md#compact-at-a-round-boundary`),
  never the reader's brief, lists each plant rerun with its verdict, each body number with its command, and
  each trial merge's commit.

## Read what moved, from the third round on
`later-rounds-read-what-moved`

- **Rule.** From the third round, short of `references/later-rounds.md#nit-round-checks-its-fixes`,
  readers run every angle over each file both `git diff --name-only <merged> HEAD` and
  `git diff --name-only "$b"...<head>` list, `<merged>` the round before's commit,
  `<head>` the PR's unmerged head, and each line citing a rule changed there
  (`git grep -n -F '#<key>'`); over each fix since, wording included, read by
  `references/rounds.md#deep-and-broad`; over each unreached or reopened cell, named without
  findings; and over the PR body, not the whole change
  (`references/later-rounds.md#missed-cell-widens-the-round`).
- **Why.** dexpace/morphic#1522's later rounds reread the whole change, though 12 of its 13 findings
  in rounds 3 to 5 sat in what moved, the body, a refused clearance or an unlisted member
  (dexpace/morphic#1522, dexpace/morphic#1530); from the merged `HEAD`, a stacked PR's list held
  `main`'s files (dexpace/morphic#1614).
- **Probe.** The reader's brief lists those cells; the report runs or settles each.

## From the third round, question whether earlier fix text is needed before repairing it
`question-the-fixed-text-first`

- **Rule.** From the third round on, answer a finding against text an earlier fix added by asking
  first whether that text is needed. Candidates start with removing it and narrowing it to what was
  measured, stating the limit where the rule lives; choose a new mechanism only where a consumer
  gets a wrong result without one.
- **Why.** dexpace/morphic#1783 holds the rewrites dexpace/morphic#1790 describes, where rounds 3
  to 5 repeatedly repaired text earlier fixes had added until candidates started with removal and
  narrowing (dexpace/morphic#1790).
- **Probe.** For each fix, `git log -S'<a fragment of one line of the text fixed>' --format='%h %s'`,
  quoted for the shell, names the adding commit,
  and the report states whether that commit was a fix.

## From round 3, narrow a post-nit round whose fixes change no behaviour
`nit-round-checks-its-fixes`

- **Rule.** A nit-only round finds a `nit:` and no `issue:` or `question:`, or only an unreached or
  reopened cell. From round 3, the next round reads only
  `references/later-rounds.md#narrowed-round-reads-the-fixes` where every commit since fixes a
  finding without changing what production code, a script, rule or normative text does
  (`references/later-rounds.md#narrowing-reads-each-commit`), and no merge touched the change's
  files. Its brief (or report's `narrowed:` line when no agent runs) records that. An `issue:`
  sends the next round to `references/later-rounds.md#later-rounds-read-what-moved`; a wrong
  record, this one.
- **Why.** Whatever their fixes, such rounds took 34% of reviewer CPU for 17% of `issue:` findings
  (dexpace/morphic#1611); a `question:` beside a `nit:` read either way (dexpace/morphic#1617).
- **Probe.** `git diff --name-only <main the previous report records> "$main"`, and the base's,
  share no file with `git diff --name-only "$b"...<head>`.

## Narrow a round only on a record of each commit since
`narrowing-reads-each-commit`

- **Rule.** Before narrowing by `references/later-rounds.md#nit-round-checks-its-fixes`, read each
  commit since in `git log --first-parent --no-merges -p <merged>..<head>`, as that rule's own
  condition holds a merge, and record beside it the finding it fixes and why it changes no
  command, condition, output or claim of what it touches: a rewording or a refill alone. A commit
  with no such record sends the round to `references/later-rounds.md#later-rounds-read-what-moved`.
- **Why.** Of eight recorded rounds from the third on after a nit-only round, one met the
  conditions, and its `issue:` sat in its fix. The one round read narrowed followed a commit
  changing rules' commands, and the next round, read whole, found an `issue:` outside its fixes
  (dexpace/morphic#1618).
- **Probe.** The record names every commit
  `git log --first-parent --no-merges --format=%h <merged>..<head>` lists, each with its finding
  and reason.

## A narrowed round reads the fixes, the body and the open cells
`narrowed-round-reads-the-fixes`

- **Rule.** A round `references/later-rounds.md#nit-round-checks-its-fixes` narrows runs no angle:
  it reads CI's run, each fix since by `references/rounds.md#deep-and-broad`, wording included, and
  each body sentence against the fixes, and runs each open cell, planting only for a fix's test. A
  merge adds `references/rounds.md#recheck-against-final-tree`.
- **Why.** Reading each fix only against the tree gave it less than the round it replaced did, and
  "each body sentence against them" named nothing for "them" (dexpace/morphic#1617).
- **Probe.** The report gives each fix's callers, callees and consumers read, each body sentence
  checked and each open cell's run.

## Widen a round only for a wrong result a filled cell missed
`missed-cell-widens-the-round`

- **Rule.** A defect in a cell an earlier round filled and no audit reopened, unchanged since,
  sends the next round over the whole change only when it is a wrong result of code, a script, a
  rule or normative text, or a test unable to catch a real failure. Any other, such as a false
  sentence in a body or comment, is fixed and the next round reads what moved.
- **Why.** Only a whole-change round met an ask in dexpace/morphic#1506's comments round 2 reported
  reading (dexpace/morphic#1522), while a body's clause sent a PR over its whole change for plants
  its reader called contrived (dexpace/morphic#1563).
- **Probe.** For such a finding, the main session says from earlier reports and `git log` whether
  its cell was filled and unchanged; a body sentence needs no date (dexpace/morphic#1588).

## Settle an SDK code mechanism found in two rounds with a derived sweep
`mechanism-found-twice-gets-a-sweep`

- **Rule.** Once an SDK code mechanism has drawn findings in two rounds, the next round
  settles it with a sweep test in the tree, written where the review fixes and else asked for in an
  `issue:`, not by reading for its next site: rows derived from what the code declares (each step,
  header, status or option) or from `docs/product-spec.md`'s requirements, and a control,
  the fix reverted, reddening rows
  (`.claude/skills/java-sdk-verifying-changes/references/sweep-every-site.md#sweep-every-site-of-the-mechanism`).
- **Why.** Five mechanisms drew findings round after round until a sweep settled them, among them
  unbudgeted read paths (dexpace/morphic#1927), nondeterministic verdicts (dexpace/morphic#1926),
  readers of a registry key as an ID (dexpace/morphic#1938) and a YAML number comparison, swept
  against both YAML specifications (dexpace/morphic#1940).
- **Probe.** The report names the sweep test, its rows' source and the rows the control reddens, or
  the `issue:` for it.
