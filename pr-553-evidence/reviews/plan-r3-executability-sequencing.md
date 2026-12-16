# plan-r3 — executability-sequencing

Document: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`, read whole at `5290649`, then
what moved since plan round 2 started (`git diff 344b327 5290649 -- docs/superpowers/`, design and ledgers deep where
they move a fact the plan sequences), re-read region by region before each edit while other reviewers committed
(`de25a2e`, `4a55303`, `9e2627c`, `bcf1bd4`, `f6f8aa0`, `5327399`). Throwaway clone of `a204323`:
`probes/executability-sequencing-r3/repo`. Skills loaded: `java-sdk-planning-work` (`large-changes.md`),
`java-sdk-verifying-changes` (`toolchain.md`).

## Matrix

Columns: A created before use · B nothing deleted while used · C `apiDump` with the API change · D Kover floor ·
E detekt/ktlint/`allWarningsAsErrors` · F commands exist and do what they say · G parallel parts (owners, provisions,
joins, diff checks) · H what moved since `344b327` reflected.

| Row | A | B | C | D | E | F | G | H |
|---|---|---|---|---|---|---|---|---|
| Header, P1–P9 | ok | n/a | n/a | n/a | n/a | P5's long-subject command run here (prints `eaee5f7`'s 73-char subject alone); title 66 with ` (#553)` measured | n/a | P5/P9/§2.3 rewritten to land through #553 (coordinator's decision) → finding 7 |
| §1.1 confirmations | SD-6's excess blocks c9 (row updated concurrently; S4 Entry stale → finding 6) | n/a | n/a | n/a | n/a | ok | n/a | SD-6 excess, SD-94 rows ✓ |
| §1.3–§1.7 | ok | n/a | n/a | n/a | n/a | §1.6 glob clause obsolete once the plan is on `main` → finding 7 | n/a | ✓ |
| §2.1–§2.3 | ok | n/a | n/a | n/a | n/a | 87 subjects re-measured, max 69, 0 mismatches; `subjects.py` CLI matches `--base`/`<N>`/title | n/a | #554 numbering ✓ |
| §2.4 gate, reach notes | ok | ok | via `check` | `interleavingTest` outside Kover ✓ | ok | `:koverVerify`, `:sdk-example:run`, `--tests … --rerun`, `koverHtmlReport koverXmlReport`, `build -x :sdk-shrink-test:r8Run`, `:sdk-shrink-test:r8Run` all resolve (`--dry-run` at `a204323`); `interleavingTest`'s 60 s cap: see §10.9 note | n/a | 77 scenarios ✓ (arithmetic); fixed per-call cost → §10.9 note |
| §3.2–§3.3 | ok | n/a | join `apiDump` ✓ | n/a | n/a | ok | provisions list lacked the bound-call binding A2 reuses → finding 1 | ✓ |
| §3.4 | rows re-run by expanded ID: 404 ids, 0 missing, 0 extra, 0 dups (before and after the moves) | n/a | n/a | n/a | n/a | ok | ok | RETRY-46 and EVT-4 moved → findings 3, 4; "as of" → finding 8 |
| §3.5 | #259's proof (`SenderTest`) is c8's → finding 5 | n/a | n/a | n/a | n/a | ok | n/a | #249 now a comment ✓ |
| S1–S3 | ok | ok | ok | ok | ok | ok | n/a | ✓ |
| S4 | c8's SD-33 check named `execute` only → finding 2; nested pipeline's binding placed nowhere while c9/c14's interleaving rows need it → finding 1 | legacy untouched | per commit | engine covered by `test` | ok (unwritten) | ok | provisions → finding 1 | SD-33 every region, SD-27 registrations, §10.9 scenarios: findings 1, 2 |
| S5 | kit c2 before use; `okhttp-tls` in the catalog at `a204323` | old SPI till S9 | per commit | ok | ok | ok | vs S6 parts by rule | tunnel-only interceptor c4: text, rows, three plants match SD-31 and §10.6 ✓ |
| S6 parts | resolver: R1 writes it, P1 (S8, cut after the S6 join) calls it, no cross-part dependency ✓; T1's bound-call Retry row needs J2's side pipeline → finding 3 | ok | parts dump own lines | ok | ok | ok | ok | RETRY-46 → finding 3 |
| S6 join | J2 gains the bound-call arm and its row; J3 gains EVT-4 | ok | J1 dumps | ok | ok | ok | n/a | ✓ |
| S7, S8 | ok | ok | ok | ok | ok | ok | ok | P1 reuses R1's resolver ✓ |
| S9 | dependents first (legacy steps import the recovery layer, `RetrySettings` names `DefaultRetryStep` only in KDoc) | ok | gate | ok | ok | ok | n/a | ✓ |
| S10, §4–§8 | ok | n/a | ok | ok | ok | ok | n/a | §8 records finding 3's split and finding 7 |

## Findings (all fixed in the plan; no design or ledger edit)

1. **issue — S4 commits 9 and 14, provisions (text from `eaee5f7`/`c7a32e1`; defect exposed by `d59599e`).** The
   design now registers every bound call with its parent (SD-21's three: a side call, a nested pipeline's call under
   `asTransport()`, an inline token fetch; SD-27, SD-45, SD-57), and §10.9's fork row plants "register no nested
   pipeline's call" while §10.9 scenarios include a nested pipeline against its outer call's cancel and both deadlines.
   No commit built the nested pipeline's binding (c8 builds `asTransport`, c13 its trust, c14 only `call.send`'s), and c9
   carried "every row but the fork row" with no word on which scenarios, so c9's builder would write the nested-pipeline
   scenario over code no commit had written. The Auth part's inline fetch (A2's plant "An inline fetch is bound to the
   caller running it") needs the same `Call` binding, absent from the provisions list, so a narrowly built c14 would stop
   A2 for a provisions branch (§3.3). Fix (added text): c14 builds the binding for `call.send` and the nested pipeline and
   carries the fork row over the fork and nested-pipeline scenarios; c9's rows run over the other scenarios; the
   provisions list names the binding A2 reuses.
