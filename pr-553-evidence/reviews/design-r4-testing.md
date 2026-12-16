# design-r4 — testing angle

Documents: the design, the issue ledger and the spec ledger under `docs/superpowers/specs/`, base `a204323`, round start
`e2bddca` (round 3 started at `2a7fbdc`). Others committed `ccf8eb4` and `a15383c` during this round; my edits up to
then landed in those commits, the rest are in the working tree. Skills loaded: `java-sdk-reviewing-prs/references/testing.md`;
`java-sdk-verifying-changes` SKILL.md and all six references. Throwaway clone: `probes/testing-r4/repo` (`a204323`,
copied from round 3's clone with its scratch tests deleted; `git status --short` there lists only this round's five
scratch paths).

## (2) Reproductions run at `a204323` (cap 15, all run, all reproduce)

Run with `./gradlew --offline :<module>:test --tests '<FQCN>' --rerun -i`; each kill read in the output
(`R4ReproTest > … FAILED`, 13 of 13 in `sdk-core`; `R4Repro324Test` and `R4Repro234Test` FAILED); #264 by JDK 8
`javac` 1.8.0_514 against `sdk-core/build/classes/kotlin/main` + `kotlin-stdlib-2.3.20.jar`.

| Issue | Observed at `a204323` (printed line) | Recorded in ledger Proof cell |
|---|---|---|
| #218 | `REPRO218 status=302 requests=1` | yes |
| #219 | `markerOnHop=1` on the hop to `https://b.example/y` | yes |
| #222 | `sends=3 surfaced=java.lang.IllegalArgumentException: Self-suppression not permitted` | yes |
| #223 | `attempts=3 surfaced=attempt-3 suppressed=[]` | yes |
| #234 | `scopeActive=false second=JobCancellationException: Parent job is Cancelled … transportCalls=1` | yes |
| #238 | `outcome=200 requests=[auth=Bearer t idem=<uuid>, auth=null idem=null]` | yes |
| #264 | `JavaCtx is not abstract and does not override abstract method getTraceState-0Ay6N4s()`; `cannot find symbol … getNOOP()` | yes |
| #266 (async half) | `sends=1 outcome=ExecutionException: java.lang.ArithmeticException: long overflow` | yes |
| #281 | `before=[first, second] reverseOk=true after=[second, first]` | yes |
| #282 | `outcome=predicate closes=0` | yes |
| #283 | `sends=6 outcome=503 flagAfter=true` (`HttpRetryOptions.fixed(5, ZERO)`) | yes |
| #291 | `java.lang.ArithmeticException: long overflow` | yes |
| #320 | `chainSteps=2 B=late` | yes |
| #324 | `first=[[a]] second=[[b]] readThread=parallel-1` | yes |
| #477 | sync `Failure(NullPointerException) closes=0`; async `ExecutionException: NullPointerException closes=0` | yes |

Round 3's five (#237, #239, #245, #259, #276), listed in a design paragraph, also moved into their ledger cells, so
the design now points at the ledger instead of enumerating (see C9). §B.19 gains one sentence naming the third clone.
Not run (cap reached): #252, #265, #279, #285, #316, #318, #487, #263, #107, #236, #243, #248, #249, #254, #257,
#258, #260, #262, #270, #271, #284, #297, #302, #312, #314.

## Matrix

Columns: T test fails if the rule breaks; P plant one-sided (not on both sides of the comparison); IC input classes and
bounds; I ledger proof; R runs where claimed.

