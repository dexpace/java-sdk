# design-r7 — testing angle

Documents: the design and both ledgers under `docs/superpowers/specs/`, base `a204323`; round start `d32af9c`, round 6
started at `5290649` (`git diff 5290649 d32af9c -- docs/superpowers/` read whole: design 672 diff lines, ledgers 284,
plan 527). Fresh reader. Skills loaded: `java-sdk-reviewing-prs/references/testing.md`; `java-sdk-verifying-changes`
SKILL.md and all six references. Other angles committed during the round (`9947a22` … `d0ce45e`); every edit below was
re-read after those commits and is present at the head (grep of each inserted phrase: 1 hit each). The correctness
angle widened SD-59's no-host clause after my edit and kept my URL-refusal clause and fourth plant; the plan's plant
references were reconciled to its row name (checked).

Probe copies (plain copies, none a worktree of the repository): `probes/testing-r7/repo` (an `a204323` clone copy;
reproductions), `probes/testing-r7/jsh` (URL/URI), `probes/testing-r7/ctw` and `probes/concurrency-robustness-r6/lin`
(Lincheck 4.0 over the per-call state prototype). JDK 8u514, 11.0.33, 17.0.21, 21.0.13; Gradle 9.5.0 offline.

## (1) Rules changed in round 6: the test that must fail, a one-sided plant, the detector that measured it

