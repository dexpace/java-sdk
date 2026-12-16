# design-r6 — concurrency-robustness

Documents: the system design, both ledgers, the implementation plan (`docs/superpowers/`). Round start `5290649`; HEAD
moved to `647cf0a` during the round (the orchestrator committed every reviewer's edits, mine included, in `89ee3e6` and
later). Skill references loaded: `java-sdk-reviewing-prs/references/concurrency.md`, `robustness.md`,
`java-sdk-designing-code/references/design-rules.md`, `java-sdk-verifying-changes/references/mutation.md`.

Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r6/` (`README.txt` says how to run each).
`lin/` is Lincheck 4.0 over a Java prototype of the per-call state built from the engine's real primitives
(`lin/src/proto/CallState.java`: flags word, region field and hook field as field-updater compare-and-sets, the region
table's `ReentrantLock`, `Thread.interrupt()`, a leaf extending `AtomicInteger` that is its stage's `whenComplete`
callback, an inspectable scheduler; each plant a `-Dplant.NAME` switch). `model/` is round 5's model with one plant
added (`AQS_LOCK`).

## (1) What the build runs for the interleaving proof — measured

| Option | Measured | Every plant fails every run? | Proves the code? |
|---|---|---|---|
| (a) exhaustive explorer over the protocol (round 5's models, 77 scenarios) | 5.4 s + 0.65 s on JDK 21.0.13 | yes (deterministic DFS) | no: abstract steps; it took a lock acquisition as one step and so missed finding 2 below. Driving the real `Call` "step by step" needs production code split into step functions or a test-only yield hook, which `design-rules.md#no-declaration-without-a-production-caller` rules out; the only real-class step driver is bytecode instrumentation, i.e. Lincheck |
| (b) Lincheck at reduced invocations over §B.20's 77 scenarios | each `runConcurrentTest` call costs 2.4–3.0 s before its first invocation (`lin/Overhead.java`: 3 × 5-invocation and 3 × 10-invocation calls in one JVM, JDK 8u514); `-Dlincheck.instrumentAllClasses=true` makes it 10.7–12.1 s | — | — : 77 calls ≥ 185 s at any count, past the 60 s cap |
| (c) split: Lincheck over the races no seam can order (10 scenarios of 2–3 threads), ordered tests over the same classes for plants one ordered run shows, the model as the protocol's proof | the ten at 200 invocations: 40.3, 41.8, 40.9, 41.5 s in one JVM (JDK 8u514, 4 cores, load ~2) | yes: 11 plants × 10 JVMs at 200 → 10/10 each, each at one fixed invocation (4, 12, 31, 10, 12, 11, 39, 12, 76, 4, 2; `lin/rate-8-200.log`); Lincheck seeds its search with `Random(0)` (`ModelCheckingStrategy.<init>`, `javap`) | yes for the ten races (real primitives); the ordered rows at their seams' order |

Chosen: (c), 200 invocations per scenario (≥ 2.6 × the latest kill, 76). Lincheck exhausts small trees and stops early
(`lin/Exhaust.java`: 2 threads × 1 atomic op 33 invocations, ×2 108, ×3 381; 3 threads × 1 769), but the prototype's
scenarios did not (the 2-thread flags race ran 50,000 without exhausting), so it runs here as a seeded bounded search.
Text changed: §10.9 (scenario set, budget, ordered rows, limit), §B.20 (the measurements), §11 fallback; the plan's
§2.4, §4 stop rule, §7 CI estimate and S4 commits 9 and 14 were aligned (mostly by the plan's own reviewer in parallel,
from my design text; I added the 100-invocation check and the §4 wording).

## (2) Round 5's moved text and its unreached cells

- Round-5 hunks re-read (SD-21 bound calls, SD-26 nested driver, SD-27 registrations, SD-33 at every region end,
  ASYNC-4's second limit, SD-55's bound give-up, §10.9 rows): hold, except findings 2 and 4 below (new mechanisms, not
  in the round-5 text's claims). SD-21's "judged against the call deadline alone" was already narrowed by another
  reviewer this round.
- **Lincheck runs of the new scenarios:** run over the real-primitive prototype for the ten races; this found finding 2
  with no plant. The nested-driver, sync-driver and nested-pipeline scenarios are not Lincheck scenarios any more: their
  plants fail in one ordered run (read from the seams; three of the prototype's single-thread plants failed at
  invocation 2: self-interrupt, hooks under the lock, a rejected `schedule`).
- **A cascade carrying a deadline abort:** finding 4 (by reading; the outcome is fixed by SD-29's classification order,
  so neither a model nor a probe adds evidence).
- **More than one executor thread:** needs neither. A call's segments still run one at a time (one continuation, resumed
  at most once per suspension, SD-25 (3)), so a second pool thread adds only concurrency between distinct actors (a
  fork's task, a side call's thread, the canceller), which the model already runs as separate threads.
