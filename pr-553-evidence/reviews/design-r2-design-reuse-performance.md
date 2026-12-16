# design-r2 — design-reuse-performance

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (edited concurrently; each edit re-read
its region first; commits landed mid-round, `679ae73` at the end). Skill references loaded: reviewing-prs `design.md`,
`reuse.md`, `performance.md`; designing-code `design-rules.md`, `deciding-once.md`.

## Probes (under `probes/design-reuse-performance-r2/`)

- `repo/` — copy of round 1's JMH module. New: `Lean2.kt` + `Lean2Benchmark.kt` (budgeted engine prototype with a
  realistic `Call` — every field §5.2 names, flags via field updater — and a transport stage doing `checkBeforeSend`,
  `remaining()`, one `onAbort` per attempt: hook in a field / list at first hook / none; and the delivered response
  rebuilt around a wrapping body carrying the `Call`), `JitProbe.kt` (toy box/concat/local).
- Logs: `jmh21-noea-lean2.log`; `jmh21-noea-short.log`; `jmh21-noea-noosc-{short,long}.log`;
  `jmh{21,11}-noea-noosc-all.log`; `jitprobe21.log`; `jfr/` (JMH `-prof jfr` run); `histo/Histo.java` (Epsilon GC +
  `GC.class_histogram -all` diff over 1,000,000 calls); `tools/reflow.py` (paragraph rewrap at 120 cols).

Key numbers (B/op, JDK 21.0.13 unless noted):

| Measurement | Value |
|---|---|
| base `redirectRetry`, EA off only, 3×1 s / 1×200 ms warm-up (two runs) | 624 / 652.0, 626.6 |
| base `redirectRetry`, EA + OptimizeStringConcat off, either warm-up | 680 (JDK 11: 672) |
| 15 benchmarks, EA + OSC off, short vs long | agree within 0.01 B; 15.7 s vs 96.7 s |
| realistic `Call`, `onAbort` in field / list / none, one hook | 168 / 248 / 168 (JDK 11 same) |
| same, redirect + retry, field / list | 280 / 360 |
| abort handle by wrapping the delivered body, one hook | 600 (JDK 11: 568) |
| exact by class, one hook (field) | `Call` 96, shell continuation 40, driver 16, start wrapper 16 = 168.0 |
| JFR `ObjectAllocationSample` weights, same call | continuation 139.7, `Call` 17.2, driver 11.0 |

## Round 1 fixes re-verified

