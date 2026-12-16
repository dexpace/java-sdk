# design-r5 — contract-api

Documents: the system design and both ledgers (`docs/superpowers/specs/2026-12-16-pipeline-plugins-*.md`), base
`a204323`; round 4's diff `e2bddca..344b327` read in full (design, issue ledger, spec ledger), with the text living with
each contract-relevant hunk (§8 whole, §7.3's sweep commands, SD-18, SD-31, SD-33, SD-40, SD-70, SD-78's listener,
§6.3, §6.13, §10.5's URL corpus, §10.9, the TRANSPORT-30 / OBS-11 / OBS-16 / HTTP-9 / RETRY-6 / ASYNC-2 / PIPE-57
ledger rows). The tree moved under me (`eb9c06e` committed mid-round, others editing); every edit re-read first.
Skills loaded: `java-sdk-reviewing-prs` contract / developer-experience / consistency, `java-sdk-changing-the-public-api`
(+ api-lessons), `java-sdk-checking-style` (+ departures).

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r5/`)

- `r4.diff`: round 4's diff; `blocks.py` (round 4's) over `design-e2b.md` → `design-344.md` → `design-now.md`: the only
  code block round 4 changed is §6.17's `sdk-benchmarks` build script; none changed this round.
- `repo/`: a `--shared` clone at `a204323` with the root build's flags. Added `lincheck = "4.0"` to the catalog and
  `testImplementation(libs.okhttp)`, `testImplementation(libs.lincheck)` to `sdk-core`; test
  `sdk-core/src/test/kotlin/org/dexpace/sdk/core/depprobe/DepProbeTest.kt` (`Lincheck.runConcurrentTest` over a correct
  and a racy counter; `toHttpUrlOrNull()` and `UrlRedactor.redact` on a two-`@` URL) and `MainSubjectLincheckTest.kt`
  (the subject a `sdk-core` main class, `ProbeCounter`).
  - `:sdk-core:compileTestKotlin` → exit 0 (`compile.log`); a planted `No cast needed` warning fails it
    ("warnings found and -Werror specified"), so `allWarningsAsErrors` reaches test sources and neither library adds a
    warning. Again with the head's `jvmDefault = NO_COMPATIBILITY` added → BUILD SUCCESSFUL.
  - `:sdk-core:dependencies --configuration testCompileClasspath`: `kotlin-stdlib` 2.2.0 → 2.4.0, `kotlin-reflect`
    → 2.4.0, `kotlinx-coroutines-core` 1.7.3, `atomicfu` 0.27.0, `byte-buddy` 1.14.12, `okhttp` 5.0.0; Lincheck 4.0's
    module metadata declares `org.gradle.jvm.version` 8 for every variant. Maven Central serves
    `lincheck-4.0.pom` (HTTP 200).
  - `:sdk-core:generatePomFileForLibraryPublication` and `generateMetadataFileForLibraryPublication`: no `lincheck`,
    `okhttp`, coroutines, byte-buddy or atomicfu in `pom-default.xml` or `module.json` (its `testFixtures*` variants
    included): POM dependencies `kotlin-stdlib`, `kotlin-reflect` only.
  - `:sdk-core:test --tests '…depprobe.*'` on the JDK 8 `test` task (launcher `/usr/lib/jvm/java-8-openjdk-amd64`,
    `java.version=1.8.0_514`), which carries `-javaagent:…kover-jvm-agent-0.9.8.jar`: Lincheck logged
    `[WARN] Unable to transform org/dexpace/sdk/core/depprobe/DepProbeTest` (and `…/Scenarios`), and both plant tests
    FAILED, i.e. the racy counter passed model checking (`test.log`, `test-kover-1.log`, `test-kover-2.log`: two runs,
    same result). With `kover { currentProject { instrumentation { disabledForTestTasks.add("test") } } }`: 5 of 5 pass,
    both plants caught (`test-nokover.log`, `test-nokover-2.log`). A registered `Test` task without the disable also
    gets the agent and misses the plant (`lincheckTask-kover.log`); with `disabledForTestTasks.add("lincheckTest")`,
    wired into `check` and excluded from `test`: no agent on its command line, 2 of 2 pass (`lincheckTask.log`), and
    `:sdk-core:check :koverVerify --dry-run` lists it.
  - Kotlin `okhttp3.HttpUrl.parse(spelling)` in the same test → `e: 'fun parse(url: String): HttpUrl?' is deprecated.
    moved to extension function.` (error level).
- §6.17's changed block configured in the earlier Gradle 9.5 / Kotlin 2.4.0 probe project
  (`contract-api-r4/proj/bench`, restored after): `:bench:tasks --all` lists `jmh`, `jmhJar`, `verifyAllocations`.
- `okio-x/`: `javap -c okio/Timeout.class` (Okio 3.15.0): `throwIfReached()` throws `InterruptedIOException("interrupted")`
  when the thread is interrupted, so at `a204323` an OkHttp `execute` entered with a stale flag fails at its first
  socket write; §8.3's interrupt row needs no second input.
- `tokens5.py`: every identifier in a backtick span on an added line of round 4's diff is declared at `a204323`, in a
  §6 block or the earlier probe sources, or is a test, JDK, OkHttp, Lincheck or internal name; the one API name that does
  not compile as written is `HttpUrl.parse` (N1).
- The sweep commands' names (§7.3, the fourth and fifth `git grep`): each is declared at `a204323` (but
  `AsyncPipelineBridges`, `AsyncResponseHandlers`, `ContentTypeResolver`, which are file names), each appears in §7,
  and none is declared in a §6 block.

## Matrix

C compiles/configures under the build's flags; J Java 8 caller; B dump, §8.2 or §8.3; D dependency scope and published
POM / module metadata; N names and consistency.

| Row (what moved in round 4) | C | J | B | D | N |
|---|---|---|---|---|---|
| §6.17 `sdk-benchmarks` block (the one changed block) | ok (configures; `jmhJar` exists for SD-6's command) | n/a (build script) | n/a (unpublished, `ignoredProjects`) | n/a | ok |
| Other §6 signature blocks | unchanged in round 4 and this round (`blocks.py`); round 4's compile and Java-8 probe (`contract-api-r4`) still holds | same | same | — | — |
| API names in round 4 prose | `tokens5.py`: all resolve; FIXED N1 (`HttpUrl.parse`) | — | — | — | ok |
| OkHttp as a `sdk-core` test dependency (§10.5) | ok (`-Werror`, JDK 8 run) | — | none | ok: `testImplementation`, absent from POM and module.json | ok (`libs.okhttp` exists) |
| Lincheck 4.0 (§10.9) | ok (`-Werror`, `NO_COMPATIBILITY`, JVM 8 attributes, stdlib aligned to 2.4.0) | — | none | ok: test-only, absent from POM and module.json | ok |
| Lincheck on the JDK 8 `test` task | FIXED I1: Kover's agent stops it reaching its plants | — | — | — | — |
| §8.3 vs SD-33 (engine interrupt check) | — | — | ok: row present, any blocking transport; stale flag at entry already failed at base (Okio); direct `transport.execute` unchanged (S2) | — | ok |
| §8.3 vs SD-31 OkHttp `Proxy-Authorization` interceptor | — | — | row present; its "as the JDK transport sends it" (JDK also sends it on `CONNECT`) was reworded by another reviewer before my edit; Q1 | — | ok |
| §8.3 vs SD-31 JDK null-body 407 | — | — | ok (NPE → response; a fail made a success) | — | ok |
| §8.3 vs SD-70 / OBS-16 (`Location`, scheme-relative values) | — | — | ok: no-authority and scheme-relative row present; a scheme-relative query now masked per name, not `?***`: output only, no reject/throw; `redactUrlValue(String, Set)` exists at base | — | ok |
| §8.3 vs SD-40 (non-ASCII host, no origin) | — | — | ok: names the input, the outcome and the A-label as what to write | — | ok |
| §8.3 vs PIPE-26 / SEAM-11 (nested options row, new) | — | — | ok | — | ok |
| §8.3 vs ASYNC-2 / PIPE-57 (VM errors rethrown) | — | — | suggestion S1 (SD-23's rule predates round 4) | — | — |
| §8.2 vs §7.1's new rows (`tags`, `HttpExceptionFactory`) | — | — | ok: §8.2 lists `tag(…)`/`tags` and `isErrorStatus`; the `SC_*` ints are private at base (`grep -c` → 20) | — | ok |
| §7.3 sweep commands' names | — | — | ok (every name deleted or renamed in §7) | — | ok |
| HTTP-9 / RETRY-6 amendments ("an internal constant") | — | — | ok: `IDEMPOTENT_METHODS` is `internal` at base, no dump line | — | ok |
| §6.13 test bounds (−1, `Int.MAX_VALUE − 7`) | — | — | ok against SD-28 and BODY-39 (0 to `Int.MAX_VALUE - 8`) | — | ok |
| SD-78's kit `LauncherSessionListener` (text living with round 4's §11 row) | read | — | n/a (kit unpublished, no keep rule needed) | `junit-platform-launcher` `implementation` of an unpublished module | ok |
| Round 4's own fixes | I1 (`KeyCredential` migration), N1 (`isSideCall`), N2 (PLUG-13), N4 (closing block) hold; N3 superseded by round 4's SD-31 decision (the JDK transport now fixes the null body) | | | | |
| `:sdk-shrink-test:r8Run` | unreached: `dl.google.com` refused again (proxy 403 `connect_rejected`) | | | | |

## Findings

- **I1 issue** (§10.9, where `CallStateInterleavingTest` runs). It was to run "on the JDK 8 `test` task". That task
  carries Kover's agent, as every `Test` task of a module applying Kover does, and under it Lincheck 4.0 could not
  instrument the class holding its scenario (`[WARN] Unable to transform …`) and passed a planted race it catches
  without the agent (probes above, two runs each, deterministic). So every §10.9 row would count as unchecked by its
  own rule, and the per-call-state defects it exists to catch would reach consumers as leaked responses and lost
  cancels. Added by `344b327` ("on the JDK 8 `test` task, not `testOnJdk21`"). Fix: narrowed where it runs — a JDK 8
  `Test` task of its own, wired into `check`, that Kover does not instrument (`disabledForTestTasks`), and in neither
  `test` nor `testOnJdk21`, with the probe as evidence (+4 lines). The plan's `interleavingTest` paragraph, written
  concurrently by its own review, already says the same (Kover disabled for it, `test` excluding the class, `check`
  depending on it), so no plan edit was needed.
- **N1 nit** (§10.5, the URL corpus's assertion (a)). "OkHttp (`HttpUrl.parse` of `toExternalForm()`)": `HttpUrl.parse`
  is an error-level deprecation from Kotlin ("moved to extension function"), and `sdk-core`'s tests are Kotlin. Added by
  `1fc7282`. Fix: reworded to `toHttpUrlOrNull()` of `toExternalForm()` (compiled in the probe), 0 lines. M15's and
  §B's `HttpUrl.get` describe what a probe called and are left.

## Questions and suggestions (not applied)

- **Q1 question** (SD-31, TRANSPORT-30, §8.3's caller-set `Proxy-Authorization` row). OkHttp now drops a caller's
  `Proxy-Authorization` on a direct route too. A gateway that reads it as an origin (Google Cloud IAP documents it as the
  carrier when the application uses `Authorization`; not re-checked here, the docs host is refused) loses it on OkHttp,
  as it already did on the JDK transport, with no replacement. RFC 9110 §11.7.2 and the non-proxy-host leak support the
  decision; whether to name that consumer in the Breaking entry is the security angle's and the maintainer's call.
- S1: §8.3 could list that a `VirtualMachineError` from user code during `sendAsync` is now also thrown out of
  `sendAsync` itself on a direct executor (SD-23, PIPE-57, ASYNC-2), where `a204323` only failed the future (#285).
- S2: `HttpTransport.execute`'s KDoc could say SD-33's check closes a response returned to an interrupted caller of the
  pipeline, while a direct `transport.execute(request)` keeps `a204323`'s behaviour.
- S3 (carried): internal constructors are public in bytecode (Java can `new CallStarted(…)`); S4 (carried): §8.2 sends
  Java `readServerSentEvents` callers to `readServerSentEventsAsIterable`, which #422 proposes deleting.

## Net line change (mine)

Design +4 (§10.9: 7 added, 3 removed; §10.5: reworded and rewrapped, 0); issue ledger 0; spec ledger 0.

## Unreached

- `:sdk-shrink-test:r8Run`: environment limit (Google's Maven host refused, re-checked), not a finding.
- Kit and OTel runtime behaviour: signatures only, as in earlier rounds; nothing there moved in round 4.

## Skills

The contract rules routed the work (dependency scopes, behaviour breaks, Java spellings). Two gaps, not filed (no
GitHub writes this round): (1) `api-lessons.md#dependency-scope-follows-the-abi`'s probe reads only `pom-default.xml`,
while Gradle module metadata is published too and carries `sdk-core`'s `testFixturesApiElements` /
`testFixturesRuntimeElements` variants (`module.json` above), so a `testFixtures*` dependency leaks where the probe does
not look (`skills:` `enhancement`); (2) carried from round 4: `api-lessons.md#added-parameter-moves-default-stub`'s grep
reads a private constructor ending in an `Int` as a moved default stub (`skills:` `bug`, `severity: low`). No skill
names a coverage agent among the things a test can fail to reach under; `CLAUDE.md`'s "a check that runs is not a check
that reaches" covered it.
