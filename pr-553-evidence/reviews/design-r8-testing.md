# design-r8 — testing angle

Documents: the design, both ledgers and (for the plan angle, `plan-r5-verification-risk.md`) the plan, base `a204323`;
round start `4ade8be`, round 7 started at `d32af9c` (`git diff d32af9c 4ade8be -- docs/superpowers/` read whole: design
642 diff lines, ledgers and plan in full). Fresh reader. Skills loaded: `java-sdk-reviewing-prs/references/testing.md`;
`java-sdk-verifying-changes` SKILL.md and all six references. Other angles committed during this round (`cd1633c` …
`00581ff`), among them a rewrite of SD-59's host refusal (`8d0cc1a`: `canSend`, TRANSPORT-38); I re-read SD-59 and its
rows after it and again at the end (cells (1b)–(1d) below are against that text), and every edit below was re-read
after those commits (each inserted phrase greps once at the end).

Probe copies (none a worktree of the repository): `probes/testing-r8/lin` (the round-7 Lincheck prototype, copied, with
two scenarios and three plants added), `probes/testing-r8/repo` (a plain copy of an `a204323` clone; reproductions),
`probes/testing-r8/okint` (OkHttp 5.0.0 + mockwebserver3 by connect phase and protocol), `probes/testing-r8/url`
(ports), `probes/testing-r8/vtlock`, `probes/testing-r8/kstd` (Kotlin 2.4.0 stdlib bytecode). JDK 8u514, 11.0.33,
21.0.13; Gradle 9.5.0 offline. Outputs: `probes/testing-r8/repro8.log`, `probes/testing-r8/lin/d2-measure.log`.

## (1) Rules changed in round 7: the test that must fail, a one-sided plant, the detector that measured it

| Rule | Test that must fail | Plant one-sided? | Measured in | Detector in the build | Verdict |
|---|---|---|---|---|---|
| (1a) SD-59 empty authority (`//`, `///h/p`, `////h/p`; now `URL.host` empty) | Redirect rows, paginator `<//>`, `<///h/p>` | fourth plant: yes | round 7 `Res7`; another angle's `c8-*-plant-dropNoHost` | `RedirectTest` (R1), paginator (P1) | ok; the `////` resolution branch has its row but no listed plant (S1) |
| (1b) SD-59 host refusal by `canSend` (TRANSPORT-38, rewritten this round) | Redirect `my_host` through a refusing and a taking fake; paginator via `Sender.of`; §10.3 `canSend` row | sixth–eighth plants and the `canSend` row's three: yes | probe at `a204323`: `execute` on the row's six URLs splits exactly as the row says (OkHttp `NetworkException` ×3, IAE ×3; JDK IAE ×4, `NetworkException` ×2) | R1, P1, contract | ok; S2, S3 |
| (1c) SD-59 port outside 1–65535 | only `http://<host>:65536/` | no row reaches the lower edge: a check `port > 65535` passes every row | `Ports` (JDK 8, 21): `URL` and `URI` read `h.example:0` with port 0; `a204323`'s Redirect: OkHttp `IllegalArgumentException: Invalid URL port: "0"`, JDK `NetworkException: Connection refused` | R1 | **T1** |
| (1d) SD-59 URL-refusal and port clauses in the paginator | none in the paginator (third and fifth plants Redirect-only) | a paginator refusal written without either clause passes | by reason: P1 is a separate part (S8) that shares only the resolver with R1 | P1 | **T2** |
| (1e) REDIR-28: an unfollowed `Location` logged through `redactUrlValue` | `/a b`, `///h/p` rows | "log raw": yes (`/a b` is a value `java.net.URI` rejects, `///h/p` one it takes) | `redactUrlValue` at `a204323` (read): unparseable → path + `?***`; both rows' values strip | R1 | ok |
| (1f) SD-30 OkHttp's raw `InterruptedException` | contract interrupted-before-`execute` row (no pooled connection) | "catch only `IOException`": yes; the row asserts type and flag | `OkInt` (JDK 8, 21): HTTP/1.1 and h2 fresh connection interrupted before → raw `InterruptedException`, flag clear; interrupted 300 ms into a held TCP connect → the same at 300 ms; `fastFallback(false)` → no raw one; pooled HTTP/1.1 interrupted before → Okio's `InterruptedIOException`, flag set; pooled h2 header wait → `InterruptedIOException` at 301 ms, flag set; HTTP/1.1 header wait ignores it (response at 1.5 s, flag set). `a204323`'s `OkHttpTransport.execute`: raw, flag clear, `requestCount == 0` | contract (S5 c2) | ok: the catch is around `execute`, so one row holds every phase; h2's own error carries its flag |
| (1g) SD-26 the driver's wait yields | none | — | `VtSpin mailbox` (round 7's, rerun): one carrier, no yield → hung in 3 of 3 JVMs at run 0; with yield 60 of 60 runs | none | **T3** |
| (1h) SD-27 the table lock's `tryLock()` loop yields | Lincheck `lock()` plants (entry 17, exit 77) | yes | `VtLock` (one carrier, JDK 21.0.13): a holder interrupting a virtual thread blocked in `SocketChannel.read` never unmounted under the lock; a hot spinner finished 150 of 150 runs | `interleavingTest` | settled by reason: the holder's work under the lock (list copies, `Thread.interrupt()`) did not unmount it on JDK 21, so the yield there saves CPU (§B.20) and no wrong result needs a row |
| (1i) The waits' bounds ("as long as that cancel's work after its lock, which must not block"; "about as long as a cancel takes to interrupt them") | none | — | §B.20's timings | none | settled by reason: overrunning either costs CPU, not a result; the limit is stated where the rule lives |
| (1j) Bound-call interrupt rule, SD-33's region end | Lincheck scenario 12 | `OWN_FLAGS_ONLY`: yes | rerun: fails with counts 99–101 (`ran=100`), not at 50–98 | `interleavingTest` | ok |
| (1k) The same rule at SD-26's driver | none | — | prototype + `DRIVER_OWN_FLAGS`: scenario 12 passes 200; a driver-only scenario first fails at 291 | none | **T4** |
| (1l) "at any depth" (SD-26, SD-33) | none beyond depth 1 | — | `DIRECT_PARENT_ONLY`: scenario 12 passes 200; a two-level scenario fails at 171 | none | **T5** |
| (1m) The twelve Lincheck scenarios | each plant's row | yes | round 7's `rate7` log (14 plants, 3/3 JVMs) and the rerun in (1j); Lincheck's `ran` counts the failing invocation's replay, so "fails at N" is the N − 1st, and the half-count check still fails | `interleavingTest` | ok |
| (1n) "No lambda-taking atomic update" | the plan's `git grep` | grep plant (round 7) | prints nothing at `a204323` and the head; Kotlin 2.4.0's `kotlin.concurrent.atomics` `update`, `fetchAndUpdate`, `updateAndFetch` are inlined `get` + `compareAndSet` loops (`javap` of `AtomicsKt__Atomics_commonKt`), so Lincheck explores them and the four JDK names suffice | none: no plan step ran it | plan **P-V1** |

