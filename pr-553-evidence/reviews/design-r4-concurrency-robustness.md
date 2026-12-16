# design-r4 — concurrency-robustness

Documents: the system design, the spec ledger and the issue ledger under `docs/superpowers/specs/` (round start
`e2bddca`; round 3 started at `2a7fbdc`). Skill references loaded: `java-sdk-reviewing-prs/references/concurrency.md`,
`robustness.md`, `later-rounds.md#mechanism-found-twice-gets-a-sweep`,
`java-sdk-verifying-changes/references/sweep-every-site.md`, `java-sdk-designing-code/references/design-rules.md`.

## The assignment: the call-state protocol settled by execution

### 1. Executable model

`/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-r4/CallModel.java` (Java 21 single-file program, 987
lines; run `java -Xss8m -Xmx6g CallModel.java TEXT|FIXED [PLANT ...]`). It models §6.2's per-call state with the data
structures and atomic operations the design names, each shared access one atomic step:

- the flags word (CANCELLED, DEADLINE, DONE) set by compare-and-set: `Call.cancel` only while DONE is clear, the
  engine's DONE only while no abort bit is set, on delivery and on failure (SD-27);
- the call's leaf field; each leaf's state (PENDING / COMPLETED / CANCELLED / DEADLINE / ATTEMPT-DEADLINE) settled by
  one CAS whose winner clears the timer's leaf field, cancels the timer and hands the resumption to the driver, and
  whose loser closes a late `Response` (SD-25 (3), (4), (7));
- the timer task holding its leaf; the scheduler firing any armed, uncancelled timer; `schedule` that may reject;
- the region field (empty / owner thread / table), the table's `ReentrantLock`, threads inside, threads delivered to
  ("found clear and set"), exit by CAS else under the lock, entry into a cancelled call's table refused (SD-27);
- the hook field (empty / list / attempt marker / call marker), registration by CAS, a marker running the hook at once,
  the attempt-deadline loss firing the attempt's hooks before its hand-off (SD-27);
- `Call.cancel`'s steps in the stated order: flags; publish table; lock; snapshot; per thread read-then-interrupt
  (except the running thread); unlock; cascade to registrations; swap in the call's marker and run the hooks; resume
  the leaf through its CAS (SD-27, CALL-7);
- drivers: a one-thread executor that may reject (rejection: close the carried response, `Call.cancel`, run the
  resumption as cancellation on the rejecting thread, SD-26); the sync driver's one-slot mailbox, interrupt handling
  (clear, cancel, unwind, restore) and timed-park expiry (SD-26);
- the JDK transport's `onAbort` hook (cancels an incomplete native future only on JDK ≥ 16; on a complete one closes the
  body stream) and its `execute` late-arrival close; OkHttp's uninterruptible `execute` and its interrupted-at-return
  close (SD-30, SD-32);
- fork and bound side-call registrations under the table lock with the owner check, the owner's return marking under
  the lock then cancelling (SD-27, SD-51).

