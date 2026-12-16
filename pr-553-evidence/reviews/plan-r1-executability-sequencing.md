# plan-r1 — executability-sequencing

Document: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` (read at `eaee5f7`, then re-read
in full at `f0a57d1` and region by region before each edit; other reviewers committed `52e27e3`, `407ef30` meanwhile).
Throwaway clone of `a204323`: `probes/executability-sequencing-r1/repo` (task listing, dry runs, simulated S2/S3 moves,
skills lint, greps). Skills loaded: `java-sdk-planning-work` (`large-changes.md`), `java-sdk-verifying-changes`
(`toolchain.md`).

## Matrix

Columns: A created before use · B nothing deleted while used · C `apiDump` in the changing commit · D Kover floor at
intermediate commits · E detekt/ktlint/`allWarningsAsErrors` · F commands exist and do what they say · G parallel-part
collisions · H entry/exit measurable.

| Row | A | B | C | D | E | F | G | H |
|---|---|---|---|---|---|---|---|---|
| P1–P9, §1.5–§1.7 | ok: P-order before S1 | n/a: no code | n/a | n/a | n/a | P9 `gh api` ok; §1.7 REST loop ran (50 terms, 0 failures, 29 s); §1.5 `javaToolchains` misleads before provisioning → nit 15 fixed; §1.6 grep omitted the plan → nit 13 fixed | n/a | ok |
| §2.1 branches | provisions branch missing → issue 2 fixed | n/a | n/a | n/a | n/a | `git worktree add -b` ok | see §3.3 | ok |
| §2.2 commit rules | skills spans per commit (added concurrently by another reviewer; counts confirmed: S2 3 spans, S3 6, by `git mv` + `skills_lint.py` on the clone) | ok | ok | n/a | ok | merge command ok | n/a | ok |
| §2.4 commit gate | `verifyAllocations` used only after S1 c2 (stated) | n/a | `apiCheck` via `:M:check` | `:koverVerify` compiles/tests every aggregated module (dry run) | `check` of touched modules | `$d/msg` unwritable beforehand, merge committed with `-F` → nit 10 fixed; `bash -n` clean; `MERGE_HEAD` probe ok; module form now runs `sdk-example`/`sdk-shrink-test` (concurrent fix, confirmed by `:koverVerify --dry-run`, which lists neither) | n/a | ok |
| §3.1 order | ok | n/a | n/a | n/a | n/a | diagram omitted S1–S3, S7 reviews → nit 14 fixed | ok | ok |
| §3.3 parts and joins | provision merged from PR branch drags S5 into S6 parts → issue 2 fixed | n/a | join `apiDump` + `--exit-code` ok | n/a | n/a | join scripts: syntax and `subjects.py` flags checked; conflict rule duplicated adjacent rows → issue 3 fixed | XCUT-16/17 (Auth/Redirect) adjacent at lines 967–968 and 1843–1844 (script over all S5/S6/S8 rows: the only cross-part adjacency) → issue 3 | ok |
| §3.4 rows | ok | delete rows with their code | n/a | n/a | n/a | table vs ledger by expanded ID: HTTP-9, RETRY-6 missing → issue 8 fixed; after fix 0 missing, 0 extra, each slice's commits = its row (script) | per-row owners | ok |
| S1 | include + `ignoredProjects` one commit | n/a | none, `apiCheck` passes | benchmarks outside aggregate | `jmh` source set not under detekt (stated by plan) | `-PjmhLatency`, `verifyAllocations`, `allocationHistogram` created in c1/c2 before use | n/a | ok |
| S2 | `internal` before dissolve | skills spans (c3, c4) break the lint → covered by §2.2 rule | each commit dumps | deletions covered code only | opt-in modules match `git grep` of helper users (netty, JDK transport) | `keep` for c5 ok | n/a | ok |
| S3 | ok | 2 Java tests and 26 FQN lines omitted → issue 1 fixed | `sdk-core` + 3 adapters (simulated `apiDump`: only package paths) | neutral | simulated move: compile, `ktlintCheck`, `detekt` pass | old check printed 52 lines on a correct move, read no Java/dump → issue 1 fixed; new check: 0 on the move, catches a planted constant | n/a | ok after fix |
| S4 | c8–c15 order: `Call`/`HttpTransport` (c6) before engine (c8), events (c11) before plugins (c12); `testOnJdk21` filter growth (concurrent fix) | legacy untouched | per commit | new code with tests | n/a: code unwritten | ok | SD-36 built-in set starts empty here → issue 4 | ok |
| S5 | kit module in c2 before its use | old SPI kept till S9 | per commit | kit classes possibly 0 % if Kover does not attribute cross-module runs: floor still ≥ 86 % by the plan's own estimates (not probed) | JDK transport outside detekt (plan states) | ok | vs S6 parts: no shared file but `sdk-core.api` and spec rows (script: no adjacency) | ok |
| S6 parts | provisions from S4 | L2 internal `LoggableRequestBody` breaks `sdk-io-okio3` tests (8) → issue 5 fixed | join regenerates | ok | ok | ok | spec XCUT-16/17 → issue 3; built-in class set → issue 4 | ok |
| S6 join | J4 after S5 | J1 defaults change pre-J1 test outcomes → issue 7 fixed | J1 dumps | ok | ok | ok | n/a | ok |
| S7 | Monitor after events | c3 leaves `InstrumentationContextTracerTest` uncompilable (assigned to S9) → issue 6 fixed (plan + design §10.1) | per commit | ok | ok | ok | n/a | ok |
| S8a, S8 parts, join | kit before parts | D4 leaves module named in 3 build-script comments → issue 9 fixed; adapters' `MdcSnapshot` use vs S9 c11 → nit 16 fixed | P1 owns `sdk-core.api` | ok | ok | ok | `sdk-shrink-test/build.gradle.kts` (C2 deps, D4 comment) named; SSE vs adapters read only (not probed) | ok |
| S9 | dependents first: legacy → recovery (KDoc-only back references) → context → SPI | surviving comments unassigned → nit 11 fixed; okio3 `LoggableResponseBody` tests (11) → issue 5 fixed | gate's `apiCheck` | deletions raise the aggregate | ok | `HttpClient \{` grep matched `OkHttpClient {` → nit 12 fixed | n/a | ok |
| S10 | P2 | n/a | n/a | n/a | n/a | Appendix C count sectioned (concurrent fix) | n/a | ok |
| §4 stop rules | ok | n/a | n/a | n/a | n/a | ok | n/a | ok |
| §5 finishing | ok | n/a | ok | ok | ok | retired-id grep (concurrent fix) | n/a | ok |

## Findings (all fixed in the plan unless noted)

1. **issue — S3.** The rename-only check (`git diff -M HEAD~1 -- '*.kt' | grep … | grep -vE '^[-+](package|import) '`)
   printed 52 diff lines on a correct mechanical move (KDoc links and in-code FQNs: 26 lines,
   `git grep -nE 'org\.dexpace\.sdk\.core\.http\.pipeline' a204323 -- '*.kt' '*.java' | grep -vE ':[0-9]+:(package|import) '`),
   and read neither the two Java tests under `sdk-core/src/test/java/.../http/pipeline` nor the dumps; the touch list
   said "imports … nothing else". Probe: simulated move on the clone (84 files), compile + `ktlintCheck` + `detekt` +
   `apiDump` green; new normalized multiset check prints nothing, and prints a planted `DEFAULT_MAX_RETRIES` change.
   Fix: touch list names the Java tests and qualified names; the new check (code + dumps) replaces the old; §7 row
   renamed.
2. **issue — §3.3.** A missing S4 member was to be added on the pull request branch and merged into parts; in S6 that
   branch carries S5's commits, so the part would take S5 into its review and its `B...part` diff. Fix: a
   `part/s6-provisions`/`part/s8-provisions` branch from the parts' base, merged by every part, its head the join's `B`
   (§2.1, §3.3, §8).
3. **issue — §3.3 / S6 owner table.** Join conflict rule "keep both sides' rows in ID order": Auth (XCUT-16) and
   Redirect (XCUT-17) amend consecutive lines in §19 and Appendix C (`a204323` lines 967–968, 1843–1844); each side's
   hunk holds its own new line and the other's old one, so keeping both doubles each ID (body bullets are not caught by
   the `uniq -d` check). Script over every S5/S6/S8 row: this is the only cross-part adjacency. Another reviewer had
   named the adjacency concurrently; I replaced the rule: take each ID's line from its owner, keep one-sided lines.
4. **issue — S6 owner table.** SD-36's reserved-id check accepts only "the SDK's built-in plugin classes"; S4 c12 creates
   that set before any built-in exists and each S6 part must add its class (else `build()` fails on its `dexpace.` id):
   a shared fact five parallel parts edit, unnamed, so the join's overlap check would stop on it. Fix: owner-table row.
5. **issue — L2 and S9 c1.** L2 makes `LoggableRequestBody` internal, but `sdk-io-okio3`'s `OkioIoProviderTest`
   constructs it (`git grep -c 'LoggableRequestBody(' a204323 -- sdk-io-okio3/src/test` → 8); S9 c1 deletes
   `LoggableResponseBody`, constructed there 11 times. Neither row named the module or the dispositions. Fix: both rows.
6. **issue — S7 c3.** Deleting `InstrumentationContext.httpTracerFactory` leaves `InstrumentationContextTracerTest`
   (every test on that member; with `HttpTracerTest`, the two files `git grep -lE 'httpTracerFactory|HttpTracer' a204323
   -- sdk-core/src/test` lists) uncompilable, while design §10.1 assigned it to SD-102, which this plan moved to S9.
   Fix: S7 c3 deletes both with dispositions; design §10.1's SD-102 row edited to send it to the tracer tests (SD-58).
7. **issue — J1.** Installing Redirect and Retry in every `HttpPipeline.builder(t)` changes the outcome of S4–S6 tests
   built over the builder with a 3xx or retryable script; the row named only `DescribeTest` and `oneHook`, leaving the
   builder to "fix" tests, possibly by changing asserted outcomes. Fix: decided here — such tests remove the defaults,
   input and assertion unchanged (J1 row, §8).
8. **issue — §3.4.** The row table lacked HTTP-9 and RETRY-6, amended in the ledger at `ccf8eb4` (167 amend rows now);
   the stated "165 amend … at `e2bddca`" still read true of the old ledger. Fix: both rows to S6's Retry part, counts
   and revision updated, check by expanded ID stated. Probe after fix: 0 missing, 0 extra, and every slice's commit
   cells cover exactly its row.
9. **issue — D4.** Design §7.3's second command (S10 exit, §5 step 4) prints, at `a204323`, three build-script comments
   naming `sdk-async-virtualthreads` (both transports', the shrink test's) besides the `include` and `kover` line; no
   commit edited them. Fix: D4 rewrites them; S8's shared facts name `sdk-shrink-test/build.gradle.kts`.
10. **nit — §2.4.** `d=$(mktemp -d)  # the commit message is written to "$d/msg" beforehand` cannot hold a message
    written before it exists; the script committed merges with `-F` while the text said `--no-edit`. Fix: `msg=` line;
    `MERGE_HEAD` branch (probed: unset before, set during `merge --no-commit`).
11. **nit — S9.** The exit's sweep hits surviving files no S9 row touches (`HttpHeaderName.kt`, `Method.kt`,
    `Retryable.kt`, `Tracer.kt`, `NoopTracer.kt`, `Futures.kt`, `SdkInfo.kt`, the transports' `.pro` comments). Fix:
    each S9 commit rewrites the comments naming what it deletes.
12. **nit — S9 c5.** `git grep -nE 'HttpClient \{'` matches `OkHttpClient {` (probed); `-w` added.
13. **nit — §1.6.** The drift grep read only `specs/`; the plan's rows rest on files too. Glob widened.
14. **nit — §3.1.** Diagram showed reviews for some slices only. Fixed.
15. **nit — §1.5.** `javaToolchains` lists a provisioned JDK only after a build asked for it. Note added.
16. **nit — S8 D1–D3.** Reactor's and Netty's main code call `MdcSnapshot`, which S9 c11 makes internal; the rows now
    say MDC goes through SD-48's propagator.
17. **nit — §2.3.** One body line at 151 characters (another reviewer's text), rewrapped.

Found already fixed by concurrent reviewers (confirmed, not counted): skills spans moved with their files and the lint
in the gate (§2.2, §2.4; my clone counts 3 spans broken by S2's moves, 6 more by S3's); the push checklist's Upkeep
checks on every push; the module form running `sdk-example` and `sdk-shrink-test`; `.pro`/services files to the full
build with `keep`; Appendix C's count sectioned to Appendix C; design §7.3 on the lint reading Appendix D rows as
definitions; SD-4's spec ownership per row.

## Design edits

- §10.1, the SD-102 test row: `InstrumentationContextTracerTest` moved to the tracer tests (SD-58) — finding 6.

## Not fixed

None.

## Unreached cells

- S5 D: Kover attribution of `sdk-plugin-testing` classes executed only by other modules' tests — not probed; the floor
  holds even at 0 % by the plan's own size estimates.
- S4–S8 E: detekt thresholds on code not yet written — unreachable before the build.
- S8 G: SSE part (E1) vs adapters part (D1–D2) independence — read from SD-83 and §6.12, not probed.
- §1.5 F / S2 / S8 / §5: `r8Run` — Google's Maven host unreachable here; not run.
- S3 F: the simulated move ran compile, `ktlintCheck`, `detekt` and `apiDump` on the touched modules, not the test
  suites.
- Tasks the plan creates (`verifyAllocations`, `allocationHistogram`, `testOnJdk21`, `jmh`): only their creation order
  was checked; none exists at `a204323` (`./gradlew tasks --all`).

## Needs maintainer confirmation

None added.
