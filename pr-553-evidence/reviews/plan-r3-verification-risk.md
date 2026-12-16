# plan-r3 — verification-risk

Fresh reader. Read: `git diff 344b327 5290649 -- docs/superpowers/` whole, the plan's moved text (§1.5, §2.3, §2.4,
§3.4, S4–S8 tables, §5, §7), plan round 2's report. Probes in `probes/testing-r6/` (copies of an `a204323` clone; JDK
8u514/11.0.33/21.0.13; Gradle 9.5.0 offline). Google's Maven still refused
(`curl … dl.google.com/…/r8/maven-metadata.xml` → `CONNECT tunnel failed, response 403`), so `r8Run` cannot run here.

## Matrix (what moved)

Columns: (a) claim, (b) reach, probed where possible, (c) a planted defect fails it, (d) recorded where a reviewer reads it.

| Step | (a) | (b) | (c) | (d) |
|---|---|---|---|---|
| `interleavingTest` wiring (§2.4, S4 c9) | own JDK 8 task, Kover off, in `check`, not `:koverVerify` | probe: `:sdk-core:check --dry-run` lists `:sdk-core:interleavingTest`, `:koverVerify --dry-run` does not | planted exit without lock: `plantedExitWithoutLock() FAILED` (7.7 s), clean `protocolHolds` 25.4 s for 5,000 invocations | §2.4 |
| `[WARN]` reach check | 0 per XML | probe: 0 `[WARN]` with Kover off | round 5: present with Kover on | §2.4 |
| Lincheck beside S2's dependency change (plan r2 unreached) | — | probe: `kotlin-reflect` removed from `sdk-core`, `Annotations.kt` deleted as SD-100 does; test runtime holds stdlib 2.4.0 and Lincheck's `kotlin-reflect` 2.2.0; Lincheck over a Kotlin-2.4.0 **main** class ran clean | planted race found | reached, no defect |
| §10.9 plant verdict count | "race row runs ≥ 10" | two runs of one plant gave identical failure text (SHA-1 `01809d65ed14`) | — | suggestion: one run is a verdict |
| Where each new test runs: `RedirectTest` dot segments | R1 | over a fake: plant `URL(base, ref)` changes the handed URL (jsh probe) | yes | R1 (its first plant) |
| Paginator resolver caller | P1 | was absent | **P2** → added | P1 |
| SD-33 region-end sites | c8 (interceptor), J3 (backoff) | was the transport stage only | **P3** → added | c8, J3 |
| `RetryTest` bound-call row | needs J2's side Retry | T1 could not write it | found; already moved to J2 by another angle (J2 now carries the row, the plant and RETRY-46; T1 "new RETRY-47…49") | J2 |
| REDIR-14 contract row | J3 | design §10.3 lacked it | design fixed (D2) | J3 |
| Plant log | path, `<N>` before the PR, copy to Test plan | `--git-common-dir` is shared by every worktree, so throwaway plants append to one log | — | §2.4 |
| S8 red head (`r8Run` verdict from CI) | CI's failed run = verdict | `.github/workflows/ci.yml` at `a204323` runs `./gradlew build` without `--continue` | **P1** | §1.5 |
| Exit criteria (S2, S4, S6) | measurable | S2 "within 1 B of its baseline" in CI's run; S4 `oneHook` 184 B vs 208 B limit (48 + 160) | — | ok |
| Test plan size gate | 65,536 chars | closing block measured 5,864 by the plan's command (another angle updated the figure this round; agrees) | — | §2.3 |
| CI estimate | Lincheck under 60 s | consistent with the probe (25.4 s / 5,000 invocations, two threads) | — | §7 |

## Findings

- **P1 issue** (§1.5 Google row; text `c9aecf2`). The S8 keep rule's verdict was "CI's `r8Run` has failed on the joined
  head … that failed run's id is the plant's verdict". CI runs `./gradlew build` without `--continue`, so a run that fails
  on another task first never runs `r8Run`; reading that run as the verdict reads the kill in the exit status
  (`mutation.md#read-the-kill-in-the-output`), and a keep rule would be added that no shrunk run asked for. Fix
  (narrowed): the run is the verdict only where its log shows `:sdk-shrink-test:r8Run` failing on a plugin-SPI class;
  otherwise it is no verdict and is pushed again once fixed.
- **P2 issue** (R1, P1; the design's D1). The paginator's call into SD-59's resolver had no plant; P1 now carries the
  §10.6 row's second plant, R1 its first.
- **P3 issue** (S4 c8, S6 J3; the design's D3). SD-33's check at a blocking interceptor's and a sync backoff's region end:
  c8 now writes the interceptor row and its plant, J3 the backoff row and its plant.
- Found independently, already fixed by another angle: T1's bound-call Retry plant and RETRY-46 (now J2).

Net plan lines: 0 (cells edited in place).

## Unreached (plan round 2's cells)

- `r8Run` at all: environment limit (Google's Maven 403), named.
- `verifyAllocations`/`allocationHistogram` plants: settled by reason (no `sdk-benchmarks` at `a204323`; S1 schedules
  them).
- Lincheck over Kotlin-compiled main classes with `kotlin-reflect` 2.2.0 beside stdlib 2.4.0: reached, clean (above).
- Kover's factor on the engine's own races: settled by reason (no engine; §3.2's gate cell records S4's CI seconds).

## Skills

`mutation.md#read-the-kill-in-the-output` gave P1 directly. Gap (not filed: no GitHub writes): `kill-rate-for-a-scheduled-detector`
does not say a model checker that fixes its own schedule needs one run (measured above).
