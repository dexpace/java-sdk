# design-r3 — contract-api

Documents: the system design, the issue ledger and the spec ledger (`docs/superpowers/specs/2026-12-16-*`), base
`a204323`, committed state `2a7fbdc` at the start. Read: the design diff `c7a7fdc..2a7fbdc` (3,281 lines; every §6 code
block and §7/§8 hunk deep, SD-10/47/70/75/80/87/101–104 whole), the issue ledger's §1–16 where rows state shapes and the
closing block in full, the spec ledger's rows naming API members (SEAM, HTTP-34/35, CALL, PIPE-41+, PLUG, EVT, TRANSPORT
30–37, ASYNC-23–26, NFR-8/18–20, glossary, §4.2). Skills loaded: `java-sdk-reviewing-prs` contract / developer-experience
/ consistency, `java-sdk-changing-the-public-api` (+ api-lessons), `java-sdk-checking-style` (+ departures),
`java-sdk-shipping-prs/references/closing-issues.md`, styleguide `kotlin/02` (rule 2.3).

## Probe setup

`/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r3/`:
- `proj/`: round 2's Gradle 9.5.0 / Kotlin 2.4.0 project (root build's flags: explicit API strict, `-Werror`,
  `no-compatibility`, JVM 1.8 target, JDK 8 toolchain for Kotlin and javac `-Xlint:all`, BCV 0.16.3), rebuilt clean
  (`./gradlew --offline build -x test`, exit 0) before any change.
- `blocks-r3-start.txt` vs round 2's `blocks-r2-now.txt`: the only block that moved since round 2's probe is §6.9's
  payloads, which match the probe's `Events.kt` field for field (scripted comparison, `cmp.py`, plus manual reads).
- `proj/javause/src/main/java/jprobe3/AllGetters.java`: every getter of every payload, both enums, and a Java
  `Interceptor` lambda with `try (ContextScope s = chain.getCall().getContext().restore()) { return chain.proceed(r); }`
  declaring only `IOException` — compiles (only `[try]` unused-resource warnings). Class files major 52.
- `proj/kuse/.../KUseFold3.kt`: `fold` with function-typed vals, callable references and trailing lambdas — compiles.
- Boolean rename (finding N4): applied in the probe, `:core:apiCheck` failed (`-getCrossOrigin ()Z`,
  `+isCrossOrigin ()Z`) until `apiDump`; then core, javause, kuse, kit build clean.
- `tokens.py`: every identifier in the spec ledger's code spans exists in the design, the probe or `a204323`.
- Closing-block checks: `block3.txt` (scripted keyword regex, row/line diffs, per-list set comparisons).

## Matrix

C compiles under the build's flags; J Java 8 caller; B binary/dump/Breaking lists; S SPI evolution; M module, target,
scopes, keep rules, ServiceLoader; N names, placement, consistency; L ledger rows naming it.

