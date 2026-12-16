# design-r1 — design-reuse-performance

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (edited concurrently by other
reviewers; every fix below was re-read before applying). Skill references loaded: reviewing-prs `design.md`,
`reuse.md`, `performance.md`; designing-code `design-rules.md`, `deciding-once.md`.

## Probes run (all under `probes/design-reuse-performance-r1/`)

- `repo/` — clone of `a204323` + `sdk-benchmarks` (JMH 1.37, me.champeau.jmh 0.7.4). Benchmarks:
  `PipelineBenchmark` (bare, bareBuilding, empty, redirectRetry, oneHook at POST_RETRY, timeout), `AsyncBenchmark`
  (toAsync(Runnable::run).sendAsync().join()), `EngineBenchmark` + `EnginePrototype.kt` + `FramesOnly.kt` (three
  prototypes of the new sync path: as §6.2 first described it — `NEngine`; same frames over lean state — `FEngine`;
  budgeted — `LEngine`). Logs: `jmh11.log`, `jmh21.log`, `jmh11-noea.log`, `jmh21-noea.log`, `jmh11-async.log`,
  `jmh21-async.log`, `jmh21-noea-frames2.log`.
- `avail/AvailProbe.java` — JDK `ofInputStream()` `available()`/`read` behaviour on 11.0.33 and 21.0.13.
- Compile probe: `AsyncHttpPipeline.execute` → `Unresolved reference 'execute'` at `a204323`.
- `gh api .../actions/runs/<id>/jobs` — CI `Build` step 71, 125, 280, 192 s on four green runs of main.

Key numbers (B/op, `gc.alloc.rate.norm`):

| Benchmark | JDK11 EA on | JDK21 EA on | JDK11 EA off | JDK21 EA off |
|---|---|---|---|---|
| bare (pre-built Response) | ≈0 | ≈0 | ≈0 | ≈0 |
| bareBuilding (Response per call) | 240 | 264 | 272 | 296 |
| empty | ≈0 | ≈0 | ≈0 | ≈0 |
| timeout (base) | ≈0 | ≈0 | ≈0 | ≈0 |
| oneHook (base) | 48 | 48 | 48 | 48 |
| redirectRetry (base) | 576 | 552 | 616 | 624 |
| asyncToday | 88 | 64 | 112 | 112 |
| design oneHook / redirectRetry | 800 / 856 | 800 / 880 | 896 / 952 | 896 / 952 |
| frames-only oneHook / redirectRetry | — | — | — | 416 / 472 |
| lean oneHook / redirectRetry | 48 / 272 | 160 / 272 | 160 / 272 | 160 / 272 |

## Matrix

Columns: A simplest mechanism / unnecessary surface; B policy decided once; C reuse of JDK/stdlib/sdk-core;
D per-call allocation and approved §10.2 rules; E gate reach and soundness; F extensibility (approved §13).

