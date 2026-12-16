# plan-r5 — verification-risk

Fresh reader. Read: `git diff d32af9c 4ade8be -- docs/superpowers/plans/` whole, the plan's §1.5, §2.4 (commit gate,
its reach list, Plant, Reproduction at base), S4 commits 6–9 and 14 with S4's Verify and Exit, S5 commit 2, S6 R1, S8
P1, §4, §5 and §7, and plan round 4's report; the design's §6.2, §6.10, §10.3, §10.6 and §10.9 for what the steps must
reach. Probes are the design angle's (`design-r8-testing.md`); JDK 8u514 unless named. Google's Maven still refused
(`dl.google.com:443 — connect_rejected, HTTP 403`), so `r8Run` cannot run here.

## Matrix (the plan's steps for the rules round 7 changed)

Columns: (a) the step's claim, (b) its reach, probed where possible, (c) a planted defect fails it, (d) recorded where a
reviewer reads it.

| Step | (a) | (b) | (c) | (d) |
|---|---|---|---|---|
| R1 unresolvable plants | first, third–sixth, eighth | Redirect rows over a fake | the port range's lower edge unreached (design T1) → ninth plant | R1 now "…, eighth and ninth" |
| P1 unresolvable plants | second, fourth on `<///h/p>`, seventh | paginator rows | the `URL`-refusal and port clauses unreached in the paginator (design T2) | P1 now "its third, fourth and fifth on the paginator's … rows" |
| R1 "Redirect logs an unresolvable `Location` redacted" | `/a b`, `///h/p` rows | both values strip under `redactUrlValue` at `a204323` (read) | "log raw" | R1 |
| S5 c2 "OkHttp's connect `InterruptedException` is classified" | contract row, no pooled connection | probed by phase and protocol: one catch around `execute` holds them all | "catch only `IOException`" (type and flag asserted) | S5 c2 |
| c8 PIPE-59 deadline row (round 7) | `EngineTest` row, fifth plant | over a blocking fake | yes | c8 |
| c9 yielding driver wait | — | no row reached it (design T3) | "loop without `Thread.yield()`" → now c9's plant, `testOnJdk21` with one carrier | c9 |
| c9/c14 bound-call rule | region-end plant only | driver site and depth 2 unreached (design T4, T5) | now c14's driver and parent-only plants over a two-level scenario | c14, §2.4 |
| §2.4 counts | 200, repeated at 100 | the two-level scenario's plants fail at 142–171 | 350, repeated at 175 (measured: each fails there) | §2.4 |
| §2.4 "a run counts only where … the update grep prints nothing" | a reach condition | no step that reads a run named the grep: S4's Verify read "XML and time", §5 step 1 "their XML" | `updateAndGet` in the per-call state passed every listed step | **P-V1** |
| §2.4 `[WARN]` grep | a reach condition | read after commits 9, 14 and at §5 | yes | ok |
| S8 red head (`r8Run`) | verdict only where its log shows `r8Run` failing | unchanged | — | §1.5 |

## Findings

- **P-V1 issue** (S4 Verify and §5 step 1, text `c7a32e1`; §2.4's grep, `7d8b20d`). §2.4 makes an `interleavingTest`
  run count only where the lambda-update `git grep` prints nothing (Lincheck explores no read and such an update apart,
  design §10.9), but the steps that read a run named only its XML: S4 after commits 9 and 14 "`interleavingTest`'s XML
  and time", §5 step 1 "§2.4's checks of their XML". So a per-call field written with `updateAndGet` (SD-27 says
  "by compare-and-set", which that method is underneath) passes every step while the model checker never separates it
  from the read before it, the plants (written as CAS loops) still failing. Fix (narrowed wording): S4's Verify reads
  "`interleavingTest`'s run as §2.4 counts one (its XML and the update grep)", §5 step 1 "their XML, and
  `interleavingTest`'s update grep". Checked: Kotlin 2.4.0's `kotlin.concurrent.atomics` updates are inlined
  `compareAndSet` loops (`javap`), so the grep's four JDK names are the whole blind set.
- The design's T1–T5 carried into the plan (not counted again): R1's ninth plant; P1's third and fifth; c9's one-carrier
  `testOnJdk21` and its plant; c14's two-level scenario with the driver's and the parent-only plants; §2.4's 350/175.

Net plan lines: +2 (§2.4 +1, S4 Verify +1); cells edited in place.

## Unreached

`r8Run` only: environment limit (Google's Maven 403), named.

## Suggestions

- S1 (round 4's, still open): §2.4's "A race row runs at least 10 times" should not apply to a
  `CallStateInterleavingTest` plant, whose failing invocation is fixed; ten runs of fourteen plants cost minutes.
- S2: the lambda-update grep could run in the commit gate's script, beside the gradle call, so no reading step can skip
  it; it costs milliseconds and prints nothing at `a204323`.

## Skills

`mutation.md#read-the-kill-in-the-output` and `claims.md#tooling-claims-match-the-gate` (P-V1: a stated condition no
step runs). Gap (not filed: no GitHub writes): nothing says a reach condition stated in a commands section must be named
by each step that reads the run.
