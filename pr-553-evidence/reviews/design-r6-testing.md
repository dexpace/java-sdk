# design-r6 — testing angle

Documents: the design and both ledgers under `docs/superpowers/specs/`, base `a204323`; round start `5290649`, round 5
started at `344b327` (`git diff 344b327 5290649 -- docs/superpowers/` read whole: design 1,002 diff lines, ledgers 276,
plan 664). Fresh reader. Skills loaded: `java-sdk-reviewing-prs/references/testing.md`; `java-sdk-verifying-changes`
SKILL.md and all six references. Others committed during the round (`4a55303` … `f6f8aa0`); every edit below was
re-read after those commits and is present at the head (grep of each inserted phrase, 1 hit each).

Probe copies (plain copies of the round-5 `a204323` clone; none is a worktree of the repository, `git worktree list`
there names only the main tree): `probes/testing-r6/repo` (reproductions), `probes/testing-r6/lin` (Lincheck over a main
class without `kotlin-reflect`), `probes/testing-r6/jsh` (URL resolution). JDK 8u514, 11.0.33, 21.0.13; Gradle 9.5.0
offline.

## (1) Rules changed in round 5: test, one-sided plant, detector that measured it

| Rule (round-5 hunk) | Test that must fail | Plant one-sided? | Plant measured in | Detector that runs it in the build | Verdict |
|---|---|---|---|---|---|
| SD-59 one resolver, Redirect caller | `RedirectTest` `?page=2`, `/v1/../v2` | yes (literal URLs) | `URL(base, ref)` probed (jsh, JDK 11): `/v1/?page=2`, `/v1/../v2` kept | `RedirectTest` over a fake (R1) | ok; but the cell named "its `/v1/../v2` row on the JDK transport", which `sdk-core` cannot reach: **D2** |
| SD-59 one resolver, paginator caller | none | — | — | none | **D1** (bypass unheld) |
| SD-59 "on every transport" (REDIR-14) | plan J3's contract row | yes | SD-59's probe at `a204323` | contract subclasses | row missing from §10.3 though SD-34 lists the cases there: **D2** |
| SD-27 nested cascade (bound calls register) | §10.9 fork/bound row, plant "register no nested pipeline's call" | yes | B.20's model only | Lincheck (`interleavingTest`) | process covers a survivor (plan §2.4, S4 risk row); a deterministic row would be cheaper: suggestion S1 |
| SD-21/SD-55 child Retry vs parent attempt deadline | `RetryTest` bound-call row | yes (Retry's give-up only; `RetryScheduled` is the observable) | B.20's model | `RetryTest` (deterministic) | ok; plan placement (T1 could not write it) fixed concurrently by another angle (J2) |
| SD-33 check at every region's end | transport stage only (three plants); §10.9's scenarios are transport-shaped regions | yes | B.20 found the interceptor case | none at interceptor or backoff | **D3** |
| SD-31 tunnel-only `Proxy-Authorization` | §10.3 caller-set row | yes (wire assertions) | both plants at the wire (M17: no interceptor = `a204323`; the round-4 interceptor) | contract | ok |
| SD-31 407 gate with the interceptor | §10.3 in-tunnel 407 row's request count | yes | M17 ("re-sent ... without the credentials") | contract | ok; the two mechanisms each have their own input (count vs caller header) |
| §10.5 `trustOrigin` row's `Proxy-Authorization` clause | §10.5 named row | — | — | `sdk-core` suite (OkHttp only) | JDK clause unreachable there: **D4** |
| §10.5 (d) path kept (OBS-14) | `UrlCorpusTest` (d) | yes | M15 prototype (1,101 rows) | corpus | ok |
| §6.2.3 / SD-6 suspended path 96 B, SD-25 (3)/(4) "no further object" | none; §6.2.3 states "M23's prototype alone measured it" | — | M23 | none | limit stated where the rule lives; suggestion S2 |
| §6.6 `OriginTest` two-`@` root | `OriginTest` | yes | round 5 probe | `OriginTest` | ok |
| ASYNC-4's new limit (a consumed interrupt cleared) | none | — | B.20 | none | stated limit, unpinned: suggestion S4 |

## (3) Reproductions at `a204323` (cap 10; all reproduce)

`./gradlew --offline :sdk-core:test --tests 'org.dexpace.sdk.core.repro.R6ReproTest' --rerun -i` → `6 tests completed, 6
failed` (JDK 8u514; #252 rerun alone after a fix to the test's join); `:sdk-transport-okhttp:test`, `:sdk-async-netty:test`,
`:sdk-async-coroutines:test` (JDK 8) and `:sdk-transport-jdkhttp:test` (JDK 11.0.33.1) each `1 failed`, each
`R6Repro… > … FAILED` read in the output. Each check encodes the fixed behaviour, so FAILED = reproduces.

| Issue | Printed at `a204323` | Proof cell |
|---|---|---|
| #252 | `runs=2000 threwInterrupted=123 leakedOpen=123 java=1.8.0_514` | recorded (a rate) |
| #263 | `histograms=[http.client.request.duration[ms]] recorded=[1500.0]` (1.5 s call) | recorded |
| #107 | `sendReturnedWhileTheSourceStalled=false returnedAfterRelease=true` | recorded |
| #312 | `outcome=IllegalStateException: meter spanCalls=[] responseCloses=0` | recorded |
| #297 | `sends=3 writeFailures=[ClosedByInterruptException ×3] surfaced=ClosedByInterruptException flagAfter=true` | recorded |
| #279 | `bodyWriteRuntime=InterruptedIOException(canceled due to …IllegalStateException…) suppressed=[IllegalStateException] afterClose=NetworkException(executor rejected) retryable=true` | recorded |
| #270 | `promiseCancelled=true sourceCompleted=true responseCloses=0` | recorded |
| #271 | `sourceCompleted=true delivered=false responseCloses=0` (coroutine facade) | recorded; `Mono` half not run |
| #243 | `java=11.0.33.1 cancelled=true serverWriteAfter3s=still writing` (64 MiB body) | recorded |
| #220 (rerun of §B.19's) | `sends=2 first401Closes=1 secondWrite=IllegalStateException: …writeTo was already called…` | corrected: **D5** |

§B.19 gains a fifth-clone sentence. Not run: #260 (a race), #244 and #268 already in §B.19 (D6), #221, #476 (§B.19).

## Findings

- **D1 issue** (§6.10 Tests; §10.6 SD-59 row; text added `c7a32e1`). SD-59 says Redirect and the paginator call one
  resolver, and §8.3 lists a `rel="next"` `/v1/../v2` sent as `/v2`, but only Redirect's caller has a row and a plant.
  `a204323`'s `LinkHeaderPaginationStrategy` special-cases a query-only link and otherwise calls `URL(base, ref)`, which
  keeps `/v1/../v2` (probe: `new URL(base, "/v1/../v2")` → `…/v1/../v2`, JDK 11.0.33), and its ported query-only rows
  pass; so a paginator that keeps its own resolution passes every listed test. Consumer: a paginator on the JDK
  transport sends a dot-segment link as written. Fix (added, +2 lines): a §6.10 row (`</v1/../v2?page=2>` reaches the
  `Sender` as `/v2?page=2`) and the §10.6 row's second plant ("resolve the paginator's link as `a204323` does").
- **D2 nit** (§6.8 Redirect cell; §10.6 SD-59 row; §10.3; text `c7a32e1`, `3c6a727`). `RedirectTest` (in `sdk-core`,
  which cannot depend on the Java 11 transport) was said to assert `/v2` "on both transports" and to fail "on the JDK
  transport"; the plan put that check in `HttpTransportContract` (J3) while §10.3, which SD-34 says lists the contract's
  cases, had no such row. Fix (narrowed, +1 row): `RedirectTest` asserts the URL handed to the transport (a fake catches
  the plant); a §10.3 REDIR-14 row holds the wire on both transports.
- **D3 issue** (§6.2 Tests; §10.6 SD-33 row; text `d59599e`). Round 5 extended SD-33's check to the end of every blocking
  region, but its plants and named rows stay at the transport stage, and §10.9's scenario for that row is the two
  transport-shaped regions (B.20's "or that waits itself" did not carry into §10.9). A builder who keeps the check where
  SD-33 first put it passes every listed test. Consumer: a sync caller interrupted in a blocking interceptor or a sync
  backoff, with a CALL `FailureHook` mapping `IOException`s, gets the hook's exception (PIPE-59 broken; B.20 found the
  interceptor case). Fix (+1 line): the grid's `FailureHook` variant runs "in each phase"; a fourth plant at a blocking
  interceptor's and a sync backoff's region end, each failing its grid row.
- **D4 nit** (§10.5 "`trustOrigin` keeps cookies"; text `67ad89c`). The row asserted B receives the header "not through
  the JDK transport", which the `sdk-core` suite cannot run. Fix (reworded, 0 lines): OkHttp asserted there; the JDK half
  pointed at §10.3's caller-set row.
- **D5 nit** (issue ledger #220; text `a406a72`). "a body-consumed `IOException` surfaces"; §B.19's probe and this round's
  show the body's `IllegalStateException` ("writeTo was already called"). Fix (cell): the probed outcome.
- **D6 nit** (issue ledger #221, #228, #235, #244, #246, #247, #268, #476). Run in §B.19's clones but not marked probed,
  while §10.5 says unmarked cells "restate their issue's scenario". Fix (cells): marked, #244 to the probe's
  `KeyCredentialAuthStep` (the cell said Basic) and #221 to its numbers.

Net lines: design +8 (§6.10 +2, §6.2 +1, §10.3 +1, §B.19 +4); issue ledger 0 (18 cells); spec ledger 0.

## Unreached (round 5's cells)

- 10 reproductions past the cap: run above.
- Kill rates of engine plants in the tree: settled by reason (no engine; the plan's plant log at build time).
- Corpus plants against SD-59's resolver: reached. The security angle's `Corpus6` (this round) resolves through SD-59's
  routes; rerun here on JDK 8u514: `plant=none sd59Rows=1896/1896 … a=0 b=0 c=0 d=0`, `plant=noScan … a=105`. M15 still
  quotes the earlier 1,149-row run; left to that angle, which owns M15.

No cell unreached but Google's Maven host (403), which no testing cell here needs.

## Suggestions

- S1: a deterministic `EngineTest` row for the nested cascade (outer cancel → the nested interrupt-ignoring fake's
  `onAbort` runs) and for a nested driver's park under the scheduler's deadline (`DeadlineExceededException`): both need
  only a latch and the `ManualScheduler`, where §10.9's plants are measured in B.20's model, not in Lincheck.
- S2: a `suspended` gate scenario on M23's fake (completes on the registering thread) would hold §6.2.3's 96 B row and
  SD-25 (3)/(4)'s "no further object"; §11's first trigger cannot fire on that path.
- S3: Lincheck 4.0's model checking repeated a plant's failure exactly (two runs, identical failure text, SHA-1
  `01809d65ed14`), so a §10.9 plant's verdict is one run, not §10.6's "≥ 10".
- S4: ASYNC-4's new limit is pinned by no test.

## Skills

Helped: `plant-a-bypass-in-each-caller` (D1), `split-guard-per-site` (D3), `read-the-kill-in-the-output` (plan P1),
`a-check-that-runs` (D4). Gap (repeat of round 5, not filed: no GitHub writes): no rule says a plant measured in a model
must also be measured in the detector that runs it, nor whether one run of a model checker is a verdict (S3's probe says
it is for Lincheck 4.0).