All 28 still hold in the current text (SD-1/3/5/9 per-slice porting; SD-2; `POST_RETRY`; `.sendAsync`; pre-built
response; `transportDone`; §6.2.3 budget; `standard` row; SD-7 checks; one launcher; attribution (now corrected, see
F3); SD-10 wording; SD-16 rule 3; SD-18 shared functions; SD-21 long nanos; SD-24 `descend`/`proceedFrom`; SD-27 no
per-call lock (concurrency's round-2 rewrite keeps it: table only on cancel or second thread); SD-55 decided once;
`OrderResolver`; SD-40 allocation-free (security's new authority scan reads the stored `URL.authority`: still no
allocation); SD-54; `MAX_PACING_DELAY`; RetryContext rule; SD-62; SD-75 paragraph; SD-83 BAOS; SD-104 `available()`;
CI cost). Numbers they quoted were restated under the corrected flags (F2).

Later edits by other angles checked against §6.2.3 and "costs nothing unless configured": concurrency's leaf field,
hook field + CAS, region table on demand, flags-word delivery CAS — no per-call object (re-measured: F1's prototype
models them, 168 B); security's authority scan, userinfo-by-authority, one origin function — no allocation on the
trusted path; `emitIfObserved` inline helper — no allocation unobserved; SD-57's token cache reading the pipeline clock
— configured path only (suggestion S2); SD-104's keep-alive watchdog — per armed read only, stated.

## Matrix

Columns: A simplest mechanism / unnecessary surface or module; B each policy decided once; C reuse of JDK/stdlib/
sdk-core; D per-call allocation, approved §10.2 rules; E gate reach, soundness, CI cost; F extensibility (approved §13).

| Row | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| §1, §2 measurements | ok | — | — | M20, M21 added | M14 kept, superseded where flags matter | — |
| SD-1–SD-4 | ok | ok | — | — | ok (per-slice porting holds) | — |
| SD-5 scenarios | ok | — | — | **F1** (fake: no `onAbort`, no body) fixed | **F1** fixed; **F10** `logHeaders` reach stated; **F11** stale JIT claim fixed | — |
| SD-6 criteria | ok | — | — | numbers restated (M20/M21) | **F4** latency unmeasured, fixed | — |
| SD-7 gate task | ok | — | ok | — | flag check extended (F2) | — |
| SD-8 launcher | ok | — | — | — | **F2** OSC moves counts; fixed + CI cost cut 6× | — |
| SD-9 fallback | ok | — | ok (Epsilon + histogram) | — | **F3** JFR misattributes; trigger made measurable | — |
| SD-10–SD-13 | ok | ok | — | — | — | ok |
| SD-14 `Sender` | ok | **F6** (task future thrice) fixed | ok | ok (pipeline overrides) | — | ok |
| SD-15–SD-23 | ok | ok | ok | ok (fast path 2: 96 B `Call` + 24 B `Duration` < 160) | ok | ok |
| SD-24–SD-26 engine, drivers | ok | ok | ok | **F5** suspended-leaf objects vs table, fixed | `transportDone` ok | ok |
| SD-27 cancellation | ok | ok | ok (FutureTask-style) | **F1** abort-handle attachment specified | ok | ok |
| SD-28 buffered/peek | ok | **F7** (zero read) fixed | ok | — | — | — |
| SD-29–SD-34 transports | ok | ok | ok | ok | `onAbort` now priced (F1) | ok |
| SD-35–SD-39 plugin model | ok (install scope keeps approved shape) | ok | ok | build-time | — | ok |
| SD-40–SD-46 trust | ok | **F8** query-name folding twice, fixed | ok (`UrlRedactor`'s comparison reused) | ok (no alloc trusted path) | — | — |
| SD-47–SD-53 | ok | **F6** fork | ok | ok (no-op restorer shared) | — | — |
| SD-54–SD-61 built-ins | ok | ok (365-day slice in SD-50 vs `MAX_PACING_DELAY`: different purposes, kept apart) | ok | bearer path ungated (S1, S2) | — | ok |
| SD-62–SD-68 | ok | ok (SD-64 one comparison for logs + events) | ok | ok | `standard` row ok | — |
| SD-69–SD-73 events | ok | ok (`emitIfObserved`) | ok | ok | `monitorIdle`, `eventPath*` ok | ok |
| SD-74–SD-78 SPI, kit | ok: `sdk-plugin-testing` justified (approved §10.3, in-repo consumers) | — | — | — | — | **F9** §13 coverage 4/8, fixed |
| SD-79–SD-88 consumers | ok | **F7** SSE reader | ok (BAOS) | ok | — | ok (push parser) |
| SD-89–SD-98 | ok (SD-98 builder methods: #467 asks; reuse `parseDuration`) | ok | ok | — | SD-97 detekt reach stated | — |
| SD-99–SD-101 | ok (tier: #469 names generated-code helpers; `toProxySelector` #392 asks) | ok | ok (`Objects.hash`) | off hot path | — | — |
| SD-102 otel module | ok: #468 and #213 ask for it, unpublished | — | — | — | — | — |
| SD-103–SD-107 | ok | **F7** one read function | ok (`TeeSink` check reused) | SD-104 per armed read, stated | — | — |
| §5 architecture | `SdkTask` row added (F6) | ok | — | ok | — | — |
| §6.2.3 budget | ok | — | — | **F1**, **F5** rows; headroom 40 B / 560 B | "What holds" used `-prof jfr` (**F3**) fixed | — |
| §6.17 benchmarks | sketch updated | — | — | — | cost 96.7 → 15.7 s per 15 | — |
| §7 deletions | ok (`interruptibleFuture` → `SdkTask`) | ok | ok | — | — | — |
| §8 public API | ok (no surface without an issue or approved design) | — | — | — | — | ok |
| §10.6 mutations | rows added (F1, F2) | — | — | — | ok | — |
| §11 risks | rows updated (F1–F3) | — | — | — | CI fallback made concrete | — |
| App. A, B | A.1 row 4; B.18 added | | | | | |

## Findings (all fixed in the document)

- **F1 issue** — SD-5, §6.2.3, SD-27 (round-1 miss: cells SD-5 E, §6.2.3 D). The fake transport registered no
  `onAbort` hook and returned body-less responses, so the gate never priced two costs every real call pays: hook
  storage (§6.2.3 then allocated a list at the first hook) and the delivered response's abort handle (SD-27/SD-83, no
  mechanism). Measured: list 248 B, body wrap 600 B, vs `oneHook` limit 208 B; field 168 B. Fix: fake registers one
  pre-built hook and returns a pre-built body; §6.2.3 table row; SD-27 attaches the handle as one internal field of the
  delivered `Response` (no wrapper, no copy); §10.6 row; M21; B.18. Converged with the concurrency angle's concurrent
  hook-field rewrite.
- **F2 issue** — SD-8 (round-1 miss: my EA-off fix). "With escape analysis off the gate counts every object" was
  false: C2's `OptimizeStringConcat` removed 56 B from base `redirectRetry` and the count moved with warm-up (624 vs
  627/652 B). Fix: add `-XX:-OptimizeStringConcat` (680 B either way; 15 benchmarks agree within 0.01 B short vs long),
  which lets the gate run 1×200 ms + 2×200 ms: ~14 s for 13 scenarios instead of ~85 s. SD-6, SD-7, §3 row 19, §5.1,
  §6.17, §10.6, §11, A.1 updated; M20, B.18.
- **F3 issue** — SD-9 (round-1 miss: my fix 11) and §6.2.3 "What holds" (another angle's text). JFR allocation samples
  put 140 B of a 168 B call on a 40 B continuation and 17 B on the 96 B `Call`; "continuation classes account for it"
  was not measurable. Fix: exact Epsilon-GC class-histogram diff (sums to JMH's 168.0 B); trigger = continuation bytes
  ≥ excess + shell frame.
- **F4 issue** — SD-6/SD-3 (round-1 miss). With the gate's flags its scores are not latencies, and approved §15's
  acceptance ("latency within measurement noise") had no measurement. Fix: `-PjmhLatency` run with default flags at
  `a204323` and S4, posted on #526; sketch.
- **F5 nit** — SD-25 (3) / §6.2.3: `AtomicInteger` + callback + timer vs a table row of one callback. Fix: leaf object
  is callback and CAS state; timer task only with a deadline.
- **F6 nit** — SD-14, SD-51, SD-57: one task-future mechanism described three times. Fix: `SdkTask` in §5.2, cited.
- **F7 nit** — SD-107, SD-83: IO-1 zero-read rule written per loop; the new SSE chunk read missing from "every site".
  Fix: one internal read function (lands in S4), SSE reader added, §6.11 test row.
- **F8 nit** — SD-41: "ASCII case folding" vs `UrlRedactor`'s `lowercase()` (`UrlRedactor.kt:202`) for the same
  registry. Fix: one function, OBS-12's existing comparison (strips a superset). Security angle should confirm.
- **F9 nit** — SD-75: deferred-features paragraph covered 4 of approved §13's 8. Fix: `race`, conflicts, ordering
  overrides, background tasks, non-blocking body added.
- **F10 nit** — SD-5: `logHeaders` under `slf4j-nop` prices only the level-off path. Fix: scope stated.
- **F11 nit** — SD-5: "JIT-dependent bytes" of a per-call `Response` stale under the new flags. Fix: 296 B (M20).

Counts: 4 issue, 7 nit; all fixed.

## Suggestions (not applied)

- S1: a `bearer` gate scenario (cached token) — SD-56/57 add per-call machinery nothing prices.
- S2: SD-57 cache lookup keyed by the scope `List` (content equality), `TokenRequest` built only on fetch.
- S3: SD-64 header-name comparison via a `String.CASE_INSENSITIVE_ORDER` set instead of lower-casing each name.
- S4: `Call.id` from one global `AtomicLong` (round 1).

## Not fixed / left

- Margin value stays "needs maintainer confirmation" (SD-6). No new decision of mine needs confirmation.
- F1's attachment field on `Response` and F8's folding are inside other angles' mechanisms; flagged for the
  concurrency and security angles.

## Unreached

- Issue and spec ledgers (out of scope for this round).
- `r8Run` with `sdk-benchmarks` (Google Maven unreachable).
- The new engine's async path is not prototyped; §6.2.3's async rows hold by construction.

## Skill feedback

`performance.md` helped (probe-don't-read); it is missing two lessons this round needed: JFR allocation samples cannot
attribute a steady per-call mix, and allocation counts under JMH depend on C2's escape analysis and string-concat
optimisation unless both are off. Not filed (this round may not write to GitHub).
