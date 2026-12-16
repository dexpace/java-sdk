# design-r5 — concurrency-robustness

Documents: the system design, the spec ledger, the issue ledger (`docs/superpowers/specs/2026-12-16-pipeline-plugins-*.md`),
and one statement of the plan. Round start `344b327`; HEAD moved to `c9aecf2` during the round (other reviewers'
commits); every edit was made against a fresh read. Skill references loaded:
`java-sdk-reviewing-prs/references/concurrency.md`, `robustness.md`, `java-sdk-designing-code/references/design-rules.md`.

Probe directory: `/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r5/` (`README.txt` says how to
run; `CallModel.java` is round 4's program extended, `NestedCallModel.java` a second program over two calls' state).

## (1) The round-4 model's protocol re-derived from the current text

Each atomic step `CallModel.java` (round 4) encodes, compared with the text of §6.2, SD-21, SD-25–SD-27, SD-33, SD-70:

| Step the model encodes | Text | Verdict |
|---|---|---|
| Flags word: cancel's CAS only while DONE clear; engine's DONE CAS only while no abort bit; engine finding an abort closes and ends with it | SD-27 "Delivery and abort are decided on the call's flags word…" | matches |
| Cancel order: flags; publish table; lock; snapshot threads and registrations; read-then-interrupt each (not self); unlock; cascade; hook marker swap and run; leaf resumed through its CAS | SD-27 first sentence and "The cancel sets the flags before…" | matches; model pops a cancel whose own bit is already set (text silent; harmless) |
| Region field: owner CAS from empty, table published by the first cancel/fork/bound call/second thread, exit CAS else under lock, entry refused under lock on an aborted call | SD-27 | matches |
| Delivered = found clear and set under the lock; exit clears only a delivered one | SD-27 | matches |
| Hook field: empty → first hook → array; abort swaps a marker (call's final); next attempt's start or caller's close swaps to empty, never the call's marker; registration finding a marker runs at once; attempt-deadline loser fires its hooks before the hand-off | SD-27 | matches |
| Leaf: fast check; record; arm timer; self-check after arming; register callback; re-read flags → own CAS → end at once; loser closes a late `Response` | SD-25 (2)–(7), §6.2.1 | matches (self-check placed right after arming; text: "once … armed") |
| Timer: reaches its leaf only through a field the winner clears; call-deadline timer runs `Call.cancel(DEADLINE)`; attempt-deadline timer runs the leaf's CAS | SD-25 (7), SD-27 | matches |
| Scheduler rejection: the leaf cancels the call, then goes on as SD-25 (6) | SD-26 | matches |
| Executor rejection: close carried response, `Call.cancel`, run the resumption as cancellation on the rejecting thread | SD-26 | matches |
| Sync driver: one-slot mailbox, timed park, on interrupt clear/cancel/unwind/restore/throw | SD-26 | matches |
| SD-33's check when a blocking `execute` returns | SD-33 | **diverged**: applied to the OkHttp shape only; a JDK `get()` that returns a completed future's response on an interrupted thread was delivered. Model corrected. |
| JDK `executeAsync` hook registration | SD-32 (the hook "holding only the native future") | **diverged**: registered before the stage existed. Corrected: once `sendAsync` returns it; both orders explored. |
| JDK `get()` interrupted | SD-32, SD-29 (`TransportFailures.interrupted` restores the flag) | **diverged**: flag kept set atomically; the JDK clears it as it throws and the SDK restores it a step later. Corrected — this exposed finding 5. |
| `findEngine` (resumption arriving in the leaf window) | SD-25 (4) | model defect for nested stacks (took the bottom engine); corrected |
| DEADLINE_NAMED keyed to "only deadline aborts happened" | CALL-6 | refined to "no external cancel or interrupt": needed once a driver's own cancel can add a cancelled bit |
| SD-70: `DeadlineExceeded`/`CallCancelled` on the engine's own thread; `CallFinished` outcome | SD-70 table | covered by PLUGIN_THREAD and DEADLINE_NAMED |

No step encoded something the text does not say, beyond the three model divergences above (all corrected in the model;
none was a text defect). After correction, the round-4 scenarios still pass under TEXT except where the new
clear/restore step exposes finding 5.

## (2) Extension to round 4's unreached cells

New families in `CallModel.java` (59 scenarios in all): SYNC_REGION (the sync caller's thread in an OkHttp-shaped and a
JDK-`get()`-shaped region; its own interrupt; a parent's cancel; a CALL `FailureHook` mapping every `IOException`);
NESTED (a blocking interceptor whose `proceed` drives a nested `SyncDriver` parked on a transport stage: async with the
scheduler's deadline timer and the nested timed park, async without a scheduler, a cancel, a foreign interrupt; sync
with the caller's interrupt, its deadline, a parent's cancel; an interceptor that waits itself). The JDK-shaped
region stands for SD-50's waits and a sync `delay`'s sleep (same steps: an interruptible wait in a region whose
`InterruptedException` clears the flag before the SDK restores it).

`NestedCallModel.java` (18 scenarios): outer call O and nested call I under `asTransport()`, each with its flags word,
region field/table, hook field and leaf; I's sync driver (one-slot mailbox, timed park at O's attempt and call
deadlines); I's transport JDK-shaped (non-blocking stage) or OkHttp-shaped (uninterruptible `execute`, watchdog at
`remaining()`); I's Retry (one re-send after a backoff, the backoff a clock sleep in I's region); O's SD-33 check;
O's Retry re-sending on an attempt-deadline `NetworkException`; O's canceller (future or parent); a clock passing O's
attempt deadline then its call deadline; a caller or foreign interrupter.

