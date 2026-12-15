# Sweep every site the change touches

A defect is a property of its mechanism: sweep every site of it and every sentence that describes
it.

## Fix the mechanism at every site that runs it
`sweep-every-site-of-the-mechanism`

- **Rule.** When a change fixes a defect, adds a guard or closes an issue, or a review finds a
  defect, name the mechanism, grep every site that runs it and every writer of the field it
  governs, and probe each kind of input it can meet. Fix each site, or state the uncovered one in
  code and in the PR body. An issue's own site list is a claim, not the scope.
- **Why.** A collision fix left the same collision in a sibling position, grids built from an
  issue's shapes passed while a variant failed, and a per-site revert showed most call sites
  untested (dexpace/morphic#157, dexpace/morphic#101, dexpace/morphic#808, dexpace/morphic#542); a
  review's fix missed a second file (dexpace/morphic#1143).
- **Probe.** For each hit of the mechanism's grep, show the fix or plant the reproducer and watch
  it go red.

## Fix the state at the type that owns it, not where the defect surfaced
`fix-at-the-invariants-owner`

- **Rule.** When a defect comes from state a type owns, fix that type, so every reader through its
  accessors inherits the fix, rather than guard the call where the failure fired. Say in the PR
  body why each alternative loses, and hold the correctness argument with tests through each
  reader, with a `main` control that fails.
- **Why.** A null check where a crash fired would have left a type claiming every resolved
  coordinate has a node, and another reader would have turned the crash into a false
  internal-invariant error; the type gained a state for nodes still being built instead
  (dexpace/morphic#564, dexpace/morphic#749).
- **Probe.** `git grep` each reader of the state's accessors and fields; the fix changes what every
  one of them reads, not one call site.

## Retarget everything naming a renamed, moved, deleted or replaced symbol or mechanism
`sweep-old-name-after-rename-or-delete`

- **Rule.** When a change renames, moves, deletes or replaces a function, type, table or mechanism,
  rewrite in the same change every KDoc, test name, `docs/` page, keep rule, service file and skill
  that names the old symbol or describes the old mechanism, each found as
  `references/sweep-every-site.md#old-name-grepped-as-a-substring` says.
- **Why.** Comments pointed at deleted functions, removed receivers and replaced resolvers, sending
  readers to code that no longer exists (dexpace/morphic#195, dexpace/morphic#834).
- **Probe.** For each name the diff removes, that rule's grep over the whole final tree leaves no
  hit naming the removed declaration. A design-stated move takes
  `references/sweep-every-site.md#sweep-a-design-stated-move`.

## Grep an old name as a substring, and read each hit for what it names
`old-name-grepped-as-a-substring`

- **Rule.** Grep each old name as a plain substring, `git grep -nF '<old>'`, not a whole word, so
  a name embedding it matches, and a renamed term with its article ("a interceptor").
  A hit counts only where it means the removed declaration: where a surviving symbol shares or
  contains the old name, grep the qualified spelling (`step.retry.RetryStep`) too, and read the
  prose around each hit.
- **Why.** KDoc still names the recovery-aware `RetryStep` #208 renamed `RetryRecovery`, beside
  the `http.pipeline.steps` one it kept (#408).
- **Probe.** At `b88e042`, #208's merge, `git grep -n -F RetryStep b88e042 | wc -l` prints 259,
  `-w` in place of `-F` prints 50, dropping each line naming it only inside another name, as
  `RetryStepTest` or `DefaultRetryStep`, and
  `git grep -n -F step.retry.RetryStep b88e042 | wc -l` prints 5.

## Sweep the spellings of a declaration a design document moves
`sweep-a-design-stated-move`

- **Rule.** A move a design document states counts as a move though the diff removes no name. List
  each moved declaration's spellings in other units, qualified by the unit it left
  (`git grep -nE '(^|[^A-Za-z0-9_])<old unit>\.(<names>)'`) and unqualified in another unit's sample
  or signature (`git grep -nE '[(:<[:space:]](<names>)[<(,)]' -- docs`), and read each hit against
  the new placement.
- **Why.** A design moved runtime types to a new package while `docs/` kept 9 spellings qualified
  by the old one and 4 unqualified signatures, with 0 hits in the diff (dexpace/morphic#1737,
  dexpace/morphic#1747).
- **Probe.** Both greps, run over the tree the design applies to, list each hit; a hit read against
  the new placement that still names the old one is a finding.

## Rewrite every comment a behaviour change makes false
`sweep-comments-a-behaviour-change-falsifies`

- **Rule.** A change to what code does (an effect turned into a return value, a new refusal or
  exception, a new caller, a retired premise) sweeps its module for comments stating the old
  behaviour, above all those saying only, never, the single, records or reports. Re-check each
  precondition a doc comment states against every call site, new ones included.
- **Why.** Converted functions still said they "record" diagnostics they now return, and "the single
  append point" survived the change that made it false (dexpace/morphic#198, dexpace/morphic#213);
  two examples quoting dexpace/morphic#1309's input outlived its fix, matching none of those words
  (dexpace/morphic#1642).
- **Probe.** `git grep -niE 'only|never|single|the one|records|reports'` in the touched modules, and
  `git grep -nF '<input>'` over the tree for each input whose result changed; read each hit against
  the new code; list callers for each precondition.

## Sweep tree and doc code blocks for a field's or value's old meaning
`sweep-prose-a-meaning-change-falsifies`

- **Rule.** A change to what a field or a value means falsifies sentences stating the old meaning,
  in any module and in `docs/`, the changed document's own code blocks included, which need none of
  the words `references/sweep-every-site.md#sweep-comments-a-behaviour-change-falsifies` greps for.
  Grep the whole tree for the old meaning's words, the field's name among them, in sentence
  order.
- **Why.** A field was made to name the patched document rather than the overlay, and three
  sentences crediting the overlay outlived several review rounds, one in a doc outside the touched
  packages (dexpace/morphic#1370, dexpace/morphic#1680). An amended lookup kept its old comparison
  in its document's own code block (dexpace/morphic#2241, dexpace/morphic#2305).
- **Probe.** `git grep -niE '<words of the old meaning, in sentence order>' -- .` over the whole tree;
  read each hit's sentence against the new meaning.

## Update the normative doc a change makes untrue, in the same change
`update-normative-docs-in-same-change`

- **Rule.** When a change ships a behaviour, module, gate step or capability, update in the same
  change each `docs/` row, matrix cell, README section or status line that describes it, beside
  the requirement `CLAUDE.md`'s "The spec is in charge" has it amend, and re-check every clause of
  that row, not only the one the fix named.
- **Why.** When the docs lag the code (a missing warning, an unnamed key, "not yet implemented"
  beside landed rows, a matrix cell denying a capability the PR enabled), contributors build
  against a false spec (dexpace/morphic#310, dexpace/morphic#345, dexpace/morphic#352).
- **Probe.** For each new behaviour, module or step, `git grep` `docs/`, `README.md` and `CLAUDE.md`
  for a neighbour and confirm the new one sits beside it. A widened check takes
  `references/sweep-every-site.md#widened-reach-sweeps-the-docs`.

## Sweep every summary when a change widens an existing check
`widened-reach-sweeps-the-docs`

- **Rule.** A change that widens what an existing check, step or guard covers sweeps every summary
  of its old reach, not only its own doc comment. Grep `docs/`, `README.md`, `CLAUDE.md`,
  `.claude/skills` and KDoc for each sentence naming the check (backticked or bold), and read each
  hit against the new reach.
- **Why.** A widened check kept three summaries, in the README, an architecture doc and the check's
  own package comment, stating its old reach across four review rounds (dexpace/morphic#1759,
  dexpace/morphic#1764).
- **Probe.** `git grep -nE '<name of the check>' -- docs README.md CLAUDE.md .claude/skills '*.kt'` lists each
  summary; read each against the new reach.
