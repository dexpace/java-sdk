# design-r5 — testing angle

Documents: the design and both ledgers under `docs/superpowers/specs/`, base `a204323`, round start `344b327` (round 4
started at `e2bddca`). Others committed `eb9c06e` … `c1f2bce` during this round; all my edits are in those commits (checked
by grep at `c1f2bce`). Skills loaded: `java-sdk-reviewing-prs/references/testing.md`; `java-sdk-verifying-changes`
SKILL.md and all six references. Probe copies (plain `cp -a` of round 4's `a204323` clone, scratch tests removed, so no
worktree metadata in the repository; `git worktree list` there names only the main tree):
`probes/testing-r5/repo` (reproductions), `probes/testing-r5/lin` (Lincheck under Kover), `probes/testing-r5/model`
(B.20's model with new plants), `probes/testing-r5/emptyhost`, `probes/testing-r5/corpus`.

## (3) Reproductions run at `a204323` (cap 15; all 15 reproduce)

`./gradlew --offline :sdk-core:test --tests 'org.dexpace.sdk.core.repro.R5ReproTest' --rerun -i` → `14 tests completed,
14 failed`, each `R5ReproTest > … FAILED` read in the output; `R5Repro487Test` alone in its own run (`1 failed`). Test
executor `/usr/lib/jvm/java-8-openjdk-amd64/bin/java` (8u514). Each check encodes the fixed behaviour, so FAILED = reproduces.

| Issue | Printed at `a204323` | Proof cell |
|---|---|---|
| #236 | `sends=2 sleeps=[PT1H] outcome=200` | recorded |
| #248 | `sends=1 surfaced=InterruptedIOException: timeout flagAfter=true` | recorded |
| #249 | `sendsAlone=3 sendsAsCause=3` | recorded |
| #254 | `replayableIsSame=false wire=5 originalSnapshot=0` | recorded |
| #257 | `closeReturnedWithin1s=false closerState=WAITING` | recorded |
| #258 | `deliveredWithin1s=false … afterRelease=ServerSentEvent(… data=[a] …)` | recorded |
| #262 | `startAttrs=[http.request.method, url.full] spanCalls=[end]` | recorded |
| #265 | `sends=2 outcome=404` | recorded |
| #284 | `forever=ArithmeticException: long overflow closes=0; predicate: attempts=2 surfaced=IllegalStateException … suppressed=[]` | recorded |
| #285 | `withInstrumentationStep=future(failedWith=StackOverflowError) withoutIt=thrown(StackOverflowError)` | recorded; "unverified" note removed |
| #302 | `internBefore=76 internAfter=1076` | recorded |
| #314 | `imfFixdate=PT1M rfc850=null asctime=null` | recorded |
| #316 | `sends=2 scheduledDelaysMs=[1000] outcome=200` | recorded |
| #318 | `sends=1 surfaced=ConnectException: refused` | recorded |
| #487 | `existedBefore=false sends=2 schedulerHoldsSentinel=true` | recorded |

§B.19 gains the fourth clone's sentence and "the other reproductions" became "more of the reproductions". Not run (cap):
#252, #263, #107, #243, #260, #270, #271, #279, #297, #312.

## Matrix

### (1) The two sweep tests

| Check | `CallStateInterleavingTest` (§10.9) | `UrlCorpusTest` (§10.5) |
|---|---|---|
| Row source stated | ok: Source column per row; scenarios = §B.20's | ok: RFC 3986 §3.2 grammar + every hostile class; seven roots; tokens per row |
| Control (plant → rows) | ok per row; **F2**: three clauses had no plant | ok: §10.6's rows name the corpus rows each plant fails |
| Control measured where | B.20's model (18 plants) + Lincheck on one plant; F2's three now measured in the model | M15's prototype; the security angle's prototype ran all 13 corpus plants this round (each kills, incl. the 3 M15 lacked) |
| Builder reruns control in tree | ok ("each fails, on that task, under its plant") | ok (§10.6 intro: throwaway worktree per verdict) |
| Where the verdict is recorded | **F3** missing → fixed | **F3** missing → fixed |
| Toolchain stated | was wrong (`test` task, Kover agent): probed and **found independently; already fixed by another angle** (`eb9c06e`), my probe agrees | ok: JDK 8 `test` + `testOnJdk21` (`\` rows only on 8) |
| Can fail | under Kover no (probed); own task yes (probed) | yes, except the SD-40 empty-host clause: **F1** |
| Heading/name claims what it does | **F5** ("every interleaving" for a bounded exploration) → fixed | ok |

### (2) Rules changed in round 4: a test with a one-sided plant

| Rule (round-4 hunk) | Test | One-sided plant | Result |
|---|---|---|---|
| SD-18 (1) + SD-33 engine interrupt check | `EngineTest` / contract cancel row | per site (stage; fast path 1) | ok |
| SD-25 (6) register then re-read | §10.6 leaf-entry race; §10.9 row | leaf side | ok |
| SD-25 (7) check after arming | §10.9 timer row | leaf side | ok (B.20 NO_SELF_CHECK) |
| SD-26 rejected `schedule` goes on | §10.9 resume-once row | leaf side | ok (B.20) |
| SD-27 hooks live until next attempt | §10.9 hook row | DROP_ON_FAILURE | ok; attempt-abort clause had none → **F2** |
| SD-27 sync flag / cancel | §10.9 flag row | NO_FLAG_RESTORE | "another cancel leaves it clear" had none → **F2** |
| SD-27/51 fork registration | §10.9 fork row; §10.6 ForkTest | owner check only in §10.9 | cancelled arm → **F2** |
| SD-31 `Proxy-Authorization` interceptor | §10.3 row | per builder; plain-proxy route | ok; `requiresTunnel()` arm alone: suggestion |
| SD-31 null JDK body read as empty | §10.3 CONNECT 407 row | adapter | ok; abort-hook and late-close readers: suggestion (no outcome differs) |
| SD-40 ASCII letters / fold meets only ASCII | corpus (a) | scan dropped + fold | ok (equivalent with scan kept, stated) |
| SD-40 empty host decides two `@` | none | none ("takes no plant") | **F1** |
| SD-41 no-authority = authority null/empty | corpus (d) | sentinel on empty host | ok |
| SD-43 Auth via SD-40 | §10.5 lookalike | Auth alone | ok |
| SD-70 `redactUrlValue` scheme-relative | corpus (c) | two plants | ok |
| §6.2 rejection unwind MDC, §6.8 `-75`/`-77`, §6.9 503 | named rows | implied by the row's assertion | ok (suggestion: list the plant) |
| §10.8 REDIR-29/RETRY-50 by count | review count | n/a | limit stated; suggestion |
| §11 pinned-thread listener | kit self-test (known-bad sample) | ok | ok; reach excludes `sdk-core`'s own `testOnJdk21`: suggestion |

### (4) What moved, convergence

| Row | Verdict |
|---|---|
| §10.3 caller-set `Proxy-Authorization` and CONNECT 407 rows: inline plants restating §10.6 | **F4** duplicates → deleted |
| §10.9 rows vs §6.2/§10.6 100,000-race rows (same plants) | not duplicates: races run on JDK 21 and real threads, Lincheck on JDK 8 only |
| §6.6 `OriginTest` `ıbm` vs corpus U+0131 | kept: SD-40's named deciding input |
| §10.5 lookalike / `\` rows vs corpus | kept: end-to-end strip vs the function |
| §6.7/§6.2/#523 "four classes" | **F6** maintained count → removed |
| Rows checking no requirement and no defect | none found |

## Findings (all fixed)

- **F1 issue** (§10.6 "No origin for an authority outside RFC 3986"; §6.6 Tests; text "An authority with two `@` takes no
  plant", added `e32a1fe`). After round 4 no `@` count is written, so SD-40's empty-host clause alone decides a two-`@`
  authority, and no test or plant held it: every corpus root has a host, and no `OriginTest` input has an empty-host
  root. Probes: `EmptyHost.java` (SD-40 as written, JDK 8u514 and 21.0.13): root `https://bob@corp.example:S3CR3T@api.example/…`
  (#230's URL) and hop `https://x@y@evil.example/cb` both read `URL.host` `''`; with the clause dropped both origins are
  `https://:443`, `trusted=true`, while OkHttp reads hosts `api.example` and `evil.example`. The security angle's corpus
  prototype with a `noEmptyHost` plant added: `a=0 b=0 c=0 d=0` over 1,149 rows (JDK 8u514); with a two-`@` root the
  generator throws (`StringIndexOutOfBoundsException` in `spellings`), so the corpus is not the place. Consumer: a call
  to a two-`@` URL redirected to a two-`@` URL on another host would get its credentials re-stamped there. Fix (added,
  +1 line): an `OriginTest` input (`https://a@b@evil.example/` against root `https://a@b@ibm.example/`, untrusted) and the
  plant "drop the empty-host clause" in the §10.6 row, replacing the "takes no plant" sentence.
- **F2 nit** (§10.9 table, `344b327`). Three row clauses had no plant: an attempt abort reaching the next attempt's
  hook; "another cancel leaves it clear"; a cancelled call's fork or side-call registration. Fix (cells, 0 lines) plus
  B.20 (+3 lines). Control run in B.20's model (copied, three plants added; JDK 21.0.13, FIXED variant): clean `292025
  states; rows failing: none`; `ATT_HOOKS_AFTER_HANDOFF` → `ABORT_FIRES_HOOKS=2, NO_ABORT_AFTER_DELIVERY=2`;
  `RESTORE_ON_ANY_CANCEL` → `CALLER_FLAG=2`; `UNCHECKED_ABORT` → `CHILDREN_CANCELLED=1` ("fork F1 registered on a
  cancelled call", hence the plant text names no side call).
- **F3 nit** (§10.6 intro; §10.9). Neither sweep said where a kill verdict is recorded. Fix (+2 lines): §10.6's plants are
  "listed in the pull request's Test plan"; §10.9's plants are "made and listed as §10.6's are". Matches the plan's plant
  log and Test plan list.
- **F4 nit** (§10.3, `8517a55`). Two rows restated §10.6's plants inline (round 4's C7 had removed the others). Deleted
  (0 lines).
- **F5 nit** (§10.9 heading, `344b327`). "over every interleaving" for a Lincheck run that explores a bounded set
  ("every explored execution" in the body). Renamed "under model checking" (0 lines); B.20's heading keeps it (its DFS is
  exhaustive).
- **F6 nit** (§6.2, §6.7, issue ledger #523, `0cabe0e`). "four classes" beside its list. Removed (0 lines).

Independently found, already fixed by another angle: the Lincheck test on Kover's `test` task cannot fail. My probe (JDK
8u514, B.20's region-table shape): with Kover's agent `[WARN] Unable to transform …RegionLincheckProbeTest, proceeding
without instrumentation`, `tests="2" failures="0"` (plant missed); with `disabledForTestTasks.add("test")`, no agent,
`plantedExitWithoutLock() FAILED`. A minimal region without shared accesses between the cancel's CAS and its
`interrupt()` was missed even without Kover: Lincheck needs a switch point there, which the row's "a row no plant fails
is not counted as checked" already catches.

Net lines: design +9 (B.19 +3, B.20 +3, §6.6 +1, §10.6 +1, §10.9 +1); issue ledger 0 (16 cells edited in place); spec
ledger 0. No plan statement changed by my fixes (the plan already routes §10.9's plants through `interleavingTest` and
the plant log).

## Unreached

- 10 closed-defect reproductions past the cap (listed above).
- Kill rates of engine plants in the tree: no engine exists.
- The corpus plants against SD-59's new resolver: the resolver changed this round (another angle); M15 measured
  `URL(root, spelling)` and `URI.resolve`; the build reruns §10.6's plants on the real resolver.

## Suggestions (no consumer gets a wrong result without them)

- A plant for SD-31's `requiresTunnel()` arm alone (the §10.3 row asserts the in-tunnel request already).
- A test for the null JDK body at SD-32's abort hook and late close (no input changes an outcome there).
- A row pinning §8.3's "a non-ASCII host has no origin even as its own trust root": a Unicode-letter scan leaks nothing
  (ASCII fold keeps spellings apart), so it changes only whether Auth stamps the caller's own host.
- §10.2 could say `sdk-core`'s own `testOnJdk21` rows load no pinned-thread listener (the kit is not on its classpath).
- (c)'s "a query value the allow-list does not keep" must apply OBS-12's `;` rule or the `;` plant survives; the plant
  control will show it.

## Skills

Helped: `plant-each-class-a-claim-covers` and `mutation-per-arm` (F1, F2), `a-check-that-runs` (Lincheck/Kover),
`derive-never-maintain` (F6), `single-source-no-restatement` (F4). Missing, as round 3 and 4 noted: nothing says a
plant must be measured in the detector that will run it (B.20's model vs Lincheck: a plant killed in a model can survive
Lincheck for want of a switch point). Not filed: the brief forbids writing to GitHub.
