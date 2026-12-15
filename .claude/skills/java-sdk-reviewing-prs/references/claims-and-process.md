# Claims and process

The last angle: whether every sentence the change writes is true on the final tree, and whether the
PR ships by the repository's rules. It loads `java-sdk-shipping-prs`.

1. **Claims.** Check every member of each claim class
   (`references/claims-and-process.md#sweep-each-claim-class`), counts by
   `.claude/skills/java-sdk-verifying-changes/references/derive-never-maintain.md`, a gate
   sentence at a head with no run by `references/claims-and-process.md#gate-claim-without-a-run`,
   each edited rule and `SKILL.md` line, a cut to meet a word cap too, against `main`'s words
   (`references/claims-and-process.md#cut-against-mains-words`) and as an edited rule beside the
   rule it cites (`references/claims-and-process.md#edited-rule-against-its-neighbours`), and run
   each command an edited rule prescribes
   (`references/claims-and-process.md#run-prescribed-commands`), quoting the line holding the fact
   each Probe asks for (`references/claims-and-process.md#probe-output-holds-its-fact`), with the
   flags a neighbouring rule passes the same tool
   (`references/claims-and-process.md#command-keeps-its-neighbours-flags`). Run each guarantee a
   doc comment states on the input that breaks it
   (`.claude/skills/java-sdk-verifying-changes/references/claims.md#doc-names-every-outcome`),
   and each claim the PR body makes on the final tree
   (`.claude/skills/java-sdk-verifying-changes/references/claims.md#pr-claims-match-evidence`).
2. **Process.** Run the push checklist in `java-sdk-shipping-prs` without its push, on the PR's
   tree and text, its `--pushed` naming the head the setup fetched, or `origin/<branch>` before the
   PR exists
   (`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#pushed-subject-is-disclosed`);
   then hold title, commits, body, labels, scope and added complexity
   (`references/claims-and-process.md#added-complexity-removed-or-blocked`) to
   `.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md`, closing keywords to
   `.claude/skills/java-sdk-shipping-prs/references/closing-issues.md`, and open PRs to
   `.claude/skills/java-sdk-shipping-prs/references/merging-main.md#trial-merge-open-prs`, counting
   a cap they share at each head
   (`.claude/skills/java-sdk-shipping-prs/references/merging-main.md#cap-two-prs-share`). An edited
   body is sent only from its fetch
   (`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#send-only-what-the-fetch-produced`).
3. **Closed issues.** Read each issue the PR closes whole against the diff, its state, comments and
   out-of-scope items included
   (`.claude/skills/java-sdk-shipping-prs/references/closing-issues.md#closing-issue-read-whole`),
   its title and Direction against the head
   (`.claude/skills/java-sdk-shipping-prs/references/closing-issues.md#closing-issue-met-at-its-site`),
   its reproduction run on the base and on the head
   (`.claude/skills/java-sdk-shipping-prs/references/closing-issues.md#closing-issue-reproduction-reruns`),
   what in the tree still cites it
   (`.claude/skills/java-sdk-shipping-prs/references/closing-issues.md#closing-issue-cited-in-the-tree`)
   and what in the tracker does
   (`references/claims-and-process.md#tracker-on-what-cites-a-closing-issue`),
   a sidebar link to it
   (`.claude/skills/java-sdk-shipping-prs/references/closing-issues.md#closing-sidebar-link`),
   and each choice resting on an open issue against the open PRs settling it
   (`references/claims-and-process.md#open-issue-against-open-prs`).

The matrix is each claim class with the members checked, and each closed issue with its asks.

## Check every class of claim in full, in the first round
`sweep-each-claim-class`

- **Rule.** Before the first finding, list the change's claim classes and check every member: each
  name against the tree, citation against the item it cites
  (`references/claims-and-process.md#citation-per-case`), no claim resting on another open PR's
  head (`gh pr view <N> -R dexpace/java-sdk --json state,headRefOid`), statement about `main`'s
  code, quoted command run from the root, script run in each context (a subdirectory, each platform
  branch), body sentence on the final tree, normative sentence
  (`references/claims-and-process.md#normative-sentence-probed`), construct a rule settles
  (`references/claims-and-process.md#tracker-on-what-a-rule-settles`) and edited rule
  (`references/claims-and-process.md#edited-rule-against-its-neighbours`). A class sampled is
  reported unreviewed, never clean.