| Row | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| SD-1–SD-4 slices | ok | ok | — | — | **issue 1** (gate measured legacy until S9) fixed; **issue 2** (per-commit `:module:check` never runs the gate) fixed | — |
| SD-5 scenarios | ok | — | — | — | **nits 3–5** (PRE_RETRY, async `execute`, fake transport per-call/never reads `remaining()`) fixed; **nit 6** (`transportDone` scenario for SD-25's fast return) added | — |
| SD-6 criteria | ok | — | — | **issue 7** (margin incoherent with the engine as described: 896 B vs 208 B limit) fixed via §6.2.3 | `standard` relative row added (**nit 8**) | — |
| SD-7 gate task | ok | — | ok (JMH JSON fields) | — | **nit 9** (scenario-set / launcher / flag checks missing from SD-7 though §10.6 rows existed) fixed | — |
| SD-8 launchers | **issue 10** (two EA-on launchers; JIT-shape noise up to 112 B breaks 1 B rows) fixed: one JDK 21 launcher, EA off | — | — | — | fixed | — |
| SD-9 fallback | ok | — | — | **issue 11** (trigger not attributable; per-call objects 480 B > frames) fixed | fixed (per slice) | — |
| SD-10–SD-13 packages | **nit 12** (false "no package cycle") fixed | — | — | — | — | ok |
| SD-14–SD-15 Sender | ok (9 members, all justified by §3 row 1) | ok | ok | ok (default `send(request)` → EMPTY) | — | ok |
| SD-16 options | ok | ok | — | **nit 13** (weaker than approved rule 3) fixed | — | — |
| SD-17 AttributeKey | ok | — | — | ok | — | ok |
| SD-18 fast paths | **issue 14** (fast path 2 = second call lifecycle, anti-goal 5) fixed | fixed | — | ok | mutation row added | — |
| SD-19–SD-20 Call | ok | — | — | ok (AtomicLong id: suggestion only) | — | ok (child Call per hedged attempt) |
| SD-21 deadlines | ok | ok | — | **nit 15** (engine check via `remaining()` allocates) fixed | — | — |
| SD-22–SD-23 exceptions | ok | ok | ok | — | — | ok |
| SD-24 engine | **issue 16** (a frame per stage) fixed | — | — | fixed | — | ok (suspend interceptor = new frame type) |
| SD-25–SD-26 leaves, drivers | ok | ok | ok | ok | `transportDone` | ok |
| SD-27 cancellation | ok | ok | ok (FutureTask-style handshake) | **issue 17** (per-call ReentrantLock + region list) fixed: lock and list only on cancel or second thread | — | ok |
| SD-28 buffered/peek | ok | ok (bufferErrorBody kept separate, justified) | ok | — | — | — |
| SD-29–SD-34 transports | ok | **nit 18** (rules 1–2 of retryIf restate classify's first rows) fixed in SD-55 | ok (`TransportFailures` moved to core) | ok | — | ok |
| SD-35–SD-39 plugin model | ok | **nit 19** (two Kahn implementations) fixed in §5.2 | ok | build-time only | — | ok (version ranges = new default member) |
| SD-40–SD-46 trust | ok | ok (one Origin rule, now ASCII-fold per another angle) | `CrossOriginRedirectMarker.isCrossOrigin` correctly not reused (non-ASCII folding, M13) | **issue 20** (origin strings per check) fixed | — | — |
| SD-47–SD-53 context, waits, fork, side | ok | ok (side pipeline uses the main registry) | ok (ClassValue, MdcSnapshot) | §6.2.3 rule 3 (no-op Restorer) | — | — |
| SD-54 Retry options | **nit 21** (multiplier/jitter listed as options, no setter) fixed | ok | ok | — | — | ok |
| SD-55 Retry behaviour | ok | **nit 22** (re-send predicate, idempotent set, 365-day constant stated thrice) fixed | ok (`IDEMPOTENT_METHODS`, #412's constant) | RetryContext per attempt: **nit 23** fixed in §6.2.3 | — | ok (hedging as Retry mode) |
| SD-56–SD-61 Auth | ok | body-replay predicate shared (via SD-55) | ok | ok | — | — |
| SD-62–SD-64 Logging | ok | — | — | **issue 24** (NONE drops the stage, killing SD-64's per-call level) fixed | `standard` row | — |
| SD-65–SD-68 small plugins | ok | ok (#339) | ok | ok | — | — |
| SD-69–SD-73 events | ok | ok | ok (COW lists) | ok | ok (`monitorIdle`, `eventPath*`) | ok (async delivery additive) |
| SD-74–SD-78 SPI, kit | ok | — | — | — | — | **suggestion 25** (deferred features' extension paths verified, paragraph added) |
| SD-79–SD-88 consumers | ok | ok (propagators replace adapter MDC copies) | **nit 26** (SSE buffer re-hand-written where #424 says BAOS) fixed | ok | — | ok (push parser hedge) |
| SD-89–SD-98 spec, docs | unreached: not my angle's mechanisms (bookkeeping) | — | — | — | — | — |
| SD-99–SD-103, SD-106–SD-107 | unreached: added concurrently by another angle during this round; read only where they meet the gate (S2 benchmark renames: consistent) | | | | | |
| SD-104 JDK read timeout | ok | ok | ok | **nit 27** (per-read schedule/cancel unpriced) fixed with probe | — | — |
| SD-105 transport rules once | ok | ok | ok | — | — | — |
| §5 architecture | ok | ok | — | §5.2 rows updated | — | — |
| §6.2.3 allocation | rewritten as a budget (issues 7, 16, 17, 20) | — | — | fixed | — | — |
| §6.17 benchmarks | sketch updated | — | — | — | CI cost derived (**nit 28**) | — |
| §7, §8 deletions, API | unreached: other angles own; no allocation or reuse mechanism | | | | | |
| §10.6 mutations | — | — | — | — | rows added/updated | — |
| §11 risks | — | — | — | updated | updated | — |
| App. A, B | A.1 row 2, 4; A.6 #526; B.6 corrected (it built the Response per call); B.11 added | | | | | |

## Findings (all fixed in the document)

1. issue — SD-1/SD-3/SD-5/SD-9: benchmarks ported "in S9", so after S4 and S6 the gate measured the legacy runtime;
   SD-3's "If S4 exceeds the margin" and SD-9's "after S4" could not fire. Fix: each scenario ported in the slice that
   can build it (S4/S6/S7), SD-1 rows, SD-3, SD-9, A.1, A.6 updated.
2. issue — SD-2: `./gradlew :<module>:check` never reaches `:sdk-benchmarks:verifyAllocations` (gate depends on
   core). Fix: commits touching core main or benchmarks run it.
3. nit — SD-5 `oneHook` named `Stage.PRE_RETRY`, absent at `a204323` (`grep PRE_RETRY Stage.kt` → none). Fixed to
   `POST_RETRY`.
4. nit — SD-5 `async` today form `.execute(request)` does not compile (probe). Fixed to `.sendAsync(request)`.
5. nit — SD-5/M7/B.6: design says pre-built Response, but M7's probe built one per call (bare 200/264 B, empty below
   bare on JDK 21). Fixed M7, B.6; SD-5 now requires a zero-allocation fake that calls `checkBeforeSend` and reads
   `remaining()` like real transports (else the `Duration` is never priced).
6. nit — SD-25(2)'s fast return had no check reaching it. Added `transportDone` ≤ `redirectRetry` + 1 B.
7. issue — SD-6 margin vs design: the engine as §6.2 described it allocates 896 B on oneHook vs a 208 B limit (EA
   off; 800 B EA on). Fixed: §6.2.3 budget; lean prototype 160 B (JDK 21 EA off), redirectRetry 272 vs base 624.
8. nit — approved §10.2 rule 4 had no exact check: `standard` ≤ `redirectRetry` + 1 B added.
9. nit — §10.6 rows asserted scenario-set and launcher checks SD-7 did not specify. SD-7 now specifies them.
10. issue — SD-8: EA-on gating on two JDKs; measured EA swings up to 112 B across JDKs and benchmark methods make the
    1 B same-run rows fragile, and "JDK 21 hides frames" was a toy-chain result. Fixed: one JDK 21 launcher with
    `-XX:-DoEscapeAnalysis` (JDK 11 and 21 then equal but for JDK class layout).
11. issue — SD-9: a state machine fixes frames only; 480 B of the 896 B were per-call objects. Fixed: attribute by class
    (JMH `-prof jfr`) first; async scenarios included.
12. nit — SD-10 "no package cycle" false once `Sender.of`/`Call` reach the engine. Fixed wording with the base grep.
13. nit — SD-16 weaker than approved rule 3. Fixed.
14. issue — SD-18 fast path 2 re-implements the call lifecycle (events, deadline, classification). Fixed: shared
    internal functions, with/without-slot test rows, mutation row; `sendAsync` never takes a fast path.
15. nit — SD-21 engine deadline check through `remaining()`'s `Duration`. Fixed (long nanos).
16. issue — SD-24 one continuation per stage incl. secret check and transport. Fixed: `descend` (tail calls) +
    `proceedFrom` frames only for stages with work on the way back.
17. issue — SD-27 per-call `ReentrantLock` (+ registry list) on every call. Fixed: FutureTask-style CAS state; lock and
    list published only on cancel or a second thread. Concurrency angle should re-check the handshake wording.
18. nit — SD-55 rules 1–2 and SD-29's first rows decided twice. Fixed: one internal function.
19. nit — two Kahn implementations (SD-35, SD-38). Fixed in §5.2 `OrderResolver`.
20. issue — SD-40 "compared as strings" built origin strings per check (part of the 480 B). Fixed: char-by-char ASCII
    fold against the trust root's URL; semantics of the other angle's rule unchanged.
21. nit — SD-54 listed multiplier/jitter as builder options; §6.8 has no setter; base has them fixed. Fixed.
22. nit — SD-55/56/59 re-send predicate, `IDEMPOTENT_METHODS`, 365-day constant each stated separately. Fixed: decided
    once, #412's `MAX_PACING_DELAY`.
23. nit — approved rule 5: `RetryContext` per response. Fixed in §6.2.3 (built only for user predicates or a retry).
24. issue — SD-62 vs SD-64: Logging at NONE dropped its stage at build, so the per-call `Logging.LEVEL` SD-64 keeps
    did nothing. Fixed: stage kept, skipped per call without a frame; gated by `standard`.
25. suggestion — SD-75: verified approved §13's deferred features stay additive (hedging via child Calls, suspend
    interceptor, version ranges, connection events); paragraph added.
26. nit — SD-83 replaced `ByteArrayBuilder` by another hand-written array while closing #424, which proposes
    `ByteArrayOutputStream`. Fixed: BAOS with bulk writes per chunk.
27. nit — SD-104 per-read schedule+cancel on a shared STPE, default on, unpriced. Fixed: arm only when `available()`
    is 0, one Runnable per stream; probe: JDK 21 `available()`=1 with bytes buffered, JDK 11 always 0 (degrades to
    arming every read).
28. nit — gate CI cost stated without a number. Derived in §6.17 and §11 (≈6.5 s per scenario; Build step 71–280 s).

Counts: 10 issue, 17 nit, 1 suggestion; all fixed or applied.

## Not fixed / left

- Margin value 160 B stays "needs maintainer confirmation" (SD-6, unchanged status). The budget leaves a one-hook call
  ~48 B under it in the prototype; a real `Call` has a few more fields, so S4 should expect to be near the limit.
- `Call.id` from one global `AtomicLong` (contended at very high call rates): suggestion only, not applied.
- Async scenario of the new engine not prototyped (only today's: 112 B EA off); the budget's async rule is by
  construction.

## Unreached cells

- SD-89–SD-98 (spec/docs bookkeeping): outside this angle's mechanisms.
- SD-99–SD-103, SD-106, SD-107: added by another angle during this round; not reviewed for reuse/performance beyond
  their meeting point with the gate.
- §7 deletions and §8 API tables: no allocation or reuse mechanism; owned by other angles.
- The repository's `r8Run` interaction with `sdk-benchmarks`: not run (Google Maven unreachable here, M12).
