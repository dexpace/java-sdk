# plan-r2 — executability-sequencing

Document: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`, read whole at `344b327`, then
again as other reviewers committed (`eb9c06e` … `ccbb5da`, `1c4d19f`), each edited region re-read immediately before
its edit. Throwaway clone of `a204323`: `probes/executability-sequencing-r2/repo` (Lincheck/Kover probes, OkHttp and
`mockwebserver3` as `sdk-core` test dependencies, Kover cross-module attribution, the simulated S3 move's suites,
skills lint after D4). Skills loaded: `java-sdk-planning-work` (`large-changes.md`), `java-sdk-verifying-changes`
(`toolchain.md`).

## Round-1 fixes re-checked (all hold)

1–16 of `plan-r1-executability-sequencing.md` are in the current text: S3's normalized move check; the provisions
branches; the join's per-ID conflict rule (now worded generally, since the XCUT-16/17 pair moved into J3); the
built-in plugin class set owner row; L2's and S9 c1's `sdk-io-okio3` dispositions; S7 c3's two tracer tests; J1's
default removal; §3.4's rows (re-run by expanded ID against the current ledger: 404 ids, 0 missing, 0 extra, 0 dups;
each slice's commit cells equal its row); D4's build-script comments; `msg=`; S9's comment sweep; `-w`; §1.6's glob;
§3.1's diagram; §1.5's `javaToolchains` note; D1–D3's MDC route.

## Matrix

Columns: A created before use · B nothing deleted while used · C `apiDump` in the changing commit · D Kover floor at
intermediate commits · E detekt/ktlint/`allWarningsAsErrors` · F commands exist and do what they say · G parallel parts
(branch points, owners, provisions, joins) · H design changes since `eaee5f7` reflected.

| Row | A | B | C | D | E | F | G | H |
|---|---|---|---|---|---|---|---|---|
| P1–P9, §1.1–§1.7 | ok | n/a | n/a | n/a | n/a | §1.5 Google row: CI route contradicts S8 C2 → issue 3 | n/a | advisory routing ✓; Lincheck in §1.5 ✓ |
| §2.1 branches | ok | n/a | n/a | n/a | n/a | ok | provisions branch ✓ | ✓ |
| §2.2 commit rules | `RedactedToStringTest` line required before S4 c13 creates it → nit 4 (r1 miss: §2.2 × A) | ok | ok | n/a | ok | subjects re-measured: 87, max 69, all counts right | n/a | ✓ |
| §2.3 pull request | ok | n/a | n/a | n/a | n/a | ok (not my angle's depth) | n/a | ✓ |
| §2.4 commit gate, reach notes | `interleavingTest` created c9 before first use | ok | via `check` | `interleavingTest` outside Kover (probed: root `:koverVerify --dry-run` omits it, `:sdk-core:check --dry-run` lists it) | Lincheck test compiles under `allWarningsAsErrors`; detekt and ktlint pass on it | `[WARN]` check satisfiable: 0 in a clean Kover-free run, ≥ 1 under Kover; plant command names the task | n/a | §10.9 ✓ (concurrent fix, verified) |
| §3.1–§3.2 | ok | n/a | n/a | n/a | n/a | gate-cell command, XML greps match Gradle's attribute order (probed) | n/a | ✓ |
| §3.3 joins | ok | n/a | join `apiDump` ✓ | n/a | n/a | adjacency re-run over current part rows: REDIR-28/AUTH-1 (Appendix C) and XCUT-10/XCUT-12 (Appendix B) are cross-part neighbours, both covered by the per-ID rule | owners per row ✓ | per-row spec ownership ✓ |
| §3.4–§3.5 | ok | n/a | n/a | n/a | n/a | row checks re-run (above) | ok | ✓ |
| S1 | ok | n/a | none | outside aggregate | n/a | `jmhJar` from the plugin; `-PjmhLatency` gone | n/a | ✓ |
| S2 | ok | `kotlin-reflect` deleted with `Annotations.kt` (its only user; `ClientLogger`'s `KClass` ctor uses `klass.java`) | per commit | ok | ok | ok | n/a | ✓ |
| S3 | ok | ok | ok | neutral | ok | move check ✓; suites now run on the simulated move (r1 unreached cell) | n/a | ✓ |
| S4 | c13's wire cells had no `HttpTransport` over a wire before S5 c2 → issue 1; Lincheck c9 ✓; OkHttp test dep c1 ✓ | legacy untouched | per commit | Lincheck task uninstrumented, engine covered by `test` | probed | `testOnJdk21` excludes the Lincheck class (stated) | provisions ✓ | SD-33 three plants c8 ✓; URL corpus c1/c13 ✓; §10.9 rows c9/c14 ✓ |
| S5 | kit c2 before use | old SPI till S9 | per commit | kit classes counted when other modules' tests run them (probed, r1 unreached cell) | jdkhttp outside detekt (stated) | Verify omits c4's likely build change → suggestion | vs S6 parts: `sdk-core.api`, spec rows, merged by rule | M17 tunnel-only interceptor ✓; M18 null body ✓ |
| S6 parts | provisions | L2 dispositions ✓ | join regenerates | ok | ok | ok | owners ✓; P1 reuses R1's resolver after the join ✓ | REDIR-14 moved to J3 ✓ |
| S6 join | J3's REDIR-14 row on the Java 11 transport unreachable from `sdk-core`'s tests; suite's home/deps unnamed → issues 1, 2 | J1 defaults ✓ | J1 dumps | ok | ok | J3 scope wrong once it spans modules → issue 2 | n/a | ✓ |
| S7 | Monitor after events | c3 tracer tests ✓ | per commit | ok | ok | ok | n/a | EVT-13 in c5 ✓ |
| S8a, parts, join | kit before parts | MdcSnapshot users rebuilt before S9 c11 | P1 owns `sdk-core.api` | ok | ok | C2 keep-rule order contradicts §1.5; part branches get no CI → issue 3 | SSE vs adapters: SD-83 keeps the handshake in `SseStream.close()` (read) | ✓ |
| S9 | dependents first | `MdcSnapshot` users: netty, reactor (rebuilt D2/D3), virtualthreads (deleted D4), legacy step (c1), its own test | gate | deletions raise it | ok | ok | n/a | ✓ |
| S10 | P2 | n/a | n/a | n/a | n/a | ok | n/a | ✓ |
| §4 stop rules | ok | n/a | n/a | n/a | n/a | trim list names `interleavingTest` ✓ | n/a | ✓ |
| §5 finishing | ok | n/a | ok | ok | ok | `interleavingTest` in step 1 ✓ | n/a | ✓ |
| §6–§8 | ok | n/a | n/a | n/a | n/a | §8's gate bullet cited §3 S4 for S8 C2 → fixed with issue 3 | n/a | ✓ |

## Findings (all fixed in the plan)

1. **issue — S4 commit 13 and S6 J3.** Commit 13 lists "the §10.5 cells needing no plugin", and §10.5 runs its suite
   "against `mockwebserver3` servers A and B", but no transport implements `HttpTransport` until S5 commit 2, and
   `sdk-core`'s tests have neither a transport nor `mockwebserver3` (`sdk-core/build.gradle.kts` at `a204323`). Nothing
   named the suite's module or the test dependencies J3 then needs. Probe: at `a204323`, `sdk-core` with
   `testImplementation(project(":sdk-transport-okhttp"))` and `libs.okhttp.mockwebserver.junit5` compiled and ran a test
   reaching a `MockWebServer` through `OkHttpTransport` (no cycle). Fix: c13's cells run on `FakeHttpTransport`
   recording each request (J3 reruns them on the wire); J3 puts the suite in `sdk-core`'s tests over OkHttp's
   `HttpTransport` and names the two dependencies; §8 records it.
2. **issue — S6 J3.** J3 (moved there this round) holds "REDIR-14's row on both reference transports" under
   `test(core)`; `sdk-core`'s tests cannot depend on the Java 11 transport (J4's probe), so the row had no home and
   the commit, wherever it lived, spanned modules under a module scope. Fix: the row is an `HttpTransportContract`
   row over a default pipeline (after J1), which each transport's subclass runs; the subject becomes
   `test: run the engine and security suites across the slots` (57, measured); §8 records it. New text this round,
   not a round-1 miss.
3. **issue — §1.5's Google row and S8 C2.** §1.5 said the keep rule goes in "after CI's `r8Run` failed on the head
   before it"; C2's row said "a commit of its own before C2". Part branches get no CI run (§3.2), so the CI route can
   only fail the pull request branch's head after the S8 join, and that pushed head is red by design while nothing
   said so. Fix: C2's row orders the rule before C2 where `r8Run` runs locally, else after the join; §1.5 places the
   rule on the pull request branch after the join and names that head as the one pushed red; §8's bullet says the same
   and cites §3 S8 (it cited §3 S4).
4. **nit — §2.2.** "Every public declaration a commit adds holds … a line in `RedactedToStringTest`", which S4 commit
   13 creates, while commits 4–12 add types SD-75 lists (`RequestOptions`, `AttributeKey`, `Call`, `PeekedResponse`,
   `Chain`, `Order`, `HttpPipeline`, `CapturedContext`, `EventDefinition`). Fix: the rule says commit 13 creates the
   test holding the classes S4's earlier commits added. Round-1 miss (cell §2.2 × A).

## Verified concurrent fixes (not counted)

The Lincheck task (`interleavingTest`, design §10.9, plan §2.4/S4 c9, c14/§7/§8): reproduced independently. In
`sdk-core`'s `test` task (Kover's agent attached), Lincheck 4.0 logged `[WARN] Unable to transform` for the test class
(and, with that class excluded from Kover, for the main classes under test) into the XML's `system-err` and a planted
region exit without the lock survived (twice); in a registered `Test` task with `disabledForTestTasks`, the clean
protocol held, the plant failed, `grep -c '\[WARN\]'` printed 0, the task ran on JDK 8 (asserted
`java.specification.version`), `:sdk-core:check --dry-run` listed it and `:koverVerify --dry-run` did not. One
two-thread scenario took 23–39 s per 5,000 invocations here (JDK 8, 4 cores), matching the plan's 25–40 s. With
Lincheck and OkHttp both on `sdk-core`'s test classpath, `./gradlew :sdk-core:test :sdk-core:detekt
:sdk-core:ktlintCheck` passed at `a204323`; the test compiled under `allWarningsAsErrors` (no opt-in markers on
`Lincheck.runConcurrentTest`, Java 8 bytecode).

## Round-1 unreached cells, now reached

- S5 D (Kover attribution of the kit): with `-x :sdk-io-okio3:test`, the root report still credits that module's
  classes run by other modules' tests (`OkioBuffer` 40 of 61 lines, `OkioIoProvider` 6 of 6), so the kit's classes
  count when the transports' and adapters' tests run them.
- S3 F (suites on the move): r1's simulated move applied to `a204323`, then `:sdk-core:test` (2,304 tests), the three
  adapters' tests (10, 15, 8) and `:sdk-example:check` (2) passed, none skipped.
- D4 and the skills lint: with `sdk-async-virtualthreads` deleted, `skills_lint.py` reports clean (run with Python
  3.13 and the `styleguide` submodule; 3.14 is absent here).

## Suggestions (no defect, not applied)

- S5's Verify names commits 2 and 3 as the build-file changes; §10.3's HTTPS proxy rows (commit 4) need `okhttp-tls`,
  which `mockwebserver3` 5.0.0 does not bring (its module metadata lists `okhttp` and `kotlin-stdlib` only). The gate
  picks the full build from the changed files, so nothing breaks.
- `UrlCorpusTest` (c1) first meets JDK 21 when c9 adds it to `testOnJdk21`; a row holding only on JDK 8 fails c9's
  gate in a commit that did not write it.
- The join's duplicate check reads Appendix C rows only; a body bullet doubled by a wrong resolution passes it. A
  `uniq -d` over bullets cannot be used: the body restates HTTP-16, RETRY-13 and SEAM-29 at `a204323`.

## Design edits

None by this review (design §10.9's Kover-free task was written concurrently by another reviewer and verified above).

## Unreached cells

- `r8Run` (§1.5, S2, S8, §5): Google's Maven repository unreachable here.
- S4–S8 E: detekt thresholds on code not yet written.
- Tasks the plan creates (`verifyAllocations`, `allocationHistogram`, `testOnJdk21`, `interleavingTest` over the real
  engine): their code is unwritten; `interleavingTest`'s shape and the Kover interaction were probed with a stand-in
  region class.
- The Upkeep unit tests under Python 3.14: one lint test uses `assertStartsWith` (3.14 only); 3.13 ran the rest.

## Skills used

`large-changes.md` (parts settle what they share; review each slice) framed G; `toolchain.md`'s
`gate-off-only-where-it-breaks` applied to the Kover-free task (coverage of the engine still comes from `test`, so no
gate is disabled). Missing from `toolchain.md`: a Java-agent test tool (Lincheck) in a module whose `Test` tasks carry
Kover's agent explores nothing and passes, its only signal a `[WARN]` in the XML. Worth a lesson through
`java-sdk-curating-skills`; not filed here (no writes to GitHub in this review).
