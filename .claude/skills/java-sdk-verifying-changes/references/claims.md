# Claims against reality

Every sentence in a comment, KDoc, doc, commit or PR body that states behaviour is a claim to
execute, not to read, and to execute outside the case its author measured.

## Check an every, never or only claim at every site it covers
`universal-claims-enumerate-every-site`

- **Rule.** Before a comment, assertion, doc, test name or PR body states an absolute (never,
  always, only, every, no, read by nothing, validated once), enumerate each caller, return path,
  producer, position, route and input class it covers and check each; else scope it or name
  exceptions. A field's doc describes every writer; set increments take
  `references/claims.md#set-claims-diff-the-set`.
- **Why.** "Read by nothing" was written while a file of morphic's read the field, and "never
  reports a spec-level problem" over paths that do (dexpace/morphic#111, dexpace/morphic#190). A
  body's "a change that adds one now fails a test" held for no union whose branches are
  self-contained (dexpace/morphic#1514, dexpace/morphic#1594).
- **Probe.** List the sites mechanically (writers and callers by `git grep -n`, return statements,
  `when` branches) and run one input per site, reading every result and exception.

## Diff the whole set for claims about what a set gains
`set-claims-diff-the-set`

- **Rule.** A sentence fixing a set's members or a change's increment ("grows by X", "adds X",
  "brings X in") claims the whole set without an absolute word. Diff the whole set before and after
  rather than checking only that the named member appears.
- **Why.** At dexpace/morphic#1502's `a73e1f6a7`, "grows by `KotlinEnum`" passed round 1 because
  `KotlinEnum` appeared, while diffing headers showed five added names: `KotlinEnum`,
  `KotlinEnumCompanion`, `KotlinComparable`, `KotlinArray` and `KotlinIterator`
  (dexpace/morphic#1773).
- **Probe.** `LC_ALL=C comm -13` over the sets before and after, each sorted by `LC_ALL=C sort`,
  since `comm` merges by the locale's collation; every printed line matches the claim.

## Run the input a comment, doc or PR body describes before saying what it does
`probe-behaviour-claims-by-running-the-input`

- **Rule.** A comment, test comment, design sentence or PR body saying what an input does (is
  rejected, is dropped, deadlocks, is unreachable, is order-independent) is backed by running that
  literal input, in both orders where order is claimed. Pin the observed value in a test where it
  can drift.
- **Why.** `1XY` was said to map to an undefined range and mapped to `1XX`, a "deadlock" was a
  stack overflow, and an "unreachable" branch was reached through a merge key
  (dexpace/morphic#263, dexpace/morphic#229). Transport comments said header names were validated
  upstream until #140, and `ProxyOptions`' KDoc says `fromConfiguration` sets `bypassAllHosts`
  where it returns `null` (#428).
- **Probe.** For "unreachable", drive the branch from each caller and public entry point; for
  "would fail", run the alternative.

## Check claims about specs, libraries and toolchains at the source
`external-claims-checked-at-source`

- **Rule.** A comment stating what a specification (an RFC, the WHATWG text), a library, the JDK or
  Gradle does is checked against its text or a probe of it, cites the section or the version read,
  and names the component that consumes the input.
- **Why.** Claims from memory were wrong: a YAML library's alias budget never fires on node decode,
  a JSON package still sat behind an experiment flag, and section numbers were wrong
  (dexpace/morphic#480, dexpace/morphic#525). The old bearer-token provider's KDoc said Java saw
  only the two-argument `fetch`, though `sdk-core/api/sdk-core.api` listed a one-argument one (#361).
- **Probe.** Read the dependency's source at the version `gradle/libs.versions.toml` pins, or the
  cited section, or write a one-off test calling it with the cited input.

## Test the reason a comment gives, not only its verdict
`verify-the-stated-reason`

- **Rule.** When a comment credits a guard, call, set or value with a reason (this check
  distinguishes X, the set terminates cycles, the value is incidental), remove the cited thing and
  rerun the cited input. A right verdict with a wrong reason is still a defect.
- **Why.** Comments credited a redundant directory guard and justified a visited set by cycles the
  depth cap already handled (dexpace/morphic#368, dexpace/morphic#193).
- **Probe.** If the input still passes without the guard, the citation is wrong. For a named
  blocker, `git grep` the symbol; for an incidental value, list every branch that reads it.

## Run the real external tool on a planted input before relying on it
`probe-the-real-external-tool`

- **Rule.** When a script or check depends on a linter (detekt, ktlint), `jq`, git output, Gradle
  or a CI action, plant the construct and run the real tool from an unrelated directory as CI runs
  it: clean files, disabled rules, null arrays, colons in paths, CRLF, exported env vars.
- **Why.** Suppression directives naming disabled or unknown linters passed silently, `jq` exited
  0 with a shrunk set, and a setup action's bump printed toolchain warnings in every step
  (dexpace/morphic#367).
- **Probe.** Plant each directive or data shape in a scratch file, run the tool and the check
  against it from a different directory, and compare their verdicts form by form.

## Name every outcome in a function's or option's contract
`doc-names-every-outcome`

- **Rule.** A doc comment names every outcome its branches produce (each failure condition and
  exception, each grade of a strict mode, what happens at the limit) and every input class that
  breaks a guarantee it states.
- **Why.** A lead sentence naming one outcome made live branches read as dead code, and a promise
  of order-independence left out the declaration orders that break it (dexpace/morphic#267,
  dexpace/morphic#269).
- **Probe.** Map each return path, `when` branch and `throw` to a sentence in the comment; an
  unmapped path is a finding. For a guarantee, build the worst-case input and run it.

## Make a doc, comment or PR body's headers, status lines and universals agree with its text
`doc-agrees-with-itself`

- **Rule.** Within one doc, comment, table or PR body, a status line, header, category or universal
  agrees with the rows and sentences beside it and with the invariants the doc defines. After adding
  a row or a rule, re-read its section.
- **Why.** Docs said "not yet implemented" beside rows marked landed, and filed a row that is not
  refused under the refused header (dexpace/morphic#185, dexpace/morphic#246).
- **Probe.** Re-read each header and status line against each row; grep the same input across
  sibling tables and confirm they classify it alike.

## Check claims about scripts, CI and linters against what runs
`tooling-claims-match-the-gate`

- **Rule.** A doc or comment saying what a script, CI step, linter or metric does (what it counts,
  whether it is generated, which modules it reaches) is checked against the code path or a run,
  and a command a doc quotes is copied from the gate step it mirrors and run verbatim.
- **Why.** A README claimed per-package coverage where the script computed one total, and
  documented a formatter command the gate does not run (dexpace/morphic#315).
- **Probe.** Run each quoted command and compare its output with the gate's, the `./gradlew build`
  that `.github/workflows/ci.yml` runs; for an environment claim, print the environment inside a CI
  job.

## Check each verb, ordering word and grammar in a doc comment against the code
`doc-verbs-match-the-body`

- **Rule.** Each verb a doc comment uses (checks, records, caches, reads once, copies) and each
  ordering word (before, above) matches what the body does and how callers use it. A stated grammar
  or type rule gives the exact condition the code accepts.
- **Why.** Comments described memoization the function lacked, a check it left to callers, and a
  grammar with `digits*` where the code requires a digit (dexpace/morphic#266,
  dexpace/morphic#290). The old retry step's KDoc said `Error`s are not caught beside a
  `runCatching`, which catches every `Throwable` (#381).
- **Probe.** Read the comment verb by verb beside the body, list callers for each flow word, and
  test a stated grammar at its boundary input.

## Make every name and cross-reference in a comment or doc resolve to one visible target
`comment-references-resolve`

- **Rule.** Every identifier, test name, field name and cross-reference ("see above") in a comment
  or doc resolves to exactly one existing target visible from where it is read: no function locals
  in KDoc, no declarations the reader's scope cannot see, no tests that do not exist, and
  owner-qualified names where a short one is ambiguous.
- **Why.** Comments named a test that did not exist and used one short name for two fields reaching
  opposite conclusions, and a design doc referenced a type it never defined (dexpace/morphic#365,
  dexpace/morphic#266, dexpace/morphic#3).
- **Probe.** `git grep -nw` each identifier in its module; run each cited test by
  `./gradlew :<module>:test --tests '<FQCN>'`, which fails with `No tests found for given includes`
  when none matches; read each cross-reference's target.

## Build every code sample in a doc under its own rules and check every cited precedent
`doc-code-obeys-own-rules`

- **Rule.** Code examples in READMEs, style guides and design docs compile and run under the flags
  and banned-construct lists the same document mandates, and any code location a doc cites as
  precedent says what the doc claims.
- **Why.** Exemplars that do not compile or use the forms the guide bans teach the wrong thing, and
  a design doc prescribed a package-level mutable registry citing code that says the opposite
  (dexpace/morphic#760, dexpace/morphic#315).
- **Probe.** In a throwaway worktree, put each sample in a test source of its module
  (`<module>/src/test/java` for a Java block) and run
  `./gradlew :<module>:testClasses :<module>:ktlintCheck :<module>:detekt`, since
  `compileTestKotlin` compiles no Java; open each cited file and line and compare.

## Test a safety or neutrality argument in every direction
`prove-safety-arguments-in-every-direction`

- **Rule.** A claim that a refactor is behaviour-neutral, a mismatch fails safely, a rewrite is a
  fixed point or a sort is stable is checked in each direction it can fail: passed over, chosen and
  unknown; equal keys; each gate condition of the source. A derived gate reuses the source's result
  rather than a copied test.
- **Why.** A family chosen over the others was dropped unreported, an unstable sort broke a
  promised stable order, and a copied memo gate dropped a condition (dexpace/morphic#270,
  dexpace/morphic#379).
- **Probe.** Write one case per direction; for neutrality, run the same inputs at the base and the
  head, each in a throwaway worktree, and diff every result, exception and request sent.

## Check 'same', 'distinct' and 'shared' claims on both sides with differing inputs
`claims-that-two-things-agree`

- **Rule.** When a comment says two traversals cover the same set, two code paths behave alike, two
  inputs share a behaviour, two derivations yield distinct results, or several input forms have the
  same effect, check each side separately, on non-fresh destinations and on inputs that differ only
  in what the derivation drops, and cite the code path for each.
- **Why.** Parity checked on one side or on a fresh value hid divergences: a populated destination
  decoded differently, URL templates differing only in punctuation collided, and one of two
  directive spellings said to act alike suppressed nothing (dexpace/morphic#264,
  dexpace/morphic#261).
- **Probe.** Write a two-row probe per claimed equivalence: run both paths on a pre-populated value,
  both input spellings, and a pair of inputs differing only in characters the canonicalisation
  drops; assert the results equal.

## Report in a PR or commit only what was observed
`pr-claims-match-evidence`

- **Rule.** A PR body or commit reports what the final tree showed: a fix it names is in the diff; a
  mutation it cites was planted exactly, once, at the named site, each test's outcome read in its
  JUnit report; "all routes" comes from probing each route; a match count comes with the
  matches read. One site's result is not its mechanism's, and a measured
  figure takes `references/claims.md#figure-names-its-conditions`. Edit a body once `git ls-remote`
  shows its push landed.
- **Why.** Bodies claimed unlanded fixes, "every package green" where none went red, a bite in
  subtests that passed under the mutation (dexpace/morphic#349, dexpace/morphic#135,
  dexpace/morphic#382, dexpace/morphic#379), a body outran a refused commit, and a grep count held
  ordinary text (dexpace/morphic#1210).
- **Probe.** Before pushing, rerun each quoted mutation and probe on the final tree and paste what
  it printed.

## A measured figure names what it was measured under
`figure-names-its-conditions`

- **Rule.** A figure a PR body or commit quotes from a measurement names its budget and method,
  such as a run count, a time budget or a profile's window, the revision each side of it was
  measured at, and a wall-clock figure also its machine, core count and load, so a later check can
  agree or disagree with it.
- **Why.** A body gave a fuzz search's minutes with no machine or load, and another a share of time
  spent minimizing that read 77%, 90% and 84% at budgets of 5, 45 and 90 seconds
  (dexpace/morphic#1382, dexpace/morphic#1385, dexpace/morphic#1607); dexpace/morphic#1940's body
  mixed figures measured against different bases (dexpace/morphic#1918).
- **Probe.** Each figure in the body names those beside it; `uptime` and `nproc`, or
  `sysctl -n hw.ncpu`, give the last two.

## Cite a plant by its literal edit
`cite-a-plant-by-its-edit`

- **Rule.** A test plan or commit citing a plant gives its literal edit, the text before and after
  at a named file and line, so that a reader rebuilds that plant and no other.
- **Why.** "A leading separator planted at the `contentSchema` entry" fit `"_content"` and
  `"content_"`, which stay green, beside the `"_"` that reddens the `Blob` row
  (dexpace/morphic#1538, dexpace/morphic#1518 at `beb3aa08`).
- **Probe.** Rebuild each cited plant from its words alone, and get the verdict cited.

## Hold every behavioural claim in a comment with a test
`comment-claims-held-by-test`

- **Rule.** When a comment says something propagates automatically, that a measurement proves a
  property, that a check deliberately stops at a boundary, or that a known-wrong answer is left in
  place, add a test that fails if that statement stops being true (pin the known-wrong answer in a
  case naming its issue).
- **Why.** Unenforced claims rot silently: widening a check's scope or breaking the described wiring
  leaves every test green, and a benchmark no CI job runs checks nothing (dexpace/morphic#111,
  dexpace/morphic#361). The old auth requirement's `oauthScopes`, documented as a read-only view,
  accepted `add` through a cast (#292).
- **Probe.** For each such comment, make the claim false (drop the wiring, widen the scope, fix the
  known-wrong case) and confirm a test reddens; if the claim rests on a measurement, confirm a CI
  step runs it.
