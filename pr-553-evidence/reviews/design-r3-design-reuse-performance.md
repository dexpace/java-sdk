# design-r3 — design-reuse-performance

Documents: the system design, the issue ledger, the spec ledger (working tree over `2a7fbdc`, edited concurrently; each
edit re-read its region first). Read: every design hunk `c7a7fdc..2a7fbdc` in my angle (word diffs saved under
`probes/design-reuse-performance-r3/wd-*.txt`), the text living with each, both ledgers' NFR and performance rows
(and the issue-ledger rows for #525, #526, #528, #243, #260, #302, #348, #397). Skill references loaded:
reviewing-prs `design.md`, `reuse.md`, `performance.md`; designing-code `design-rules.md`, `deciding-once.md`.

## Probes (`probes/design-reuse-performance-r3/`)

- `repo/` — round 2's JMH module plus `Lean3.kt` / `Lean3Benchmark.kt`: the budget prototype rebuilt to the design at
  the head — `Call` with every §5.2 field (suspended leaf and fork owner added), hook field CAS'd through an
  `AtomicReferenceFieldUpdater` (empty / hook / copy-on-write `Runnable[]` / shared marker, swapped back at a superseded
  attempt's end), region field entered/left by CAS (table only on a second thread), delivery CAS on the flags word,
  SD-40's allocation-free origin check with the authority scan, fast path 1 gated on that scan; transport stage
  registering one or two pre-built hooks; the rejected list and wrapping-body variants; round 2's `L2` one-hook
  prototype in the same run. Logs `jmh21-lean3b.log`, `jmh11-lean3b.log` (flags `-XX:-DoEscapeAnalysis
  -XX:-OptimizeStringConcat`, `-wi 1 -w 200ms -i 2 -r 200ms -f 1 -prof gc`).
- `histo/Histo3.java` — Epsilon GC + `GC.class_histogram -all` over 1,000,000 calls; `RespSize.java` (Response
  instance size at base); `ARSize.java` (`AtomicReference` instance size).
- `jdkhook/OneHook.java` — the JDK transport's abort as ONE hook holding only the native future, against a
  `com.sun.net.httpserver` server that stalls the body (and one that holds headers 3 s), JDK 11.0.33 and 21.0.13.

| Measurement (B/op, JDK 21.0.13 / 11.0.33) | Value |
|---|---|
| bare transport / empty pipeline with fast path 1 + authority scan | 0 / 0 (both JDKs) |
| one hook, full `Call`, one abort hook | 176 / 176 (round-2 prototype same run: 168 / 168) |
| one hook, two abort hooks per attempt | 200 / 200 |
| redirect + retry, one / two abort hooks | 288 / 312 (both JDKs) |
| rejected: hooks in a list; delivered response wrapped | 256; 608 (576 on JDK 11) |
| exact by class, one hook | `L3Call` 104, continuation 40, driver 16, start wrapper 16 = 176.0 |
| exact by class, two hooks | the same + `Runnable[]` 24 = 200.0 |
| `Response` instance at base | 40 B with 6 fields (one more reference field still fits: 40 B) |
| `AtomicReference` instance | 16 B (JDK 11 and 21) |
| one JDK hook, delivered body stalled, run 300 ms into a blocked read | read fails `IOException: closed` at 308 / 302 ms |
| same hook before headers (server holds headers 3 s) | 11: future left incomplete; 21: future completed by the cancel |

## Matrix

Columns: A simplest mechanism (question the fixed text first); B each policy decided once; C reuse of JDK/stdlib/
sdk-core; D per-call allocation and approved §10.2 "costs nothing unless configured"; E gate reach, soundness, CI cost;
F extensibility (approved §13).

| Row | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| §2.4 M20–M22 | ok | — | — | **F2** M21's `Call` lacked two §5.2 fields; M22 added | M22 re-measured both JDKs | — |
| SD-5 scenarios, fake transport | ok | — | — | **F1** fake's "one hook as both transports do" was false for JDK; true again after fix | numbers → M22 (F2) | — |
| SD-6 criteria | ok | — | — | numbers → M22 (F2) | ok | — |
| SD-7, SD-8 gate task and launcher | ok | — | ok | — | ok (unchanged since r2) | — |
| SD-9 fallback | ok | — | ok | — | ok (M21's JFR figure is a historical fact, kept) | — |
| SD-14, §5.2 `SdkTask` | ok | ok (one `SdkTask`; `CallFuture` is the engine's own, sharing `BlockingRegions`) | ok | ok | — | ok |
| SD-16, SD-18 merge, fast paths | ok | ok (SD-18's origin test is SD-40's scan) | — | ok: scan costs 0 B (M22) | `empty` pair holds | — |
| SD-21 blocking await in a region | ok | ok | ok | ok (single-thread region: field CAS, no table) | — | — |
| SD-24, SD-25 leaf, timer field | ok (leaf-as-Runnable would save the 16 B timer task on async+deadline: suggestion S1) | ok | ok | ok (configured paths) | — | — |
| SD-26 drivers, claim | ok | ok | ok | ok (an `instanceof` before park) | — | — |
| SD-27 flags CAS, hook field + markers, region table for forks and bound side calls, delivered-interrupt | ok: each lighter than the list/flag it replaced | ok | ok | ok: table only on cancel, fork, bound side call, second thread; markers only on abort; measured (M22) | ok | — |
| SD-29–SD-31 transports | ok | ok | ok | ok | — | ok |
| SD-32 JDK transport | **F1** second hook heavier than needed | — | ok | **F1** 24 B array per JDK call | **F1** unpriced by the one-hook fake | ok |
| SD-40 origin, authority scan | ok | ok: one function (SD-18, SD-41, SD-43, SD-44, SD-52, Redirect's `crossOrigin` cite it) | ok (`URL.authority`, a field) | ok: 0 B (M22) | — | — |
| SD-41 registry comparisons | ok | **F6** SD-52's refusal not tied to the check's comparisons | ok (`UrlRedactor`'s) | ok | — | — |
| SD-44–SD-46 | ok | ok | ok | ok | — | — |
| SD-47–SD-50 context, waits | ok | ok | ok | ok (shared empty context) | — | — |
| SD-51 fork owner | ok | ok | ok | field in `Call` (+8 B with the leaf, F2) | — | — |
| SD-52 side requests | ok | **F6** fixed | ok | configured only | — | — |
| SD-57 bearer cache | ok | ok | ok (`ConcurrentHashMap`) | configured only (r2 suggestion S2 stands) | not gated (r2 S1 stands) | ok |
| SD-59 Redirect | ok | ok | ok | REDIR-29 ok | — | — |
| SD-62–SD-64 Logging | ok | ok (header names `lowercase()` vs `HttpHeaderName`: agree on ASCII; r2 S3 stands) | ok | configured only | `logHeaders` reach stated | — |
| SD-69–SD-73 events, payload classes | ok | ok (`emitIfObserved`) | ok | payloads only when observed | `monitorIdle` pairs ok | ok |
| SD-83 SSE close, SD-84 | ok | ok | ok | per stream | — | ok |
| SD-87 shrink test | ok | — | — | **F8** by-name reach named only the flags updater | — | — |
| SD-104 watchdog lifecycle | ok | ok | ok (STPE) | per armed read (unchanged mechanism) | — | — |
| SD-107 zero-read | ok | **F5** observer missing from "every site" | ok (`TeeSink`'s check) | — | — | — |
| §5.2 types | ok | **F7** `BlockingRegions` row stale | — | — | — | — |
| §6.2.3 budget | ok | ok | ok | **F2** numbers; **F8** CAS fields' mechanism unnamed | "What holds" numbers → M22 | — |
| §6.3 transport table | **F1** fixed | — | — | — | — | — |
| §6.17 benchmarks | ok | — | — | — | cost unchanged (~1 s/scenario) | — |
| §10.3, §10.6 new rows | ok | — | — | — | §10.6 gate row numbers → M22 | — |
| §11 risks | — | — | — | headroom → M22 (32 B) | ok | — |
| A.4 new rows | ok | — | — | — | — | — |
| B.12, B.18 | — | — | — | B.18 gains M22's run; B.12 the one-hook probe | — | — |
| Spec ledger NFR-1…11, 15, 17 | ok | — | — | — | NFR-17 names NFR-18 | — |
| Spec ledger NFR-18 | — | — | — | — | **F3**, **F4** | — |
| Spec ledger NFR-19, CALL-9, PIPE-48, PIPE-55, PIPE-56, RETRY-50, REDIR-29, OBS-45, EVT-2 | ok | ok | — | ok (PIPE-55's "nothing beyond the bare call": 0 B measured with the scan) | ok | — |
| Spec ledger BODY-25 | — | ok (already names the logging observer; the design was the incomplete one, F5) | — | — | — | — |
| Issue ledger #525, #526, #528, #302, #348, #243, #397 | — | — | — | — | ok | — |

## Findings (all fixed)

- **F1 issue** — SD-32, §6.3 table, §6.2.3 table, SD-5 (text added in round 2, `5155ea8`). The JDK transport registered
  a second `onAbort` hook per attempt to close the delivered body. By §6.2.3 rule 2 a second hook moves the field to an
  array: every JDK call then allocates a 24 B `Runnable[]` (M22: 176 → 200 B one hook, 288 → 312 B redirect + retry,
  class histogram shows the array), which the gate never prices because its fake registers one hook "as both reference
  transports do" — false for JDK — and §6.2.3's row said "nothing more". Questioning the text first: the defect it fixes
  (native cancel frees no body read after headers) needs no second hook. One hook holding only the native future
  cancels it while incomplete (JDK ≥ 16) and, once it holds a response, closes that response's body stream: probe
  `jdkhook/OneHook.java` fails the blocked read at 308/302 ms on JDK 11/21 (the two-hook design's direct close: 306/304).
  Fix: SD-32 rewritten to one hook with the probe and a *Rejected* entry; §6.3 table; §6.2.3 row ("one hook per
  attempt; a second adds rule 2's array, 24 B"); B.12 gains the probe; M22.
- **F2 nit** — M21, SD-5, SD-6, SD-27, SD-73, §6.2.3, §10.6, §11, B.18. M21 claimed "a `Call` holding every field §5.2
  names", but its `Call` (96 B) lacked the suspended-leaf and fork-owner fields; with them the `Call` is 104 B and one
  hook costs 176 B (not 168), redirect + retry 288 B (not 280), list 256 B, wrap 608 B; headroom 32 B and 552 B. Fix:
  M21 qualified, new M22 row, every derived number updated and cited to M22.
- **F3 issue** — spec ledger NFR-18 (applied verbatim to the spec): "the JIT's escape analysis off, so the count is the
  code's" contradicts SD-8 and M20 (escape analysis off alone still moved `redirectRetry` 624–652 B). Fix: every
  allocation-removing optimisation off; reference implementation names both flags.
- **F4 issue** — NFR-18: "a fake transport that allocates nothing per call" permits a fake that registers no abort and
  returns body-less responses, the gate round 2 showed misses hook storage and abort-handle costs. Fix: the fake does
  toward the core what the reference transports do (registers its abort, returns bodies).
- **F5 nit** — SD-107: "every site" of the zero-read rule omitted SD-63's response observer, whose test row takes over
  `LoggableResponseBody`'s fail-fast row (and BODY-25 already names it). Fix: added, with its slice (S6).
- **F6 nit** — SD-52 (1): the side call's refusal of a secret header, query parameter or userinfo did not say it uses
  SD-41's comparisons, while SD-41 lists every other caller of its one query-name function. Fix: tied to SD-41's
  comparisons and userinfo reading ("what the check would strip is what this refuses").
- **F7 nit** — §5.2 `BlockingRegions`: "created only for a second thread or a cancel", stale since SD-27 and §6.2.3
  rule 2 added forks and bound side calls. Fix: row aligned.
- **F8 nit** — §6.2.3 rule 2 named the flags' `AtomicIntegerFieldUpdater` but not how the region and hook fields are
  compared and set (an `AtomicReference` each is 16 B per call, measured), and SD-87 named only the flags field as an
  R8 by-name reach. Fix: rule 2 states static `AtomicReferenceFieldUpdater`s; SD-87 names the three CAS fields and how
  the shrink app reaches them.

Counts: 3 issue, 5 nit; all fixed. Nothing marked "needs maintainer confirmation" by me (SD-6's margin value stays as
it was).

## Suggestions (not applied)

- S1: SD-25 (7)'s timer task could be the leaf itself if the CAS winner clears the leaf's references (saves 16 B per
  async suspension with a deadline). Not a defect.
- Round 2's S1 (bearer gate scenario), S2 (`TokenRequest` per call), S3 (`lowercase()` per header name) still stand.

## Observations for other angles (not fixed; outside this angle)

- Issue ledger #260 row: "OkHttp and JDK 21" — the design runs the contract case on JDK 11 and 21.
- Two lines another reviewer added are 121 characters (`ASYNC-7 deleted (no adapter…`, `error="invalid_token"`…).

## Unreached

- `r8Run`: still not runnable (Google Maven refused by the proxy, `dl.google.com` 403). The r1/r2 cell "`r8Run` ×
  `sdk-benchmarks`" is reached by construction instead: `sdk-benchmarks` builds its JMH jar `--offline` (this round's
  probe), is not shrunk, and SD-87 does not involve it; SD-87's new by-name-reach sentence (F8) is not proven by a run.
- The engine's async path is still not prototyped; §6.2.3's async rows hold by construction.

## Skill feedback

`performance.md`'s "probe, don't read" found F1 and F2 (both read as fine on the page). Still missing the two lessons
round 2 named (JFR misattribution; escape analysis and string-concat optimisation), and a third from this round: a
budget prototype's claim to model "every field" should be checked field by field against the type list it cites. Not
filed (no GitHub writes this round).
