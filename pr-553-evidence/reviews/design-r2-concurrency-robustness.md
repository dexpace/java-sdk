# design-r2 — concurrency-robustness

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (system design only; ledgers ignored as
instructed), base `a204323`. Skill references loaded: `java-sdk-reviewing-prs/references/concurrency.md`,
`robustness.md`, `java-sdk-designing-code/references/design-rules.md`, `docs/architecture.md` "Cancellation" and
"Lifecycle".

Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r2/`
- `engine/Races.kt` (Kotlin 2.4.0 compiler, `-jvm-target 1.8`; `engine/races.log`), 100,000 barrier-aligned races per
  model on JDK 8u514, 11.0.33, 21.0.13, 4 cores:
  - A region exit vs cancel (lock-free owner field, table published by the cancel): stale interrupts after leaving =
    0 / 0 / 0, with the table published held AND unheld (snapshot under the lock is what matters).
  - A2 flag set before the region: "delivered = interrupt() called" lost the prior flag 1,000/1,000 on each JDK;
    "found clear and set" 0.
  - B leaf registers then suspends vs cancel (stage never completes): lost wake-ups 99,250 / 97,997 / 97,964; with a
    flag re-read after registering: 0.
  - C onAbort list+flag vs fire: hook never run 42 / 39 / 30; CAS field + marker: 0 (no double runs either way).
  - D delivery vs cancel, check-then-act: both acted 9 / 27 / 15; one CAS word: 0.
- `watchdog/Watchdog.java` (`watchdog/watchdog.log`, JDK 8/11/21): default-policy STPE never shut down keeps its thread
  (1 alive 3 s after last task); `allowCoreThreadTimeOut(true)` + 1 s keep-alive: 3 s task fired at 3,001–3,002 ms,
  thread gone 1.5 s later, restarts on demand, cancelled 30 s task leaves no thread/queue; `schedule` after `shutdown`
  → `RejectedExecutionException`; forced interleaving: read N's `cancel(false)` returned `true` though the task was
  running, an "armed"-flag task closed read N+1's stream early, a deadline-claim task did not.
- `jdkabort/DeliveredAbort.java` (`delivered.log`, JDK 11.0.33/21.0.13): `cancel(true)` on the completed `sendAsync`
  future returned false and a blocked body read waited 4,989/4,990 ms for the server; closing the body `InputStream`
  ended it at 306/304 ms.
- `reactor/MonoRace.java` (reactor-core 3.8.5; `monorace.log`): `Mono.fromFuture` dropped a delivered value racing a
  dispose 104/100,000 (JDK 8) and 562/100,000 (JDK 21); with `doOnDiscard` 0.
- `kx/AwaitRace.kt` (kotlinx-coroutines 1.11.0; `await.log`): `await()` dropped 66/50,000 (JDK 8), 168/50,000 (JDK 21);
  `suspendCancellableCoroutine` + `resume(v) { close }` 0.

## Priority: the rewritten per-call state (§6.2.3, SD-24/25/26/27/40/9)

Verdict on the lock-free handshake wording: the region handshake as worded (owner field by CAS, table + lock
published by the first cancel or second thread, cancel snapshots and interrupts under the lock, a failed exit CAS
leaves under the lock) is race-free for stale interrupts: probe A, 600,000 races, 0 stale, either publication order.
Its claim "leaves after the cancel's interrupt, never before it" was imprecise (a thread may leave before the
snapshot and then is not interrupted); reworded. Every other transition the rewrite made lock-free had no protocol, and
four of them lose or double an event under some interleaving (findings 1–4).

Interleavings and the invariant / test holding each (all in §6.2 tests or §10.6 now):

| Pair | Invariant (where) | Test |
|---|---|---|
| completion × cancel | leaf CAS (SD-25 (3)); delivery vs abort on one flags word (SD-27) | completion/cancel race; delivery race (100,000/run) |
| completion × deadline | leaf CAS; timer reaches leaf only via a field the winner clears (SD-25 (7)) | deadline grid; recorded-timer row |
| completion × late response | CAS loser closes (SD-25 (3)) | completion/cancel race close counts |
| cancel × leaf entry | register, then re-read flags; cancel sets flags, then reads leaf (SD-25 (6)) | leaf-entry race (awaitStage, 1 h delay) |
| cancel × region exit | snapshot under table lock; exit CAS fails → leave under lock (SD-27) | poisoning test, deterministic + race |
| cancel × region entry | entry under table lock checks flags, throws (SD-27) | WaitsTest "cancel before it starts" |
| cancel × onAbort registration | one CAS field, markers; registration on marker runs hook (SD-27) | registration race (100,000/run) |
| cancel × delivery / late timer | done vs abort CAS on flags word (SD-27) | delivery race; late-timer row |
| cancel × resumption running on executor | next leaf's flag re-read; done CAS fails → close | cancelled grid on pool rows |
| rejected resumption × Retry/cancel | call cancelled before the unwind; leaf already claimed; later leaves end at once (SD-26) | rejection row with Retry: no 2nd attempt |
| attempt deadline × next attempt | leaf winner fires the attempt's hooks before handing the resumption; attempt marker cleared at next attempt (SD-27) | attempt-deadline grid rows |
| prior interrupt × cancel | delivered = found clear and set (SD-27) | prior-flag interleaving |
| fork / bound side call × owner return or cancel | registration under table lock, refused or cancelled (SD-27, SD-51) | ForkTest owner-return race |
| SD-21 blocking await × cancel | the await is a blocking region | cancelled grid "awaiting an authenticator's stage" |
| SSE cross-thread close × JDK read | abort handle closes the JDK body stream (SD-32, SD-83) | contract stalled-SSE close row |
| watchdog task × read return | deadline claim by CAS (SD-104) | IdleTimeoutInputStream race + forced interleaving |

## Matrix

Columns: A shared state + guard · B interrupt discipline · C cancel caller→work · D failure work→caller ·
E completion/cancel race, late response · F limits on hostile input · G leaks (closes, timers, threads) ·
H dispatch rule · I deadline arithmetic.

| Row | A | B | C | D | E | F | G | H | I |
|---|---|---|---|---|---|---|---|---|---|
| Engine / `descend`/`proceedFrom` (SD-24) | single main path; per-call fields now each CAS or owner-confined (§5.2) — ok | — | via leaves/regions — ok | SD-23 — ok (r1 issue 7 holds) | — | `maxRetries(10_000)` row — ok | PIPE-52 — ok | ok | — |
| Leaves (SD-25) | CAS on leaf state (now AtomicInteger subclass) — ok | — | **issue 1** (lost wake-up; r1 miss, cell C) fixed | ok | ok (r1 issue 1 holds) | — | (7) — ok | (4) — ok | — |
| SyncDriver (SD-26) | one-slot mailbox — ok | park not a region — ok (r1 issue 3 holds) | ok | ok | timed-park expiry via leaf CAS — ok | — | ok | ok | real time vs clock — stated |
| AsyncDriver (SD-26) | — | — | ok | **issue 2** (rejected resumption retried; r1 miss of my own fix, cell D) fixed | ok | — | ok | rejecting thread list incomplete — **nit 1** fixed | — |
| Claim / SdkTask (SD-26/51/57, §5.2) | runner CAS (FutureTask-style) — ok | handshake — ok | ok | ok | late AutoCloseable closed — ok | bounded pools — ok | ok | — | — |
| Regions handshake (SD-27) | lazy table — probed race-free (0/600,000); wording **nit 2** fixed | **issue 5** ("delivered" undefined; r1 miss, cell B) fixed | entry after cancel unstated — part of **issue 1** fixed | ok | ok | — | ok | ok | — |
| `onAbort` (SD-27) | **issue 3** (no lock-free protocol; regression from the lock removal) fixed | — | ok | throwing hook isolated — ok | attempt abort before resumption — fixed with issue 3 | — | dropped per attempt — ok | hook thread stated — ok | — |
| Delivery vs abort, `CallFuture` (SD-27) | **issue 4** (no atomic decision; r1 miss, cell E) fixed | — | ok | ok | ASYNC-5/20 — ok | — | ok | — | — |
| Side-call/fork cascade (SD-27, SD-51) | **issue 6** (registration vs cancel/owner return unguarded) fixed | — | ok after fix | — | late result closed — ok | — | removed on end — ok | — | — |
| `Sender` defaults (SD-14) | SdkTask — ok | #259 holds with issue 5's definition | ok (r1 issue 8 holds) | REE via future — ok | ok | — | ok | — | — |
| Deadlines (SD-21) | long nanos — ok | — | **issue 7** (blocking await outside a region; r1 miss, cell C) fixed | attempt vs call — ok | late timer — ok | — | — | — | saturating, never negative — ok |
| Waits (SD-50) | — | restored — ok | ok; cancel-before row added | ok | — | 365-day slices — ok | — | — | ok |
| Side pipeline (SD-52) | PUBLICATION lazy — ok | — | bound — ok | — | — | — | — | — | — |
| Event-loop rejection (SD-53) | `ClassValue` — ok | — | — | — | — | — | — | wrapped loop stated — ok | — |
| Retry (SD-55) | — | flag before re-send — ok | backoff cancellable after issue 1 | — | — | clamps, `maxWait` — ok | close before wait — ok | — | call deadline — ok |
| Token cache (SD-57) | CHM + stamp, insert lock — ok | — | dependent copies — ok | restart rule — ok | — | 64 keys, back-off — ok | — | — | starter's bound — ok |
| Events / `Monitor` (SD-70/71) | COW, ThreadLocal — ok | — | — | caught — ok | close vs delivery stated — ok | re-entry stated — ok | — | engine raises — ok | — |
| Logging observer (SD-63) | once-guard, short lock — ok | — | — | — | — | preview cap — ok | ok | — | — |
| OkHttp transport (SD-30) | — | M4 — ok | onAbort — ok | classify — ok | `exit()` true → close — ok | ≥ 1 ms — ok | — | Okio watchdog — ok | ok |
| JDK transport (SD-32) | — | ok | **issue 8** (delivered body abort relied on the native cancel, a no-op once headers arrive; r1 miss, SSE row cell C) fixed | ok | JDK 11 late response — ok | — | ok | ok | ≥ 1 ms — ok |
| JDK body watchdog (SD-104) | **issue 9** (reused task ABA, cancel of running task) fixed | flag alone — ok | — | REE unchecked after close — **issue 10** fixed | — | default 10 s — ok | **issue 10** (thread per never-closed transport; first-use vs close race) fixed | thread CCL (#487, another reviewer) — ok | — |
| SD-21/30 vs SD-104 SDK timer thread | — | — | — | — | — | — | — | contradiction — **nit 3** fixed | — |
| SSE parser / stream (SD-83) | one atomic state — ok | — | JDK path via issue 8 | — | — | unbounded line stated — ok | ok | — | — |
| Adapters (SD-80–82) | — | — | ok | — | Reactor/kotlinx late-value drop: reached now (r1 unreached); defects found by probe, already fixed concurrently by another reviewer (#271); my probes corroborate | — | ok | — | — |
| Paginators (SD-84) | sequential page ownership — ok (r1 unreached, now reached: base closes a page on the walk's thread after `accept`; a cancel aborts only the in-flight fetch) | — | #237 — ok | — | — | `maxPages` — ok | ok | consumer on executor — ok | — |
| Context propagation (SD-47/48) | save/restore — ok | — | — | — | — | — | — | per segment — ok | — |
| SD-99–SD-103, SD-105–SD-107 | no new shared state (SD-105's dedup set unchanged from base, soft-bounded); SD-102 spans ended on engine threads — ok | — | — | SD-107 zero reads throw — ok | — | SD-107 loops bounded — ok | — | — | SD-98 overflow → null — ok |
| §6.2 / §10.6 tests | rows added for every invariant above | | | | | | | | |
| §9.2 docs | architecture.md Lifecycle row names the watchdog's lifecycle — **nit 4** fixed | | | | | | | | |

Unreached cells: none. (Huge response headers: reached by reading — the design adds no header buffering; event payloads
copy header values only when observed, bounded by the transport's own limits, which the design does not change.)

## Findings and fixes

1. **issue** SD-25 (6), SD-27 (round-1 miss: Leaves × C). A cancel that set the flags just before a leaf recorded
   itself was never delivered: the leaf suspended until its stage completed on its own (a backoff `delay` up to
   `maxWait`; an authenticator's stage unbounded). Probe B. Fix: register-then-re-read rule for leaves (and region
   entry under the table lock checks flags); §6.2.1 table, §5.2/§6.2.3 state lists name the leaf field; leaf-entry race
   test; §10.6 row.
2. **issue** SD-26 (round-1 miss of my own fix: AsyncDriver × D). A rejected resumption resumed with an
   `InterruptedIOException` on a call not marked cancelled; SD-55 reads that on a non-interrupted thread as a timeout,
   so Retry re-sent on the transport's/scheduler's thread. Fix: the driver cancels the call first; test with Retry;
   §10.6 row.
3. **issue** SD-27/§6.2.3 (regression from removing the per-call lock). "Allocates a list when the first onAbort hook
   arrives" with no lock had no registration/firing protocol: probe C lost hooks (30–42/100,000). Fix: one CAS field
   (empty → hook → COW array → call/attempt marker), registration on a marker runs at once; attempt abort fires before
   the leaf's resumption so it never reaches the next attempt. Tests: registration race; §10.6 row.
4. **issue** SD-27 (round-1 miss: CallFuture × E). "Once delivered, Call.cancel does nothing" had no atomic decision;
   check-then-act let both act (probe D: 9–27/100,000), firing `onAbort` on a delivered response. Fix: done vs abort by
   CAS on one flags word; delivery race test; §10.6 row.
5. **issue** SD-27 (round-1 miss: regions × B). "Delivered" undefined: counting every `interrupt()` clears a flag the
   thread already had (probe A2: 1,000/1,000), #259's class. Fix: found clear and set, under the lock; prior-flag test;
   §10.6 row.
6. **issue** SD-27/SD-51. Fork and bound-side-call cascade registrations racing a cancel or the owner's return were
   unguarded (a fork could run after the call ended). Fix: registrations in the region table under its lock, refused
   or cancelled when the call is cancelled or ended; ForkTest race; §10.6 row; §6.2.3 table triggers updated.
7. **issue** SD-21 (round-1 miss: Deadlines × C). The async engine's blocking await of a stage without a scheduler was
   not a blocking region, so a cancel waited for the stage or the deadline. Fix: it is a region (SD-21, SD-27 list);
   grid phase added; §10.6 row.
8. **issue** SD-32/SD-83 (round-1 miss: SSE row × C, my own #260 fix). The delivered JDK response's abort handle was
   "the native cancel on 16+", which frees no body read once headers arrived on any JDK (probe DeliveredAbort: 4,989 ms
   vs 306 ms). Fix: the JDK transport registers a second hook that closes the JDK body stream (safe cross-thread, below
   the single-threaded buffer); §6.3 table, §10.3 rows (incl. a stalled-body close case), §10.6 row; the testing
   reviewer's "only on JDK 16+" sentence corrected.
9. **issue** SD-104. A reused `Runnable` cancelled on read return could still close the stream under the next read
   (`cancel(false)` returns `true` for a running task; forced interleaving on 3 JDKs). Fix: CAS claim on the read's
   recorded deadline; IdleTimeoutInputStream race and forced-interleaving tests; §10.6 row.
10. **issue** SD-104. Executor "created on first use, shut down in close()": a thread per never-closed transport
    forever (default STPE), `RejectedExecutionException` (unchecked) from reads after `close()`, first-use vs close
    race leaking a thread. Fix: executor built with the transport, `allowCoreThreadTimeOut(true)` + 1 s keep-alive,
    not shut down in `close()` (SEAM-14 release via idle exit stated); Rejected entry; tests (never-closed, read after
    close); §10.6 row.
- **nit 1** SD-26: rejection unwinds can also run inside the `cancel` call whose resumption was rejected. Fixed.
- **nit 2** SD-27: "leaves after the cancel's interrupt, never before it" imprecise; also "Under the lock the cancel only
  sets the flags" no longer true (flags set by CAS before the lock). Fixed, with probe A's evidence.
- **nit 3** SD-104 vs SD-21/SD-30: an SDK timer thread rejected there, adopted here, unreconciled. Fixed (call bound vs
  body read after the call; IO-40).
- **nit 4** §9.2: architecture.md Lifecycle rewrite did not name the watchdog's lifecycle. Fixed.
- §B.12 added (all probes above); Appendix A.4 gained rows for findings 1–10.

## Round-1 fixes re-verified in the current text

All 15 issues and 8 nits hold (SD-25 (6)(7), SD-26 park/rejection/claim, SD-27 nesting/self-interrupt/no abort after
delivery, SD-23 foreign `CancellationException`, SD-14 SdkTask, SD-70 raising thread, SD-51 owner, SD-50 slices,
SD-57 cache, SD-30 ≥ 1 ms/`exit()`, SD-83 #260, SD-21 `remaining()` ≥ 0, SD-52 PUBLICATION lazy, SD-71, SD-63,
SD-53, SD-28 range, SD-83 unbounded line). Issue 2's own fix had the defect of finding 2; issue 15's had finding 8.

## Collisions and reconciliation

- SD-27's onAbort paragraph was being reflowed by another reviewer (adding the delivered-response handle field, M21)
  while I edited; re-read and re-applied; M21's measurement ("the hook held in one field") matches finding 3's
  protocol.
- SD-80/SD-82 late-value drops (#271) were fixed by another reviewer during this round; my independent probes agree
  (no edit by me).
- The testing reviewer raised my race counts to 100,000 per run and the SSE case's JDK-16-only rationale; the latter
  rested on finding 8's false premise, corrected (the JDK path now runs on every JDK).
- SD-104's thread-factory context class loader (#487) was added by another reviewer; kept, wrapped into my rewrite.

## Not fixed / left

- Long lines (>120) at SD-70 (`from`, `to` … `UrlRedactor`), SD-75's skill link and SD-58's grep command belong to other
  reviewers' text (the last two are unbreakable tokens); left to them.
- No decision marked "needs maintainer confirmation" by this angle.
