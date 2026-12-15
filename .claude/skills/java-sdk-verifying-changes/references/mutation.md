# Planting defects

Plant a defect in a throwaway worktree, run the real test command there, and read its output
yourself. These rules are the ways that reading still lies.

## Plant every temporary edit in a throwaway worktree
`plant-in-a-throwaway-worktree`

- **Rule.** Plant a mutant, instrumentation or a measurement switch in a detached worktree, never in
  the tree you work in: `git add` new files, then
  `git worktree add --detach <dir> $(git stash create)`, which holds uncommitted work without
  touching the stash list. Restore with `git -C <dir> reset -q --hard && git -C <dir> clean -qfd`,
  which undoes a `git mv` too, then `git worktree remove --force` it. Run Python with
  `PYTHONDONTWRITEBYTECODE=1`.
- **Why.** Restores in the working tree failed: a backup from the wrong copy (dexpace/morphic#591),
  one backup shared by two same-named files (dexpace/morphic#566), a full disk
  (dexpace/morphic#1141, dexpace/morphic#1143), bytecode outliving a same-size Python mutant
  (dexpace/morphic#1143), and a `git mv` plant surviving `checkout` (dexpace/morphic#1541).
- **Probe.** `git status --short` in your own tree lists only your changes, and
  `git worktree list` no longer names the throwaway.

## Plant in an unpacked copy where the repository must stay unwritten
`plant-in-an-unpacked-copy`

- **Rule.** `git worktree add` writes metadata into the repository. Where that is ruled out, unpack
  a copy with `git archive <head> | tar -x -C <dir>`, then `git init`, `git add -A` and a commit
  there, since `git init` alone leaves `status` and `diff HEAD` nothing to compare. The copy holds
  no history, so it serves a plant alone; a review reading the branch's commits takes the clone,
  made with `git clone -n`, that
  `.claude/skills/java-sdk-reviewing-prs/references/rounds.md#review-without-origin` names.
- **Why.** Reviews improvised this, and one wrote the metadata its round had ruled out
  (dexpace/morphic#1233, dexpace/morphic#1235, dexpace/morphic#1238). In a copy, the subject check
  read only the copy's own commit, and the merge of `main` refused unrelated histories
  (dexpace/morphic#1537).
- **Probe.** Plant a line in the copy: `status` names one file.

## Check the tree holds one mutant before reading its verdict
`one-mutant-per-verdict`

- **Rule.** Before reading a mutant's verdict, check that the tree holds that mutant and nothing
  else: `git -C <dir> status --short` names only its file, and `git -C <dir> diff HEAD` shows its
  one change to a tracked file, since `git diff` alone hides a staged or untracked plant. A loop
  planting several runs the check every round and reads no verdict past a failed one. A plant
  removing a call removes the call: one discarding its result or exception still runs it.
- **Why.** A plant loop restored from a path it never wrote, so six mutants stacked, each reading as
  a kill, and every verdict after the first was void (dexpace/morphic#1153). A plant ignoring a
  call's error left the call running, and read as a hole in a PR's central claim
  (dexpace/morphic#1233).

## Give each plant run at the same time a copy of its own
`one-copy-per-concurrent-plant`

- **Rule.** Plants run at the same time each take a worktree or unpacked copy of their own.
  `references/mutation.md#one-mutant-per-verdict`'s check holds only in a copy no other worker
  writes: another worker can plant after it passes, and one worker's restore wipes another's plant
  mid-run.
- **Why.** In a scratch module, worker A checked its one plant, worker B planted in another file,
  and A's run failed both workers' tests (dexpace/morphic#2362).
- **Probe.** Plant in two files of one copy and run both tests: each fails, though the first plant's
  check named one file.

## Read a kill in the output, never in the exit status
`read-the-kill-in-the-output`

- **Rule.** A mutant is killed only where the output names a failing test (Gradle's
  `<Class> > <test> FAILED`, or unittest's `FAIL:` or `ERROR:`) and the mutant compiled. A compile
  error (an `e:` line), `No tests found for given includes`, a task failing before the test task
  ran, `Ran 0 tests`, an `ERROR` naming `unittest.loader._FailedTest`, and a run an outer `timeout`
  ended (exit 124 or 137) are no verdict. Adjust a mutant until it compiles.
- **Why.** Unused variables and imports turned the mutants into build failures, read as "not
  caught" (dexpace/morphic#321, dexpace/morphic#322) and as "killed" with no failure listed
  (dexpace/morphic#1100); a `timeout` on a hanging test exited 124, printing no failure
  (dexpace/morphic#1585).
- **Probe.** Plant `Thread.sleep(60_000)` in a test of `<FQCN>`:
  `timeout 5 ./gradlew :<module>:test --tests '<FQCN>' --rerun; echo $?` prints 124 and names no
  test.

## A kill counts only from a test that reaches the plant
`kill-reaches-the-plant`

- **Rule.** A mutant reported killed by a test that cannot reach the planted line is no verdict
  until it reproduces, on a machine with free disk, by a test that does.
- **Why.** A mutant in `readStability` was reported killed by a test reading no stability while the
  disk sat near full; rerun with the disk free, a stability test killed it (dexpace/morphic#1229).
- **Probe.** Rerun the killing test alone on the mutant and on the clean tree, by
  `./gradlew :<module>:test --tests '<FQCN>.<method>'`: it fails on the first and passes on the
  second.

## Run a planted Python file without its cached bytecode
`python-plant-without-bytecode`

- **Rule.** Run the tests of a planted Python file with `python3.14 -B`, from a copy holding no
  `__pycache__`, beside the unplanted copy's run (`references/mutation.md#mutation-controls`).
  CPython keeps a cached `.pyc` while the source's recorded size and modification second match, so
  a plant the size of the last one, written within that second, is never read, and the run reports
  the last plant's verdict.
- **Why.** In a review of dexpace/morphic#1522, a plant the skills lint's tests kill read as
  surviving until rerun with `-B`, which writes no `.pyc` for the next plant
  (dexpace/morphic#1522 at `29372a248`).
- **Probe.** In an empty directory, write `X = 1`, then `X = 2`, to module `m` within one second,
  running `python3.14 -c 'import m; print(m.X)'` after each: without `-B` both print 1, and so does
  `-B` while the first run's `__pycache__` remains.

## Plant a bypass in each caller of a helper a test holds
`plant-a-bypass-in-each-caller`

- **Rule.** For a test holding a property of a helper several callers share, list the callers
  (`git grep -nF '<helper>(' -- <module>`), and in each the test does not run through, plant a
  bypass doing the helper's work without the property. A test fails for each, or that caller's
  property is unheld; a plant inside the helper holds only the callers the test runs through.
- **Why.** A test held a helper's sorted range over a map through one caller alone: another caller
  ranging the map itself passed every test, while 20 runs gave its diagnostics 5 orders
  (dexpace/morphic#1644).
- **Probe.** Each bypass beside the suite's result, and a run showing the bypass reaches the
  output.

## A plant a run's schedule decides needs a measured kill rate
`kill-rate-for-a-scheduled-detector`

- **Rule.** A plant a concurrent test catches only under one interleaving, such as a removed lock,
  is caught or missed by the schedule, so one run is no verdict. Run the test at least 10 times,
  each with `--rerun`, and report the rate. A plant caught in fewer than every run moves to a path
  more tests take, or its rate is the result.
- **Why.** A race planted in one function was reported in 3 of 14 runs, one on a path many tests
  take in 5 of 5 (dexpace/morphic#1438).
- **Probe.** Read from the output:
  `for i in $(seq 10); do ./gradlew :<module>:test --tests '<FQCN>' --rerun 2>&1 | grep ' > .* FAILED' >/dev/null && echo killed; done | grep -c killed`;
  a `<FQCN>` matching no test counts 0.

## Rebuild a plant set nobody kept, rather than carrying its result over
`rebuild-lost-plants`

- **Rule.** Where a PR body cites plants only by count and class, and the script that made them is
  gone, rebuild a set from the conditions the change adds when a merge or a review asks for them
  again, and run it once before merge, even after a merge that touched only comments: a count
  carries nothing over.
- **Why.** A body cited 70 plants by class and the repository held none; a set rebuilt from the diff
  found a check no test held, which none of them had planted (dexpace/morphic#1191,
  dexpace/morphic#1216).
- **Probe.** Run
  `git grep -lF '<condition the change adds>' <head> -- '*.py' '*.sh' '*.txt' '*.patch' '*.diff' ':!<file the condition is in>'`
  to show whether a set survives; the report lists each condition the diff adds beside its plant.

## Rerun only the plants a merge or commit can have changed
`verdict-outlives-unchanged-files`

- **Rule.** A plant at hand keeps its verdict across a merge or commit changing neither the file it
  mutates, the test that killed it, the fixtures it reads nor what lies between them. Rerun the
  rest, and name each verdict's revision in the body. A set nobody kept has no verdicts
  (`references/mutation.md#rebuild-lost-plants`).
- **Why.** A merge that changed no generated output left 79 plants at 100 to 170 s each, about 3.5 hours,
  where a diff left 23 (dexpace/morphic#1191, dexpace/morphic#1216). A diff of production files
  alone misses a merge removing the test that held a kill.
- **Probe.** For each verdict carried over,
  `git diff --stat <revision of the verdict> <head> -- <paths>`, over those four, prints nothing, and
  `git ls-files --error-unmatch -- <paths>` exits 0 at the head, lest a path matching nothing pass.

## Require a clean baseline and a control that must survive
`mutation-controls`

- **Rule.** Run the test command on the clean worktree first, with `--rerun` so a cached result
  cannot stand in: it passes and runs a test. Run it bare, since a pipe or `;` hands back another
  command's status. Include a no-op control (a changed comment) that must survive. Keep probe
  programs outside the source sets.
- **Why.** A quoting slip made the test command match no packages, so every mutant read as killed,
  and a stray probe program in the worktree killed every mutant through an architecture test
  (dexpace/morphic#591); a run piped into `cat` exited 0 past a failing test (dexpace/morphic#1143).
- **Probe.** On the clean tree, `./gradlew :<module>:test --tests '<FQCN>' --rerun` exits 0, and
  `<module>/build/test-results/test/TEST-<FQCN>.xml` reports `tests` above 0 and `failures="0"`;
  the control's run does too.

## A survivor of one module is not yet a gap
`mutation-survivor-scope`

- **Rule.** Before calling a survivor untested, run it over every module's tests and ask whether
  anything can observe it. An unobservable mutant is equivalent
  (`references/mutation.md#equivalent-means-every-input`). An arm's removal alone does not make it
  so: plant a changed result too.
- **Why.** Two of three "untested" survivors were killed in another package, and the third was
  equivalent (dexpace/morphic#825). Two arms recorded equivalent by removal alone had results a
  test saw (dexpace/morphic#1233).
- **Probe.** `./gradlew test --continue` on the mutant runs every module's tests past a failing
  one; each failure it lists names a module that observes the plant.

## Show a plant fires before reading its survival
`a-survivor-needs-a-plant-that-fires`

- **Rule.** Before reading a survivor as untested or equivalent, show the plant changes what it aims
  at: under the same condition, plant a failure any test reaching it must show, such as
  `if (<condition>) error("reached")` or a `raise`, and watch a test fail of it. A plant that never
  fires is no mutant, and its survival says nothing.
- **Why.** A plant meant to break a parameter's content tested `kinds[i-1]`, where the parameter sat
  at `kinds[i-2]`: it survived, and so did the same condition with a crash (dexpace/morphic#1538,
  dexpace/morphic#1518 at `beb3aa08`).
- **Probe.** Each survivor the report lists names the failing plant that fired at its condition.

## Equivalence is a claim about every input
`equivalent-means-every-input`

- **Rule.** Record a survivor as equivalent only with the reason no input can observe it. A green
  suite answers for the inputs it holds, so first run inputs across the construct's domain, in both
  orders where order could matter, and diff a build holding the mutant against a clean one. A
  mutant moving only a cost is observed.
- **Why.** A guard's removal passed every test and was recorded as equivalent, while
  `{allOf: [{format: int32}, {type: integer}]}` then produced `any` and the swapped order
  `integer` (dexpace/morphic#1254, dexpace/morphic#1269). Another's changed no output and made
  validation quadratic (dexpace/morphic#2384).
- **Probe.** Each equivalent the report lists states its reason, and names the inputs swept beside
  the diff that came back empty.

## A kill by a crash hides whether the pinning test pins
`mutation-crash-kill`

- **Rule.** When a mutant drops part of a key or identity, keep the data the reporting code reads
  and change only what is looked up. Then run the test written for that property alone, and read
  that it failed on its assertion, not on an exception thrown before it.
- **Why.** A nil field crashed the test run, so the test written for exactly that property never
  reported (dexpace/morphic#737). A kill can also come from parallel tests sharing a fixture rather
  than from the guard (dexpace/morphic#805).
- **Probe.** Read which test failed and why in its report, not only that the run failed.

## Mutate each arm, each overwrite and each early return
`mutation-per-arm`

- **Rule.** For a disjunction, mutate each arm on its own. For a loop that folds a flag over
  siblings, plant an overwrite (`x = f()`) and an early return, and order the fixture with the
  flagged sibling first and a clean one after it, at every level the loop runs.
- **Why.** The arm where normalisation differed had no test (dexpace/morphic#731). Four
  OR-accumulator mutants survived 100% coverage because every fixture had one sibling
  (dexpace/morphic#814).
- **Probe.** The report lists each arm and each loop plant beside the test that reddened under it.

## Stop planting a check once each form, route and limit holds
`plants-stop-at-a-held-grid`

- **Rule.** Plants across a check's forms, routes and limits may stop once every form and route has
  a plant a test holds, each form only one branch reads has its own, and each limit stated in its
  comments or PR has a plant widening the check past it, one per member the limit names
  (`references/claims.md#comment-claims-held-by-test`). A cell past that is reported unplanted with
  its reason, not ranked.
- **Why.** A fixture of 109 planted lines left its reviews no rule for enough, so one spent a pass
  on plants its author called possibly contrived, while a commit titled for what its check cannot
  see held only some of its stated limits (dexpace/morphic#1447, dexpace/morphic#1563,
  dexpace/morphic#1593).
- **Probe.** The report lists each form, route and limit beside the plant holding it, and each
  unplanted cell beside its reason.

## A guard moved to N callers needs N tests
`split-guard-per-site`

- **Rule.** When a refactor moves a check from a choke point to its callers, keep a choke point, or
  plant the dropped check at every caller and add a test wherever one survives. An effect turned
  into a return value is the same move.
- **Why.** Two of six copied checks survived every test; the shared guard had been tested through
  one site (dexpace/morphic#1088, dexpace/morphic#1140).
- **Probe.** `git grep -nF '<check>'` lists each caller now holding it; dropping it at each caller
  alone reddens a test.

## Mutate each table entry before tidying shared fixtures
`table-entry-before-tidying`

- **Rule.** Before cleaning up fixtures that a classification table (an ID class, a field kind)
  reads, give each entry its own case that plants a misclassification, and prove each plant fails
  exactly that case.
- **Why.** An entry can be guarded only by accident: an unrelated fixture that happened to fail.
  Tidying the fixture removes the guard without any test noticing (dexpace/morphic#544).
- **Probe.** Each entry's plant, run alone, fails the case named for that entry and no other.

## Plant a mismatched pair where one value widens to a set
`mismatched-pair-after-widening`

- **Rule.** When a change widens one value to a set, such as a parameter to the parameters, list the
  checks that read the old value, plant an input where they now read different members, and run it
  on `main` and the head: two checks that compared one value need no longer agree.
- **Why.** dexpace/morphic#1199 widened an architecture-test check from a helper's first parameter
  to all of them, and an input whose members differed passed on the head where `main` reported it,
  while all 75 plants, each a matched pair, reddened (dexpace/morphic#1199).
- **Probe.** The mismatched input's verdict on both builds, side by side.
