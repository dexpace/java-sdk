# design-r5 — design-reuse-performance

Documents: the design, both ledgers (working tree over `344b327`, then over `d59599e` once the main session committed
mid-round; edited concurrently, every edit re-read its region first), and the plan where a fix changed a fact it states.
Read: the whole `e2bddca..344b327` diff of the three documents (`probes/design-reuse-performance-r5/r4.diff`, 1,986
lines), the round-5 working-tree diff as it stood, my round-4 report's open cells, the plan's §2.4 and §7 (Lincheck cap,
CI estimate). Skill references loaded: reviewing-prs `design.md`, `reuse.md`, `performance.md`, `later-rounds.md`;
designing-code `SKILL.md`.

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/design-reuse-performance-r5/`)

- `repo/` — round 4's JMH module plus `L5Pending.kt` / `L5PendingBenchmark.kt` / `L5TimerBenchmark.kt`: the engine
  prototype with an `executeAsync` stage not complete at registration (SD-25 (6)'s round-4 order: record, register,
  re-read), a leaf that is the callback, CAS state and resumption task, a two-field parking sync driver, today's
  `AsyncHttpPipeline` over the same fake. Gate flags (`-Pgate`: 1 × 200 ms / 2 × 200 ms, `-XX:-DoEscapeAnalysis
  -XX:-OptimizeStringConcat`). Logs `jmh21-l5final.log`, `jmh11-l5final.log`, `jmh{21,11}-l5d.log`, `-l5e.log`,
  `-timer.log`.
- `histo/Histo5.java` — Epsilon GC class histograms, 1,000,000 calls; `histo/GetCost.java` — a blocking
  `CompletableFuture.get`'s allocation (2,000 gets, JDK 11 and 21).
- `lincheck/` — Lincheck 4.0 timing: the round-4 region probe at 1 / 1,000 / 10,000 invocations and its plant at
  10 / 100 / 1,000; `EngineLincheck*.java`, two- and three-thread scenarios over the engine prototype, JDK 8u514 and 21.
- `okhttp-ic/IcCost.java` — OkHttp 5.0.0 bytes per call on the calling thread with no network interceptor, SD-31's
  interceptor reading the header first, and one rebuilding the request by route alone (raw local server, JDK 21).
- `races-8.log`, `races-21.log` — round 2's race model re-timed: 93 s (JDK 8) and 88 s (JDK 21) for nine models of
  100,000 rounds.
- The URL corpus prototype (`probes/security-r4/src8/Corpus.java`) timed: 981 rows in 0.86 s (JDK 8u514) and 0.79 s
  (JDK 21.0.13), JVM start included; all 14 plants 2.1 s.

| Measurement (B/op, JDK 21.0.13 = JDK 11.0.33 throughout) | Value |
|---|---|
| sync one hook, blocking fake: M22's 16 B driver / a parking 2-field driver | 176 / 184 |
| sync redirect + retry, blocking: same two drivers | 288 / 296 |
| suspension on a pending stage, by class | leaf 32, `UniWhenComplete` 40, returned `CompletableFuture` 24 = 96 |
| sync one hook / redirect + retry over a pending stage (stage's own 24 B excluded) | 280 / 392 |
| async over a pending stage: empty or one hook (leaf as task / separate task); redirect + retry | 296 / 320; 408 |
| today (`a204323`) async over the same fake: `AsyncHttpPipeline.of` / one step / `DefaultAsyncRetryStep` | 0 / 48 / 352 |
| blocking `CompletableFuture.get` (`HttpClient.send`'s wait, javap-verified on JDK 11 and 21) | `Signaller` 48 |
| a deadline timer armed and cancelled (`ScheduledThreadPoolExecutor`, removeOnCancel) | 113 |
| OkHttp call: no interceptor / presence-first / rebuild by route | 5,992 / 6,064 / 6,408 B per call |
| Lincheck 4.0, JDK 8u514: region probe 1 / 10,000 inv; engine 3-thread scenario per run at 1,000 / 10,000 | 2.8 s / 28 s; 6.7 s / 18 s (≈5 s JVM start) |

## Matrix

Columns: A simplest mechanism / is the text needed; B each policy decided once; C reuse; D per-call allocation; E gate
and test reach, CI cost; F extensibility.

| Row (moved in round 4, or assigned) | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| SD-25 (6) register-then-re-read; (7) leaf clears its own timer | needed (B.20) | ok | — | ok: same objects on the common path (prototype implements it); extra 64 B only on the cancel path | **F1** unreached by gate → stated | — |
| SD-26 rejection through `Call.cancel` | needed | ok (one unwind) | ok | ok: region table only on rejection | ok (§10.9 row) | — |
| SD-27 hooks live to the next attempt; close swaps back | needed (B.20) | ok | — | ok: CAS on a field; retention of one attempt's hooks during backoff only | ok | — |
| SD-33 check in the engine (round 4 F1, round 5 cancel) | ok | ok (one owner) | — | ok: flag read on fast path 1; region table only when interrupted | ok | ok (third-party transports) |
| SD-31 OkHttp network interceptor (round 4; round 5 narrowed to tunnels) | security's; kept | ok | ok | measured: +72 B per OkHttp call (one `RealInterceptorChain` per interceptor), +344 B more if it rebuilds without checking for the header; **S1** | — | — |
| SD-31 null body read as empty at three readers | kept | suggestion S2 (one helper) | S2 | ok (407 path only) | ok (§10.3 row) | — |
| §6.2.3 table, async + pending-stage rows | **F1** whenComplete's 64 B unlisted; task per resumption avoidable | ok | — | **F1** measured | **F1** | — |
| §6.2.3 "What holds", §11 engine row, SD-6 numbers | **N1** headroom 32 B with a driver that cannot park | — | — | **N1** | ok | — |
| SD-6 / §3 row 19 / A.1 row 5: approved §10.2 "no configuration…" | **F1** exceeded unflagged on the suspended path | ok | — | **F1** | **F1** | — |
| §10.9 Lincheck test (new) | needed (concurrency's; repeated findings) | ok | ok (maintained library) | — | **N2** no invocation bound in the design; ≈ 18 s per scenario at default × 77 | — |
| §11 CI-time row | **N2** prices only the gate; lever names a contract wait | — | — | — | **N2** | — |
| §6.2 race rows (round 4 F2) | ok | — | — | — | ok: ≈ 9–10 s per 100,000 (re-timed 88–93 s / 9 models) | — |
| §10.5 URL corpus (new) | ok: one generated test replaces hand rows in three suites | ok | ok (OkHttp as oracle, test-only) | — | ok: ≈ 1 s per task (981 rows, JDK 8 and 21) | — |
| §10.6 plants consolidated, §10.8 rows moved, §10.5 "costliest" list → pointer | ok (deletions) | ok | ok | — | ok | — |
| §7.3 two new sweep greps | needed (113 lines outside the first three) | ok | — | — | — | — |
| §6.17 build sketch, SD-8, SD-9, SD-10, M21 deletion (round 4 S1–S6) | ok (held: no `jmhLatency`, no M21 left in specs or plan) | — | — | — | — | — |
| Spec ledger RETRY-50, REDIR-29 (round 4 N3) | ok | ok | — | ok | ok | — |
| Spec ledger NFR-18, PIPE-55/56, OBS-45, EVT-2 | ok: NFR-18 promises scenarios, not every configuration | ok | — | ok | ok | — |
| Issue ledger #525 | reworded with F1 | ok | — | — | — | — |
| §1.4, M15–M18, SD-40/41/46/70, SD-92/94 advisories (security/process) | kept, named | — | — | ok (redaction only when observed) | — | — |
| testOnJdk21's added suites (engine on virtual threads, §6.7 classes, corpus, kit, JDK contract) | — | — | — | — | unreached (no code to time; the plan's §7 estimates them) | — |
| `r8Run` | — | — | — | — | unreached (`dl.google.com` 403 through this proxy, seen again this round) | — |

## Findings

- **F1 issue** — §6.2.3 (intro, table rows "Async call" and "A non-blocking transport's stage not yet complete",
  "What holds"), SD-6, §3 row 19, A.1 row 5, header. Text added in `7058518` ("Every other call spends the 160 B
  margin", "one task per resumption after the first"), `b8cee26` (the pending-stage row), `d93fad2` ("§6.2.3 budgets the
  engine's per-call objects to fit"). Round 4's unreached cell, now reached. The design says every non-fast-path call
  fits the margin and the pending-stage row costs "one leaf object". Measured: a suspension costs 96 B (leaf 32 B plus
  `CompletableFuture.whenComplete`'s 40 B node and 24 B returned stage), every engine call through the JDK transport
  suspends (SD-33), and `sendAsync` adds 296 B to the transport's future where today's `AsyncHttpPipeline` adds 0 B
  (48 B with one step). Consumer and result: an application on the JDK transport with no slot (sync with one hook,
  async empty or with hooks), or async with a deadline and a scheduler (+113 B timer) even with Redirect and Retry,
  allocates more than approved design §10.2's "today's equivalent plus the margin" (24 B, 136 B, 88 B, 9 B over), and
  the maintainer asked to confirm the margin is told it fits. No mechanism can meet the rule there within the approved
  async contract (`Call` + `CallFuture` alone are 136 B; the callback's 64 B is `CompletableFuture`'s). Fix (added text,
  narrowed claims): M23 states the measurement; SD-6 states the excess and marks it **needs maintainer confirmation**
  (recommended: accept; refused: sync blocks in `execute`, async gets its own margin); §6.2.3's rows corrected, the leaf
  made the resumption task (a measured 24 B saving, SD-25 (4) says so), and "What holds" states that no scenario or
  count reaches a suspended stage; header, §3 row 19, A.1 row 5, §11, issue ledger #525 follow. No gate scenario added.
- **N1 nit** — M22-derived headroom in §6.2.3 "What holds", §11, SD-6, §4.11 (text from `e03fd41`, `b8cee26`): M22's
  sync driver held only the result (16 B) and cannot park; one holding the owner thread and a one-slot mailbox is 24 B,
  measured, so every sync scenario is 8 B higher (`oneHook` 184 B, headroom 24 B not 32 B; `redirectRetry` 544 B not
  552 B). Fix (narrowed numbers): M23 states it; SD-6 adds the 8 B; the three headroom figures updated; the plan's
  "176 B" line updated (small edit). A filled round-4 cell, but a measurement statement, not normative text, so it does
  not widen the round.
- **N2 nit** — §11 "CI time" row (`b8cee26`) and §10.9 (`344b327`). The row priced only the gate (~14 s) and named a
  contract row's real-clock wait as the first trim, while the round-4 additions cost more: the 100,000-race rows about
  1 min (more under Kover, the plan's §7), §10.9's Lincheck at its default 10,000 invocations about 18 s per three-thread
  engine scenario on JDK 8u514, so §B.20's 77 scenarios ≈ 23 min against the step's 10. The plan caps the task at 60 s;
  the design did not say so. Fix (reworded, +3 lines): §10.9 states the cap with the measured cost; §11's row names the
  race rows and the cap, points to the plan's §7 estimate, and lists §10.9's invocations first as the lever; B.20 gains
  the timing.

## Suggestions (not applied)

- S1: SD-31's interceptor should read `Proxy-Authorization` before the route: a rebuild-by-route form costs +344 B on
  every call it rebuilds (now: every tunnelled call), presence-first nothing beyond OkHttp's own +72 B per interceptor.
- S2: the JDK transport's three `HttpResponse.body()` readers each map null to empty: one helper.
- S3: the sync driver could be created at the first suspension only (a non-suspending sync call would allocate none,
  −24 B on every gated sync scenario).
- Round 4's S7–S9 and round 3's S1 stand.

## Net line change (mine)

- Design: about +40 (header +1, M23 +1, SD-6 +12, SD-25 0, §6.2.3 +2, §10.9 +3, B.18 +14, B.20 +6, the rest reworded).
- Issue ledger: 0 (#525 reworded). Spec ledger: 0. Plan: 0 (one statement reworded, §3.x S4 exit).

## Unreached

- `r8Run` (Google's Maven repository refused by this proxy).
- `testOnJdk21`'s added suites' time: no engine or kit code to run; the plan's §7 estimate is the only figure.
- Configurations no scenario reaches beside the suspended stage, priced by §6.2.3's table alone: an interceptor (a
  `Chain` and nested driver per invocation) and a nested pipeline under `asTransport()` (its own `Call` and driver, and
  since round 5 the outer call's region table per call for its registration). Not prototyped this round.

## Decisions marked "needs maintainer confirmation"

- SD-6: the excess of a call suspended on a non-blocking transport's stage over approved §10.2's rule (recommended:
  accept).

## Skill feedback

`performance.md` step 5 ("hold each cost the change states to a run on an input where it can occur") found F1: the gate
held scenarios, never the configuration (a pending stage) every JDK-transport call takes; worth a rule that a gate's
scenario list is read against the configurations the approved rule covers, naming the ones outside it. `design.md`'s
"weigh against alternatives" found the leaf-as-task saving. No row prices CI time added by a model checker or a
"run N times" multiplier (round 4's note stands). Round 3's lesson recurred: a prototype's "every field" claim covered
the `Call` but not the driver it called "sync driver 16 B". Not filed (no GitHub writes this round).
