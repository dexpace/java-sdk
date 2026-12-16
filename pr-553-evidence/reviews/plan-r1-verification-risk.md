# plan-r1 — verification-risk

Probes ran in an unpacked copy of `a204323` at
`/tmp/claude-0/s/270675820248/scratchpad/probes/verification-risk-r1/base` (Gradle 9.5.0 offline, JDK 8u514 / 11.0.33 /
21.0.13, 4 cores). Google's Maven is unreachable here, so `r8Run` never ran.

## Matrix

Rows: the plan's verification steps. Columns: (a) what it claims to reach, (b) what it reaches (probe), (c) a planted
defect fails it, (d) recorded where a reviewer reads it.

| Step | (a) claim | (b) reach | (c) plant | (d) recorded |
|---|---|---|---|---|
| Commit gate, module form | SD-2: every commit green for what it touches | issue F1: `:koverVerify --dry-run` lists every `Test` task of the nine aggregated modules, no `sdk-example`/`sdk-shrink-test` task → fixed | gate script run on the copy: refuses a stale keep rule (exit 1), accepts the clean change | §2.4 bullets |
| Commit gate, full form | build files → `./gradlew build` | issue F2: keep-rule files (`sdk-core.pro`) fell to the module form, contradicting S2's Verify (commit 5) → regex widened | — (dry run lists `build`) | §2.4 |
| Keep rules vs renames | S2 risk: "`r8Run`" catches a broken rule | issue F3: the shrink app calls builders directly; `r8Run` only checks the app runs → `keep` check added | `Request$RequestBuilder`→`Request$Builder` in `sdk-core.pro`: `keep` prints the name; clean prints nothing | §2.4, §7 S2 |
| `verifyAllocations` | runs under module and root `check`, in CI, and in the gate when core main or benchmarks change | reached as claimed (script + SD-7); runs in CI's `build` | S1 commit 2's `ByteArray(512)` plant and §10.6's gate rows are in the plan; not run here (no benchmarks module at base) | baseline file, Test plan |
| `allocationHistogram` exit | "must equal" / "far from 176 B" | nit F4: unmeasurable wording → within 1 B; "far from" replaced by the class read | unreached: task not built at base | S1, S4 exit |
| detekt | push checklist "touched modules' detekt" | issue F5: never meets `sdk-transport-jdkhttp`, `sdk-shrink-test`, `jmh` sources, `testFixtures` | empty `if` in a `testFixtures` file passed `:sdk-core:detekt`; same in `Io.kt` failed; jdkhttp with the disable removed on JDK 21: 71 weighted issues | §2.4, §2.3, S5 Verify |
| Kover aggregate, new modules | "a root `kover(project(…))` line" | issue F6: a line for a module without the plugin is ignored silently | `kover(project(":sdk-example"))` at base: `:koverVerify --dry-run` succeeds, no `sdk-example` task | S5 c2, S7 c5, §2.4 |
| `testOnJdk21` wiring | wired into `check` (§10.3, SD-78) | reached: a `Test` task registered in sdk-core is listed by `:sdk-core:check --dry-run` via Kover's `koverVerify`, and by root `:koverVerify` | — | §2.4 |
| `testOnJdk21` rows ran | virtual-thread and JDK ≥ 16 rows run on 21 | issue F7: an `assumeTrue` failing on 21 skips silently; check by JUnit XML added | XML format checked on a real result file | §2.4, S4/S5 Verify |
| Contract on JDK 21 (SD-104/§10.3) | jdkhttp `testOnJdk21` from S5 c3 | reached; S5 exit said OkHttp runs "on the JDK 11 `test` task": nit F8, it runs on its JDK 8 toolchain | — | S5 exit |
| §10.4 no-thread-held test (J4) | `test(core)` | issue F9: `sdk-core`'s tests cannot depend on the Java 11 transport | `testImplementation(project(":sdk-transport-jdkhttp"))` in sdk-core: compileTestKotlin fails "only compatible with JVM runtime version 11 or newer" (sdk-transport-okhttp resolves fine) | J4 row, §8 |
| `r8Run` before ready | §5 step 1, §1.5 | reached through CI on every pushed head; issue F10: S8 C2's keep-rule plant needs `r8Run` on a planted tree, which CI never sees | unreached: no Google Maven | §1.5 |
| §10.6 plants | run by the builder | issue F11: no timing (recipe used `HEAD` before the commit existed), no record, no rerun rule, no control | — | §2.4 plant log `<N>-plants.md` |
| §10.1 disposition-row plants | design: each *row* planted in its successor | issue F12: scheduled nowhere (§7 cites it for S9) | count: `git grep -c` over `http/pipeline`, `pipeline`, `http/context` tests at `a204323`: 35 files, 620 methods | §3.2 |
| Pinned-thread trigger | design §11: flag "prints a stack in `testOnJdk21`" | issue F13: the trace reaches neither task output nor JUnit XML | JDK 21 `Test` task with the flag, a virtual thread sleeping in `synchronized`: passed, XML empty; a `System.out` the test installed caught `reason:MONITOR` | stop rule 2, design §11, §8 |
| CI time | estimate stated | issue F14: none in the plan | Build step seconds of eight green main runs via `gh api …/jobs`: 55–192 s; jq command verified (71 s for 49537009318) | §7 paragraph, §3.2 gate cell |
| Stop triggers observable | 8-minute trigger | nit: no command reads it → §3.2 records seconds; 480 s | — | §3.2, §4 |
| Part branches' gate | "CI's run" as each review's gate cell | issue F15: CI never runs on part branches | ci.yml: `pull_request` and push to main only | §3.2 |
| Risk table | trigger + response | issue F16: no trigger column; three stale "§11 row N" cross-references (rows 5, 6, 8 named the wrong rows) | design §11 rows numbered: JDK 11 is 6, R8 7, pinning 9 | §7 |
| Coordinator (1) `-PjmhLatency` | — | three plan sites replaced by SD-6's `java -jar` jar run | — | S1 c1, S1 Verify, S4 exit |
| Coordinator (2) race rows | — | stop rule 2 and S4 risk cell follow design §6.2 (10 runs or 100,000 races); CI estimate adds ~55 s on sdk-core's path | — | §4, §7 |
| Coordinator (3) SD-33 check | — | S4 c8 now builds it; issue F17: its stage branch had no S4 test → a one-hook sync-interrupt row added, both plants moved to c8 | — | S4 c8/c9 |

