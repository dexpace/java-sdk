# plan-r4 — verification-risk

Fresh reader. Read: `git diff 5290649 d32af9c -- docs/superpowers/` whole (plan 527 diff lines), the plan's §1.5, §2.3,
§2.4, S4 commits 6–9 and 14, S5 commit 2, S6 R1/T1/J2/J3, S8 P1, §4, §7 and §8, and plan round 3's report. Probes in
`probes/testing-r7/` and the round-6 Lincheck prototype (`probes/concurrency-robustness-r6/lin`); JDK 8u514 unless
named. Google's Maven still refused (`dl.google.com:443 — connect_rejected, HTTP 403`), so `r8Run` cannot run here.

## Matrix (steps for the rules round 6 changed)

Columns: (a) the step's claim, (b) its reach, probed where possible, (c) a planted defect fails it, (d) recorded where a
reviewer reads it.

| Step | (a) | (b) | (c) | (d) |
|---|---|---|---|---|
| R1/P1 resolver plants | first and third in R1, second in P1 | `RedirectTest` over a fake; paginator over a `Sender` | `Res7`: each plant changes the handed URL | R1, P1 |
| J3 REDIR-14 contract row | the server records `/v2`, `/x` | `RecordedRequest.url` normalises (`url=…/v2 target=/v1/../v2`, probed), so only `target` reaches | yes, with `target` | J3, design §10.3 |
| R1/P1 unresolvable plants | URI clause only | missed URL refusal and the empty host | **P-V2** → third, fourth (and another angle's fifth, sixth) | R1, P1 |
| c8 SD-33 plants | three, fourth at an interceptor; J3 the backoff's | over a blocking fake | yes | c8, J3 |
| c8 PIPE-59 deadline clause | — | no row | **P-V3** → row and fifth plant | c8 |
| c9 `CallStateInterleavingTest` (`lock()` plant) | fails at 76 ≤ 100 | measured: 76 at counts 77–1,000 and after other scenarios | yes | c9 |
| §2.4 "repeated with the count set to 100" | a plant's invocation ≤ 100 | the invocation is fixed by code and plant, not by the count (measured) | — | ok |
| §2.4 reach of `interleavingTest` | `[WARN]` grep | no check that per-call state avoids lambda-taking updates | **P-V1** → grep added | §2.4 |
| c14 bound-call deadline plant | named, no test | none of §10.9's seams reaches it | **P-V4** → `SidePipelineTest` row | c14 |
| S8 red head (`r8Run`) | verdict only where its log shows `r8Run` failing | unchanged since round 3 | — | §1.5 |
| `python3.14` steps | commit gate's lint | 3.14.6 now present; the lint stops on the uninitialised `styleguide` submodule (§1.5's row initialises it) | — | §1.5 |

## Findings

- **P-V1 issue** (§2.4 `interleavingTest`; design §10.9; text `89ee3e6`). The design rests §10.9's reach on the
  per-call state using `compareAndSet` loops, because Lincheck 4.0 explores no switch point at `getAndUpdate`,
  `updateAndGet`, `getAndAccumulate` or `accumulateAndGet` (re-measured: 108 interleavings, no failure; a CAS loop
  fails at 10). The rule sits only in §10.9, while S4 commit 6 writes the fields from SD-27 and §6.2.3, which say
  "through an `AtomicIntegerFieldUpdater`" and allow those methods; nothing checks it. A builder writing one passes
  `interleavingTest` with its reads and that update never explored apart, the plants (written as CAS loops) still
  failing, so every row reads as checked. Fix (added, +3 lines): a run counts only where
  `git grep --untracked -nwE 'getAndUpdate|updateAndGet|getAndAccumulate|accumulateAndGet' -- sdk-core/src/main` prints
  nothing. Probed: nothing at `a204323`; a planted untracked `a.updateAndGet { it or 1 }` printed; my first pattern
  (ending `\(`) missed that trailing-lambda form and `git grep` without `--untracked` missed the new file.
- **P-V2 issue** (S6 R1, S8 P1; the design's T1 and T2). The unresolvable row's plants left the URL-refusal route and
  the empty-host clause unplanted; R1 now runs the first, third and fourth plants, P1 the second and the fourth on
  `<///h/p>`.
- **P-V3 issue** (S4 commit 8; the design's T3). PIPE-59's deadline clause had no row or plant; c8 now writes the row
  (a `timeout`, the fake failing at the call deadline: `DeadlineExceededException`, flag set) and runs the fifth plant.
- **P-V4 nit** (S4 commit 14; the design's T5). "The deadline row's bound-call plant" named no test; it now names
  `SidePipelineTest`'s parent-deadline row.

Net plan lines: +3 (§2.4); cells edited in place.

## Unreached

`r8Run` only: environment limit (Google's Maven 403), named.

## Suggestions

- S1: §2.4's "A race row runs at least 10 times" should not apply to a `CallStateInterleavingTest` plant: its failing
  invocation does not move with the count or the run, so one run is its verdict; ten cost minutes and add nothing.
- S2: §7's S4 risk row covers a plant surviving 200 but not one failing between 101 and 200, which the count-100 check
  then flags; the design's rule (twice the latest) answers it (raise the count).

## Skills

`mutation.md#read-the-kill-in-the-output` (an exit 124 run read as no verdict) and
`testing.md#replacement-gate`'s habit of planting each spelling (my grep missed Kotlin's trailing lambda until planted).
Gap (not filed: no GitHub writes): `kill-rate-for-a-scheduled-detector` says nothing of a seeded model checker.
