# plan-r2 — verification-risk

Fresh reader. Probes ran in an unpacked copy of `a204323` at
`/tmp/claude-0/s/270675820248/scratchpad/probes/verification-risk-r2/base` (Gradle 9.5.0 offline, JDK 8u514 / 21,
4 cores, load average 5–6 from other builds). Google's Maven still refused (proxy 403), so `r8Run` never ran.
Skills loaded: `java-sdk-verifying-changes` (SKILL.md and every reference), `java-sdk-reviewing-prs`'s
`testing.md`, `performance.md`, `rounds.md` (setup blocks).

## Round-1 fixes re-checked (current plan)

F1 gate `sdk-example`/`sdk-shrink-test` check, F2 keep/service regex, F3 `keep`, F4 1 B wording, F5 detekt reach
(extended, below), F6 Kover dry run, F7 skipped-row XML check, F8 OkHttp on JDK 8, F9 J4 in jdkhttp, F10 CI as
`r8Run` fallback, F11 plant log, F12 disposition-row plants (§3.2), F13 pinning trigger (stop rule 2, design §11),
F14 CI estimate (rewritten, below), F15 part-branch gate cell, F16 trigger column, F17 SD-33 rows in S4 c8 (now
"its three plants", another reviewer's change): all present (grep of each anchor phrase).
`gh api …/runs?branch=main&status=success&per_page=8` + §3.2's jq re-derived 55–192 s (run 49537009318 = 71 s).

## Matrix

Columns: (a) claim, (b) reach (probe), (c) a planted defect fails it, (d) recorded where a reviewer reads it.

| Step | (a) | (b) | (c) | (d) |
|---|---|---|---|---|
| Commit gate, module form | SD-2 | holds; now also reaches `interleavingTest` via `:sdk-core:check` (dry run) | round 1 | §2.4 |
| Commit gate, full form | build files | S4 c9 adds the Lincheck catalog entry → full form (c9 already full) | — | S4 Verify |
| `keep` | names a missing class | unchanged since round 1 | round 1 plant | §2.4 |
| `verifyAllocations` | module/root `check`, CI, gate for core main/benchmarks | benchmarks depend only on `sdk-core` (design §6.17 sketch), so the gate's condition is complete | S1 c2 `ByteArray(512)`, S4 c15, J5, S7 c6 plants scheduled; unreached: module absent at base | baseline file, log |
| `allocationHistogram` | within 1 B | wording holds | unreached (module absent) | S1, S4, S6 exit |
| SD-9 trigger | measurable | "shell frame" = the shell's continuation class (design M22: 40 B), readable in the histogram | — | stop rule 2 |
| detekt | reach stated, workaround | **issue V6**: "disable block removed" reaches no `jmh`/`testFixtures` source | planted empty `if` in a fixture: passes `:sdk-core:detekt`; with `detekt { source.from("src/testFixtures/kotlin") }` it fails (EmptyIfBlock), plus a finding already at `FakeHttpClient.kt:74` | §2.4 |
| Kover, new modules | dry run lists `test` | holds | round 1 | §2.4 |
| `testOnJdk21` | wired, rows ran | holds; filter now named to leave out the Lincheck class | — | §2.4 |
| Lincheck test (design §10.9) on the JDK 8 task CI runs | — | **issue V1**: absent from the plan. **issue V2**: `sdk-core`'s JDK 8 `test` (CI runs it: `java.version=1.8.0_514` printed) carries Kover's agent | under the agent: `[WARN] Unable to transform` in XML `system-err`, plant (lock-free region exit) unfound, run green; Kover off for the task: no WARN, plant found (5 s); two plant runs printed identical interleavings | §2.4, S4 c9/c14, §7, §8 |
| Separate task reach | in `check`, not `koverVerify` | `:sdk-core:check --dry-run` lists it, `:koverVerify --dry-run` does not; runs on JDK 8u514 | plant found | §2.4 |
| `r8Run` before ready | §1.5, §5 | **issue V4**: P6 "each check passes" contradicted §1.5's fallback; **issue V5**: S8 C2 plant had no route without Google | unreached (Google 403) | P6, §1.5, §5 step 1 |
| Plant log | timing, record, rerun | **nit V7**: `<N>` undefined for S1's plants (before the PR) | — | §2.4 |
| §10.9 plants | each row fails under its plant | scheduled in c9/c14 with the task | probe above | S4 table |
| §10.6 plants vs plan | every row scheduled | 135 row names grepped: 12 not verbatim, each present under a shortened name (read one by one) | — | S4–S8 tables |
| Pinning trigger | observed | the kit's `testOnJdk21` fails through its listener (design §10.2); sdk-core's and jdkhttp's `testOnJdk21` run no listener, which the plan states ("no task watches … before S8 K1") | — | stop rule 2 |
| CI time | estimate | **issue V3**: Lincheck omitted; Kover race factor called unmeasured | 100,000 barrier races over a main-code CAS: 2.3–2.7 s with Kover, 0.63–0.66 s without (3.4–4.3×); Lincheck toy 25–40 s / 5,000 invocations | §7, §2.4, stop rule 2 |
| CI limit | step `timeout-minutes: 10` | `git show a204323:.github/workflows/ci.yml`: step-level 10, no job limit; plan's `ci:` lever is right | — | stop rule 2 |
| Exit criteria | measurable | **nit V8**: S2 "gate's values are unchanged" | — | S2 exit |
| Risk rows | trigger → response | S4 row lacked §10.9 triggers (folded into V1) | — | §7 |

## Findings (all fixed)

- **V1 issue** (S4 commits 9 and 14; §2.4; §7 S4 row; §8): design §10.9's `CallStateInterleavingTest` (added after the
  plan was drafted) was in no commit, plant list, catalog change or task. Fix: c9 adds `interleavingTest` and Lincheck
  4.0 with every row but the fork row, each with its §10.9 plant; c14 the fork row; Verify reads its XML and time after
  c9 and c14; S4 risk row gains its triggers (report, `[WARN]`, surviving plant) and responses; §8 records it.
