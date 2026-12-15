# Testing

The angle that attacks each function the change adds or alters with inputs meant to break it, and
each test with defects it should catch. It loads `java-sdk-verifying-changes`. A scratch test or a
probe in the review's worktree is a probe, and a plant goes in a throwaway worktree of its own
(`.claude/skills/java-sdk-verifying-changes/references/mutation.md#plant-in-a-throwaway-worktree`);
a module's whole suite is CI's, bar one module's tests a claim turns on
(`references/claims-and-process.md#gate-claim-without-a-run`).

1. Cross each changed function with the input classes it can meet
   (`references/testing.md#function-by-input-class`), at the edges the code transforms and at each
   bound (`.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md`).
2. Plant defects past the PR's list (`references/testing.md#plant-beyond-the-listed-mutants`), in
   each input class a claim covers (`references/testing.md#plant-each-class-a-claim-covers`), in
   each member a change adds to a set an untouched test or comment claims of
   (`references/testing.md#claim-the-change-widens`), and in each caller of a helper a test holds
   through others (`.claude/skills/java-sdk-verifying-changes/references/mutation.md#plant-a-bypass-in-each-caller`).
   Run the module's tests by `./gradlew :<module>:test --tests '<FQCN>'`, read each kill against its
   plant (`.claude/skills/java-sdk-verifying-changes/references/mutation.md#kill-reaches-the-plant`),
   and run a Python plant without stale bytecode
   (`.claude/skills/java-sdk-verifying-changes/references/mutation.md#python-plant-without-bytecode`).
3. Hold each test the change adds or edits to what its name claims, to the stage it must reach (a
   transport test reaches the server `mockwebserver3` records), to failing when the code is wrong,
   and to an outcome no platform, thread schedule or test order can change.
4. For a check, a lint rule or a Gradle task the change adds, plant what it must catch and what it
   must pass; for one replacing another, take `references/testing.md#replacement-gate`.
5. Where the change adds one predicate at many sites, revert each site alone
   (`references/testing.md#redundant-guard`, `references/testing.md#guard-no-input-observes`), and
   where a test stays green with either of two mechanisms removed, remove both
   (`references/testing.md#two-mechanisms-one-test`).

When the review fixes, each gap becomes a test seen to fail on its planted defect. The matrix is the
function-by-class cells and the mutants planted, killed and judged equivalent, each with its reason.

## Attack each changed function with every input class it can meet
`function-by-input-class`

- **Rule.** Cross each function the change adds or alters with the input classes it can meet:
  empty, one and many; each limit at N-1, N and N+1; duplicates and the opposite order; deep,
  cyclic, wide and aliased shapes; escapes and invalid UTF-8; each callee's exception; an
  interrupted or cancelled call. Run each cell as a probe, or settle it by a reason the
  report names, such as a type ruling the class out. A cell that misbehaves is a correctness
  finding; one the code takes its own path for needs a test failing when it breaks.