Rows added or refined, each from a requirement:

| Row | Source |
|---|---|
| CALLER_FLAG extended: an interrupted sync caller ends with `InterruptedIOException` whatever a `FailureHook` returns; a caller interrupted before its transport's return gets `InterruptedIOException`; ASYNC-4's read-then-interrupt window exempted | PIPE-59, SD-22, ASYNC-4 |
| DEADLINE_NAMED extended: the interceptor sees the deadline error from `proceed`; flag clear when its own thread detected the deadline | CALL-6, CALL-7 conformance |
| CHILD_CANCELLED: the outer cancel returns with each nested call it found in flight cancelled or already committed | TRUST-8, CALL-7 |
| ABORT_FIRES_HOOKS for I | CALL-7 |
| ATTEMPT_BOUNDED: after O's attempt deadline, I neither backs off nor re-sends, and no backoff of I outlives it | CALL-4, RETRY-46 |
| DEADLINE_NAMED for O: no `InterruptedIOException` without a cancel; no `DeadlineExceededException` before the call deadline; an attempt deadline with call time left ends in O's re-send | CALL-5, CALL-6, SD-21 |
| PRIOR_FLAG_SURVIVES / NO_STALE_INTERRUPT / CALL_ENDS / RESPONSE_ONCE / ONE_RESUMPTION over both calls | ASYNC-4, CALL-7, PIPE-57, ASYNC-5 |

Results (JDK 21.0.13):

- `CallModel` TEXT (344b327): 928,852 states; CALLER_FLAG fails in 5 scenarios, DEADLINE_NAMED 4, PRIOR_FLAG_SURVIVES 4
  (12 scenarios). FIXED: 729,213 states, none. R4 still reproduces round 4's classes.
- `NestedCallModel` TEXT: 59,904 states; ATTEMPT_BOUNDED 8, CHILD_CANCELLED 8, CALL_ENDS 1, PRIOR_FLAG_SURVIVES 1
  (14 scenarios). FIXED: 79,135 states, none.

Control (each run against FIXED; each reddens its row; logs `plants/`):