## Findings (all fixed in the plan unless noted)

- F1 issue (§2.4 commit gate): module form skipped `sdk-example`/`sdk-shrink-test`; S9's "each commit compiles" was unchecked. Added their `check` to the module form.
- F2 issue (§2.4; S2 Verify): `.pro`/`services` changes took the module form, so no `r8Run`; S2 c5 claimed `build`. Regex widened; S2/S4 Verify lines corrected (S4 c15 is module form).
- F3 issue (§2.4; §7 S2): `r8Run` not built to see a keep rule naming a missing class. `keep` function added to the gate (skipped for docs-only commits).
- F4 nit (S1 histogram, S4 exit): "must equal", "far from" → within 1 B; class read regardless.
- F5 issue (§2.4, §2.3, S5): detekt reach stated with the departures.md substitute.
- F6 issue (S5 c2, S7 c5): Kover plugin must be applied; dry-run check.
- F7 issue (§2.4): `testOnJdk21` skipped-row check by JUnit XML.
- F8 nit (S5 exit): OkHttp contract runs on JDK 8.
- F9 issue (J4): test in `sdk-transport-jdkhttp`; subject `test(transport-jdkhttp): show an async call holds no thread` (59).
- F10 issue (§1.5): CI is `r8Run`'s fallback; S8 C2's plant waits for a machine with Google Maven.
- F11 issue (§2.4 Plant): timing, no-op control, plant log, rerun rule.
- F12 issue (§3.2): disposition-row plants scheduled in the porting slice's review.
- F13 issue (stop rule 2; design §11 edited; plan §8 correction): pinning watched only from K1; flag alone fails nothing.
- F14 issue (§7): CI time estimate, labelled, with commands.
- F15 issue (§3.2): part rounds' gate cell is a local `./gradlew build`.
- F16 issue (§7): trigger → response column; row citations by name.
- F17 issue (S4 c8): SD-33's stage check now held in S4.

## Not fixed / unreached

- Unreached: R8's behaviour on an unmatched `-keep` (no Google Maven); plan text claims only what `r8Run` checks.
- Unreached: measured CI time with the new tasks, and Kover's slowdown of the 100,000-race loops (estimate only; stated).
- Unreached: `verifyAllocations`/`allocationHistogram` plants (module does not exist at base; the plan schedules them).
- Not mine, left: over-120-character prose lines at plan lines 3, 100, 136, 287, 394, 570, 655, 844, 873 (other edits).
- Suggestion: design §10.1's "each *row*" plant count (620 methods in the core pipeline test dirs alone) may merit
  `plants-stop-at-a-held-grid`; left to the design's owner.
