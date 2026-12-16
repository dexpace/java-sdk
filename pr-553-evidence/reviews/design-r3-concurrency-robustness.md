# design-r3 — concurrency-robustness

Documents: the system design, the spec ledger and the issue ledger under `docs/superpowers/specs/` (base `a204323`;
round start `2a7fbdc`; my edits landed in the orchestrator's commits up to and after `0619f84`). Skill references
loaded: `java-sdk-reviewing-prs/references/concurrency.md`, `robustness.md`,
`java-sdk-designing-code/references/design-rules.md`, `docs/architecture.md` "Cancellation" and "Lifecycle".
Read: every SD-14/21–27/29–33/50–51/104 hunk changed since `c7a7fdc` (deep), §6.2, §6.3, §6.7, §10.3 cancel rows,
§10.6 engine rows, §B.12, A.4; spec ledger §2.15 (ASYNC-1…22), §3 (CALL-1…18, PIPE-41…61, ASYNC-23…26,
TRANSPORT-31…37), SEAM-13/14/16–18, CFG-18/20, RETRY-23/24/26/47, XCUT-1/2, glossary, §4.1 rows 4/8; issue ledger rows
citing SD-25–27, #243/#259/#317.

Probes (new): `/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r3/src/Compose.java`
(`compose.log`, JDK 11.0.33 and 21.0.13) and `src/Nanos.java` (`nanos.log`). Reused round 2's race models
(`concurrency-robustness-r2/engine/Races.kt`) as the base for the region table.
- (1) region table + an `onAbort` hook that interrupts the worker held in an uninterruptible wait: next task
  interrupted with hooks before the snapshot (flag found set, not delivered) and with the hook after the worker left —
  both JDKs.
- (2) a thread inside a region running the cancel: interrupting every thread inside made a 1 ms sleep after the cancel
  throw `InterruptedException`; skipping the running thread, no interrupt.
- (3) `CompletableFuture.get()` interrupted then cancelled: `CancellationException` 1,652/2,000 (11), 1,675/2,000
  (21), flag set; cancelled then interrupted: 2,000/2,000.
- (4) `schedule` after `shutdown()` → `RejectedExecutionException`.
- `Duration.ofDays(106_752).toNanos()` → `ArithmeticException: long overflow`; 106,751 days fits.

## Combined state machine walked

States: call {running, done (engine CAS), cancelled, deadline-aborted} × flags-word bits {CANCELLED, DEADLINE, DONE} ×
leaf {none, recorded, timer armed, callback registered, won by completion / cancel / deadline} × region field
{empty, owner thread, table} × hook field {empty, hook, array, attempt marker, call marker} × fork/side registrations
× SdkTask runner handshake × JDK hook / watchdog deadline claim. Pairs and triples walked, with result:

| Interleaving | Protocols composed | Result |
|---|---|---|
| cancel's hook step vs its interrupt step | SD-27 list vs SD-27 lock sentence vs CALL-7 | **two orders stated** (issue 1) |
| cancel cascade to bound side calls / forks | SD-27 order, table lock, child `Call.cancel` | **step placed nowhere**; under the lock runs child hooks (user code) under the parent's lock (issue 2) |
| hook interrupts the worker × delivered-check | `onAbort` contract × ASYNC-4 | **poisoned in both orders**, probe (1) (issue 3) |
| nested park expires at call deadline inside interceptor region | SD-26 timed park × SD-27 region interrupt × "own interrupt" exemption | **self-interrupt**; nested driver reads it as its caller's; probe (2) (issue 4) |
| fork-from-fork × interceptor owner returning | SD-27 registration check × SD-51 owner | **owner not checked** (issue 5) |
| leaf arms timer × scheduler shut down | SD-25 (6) × SD-26 rejection | **late response unclosed** (issue 6) |
| JDK `execute` `get()` × `onAbort` native cancel (≥ 16) | SD-32 × SD-27 | **`CancellationException` unhandled**, probe (3) (issue 7) |
| contract "cancel by `onAbort` alone" × JDK 11 hook gate | §10.3 row × SD-32 | **row unpassable on JDK 11** (issue 8) |
| async, no scheduler, transport stage | SD-21 × CALL-18 | **CALL-18 text wrong** (issue 9) |
| attempt deadline during blocking `execute` | SD-27 × CALL-7 × TRANSPORT-33 | **hooks do not fire; texts said they do** (issue 10) |
| exit vs cancel; later foreign interrupt | SD-27 × ASYNC-4 | **ASYNC-4 imprecise and over-claims** (issue 11) |
| external completion between engine's done CAS and `complete` | SD-27 × ASYNC-3/PIPE-57 | wording (nit 2) |
| readTimeout huge/negative × deadline arithmetic | SD-104 × SD-21 rule | **unspecified** (issue 12) |
| leaf end-at-once vs cancel CAS | SD-25 (3)(6) | ok ("both find each other, the CAS settles it") |
| cancel vs done, late timer, delivered abort handle | flags word × hook field | ok |
| attempt marker × call marker × next attempt × `checkBeforeSend` | hook field × flags | ok (call marker final; checkBeforeSend reads flags after the clear) |
| late JDK body registration from a timed-out attempt | single-hook JDK design × attempt field | ok (another reviewer replaced the second hook with one hook this round; no late registration remains) |
| rejected resumption × cancel × leaf CAS | SD-26 × SD-25 | ok; context restore stated (nit 3) |
| region owner CAS × table publish × second thread × ABA | SD-27 | ok (ABA benign); depth wording (nit 1) |
| nested call (asTransport) park cancelled through parent | SD-27 delivered per call | ok |
| fork region × SdkTask runner handshake on one thread | BlockingRegions twice | ok (each clears only what it delivered) |
| SD-104 task reuse × deadline claim × JDK hook closing the raw stream | SD-104 × SD-32 | ok (wrapper CAS succeeds → close's `IOException`) |
| SD-104 thread lifetime with a queued 10 s task | STPE `getTask` | ok (worker stays while queue non-empty; exits after) |

## Matrix

Columns: A shared state + guard · B interrupt discipline · C cancel caller→work · D failure work→caller ·
E completion/cancel race, late response · F limits on hostile input · G leaks · H dispatch/context · I deadline
arithmetic · J composition with the other protocols · K normative text (ledger) matches.

| Row | A | B | C | D | E | F | G | H | I | J | K |
|---|---|---|---|---|---|---|---|---|---|---|---|
| SD-27 cancel order | ok | issue 3 fixed | issue 2 fixed | ok | ok | — | ok | ok | — | issue 1 fixed | CALL-7 fixed |
| SD-27 regions / delivered | nit 1 fixed | issue 4 fixed; ASYNC-4 limit stated | ok | ok | ok | — | ok | ok | — | issue 11 fixed | ASYNC-4, contradiction 8 fixed |
| SD-27 hook field / markers | ok | issue 3 fixed | ok | throwing hook isolated — ok | ok | — | ok | hook thread stated — ok | — | ok | CALL-7, TRANSPORT-33 fixed (issue 10) |
| SD-27 flags word done/abort | ok | — | ok | ok | ok | — | ok | — | — | nit 2 fixed | ASYNC-3, PIPE-57 fixed |
| SD-27/51 fork & side registrations | issue 5 fixed | — | issue 5 fixed | ok | late result closed — ok | — | issue 5 fixed | — | — | ok | CALL-12, CALL-7 fixed |
| SD-25 leaf record/recheck, timer | ok | — | ok | issue 6 fixed | ok | — | issue 6 fixed | ok | ok | ok | CALL-9 ok |
| SD-26 SyncDriver (top, nested) | ok | issue 4 fixed | ok | ok | ok | — | ok | ok | real time stated — ok | ok | PIPE-59 ok |
| SD-26 AsyncDriver rejection | ok | ok | ok | ok | ok | — | ok | nit 3 fixed | — | ok | PIPE-58 fixed |
| SD-21 blocking await / deadlines | ok | issue 4 (await case) fixed | ok | ok | ok | — | — | — | saturating — ok | issue 9 | CALL-18 fixed; CALL-4/5/6 ok |
| SD-14 / SdkTask (Sender default) | ok | ok | ok | ok | ok | bounded pools — ok | ok | ok | — | ok | PIPE-42/43, CFG-20 ok |
| SD-30 OkHttp | — | ok | ok | ok | ok | ≥ 1 ms — ok | ok | ok | ok | ok | TRANSPORT-31/32 ok |
| SD-32 JDK | — | ok | ok | issue 7 fixed | ok | — | ok | ok | ≥ 1 ms — ok | issue 7, issue 8 fixed | TRANSPORT-33/36 ok after fix |
| SD-104 watchdog | deadline claim — ok | flag alone — ok | — | ok | ok | issue 12 fixed | thread idle exit — ok | CCL — ok | issue 12 fixed | ok | TRANSPORT-37 ok (OkHttp's own limits differ; left generic) |
| SD-50 waits | — | ok | ok | ok | — | 365-day slices — ok | — | — | ok | ok | CALL-8 ok |
| SD-57 / CALL-15 shared fetch | ok | — | dependent handles — ok | ok | ok | — | — | — | ok | ok | ok |
| Adapters (ASYNC-6/23–26) | — | — | ok | — | ok (round 2's probes) | — | ok | — | — | ok | ok |
| §6.2 / §6.7 / §10.3 / §10.6 tests | rows added per finding (nested-park deadline, scheduler timer rejection, interceptor-owner fork race, JDK `CancellationException` plant, readTimeout bounds) | | | | | | | | | | |

Unreached cells: none.

## Findings and fixes

1. **issue** SD-27 (first sentence vs its lock sentence) and CALL-7. The cancel's steps were stated in two orders:
   "set the flags; fire `onAbort` hooks; interrupt …; resume the leaf", and "under the lock it only snapshots the
   regions and calls `Thread.interrupt()`; it runs the hooks … after releasing it". CALL-7 made the first normative
   ("MUST, in order"). Fix: one order everywhere — flags; under the lock, snapshot and interrupt; after it, cascade,
   hooks, leaf (the order round 2's probe A raced). SD-27 and CALL-7 rewritten.
2. **issue** SD-27. The cascade to bound side calls and forks had no place in the ordered protocol. Placed under the
   lock, a child call's `Call.cancel` would run the child's hooks (user code) under the parent's lock, against "no
   user code under the lock", and opens a lock-order inversion with a child's deregistration. Fix: registrations are
   snapshotted under the lock and cancelled after release; "no thread holds one call's table lock while it takes
   another's". SD-27, CALL-7.
3. **issue** SD-27 `onAbort` contract, CALL-7, TRANSPORT-33, ASYNC-4. Hooks were only "must not block". A hook that
   interrupts the thread blocked in its transport's `execute` (a natural third-party pattern) poisons the pooled thread
   in either order — probe (1). Fix: hooks must neither block nor interrupt a thread; the `onAbort` KDoc says so;
   ASYNC-4 states the handshake does not see a hook's interrupt; §B.12 records the probe.
4. **issue** SD-27/SD-26. Only "a cancel that a thread's own interrupt triggered" spared the running thread. A nested
   `SyncDriver`'s timed park inside an interceptor's `proceed` runs the call-deadline path on its own thread, which is
   inside the interceptor's region, so the cancel interrupted itself: the unwind's hooks and the interceptor's code
   after `proceed` ran interrupted (probe (2)), and a nested driver reading that flag as its caller's would throw
   `InterruptedIOException` where CALL-6 requires the deadline error. Fix: "a cancel never interrupts the thread
   running it" (generalizes the old rule). SD-27, CALL-7; test row (interceptor sees `DeadlineExceededException`, flag
   clear) and §10.6 plant.
5. **issue** SD-27/SD-51, CALL-12. Registration checked only the call, so a fork's task could register a fork owned by
   an interceptor that was returning; it would run unawaited until the call ended, contrary to "never missed by the
   cascade". Fix: an owner's return marks it returned under the table lock before cancelling its forks; registration
   checks the owner too. CALL-12 now states the parent's-owner rule and the refusal; ForkTest race gains an
   interceptor-owner row; §10.6 plant extended.
6. **issue** SD-26/SD-25 (6), PIPE-58. Only a rejected backoff task was covered. A leaf arms its deadline timer before
   registering its completion callback; a shut-down scheduler's `RejectedExecutionException` there (probe (4)) left the
   stage with no callback, so its later `Response` was never closed. Fix: rejection of the leaf's timer is handled as
   a backoff's, and the leaf still registers its callback as the race's loser. Test row added; PIPE-58 reworded.
7. **issue** SD-32. `execute` awaited with `get()` handled `InterruptedException` only. On JDK ≥ 16 the attempt's
   `onAbort` hook cancels the native future, and the waiting `get()` then throws `CancellationException` — even when the
   interrupt came first, 1,652–1,675 of 2,000 (probe (3)); `TransportFailures.classify` takes an `IOException`, so it
   would escape `execute` unchecked. Fix: wrap and classify (cancelled → `InterruptedIOException`); §10.6 plant on the
   contract cancel row in `testOnJdk21`.
8. **issue** §10.3 cancel-while-awaiting-headers row. Its "`execute` by `onAbort` from another thread" variant
   required `InterruptedIOException` on the JDK transport on JDK 11, where the hook (gated to ≥ 16, incomplete future)
   cancels nothing and nothing interrupts the thread, so `execute` returns the 200 after 1 s. Fix: that variant runs on
   OkHttp and the JDK transport in `testOnJdk21`; on 11–15 the JDK `execute` ends on the interrupt the engine's cancel
   delivers with the hook.
9. **issue** CALL-18. Its text and conformance said an async call without a scheduler is woken by "awaiting the stage
   blocking" and that a transport stage never completing ends at its deadline "with and without a scheduler"; SD-21
   awaits blocking only a non-transport stage, and §6.2.6/§3 row 23 hold no thread for a transport stage (the
   transport's own bound, TRANSPORT-31). Fix: CALL-18 text and conformance.
10. **issue** CALL-7 and TRANSPORT-33. CALL-7 said a hook fires "when … that attempt's deadline passes"; TRANSPORT-33
    said registering it makes "passing an attempt deadline unblock a socket read at once". Hooks fire on an attempt
    deadline only when a leaf of the attempt loses to it; a deadline passing in a blocking `execute` is the transport's
    own bound and fires nothing. Fix: SD-27, CALL-7, TRANSPORT-33.
11. **issue** ASYNC-4 (and contradiction row 8). It kept round 2's imprecise "leaves only after a cancel's interrupt
    aimed at it was delivered" (the design was fixed then, the ledger copied the old wording), and required that a flag
    "another source set … MUST survive", which the found-clear-and-set protocol cannot meet when that source
    interrupts after the cancel did. Fix: "interrupts a thread only while it is inside … never after it left";
    "delivered" defined; survival scoped to a flag already set when the cancel reached the thread; the limit stated in
    ASYNC-4 and SD-27.
12. **issue** SD-104. `readTimeout` had no stated handling of a negative or an over-large value; `toNanos()` throws
    from 106,752 days (probe), so a large setting would throw on every read (`outside-numbers-cannot-overflow`,
    `builder-rejects-unusable-settings`). Fix: negative → `IllegalArgumentException` when set; too large for
    `toNanos()` → no bound (SD-21's saturating rule); test row.
- **nit 1** SD-27 / §5.2. "A region table (the threads with their depths …)" and "region thread and depth" in the
  `Call`, beside "its nesting depth its own", invited a publisher to read another thread's depth racily. Fixed: each
  thread's depth is read only by that thread; the publisher copies the owner thread alone.
- **nit 2** SD-27, ASYNC-3, PIPE-57. "Aborts the call when it takes effect before the engine has completed the future"
  / "before the runtime delivered its result": an external completion landing between the engine's done CAS and its
  `complete` aborts nothing (the response is closed, ASYNC-5). Fixed to "before the engine sets its done flag" /
  "committed to its result"; CALL-7 now states the one atomic decision.
- **nit 3** SD-26. The rejection unwind on the rejecting thread did not say the call's context is restored for that
  segment (SD-47 said "on the executor thread"). Fixed in SD-26 and PIPE-58.
- A.4 gained two rows; §B.12 gained the fourth probe program.

## Collisions and reconciliation

- SD-32 was rewritten by another reviewer during this round (one `onAbort` hook per attempt that cancels the native
  future while incomplete and closes the body stream once complete, replacing the second hook). My finding 7 was
  applied on top of it and is consistent with it; my composition walk of the old two-hook design (a late body-hook
  registration from a timed-out attempt landing in the next attempt's field) became moot with that change.
- The orchestrator committed the working tree while I edited (`6ad0f80`, `0619f84`); every edit was re-verified
  present by `grep -c -F` on its unique phrase afterwards (all 1).

## Not fixed / left

- None of this angle's findings is left unfixed. No decision marked "needs maintainer confirmation".
- Prose lines over 120 characters at lines 1460, 1666 (others' text) were not touched; my edited regions were checked
  with `perl -CSD` (characters, not bytes) and are within 120.

## Skills

The `concurrency.md` checklist helped (items 4–5 drove the order/cascade and done-window findings). Its item 3 says
to interrupt each blocking call and "read that the flag is restored"; it does not cover a component that interrupts
*itself* while running a cancel, which is where finding 4 lay — a possible addition, not filed here (no GitHub writes
in this review).