Actors: engine / executor thread, canceller (`cancel`/`complete`/`obtrude`, then `Call.cancel`; or a parent's cancel),
transport completion (stage completes with R1, or never), scheduler (timers), foreign interrupter (sync caller's own
interrupt or `shutdownNow`), a second thread in a region, a fork task.

Families (34 scenarios): LEAF (async × awaitStage × completes/never × JDK16 hook/not × deadline+scheduler/not, obtrude,
scheduler rejects, executor rejects ± canceller ± deadline); SYNC (caller interrupt ± deadline, parent cancel ±
deadline, stage never completes); REGION (OkHttp-shaped and JDK-`get()`-shaped × foreign interrupt; self-detected call
deadline ± cancel; second thread in a region); HOOKS (attempt 1 lost to its attempt deadline, attempt 2 delivers, ±
late attempt-1 response); DELAY (backoff task ± scheduler rejection ± canceller); FORKS (fork forks, bound side call,
interceptor owner returns, cancel).

Approximations, stated: sequential consistency (every modelled access is volatile/CAS/locked in the design); one
executor thread; a resumption handed over while the leaf is still returning `COROUTINE_SUSPENDED` (from its own thread
or another) is consumed when the leaf returns, so the leaf's remaining steps (own CAS, flag read) run before the
continuation instead of concurrently with it — both only touch the leaf's state, so no row depends on the order.

### 2. Model check

An exhaustive depth-first explorer over every interleaving of the actors' atomic steps, states deduplicated by full
content; rows checked at every step and at every quiescent state (deadlock = a row). Rows, each derived from a ledger
requirement:

| Row | Source |
|---|---|
| ONE_RESUMPTION — a continuation resumes at most once | SD-25 (3), PIPE-57, ASYNC-1 |
| CALL_ENDS — no quiescent state with the call unfinished | CALL-7, CALL-18, PIPE-57 |
| FUTURE_ONCE — the returned future completes | PIPE-57, ASYNC-1 |
| RESPONSE_ONCE — each Response delivered unclosed or closed exactly once | ASYNC-5, ASYNC-25, PIPE-52 |
| NO_ABORT_AFTER_DELIVERY — no hook on, no close of, a delivered response | ASYNC-20, CALL-7 |
| ABORT_FIRES_HOOKS — aborted call runs its attempt's hook once unless its response arrived and was closed; none twice; an attempt abort never runs a later attempt's hook | ASYNC-3, CALL-7 |
| TIMER_RELEASED — no timer/backoff task holds its leaf when the call ends | CALL-9 |
| DEADLINE_NAMED — a call aborted by its call deadline alone ends with the deadline error | CALL-5, CALL-6 |
| NO_STALE_INTERRUPT — no cancel interrupt after a thread left its region | ASYNC-4 |
| PRIOR_FLAG_SURVIVES — a flag set before the cancel read it survives | ASYNC-4 |
| NO_SELF_INTERRUPT — a cancel never interrupts the thread running it | CALL-7 |
| CALLER_FLAG — interrupted sync caller ends with flag set; other cancel leaves it clear | PIPE-59 |
| NO_USER_CODE_UNDER_LOCK | CALL-7 |
| CHILDREN_CANCELLED — forks/side calls of a cancelled call or returned owner cancelled or refused | CALL-7, CALL-12 |
| PLUGIN_THREAD — engine code on transport/scheduler/canceller thread only in an executor-rejection unwind | PIPE-58 |

Results (JDK 21.0.13; logs `TEXT.log`, `FIXED.log`, `plant-*.log`, `summary.txt` in the probe directory):

- TEXT (the design at `e2bddca`): 289,907 states; rows failing ABORT_FIRES_HOOKS in 16 scenarios, RESPONSE_ONCE 10,
  TIMER_RELEASED 8, ONE_RESUMPTION 4. Every other row green.
- FIXED (the protocol as now written): 292,025 states, no row fails.

Two model artifacts found and removed before trusting results (both disproved by trace): the region family let the
transport answer before the request was sent; the JDK `execute` lacked SD-32's late-arrival close. One over-strict row
was narrowed to the requirement (ABORT_FIRES_HOOKS accepts an attempt whose response arrived and was closed: CALL-7's
hooks are the attempt's live ones).

### 3. Control

Each of 18 plants run against FIXED reddens its row (and only rows that the plant's mechanism reaches):

| Plant | Fix it reverts | Row reddened |
|---|---|---|
| NO_RECHECK — drop the leaf's re-read | round 2 (SD-25 (6)) | CALL_ENDS (3) |
| CHECK_THEN_WRITE — check the other's flag, then write | round 2 (SD-27 flags word) | NO_ABORT_AFTER_DELIVERY (4) |
| HOOK_LIST_AND_FLAG | round 2 (SD-27 hook field) | ABORT_FIRES_HOOKS (6) |
| EVERY_INTERRUPT_DELIVERED | round 2 (delivered) | PRIOR_FLAG_SURVIVES (3) |
| SELF_INTERRUPT | round 3 finding 4 | NO_SELF_INTERRUPT (2) |
| EXIT_WITHOUT_LOCK | round 2/3 (region exit) | NO_STALE_INTERRUPT (7) |
| NO_OWNER_CHECK | round 3 finding 5 | CHILDREN_CANCELLED (1) |
| TIMER_REJECT_NO_CALLBACK | round 3 finding 6 | RESPONSE_ONCE (2), CALL_ENDS (1) |
| NO_SELF_CHECK | this round, F3 | TIMER_RELEASED (6) |
| REREAD_BEFORE_REGISTER | this round, F1 | RESPONSE_ONCE (9) |
| REJECT_ENDS_AT_ONCE | this round, F4 | ONE_RESUMPTION (2) |
| DROP_ON_FAILURE | this round, F2 | ABORT_FIRES_HOOKS (6) |
| RESUME_ON_COMPLETER | SD-25 (4) | PLUGIN_THREAD (22), ONE_RESUMPTION (2) |
| REJECT_DROPS | SD-26 rejection unwind | CALL_ENDS (3) |
| HOOKS_UNDER_LOCK | round 3 finding 1/2 | NO_USER_CODE_UNDER_LOCK (29) |
| NO_FLAG_RESTORE | SD-26 sync driver | CALLER_FLAG (2) |
| DEADLINE_AS_CANCEL | SD-27 deadline abort | DEADLINE_NAMED (10) |
| NO_FUTURE_ON_REJECT | PIPE-57 | FUTURE_ONCE (1) |

Two rows first stayed green under their plants and were fixed before being counted: DEADLINE_NAMED read the flags the
plant changes (now reads which aborts took effect); FUTURE_ONCE was unreachable while every rejection scenario had a
canceller that completes the future (a no-canceller rejection scenario added).

Lincheck (assignment's alternative, checked for §10.9): `org.jetbrains.lincheck:lincheck` 4.0 (Java 8 bytecode,
`Lincheck.runConcurrentTest`) explores `interrupt()`/`isInterrupted()` interleavings on JDK 8u514, 11.0.33, 17.0.21 and
21.0.13 (probe `lincheck-probe/src/main/java/Probe.java`). Over SD-27's region handshake built from a field-updater
CAS, a `ReentrantLock` and `interrupt()` (`RegionProbe.java`, 5,000 invocations): protocol clean on all four JDKs; the
exit-without-lock plant found on 8u514, 11.0.33, 17.0.21 and missed on 21.0.13 (Lincheck warned it could not read a
field offset). So §10.9 pins the in-tree test to the JDK 8 `test` task and makes its control part of the requirement.

### 4. Design fixed where the model failed, and §10's requirement

See findings F1–F6 below.

## Findings

Each with the commit that added the text (`git log -S'<fragment>' --format='%h %s' -- docs/superpowers/specs/`).

1. **issue** — SD-25 (6), §6.2.1 table (`b8cee26` "make the system design's tests able to fail", round 2). The leaf
   re-read the flags and ended at once "all before it registers the completion callback", so a `Response` the stage
   delivers after the leaf ended, or in the window between the fast check and the re-read, met no callback and was never
   closed (RESPONSE_ONCE fails in 10 scenarios; trace: cancel completes, engine sends, the transport completes the stage,
   the leaf records, re-reads, wins its CAS and ends; R1 never closed). Consumer: an async call cancelled or ended by its
   deadline as it suspends, whose stage completes afterwards (JDK 11–15 `executeAsync`, any third-party async
   transport, the engine tests' fake), leaks the response and its connection (PIPE-52, ASYNC-5). Same mechanism round
   3's fix 6 fixed at the timer-rejection site only. **Fix (reordered, narrowed):** the leaf records, arms, registers its
   callback, then re-reads; an abort it sees goes through the CAS and, winning, ends at once; the registered callback is
   the loser that closes a late `Response`; the post-registration rule narrowed to "reads only the call's flags and
   writes only its own state". Table row for `awaitStage` and `delay` updated. Design +3 lines.
2. **issue** — SD-27 hook lifetime, CALL-7 (`a406a72` "revise the system design during its first review", round 1).
   "Hooks are dropped when their attempt fails" let the engine, having seen the abort first at a leaf's re-read, unwind
   and drop the hooks before the cancel's hook step fired them, so the native call was never aborted
   (ABORT_FIRES_HOOKS fails in 16 scenarios). Consumer: on JDK ≥ 16 (and with any async transport whose hook aborts), a
   cancel racing the leaf's entry leaves the exchange running until the server answers, holding a connection
   (ASYNC-3/CALL-7: "fire the current attempt's abort hooks"). **Fix (deleted a trigger, merged two rules):** an
   attempt's hooks stay live until the next attempt starts (the delivered attempt's until the caller closes the
   response); the field's reset is one rule — the next attempt's start or the caller's close swaps it to empty, never the
   call's marker — replacing "an attempt's [marker] is cleared ... as the next attempt starts" and "the attempt's end
   swaps back to empty". CALL-7 in the spec ledger updated in place. Design +2 lines (with the reason and §B.20 cite).
3. **issue** — SD-25 (7) (`b8cee26`). The leaf records itself before arming its timer (and `delay` re-read before
   scheduling its task); a cancel winning between them found no timer to clear and cancel, and the leaf then armed a
   timer holding it, uncancelled, until it fired (TIMER_RELEASED fails in 8 scenarios, `delay` included). Consumer: each
   cancelled call in that window keeps its leaf, continuation and responses reachable for up to its timeout or backoff
   (CALL-9's MUST). Reordering does not remove it (arming first lets the timer win and the resumed engine record a newer
   leaf that the old one then overwrites). **Fix (added one sentence):** a leaf that finds its state decided once its
   timer or task is armed clears and cancels it itself. Design +2 lines.
4. **issue** — SD-26 timer/backoff-task rejection (`e03fd41` "check the design's standards claims and per-call costs
   again", round 3). "Handled the same way on the thread that called `schedule`" (cancel, then run the resumption as
   cancellation there) beside "still registers its completion callback as the loser": `Call.cancel` resumes the
   recorded leaf through its CAS and the driver while the leaf also ends at once, so the continuation runs twice
   (ONE_RESUMPTION fails in 4 scenarios: two LEAF, two DELAY). Consumer: `FailureHook`s and `CallFinished` twice,
   responses closed twice, undefined coroutine state, whenever the scheduler is shut down. **Fix (narrowed, deleted a
   clause):** the leaf cancels the call as a rejected resumption does and goes on as SD-25 (6) says; the "registers as
   the loser" clause deleted (subsumed by F1); §6.2.2's exception narrowed to "after the executor rejects a resumption";
   PIPE-58's scheduler clause deleted from the spec ledger (no longer a thread exception; PIPE-57/PIPE-52 hold the rest).
   Design 0 net lines.
5. **issue** — §10.8 CALL-18 row (`e03fd41`, round 3; read as text that moved since round 3). "The async ×
   async-transport deadline rows without a scheduler, which await the stage blocking (SD-21)" contradicts SD-21 and
   CALL-18 as round 3 fixed them: only an authenticator's stage is awaited blocking; a transport stage holds no thread
   and is bounded by the transport, so such a row over a never-completing fake stage has nothing to end it. **Fix
   (narrowed):** the row is CALL-18's conformance — async, no scheduler, an authenticator's never-completing stage →
   `DeadlineExceededException`, system clock, 200 ms. 0 lines.
6. **issue** — §10 (no adding commit: absence). The mechanism drew 15, 10 and 12 `issue:` findings in rounds 1–3 and
   four more this round in text those fixes wrote; §6.2's barrier-aligned race rows sample interleavings and none
   reaches F1–F4 (the entry-race row uses a stage that never completes and asserts no hook; phase rows are latched).
   Consumer: the defects above ship unseen. **Fix (added, as assigned):** §10.9 "The per-call state over every
   interleaving": S4's `CallStateInterleavingTest`, Lincheck 4.0 model checking over the engine's own classes on the
   JDK 8 `test` task (not `testOnJdk21`, with the measured reason), the scenario kinds, a 15-row table with each row's
   source and the plant that fails it, and "a row no plant fails is not counted as checked" (+36). A.4 row (+1); §B.20
   evidence paragraph for F1–F4 and the Lincheck measurements (+21).

Not findings (checked, clean in the model under TEXT and FIXED): the flags word (delivery vs every external completion,
late timer, obtrude); the region handshake (owner CAS, table publish by cancel or second thread, exit under lock,
delivered, refusal under lock); self-detected deadline; sync driver interrupt/deadline/parent cancel; attempt-deadline
hooks vs next attempt; fork/side-call registrations with the owner check; executor rejection unwind.

Read, not changed (concurrent edit this round by another reviewer): SD-33's new engine check of the interrupt flag
when `execute` returns a response. Composes with the model: on a call aborted by its deadline the engine's commit
step still ends with the abort, so DEADLINE_NAMED holds; on a pooled thread a foreign interrupt fails the call with
`InterruptedIOException` and the flag survives, which ASYNC-4 allows.

## Matrix

Columns: A modelled (family) · B rows checked · C TEXT result · D FIXED result · E control reddens · F text changed ·
G moved since round 3 (`2a7fbdc..e2bddca`) read.

| Row | A | B | C | D | E | F | G |
|---|---|---|---|---|---|---|---|
| SD-25 (2)–(6) leaf entry, re-read, register | LEAF, SYNC, HOOKS, DELAY | all | F1 | ok | NO_RECHECK, REREAD_BEFORE_REGISTER | F1 | no hunk |
| SD-25 (3)–(4) CAS, hand-off | all leaf families | ONE_RESUMPTION, PLUGIN_THREAD | ok | ok | RESUME_ON_COMPLETER | — | no hunk |
| SD-25 (7) timer field | LEAF, DELAY | TIMER_RELEASED | F3 | ok | NO_SELF_CHECK | F3 | no hunk |
| SD-26 executor rejection | LEAF | all | ok | ok | REJECT_DROPS, NO_FUTURE_ON_REJECT | — | read (round 3 nit 3): ok |
| SD-26 scheduler rejection | LEAF, DELAY | all | F4 | ok | REJECT_ENDS_AT_ONCE, TIMER_REJECT_NO_CALLBACK | F4, PIPE-58 | read (round 3 fix 6): F4 |
| SD-26 sync driver | SYNC | CALLER_FLAG et al. | ok | ok | NO_FLAG_RESTORE | — | read: ok |
| SD-27 flags word | LEAF, SYNC, HOOKS | NO_ABORT_AFTER_DELIVERY, RESPONSE_ONCE | ok | ok | CHECK_THEN_WRITE, DEADLINE_AS_CANCEL | — | read (nit 2): ok |
| SD-27 cancel order, lock, cascade | all | NO_USER_CODE_UNDER_LOCK, CHILDREN_CANCELLED | ok | ok | HOOKS_UNDER_LOCK | — | read (64b9519): ok |
| SD-27 regions, delivered, self | REGION | NO_STALE_INTERRUPT, PRIOR_FLAG_SURVIVES, NO_SELF_INTERRUPT | ok | ok | EXIT_WITHOUT_LOCK, EVERY_INTERRUPT_DELIVERED, SELF_INTERRUPT | — | read: ok |
| SD-27 hook field and lifetime | all | ABORT_FIRES_HOOKS | F2 | ok | HOOK_LIST_AND_FLAG, DROP_ON_FAILURE | F2, CALL-7 | read: ok |
| SD-27/SD-51 registrations | FORKS | CHILDREN_CANCELLED | ok | ok | NO_OWNER_CHECK | — | read: ok |
| SD-21 deadlines (call vs attempt) | LEAF, SYNC, HOOKS, REGION | DEADLINE_NAMED | ok | ok | DEADLINE_AS_CANCEL | — | read; §10.8 row F5 |
| SD-30 OkHttp execute | REGION | all | ok | ok | (region plants) | — | read: ok |
| SD-32 JDK hook, get(), late close | LEAF (jdk16), REGION | all | ok after model fix | ok | — | — | read (round 3 fixes 7, 8): ok |
| SD-33 engine interrupt check (concurrent edit) | unreached: added mid-round, after the model was built; read only (above) | | | | | | |
| SD-50 waits | unreached: blocking waits are regions (modelled as REGION); the slicing/overflow arithmetic is not protocol state | | | | | | round 3 covered |
| SD-52 bound side call cancel | FORKS (registration only) | CHILDREN_CANCELLED | ok | ok | NO_OWNER_CHECK | — | read: ok |
| SD-57 / CALL-15 shared fetch, claims | unreached: claim-and-run-inline handshake not modelled (no shared mutable state beyond the SdkTask runner CAS, round 3 read clean) | | | | | | read: ok |
| SD-104 watchdog | unreached: separate mechanism; round 3's probe stands, no hunk this round changes it | | | | | | read: ok |
| Adapters ASYNC-6/23–26 | unreached: built on the future (ASYNC-3 row covers the future side); adapter primitives not modelled | | | | | | read: ok |
| §6.2 / §10 tests | §10.9 added (F6); §10.8 CALL-18 row (F5) | | | | | F5, F6 | read: F5 |
| Spec ledger CALL-7, PIPE-58 | — | — | — | — | — | updated | read |
| Issue ledger rows citing SD-25–27 (#317, #247, #243, #259) | swept: still true | | | | | none | read |

Unreached cells: SD-33's new check (added concurrently, read only); SD-50 arithmetic, SD-57 claims, SD-104 watchdog
and the adapters are not in the model (each read; rounds 2–3 probes stand); the nested driver inside an interceptor's
`proceed` is modelled only as a region thread detecting its own deadline, not as a nested mailbox; one executor thread
only.

## Net line change per document

- System design: +65 lines (SD-25 +5, SD-26 0, SD-27 +2, §6.2.1/§6.2.2/§10.8 0, §10.9 +36, A.4 +1, §B.20 +21).
  Deleted: SD-26's "registers its completion callback as the loser" clause and "handled the same way"; SD-27's
  "dropped when their attempt fails" and the separate attempt-marker clearing rule.
- Spec ledger: 0 net (CALL-7's hook-lifetime clause replaced; PIPE-58's scheduler clause deleted).
- Issue ledger: 0.

## Collisions

Other reviewers edited the design concurrently (SD-33/§6.2.2's PIPE-59 sentence, many unrelated hunks). Every edit was
made against a fresh read; all nine anchors verified present once each afterwards (`grep -c`), the SD-27 sentence's
parentheses balanced. No edit collided.

## Not fixed

None of this angle's findings is left unfixed. No decision marked "needs maintainer confirmation".

## Skills

`later-rounds.md#mechanism-found-twice-gets-a-sweep` drove the round and was right: a model with requirement-derived
rows and reverted-fix controls found four defects in text earlier review fixes wrote, which three rounds of reading
missed. Its wording assumes SDK code ("a sweep test in the tree, written where the review fixes"); for a design review
the fix is a §10 requirement, which the rule does not say. `sweep-every-site.md` described F1 exactly (round 3 fixed
one site of "a leaf with no callback for a late response"). `concurrency.md` items 4–5 race pairs by reading; it has no
step for a multi-actor state machine (exhaustive interleaving or Lincheck), and a check that runs need not reach:
Lincheck 4.0 missed a planted defect on JDK 21.0.13. Not filed (no GitHub writes in this review): an `enhancement`
for `concurrency.md` to model-check a protocol with more than two actors, with a control on the JDK the test runs on.