## (3) Reproductions at `a204323` (seven run; all reproduce)

Each test encodes the fixed behaviour, so FAILED = reproduces; each `… > … FAILED` read in the output
(`probes/testing-r8/repro8.log`).

| Issue | Command (JDK) | Printed | Recorded |
|---|---|---|---|
| #317 | `:sdk-core:test --tests '…repro8.R8ReproTest'` (8u514) | `RetryRecovery.invoke` threw `RejectedExecutionException`, `suppressed=[]` | ledger Proof cell, §B.19 |
| #294 | same | future failed with `java.lang.InterruptedException`, caller flag `false` | ledger, §B.19 |
| #292 | same | `requirements` an `ArrayList`, cleared → `AuthDescriptor(requirements=[])`; `oauthScopes` took `add`, `oauthParams` `put` | ledger, §B.19 |
| #488 | same (2,000 rounds of 16 threads, one `ArrayList`) | 4 rounds lost an add, 2 left a `null` slot | ledger, §B.19 |
| #325 | `:sdk-async-virtualthreads:test --tests '*R8VtReproTest'` (21.0.13; `LC_ALL=C.UTF-8`, the module's test class names hold a `—`) | `close()` not returned 2 s after its thread's interrupt; `cancel(true)` interrupted the virtual thread | ledger, §B.19 |
| SD-30's filed issue | `:sdk-transport-okhttp:test --tests '*R8OkReproTest'` (8u514) | raw `InterruptedException`, flag `false`, `requestCount=0` (JDK transport control: `InterruptedIOException`, flag `true`) | already in SD-30 (probed); confirmed |
| SD-59's port 0 | the same two classes | OkHttp `IllegalArgumentException: Invalid URL port: "0"`; JDK `NetworkException: Connection refused` | already in SD-59/§8.3 (another angle); confirmed through `DefaultRedirectStep` |

No defect row of the issue ledger now lacks its `a204323` result (`grep '^| #' ledger | grep -E '\| (fixed|moot) \|' |
grep -v probed` lists only moot refactors); #515's corpus row is a test-gap issue, not a defect.

## Findings

- **T1 issue** (SD-59; §6.8 Redirect row; §10.6 unresolvable row; text `7d8b20d`). The port clause names a
  range, 1–65535, whose lower edge no row reaches: a refusal written as `port > 65535` passes every listed test, and a
  `Location: http://h:0/` then ends an OkHttp call with `IllegalArgumentException` (REDIR-18: MUST NOT throw) and a JDK
  one with a retried `NetworkException` (probed at `a204323` through `DefaultRedirectStep`). Fix (added): an
  `http://<host>:0/` row beside the 65536 one, and the ninth plant "refuse only a port above 65535" (its port-0 row:
  followed). One-sided: 65536 stays refused under it; the default fake's `canSend` takes port 0.