- **Why.** dexpace/morphic#1143's review took nine rounds, each sampling a class, as a
  misattribution sat unsampled. Whys pinned claims to moving open PRs (dexpace/morphic#1409,
  dexpace/morphic#1425).
- **Probe.** The report gives each class and the members checked; fewer than all is a round still
  open.

## Probe each sentence a change writes in the product spec
`normative-sentence-probed`

- **Rule.** Each sentence a change adds or edits in `docs/product-spec.md`, a requirement's
  *Conformance:* clause and each limit included, is probed in the first round by a test or probe on
  the head, with `main` as control. One no code can show yet is read against every requirement and
  standard it names.
- **Why.** Round three of dexpace/morphic#1940 probed about 105 statements in its normative
  documents and found 13 false, 11 in the documents and 2 in the code, after two rounds of code
  review had passed them, its reviewer finding no recipe for the work (dexpace/morphic#1940).
- **Probe.** The report gives each sentence its probe and both trees' output, for every line this
  lists: `git diff -U0 "$b"...HEAD -- docs/product-spec.md | grep '^+[^+]'`.

## Read a citation against every case the citing text sends to it
`citation-per-case`

- **Rule.** A rule that routes a set of cases to the entries it cites claims each case: check every
  case its scope reaches against the entry it is sent to, not only that the entry exists and reads
  as described. A widened or new scope is read case by case.
- **Why.** A rule widened to a new stage kept citing two entries that hold no case of that stage;
  the citations resolved, so the claim sweep passed it (dexpace/morphic#1441).
- **Probe.** For each case the scope reaches,
  `awk -v pat='<the case>' '/^\040?\040?\040?(\140\140\140|~~~)/{c=!c}!c&&/^#+ /{h=$0} $0 ~ pat {print FNR": "h}' <cited file>`
  prints the entry holding it, which must be the one the citing text sends it to.

## Read an edited rule against those on its acts and constructs
`edited-rule-against-its-neighbours`

- **Rule.** For a change to `.claude/skills` or `CLAUDE.md`, name the acts each edited rule governs
  (commit, push, review) and constructs it names (a keyword, a field, a check), grep both for other
  rules on each, and read each pair for an instruction one gives and the other forbids, keeping the
  best of both where they do. A script finds a pair, not a conflict.
- **Why.** Two rules a PR edited held against the tree, while one gated a push on reading a
  checklist's output and the other on its exit status in one command (dexpace/morphic#1153,
  dexpace/morphic#1160). A search by act missed a rule on the same construct
  (dexpace/morphic#1426).
- **Probe.** The report lists each edited rule, its acts and constructs and the rules read against
  it; a rule with none is a round still open.

## Read each cut against main's words, not only beside the rules it cites
`cut-against-mains-words`

- **Rule.** Where the change shortens or rewords a rule or a `SKILL.md` read-through, as a word cap
  forces, read `git diff --word-diff "$b"...<head> -- '.claude/skills/*.md'` and place each
  removed span: carried into the head's text, or a change of meaning the PR states and wants. A
  span that is neither is a condition the cut dropped.
- **Why.** On dexpace/morphic#1619, a cut fitting a mutation rule within 150 words dropped "a
  timeout" from the runs giving no verdict, so a new clause on crashes read a timeout's expiry as a
  kill. Rounds reading cut lines beside the rules they cite passed it, and the word diff against
  `main` showed it (dexpace/morphic#1619).
- **Probe.** The report lists each removed span beside where it went, or the stated change it
  makes.

## Run each command an edited rule prescribes
`run-prescribed-commands`

- **Rule.** For each command an edited Rule or Probe prescribes, run it on the head from the root,
  each placeholder filled with a real value, then with the hardest it admits, such as a pattern
  holding a backslash, a name holding a bracket, a value holding a plus, a path given as a glob, a
  PR stacked on another, a directory an earlier run left full. Quote each exit status. One that
  cannot run here, like a macOS tool on Linux, is named not run, with the reason.
- **Why.** A rewritten Probe joined two flags its tool refuses together, and passed review on
  reading (dexpace/morphic#1364). Three `git grep` Probes matched nothing, or were refused, on such
  values until they took `-F` (dexpace/morphic#1532).
- **Probe.** The report lists each prescribed command with its exit status.

## Quote the output line holding the fact each edited Probe asks for
`probe-output-holds-its-fact`

- **Rule.** For each edited Probe, name the fact its sentence asks for, such as a time, a count, a
  listed name or a verdict, and quote the line of its command's output, run by
  `references/claims-and-process.md#run-prescribed-commands`, holding that fact. A command whose
  output cannot hold the fact leaves the Probe unrunnable as written, an `issue:` whatever its exit
  status.
- **Why.** A Probe asked for each comment since a tracking issue's last body edit, and named
  `gh issue view <N> --json body`, which exits 0 while no field that command offers holds an edit
  time (dexpace/morphic#2407).
- **Probe.** For a body's last edit time, `gh issue view 475 -R dexpace/java-sdk --json body`
  prints the body alone, and `gh issue view 475 -R dexpace/java-sdk --json 2>&1 | grep -ciE 'edit'`
  prints 0.

## Pass a tool the flags a neighbouring rule passes it
`command-keeps-its-neighbours-flags`

- **Rule.** For each tool a command in an edited rule runs, list the other rules running it
  (`git grep -nF '<tool>' -- .claude/skills CLAUDE.md`) and compare the flags. Each flag a
  neighbour passes for the same reading, such as one lifting a default cutoff, is passed too, or
  the edited rule says why not.
- **Why.** A profiling Probe read a total off its tool's summary without the flag lifting the node
  cutoff that the rule before it passes, and on one profile printed 9.57 s where those stacks held
  10.14 s, as the tool dropped 137 nodes (dexpace/morphic#1667).
- **Probe.** The report lists each edited command beside each neighbour's call of its tool, and each
  flag only one of them passes, with its reason.

## Search the tracker for each construct a rule settles
`tracker-on-what-a-rule-settles`

- **Rule.** For each construct a change's rule decides, run
  `gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "<construct>"`. Each open
  issue on it is closed by the change, cited as left open, or answered with why the change departs
  from it. A limitation the body states is searched on what it names
  (`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#limitation-searched-on-what-it-names`).
- **Why.** A rule keyed a stream on a content lacking a field dexpace/morphic#601 expects on each
  stream, and another rule left dexpace/morphic#630 unnamed. The PR named neither until a later
  revision, and no pass would have looked for them (dexpace/morphic#1167, dexpace/morphic#1170).
- **Probe.** The report lists each construct, the issues its search returned, and what the change
  does about each. Then `references/claims-and-process.md#tracker-on-what-cites-a-closing-issue`.

## Search the tracker for what cites the PR or its closing issues
`tracker-on-what-cites-a-closing-issue`

- **Rule.** For each closing issue (keyword or sidebar link) and the PR's own number, run
  `gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "#<N> in:body"`, and settle
  each open hit as `references/claims-and-process.md#tracker-on-what-a-rule-settles` settles a
  construct's. Run it before judging universal body claims or calling a nearby defect unfiled.
- **Why.** Reviewing dexpace/morphic#1514 (closing dexpace/morphic#1086) called a nearby defect
  unfiled and passed a claim that a loop branch "is reported once", while dexpace/morphic#1566 held
  the defect and dexpace/morphic#1570 contradicted the claim, both citing dexpace/morphic#1086;
  construct searches found them only with their words (dexpace/morphic#1669).
- **Probe.** Also run
  `gh pr list -R dexpace/java-sdk --state open --limit 1000 --search "#<N> in:body"`
  (`references/claims-and-process.md#open-prs-citing-the-change`), listing each number, open hit
  and resolution.

## Also search open PRs that cite the PR or its closing issues
`open-prs-citing-the-change`

- **Rule.** For each closing issue and the PR's own number, run both
  `gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "#<N> in:body"` and
  `gh pr list -R dexpace/java-sdk --state open --limit 1000 --search "#<N> in:body"`. Read each
  open PR's sentence about the change; where it states an interaction, rerun the change's stated
  measurements on the tree merged with that PR, and rank a contradiction an `issue:` naming what
  each merge order owes.
- **Why.** dexpace/morphic#2277 recorded that the issue search returned two issues while the PR
  search returned three open PRs, one of them stating a contradiction without a text conflict.
- **Probe.** Both commands for each number, with each open PR's interaction sentence beside its
  merged-tree check.

## Check a choice resting on an open issue against the open PRs settling it
`open-issue-against-open-prs`

- **Rule.** When a change rests on an open issue, list open PRs whose bodies reference or close it,
  stacked ones included, as `closingIssuesReferences` covers PRs into `main` alone:
  `gh pr list -R dexpace/java-sdk --state open --limit 1000 --search "#<N> in:body" --json number,baseRefName`.
  Read each one's answer before clearing the choice; a disagreement is an `issue:` naming what each
  merge order owes.
- **Why.** dexpace/morphic#1327 kept a version while renaming two keys, citing dexpace/morphic#429
  as open, while dexpace/morphic#1351 closed dexpace/morphic#429 with the rule that such a rename
  moves the version, and the two merged without a conflict (dexpace/morphic#1327,
  dexpace/morphic#1351).
- **Probe.** The search above, for each issue the change cites as open.

## Remove added complexity in the change or name what blocks its removal
`added-complexity-removed-or-blocked`

- **Rule.** A copy, wrapper, seam or other complexity a change adds is removed in that change. A
  follow-up issue justifies keeping it only by naming what blocks removal now (an open issue, a
  report no code returns yet), and the PR body names that blocker beside the issue; a follow-up
  naming none is ranked an `issue:`.
- **Why.** dexpace/morphic#1996 added three helpers and dexpace/morphic#2083 recorded them without
  a blocker; dexpace/morphic#2132 removed one, replaced another with an extracted one and named
  dexpace/morphic#2133 as the third's blocker (dexpace/morphic#2281).
- **Probe.** Inspect `git diff "$b"...HEAD` for added helpers mirroring another layer's
  decision, each beside the body's blocker.

## A gate sentence at a head with no CI run is unverified
`gate-claim-without-a-run`

- **Rule.** A body sentence saying the build passes, at a head with no CI run yet, as before the
  first push or a fix's push, is reported unverified with the commit it names, and read against
  CI's run once a push makes one. Its author runs it before writing it; a review does not rerun the
  gate (`references/rounds.md#ci-is-the-gate`), but may run one module's
  `./gradlew :<module>:test` or one task a sentence's claim turns on, as a probe.
- **Why.** `references/rounds.md#ci-is-the-gate` forbade the run that executing every body
  sentence on the final tree asked for, at a review planned before any push
  (dexpace/morphic#1596).
- **Probe.** `references/rounds.md#gate-run-needs-a-full-sha`'s command at the head, beside the
  commit each such sentence names.
