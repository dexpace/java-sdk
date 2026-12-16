# design-r4 — design-reuse-performance (simplicity audit)

Documents: the design, the issue ledger, the spec ledger (working tree over `e2bddca`, edited concurrently; every edit
re-read its region first; the main session committed in between, my edits are in `31b3349` or the working tree). Read:
the whole design diff `c7a7fdc..e2bddca` (`probes/design-reuse-performance-r4/r1-to-r4.diff`, 3,869 lines), the
`2a7fbdc..e2bddca` hunks of all three documents, my round-3 report's open cells, the ledgers' NFR/perf rows (NFR-17…20,
PIPE-55/56, RETRY-50, REDIR-29, OBS-25/34/45, EVT-2, CALL-9) and the issue ledger's section 13.7. Skill references
loaded: reviewing-prs `design.md`, `reuse.md`, `performance.md`, `later-rounds.md`; designing-code `SKILL.md`,
`design-rules.md`, `deciding-once.md`.

## Probes (`probes/design-reuse-performance-r4/`)

- `repo/` — round 3's JMH module plus `L4Async.kt`/`L4AsyncBenchmark.kt`: the gate's `async` over the M22 prototype (a
  `CallFuture` extending `CompletableFuture` that is the coroutine's completion, the driver in its context and the first
  executor task; MDC capture/restore over `slf4j-nop` returning shared objects). Logs `jmh21-l4.log`, `jmh11-l4.log`
  (`-wi 1 -w 200ms -i 2 -r 200ms -f 1 -prof gc`, `-XX:-DoEscapeAnalysis -XX:-OptimizeStringConcat`).