- **T2 nit** (§6.10; §10.6; text `9947a22`, `7d8b20d`). The paginator's rows reach the `java.net.URI`, empty-host and
  `canSend` clauses but not the `URL` refusal or the port clause, which only Redirect's rows plant; P1 is built in a
  part of its own that shares only the resolver with R1, so a paginator refusal without them passes
  (`plant-a-bypass-in-each-caller`). Fix (added): `<http://h:x/p2>` and `<http://<host>:65536/p2>` rows, and the third
  and fifth plants' cells name them, as the fourth's does.
- **T3 issue** (SD-26; §6.2 Tests; §10.6; text `4ade8be`). SD-26 requires the driver's wait to yield because a loop
  that did not held a virtual thread's carrier from the cancel it awaited (§B.20), and nothing tests it: a loop without
  `Thread.yield()` passes every row, and a `sendAsync` on virtual threads whose cancel unmounts (an `onAbort` hook on a
  contended lock, as OkHttp's cancel can be) never ends. Fix (added): a one-carrier row in `sdk-core`'s `testOnJdk21`
  (the task runs with `jdk.virtualThreadScheduler.parallelism` and `maxPoolSize` at 1) and a §10.6 plant row. With one
  carrier the order is forced (the canceller runs until its hook parks it), so the row is deterministic: rerun of the
  prototype hung 3 of 3 JVMs without the yield and passed 60 runs with it.
- **T4 issue** (SD-26, SD-33; §10.9; text `4ade8be`). The bound-call rule is checked at two sites, the region end
  (SD-33) and the driver (SD-26), and scenario 12 reaches the region end alone: a driver reading its own flags alone
  passes it at 200 invocations (measured), so a side call or nested pipeline parked on a non-blocking stage when its
  parent's deadline aborts ends with `InterruptedIOException` (CALL-6). `split-guard-per-site`.
- **T5 issue** (SD-26, SD-33; §10.9; text `4ade8be`). "At any depth" is held at depth 1 only: a check reading only the
  parent's flags passes scenario 12 at 200 (measured), and a call two levels down (an inline token fetch in a nested
  pipeline, a side call from its hook) whose grandparent's deadline aborts ends cancelled.
  Fix for T4 and T5 (one change, measured): scenario 12 becomes a call two levels down whose region ends and then whose
  driver wakes inside the outermost call's region; each plant fails at a fixed invocation at counts 175 and 350 (region
  end own-only 171, driver own-only 142, parent-only 142, cascade 2), the clean one passes 1,000, so it runs 350 (twice
  171) at about 2 s more (6.7–7.2 s against 4.8–4.9 s in the same twelve). Text: §10.9's scenario and budget, the
  deadline row's two new plants, §B.20's measurement, §11's CI row; the plan's §2.4, S4 commits 9 and 14.
- **T6 nit** (issue ledger #292, #294, #317, #325, #488). Five defect rows gave no `a204323` result, which the ledger's
  own Proof rule requires of a defect. Fix: run (above), recorded in each cell, and §B.19's seventh clone.

Net lines (mine): design about +21 (§6.2 +5, §10.6 +1, §10.9 +2, §6.10 +1, §B.19 +3, §B.20 +8, §11 and table cells 0);
issue ledger 0 (5 cells); spec ledger 0.

## Unreached

None but `r8Run`: Google's Maven host is still refused (`dl.google.com:443 — connect_rejected, HTTP 403`, printed by
the proxy during this round's runs). Round 7's cells were all reached.

## Suggestions

- S1: a §10.6 plant for SD-59's `////` branch ("resolve a `////` reference as `URL(base, ref)` does": the `////h/p`
  row followed to the base's host); the row exists and bites by construction.
- S2: the §10.3 `canSend` row asserts both directions, but its listed plants only the lax one; "OkHttp's answered by
  whether `java.net.URI` reads a host" would show the row's `true` side bites.
- S3: a §10.6 plant for `asTransport()`'s `canSend` delegation (`HttpTransportSpiTest`'s row holds it).
- S4: the paginator's port clause's lower edge is held only through Redirect's rows (T1); a paginator port-0 row would
  hold a separately written refusal's off-by-one too.
- S5 (repeated from round 7): say that a `CallStateInterleavingTest` plant's verdict is one run.

## Skills

Helped: `plants-stop-at-a-held-grid` (T1: a limit's members each need a plant), `plant-a-bypass-in-each-caller` (T2),
`split-guard-per-site` (T4), `plant-each-class-a-claim-covers` ("at any depth", T5), `read-the-kill-in-the-output`.
Wrong or missing (not filed: no GitHub writes this round): `kill-rate-for-a-scheduled-detector` still has no rule for a
seeded model checker; and nothing says that Lincheck's own count of invocations includes the failing one's replay, so a
"fails at N" read from a counter is invocation N − 1 (measured: the own-flags plant fails at 99, its counter prints 100).