2. **issue — S4 commit 8 (text from `ac4e488`; defect exposed by `d59599e`).** SD-33 now ends every blocking region
   through its interrupt check (waits, a sync `delay`'s sleep, interceptors, authenticators), but c8 placed it only
   "where a blocking `execute` returns", while c9's §10.9 plants ("a region's end on an interrupted thread does not
   cancel the call", "a region's end cancels a call already aborted") reach an interceptor's own wait. Fix (narrowed
   and reworded): the check is written once where a region ends, every region (commit 6's waits included, and the Auth
   part's authenticator region later) ending through it, plus fast path 1's flag read.
3. **issue — S6 Retry part T1 and join commit J2 (text from `c7a32e1`; defect exposed by `d59599e`).** §10.6's
   "Retry judges waits by the call deadline" gained a second plant whose row is `RetryTest`'s bound-call row "over a
   side pipeline with Retry", and RETRY-46's conformance now ends with a bound side call's own Retry; the side pipeline
   gets Retry only in J2 (SD-52, the shared-facts table gives its composition to the join), so T1 could not write either.
   Fix: T1 builds SD-55 but the bound-call give-up and keeps the plant's first arm; J2 builds that give-up with
   `RetryTest`'s bound-call row (tests first), the second plant and RETRY-46; §8 records the split.
4. **issue — S4 commit 11 and S6 J3, §3.4 table (text from `c7a32e1`).** EVT-4's conformance, "one scripted call per
   event raises each exactly once per occurrence with the stated fields", covers `RetryScheduled`, `RedirectFollowed`,
   `AuthChallenged`, `CredentialRefreshed` and `SecretStripped`, raised by S6's plugins and c13; the plan's own c11 holds
   only "`EventsTest` (the rows reachable without slots)" and J3 "`EventsTest`'s slot rows". By §3.4 rule 2 the row lands
   in J3. Fix: EVT-4 moved c11 → J3 (S4 → S6 in the table). A round-2 miss (cell §3.4 × A).
5. **nit — §3.5's S4 row (text from `d91b5c1`).** #259's proof is `SenderTest` (issue ledger), which commit 8 writes;
   the row said 9. Fix: `#259 (8); #252, #285 (9)`. Round-1/2 miss (cell §3.5 × A).
6. **nit — S4 Entry (text from `eaee5f7`).** §1.1's SD-6 row (updated concurrently) now blocks commit 9 for the excess;
   the Entry still read "SD-6 before commit 15". Fix: "SD-6's excess before commit 9 … SD-6's margin before commit 15".
7. **Coordinator's decision applied — P5, P9, header, §1.6, §2.3, §8.** Draft #553 lands the four documents: P5 now
   lands them through #553, squash-merged under its title (66 with ` (#553)`), its body stating the two departures
   (branch name outside `type/short-desc`; `eaee5f7`'s 73-character subject, left out of the squash body, the branch
   never rewritten), its done-when listing the four documents; P9's 553 is "the pull request P5 merges"; the header
   drops "if the maintainer accepts it"; §1.6 drops the off-`main` clause; §2.3 no longer counts P5's pull request
   among those taking numbers first; §8's bullet restated. The 554 expectation stands.
8. **nit — §3.4's "as of" (text from `c7a32e1`).** The rule was last applied after RETRY-46's amendment, not
   REDIR-14's. Fix: reworded.

9. **nit — §2.4's plant command (text from `c1f2bce`).** "`interleavingTest` for §10.9's rows", while §10.9 now holds
   some rows by ordered tests whose class it does not fix. Fix: "for a test in `CallStateInterleavingTest`".
10. **issue — §2.4's `interleavingTest` cap (text from `c7a32e1`/`d59599e`).** The invocation count was "the largest
    that keeps the task under 60 s" over §B.20's 77 scenarios, priced by invocations alone; probed (below), each
    Lincheck call costs about 2.5 s whatever its invocations, so 77 calls exceed 60 s at one invocation each and the step
    could not be executed. Fixed first by stating the fixed cost in §2.4; superseded the same round by §10.9's ten
    scenarios at 200 invocations, with §2.4, §7 and §8 aligned by the design's owner (my timings kept in §2.4).

Counts: 5 `issue:` (1, 2, 3, 4, 10), 4 `nit:` (5, 6, 8, 9), all fixed; item 7 is the coordinator's decision applied.
Net change to the plan from these fixes: about +2 lines (provisions +1, §8 +1, §1.6 −1, the rest inside table rows).

## Interleaving test (design §10.9): the time probe

Measured in the clone, a registered `interleavingTest` `Test` task on the JDK 8 launcher without Kover's agent, 20
`Lincheck.runConcurrentTest` calls over round 2's two-thread region probe (load average about 3 on 4 cores): 55.7 s at
1 invocation each (2.4–4.1 s a call), 105.5 s at 100 (4.6–7.3 s), 175.6 s at 1,000 (6.7–11.3 s). Each call costs
about 2.5 s whatever its invocations (the design's §B.20 states the same, `5327399`), so the earlier form, §B.20's 77
scenarios under a 60 s cap, was unsatisfiable at any invocation count: a plan-side defect in §2.4's arithmetic (it
priced invocations only), which I first fixed by adding the fixed cost to §2.4; the design's owner of §10.9 then
settled ten scenarios at 200 invocations and rewrote §2.4 around these timings.

## Final §10.9 check

Re-read at the end of the round (working tree after `36063b7`). §10.9 now holds ten Lincheck scenarios at 200
invocations each, at least twice the latest invocation a plant fails at, and moves the table's other plants to
ordered tests over the same classes; the plan's §2.4, §7 and §8 were aligned concurrently (my timings are quoted in
§2.4). S4 checked against it, and fixed where it did not match:

- Commit 9: the rows but the fork row, over the scenarios but the two fork ones and the ordered tests but the nested
  pipeline's (rejecting executor or scheduler, `ManualScheduler`'s timers on a direct executor, a parked nested driver,
  §6.2's cancelled rows under a sync interrupt, a hook reading the table's lock, the dispatch test), each with its
  plants but the deadline row's new bound-call plant. Each piece exists by commit 9 (regions and hooks c6, engine and
  nested driver c8, scheduler, leaves and rejection unwinds c9).
