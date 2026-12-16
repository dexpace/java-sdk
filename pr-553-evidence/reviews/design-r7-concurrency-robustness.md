# design-r7 — concurrency-robustness

Documents: the design, both ledgers, the plan (`docs/superpowers/`), from `d32af9c`; HEAD moved to `b765263` during the
round (the main session committing other reviewers' edits). Every edit re-read its region first. Skill references
loaded: `java-sdk-reviewing-prs/references/concurrency.md`, `robustness.md`,
`java-sdk-designing-code/references/design-rules.md`, `java-sdk-verifying-changes/references/mutation.md`.

Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r7/`
- `spin/Hold.java` (JDK 8 and 21): the cancel's hold of the table lock with 1 or 4 threads blocked in NIO reads, and a
  waiter in the yielding `tryLock()` loop or in `lock()` through it (`spin/hold.log`).
- `spin/NestedWait.java`: a driver with its flag set awaiting the cancel's resumption after one bound call's cancel and
  a socket-closing `onAbort` hook, and with 1 ms more hook work (`spin/nestedwait.log`).
- `spin/VtSpin.java` (JDK 21, virtual threads, parallelism 1 and 4): the same wait with and without `Thread.yield()`
  (`spin/vtspin2.log`; `vtspin.log` is a first run whose harness polled `isLocked()` and could miss a 1 ms hold, which
  produced two spurious timeouts, since fixed with a latch).
- `lin7/`: round 6's Lincheck prototype with every table-lock acquisition by the yielding loop (plant `ENTRY_LOCK`
  restores round 6's `lock()` for entries), bound calls registered and cancelled with the parent's abort (plant
  `BOUND_AS_CANCELLED`), a region-end check reading the binding chain (plant `OWN_FLAGS_ONLY`), two new scenarios
  (`crossCall`, `boundKind`) and `ProbeOrdered.java` (ordered real-thread runs). Logs: `suite7-8-200.log`,
  `suite12-8-200.log`, `rate7-8-200.log`, `ordered.log`.
- `model7/`: round 6's models; `NestedCallModel` gains the parent-abort rule (plant `OWN_FLAGS_ONLY`) and the cascade
  with the outer kind; `CallModel` gains `SYNC_KEEPS_FLAG` (the top-level driver keeps its flag). Logs: `nested7.log`,
  `call7.log`, `call7-keep.log`.

## (1) Spin loops — measured, protocol chosen

| Loop | How long it can spin | Cost | Verdict |
|---|---|---|---|
| SD-27's yielding `tryLock()` | as long as another thread holds a table's lock; the longest hold is the cancel's (copy the lists, read and interrupt each listed thread; an interrupt closes an NIO channel the thread blocks in): 11–15 µs median, 27–64 µs p99 with one thread; 28–35 µs, 58–235 µs with four; max 1.8 ms (descheduled holder); JDK 8u514 and 21.0.13 | waiter CPU ≈ the hold (13–30 µs median), against 8–9 µs for `lock()`'s park and wake; it also acquires sooner | bounded by holds that run no user code and no blocking call; kept, scope widened (F2) |
| SD-26's driver awaiting the cancel's resumption with its flag set | as long as the cancel's work after its lock (forks' and bound calls' cancels, `onAbort` hooks): 1.4–2.4 µs median, 22–27 µs p99 (one bound call, a socket-closing hook); a hook working 1 ms longer → 1 ms more, 1 ms of CPU | on JDK 21 virtual threads, the text's loop (park returns at once) held the carrier from the canceller: hung > 5 s in 3/3 JVMs at parallelism 1, 3/3 at 4 (within 8 runs of 20); with `Thread.yield()`, 120/120 runs ended, worst 18 ms | F1: the loop yields; its bound is the hooks' "must not block" contract, stated |

Alternatives rejected, with the reason measured or shown:
- `lock()`/`lockInterruptibly()` with the interrupt stashed and re-asserted: any wait with the flag clear lets a cancel
  read it clear and count a false delivery. A per-table revocation (read own flag and delivered mark before queuing,
  revoke under the lock) fixes the same call's table but not another call's (a thread inside P's region waiting for X's
  lock hid its flag from P's cancel: 100/100 ordered, `crossCall`), so it does not compose with bound calls.
- Parking with a bounded backoff: `LockSupport.park`/`parkNanos` return at once and `Thread.sleep`/`Object.wait` throw
  at once while the flag is set; every JDK wait that tolerates the flag (AQS's uninterruptible ones) consumes it while
  waiting. A wait that keeps the flag visible is a spin; the yield makes it cede the CPU and a virtual thread's carrier.
- The driver ending the suspended leaf itself (shortens its wait to a CAS winner's hand-off): a second resumer and a
  model change for a µs-scale gain; not taken.

Re-run with the round-6 plants as control: Lincheck, every plant 3/3 at a fixed invocation (re-read dropped 4, re-read
before registering 12, no check after arming 31, check-then-write 10, hooks in a list 12, hooks dropped on failure 11,
exit without lock 40 (was 39), every interrupt delivered 12, exit by `lock()` 77 (was 76), registration without cancel
check 4, without owner check 2; new: entry by `lock()` 17, own-flags check 100 (192 on JDK 17.0.21), cascade as
cancelled 2); all 15 scenarios clean at 200; the twelve race scenarios 46.7–50.0 s in one JVM (3 runs). `CallModel`
FIXED 729,213 states (unchanged) and with `SYNC_KEEPS_FLAG` 728,883, none failing; `AQS_LOCK`, `NESTED_CLEARS_FLAG`,
`NESTED_INTERRUPT_AS_CALLER`, `EVERY_INTERRUPT_DELIVERED`, `EXIT_WITHOUT_LOCK`, `NO_FLAG_RESTORE`,
`RESTORE_AFTER_ANY_CANCEL`, `ENGINE_INTERRUPT_NO_CANCEL` each still fail. `NestedCallModel` with the parent rule 69,865
states, none failing; `NESTED_CLEARS_FLAG`, `NO_REGISTRATION`, `CHILD_RETRIES_PAST`, `NO_ENGINE_CHECK` still fail.

## (2) Nested pipeline as an `onAbort` hook — decided: keep the table registration

Correctness first. Parity holds only with two additions: the hook must read the outer call's abort and cancel the
nested call with it (nothing on an attempt abort), and it would be an abort hook that interrupts threads (the nested
call's other region threads, through the nested call's own handshake), which CALL-7 and ASYNC-4 in the spec ledger
forbid an abort hook ("MUST neither block nor interrupt a thread"), so both MUSTs and SD-27's hook rule would need a
carve-out; it would also cancel the nested call after the outer attempt's earlier hooks, where CALL-7's order cancels
bound calls before any hook. The cascade rows (deadline abort as a deadline, the parent's cancellation, the inline
fetch, which stays in the table either way) and the model rows otherwise hold the same; the same-thread race of F3
affects both equally. Cost: 384 B against 536 B (the design-reuse-performance angle's JMH run, M24's conditions, JDK
11.0.33 and 21.0.13), 128 B over one margin still, so SD-6's confirmation stands either way. Simplicity (one cascade
mechanism, no carve-out) decides. Recorded in SD-27's *Rejected* (and 384 B in M24, the method in §B.18), so the
next review need not re-raise it.

## (3) Round 6's moved text and unreached cells

- SD-27's yielding `tryLock()` (round 6, `89ee3e6`): held for the exit; scope too narrow (F2).
- SD-27's cascade with the parent's abort (round 6 F4): holds for the cascade; defeated when the bound call's own
  thread meets the parent's interrupt first (F3).
- SD-26's nested driver (round 5, `d59599e`): loop without a yield (F1); applied only to `Chain.proceed`, while bound
  calls and other drivers park inside another call's region too (F3).
- §10.9's ten scenarios and §B.20 (round 6): re-run (above); twelve now.
- Others' round-6/7 text in this angle: SD-30's OkHttp interrupt reach (HTTP/1.1 ignores, HTTP/2's stream wait and the
  fast-fallback connect read it, the connect's raw `InterruptedException` restored): read; its consumed-and-restored
  flag falls under ASYNC-4's stated limit; not re-probed (another angle's probe is cited in the text).
- Round 6's unreached cell (ordered tests and Lincheck over the engine itself): still unreached — no engine code exists
  until S4; measured over the prototype, which the plan's S4 commits 9 and 14 replace by the engine.

## Findings

1. **issue** — SD-26, the nested driver's wait (`d59599e`, "waits without parking (a park returns at once while the
   flag is set)"). Written as stated, the wait is a loop that never yields: on JDK 21 virtual threads it held the
   carrier from the virtual thread whose cancel it awaited (VtSpin: 3/3 JVMs hung at parallelism 1, 3/3 at 4), and the
   text gave no bound. Consumer: a call through a blocking interceptor on virtual threads, cancelled by a parent call or
   user code on virtual threads, never ends and burns its carrier. **Fix (reworded, +2):** the loop yields
   (`Thread.yield()`); its duration is the cancel's work after its lock, which must not block; §B.20 measures both.
2. **issue** — SD-27, the lock rule's scope (`89ee3e6`, "A thread already inside one of the call's regions takes that
   lock by `tryLock()`"). A thread inside one call's region that waits in `lock()` for another call's table (entering a
   bound call's region, registering, running a cancel) reads as not interrupted to the first call's cancel, which then
   clears the thread's own interrupt at that region's exit: ordered 100/100 on JDK 8u514 and 21.0.13, Lincheck at 17,
   none with the yielding loop. Consumer: a sync caller's own interrupt (PIPE-59) or a pool's shutdown interrupt
   (ASYNC-4) lost under a nested pipeline or side call. **Fix (narrowed to one rule, +3):** every acquisition of a
   region table's lock is the yielding loop; the hold is stated (lists and `Thread.interrupt()`, which may close a
   channel) and measured in §B.20; §10.9 gains the scenario and plant.
3. **issue** — SD-26 (`a406a72`, "the only interrupt a top-level park sees is its caller's"; `e70d378`, "restores the
   flag") and SD-33 (`d59599e`, "none cancels a call already aborted"). A driver started inside another call's region
   (a bound call's: a pipeline under `asTransport()` always is; or another pipeline's `send` from an interceptor or
   authenticator) sees that call's cancel's interrupt: clearing its flag to park loses a prior flag
   (`NestedCallModel` `NESTED_CLEARS_FLAG` on the nested call's driver: PRIOR_FLAG_SURVIVES), and taking the parent's
   interrupt as its own cancels a bound call as cancelled before the cascade, so it ends with `InterruptedIOException`
   where CALL-6 requires the deadline error (ordered 100/100 on JDK 8u514 and 21.0.13, Lincheck at 100). Consumer: a
   fork's `call.send`, a nested pipeline's `FailureHook` or monitor (wrong kind); a caller or pooled thread (lost flag).
   **Fix (reworded, one rule for every driver, +5 SD-26, +1 SD-33):** no driver clears its flag; an interrupt cancels
   the call only when neither it nor a call it is bound to, at any depth, is aborted; SD-33's check reads the same.
   Models: `CallModel` with the top-level driver keeping its flag and `NestedCallModel` with the parent rule, no row
   failing; §10.9 gains the scenario and plant; the sync-caller row's plants reworded ("clears it to park").

Consequential edits (no separate finding): §10.9 (twelve scenarios, at most 100, 47–50 s), §11's CI row (50–70 s),
A.4's interleaving row, §B.20 (new paragraph), M24 and §B.18 (the hook variant's 384 B and method), plan §2.4, §7
(235–280 s median, 350–395 s slowest), S4 commits 9 and 14.

No decision marked "needs maintainer confirmation".

## Matrix

Columns: A measured with real threads · B Lincheck (prototype) · C model · D plants fail every run · E text.

| Row | A | B | C | D | E |
|---|---|---|---|---|---|
| SD-27 table lock: exit | AQS hides flag (r6); hold 11–35 µs median | clean 200; `lock()` 77 | AQS_LOCK fails | 3/3 | ok |
| SD-27 table lock: entry/registration/cancel of a thread in another call's region | 100/100 → 0/100 | `crossCall` clean; plant 17 | not modelled (needs a third actor) | 3/3 | F2 |
| SD-27 lock hold bound | measured (Hold) | — | — | — | F2 (stated) |
| SD-26 driver wait loop, platform threads | 1.4–27 µs; 1 ms hook → 1 ms CPU | — | wait = blocked step | — | F1 |
| SD-26 driver wait loop, virtual threads | hot: hangs 6/6 JVMs; yield: 120/120 runs end | — | — | — | F1 |
| SD-26 top-level driver keeps its flag | — | — | 728,883 states, none failing | NO_FLAG_RESTORE etc. fail | F3 |
| SD-26/SD-33 bound call meets parent's interrupt first | 100/100 → 0/100 | `boundKind` clean; plants 100, 2 | nested 69,865 none failing | 3/3 | F3 |
| Unbound pipeline's driver inside a region | — | — | flag rows hold (binding rows n/a) | — | F3 |
| SD-27 cascade kind (r6 F4) | — | `BOUND_AS_CANCELLED` 2 | — | 3/3 | ok |
| Assignment 2: hook vs table | 384 vs 536 B (other angle's JMH) | — | — | — | decided: table |
| §10.9 set, budget, time | 46.7–50.0 s | 15 clean | — | 14 plants 3/3 | updated |
| §11 CI row; plan §2.4, §7, S4 9/14 | from the above | — | — | — | updated |
| Spec ledger CALL-6, CALL-7, ASYNC-4, PIPE-59, TRUST-8 | — | — | — | — | read; no change needed |
| SD-30 OkHttp interrupt reach (others' r6/r7 text) | not re-probed | — | — | — | read; consistent with ASYNC-4's limit |
| Engine-level ordered tests and Lincheck | unreached: no engine code until S4 | — | — | — | — |

## Net line change

- System design: about +45 (SD-26 +5, SD-27 +7 with the *Rejected* sentence, SD-33 +1, §10.9 +2, §B.18 +1, §B.20 +29;
  table cells reworded in place; some lines reflowed).
- Plan: 0 (reworded in place; §7 reflowed one line shorter).
- Ledgers: 0.

## Collisions

None observed: each edit re-read its region; the other angles' concurrent edits (SD-30, §6.2.2, SD-33's HTTP/1.1
wording) sat beside mine. The design-reuse-performance angle measured the hook variant and was waiting on (2); its
M24/SD-6 numbers stay as they are under the decision.

## Not fixed; unreached

- Nothing of this angle's left unfixed.
- Unreached: the engine itself (S4's code), as above. `r8Run` and `python3.14` are not this angle's.
- Limit stated here, not in the design: a virtual thread pinned by the caller's own `synchronized` cannot yield its
  carrier; the SDK takes no monitor (§11), and a pinned park would hold the carrier as well.

## Skills

`concurrency.md` helped frame the matrix; it lacks three facts this round needed: no JDK wait keeps the interrupt flag
visible (each returns, throws, or consumes it while waiting), so a wait that must keep it is a spin, and on a virtual
thread a spin without `Thread.yield()` holds the carrier; a lock's waiter hides its flag from every reader, including
another call's cancel; "is the call aborted" checks on a thread inside another call's region must read the binding
chain. `mutation.md#kill-rate-for-a-scheduled-detector` still assumes a sampled detector: Lincheck's seeded search
fails a plant at a fixed invocation that moves with the code's shape and the JDK (100 on JDK 8u514, 192 on 17.0.21 for
one plant), so the budget's margin over it is the measure, and a prototype's margin is thin evidence for the engine's.
My own probe harness polled `isLocked()` to see a 1 ms hold and twice timed out spuriously under load; a latch fixed
it (worth a line in `mutation.md` on harness races in timing probes). Not filed: no GitHub writes in this review.