| Rule | Test that must fail | Plant one-sided? | Measured in | Detector in the build | Verdict |
|---|---|---|---|---|---|
| SD-59 RFC 3986 resolution (query-only; dot segments in relative, absolute and network paths and above the root) | `RedirectTest` `?page=2`, `/v1/../v2`, `../../../x`, `//<host>/a/./b/../c`; paginator `</v1/../v2?page=2>`; §10.3 REDIR-14 row | yes, three plants | `Res7` (JDK 8/11/21): `URL(base, ref)` gives `/v1/?page=2`, `/v1/../v2`, `/../../x`, `/a/./b/../c` | `RedirectTest` over a fake (R1), paginator over a `Sender` (P1), contract on both transports (J3) | ok |
| §10.3 REDIR-14 row reads `RecordedRequest.target` (another angle's fix this round) | the row on the JDK transport | yes | probe: a raw `GET /v1/../v2` → `url=http://localhost:<port>/v2 target=/v1/../v2` (mockwebserver3, OkHttp 5.0.0, JDK 8u514) | contract | confirmed: a row reading `url` cannot see the plant |
| SD-59 refusal, `java.net.URI` clause | `::not a url::`, `/a b`, `https://B\@A/`; paginator `<not a url>` | yes | `Res7`: URL takes them, URI rejects | R1, P1 | ok |
| SD-59 refusal of a target `URL(base, ref)` refuses | none (`https://B\@A/` reaches it only on JDK 21, where `RedirectTest` does not run) | — | `Mal7`: `http://h:x/p` throws in `URL` on 8/11/17/21, URI takes it; `a204323`'s Redirect returns its 302 (probe) | none | **T1** |
| SD-59 refusal, empty host | `RedirectTest` `//`, `///h/p`, `////h/p`; paginator `<//>` | no plant listed | `Res7`: `https://` (RFC 3986's `//`) URI rejects; `https:///h/p` URI takes, host empty | R1 | **T2** |
| PIPE-59 deadline clause (the call deadline ends an uninterruptible `execute` of an interrupted caller) | none | — | by SD-29's order and SD-33's condition (the classification order is held by §10.3's deadline-abort pair; SD-33's "response or `InterruptedIOException`" by nothing) | none | **T3** |
| SD-27 region lock by `tryLock()` in a yielding loop | §10.9 prior-flag row | yes (`lock()`) | Lincheck prototype, JDK 8u514: fails at invocation 76 with counts 77, 100, 200, 1,000 and after two or three other scenarios | `interleavingTest` (c9) | ok |
| SD-27/§10.9 `compareAndSet` loops | none (a code-shape rule the detector's reach rests on) | grep plant | `CtwProbe`: `updateAndGet`, `getAndUpdate`, `accumulateAndGet` and `getAndAccumulate` 108 interleavings, no failure; CAS loop and plain write fail at 10 | none | **plan P-V1** (design list widened) |
| SD-27 deadline cascade to bound calls | none named; §10.9's seam list leaves the plant out | yes | by reason (no engine): the plant sets `isCancelled` on the bound call, which SD-29's first row reads | none | **T5** |
| §10.9 verdict rule (seeded search, a fixed invocation) | — | — | failing invocation independent of the count (76 at 77/100/200/1,000; 39 at 40/100) and of earlier scenarios in the JVM | `interleavingTest` | fits: 200 ≥ 2 × 76; one run is a verdict (S1) |
| SD-6/SD-24/§6.2.3 interceptor and nested-pipeline costs (M24) | none; the limit is stated where the rule lives | — | arithmetic checked: 256 − 208 = 48, 536 − 256 = 280, 536 − 416 = 120, 32 + 24 + 16 = 72 | none | suggestion S2 |
| §10.5 lambda-`Sender` `é@` link (second plant of the paginator origin row) | §10.5 row | yes | `Eacute` (JDK 8, 21): URI takes `https://é@api.example/p2`, `URL.host` `api.example` | P1 | ok |

## (3) Reproductions at `a204323` (cap 10; all four rows reproduce)

`./gradlew --offline :sdk-core:test --tests 'org.dexpace.sdk.core.repro7.R7ReproTest' --rerun -i` → `4 tests completed,
3 failed` (the fourth a print-only probe), JDK 8u514; `:sdk-async-reactor:test --tests '…repro7.*'` → `1 failed`. Each
check encodes the fixed behaviour, so FAILED = reproduces; each `R7Repro… > … FAILED` read in the output.

| Issue | Printed at `a204323` | Proof cell |
|---|---|---|
| #230 | `redact=[https://bob@corp.com:S3CR3T@api.example/v1/items] redactUrlValue=[//u:S3CR3T@h.example/x]` | recorded (also §10.5's table) |
| #313 | `redact=[https://api.example/x?api-version=1;sig=S3CR3T]` | recorded (also §10.5's table) |
| #260 | 2,000 races, two runs: reader `NullPointerException` (okio `Buffer.copyTo`) 5/8, `ArrayIndexOutOfBoundsException: 8192` (`Buffer.readByte`) 4/3, closer `EOFException` (`Buffer.skip` < `Buffer.clear`) 11/5 → 20 and 16 | recorded, narrowed: **T6** |
| #271 (`Mono` half) | `delivered=1720 closedByProducer=158 neitherDeliveredNorClosed=122` | recorded |

The probe row also showed `a204323`'s Redirect returning `Location: http://h:x/p`'s 302 (one call) and following
`///h/p` to `https://api.example.com/h/p` (T1, §8.3's row). §B.19 gains a sixth-clone sentence. No unprobed defect row
remains (`grep '^| #' issue-ledger | grep -v probed | grep a204323` lists none but #515's corpus row).

## Findings

- **T1 issue** (SD-59; §6.8 Redirect row; §10.6 unresolvable row; text `ebe17d1`). SD-59 defined a target as
  unresolvable when `java.net.URI` rejects it or its host is empty, and said `https://B\@A/` "gets one outcome on every
  JDK", but `URL(base, ref)` itself refuses `http://h:x/p` on every JDK and `https://B\@A/` on 21 (probed), a class the
  definition omitted and no test reached (`RedirectTest` runs on the JDK 8 task only). A resolver letting
  `MalformedURLException` out passes every listed test while the caller gets an exception where `a204323` returns the
  302 (REDIR-18: MUST NOT throw). Fix (added): the clause in SD-59, a `RedirectTest` `http://h:x/p` row, and the §10.6
  plant "let `URL(base, ref)`'s `MalformedURLException` out" (third).
- **T2 nit** (§6.10; §10.6; text `ebe17d1`). The empty-host clause had no plant, and the paginator's only empty-host
  row, `<//>`, is decided by the `java.net.URI` clause once resolved by RFC 3986 (`https://` → "Expected authority"),
  so a paginator dropping the clause passed. Fix (added): a `<///h/p>` row and the fourth plant on both callers.
- **T3 issue** (§6.2 Tests; §10.6 SD-33 row; PIPE-59's conformance; text `ebe17d1`). Round 6 amended PIPE-59: when the
  call deadline ends an uninterruptible call first, the deadline error, the flag kept. No row drives it; an SD-33
  check written on every failure of an interrupted thread turns it into `InterruptedIOException` with every listed test
  green. Fix (added): an `EngineTest` awaiting-headers row whose fake fails at the call deadline
  (`DeadlineExceededException`, flag set), a fifth plant, and the conformance note.
- **T5 nit** (§10.9; §6.7; text `89ee3e6`). §10.9 says every plant outside Lincheck fails "an ordered test … the order
  set by a seam" and lists the seams; none reaches "the cancel cancels its bound calls as cancelled". Fix (added): a
  `SidePipelineTest` parent-deadline row and its seam in the list.
- **T6 nit** (issue ledger #260; text `64b9519`). The cell named `IllegalArgumentException` and a doubly recycled
  segment; the probe shows `NullPointerException`, `ArrayIndexOutOfBoundsException` and the closer's `EOFException`.
  Fix (narrowed): the observed outcomes and rates.

Net lines (mine): design about +15 (SD-59 +2, §6.2 +2, §6.7 +2, §6.10 +1, §10.9 +1, §B.19 +3, §B.20 +4; table cells
0); issue ledger 0 (4 cells); spec ledger 0 (1 cell).

## Unreached

None but `r8Run` (Google's Maven host refused again, `connect_rejected, HTTP 403`). Round 6's open cells (#260, #271's
`Mono` half) ran above. `python3.14` is now present (3.14.6); the skills lint stops on the uninitialised `styleguide`
submodule, which I did not initialise (it writes to `.git`); no testing cell needs it.

## Suggestions

- S1: say that a `CallStateInterleavingTest` plant's verdict is one run (the invocation is fixed, measured above), so
  §10.6's "≥ 10 runs" and the plan's "race row runs at least 10 times" are not read onto it.
- S2: S4's by-class count could add a one-interceptor call; no gate scenario reaches M24's rows.

## Skills

Helped: `probe-behaviour-claims-by-running-the-input` (T1), `plant-a-bypass-in-each-caller` and `split-guard-per-site`
(T2), `read-the-kill-in-the-output` (a 124 exit read as no verdict). Gap (not filed: no GitHub writes this round):
`kill-rate-for-a-scheduled-detector` has no rule for a model checker whose search is seeded; the measurement above
says one run is its verdict.
