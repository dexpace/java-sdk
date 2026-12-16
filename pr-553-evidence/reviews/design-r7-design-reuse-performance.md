# design-r7 — design-reuse-performance

Documents: the design, both ledgers and the plan's gate and CI-time steps, at `d32af9c` and then the working tree as
the other reviewers changed it (main-session commits `1ad9c85` … `b765263` seen; my one edit re-read its region first).
Read: the whole `5290649..d32af9c` diff of `docs/superpowers/` (`probes/design-reuse-performance-r6/r7/r6.diff`, 1,483
lines; the design's part deep; the plan's §1.1, §2.4, §3 S4, §4, §7 and §8 deep; the issue ledger's #525 row and the
spec-ledger rows round 6 changed, REDIR-14, PAGE-19, TRANSPORT-30, CALL-4, PIPE-59, TRUST-8, broad). My round-6 report
left no cell open but `r8Run`. Last, I re-read SD-26, SD-27, §6.2, §10.9 and §B.20 as the concurrency angle left them
this round, and re-priced them. Skill references loaded: reviewing-prs `design.md`, `reuse.md`, `performance.md`;
designing-code `SKILL.md` (and the headings of `design-rules.md` and `deciding-once.md`).

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/design-reuse-performance-r6/r7/`)

- `aqs/AqsFlag.java`: a thread with its interrupt flag set waits for a `ReentrantLock` that another thread holds, by
  `lock()` and by a `tryLock()` loop that yields. 200 waits per JDK on 8u514, 11.0.33, 17.0.21 and 21.0.13.
- `repo/…/L6Nested.kt` and `L6NestedBenchmark.kt` (round 6's JMH prototype) plus a variant that registers the nested
  call's cancel as one `onAbort` hook of the outer call, never removed (my round-6 S2). Run with the gate's flags on
  JDK 21.0.13 and 11.0.33: `jmh21-l7.log`, `jmh11-l7.log`.
- `trim/PerBudget.java`: runs the concurrency angle's ten round-6 Lincheck scenarios (its prototype in
  `probes/concurrency-robustness-r6/lin/`, used read-only) in one JVM, each at 200 invocations and each at twice the
  invocation where its latest plant fails. Three JVMs each, JDK 8u514, load average 1.1 to 2.6: `trim/per-budget.log`.
- The same prototype's `CtwProbe` for a check-then-write, once with `getAndUpdate` and once with a `compareAndSet` loop
  (JDK 8u514).
- `resolver/ResolveAlloc.java`: bytes allocated per link resolution. Compares `a204323`'s Redirect
  (`base.toURI().resolve(loc).toURL()`) with a sketch of SD-59's resolver: `URL(base, ref)`, the query-only rule,
  RFC 3986 §5.2.4 dot-segment removal, a `java.net.URI` check and a host check. Run with escape analysis and C2's
  string-concatenation optimisation off, JDK 21.0.13 and 11.0.33.

| Measurement | Value |
|---|---|
| A flagged thread waiting for a held lock: flag read clear while waiting / flag set after acquiring | `lock()` 200/200 / 200/200; `tryLock()` loop 0/200 / 200/200 (every JDK) |
| Bytes the waiting thread allocated during a contended wait | `lock()` 64–102 B (AQS nodes); `tryLock()` loop 0–1.3 B |
| Nested pipeline of one hook under one of one hook: registered in the region table / as an `onAbort` hook / unregistered | 536 / 384 / 368 B per call (JDK 21 = JDK 11); `a204323` nested 96 B |
| Ten round-6 scenarios at 200 invocations / each at twice the invocation where its latest plant fails | 40.6–51.1 s / 30.4–34.8 s (one JVM, JVM start excluded) |
| Check-then-write explored by Lincheck 4.0 | `getAndUpdate`: 108 invocations, no failure; `compareAndSet` loop: failed at 10 |
| Bytes per link resolution, `a204323` / SD-59 sketch (`/v2/items?page=2`, `?page=2`, `../x`, absolute) | JDK 21: 1,968/1,776, 1,864/1,856, 1,736/1,272, 1,496/1,280; JDK 11: 1,968/1,776, 1,904/2,000, 1,744/1,448, 1,496/1,280 |
| Base `Build` step, re-derived from `main-build-seconds.tsv` | 73 runs with a `Build` step, 55–280 s, median 163 s |

## The assignment: round 6's protocol machinery, priced

For each mechanism round 6 added: would a consumer get a wrong result without it, and does it move the allocation
budget or the CI-time figure?

| Mechanism | Wrong result without it? | Allocation budget | CI-time figure | Verdict |
|---|---|---|---|---|
| SD-27: a thread takes the region table's lock by a `tryLock()` loop that yields, never `lock()`. This round it covers every acquisition, and the loop yields. | Yes. `lock()` hides a waiting thread's own interrupt from the cancel (`AqsFlag`, 200/200 on four JDKs). The cancel then counts its interrupt as delivered, and the exit clears the thread's own interrupt (PIPE-59, ASYNC-4). | No move. The table exists only after a cancel, a fork, a bound call or a second thread, and no gate scenario creates one. A contended `lock()` allocates AQS nodes (64–102 B) and the loop allocates none, so the loop is cheaper. M24's registration takes the lock uncontended, so it stays at 536 B. | No move. Its plants fail inside scenarios already priced (`priorFlag`, and this round's `crossCall`). | Kept. It is the smallest mechanism that keeps the flag readable: `lockInterruptibly()` and `tryLock(timeout)` throw on a set flag, and reading the flag before `lock()` leaves a window open. |
| §10.9: the per-call state is updated by `compareAndSet` loops, never lambda-taking updates | Indirectly yes. With `getAndUpdate`, Lincheck never interleaves a read and the update after it (`CtwProbe`: 108 invocations, no failure; a `compareAndSet` loop fails at 10). So a real race there would pass the test unseen. | No move. M22's prototype already updates by `compareAndSet`. A capturing lambda passed to `getAndUpdate` would allocate under the gate's flags, which turn escape analysis off. | None. | Kept. Plan §2.4's new `git grep` makes the rule reach code that S4 commit 6 writes from SD-27. "(SD-27)" in §10.9 names the state the rule covers, so no edit is needed. |
| SD-27: the cascade passes the parent's abort on, so a call-deadline abort is the bound call's own (SD-21, CALL-6) | Yes. Without it a bound call ends with `InterruptedIOException`, not `DeadlineExceededException` (CALL-6). Its own timer would race the cascade, so the result would vary from run to run. The concurrency angle's ordered probe ended the bound call cancelled in 100/100 runs. | No move. The kind is a flag, not an object, and it applies only on a cancel. | One added scenario (`boundKind`, about 5 s), priced in the twelve-scenario figure. | Kept. |
| SD-59: the RFC 3986 resolver and refusal of malformed targets (round 6), extended this round to `////`, registry-based hosts and ports | Yes. The design's own probes show that at `a204323` `?page=2` reaches another resource, `/v1/../v2` is sent as written on the JDK transport, and `//` and `///h/p` reach a host the base never named through OkHttp. | No move. It runs only on a redirect hop or a page, and no gate scenario redirects. The sketch allocates no more than `a204323` per resolution (table above). | Negligible: unit rows, plus one contract row with three redirects. | Kept. A direct RFC 3986 §5.2.2 over `java.net.URI`'s components would be no simpler: it needs the same two corrections. |

