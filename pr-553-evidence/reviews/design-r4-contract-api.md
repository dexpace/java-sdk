# design-r4 — contract-api

Documents: the system design, the issue ledger and the spec ledger (`docs/superpowers/specs/2026-12-16-*`), base
`a204323`; committed state `e2bddca` at the start, `eaee5f7` (the plan commit, carrying design fixes) mid-round. Read:
the three documents' diff `2a7fbdc..e2bddca` in full (design 1,610 lines, issue ledger 273, spec ledger 421), every
§6 code block that moved (two: §6.8's `RedirectContext`, §6.9's payloads), §8.1–§8.3 whole, §10.8 (new) whole, SD-52,
SD-75, SD-102, SD-104 and the §1.4 table whole, the issue ledger's "filed before S1" list and closing block, the spec
ledger rows naming API members that moved (OBS-23, OBS-32, PLUG-13, CALL-11/13, SEAM-17, TRANSPORT-21/30, AUTH-26,
AUTH-42). Skills loaded: `java-sdk-reviewing-prs` contract / developer-experience / consistency,
`java-sdk-changing-the-public-api` (+ api-lessons), `java-sdk-checking-style` (+ departures); styleguide `kotlin/02`
rule 2.3 at `d83f04a`.

## Probe setup

`/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r4/`:
- `proj/`: a copy of the earlier Gradle 9.5.0 / Kotlin 2.4.0 project (root build's flags: explicit API strict,
  `allWarningsAsErrors`, `jvmDefault = NO_COMPATIBILITY`, JVM 1.8 target, JDK 8 toolchain for Kotlin and javac
  `-Xlint:all`, BCV 0.16.3). `gen.py` regenerated `Events.kt` and `RedirectContext` **verbatim from the current design
  blocks** (only bodies the blocks omit were filled: `EventDefinition.of`, `CoreEvents` initializers).
- `./gradlew --offline build -x test` → exit 0; only `[try]` lint warnings (25, all unused try resources).
- `javause/src/main/java/jprobe4/R4Getters.java` (written fresh): a typed `EventHandler<T>` per payload reading every
  getter (`isSideCall()`, `isReplay()`, `isRetryAfterUsed()`, `isCrossOrigin()`, `isReplayed()`, `isAheadOfExpiry()`
  and the rest), all 11 subscribed in one try-with-resources, a raw `EventSink`, and a `RedirectPredicate` lambda reading
  every `RedirectContext` getter passed to `Redirect.builder().shouldRedirect(…)`. Class files major 52 (JDK 8 javap).
- `snip/KRead.kt`: Kotlin reads `p.isSideCall`, `p.isAheadOfExpiry`, `ctx.isCrossOrigin` — compiles under `-Werror`.
- Dump: `isSideCall ()Z` ×2, `isReplay ()Z` ×2, `isReplayed`, `isAheadOfExpiry`, `isCrossOrigin` ×2,
  `isRetryAfterUsed`. Plant: `isAheadOfExpiry` → `aheadOfExpiry` made `:core:apiCheck` fail
  (`+ getAheadOfExpiry ()Z`, `- isAheadOfExpiry ()Z`); restored, it passes.
- `snip/AsWritten.kt` / `snip/Fixed.kt`: §8.2's migration snippet as written and as fixed (finding I1).
- `tokens4.py`: every identifier in a backtick span on an added line of the three diffs exists in the design's blocks,
  the probe or `a204323` (sources, tests, dumps, spec), bar tests, JDK/OkHttp names and internal types.
- `snip/pc/P.kt`: a private constructor ending in `Int` (skills note below).

## Matrix

C compiles under the build's flags; J Java 8 caller; B dump / §8.2 / §8.3; S SPI evolution; N names and consistency;
L ledger rows naming it.