- **The adapters:** need neither. An adapter adds no per-call state; its cancel reaches the call as one of the external
  completions the model's canceller makes (ASYNC-3); its own edge race is §6.12's 1,000-race rows, whose plants leaked
  in 1,772–3,864 of 20,000 races (SD-80), so a run of 1,000 misses them with odds far below 1 in 10^30.

## Findings

1. **issue** — §10.9 (`344b327` "Its scenarios are §B.20's"; `5290649` the invocation cap) and the plan's §2.4. 77
   scenarios cannot fit the 60 s task at any invocation count (per-call cost above). **Fix (narrowed/replaced, §10.9 +9
   lines):** ten Lincheck scenarios (the races no seam orders), 200 invocations each, ≥ 2 × the latest kill; the other
   plants named against the ordered test whose seam makes them fail; the limit stated ("checked in the orders their
   seams set, and §B.20's model, not the code, in every other"); §B.20 gains the measurements.
2. **issue** — SD-27 (`49eac2e`, "every entry and exit takes that lock"). A thread waiting in `ReentrantLock.lock()`
   reads as not interrupted until it holds the lock (AQS's `Thread.interrupted()` after each park; restored after):
   200/200 on JDK 8u514, 11.0.33, 17.0.21, 21.0.13 (`lin/AqsFlag.java`). So a cancel holding the table's lock reads a
   leaving thread's own flag as clear, counts its interrupt delivered, and the exit clears the thread's own interrupt:
   ordered real-thread runs lost it 100/100 on JDK 8 and 21 with `lock()`, 0/100 with `tryLock()` in a yielding loop
   (`lin/ExitFlagProbe.java`); Lincheck failed the clean prototype's prior-flag row at invocation 98; the model with
   that step (`AQS_LOCK`) fails PRIOR_FLAG_SURVIVES in 3 and CALLER_FLAG in 2 scenarios (738,014 states). Consumer: a
   sync caller whose own interrupt arrives as a parent's or the deadline's cancel holds the lock ends with its flag
   clear (PIPE-59); a pooled thread loses an executor's shutdown interrupt (ASYNC-4). **Fix (added, SD-27 +4):** a thread
   inside a region takes the table's lock by `tryLock()` in a yielding loop; §10.9's prior-flag row gains the plant
   (Lincheck kills it at 76, 10/10); A.4 and §B.20 record it.
3. **issue** — §10.9's reach (the Lincheck test, `344b327`). Lincheck 4.0 puts no switch point at a lambda-taking
   atomic update: a check-then-`getAndUpdate`/`updateAndGet`/`accumulateAndGet` (updater or `AtomicInteger`) passed all
   108 interleavings before Lincheck reported its search complete, on JDK 8u514 and 17.0.21, while `compareAndSet`,
   `getAndAdd` or a plain write failed within 10 (`lin/CtwProbe.java`); with real threads the same plant failed 46 of
   20,000 runs. A plant or engine code written with them passes the test unreached. **Fix (added, one sentence):** the
   per-call state updates by `compareAndSet` loops (SD-27 already says so) and plants are written with them or plain
   writes.
4. **issue** — SD-27's cascade (`e03fd41`, "cancel each snapshotted bound call and fork"). The cancel reaches a bound call
   as a cancellation whatever aborted the parent; SD-29 classifies the cancelled flag first, so a bound call whose call
   deadline (the parent's, SD-21) passed ends with `InterruptedIOException`, against CALL-6 ("an abort the call deadline
   caused MUST surface as the deadline error"); with the bound call's own deadline detection racing the cascade the name
   depends on the order. Consumer: a fork's `call.send`, a nested pipeline's `FailureHook` or monitor. **Fix (reworded,
   +1 line):** each bound call is cancelled with this call's abort; §10.9's deadline row gains the row clause and the
   plant (an ordered test: the `ManualScheduler`'s deadline with a side call in flight).
5. **nit** — §11's and the plan §4 stop rule's fallback "§10.9's invocations as far as its plants still fail" disagreed
   with the twice-margin rule. **Fix (reworded):** "down to twice the latest at which a plant fails".
6. **nit** — the plan's §2.4 gave the builder no way to check "at least twice". **Fix (added, +1):** each plant's run is
   repeated at 100 and fails there too.

No decision marked "needs maintainer confirmation".

## Matrix

Columns: A measured · B Lincheck over the real-primitive prototype · C model · D every plant fails every run · E text.

| Row | A | B | C | D | E |
|---|---|---|---|---|---|
| §10.9 scenario set, budget, time | per call 2.4–3.0 s; ten in 40.3–41.8 s | 10 scenarios clean at 200 | 77 in ~6 s (protocol) | 11 plants 10/10 | F1 |
| §10.9 ordered rows (deadline name, nested driver, sync flag, rejection, dispatch, registration, self-interrupt, hooks under lock, late attempt hooks) | — | 3 single-order plants killed at 2 | covered | read from the seams; unreached on the engine (S4's code; the plan's plant step runs each) | F1 |
| SD-25 leaf (re-read, register, self-check) | — | kills 4, 12, 31 | ok | 10/10 | — |
| SD-27 flags word | — | kill 10 (CAS spelling) | ok | 10/10 | F3 |
| SD-27 hook field | — | kills 12, 11 | ok | 10/10 | — |
| SD-27 regions: exit vs cancel | — | kill 39 | ok | 10/10 | — |
| SD-27 regions: prior flag, lock acquisition | AQS 200/200 × 4 JDKs; ordered 100/100 | clean failed at 98 → fixed; kills 12, 76 | AQS_LOCK fails 5 scenarios | 10/10 | F2 |
| SD-27/SD-51 registrations | — | kills 4, 2 | ok | 10/10 | — |
| SD-27 cascade kind | — (sequential rule) | — | not modelled (no interleaving question) | ordered test named | F4 |
| Lincheck reach (lambda updates) | 108 explored, none fails; CAS within 10 | — | — | — | F3 |
| More than one executor thread | — | — | covered by distinct actors | — | needs neither (argued above) |
| Adapters (ASYNC-6/23–26) | SD-80's leak rates | — | canceller actor | §6.12's race rows | needs neither (argued above) |
| Round-5 hunks (SD-21, SD-26, SD-33, SD-55, ASYNC-4 limit) | — | — | round 5's FIXED: 729,213 / 79,135 states, none fail (rerun) | — | — |
| §11 CI row, plan §2.4 / §4 / §7 / S4 commits 9 and 14 | as above | — | — | — | aligned (F5, F6; most by the plan reviewer) |
| Spec ledger CALL-6, CALL-7, ASYNC-4; issue ledger #259, #445 | — | — | — | — | read: still true; no change |

## Net line change

- System design: about +36 (SD-27 +5, §10.9 +10 net, §B.20 +22 net, table rows, A.4 and §11 reworded in place).
- Plan: +1 (§2.4), §4 reworded in place.
- Ledgers: 0.

## Collisions

Another reviewer added the per-call cost observation to §B.20 and, after my §10.9 edit, updated §11's CI row, the plan's
§2.4, §7 and S4 cells from my numbers; I kept theirs and aligned only the fallback wording and the margin check.
Re-read before every edit; all of my edits are in HEAD (`git grep` of each new phrase at `647cf0a`).

## Not fixed; unreached cells

- None of this angle's findings is left unfixed.
- Unreached: the ordered tests and the ten Lincheck scenarios over the engine itself (the engine is S4's code; measured
  on a prototype of the per-call state; the plan's plant step and the S4 trigger re-measure them). `r8Run` is not this
  angle's.

## Skills

`concurrency.md` helped frame the matrix but lacks two facts this round needed: a JDK lock's `lock()` hides a waiting
thread's interrupt flag until it acquires (so a read-then-interrupt handshake under that lock misreads it); and
Lincheck's blind spot at lambda-taking atomic updates (a "check that runs is not a check that reaches" case).
`mutation.md#kill-rate-for-a-scheduled-detector` assumes a sampled detector: Lincheck's seeded search fails a plant at
one fixed invocation in every run, so ten runs show determinism, not a rate; the margin that matters is the budget over
that invocation. Not filed (no GitHub writes in this review): an `enhancement` for `concurrency.md` (both facts) and a
`documentation` issue for `mutation.md` (seeded detectors).