- `histo/Histo4.java` — Epsilon GC + class histograms over 1,000,000 async calls.
- JMH jar built with `jvmArgsAppend` configured (`-PnoEA`), run by `java -jar`: `# VM options` shows no
  `-XX:-DoEscapeAnalysis` (the jar carries none of the task's flags).
- Round 2's race models (`concurrency-robustness-r2/engine`, `RacesKt 100000`) timed on JDK 21.0.13: 71 s for the
  eight 100,000-round models and A2 (≈ 9 s per 100,000 rounds).
- `design-13-issues.txt` / `ledger-137-issues.txt`: the design's stays-open table (69 issues) is a subset of the issue
  ledger's section 13.7 (77).

| Measurement (B/op, JDK 21.0.13 / 11.0.33) | Value |
|---|---|
| gate `async` over the M22 prototype (empty pipeline, direct executor) | 200 / 200 (today's `toAsync` same run: 112 / 112) |
| exact by class, async | `L3Call` 104, `L4CallFuture` 32, continuation 40, start wrapper (`ContinuationImpl`, context not empty) 24 = 200.0 |
| async one hook; async redirect + retry | 200; 312 |
| sync one hook, redirect + retry (same run) | 176, 288 (M22 reproduced) |

## Matrix

Columns: A simplest mechanism / is the text needed (consumer wrong result without it?); B each policy decided once;
C reuse; D per-call allocation, approved §10.2; E gate and test reach, CI cost; F extensibility.

| Row (added or changed since round 1) | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| §1.3 stays-open table (19 → 37 rows) | **N5** duplicate of issue ledger 13.7: deleted | **N5** | — | — | — | — |
| §1.3/§1.4 other new rows (M17/M18 proxy rows) | security's; kept, named below | — | — | — | — | — |
| §2.3 file-list paragraph | process; kept (completeness's) | — | — | — | — | — |
| §2.4 M15–M19 | evidence (security); kept | — | — | — | — | — |
| §2.4 M20 | needed (SD-8) | — | — | ok | ok | — |
| §2.4 M21 | **S1** superseded by M22: deleted, JFR fact moved to M22 | — | — | — | — | — |
| §2.4 M22 | needed; async added (closes r3 cell) | — | — | ok (async 200 B) | ok | — |
| §2.5 rows 35, 36 | decisions; kept | — | — | — | — | — |
| SD-4 settings/kover row | build fact a builder hits; kept (suggestion only) | — | — | — | — | — |
| SD-5 fake transport, `eventPath` Cookie, slf4j-nop limit | needed (gate reach; stated limit) | ok | — | ok | ok | — |
| SD-6 latency run | run needed (approved §15); **S2** `-PjmhLatency` option removed | — | ok (JMH jar) | ok | ok | — |
| SD-7 baseline procedure | needed (#525 Done-when) | — | — | — | ok | — |
| SD-8 flags, warm-up | needed; **S3** M20 restatement narrowed | — | — | ok | ok | — |
| SD-9 exact attribution | needed (decides the fallback) | ok | ok | ok | ok | — |
| SD-10 package cycle | **S6** narrowed | — | — | — | — | — |
| SD-12 names | decision (contract's); kept | — | — | — | — | — |
| SD-14/SD-51/SD-57 `SdkTask` | needed | ok (one future, three users) | ok | ok | — | ok |
| SD-18 fast paths | needed; F1 adds the flag check | ok | — | ok (flag read, 0 B) | — | — |
| SD-21 bound calls' deadlines | correctness; kept | ok | — | configured | — | — |
| SD-25 (3)/(6), SD-26, SD-27 | correctness (concurrency's); kept | ok | ok | ok (table only on cancel/fork/side call/second thread) | **F2** race-row CI cost | — |
| SD-29 URL failures | security; kept | ok | ok | — | — | — |
| SD-30 OkHttp interrupt at return | **F1** fix at the wrong owner | **F1** | — | ok | — | **F1** third-party transports |
| SD-31 proxy authenticator | security; kept | ok (one rule) | suggestion S7 | — | — | — |
| SD-32 one JDK hook | ok | ok | ok | ok (M22) | ok | ok |
| SD-33 | **F1** check added | ok | — | ok | ok | ok |
| SD-40/41/44/52 origin, userinfo | security; kept | ok (one function each) | ok | ok (0 B scan) | — | — |
| SD-47/48 restore order, rule 3 stale MDC | correctness; kept | ok | ok | suggestion S8 (per-segment copy unlisted) | — | — |
| SD-55 RFC departures | conformance's; kept | — | — | — | — | — |
| SD-57 bearer fetch, clock accessor | correctness/testing; kept | ok | ok | configured | — | — |
| SD-62 span attributes | conformance; kept | — | — | configured | — | — |
| SD-70 `emitIfObserved`, redactor fixes | needed | ok | ok | ok (inline) | ok (`EmitTest`) | ok |
| SD-73 | needed (stated limit); **S4** numbers narrowed | — | — | — | ok | — |
| SD-75 §13 additivity paragraph | evidence for F; kept | — | — | — | — | ok |
| SD-76 kit deps, listener | needed (check reaches every module) | — | ok | — | ok | — |
| SD-80/82 adapter races | correctness; kept | — | — | — | — | — |
| SD-87 R8 notes | stated limits; kept | — | — | — | unreached (r8Run) | — |
| SD-98/99/102/104/105/107 test detail | testing/robustness; kept | ok | S9 (thread factory) | per transport | — | — |
| §5.2 types | ok | ok | ok | ok | — | — |
| §6.2.3 intro, rules, table, "What holds" | **S5** stale 160 B and JFR aside cut; **N4** rule 2 | ok | ok | **N4** start wrapper; async measured | ok | — |
| §6.2 EngineTest additions | testing's | — | — | — | **F2** | — |
| §6.15/§6.18 code blocks | contract's; kept | — | — | — | — | — |
| §6.17 build sketch, cost | **S2** branch removed | — | ok | — | ok | — |
| §10.3/§10.5/§10.6 new rows | testing/security; F1 rows retargeted | — | — | — | ok | — |
| §10.8 (new section) | testing's; kept, named; N3 adds two exceptions | — | — | — | N3 | — |
| §11 risks | ok; F2 trigger row reworded | — | — | ok (32 B headroom) | F2 | — |
| Appendix B.12–B.19 | evidence; B.12 timing, B.18 rewritten | — | — | — | — | — |
| Spec ledger RETRY-50, REDIR-29 | — | — | — | — | **N3** conformance cannot fail | — |
| Spec ledger NFR-17…20, PIPE-55/56, OBS-45, EVT-2, CALL-9 | ok | ok | — | ok | ok | — |
| Issue ledger #525, #526, #543 (r3 changes) | ok | — | — | — | ok | — |

## Findings

Each: rank, location, defect, evidence, fix, the commit that added the text (`git log -S`), and whether fixed by
deleting, narrowing or adding.

- **F1 issue** — SD-30, SD-33, SD-18, §6.2.2 (PIPE-59), §6.2 `EngineTest`, §8.3, §10.3, §10.6, A.4. Added in `b8cee26`
  (round 2); my round-3 cell "SD-29–SD-31 × A" read it as ok (missed, filled cell). PIPE-59 (a runtime MUST) says an
  interrupted blocking caller gets `InterruptedIOException`, the interrupt "seen only when [a native call that ignores
  interrupts] returns"; the design put that check in the OkHttp transport only. The engine's transport stage, fast path
  2 and fast path 1 never read the flag after `execute` returns, so any other blocking transport that ignores interrupts
  (a third-party one; the SPI is public) delivers the 200 to an interrupted caller, flag set — the wrong result PIPE-59
  forbids. Read on the design (SD-26: the sync driver sees an interrupt only at its park; SD-33: `execute` in a region;
  no post-return check), and OkHttp's behaviour is SD-30's own probe. Fix at the invariant's owner: SD-33's transport
  stage (shared by fast path 2) and fast path 1 check the flag after `execute` returns (a flag read, 0 B), close the
  response and fail with `InterruptedIOException`; SD-30's transport-specific branch deleted (narrowed to a pointer);
  rows retargeted; one `EngineTest` clause (a blocking fake that ignores interrupts, on fast path 1 and with a slot)
  added so the check is reached for a non-OkHttp transport. Added text: SD-33 +7 lines, justified by the consumer
  above. Needs a whole-change decision? It is a wrong result of normative text in a cell filled in round 3
  (`missed-cell-widens-the-round`): the main session decides.
- **F2 issue** — §6.2 Tests (interleavings), §11. Added in `b8cee26` (100,000-race registration and delivery rows) and
  `e03fd41` (the poisoning test's race form at 100,000). "Each run 10 times" makes three 100,000-race rows run
  1,000,000 races each per test task, and `EngineTest` runs in both `sdk-core` `test` and `testOnJdk21` (sequential in
  one project). Round 2's model of these very races took 71 s for eight 100,000-round models on JDK 21.0.13 (≈ 9 s per
  100,000), so the rows would cost ≈ 9 minutes against CI's `timeout-minutes: 10` build step (`.github/workflows/ci.yml`
  line 46) on top of a 71–280 s build: the build would time out. The design's own arithmetic already shows one run of
  100,000 suffices (miss odds e^-30, e^-9). Fix (narrowed): the 100,000-race rows run once per test task; the
  deterministic poisoning form keeps 10 runs; the measured cost stated (B.12 gains the timing); §11's ASYNC-4 trigger
  reworded. No new mechanism.
- **N3 nit** — spec ledger RETRY-50, REDIR-29 (conformance); design §6.2.3 "What holds", §10.8 intro. Added in
  `1470cb9` (round 2); my round-3 cell marked ok (missed). Both MUSTs ("judge without allocating", "allocate only when
  the first redirect is followed") cite "the allocation gate's `redirectRetry` stays within its limit", which cannot
  fail on their violation: §6.2.3 states the gate holds only the sum and the budget leaves 552 B. The design already had
  the check that reaches them (the slice's one-time count by class). Fix (reworded): both conformance notes cite the
  count by class; "What holds" names REDIR-29 and RETRY-50; §10.8 lists them beside PIPE-61/TRUST-6 as not test rows.
- **N4 nit** — §6.2.3 rule 2. "Beyond rule 1's frames, nothing else is allocated per call" was added in `7058518`
  (round 1); this round's fix landed in `a15383c`. M22's class count (round 3) shows a coroutine-start wrapper of 16 B (sync); this round's async
  count shows 24 B (`ContinuationImpl`, the driver in the context). Rule 2 said "nothing else". Fix (narrowed wording,
  +1 line): the wrapper named with both sizes (M22).
- **N5 nit** — §1.3 "Unlisted open issues … that stay open" table (19 rows at round 1, 37 now), SD-92 (3), §12, the
  class table's last row. Rows added in `b8cee26` and later; the table first in `a406a72`. Every issue in it (69) is in
  the issue ledger's section 13.7 (77) with the same reason, and the two copies had begun to drift in wording (#41,
  #432). One source decides it. Fix (deleted, −41 lines): a two-line pointer to the ledger's 13.7; the three references
  retargeted.

### Simplifications applied (no defect; the assignment's audit)

- **S1** — M21 deleted (`b8cee26`, re-stated in round 3): every number superseded by M22; its one live fact (JFR put
  140 B on the 40 B continuation and 17 B on the 96 B `Call`) moved into M22; SD-6, SD-9, §2.5 row 19, B.18 retargeted.
- **S2** — SD-6/§6.17 `-PjmhLatency` (`b8cee26`): a build-script branch and Gradle property only to drop the gate's
  flags; the JMH jar run by `java -jar` already carries none of them (probed). The latency run stays (approved §15);
  the option and five sketch lines go. The plan cites `-PjmhLatency` (lines 404, 429, 511 at this check): the plan's
  author must follow.
- **S3** — SD-8 (round 2/3): the inline restatement of M20's numbers narrowed to its conclusion.
- **S4** — SD-73 (`b8cee26`): the 288/840/680/160 B parenthetical narrowed to "552 B in the budget's prototype".
- **S5** — §6.2.3 intro (round 3): the stale 160 B prototype figure dropped; "What holds" drops the JFR aside SD-9 states.
- **S6** — SD-10 (`b8cee26`): the strongly-connected-component census narrowed to the one verified path.

### Evidence added

- The async gate scenario, unreached in round 3: 200 B on JDK 11 and 21 (limit 272 B, 72 B headroom), exact by class
  above; folded into M22, SD-6 and §6.2.3, with B.18 describing the run.

## Net line change per document (mine, by section line counts against `e2bddca`)

- Design: about −33 (§1.3 −41, M rows −1, SD-6 +2, SD-8 −2, SD-10 −2, SD-30 −1, SD-33 +7, SD-73 −2, §6.2.2 +1,
  §6.2.3 0, §6.2 tests +4, §6.17 −4, B.12 +2, B.18 +4).
- Spec ledger: 0 (two rows reworded). Issue ledger: 0.

## Suggestions (not applied)

- S7: SD-31's 407 rule is stated once but applied in two places (managed lambda, BYO wrapper); one internal wrapper.
- S8: §6.2.3 rule 3's restore on a thread holding an MDC map saves a copy per segment (`getCopyOfContextMap()`); with
  logback, a map emptied by `remove` is non-null, so that copy is per async segment. Not in the table; the gate's
  `slf4j-nop` never sees it.
- S9: SD-104's thread factory sets the context class loader "as `LeakDetector`'s reaper does" — a second copy of a
  five-line mechanism across modules; sharing needs the internal tier.
- Round 3's S1 (timer task as the leaf) and round 2's S1–S3 stand. A.6 duplicates the issue ledger's section 1 the way
  §1.3's table did (outside "since round 1").

## Kept and named (other angles own them; no deletion)

§1.4's M17/M18 rows and SD-31's long body (security); §10.8 (testing/completeness: every row a test); SD-12, §6.15,
§6.18 (contract); SD-27's composed-steps text and §6.2's race rows other than their run count (concurrency, testing);
SD-104's watchdog rules (robustness); SD-55's RFC departures (conformance); SD-98's hermetic-test detail (testing).

## Unreached

- `r8Run`: Google's Maven repository is still refused by this environment's proxy (`dl.google.com` 403), so SD-87's
  by-name-reach sentence (field updaters through R8) is unproven by a run.
- The async path that suspends (an executor hop, an incomplete transport stage): no gate scenario measures it and the
  approved margin (§15) covers the sync path; its §6.2.3 rows (leaf object, timer task, one task per resumption) hold
  by construction, not by count.

## For the plan's author and other angles

- The plan cites `-PjmhLatency` three times (S2 above) and "latency at S1's head" where SD-6 says `a204323` and S4.
- F1 moves PIPE-59's post-return check into the engine; the plan's S5/S6 tasks for OkHttp's interrupt branch move to
  S4's transport stage and fast path 1.
- F2 changes the race rows' run count; the plan's test tasks should follow.

## Skill feedback

`design.md`'s "fix at the owner of the invariant" found F1 (a runtime MUST implemented in one adapter); worth a line in
`design-rules.md`: a check a requirement puts on "the runtime" sits where every implementation's return passes, not in
a reference adapter. `performance.md` has no row for CI time added by tests (F2): a "run N times" multiplier on a
high-count race row was priced by nobody. Round 3's lesson (check a prototype's "every field" claim field by field)
applied again: rule 2's "nothing else" missed the start wrapper M22 itself measured. Not filed (no GitHub writes).
