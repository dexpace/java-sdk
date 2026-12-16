# design-r6 — design-reuse-performance

Documents: the design, both ledgers and the plan (working tree over `5290649`; the main session committed several times
mid-round, last seen `89ee3e6`; every edit re-read its region first). Read: the whole `344b327..5290649` diff of
`docs/superpowers/` (`probes/design-reuse-performance-r6/r5.diff`, 1,942 lines; the design's part deep), my round-5
report's open cells, the assignment's three items, and §10.9 again at the end (the concurrency angle rewrote it
mid-round: ten scenarios at 200 invocations). Skill references loaded: reviewing-prs `design.md`, `reuse.md`,
`performance.md`; designing-code `SKILL.md`, `deciding-once.md`.

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/design-reuse-performance-r6/`)

- `repo/` — round 5's JMH module plus `L6Nested.kt` / `L6NestedBenchmark.kt`: one interceptor (SD-24's `Chain`, a
  nested parking driver per `proceed`, the nested coroutine started from a static function reference) called from
  `descend` and, separately, from the frame function; an outer one-hook pipeline whose transport stage runs an inner
  one-hook pipeline's call bound to it and registered in a region table (lock, thread list, registration list), and
  the same unregistered; `a204323`'s one `HttpStep`, two, and a pipeline nested as another's `HttpClient`. Gate flags,
  JDK 21.0.13 and 11.0.33: `jmh21-l6b.log`, `jmh11-l6b.log` (`jmh21-l6.log` is the first, flawed run: the builder's
  `HttpPipeline` constructor flattened the nested pipeline, and the inner engine's flag was read for registration).
- `lcsrc/EngineRace.java`, `EngineSpinRace.java` — §6.2's 100,000-race delivery row over the engine prototype, aligned by
  a `CyclicBarrier` and by spinning, with Kover 0.9.8's agent attached as Gradle attaches it (`kover-agent.args`,
  confirmed instrumenting `L5*` in `kover-test.ic`) and without, JDK 8u514 and 21.0.13.
- `lcsrc/Trivial.java`, `Preload.java`, and round 5's `EngineLincheck3R` re-run warm at 1, 100 and 200 invocations:
  the per-call cost of `runConcurrentTest`; `lc/` — Lincheck 4.0's agent jar unpacked (`withLincheckJavaAgent`
  installs and uninstalls per call when attached dynamically, javap).
- `main-runs.tsv`, `main-build-seconds.tsv` — every green `main` run's `Build` step (73 with one; 55–280 s, median 163 s).
- `par/` — a clone of `a204323` with two 4 s tasks in `sdk-core`: 9.0 s together under `org.gradle.parallel=true`.
- `base-test-profile*.log` — `sdk-core`'s `test` at `a204323`, about 10 s.
- The security angle's current corpus prototype (`probes/security-r6/out8`, `Corpus6 none`): 0.46 s (JDK 8u514) and
  0.48 s (21.0.13) wall, JVM start included.

| Measurement | Value |
|---|---|
| one interceptor, from `descend` / from a frame (B/op, gate flags, JDK 21 = JDK 11) | 256 / 312 (one hook 184; `a204323` one `HttpStep` 48) |
| one-hook pipeline under a one-hook pipeline, registered / unregistered | 536 / 368 (`a204323` nested 96; two steps in one pipeline 48) |
| 100,000 delivery races over the engine prototype, `CyclicBarrier`, Kover agent / none | 2.82–5.09 / 1.80–5.14 s (JDK 8), 4.76–5.04 / 4.32–4.98 s (JDK 21) |
| the same, spinning alignment, Kover agent / none | 0.28–0.59 / 0.19–0.29 s (JDK 8), 0.32–0.62 / 0.16–0.28 s (JDK 21) |
| `runConcurrentTest`, warm JVM, engine 3-thread scenario: 1 / 100 / 200 invocations | 2.7–3.1 / 4.5–4.8 / 4.5–4.8 s; trivial 2-thread block 0.5 s |
| green `main` `Build` step, 73 runs up to `a204323` | 55–280 s, median 163 s, 90th percentile 184 s |

## Matrix

Columns: A simplest mechanism / is the text needed; B each policy decided once; C reuse; D per-call cost; E CI cost and
gate reach; F extensibility.

| Row | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| (1) one CI-time figure: design §6.17, §6.2's race rationale, §11 row; plan §2.4, §7 | **F2**, **N1**, **N2** | ok (one figure in both) | — | — | **F2** fixed: +1–2 min on `sdk-core`'s path, 340–385 s slowest | — |
| (1) gate (`verifyAllocations`) | ok | ok | ok | — | ok: ~14 s, beside `sdk-core`'s path | — |
| (1) race rows ×3 × 2 tasks | ok | ok | — | — | measured 1.8–5.1 s each, Kover-indifferent (F2) | — |
| (1) URL corpus | ok | ok | ok | — | measured < 1 s | — |
| (1) `testOnJdk21` ×3 | — | — | — | — | estimated from content (no code at `a204323`; races, corpus measured, waits from the design) | — |
| (1) §10.9 interleaving test (read at the end: ten scenarios × 200) | ok (concurrency's form) | ok | ok (Lincheck) | — | priced 40–60 s; per-call floor measured (B.20) | — |
| (1) contract real-clock rows, no-SLF4J task | ok | — | — | — | ok (other paths / small) | — |
| (2) SD-31's OkHttp `Proxy-Authorization` interceptor | ok: decided below, no consumer harmed | ok | ok | +72 B per OkHttp call (transport's own); suggestion S1 | — | ok |
| (3) interceptor allocation (unreached r5) | **F1** frame with no work after | ok | — | **F1** 312 B vs 208 B limit | **F1** no scenario | — |
| (3) nested pipeline under `asTransport()` (unreached r5) | **F1** | ok | S2 (onAbort hook) | **F1** 536 B vs 256 B limit | **F1** no scenario | ok |
| (3) SD-27 bound-call registration (moved r5) | kept (concurrency's) | ok | S2 | 168 B per nested call (M24) | — | — |
| (3) SD-26 nested driver waits without parking (moved r5) | ok | ok | — | S4: spins while the cancel runs its hooks | — | — |
| (3) SD-33 check at every region's end (moved r5) | ok | ok (written once) | ok | flag read, no allocation | ok | ok |
| (3) SD-59 one resolver for Redirect and the paginator (moved r5) | ok | ok | ok (one function) | only on a hop or page | ok | — |
| (3) SD-6 / M23 / §6.2.3 (my r5 F1, N1) | ok, extended by F1 | ok | — | ok | ok | — |
| (3) §10.6 plants added r5, §10.7's task list | ok | ok | — | — | ok (worktrees; Lincheck task named) | — |
| spec ledger r5 rows (REDIR-12/14, TRANSPORT-30, ASYNC-4, CALL-7/9, RETRY-46) | ok | ok | — | ok | — | — |
| issue ledger #525 | updated with F1 | ok | — | — | — | — |
| `r8Run` | — | — | — | — | unreached: Google's Maven host refused (proxy 403 on `dl.google.com`, seen again this round) | — |

## Findings

- **F1 issue** — §6.2.3 (intro, rule 1, the interceptor and position rows, closing sentence), SD-24, SD-6, header,
  §3 row 19, A.1 row 5, §11's first risk row; issue ledger #525; plan's SD-6 confirmation row and S4 entry. Text from
  `7058518` ("Every other call spends the 160 B margin", "hooks or interceptors"). Round 5's unreached cells, now
  reached: one interceptor costs 312 B (256 B called from `descend`) against `a204323`'s 48 B + 160 B; a one-hook
  pipeline used through `asTransport()` under a one-hook pipeline 536 B against 96 B + 160 B, 168 B of it the region
  table its registration creates (M24). The design told the maintainer every call but a suspended one fits; and rule 1
  gave an interceptor position a frame although its work after the downstream runs inside `proceed` (56 B). Consumer:
  an application with one interceptor or a nested pipeline allocates 48 B / 280 B (120 B with a margin per pipeline)
  more than approved §10.2's rule, unflagged in the decision the maintainer confirms. Fix: narrowed (deleted "or
  interceptors" in rule 1, SD-24 and the table, `descend` calls interceptors, −56 B); stated the excess in SD-6 under
  its existing **needs maintainer confirmation** (recommended: accept), M24 and §B.18's method added; the eight other
  statements of SD-6's excess updated. No gate scenario added.
- **F2 issue** — the CI-time figure: plan §7 (`c7a32e1` "about two minutes uninstrumented", `c1f2bce` "190–235 s"),
  design §6.17 (`b8cee26` "71–280 s on four green runs") and §11's row. Two base ranges (the plan's 55–192 s called
  192 s the slowest; the design's own run measured 280 s); the race rows priced at 190–235 s from a two-thread CAS
  probe under Kover, where engine-shaped races measured 1.8–5.1 s each with a `CyclicBarrier`, Kover or not; the
  interleaving test priced "under 60 s" when each `runConcurrentTest` call costs about 3 s whatever its invocations
  (77 scenarios ≥ 3.5 min); `EngineTest`'s system-clock rows and `testOnJdk21`'s content left out. Fix (reworded, net
  0 in the plan, +2 in the design): one figure in both — base 55–280 s, median 163 s (73 runs); `sdk-core`'s path
  +1–2 min (20–45 s of rows, 40–60 s of §10.9's ten scenarios at 200); 225–270 s at the median, 340–385 s at the
  slowest, under the 480 s trigger and the 600 s limit; evidence in §B.18 (races) and §B.20 (per-call floor).
- **N1 nit** — §6.2's rationale for one 100,000-race run per task (`1fc7282`): "a model … 9 s per 100,000 … some 9
  minutes"; the engine prototype measured 1.8–5.1 s, so 2–5 minutes. Reworded; the decision stands.
- **N2 nit** — plan §2.4's `interleavingTest` bullet (`c7a32e1`), §7's S4 risk row and §8's list: the invocation count
  "largest under 60 s" and "§B.20's 77 scenarios … 32–51 minutes" contradicted design §10.9's ten scenarios at a fixed
  200. Reworded to §10.9's form (−2 lines); another reviewer's concurrent 20-call timing kept, its conclusion restated.

## Assignment (2): the OkHttp `Proxy-Authorization` interceptor — decided, no finding

Approved §2 goal 5 and §10.2 hold the pipeline against a fake transport ("no configuration may allocate more than
today's equivalent pipeline"), and §6.2.3 counts "objects allocated beyond the transport's own"; the interceptor is the
OkHttp transport's own (TRANSPORT-30), +72 B of 5,992 B per call (OkHttp's chain copy, any network interceptor). The
cheaper option, stripping before OkHttp when the route is known to tunnel, is less correct: the default managed client
routes by the JVM's `ProxySelector` per connection, with fallback between proxies, so a pre-OkHttp strip either copies
`Route.requiresTunnel()` (HTTP proxy and TLS or H2 prior knowledge, OkHttp 5.0.0 `Route.kt:74`) and the selection, or
strips the header from a DIRECT fallback where it addresses the origin. So no consumer gets a wrong result, the rule
is not broken where it lives, and the interceptor stays. Presence-first (S1) remains a suggestion.

## Suggestions (not applied)

- S1: SD-31's interceptor reads `Proxy-Authorization` first (saves 344 B on each tunnelled call; round 5 measured).
- S2: the nested pipeline's call registers as the outer attempt's `onAbort` hook, as every transport registers its
  abort (SD-30, SD-5's fake), instead of in the region table: about 16 B for 168 B; the cascade's order holds (hooks
  run after the lock, before the cancel returns; a hook registered after an abort runs at once). Reverses round 5's
  SD-27 choice for one of three bound-call kinds, so left to the concurrency angle.
- S3: the `Chain` as the nested driver (one object per `proceed`, −16 B to −24 B).
- S4: SD-26's nested driver loop while its flag is set is a spin for the cancel's hooks' duration; `Thread.yield()`.
- S5: install the interceptor only on clients that can tunnel (a pinned DIRECT or SOCKS proxy skips it; −72 B there).
- Round 5's S2/S3 and earlier suggestions stand.

## Net line change (mine)

- Design: about +30 (M24 +1, SD-6 +4, §6.2.3 +3, SD-24 +1, §6.17 +1, §6.2 +1, §B.18 +16, §B.20 +3; header, §3 row
  19, A.1 row 5, §11 rows reworded).
- Plan: about −1 (§7 +1, §2.4 −2; the SD-6 row, S4 entry, risk row and §8 reworded). Issue ledger: 0 (#525 reworded).
  Spec ledger: 0.

## Unreached

- `r8Run` (named environment limit: Google's Maven host refused by this proxy).
- None else: `testOnJdk21`'s suites have no code; priced from their content as asked, the races and corpus measured
  on prototypes.

## Decisions marked "needs maintainer confirmation"

- SD-6: extended — the margin, and the excesses of a call suspended on a non-blocking transport's stage, through an
  interceptor (48 B) and through a nested pipeline (280 B; 120 B with a margin per pipeline). Recommended: accept.

## Skill feedback

`performance.md` step 5 found F1 again (configurations no scenario reaches); worth a rule that the gate's scenario
list is read against every configuration approved §10.2 covers, interceptors and nesting included. Missing: pricing a
model checker or a per-call harness by calls × fixed cost, not invocations alone — round 5's N2 fix priced
invocations and missed a 2.5–3 s floor per `runConcurrentTest` call. A Kover factor measured on one barrier form did
not carry to another (3.4–4.3× spinning in a test class, about 1× with `CyclicBarrier`); a cost probe should name its
alignment. Not filed (no GitHub writes this round).
