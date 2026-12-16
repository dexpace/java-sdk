# design-r1 — concurrency-robustness

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (system design only), base `a204323`.
Skill references loaded: `java-sdk-reviewing-prs/references/concurrency.md`, `robustness.md`,
`java-sdk-designing-code/references/design-rules.md`, `docs/architecture.md` "Cancellation".

Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r1/`
- `leaf/Leaf.kt` (Kotlin 2.4.0, the repo's flags): a leaf whose stage completes between the fast check and
  `whenComplete` → output `engine: continued past the leaf …; call completed: Success(headers); leaf: arming the deadline timer;`
- `jdkmisc/Misc.java` (JDK 8u514): `completeExceptionally(CancellationException)` → `isCancelled() = true`;
  wrapped in `IOException` → false; `Duration.ofSeconds(Long.MAX_VALUE).toMillis()` → `ArithmeticException`;
  10,000 cancelled 30 s timers on a default-policy `ScheduledThreadPoolExecutor` → queue size 10,000;
  `Thread.sleep(-1)` → `IllegalArgumentException`.
- `okio/OkioZero.java` (okio-jvm 3.17.0): `timeout(0)` never fires; `timeout(1 ns)` fires, `exit()` true;
  `timeout(-1)` → `IllegalArgumentException: timeout < 0: -1`.
- `jdk/LateBody.java` (JDK 11.0.33, 21.0.13): headers held 1.5 s, 16 MiB body, caller interrupted at 300 ms.
  11: interrupted `send` → server write still blocked after 6.5 s; `sendAsync`+`get`+cancel+`whenComplete` → still
  blocked; `get`+`whenComplete` without cancel → "Broken pipe" (released). 21: interrupted `send` and cancel both
  released ("Broken pipe").
- `javap` on netty-common 4.2.13: `FastThreadLocalThread extends Thread` with `permitBlockingCalls()`, no marker
  interface.

## Matrix

Columns: A shared state + guard · B interrupt discipline · C cancel caller→work · D failure work→caller ·
E completion/cancel race, late response · F limits on hostile input · G leaks (closes, timers) · H dispatch rule ·
I deadline arithmetic.

| Row | A | B | C | D | E | F | G | H | I |
|---|---|---|---|---|---|---|---|---|---|
| Engine / `proceedFrom` (SD-24) | main path single-threaded; held-response registry confined to it — ok | — | via leaves — ok | SD-23 — **issue 7** (foreign `CancellationException`) | — | `maxRetries(10_000)` stack row exists — ok | PIPE-52 registry — ok | ok | — |
| Leaves (SD-25) | AtomicInteger CAS — ok | — | CAS — ok | ok | loser closes — ok; **issue 1** (post-registration work races) | — | **issue 1** (cancelled timers pin calls) | (4) — ok | — |
| SyncDriver (SD-26) | one-slot mailbox — ok | **issue 3** (park as region) | mailbox — ok | ok | ok | — | ok | ok | timed park real time vs clock — others fixed `delay`; residual stated in tests |
| AsyncDriver (SD-26) | — | — | ok | **issue 2** (rejected resumption never unwinds) | **issue 2** | — | **issue 2** | rejection exception stated | — |
| Claim / starvation (SD-26, SD-51, SD-57) | — | — | — | — | — | bounded pools — **issue 11** | — | — | — |
| `Call.cancel`, regions (SD-27) | per-call `ReentrantLock` — **issue 5** (user code under lock) | **issues 3, 4** (nested regions; self-interrupt cleared) | **issue 5** (late `onAbort`) | ok | **issue 6** (abort after delivery) | hook list growth — **issue 5** | hooks dropped — **issue 5** | **issue 5** (hooks on scheduler thread unstated) | — |
| `CallFuture` (SD-27) | CAS — ok | — | all completions — ok | ok | engine loses → closes (others) ; **issue 6** | — | ok | — | — |
| `Sender` defaults (SD-14) | — | #259 — **issue 8** | **issue 8** (thenApply derivative) | REE via future (others) — ok | **issue 8** | — | **issue 8** | — | — |
| Deadlines (SD-21) | — | — | — | attempt vs call (others fixed) | late timer — **issue 6** | — | — | — | **nit 1** (negative `remaining()`, saturation, clock reads) |
| Waits (SD-50) | — | restored — ok | cancel → `InterruptedIOException` — ok | **issue 7** | — | **issue 12** (`sleep` overflow), **nit 2** (spin) | — | — | ok after nit 1 |
| Fork (SD-51) | owner untracked — **issue 10** | region — ok | abandonment — **issue 10** | — | late result — **issue 10** | `allOf` starvation — **issue 10** | **issue 10** | — | — |
| Side pipeline (SD-52) | lazy init — **nit 3** | — | bound — ok | — | — | — | — | — | — |
| Event-loop rejection (SD-53) | `ClassValue` — ok | — | — | — | — | — | — | wrapped loop — **nit 6** | — |
| Retry (SD-55) | — | flag before re-send — ok | — | — | — | 365-day clamp, `maxWait` — ok | close before wait — ok | — | judged on call deadline (others) — ok |
| Redirect (SD-59) | — | — | — | — | — | `maxHops` 3, visited set — ok | #282 — ok | — | — |
| Token cache (SD-57) | **issue 13** (identity key; LRU vs lock-free reads) | — | waiter cancel kills shared — **issue 13** | restart on cancel — **issue 13** | — | refresh storm — **issue 13**; 64-key bound — ok | — | — | undefined "fetch timeout" — **issue 13** |
| Events / `Monitor` (SD-70, SD-71) | COW list, `ThreadLocal` — ok | — | — | throwing sink caught — ok | close vs delivery — **nit 4** | async re-entry loop — **nit 4** | — | **issue 9** (cancel events off-thread) | — |
| Logging observer (SD-63) | **nit 5** (once-guard, cross-thread close) | — | — | — | — | preview cap — ok | ok | — | — |
| `buffered`/`peek` (SD-28) | — | — | — | — | — | **nit 7** (`maxBytes` range) | closes original — ok | — | — |
| OkHttp transport (SD-30) | — | M4 — ok | `onAbort` — ok | classify — ok | **issue 14** (watchdog fires as `execute` returns) | **issue 14** (0 = no timeout) | — | Okio watchdog thread — ok | **issue 14** |
| JDK transport (SD-32) | — | ok | ≥16 cancel — ok | ok | JDK 11 late response — fixed by another reviewer; probe corroborates and adds ordering evidence | — | ok | ok | ≥ 1 ms — ok |
| SSE parser / stream (SD-83) | **issue 15** (#260 cross-thread close) | — | **issue 15** | — | — | **nit 8** (unbounded line unstated) | ok | — | — |
| Adapters (SD-80–SD-82) | — | — | over `sendAsync` — ok after issue 8 | — | late response closed (tests exist) — ok | — | #260 via issue 15 | — | — |
| Paginators (SD-84) | — | — | #237 fold — ok | — | — | `maxPages` — ok | — | — | — |
| Context propagation (SD-47/48) | save/restore — ok | — | — | — | — | — | — | per segment — ok | — |

Unreached cells: Paginator page bodies under a cross-thread close (not re-read; base strategies consume the body before
the consumer runs — unverified); huge response headers (transport-native limits unchanged by the design; not probed);
Reactor `MonoCompletionStage` discard of a late value (adapter tests cover it by design; Reactor source not read);
kotlinx `await()` late-value drop (design states the close; not probed).

## Findings and fixes

1. **issue** SD-25. Post-registration work races a resumption already running (Kotlin probe), and cancelled timers
   stay queued in a default-policy `ScheduledThreadPoolExecutor`, pinning leaf → continuation → call for the timeout
   (probe: 10,000 queued). Fix: SD-25 (6) arm timer/registration before `whenComplete`, touch nothing after; (7) timer
   reaches the leaf only through a field the CAS winner clears; builder KDoc recommends remove-on-cancel. Tests: §6.2
   `WeakReference` row; §10.6 "Timer releases its leaf".
2. **issue** SD-26. A rejected resumption left the coroutine suspended forever: its `Response` and all held responses
   leaked, no `FailureHook`/`CallFinished`. Fix: close the carried response, run the resumption as a cancellation on the
   rejecting thread (stated exception to the dispatch rule). Test row and mutation added.
3. **issue** SD-26/SD-27. The sync park was a blocking region, so a parent's or deadline cancel interrupted the
   caller's thread; SD-26 read any interrupt as the caller's and restored it (poisoning) or the handshake cleared a
   coincident real one. Fix: park woken only by mailbox and timed expiry; not a region. Test row added.
4. **issue** SD-27. A cancel triggered by the caller's own interrupt inside an interceptor's `proceed` marked the
   interceptor's region "delivered", so leaving it cleared the caller's flag (PIPE-59 broken). Fix: such a cancel
   delivers no interrupt to that thread; regions nest per thread, cleared at the outermost exit. Test row added.
5. **issue** SD-27 `onAbort`: unspecified for registration after the abort (a transport registering after
   `checkBeforeSend` would never abort), lock scope, throwing hook, thread, lifetime (attempt timeouts could not abort an
   attempt without cancelling the call; hooks accumulated). Fix: per-attempt hooks, fire on cancel or attempt deadline,
   once, outside the lock, late registration runs at once, throwing hook isolated, dropped at attempt end; cascades to
   side calls/forks removed when they end.
6. **issue** SD-27. `complete`/`obtrude*` (and a late deadline timer) after delivery still aborted the call, firing
   OkHttp's `okCall.cancel()` under a body the caller reads. Fix: abort only before the engine completes;
   `Call.cancel` is a no-op after delivery. Mutation row added.
7. **issue** SD-23/SD-50. A foreign `CancellationException` completed the caller's future so `isCancelled()` read true
   (probe) and kotlinx `await()` ends `sendAwait` as a silent cancellation. Fix: surfaced as `IOException` with it as
   cause; `call.await` likewise.
8. **issue** SD-14. `Sender`'s default `sendAsync` and the handler overloads returned futures whose cancel reached no
   work (#237's class) for every decorating sender and the adapters over it. Fix: interruptible task future on SD-27's
   handshake; handler overloads propagate external completion and close on every path. Consequences: §7.1 row (the
   replacement of `interruptibleFuture`, CFG-20 amended not deleted), §1.3 (#259 regression test), `SenderTest`.
9. **issue** SD-70. `CallCancelled`/`DeadlineExceeded` had no raising thread; raised at cancel time they would run
   `Monitor` subscribers on the scheduler/caller thread and out of order. Fix: raised by the engine as it unwinds.
10. **issue** SD-51. Fork owner needed per-thread state the design forbids; composed futures starve; a late fork
    result leaked; an inline-claimed fork could call `proceed`. Fix: owner recorded in `Call`, closes, marker, limits;
    `ForkTest` rows.
11. **issue** SD-57/SD-26. Deadlock: a sync caller (or SD-21's blocking await) on a thread of the pipeline's own
    bounded executor parks on a token fetch queued behind itself. Fix: SDK tasks (forks, the fetch) are claimed inline
    before parking or blocking. Tests added (AuthTest, EngineTest, mutation).
12. **issue** SD-50. `call.sleep(Duration.ofSeconds(Long.MAX_VALUE))` with no deadline throws `ArithmeticException`
    (probe). Fix: sleep in ≤ 365-day slices; `d ≤ 0` returns. `WaitsTest` row.
13. **issue** SD-57. Cache keyed by identity-compared `TokenRequest` (miss every call); undefined "fetch timeout";
    waiters shared the cancellable future; restart only on another caller's `DeadlineExceededException`, not its
    cancellation; "LRU" with "wait-free reads" contradictory; refresh-ahead storm on a failing endpoint. Fix: key by
    scope list, stamp-based approximate LRU, bound = starter's `remaining()`, dependent copies, restart rule,
    `refreshAhead / 10` back-off. Tests added.
14. **issue** SD-30. Okio treats `timeout(0)` as none and throws on negative (probe); `remaining()` can hit zero between
    `checkBeforeSend` and arming → unbounded wait. A watchdog firing as `execute()` returns delivered a response whose
    `okCall` is cancelled. Fix: ≥ 1 ms; close and fail on `exit() == true`. Contract row added.
15. **issue** SD-83/§1.3. #260 (cross-thread close racing a single-threaded buffer) is reached by the rewritten `Flow`
    and `Flux` cancellation paths and was unlisted. Fix: close from a non-reading thread fires the delivered attempt's
    abort handle, the reader releases the body; #260 added to §1.3's constraint issues with a stress test.
- **nit 1** SD-21: `remaining()` could be negative; saturating addition made precise; "clock read only when a timeout
  is set" contradicted event durations. Fixed.
- **nit 2** SD-50: `awaitUntil` spins on a `TimedWait` returning false at once. Fixed (flag checks, KDoc contract).
- **nit 3** SD-52: side pipeline "built on first use" without a guard; default `lazy` pins carriers. Fixed.
- **nit 4** SD-71: async re-entry not dropped; `close()` vs in-flight delivery unstated. Fixed (KDoc statements).
- **nit 5** SD-63: observer's log-once guard and cross-thread close unstated. Fixed.
- **nit 6** SD-53: wrapped Netty loops pass both checks; unstated. Fixed (KDoc limitation, javap evidence).
- **nit 7** SD-28: `maxBytes` above array limits. Fixed (`IllegalArgumentException`).
- **nit 8** SD-83: unbounded SSE line not stated (SSE-19 MAY). Fixed (stated in KDoc and PR body).
- Appendix A.4 gained one row per gap above.

## Collisions and reconciliation
Other reviewers had already fixed, before my edits: the attempt-deadline lifetime and classification (SD-21), the JDK
sync path over `sendAsync` (SD-32), the engine's lost `complete` closing its response and the first-`execute` REE
through the future (SD-14, SD-27), `delay` through `clock.sleep` (§6.2.1), the `HttpClient` → `HttpTransport` rename.
My edits build on those texts. I added probe evidence to SD-32 (the JDK 11 cancel-then-`whenComplete` order never
releases the late body). One reconciliation inside my own edits: "no abort after delivery" (SD-27) versus #260's
need to abort a delivered SSE stream: resolved by keeping the delivered attempt's hooks as an internal abort handle that
only a cross-thread SSE close fires.

## Not fixed
- The issue ledger (not in the repository) needs #260's row and the regression-test note for #259.
- No decision was marked "needs maintainer confirmation" by this angle.