| Row | C | J | B | S | M | N | L |
|---|---|---|---|---|---|---|---|
| §6.1 Sender, Call, TimedWait, RequestOptions, AttributeKey, Chain | ok (rebuilt) | ok | ok (§8.2) | ok | — | ok | ok (CALL-1/3/8/11/14, HTTP-34/35, SEAM-11/18) |
| §6.1 CapturedContext.restore / ContextScope | ok | ok (new: Interceptor lambda + proceed) | new type | ok | — | ok | ok (CALL-11 `call.context.restore()`) |
| §6.3 HttpTransport, TransportFailures | ok | ok | ok (§8.1/§8.2) | ok | FIXED N2 (.pro comments) | ok | ok (SEAM-2/11/12/16, TRANSPORT-31–37) |
| §6.4 HttpPlugin, Order, hooks, HttpPipeline.Builder | ok | ok | ok | ok | — | ok | ok (PLUG-1/12/17: 16 builder methods = block's 16) |
| §6.8 plugins, RetryContext, RedirectContext | ok | ok | ok (HttpLogLevel moved unchanged, base dump) | ok | — | FIXED N4 (`isCrossOrigin`) | ok |
| §6.8 auth types | ok | ok | ok | ok | — | ok | ok (`getToken(request, sender)`) |
| §6.9 events, CallPhase, Monitor | ok (renamed, rebuilt) | FIXED N5 (every getter now read) | new | FIXED N6 (`Subscription`) | — | FIXED N3, N4 | ok (EVT-1…14 prose matches payloads) |
| §6.10 paginators | ok | ok | ok (§8.2, §8.3 SD-84 row) | — | — | ok | ok (#406, #539) |
| §6.12 adapters | ok | ok | ok | ok | ok | ok | FIXED N1 (#324, #465) |
| §6.13 buffered/peek, §6.14 exception | ok | ok | additive | — | — | ok | ok (BODY-39/40) |
| §6.15 kit | ok | ok (Java subclasses) | unpublished | — | ok (scopes, Java 8, unpublished) | ok | ok (NFR-20) |
| §6.18 SD-101/102 shapes | ok | ok | ok (12 Kotlin-type dump lines at base, all on deleted or internalised members) | ok | — | ok | ok |
| `fold` variance | ok (+ function-typed vals, refs) | ok | ok (§8.2 row holds) | — | — | ok | — |
| SD-10 public types | — | — | — | — | — | FIXED N3 (`CallPhase`) | — |
| SD-75 evolution lists | — | — | — | FIXED N6 | — | ok | — |
| SD-87 keep rules, r8Run plan | — | — | — | — | FIXED N2, I3; `r8Run` unreached (environment) | — | ok (NFR-8) |
| §7.1 keep-rules row, §7.3 sweep | — | — | — | — | FIXED N2 | FIXED I2 (SD-103's old name) | — |
| §8.1 / §8.2 vs changes since round 1 | — | — | ok: SD-29, SD-31, SD-84, SD-104, #218, fold, `serverSentEvents`, Span/Tracer, ProxyOptions (not a data class at base), HttpLogLevel, `$DefaultImpls` (B.4) | — | — | — | — |
| §8.3 vs changes since round 1 | — | — | ok: proxy 407, JDK URL failures, OkHttp interrupt, spans, fixedDelay, kotlin-reflect, toFlux, AsyncPaginator, readTimeout; REDIR-6 "as `main` does" (no break); retry/redirect defaults equal base | — | — | — | — |
| Issue ledger closing block | — | — | — | — | — | — | FIXED I1; keyword regex 124 hits = 124 `Closes` lines; rows↔lines diff empty; Comment 5, Not planned 8, partly 9, left open 77, out of scope 7, tracking 2 each equal their rows (Referenced 95) |
| Issue ledger shape rows | — | — | — | — | — | — | FIXED N1; #366, #392, #406, #445, #447, #527, #529, #530, #539, #540, #549 match the blocks |
| Spec ledger shape rows | — | — | — | — | — | — | ok: no stale name (`events(`, `run(`, `isValid`, old builder names: 0 hits); names match the blocks |

## Findings (all fixed in the documents)

- **I1 issue** (issue ledger §16). The closing block, "as it should appear", had no line for the issues the design
  files before S1 and closes: SD-40's two leaks (M13, M15; the design says "each is filed with its probe"), SD-31's
  `proxyAuthenticator` 407 (M17), and SD-91's precondition when it is an issue; nor for the two filed and left open
  (M18, SD-55). A body copied from it leaves three or four issues open on merge
  (`closing-issues.md#closing-keywords`: one `Closes #N` line per finished issue). Fix: four `Closes #<…>` lines, one
  "Filed before S1 and left open" line, and a sentence that each takes its number and row at SD-94's re-search (the
  check below the block does not see a `#<…>` line). Re-checked: regex hits 124, rows↔lines diff empty.
- **I2 issue** (§7.3). SD-103 renames the public transport SPI `HttpClient` to `HttpTransport`, and no sweep command
  reaches the old name (`consistency.md#renamed-names-leave-no-trace`); it cannot print nothing, since the JDK's
  client shares the name. `git grep -nw HttpClient a204323 -- <§7.3's exclusions> ':!*/api/*.api' | grep -vE
  'java\.net\.http|AsyncHttpClient' | wc -l` → 232 (e.g. `docs/codegen/service-method-tiers.md:56-57`, the SDK's;
  `HeaderValidation.kt:34`, the JDK's). Fix: that command, read hit by hit, with its done-criterion.
- **I3 issue** (SD-87). SD-48's `Class.forName("org.slf4j.MDC", false, loader)` is a by-name reach SD-87 did not name
  beside the field updaters; `r8Run` cannot show it (the shrunk program carries `slf4j-nop`, `sdk-shrink-test`'s
  `runtimeOnly(libs.slf4j.nop)` at `a204323`, whose MDC holds nothing). Fix (narrowed, no new rule): SD-87 states it is
  unproved and that the propagator's KDoc and the PR body say so.
- **N1 nit** (issue ledger #324, #465). `events(…)` for the adapters' SSE functions, which SD-80 names
  `serverSentEvents`. Fixed.
- **N2 nit** (§7.1, SD-87). The transports' `.pro` comments say "use it only through the HttpClient / AsyncHttpClient
  interfaces" (`git show a204323:sdk-transport-okhttp/src/main/resources/META-INF/proguard/sdk-transport-okhttp.pro`);
  the design dropped only "AsyncHttpClient". Fixed: they name `HttpTransport`.
- **N3 nit** (SD-10). `http.pipeline.events`'s public types omitted `CallPhase`, a public enum §6.9 compiles. Fixed.
- **N4 nit** (§6.8, §6.9, SD-70 table). New public Booleans `side`, `replay`, `retryAfterUsed`, `crossOrigin`,
  `replayed`, `ahead` (Java `getSide()` …) break styleguide rule 2.3 step 2 (`is*`/`has*`/`should*`, review-enforced, no
  departure); `sdk-core.api` at `a204323` has 46 `is*` Boolean getters against 7 option-style `get*`
  (`grep -oE 'fun [A-Za-z0-9_]+ \(\)Z'`). Renamed `isSideCall`, `isReplay`, `isRetryAfterUsed`, `isCrossOrigin`,
  `isReplayed`, `isAheadOfExpiry`; compiled, dumped, read from Java as `isX()`; recorded as §B.1's fourth run. My own
  round-2 text (round-2 miss).
- **N5 nit** (§6.9). "each getter read from a Java 8 `EventHandler`" was not true of the cited probe (e.g.
  `RetryScheduled.getReason`/`getNextAttempt`, `AttemptFinished.getAttempt`/`getHop`, `CallCancelled.getElapsedNanos`
  unread). Made true by `AllGetters.java`; §6.9 cites §B.1's fourth run.
- **N6 nit** (SD-75). `Subscription`, a public `fun interface`, was in neither evolution list. Added to the
  user-implemented list.
- Also wrapped three payload-block code lines over 120 characters (from round 2's text).

## Suggestions (not applied)

- §8.2 sends Java callers of `readServerSentEvents` to `readServerSentEventsAsIterable`, which open #422 proposes
  deleting (it names `SseStream` as the Java route); the issue ledger's #422 row records the tension.
- Internal constructors are public in bytecode, so Java can construct payloads and `Call`; 26 at `a204323`, pre-existing.

## Collisions

Others edited SD-87 concurrently (the field-updater sentence now covers three `Call` fields); my MDC and `.pro`
sentences sit after it. No other overlap.

## Unreached

- `:sdk-shrink-test:r8Run`: `dl.google.com` refused through this environment's proxy (HTTP 403, `connect_rejected`), a
  named environment limit. Instead checked that SD-87 states what `r8Run` must prove (the sample plugin's hook,
  interceptor and `Authenticator`, `sendAsync` with an executor, a `Monitor` subscription, `describe()` on both
  transports, the field-updater reaches) and which keep rules change (`AsyncHttpClient` dropped; `HttpClient` →
  `HttpTransport`; `Request$RequestBuilder`/`Response$ResponseBuilder` → `$Builder` in S2; a plugin-SPI rule only if
  `r8Run` fails without it), now with the MDC reach's limit stated.
- Kit and OTel behaviour: signatures compiled only. `sdk-core`'s real test fixtures: stand-ins.