## Matrix

Columns: A = the simplest mechanism, and whether the text is needed; B = each policy decided once; C = reuse; D = cost
per call; E = CI cost and whether the gate reaches the code; F = extensibility.

| Row | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| SD-27 `tryLock` loop (r6; widened r7) | ok, needed (above) | ok: one rule, "every acquisition" | ok (JDK's `ReentrantLock`; `Thread.onSpinWait` is Java 9+ and unusable here) | none on the gate path; loop CPU 13–30 µs at the median (the concurrency angle's `hold.log`) | ok | ok: covers any later region kind |
| SD-26 nested driver's wait (r6; my r6 S4, yield adopted r7) | ok: without the yield a virtual thread held its carrier for over 5 s (concurrency angle's `vtspin.log`) | ok | — | none on the gate path; loop CPU lasts as long as the cancel's hooks | ok | ok |
| §10.9 `compareAndSet`-loop rule (r6) | ok, needed (above) | ok: §10.9 decides it; plan §2.4's grep reaches the code | ok | no move | ok | ok |
| SD-27/SD-21 cascade carrying the abort (r6; widened r7 to a region end reading the bound-to calls' flags) | ok, needed | ok | — | no allocation; walking the parent chain is a few reads. A parent reference fits M22's 104 B `Call`, whose prototype carried a spare reference slot (`hookList`) | `boundKind` scenario, priced | ok |
| S2: nested call as an `onAbort` hook (my r6 suggestion) | decided by the concurrency angle: rejected (SD-27 *Rejected*: CALL-7's order, a hook may not interrupt, two cascade mechanisms) | ok: one cascade mechanism | — | measured 384 B against 536 B (M24 now states it); SD-6's 280 B and 120 B excesses stand | — | — |
| SD-59 resolver and refusal (r6, r7) | ok, needed (above) | ok: one function for Redirect and the paginator (plan S6 R1, S8 P1) | ok: no RFC 3986 resolver at `a204323` (`git grep -i 'dot.?segment\|removeDot'` finds none in main sources); `sdk-core` admits no URL library | ≤ `a204323` per hop (probe) | ok | ok |
| SD-6, M24, SD-24, §6.2.3, header, §3 row 19, A.1 row 5, §11 row 1; issue ledger #525; plan §1.1 SD-6 row (r6) | ok: arithmetic re-checked (256 − 208 = 48 B; 536 − 256 = 280 B; 536 − 416 = 120 B; 72 B = 32 + 24 + 16) | ok: every statement agrees | — | ok | ok: no scenario reaches either configuration, as stated | ok |
| §6.17 base figure (r6; refined r7 to "73 of the 74") | ok | ok: design §11 and plan §7 agree | — | — | re-derived: 73 runs, 55–280 s, median 163 s | — |
| §11 CI row, plan §2.4, §4 stop rule 2, §7 CI estimate (r6, re-priced r7) | ok | ok: twelve scenarios at 50–70 s in design §11, plan §2.4 and plan §7; 235–280 s and 350–395 s add up from 163 s and 280 s plus 70–115 s | — | — | ok: twelve scenarios at 46.7–50.0 s (concurrency angle); the trim lever is real (ten scenarios 40.6–51.1 s → 30.4–34.8 s trimmed, my probe) | — |
| §6.2 race rationale (r6 N1) | ok: 10 × 3 × 2 × 1.8–5.1 s = 1.8–5.1 min, "some 2 to 5 minutes" | ok | — | — | ok | — |
| §B.18 (M24 method, the race shape), §B.20 (per-call floor, the prototype, lambda-taking updates, `lock()`) | **N1** (below), otherwise ok | ok | — | — | ok | — |
| §10.9's ordered tests (r6, r7) | ok | ok | — | — | under 1 s each, real threads with latches; inside the 50–70 s slack | — |
| SD-31's interceptor (my r6 S1, S5) | decided below: no text | ok | ok | transport's own, outside the gate | — | ok |
| SD-24's `Chain` and the nested driver (my r6 S3) | decided below: no text | ok | — | −16 to −24 B, excess still over the margin | — | — |
| Spec-ledger rows changed in r6 (REDIR-14, PAGE-19, TRANSPORT-30, CALL-4, PIPE-59, TRUST-8) | ok | ok | — | — | — | — |
| `r8Run` | — | — | — | — | unreached: Google's Maven host refused (the proxy logged `dl.google.com:443` 403 again this round) | — |

## Findings

- **N1 nit**: §B.20, the paragraph on the per-call-state prototype ("Ten scenarios of two or three threads, one per
  race §10.9 lists"). The text came from `89ee3e6` and went stale this round: §10.9 now lists twelve races, so the
  sentence implied §10.9 had ten. This text is evidence the plan's CI-time estimate cites. Fix: reworded to "each a
  race §10.9 lists, every plant reverting one fix". Net 0 lines; the two wrapped lines are 115 and 118 characters.

No `issue:`. The assignment's four mechanisms are needed, and none moves the allocation budget or the CI-time figure
except through the two scenarios the concurrency angle added, which design §11 and plan §2.4 and §7 now price at
50–70 s.

## Round-6 suggestions, decided under the convergence rules

- **S1** (SD-31's interceptor checks for `Proxy-Authorization` before rebuilding the request): not adopted, no text.
  SD-31 does not prescribe an unconditional rebuild. A competent builder can check presence first without being told.
  The 344 B is the OkHttp transport's own cost on a tunnelled call, outside approved §10.2's gate, and no consumer
  result changes.
- **S5** (install the interceptor only on clients that can tunnel): rejected. A second install path and its test rows
  would save 72 B of OkHttp's ~6 KB per call, only on clients pinned to `NO_PROXY` or SOCKS, outside the gate, and no
  consumer result changes.
- **S3** (merge `Chain` and the nested driver): not adopted, no text. It is correct, because `proceed` is re-callable
  (PLUG-12) and each nested coroutine ends before `proceed` returns, so one driver per `Chain` could be reset. But the
  saving (−16 to −24 B per `proceed`) leaves the interceptor's excess over the margin (48 B → 24–32 B), so SD-6's
  confirmation is unchanged. SD-9's count names the classes if the builder wants it.
- **S2** (nested call as an `onAbort` hook): measured (384 B against 536 B), then decided by the concurrency angle:
  rejected in SD-27, with M24 and §B.18 now stating the measurement. I agree, for the reason the simplicity rule gives:
  one cascade mechanism for three kinds of bound call.
- **S4** (yield in the nested driver's wait): adopted by the concurrency angle. Without the yield, a virtual thread
  held its carrier against the cancel it waited for, so this was a correctness defect, not only a cost.

## Questions for the next round (not my angle, not probed)

- **question:** SD-59's round-7 refusal of hosts that `java.net.URI` reads as registry-based (`my_host`): OkHttp
  followed these at `a204323` and will now return the 3xx (§8.3 states the break). The JDK transport throws an
  unchecked `IllegalArgumentException` for the same URL sent directly (SD-29). Is a single outcome across transports
  worth losing a follow that OkHttp completed?
- **question:** the delivered response's internal abort handle (SD-27, SD-83) when a nested pipeline's response passes
  out through the outer engine. If the outer engine writes the field after the inner one, an SSE stream closed from
  another thread fires the outer attempt's hooks. The inner transport registered its native abort on the inner call,
  so those hooks would not reach it. The design does not say which engine writes the field.

## Suggestions (not applied)

- Plan §2.4's grep for lambda-taking updates covers all of `sdk-core/src/main`. Any unrelated `updateAndGet` would stop
  `interleavingTest` runs from counting. Narrowing it to the per-call state's files, once they are named in S4, would
  be enough.
- §6.2's 100,000-race rows aligned by spinning took 0.2–0.6 s against 1.8–5.1 s with a `CyclicBarrier` (§B.18). That
  would save 10–27 s on `sdk-core`'s path, but §B.12's kill rates were measured with the barrier, so they would need
  re-measuring. Not needed: the figure stays under the 480 s trigger.
- Earlier rounds' suggestions stand.

## Net line change (mine)

Design 0 (one sentence reworded). Plan 0. Issue ledger 0. Spec ledger 0.

## Unreached

- `r8Run` (named environment limit: Google's Maven host is refused by this proxy).
- None else. Every round-6 hunk in my angle's documents was read, and each assignment item was probed or decided above.

## Decisions marked "needs maintainer confirmation"

None added or changed. SD-6 stands as round 6 left it: the 160 B margin, and the excesses for a suspended call, an
interceptor (48 B) and a nested pipeline (280 B, or 120 B with a margin per pipeline). The rejected S2 leaves those
numbers unchanged.

## Skill feedback

`performance.md` step 5 ("hold each cost … to a run") was what made me measure two things. First, the CI fallback's
trim lever, which I expected to be a no-op because a `runConcurrentTest` call has a fixed cost; it saved a quarter to a
third of the time, so measuring kept a correct lever from being deleted. Second, the S2 alternative's bytes. Missing:
nothing this round needed. Not filed: no GitHub writes this round.