- Commit 14: the fork row over the two fork scenarios ("a fork registering against a cancel, and against its owner's
  return") and the ordered nested-pipeline test ("its registration"), plus the deadline row's bound-call plant ("the
  cancel cancels its bound calls as cancelled"), which need the bound-call binding finding 1 places there.
- Plant command (§2.4): `interleavingTest` named "for §10.9's rows", though ordered tests may sit outside
  `CallStateInterleavingTest`; now "for a test in `CallStateInterleavingTest`" (**nit**, fixed, finding 9).

Matches after these edits.

## Unreached cells

- `r8Run` (§1.5, S2, S8, §5): Google's Maven repository refused here (environment limit, named, not counted).
- Upkeep unit tests under Python 3.14: `python3.14` is absent here (3.13.18 only); one test needs 3.14
  (environment limit).
- S4–S8 × E on code not yet written (detekt thresholds); the tasks the plan creates over real code (`verifyAllocations`,
  `allocationHistogram`, `testOnJdk21`, `interleavingTest`): their code is unwritten; `interleavingTest`'s task shape,
  Kover exclusion and timing probed with a stand-in region class (above and round 2).

## Skills

`large-changes.md#parts-settle-what-they-share` framed G and found finding 1's provisions gap; `toolchain.md` had
nothing on per-call fixed costs of a test tool (a Lincheck call costs seconds regardless of invocations), which is what
made the plan's cap unsatisfiable; worth a lesson, not filed (no writes to GitHub in this review).