| Row (what moved since round 3) | C | J | B | S | N | L |
|---|---|---|---|---|---|---|
| §6.9 payload Boolean renames (6 fields, 10 getters) | ok (verbatim regen) | ok (`R4Getters`, major 52) | new types, no break; apiCheck reaches (plant) | ok (SD-75: payloads final, internal ctor) | ok (rule 2.3 step 2; no departure); FIXED N1 (`side = true` ×2) | ok (EVT rows use prose) |
| §6.8 `RedirectContext.isCrossOrigin` | ok | ok (predicate lambda) | new type | ok | ok | ok |
| New public types/members since round 3 | none added (tokens4) | — | — | — | renames necessary (rule 2.3), each replaces, none adds | — |
| §8.2 rows changed (KeyCredential.prefix) | FIXED I1 | — | ok otherwise | — | — | ok (AUTH-26 "verbatim") |
| §8.2 vs eaee5f7's S9 moves (`isErrorStatus`, trace types) | — | — | ok (both listed; `SC_*` are private at base) | — | — | — |
| §8.3 rows added in round 3 (M19 sentinel, `Retryable` runtime) | — | — | ok | — | — | ok (#249 line, #230/#515) |
| §8.3 vs other behaviour moved (RFC 850 years, readTimeout negatives, maxWait, BODY-39/40, AUTH-9, RETRY-49) | — | — | ok: new members only, or already refused at base (`BearerToken` blank, `baseDelay`/`maxDelay`); `maxWait` absent at base | — | — | — |
| §8.3 vs OBS-23's reversal (`makeCurrentWithLoggingContext`) | — | — | suggestion S1 (not a reject/throw/fail) | — | — | ok (OBS-23 amended) |
| §6.3 `HttpTransportSpiTest` | — | — | — | ok (matches the block's defaults) | — | ok (#529 row) |
| §10.8 rows naming API (35 rows) | — | — | — | — | ok but FIXED N2 (PLUG-13 scope and reach); CALL-13 FIXED N1 | ok |
| §1.4 / SD-31 JDK CONNECT 407 NPE | — | — | — | FIXED N3 (false "not on a route") | — | ok |
| Issue ledger closing block | — | — | — | — | — | FIXED N4 (left-open line); question Q1 (advisories) |
| `r8Run` (SD-87) | unreached: `dl.google.com` refused (proxy 403 `connect_rejected`, re-checked this round) | | | | | |

## Findings

- **I1 issue** (§8.2, `KeyCredential` row). The migration shown for `KeyCredential.prefix`,
  `ApiKeyAuthenticator.header(scheme, "Authorization", "SharedAccessKey $key")`, does not compile: §6.8 declares
  `header(scheme: String, name: HttpHeaderName, key: String)`. Probe: `snip/AsWritten.kt` → "argument type mismatch:
  actual type is 'String', but 'HttpHeaderName' was expected"; `snip/Fixed.kt` (`HttpHeaderName.AUTHORIZATION`) → exit
  0. Added by `e03fd41`. Fix: reworded (the constant), 0 lines. The text is needed: `KeyCredential.prefix` has no
  successor field, so a Breaking entry without it leaves prefix users no "write instead".
- **N1 nit** (SD-52; §10.8 CALL-13 row). `side = true` after the field became `isSideCall`
  (`consistency.md#renamed-names-leave-no-trace`). Added by `e70d378` (SD-52) and `e03fd41` (§10.8). Fix: reworded to
  `isSideCall` true (the row names `CallStarted` and `CallFinished`, the payloads carrying it), 0 lines.
- **N2 nit** (§10.8 PLUG-13 row). (a) It checked only "the SDK-implemented types SD-75 lists", which omits the event
  payloads PLUG-13 names; (b) read literally, "no public `<init>`" fails on correct code: the probe's dump has
  `public synthetic fun <init>` private-constructor accessors on `EventDefinition`, `AttributeKey`, `RequestOptions`,
  `SecurityRequirement`, `TokenRequest`, `HttpPipeline` and six plugins. Added by `e03fd41`. Fix: narrowed/reworded to
  "no `copy`, no `componentN` and no public `<init>` but a private constructor's `synthetic` accessor … SD-75 lists or
  the event payloads", 0 lines.
- **N3 nit** (§1.4, the JDK `authenticator()` row). "the third is a defect of the response adapter, not on a route
  this design changes" is false: SD-104 rewrites that very read (it wraps `jdkResponse.body()` in
  `IdleTimeoutInputStream`), and the NPE is that read of a null body (`git show a204323:…/ResponseAdapter.kt`:
  `val body: InputStream = jdkResponse.body()`). Added by `e03fd41`. Fix: narrowed to what holds — "the response
  adapter's (it reads that null body as non-null), an adjacent defect that SD-104's rewrite of the same read leaves as
  it is" (`CLAUDE.md`: an adjacent bug is filed, not fixed inline), 0 lines. Whether S5 should fix it instead, since it
  rewrites the line, is the correctness/robustness angle's call; I did not change the decision.
- **N4 nit** (issue ledger, closing block). "Filed before S1 and left open" named only M18's `authenticator()` issue
  and "RETRY-5"; the ledger's list above it files two M18 issues (the NPE one added by `1092a36`) and one RETRY-5 *and*
  RETRY-12 contradiction (`e03fd41`). Fix: added both, +1 line (the line wraps).

## Suggestions (not applied)

- S1: OBS-23's amendment reverses the published `SpanExtensions.makeCurrentWithLoggingContext` KDoc ("for non-recording
  spans the MDC push is skipped"): a sampled-out span now gets `trace.id`/`span.id`. Not a reject/throw/fail
  (`behaviour-break-needs-bang`), so §8.3 need not list it; listing it would let the PR body name it.
- S2 (carried): internal constructors are public in bytecode, so Java can `new CallStarted(…)` / `new RedirectContext(…)`
  (javap above); PLUG-13's dump check cannot see it. Pre-existing practice (26 at `a204323`).
- S3 (carried): §8.2 still sends Java `readServerSentEvents` callers to `readServerSentEventsAsIterable`, which #422
  proposes deleting.

## Question / cross-angle, not fixed

- Q1: `eaee5f7` made the credential leaks (M13, M15, M17's two, M19) private security advisories that "get a row only
  once public", but the closing block, "as it should appear under the recommended answers", still carries
  `Closes #<filed before S1: …>` for M13, M15 and M17 (a keyword cannot close an advisory, and a public body naming them
  discloses them first), while M19, listed **Closes**, has no line. The fix depends on the advisory decision, which is
  the security/completeness angle's; left for them.

## Net line change (mine)

Design 0 (five in-place rewordings); issue ledger +1; spec ledger 0.

## Unreached

- `:sdk-shrink-test:r8Run`: environment limit (Google's Maven host refused by the proxy, HTTP 403), not a finding.
- Kit and OTel behaviour, `sdk-core`'s real fixtures: signatures only, as in earlier rounds; nothing in them moved.

## Skills

The contract, consistency and api-lessons rules routed the work well (lost-signature reading, rename sweep, Java
spelling). One imprecision: `api-lessons.md#added-parameter-moves-default-stub` says "a synthetic `<init>` with no `I`
before the marker is a private constructor's accessor", and its probe greps `ILkotlin/jvm/internal/DefaultConstructorMarker;\)`
as moved default stubs; a private constructor whose last parameter is an `Int` also has `I` before the marker
(`snip/pc/P.kt`: `(Ljava/lang/String;ILkotlin/jvm/internal/DefaultConstructorMarker;)V`), so the probe can report a
private accessor as a moved stub. Not filed (no GitHub writes this round): `skills:` bug, `severity: low`.