- **V2 issue** (§2.4; design §10.7): the JDK 8 task CI runs is Kover-instrumented, where Lincheck passes vacuously.
  The design's §10.9 was fixed concurrently by its own reviewer (own task, Kover off). Plan: §2.4 bullet with the
  probe, the `grep -c '\[WARN\]'` reach check, `:koverVerify`'s exception; Plant command names the task; §5 step 1
  names it. Design §10.7's task list gained it (small edit, recorded in plan §8).
- **V3 issue** (§7 CI estimate; §2.4; stop rule 2): estimate omitted Lincheck (a toy at 5,000 invocations × 34
  scenarios = 14–23 min) and left Kover's factor unmeasured (3.4–4.3× on a model race → 190–235 s for the three rows).
  Fix: measured figures with conditions; `interleavingTest` invocations capped so the task stays under 60 s with every
  plant still failing; path growth stated as 2 min uninstrumented, 4–5 at the factor, slowest base run near 480 s from
  S4; stop rule 2's trim names the invocation count.
- **V4 issue** (P6): Done-when "each check passes" vs §1.5's no-Google fallback. Fix: fallback taken and named.
- **V5 issue** (§1.5 Google row): S8 C2's plant "waits" with no route, so S8's review could not end. Fix: the keep rule
  goes in a commit changing it alone after CI's `r8Run` failed on the head before; that run's id is the verdict.
- **V6 issue** (§2.4 detekt): fix and probe above.
- **V7 nit** (§2.4 Plant): `<N>` before the PR is §2.3's derived number, file renamed if needed (rounds.md's rule).
- **V8 nit** (S2 exit): now "each value the gate prints in CI's run is within 1 B of its baseline".
- **V9 nit** (§5 step 1): "a run on a machine that can" → CI's run of the final head (§1.5's fallback).
- **V10 nit** (design §10.7): task list (see V2).

Misses of round-1 cells: V4/V5 (`r8Run` before ready), V6 (detekt), V7 (plant log), V8 (exit criteria).
Collision: another reviewer added `interleavingTest, held under 60 s` to the CI paragraph mid-edit; reconciled into
one paragraph keeping both.

## Not fixed / unreached

- Unreached: R8 on an unmatched `-keep`, `r8Run` at all (Google 403).
- Unreached: `verifyAllocations`/`allocationHistogram` plants (module absent at base; scheduled).
- Unreached: Lincheck over Kotlin-compiled engine classes with `kotlin-reflect` 2.2.0 (Lincheck's) beside stdlib
  2.4.0 once S2 drops core's reflect; a failure there is loud, and the `[WARN]` check plus plants cover a silent one.
- Unreached: Kover's factor on the engine's own races (model only; S4's CI run measures it).
- Left: prose lines over 120 chars not mine (plan 3, 103, 141, 237, 239, 438, 743, 1077, 1111, 1114; design 4221).

## Skills

`toolchain.md`/`claims.md#probe-the-real-external-tool` led straight to V2. Gaps (not filed; this round writes nothing
to GitHub): `mutation.md#kill-rate-for-a-scheduled-detector` says nothing about model checkers (is one run a
verdict?); nothing warns that Kover's agent changes what a concurrency test sees (instrumentation conflicts, 3–4×
race timing). `performance.md`'s "no benchmark harness" goes stale once S1 lands.