- **Why.** Every test corpus missed two defects in dexpace/morphic#1016's moved readers, each shown
  by one minimal input, and rounds sampling cases found what the first should have
  (dexpace/morphic#1402).
- **Probe.** Count the cells, and those a reason settled.

## Plant defects past the ones a PR lists
`plant-beyond-the-listed-mutants`

- **Rule.** Re-plant every mutation the PR lists, from its literal edits
  (`.claude/skills/java-sdk-verifying-changes/references/claims.md#cite-a-plant-by-its-edit`) or, where it
  gives only a count and class, by `.claude/skills/java-sdk-verifying-changes/references/mutation.md#rebuild-lost-plants`,
  then plant your own at each new branch, call and argument the list skips, past each member of a
  limit the change states (`.claude/skills/java-sdk-verifying-changes/references/claims.md#comment-claims-held-by-test`)
  and in each class a claim covers (`references/testing.md#plant-each-class-a-claim-covers`), until
  `.claude/skills/java-sdk-verifying-changes/references/mutation.md#plants-stop-at-a-held-grid`. A listed mutant
  reddening a test shows only that its own site is pinned.
- **Why.** Each mutant dexpace/morphic#1153 listed reddened a test, while dropping an argument its
  new code passed reddened none. On dexpace/morphic#1406, its listed mutants reddened tests too,
  while its new checks fired on text writing no reference.
- **Probe.** The report lists each listed mutant re-planted and each of its own, with the test each
  reddened or none.

## Plant in each input class a claim covers and its table leaves out
`plant-each-class-a-claim-covers`

- **Rule.** For a claim of every or no in a PR body, test name or comment, list the input classes it
  covers beside the rows its test's table holds, and plant a change scoped to each class with no
  row, such as a guard skipping only that class: every listed plant can redden while the claim
  fails for a class the table omits.
- **Why.** A body said a change adding a report on a union's branch over a loop now fails a test,
  while its table held a union only beside other keywords; a plant skipping two kinds of union drew
  the report and passed (dexpace/morphic#1514, dexpace/morphic#1594).
- **Probe.** Each class with no row names its plant and the test that reddened.

## Hold untouched tests and doc comments to a member added to their set
`claim-the-change-widens`

- **Rule.** Where a change adds a member to a set (such as a method on a type), hold each test name
  and doc comment on the set claiming something of every member, even untouched ones: plant in the
  new member a defect the claim covers (`references/testing.md#plant-each-class-a-claim-covers`)
  and watch a test redden.
- **Why.** dexpace/morphic#1354 added two methods to a type documented as safe for concurrent use,
  and its first round, holding only tests it edited, never met the test asking every method that,
  which asked neither: an unsynchronized build behind them passed the race detector until it asked
  both (dexpace/morphic#1623, dexpace/morphic#1354).
- **Probe.** For the set's module,
  `git grep -niE '^ *fun .*[^[:alnum:]](every|each|all|any|never|only|always)[^[:alnum:]]' -- '<module>/src/test'`
  and `git grep -niE 'thread-safe|safe for concurrent|every (field|member|method)' -- '<module>/src/main'`
  list candidates.

## Revert each rewritten site, and delete a guard no outcome needs
`redundant-guard`

- **Rule.** When a PR adds one predicate at many sites, revert each site alone.
  For any guard whose revert or mutant survives, ask whether removing it changes an outcome, the
  consumer it falls through to included. Where one changes, even in the function's result before a
  later stage masks it, keep the guard, pinned directly. Where none can, a second consumer already
  makes the check: delete the guard as
  `.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#unreachable-branch-deleted-not-covered`
  says, and let a test reaching the branch fail if that consumer changes.
- **Why.** A choke point covered five survivors and a function's own grammar one
  (dexpace/morphic#1066, dexpace/morphic#1140). A null check before a null-safe getter had nothing
  to pin, while the same check beside it kept a test from crashing (dexpace/morphic#742,
  dexpace/morphic#1189).
- **Probe.** Each reverted site's reddened test, or what its guard changes.

## Keep an unobserved guard that mirrors delivery or defends an unsent input class
`guard-no-input-observes`

- **Rule.** A guard whose removal no input observes stays, with a comment at its line saying why
  (`references/rounds.md#oddity-needs-a-comment`), where it holds a consumer to the predicate
  another consumer delivers by, or keeps a function right over an input class no caller sends yet,
  which a direct call pins.
- **Why.** On dexpace/morphic#1689, forcing a guard open changed no output, but deleting it leaves
  consumption on one predicate and delivery on two, so a drift between them drops a value silently.
  On dexpace/morphic#1688, a function over no branches would say every value a document writes
  (dexpace/morphic#1692).
- **Probe.** `git grep -nF '<predicate>('` for another reader gating the same data by it, and a
  direct call with the input class no caller sends.

## A test that two mechanisms each keep green proves neither
`two-mechanisms-one-test`

- **Rule.** When a test survives removing one mechanism and separately survives removing another,
  plant the pair. Where each has an input only it decides, plant that input and say in the test's
  doc which test holds each mechanism alone. Where neither has one,
  `references/testing.md#redundant-guard` decides: keep the one the code needs, and name the pair's
  plant in the comment on it.
- **Why.** A test survived removing a recorded hint, and separately survived restoring the old
  guess; only both removed turned it red (dexpace/morphic#553). For two guards no input separates,
  the two rules asked opposite things (dexpace/morphic#1610).
- **Probe.** For each mechanism, the input only it decides, or the reason none exists.

## A cheaper replacement must catch what the tool honours
`replacement-gate`

- **Rule.** Before accepting a grep or script in place of a linter, plant every spelling the tool
  honours, and require the new check to refuse a superset of what the old gate refused.
- **Why.** A grep for suppression comments missed spellings the linter it replaced honours
  (dexpace/morphic#836).
- **Probe.** Take each spelling the pinned detekt-api's `isSuppressedBy` accepts, under `@Suppress`
  and `@SuppressWarnings`: the rule's id, `all`, `All`, `ALL`, its rule set, `<RuleSet>.<Rule>`,
  `<RuleSet>:<Rule>`, each alias, each after a `detekt.` or `detekt:` prefix, any case, quoted or in
  a raw string, in any argument, on each enclosing annotated element and the file. Plant each on a
  breach in a module detekt runs on
  (`.claude/skills/java-sdk-checking-style/references/departures.md#detekt-skipped-modules-reviewed`
  names those it skips), beside one
  bare breach: `./gradlew :<module>:detekt` reports only the bare one, and the new check refuses
  every plant.