| Rule changed since round 3 (design hunk) | T | P | IC | I | R |
|---|---|---|---|---|---|
| SD-26 rejected deadline timer still registers the loser's callback | ok (§6.2 rejection row asserts the close) | ok (drop the callback → close 0) | ok | n/a | ok |
| SD-26 rejection unwind restores the call's context (SD-47) | **F5 fixed** | F5 | ok | n/a | ok |
| SD-27 cancel order (snapshot + interrupt under lock, cascade and hooks after) | ok (poisoning, CALL-14, nested-park rows) | ok (existing rows) | ok | n/a | ok |
| SD-27 cancel never interrupts its own thread | ok | ok (round 3 row) | ok | n/a | ok |
| SD-27 fork refused after its owner returned | ok (`ForkTest` both owners) | ok ("check the call but not the owner") | ok | n/a | race, 10 runs |
| SD-27 delivery vs external completion: no `onAbort` for the loser | ok | ok (two-sided model, stated) | ok | n/a | ok |
| SD-27 "another source's interrupt after the cancel's is cleared" (stated limit) | none | n/a | n/a | n/a | suggestion only (no consumer gets a wrong result from the absent pin) |
| SD-32 one JDK hook (cancel while incomplete, close body after) | ok (stalled-SSE close; `testOnJdk21` cancel) | ok | ok | #243, #397 | ok |
| SD-32 one hook rather than two (24 B) | none | n/a | n/a | n/a | suggestion (cost only; the gate's fake never sees the JDK transport) |
| SD-32 `get()`'s `CancellationException` classified | ok | **F2 fixed** (plant is a race) | ok | n/a | `testOnJdk21` |
| SD-40 `@` in the authority set | ok (§10.5 userinfo carrier × same origin; `%40` row) | ok | ok | M13/M15 | JDK 8 task |
| SD-40 "every origin judgement calls this one function" | **F1 fixed** (Auth's caller) | F1 | ok | n/a | ok |
| SD-40 M15's hostile spellings in `OriginTest` | ok | ok | ok (empty port, `:0443`, zone ids) | n/a | ok |
| SD-41 no-authority userinfo left to the transports | ok (§10.3 URL row pins both) | n/a (pin) | ok | M19 | ok |
| SD-52 side-call refusal uses the check's comparisons | ok (shape) | bypass masked by the strip; no consumer harm | ok | n/a | ok |
| SD-55 RFC 850 two-digit year | ok (`-94`) | ok | **F3 fixed** (50-year bound) | #314 | ok |
| SD-55 trail on a throwing `retryIf`/`delay` | ok (#284 proof) | ok | ok | #284 | ok |
| SD-55 RETRY-12 departure | doc + filed | n/a | n/a | n/a | n/a |
| SD-63/SD-107 observer read through the shared read function | ok | ok | ok | #476 | ok |
| SD-69 recipe attributes | ok | ok | **F6 fixed** (status ≥ 400 arm) | #263 | ok |
| SD-70 URL-valued header, scheme-relative, no-authority sentinel, host after last `@` | ok | ok (round 4 rows) | ok | #230, #515 | ok |
| SD-102 MDC keys only when neither id is zero | ok (both-valid, both-zero) | — | **F4 fixed** (each arm) | #264 probed | ok |
| SD-104 negative / huge `readTimeout` | ok | ok | ok | #221 | ok |
| SD-88 field updaters reached by `r8Run` | ok | ok | n/a | n/a | **unreached**: `dl.google.com` 403 |
| §6.3 `HttpTransportSpiTest`, §6.4 derived `requiresSdk` | ok | ok (limit stated) | ok | n/a | ok |
| §10.8 rows (new since round 3) | ok | implicit per row | ok | n/a | ok |
| Issue ledger closed-defect proofs | — | — | — | 15 run (table above) + round 3's 5 moved | — |

## Findings (all fixed; commit that added the text, and the fix kind)

- **F1 issue** (§10.5 rule, §10.6; SD-40's "every judgement of an origin calls this one function", text from `e03fd41`).
  `plant-a-bypass-in-each-caller`: a bypass in Auth's trust check alone (compare hosts with `equals(ignoreCase = true)`)
  is masked: Auth stamps a lookalike or `\`-spelled target, then the secret check strips what every built-in
  authenticator registers, so no row reddens. SD-43's trust check is the only guard for what a third-party
  authenticator writes without registering it, so such a header reaches the lookalike host. The existing lookalike plant
  sits in the shared function (both sides). Fix (added, 3 lines): §10.5's computed rule now asserts no authenticator
  member is called for an untrusted target; a one-sided plant row in §10.6. Other callers' bypasses (Redirect's flag,
  fast paths, side-call check) are masked by the same strip with no secret reaching a host; left as is.
- **F2 nit** (§10.6, SD-32 `CancellationException` row, `e03fd41`). The plant's kill depends on the schedule: §B.12 (3)
  measured `CancellationException` in 1,652–1,675 of 2,000 rounds when the interrupt comes first, which is the engine's
  order. Fix (narrowed): the row states its kill rate over 10 runs is the reported result.
- **F3 nit** (§6.8 `RetryAfterTest`, `e03fd41`). SD-55 adds a 50-year limit; only `-94` (68 years) is tested, so "move
  any future year back a century" survives. Fix (added in the cell): `-75` → 2075 and `-77` → 1977 under a `FixedClock`
  at 2026-12-16.
- **F4 nit** (§10.8 OBS-23, `e03fd41`). SD-102's check gained a span-id arm; no input has one id valid and the other
  zero (`mutation-per-arm`). Fix: merged OBS-23/OBS-26 into one row with both one-arm spans (net −1 line).
- **F5 nit** (§6.2 rejection row; rule from `e03fd41`). The rejection unwind now restores the call's context; no row
  asserts it, so a `FailureHook` logging on the rejecting thread with that thread's MDC passes. Fix (added clause, 0 lines).
- **F6 nit** (§6.9 `MonitorRecipeTest`, `e03fd41`). OBS-32's `error.type` has two arms (failure, final status ≥ 400);
  "a success and a failure" leaves the status arm. Fix: a 200, a 503 and a transport failure (+1 line).

## (3) Convergence (net change)

- **C1** §10.6 "Install scope" + "`install()` scope" (`e70d378`): one property, one test → merged (−1).
- **C2** §10.6 "Deadline before send" + "The transport contract reaches both members" (`a406a72`) → merged (−1).
- **C3** §10.6 "JDK < 16 no native cancel" + "JDK `execute` reaches its late response" (`a406a72`): same test, same
  property (the JDK 11 late response is reached and closed) → merged (−1).
- **C4** §10.5 "Hop built from `response.request`" (`e70d378`): a plant row duplicating §10.6's → removed (−1).
- **C5** §10.5 "Return to the trust root" (`a406a72`): duplicates the targets axis's A → B → A chain, and is no issue's
  reproduction → removed (−1).
- **C6** §10.5 lookalike and `\` rows (`a406a72`): inline plants restating §10.6's → removed (0 lines).
- **C7** §10.3 inline plants restating §10.6 rows (body-trickle, OkHttp interrupt, BYO authenticator, in-tunnel 407,
  plain-`http` proxy, URL message, stalled SSE; `a406a72`/round 3): removed, and the two observed failures §10.6 lacked
  (body-trickle "fails at about 1 s", BYO "two requests, the second with the credential") moved there (0 lines). Kept:
  the `remaining()`-unrounded plant (no §10.6 twin) and the dropped-connection row's probe explanation.
- **C8** §10.8: CFG-20/21 folded into `SenderTest` (its row duplicated `SenderTest`'s `cancel(false)` property, and its
  CFG-21 label named CFG-20's content; CFG-21 now marked where `SenderTest` checks it); BODY-39/40 folded into §6.13's
  Tests (the row named "§6.13's tests"); OBS-23 + OBS-26 merged (F4) (net 0).
- **C9** §10.5's "the costliest" list and "Five of the issue ledger's reproductions" paragraph (`e70d378`, `e03fd41`):
  restated ledger cells and a maintained count → replaced by a two-line pointer to the ledger's probed cells (−10).
- Rows checking no requirement and no defect: none found beyond C4/C5; every §10.8 row maps to a ledger id.

Net lines I changed: design −7 (C1–C9 −15, F1 +3, F6 +1, §B.19 +4); issue ledger 0 (20 Proof cells edited in place);
spec ledger 0.

## Reconciliations

Others edited §10.8's CALL-13 (`isSideCall`) before I reached it; I did not touch it. All my edits applied cleanly
after re-reads; no collision.

## Unreached

- `:sdk-shrink-test:r8Run` and the SD-88 field-updater/keep-rule plants: `dl.google.com` refused by the proxy (403).
- Kill rates of every engine plant: no engine exists.
- 25 closed-defect reproductions past the cap (listed above).

## Suggestions (not fixed, no consumer gets a wrong result without them)

- Pin SD-27's stated limit (a later interrupt cleared with the cancel's) in a test naming ASYNC-4.
- A test that the JDK transport registers one `onAbort` hook per attempt (24 B per call otherwise, unseen by the gate).
- The design's §10.5 and §4.15 issue tables restate ledger rows (#218, #222, #223, #324, #264, #291, #234, #238); a
  later pass could point them at the ledger as C9 did.

## Skills

`plant-a-bypass-in-each-caller` found F1, `kill-rate-for-a-scheduled-detector` F2, `function-by-input-class` F3,
`mutation-per-arm` F4/F6, `single-source-no-restatement` C6–C9. Still implicit (as round 3 noted): "a plant inside a
function both sides of a comparison call proves nothing"; F1 is that failure through a defence-in-depth layer rather than
a comparison. Not filed: the brief forbids writing to GitHub.