| Plant | Row(s) reddened |
|---|---|
| round 4's 18 (NO_RECHECK … DROP_ON_FAILURE) | as round 4, all still red |
| LATE_ATT_HOOKS, RESTORE_AFTER_ANY_CANCEL, REGISTER_NO_CANCEL_CHECK (plants another reviewer added to §10.9 this round; cross-checked) | ABORT_FIRES_HOOKS + NO_ABORT_AFTER_DELIVERY; CALLER_FLAG (8); CHILDREN_CANCELLED |
| ENGINE_INTERRUPT_NO_CANCEL (SD-33's cancel reverted) | CALLER_FLAG (2) |
| NO_ENGINE_INTERRUPT_CHECK (SD-33 reverted) | CALLER_FLAG (4); nested: CALLER_FLAG (1) |
| REGION_END_NO_CANCEL (finding 4 reverted at an interceptor's region) | CALLER_FLAG (1) |
| REGION_CHECK_IGNORES_ABORT (finding 4's "not yet aborted" dropped) | DEADLINE_NAMED (4) |
| NESTED_INTERRUPT_AS_CALLER (finding 1 reverted) | DEADLINE_NAMED (4), CALLER_FLAG, PRIOR_FLAG_SURVIVES |
| NESTED_CLEARS_FLAG (finding 1 narrowed: clear to park) | CALLER_FLAG (1), PRIOR_FLAG_SURVIVES (2); nested: PRIOR_FLAG_SURVIVES (1) |
| NO_REGISTRATION (finding 2 reverted) | CALL_ENDS (1), CHILD_CANCELLED (8) |
| CHILD_RETRIES_PAST (finding 3 reverted) | ATTEMPT_BOUNDED (8) |

31 plants in all (27 + 4), each fails its row.

## (3) SD-50, SD-57, SD-104: does each need the model?

- **SD-50 waits.** The arithmetic (slices of 365 days, `ofNanos(Long.MAX_VALUE)`, never-negative `remaining`) is
  sequential; JDK timed waits subtract deadlines modularly, so `Long.MAX_VALUE` nanos does not overflow them. The
  waits' concurrency is a region's, which the JDK-shaped region now models, clear/restore window included (finding 5),
  and the interrupt-cancel sweep (finding 4). Joined the model in that form; no other doubt.
- **SD-57 single flight.** Read: per-key in-flight entry, per-waiter dependent copies (a waiter's cancel never reaches
  the shared fetch), cancel when the last waiter leaves, claim by the `SdkTask` runner CAS, and the restart rule (a
  waiter whose fetch ended without the endpoint's answer, and is itself neither cancelled nor out of time, starts a
  new one). The last-waiter-leaves vs join race resolves through the restart rule; restarts cannot livelock (a fetch
  ends unanswered only by want of waiters, impossible while the restarter waits, or by its inline runner's own bound).
  The inline fetch's cancellation now reaches it through finding 2's registration. No doubt left; not modelled.
- **SD-104 watchdog.** Read: a two-party CAS on the armed deadline (read records then schedules; clears by CAS on
  return and throws if it lost; task closes only if its CAS claims a passed recorded deadline), deadlines monotonic so
  no ABA; §B.12 forced the one dangerous interleaving (a reused task starting late) on three JDKs. No doubt left; not
  modelled.

## Findings

Each with the commit that added the text (`git log -S'<fragment>' --format='%h %s' -- docs/superpowers/specs/`).

1. **issue** — SD-26, the nested driver (`e70d378` "draft", SyncDriver "on interrupt cancels the call"; `a406a72`
   round 1, "a nested driver's park … lies within its interceptor's region"). A nested driver is a `SyncDriver`, so it
   takes every interrupt as its caller's: (a) async call with a scheduler and a timeout, any blocking interceptor:
   the scheduler's deadline cancel interrupts the interceptor's thread (inside its region), the nested driver cancels
   the call, which then carries the cancelled bit and ends with `InterruptedIOException`, `CallFinished` outcome
   CANCELLED, where CALL-6 requires the deadline's error (DEADLINE_NAMED, 4 scenarios; trace: timer → `Cancel(DEADLINE)`
   interrupts TE → `NestedDriver` cancels). (b) Clearing the flag to park inside a region lets a concurrent cancel
   find it clear and count its interrupt delivered, so the exit clears an interrupt the thread had: a pooled thread's
   shutdown interrupt (ASYNC-4), a sync caller's own under a racing parent cancel (PIPE-59) (4 scenarios across both
   programs). **Fix (added, +6):** a nested driver never clears its thread's flag; an interrupt cancels the call only
   when it is not yet aborted; it then waits without parking for the cancel's resumption. Controls:
   NESTED_INTERRUPT_AS_CALLER, NESTED_CLEARS_FLAG.
2. **issue** — SD-27 registrations / SD-45 (`b8cee26` round 2, "registrations that carry a cancellation to bound side
   calls and forks"; `e70d378`, SD-45 "cancelling the outer call cancels it"). TRUST-8 and SD-45 say cancelling the
   outer call cancels the nested call, but SD-27's cascade reached only registered side calls and forks, and §6.2.3
   allocated a table for nothing else; the outer cancel reached a nested call only as the interrupt of the thread in
   its region, which OkHttp's `execute` ignores. Consumer: a pipeline nested under `asTransport()` over OkHttp, whose
   outer future is cancelled: the nested exchange and the executor thread run on until the server answers (CALL_ENDS
   against a server that never answers; CHILD_CANCELLED, 8 scenarios). Same mechanism, same sentence: an inline token
   fetch (SD-57, "bound … as `call.send` is"). **Fix (reworded + added, +4):** SD-27's cascade and registrations name
   SD-21's three bound kinds with the reason; SD-45 points to it; §6.2.3 rule 2 and §5.2's `BlockingRegions` row list
   them; §10.9 intro wording; CALL-7 in the spec ledger amended in place. Control: NO_REGISTRATION.
3. **issue** — SD-21 bound calls / SD-55 give-up (`b8cee26`/`2a7fbdc`, "bounds it as an attempt deadline does";
   `1470cb9`, "the attempt deadline is not in force between attempts"). A child's Retry judged its give-up against its
   call deadline alone, while the parent's attempt deadline stays in force between the child's attempts; once it
   passed, the child's Retry backed off for a re-send (refused by the before-send check) and backed off again, its
   whole retry budget. Consumer: `attemptTimeout` with a nested pipeline, an ATTEMPT hook's `call.send` (the side
   pipeline has Retry as the main one's) or an inline token fetch: the parent's attempt overran its `attemptTimeout` by
   the child's backoffs (default ~0.6 s; up to `maxRetries` × `maxDelay`), violating CALL-4 (ATTEMPT_BOUNDED, 8).
   **Fix (added, +4):** SD-21 says the child's Retry gives up at that deadline too; SD-55 and RETRY-46 (ledger, in place,
   with a conformance case) judge the give-up against it for a bound call; §10.6's "Retry judges waits by the call
   deadline" row gains the plant and a `RetryTest` bound-call detector (S6, where Retry lands). Control:
   CHILD_RETRIES_PAST.
4. **issue** — SD-33 swept (`8517a55`, the check; the cancel clause added concurrently this round, §10.6's third plant
   `c7a32e1`). The caller's interrupt seen inside the engine did not cancel the call, so a `FailureHook` mapping every
   `IOException` replaced PIPE-59's error. Another reviewer fixed the transport's site this round (SD-33 now cancels);
   the same mechanism remained at every other region's end: a wait (SD-50), a sync `delay`'s sleep (Retry's backoff in
   sync mode, a default plugin), a blocking interceptor or authenticator (CALLER_FLAG in the interceptor-wait
   scenario). And an unconditional cancel there would mis-name a deadline abort whose own cancel sent the interrupt
   (REGION_CHECK_IGNORES_ABORT → DEADLINE_NAMED, 4). **Fix (added, +4):** one SD-33 sentence: every other blocking region
   ends through the same check, and none cancels a call already aborted. Controls: REGION_END_NO_CANCEL,
   REGION_CHECK_IGNORES_ABORT, ENGINE_INTERRUPT_NO_CANCEL.
5. **issue** — SD-27 / ASYNC-4's limit (`e03fd41` round 3, "cannot be told from it and is cleared with it"). A JDK
   interruptible wait clears the flag as it throws `InterruptedException`; SD-29/SD-50 restore it a step later. A
   cancel reading the flag in that window finds it clear, counts its own interrupt delivered, and the region's exit
   clears the restored flag: an interrupt set before the cancel is lost (PRIOR_FLAG_SURVIVES, 3 scenarios; the caller's
   own under a parent cancel, CALLER_FLAG). No handshake can tell that interrupt from the cancel's, so ASYNC-4's MUST
   as amended is unmeetable, and §10.9's row would fail on a correct engine. **Fix (narrowed, +2):** SD-27 and ASYNC-4
   (ledger, in place) state the second limit; §10.9's row states it.

No `nit:` this round beyond what each fix swept (the §10.9 intro's "side-call registrations", §6.2.3 rule 2's list).

## Matrix

Columns: A modelled (family) · B rows · C TEXT `344b327` · D FIXED · E control reddens · F text changed.

| Row | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| SD-21 bound calls' deadlines | NESTED-PIPELINE | DEADLINE_NAMED (O), ATTEMPT_BOUNDED | F3 | ok | CHILD_RETRIES_PAST | F3 |
| SD-25 leaf (fast check … re-read, self-check) | LEAF (both hook orders), SYNC, HOOKS, DELAY, NESTED, nested I | ONE_RESUMPTION, RESPONSE_ONCE, TIMER_RELEASED, CALL_ENDS | ok | ok | round 4's | — |
| SD-26 sync driver (top level) | SYNC, SYNC_REGION, NESTED sync | CALLER_FLAG | ok | ok | NO_FLAG_RESTORE, RESTORE_AFTER_ANY_CANCEL | — |
| SD-26 nested driver | NESTED, nested I's driver | DEADLINE_NAMED, PRIOR_FLAG_SURVIVES, CALLER_FLAG | F1 | ok | NESTED_INTERRUPT_AS_CALLER, NESTED_CLEARS_FLAG | F1 |
| SD-26 executor / scheduler rejection | LEAF, DELAY | all | ok | ok | REJECT_*, TIMER_REJECT_NO_CALLBACK, NO_FUTURE_ON_REJECT | — |
| SD-27 flags word | all | NO_ABORT_AFTER_DELIVERY | ok | ok | CHECK_THEN_WRITE, DEADLINE_AS_CANCEL | — |
| SD-27 cancel order, lock, hooks | all | NO_USER_CODE_UNDER_LOCK, ABORT_FIRES_HOOKS | ok | ok | HOOKS_UNDER_LOCK, HOOK_LIST_AND_FLAG, DROP_ON_FAILURE, LATE_ATT_HOOKS | — |
| SD-27 regions, delivered, self | REGION, SYNC_REGION, NESTED | NO_STALE_INTERRUPT, PRIOR_FLAG_SURVIVES, NO_SELF_INTERRUPT | F5 (JDK window) | ok | EXIT_WITHOUT_LOCK, EVERY_INTERRUPT_DELIVERED, SELF_INTERRUPT | F5 |
| SD-27 registrations: forks, side calls | FORKS | CHILDREN_CANCELLED | ok | ok | NO_OWNER_CHECK, REGISTER_NO_CANCEL_CHECK | — |
| SD-27 registrations: nested call (and inline fetch, by reading) | NESTED-PIPELINE | CHILD_CANCELLED, CALL_ENDS, ABORT_FIRES_HOOKS (I) | F2 | ok | NO_REGISTRATION | F2 |
| SD-29 classification | REGION, nested I | DEADLINE_NAMED | ok | ok | DEADLINE_AS_CANCEL | — |
| SD-30 OkHttp execute + watchdog | REGION, SYNC_REGION, nested I | all | ok | ok | (region plants) | — |
| SD-32 JDK hook, `get()`, late close | LEAF, REGION, SYNC_REGION, nested I | all | F5 | ok | — | model corrected (D1, D4, D5) |
| SD-33 check at the transport's return | REGION, SYNC_REGION, nested O and I | CALLER_FLAG | concurrent fix | ok | NO_ENGINE_INTERRUPT_CHECK, ENGINE_INTERRUPT_NO_CANCEL | concurrent |
| SD-33 at every other region's end | SYNC_REGION (JDK shape = waits), NESTED (interceptor wait) | CALLER_FLAG, DEADLINE_NAMED | F4 | ok | REGION_END_NO_CANCEL, REGION_CHECK_IGNORES_ABORT | F4 |
| SD-45 nested pipeline cancel | NESTED-PIPELINE | CHILD_CANCELLED | F2 | ok | NO_REGISTRATION | F2 |
| SD-50 waits | as regions (JDK shape) | as SD-27 rows | F4, F5 | ok | as above | — (read: arithmetic clean) |
| SD-51/SD-52 forks, bound side calls | FORKS | CHILDREN_CANCELLED | ok | ok | NO_OWNER_CHECK | — |
| SD-55 give-up for bound calls | NESTED-PIPELINE | ATTEMPT_BOUNDED | F3 | ok | CHILD_RETRIES_PAST | F3 |
| SD-57 single flight, claims | read (§3 above) | — | ok | — | — | — |
| SD-70 events: thread, outcome | all (PLUGIN_THREAD, DEADLINE_NAMED) | — | F1 (outcome) | ok | RESUME_ON_COMPLETER | — |
| SD-104 watchdog | read (§3 above) | — | ok | — | — | — |
| §6.2.3 rule 2, §5.2 `BlockingRegions` | — | — | F2 | — | — | F2 |
| §10.9 rows and scenarios | — | — | rows extended | — | — | F1–F5 |
| §10.6 Retry-wait row | — | — | F3 | — | — | F3 |
| §B.20, A.4 | — | — | — | — | — | evidence added |
| Spec ledger ASYNC-4, CALL-7, RETRY-46 | — | — | F5, F2, F3 | — | — | amended in place |
| Plan: §B.20's scenario count | — | — | stale | — | — | 77 scenarios, 32–51 min |
| Issue ledger rows on SD-21/27/33/55 (#445, #249) | swept | — | still true | — | — | none |

## Net line change

- System design: +45 (73 added, 28 removed: SD-26 +6, SD-27 +5, SD-33 +4, SD-21 +3, SD-55 +1, §6.2.3 0, §10.9 +4,
  §B.20 +20, the rest reworded in place).
- Spec ledger: 0 (ASYNC-4, CALL-7, RETRY-46 amended in place).
- Issue ledger: 0.
- Plan: 0 (one statement: §B.20's 77 scenarios at 25–40 s per 5,000 invocations → 32–51 minutes).

## Collisions

SD-33 was changed concurrently (the cancel at the transport's return); I kept it and extended it (finding 4) rather
than restating it, adding "not a call already aborted", which the concurrent text lacks and which a generalised check
needs (DEADLINE_NAMED reddens without it). Another reviewer added three plants to §10.9; I ran them in my program (all
red). HEAD moved from `344b327` to `c9aecf2` during the round; my working-tree diff removes only lines I replaced
(checked with `git diff -U0 | grep '^-'`).

## Not fixed; unreached cells

- None of this angle's findings is left unfixed. No decision marked "needs maintainer confirmation".
- Unreached: Lincheck runs of the new §10.9 scenarios on the JDK 8 task (the in-tree test is the builder's; the models
  are abstract and JVM-independent); an inline token fetch's registration (same mechanism and sentence as the nested
  call, read, not modelled); a bound call cancelled by a parent's call-deadline abort cascading as a deadline vs a
  cancellation (not modelled; read: the parent ends with its own abort, and the child's error reaches only a fork
  whose owner is unwinding); more than one executor thread; the adapters (ASYNC-6/23–26), as in round 4.

## Skills

The assignment's step (1) mattered: round 4's model encoded three steps the text does not say (SD-33's check on one
shape only; a hook registered before the future it holds; an interrupt "kept" across `InterruptedException`), and the
third hid finding 5. `concurrency.md` has no step for checking a model's steps against the text before trusting it,
nor (item 3) a note that every JDK interruptible wait clears the flag before the caller restores it, a window a
concurrent cancel's read-then-interrupt can hit. `design-rules.md#interrupt-flag-only-restored` describes restoring,
not the window. Not filed (no GitHub writes in this review): an `enhancement` for `concurrency.md` (derive each model
step from the text; model the clear/restore of an interrupt as two steps).
