# Pipeline plugins — system design for the single redesign pull request

**Date:** 2026-12-16 · **Checked against:** `a204323` · **Status:** confirmed by maintainer 2026-12-17 (every
recommended answer confirmed; route A for #555–#561) ·
**Tracking:** #552 (refactoring existing code) and #524 (pipeline plugins redesign) · **Refines:**
`docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md` (the *approved design*, approved 2026-12-14, written
against `941cb74`)

This document turns the approved design into something one pull request can be built from without further questions. It
cites the approved design by section (`approved design §7.4`) rather than copying it, and restates a section only where
this document changes it; every change is listed in §3 with its evidence. Two companion ledgers are written from this
document: `2026-12-16-pipeline-plugins-issue-ledger.md` (every issue's verdict) and
`2026-12-16-pipeline-plugins-spec-ledger.md` (every requirement's verdict and amended text). This document keeps only
the summaries and the decisions those ledgers derive from.

Decisions are numbered `SD-1` onward (§4). These needed the maintainer's confirmation: SD-3 (the spike folded into the
foundation slice), SD-6 (the 160 B margin, and the calls that exceed it: over a non-blocking transport, through an
interceptor, through a nested pipeline), SD-31 (BYO clients' native redirects, retries and origin authenticator), SD-47
(`CapturedContext.restore()` in place of the approved `run { }`), SD-52 (side requests never their own trust root),
SD-58 (`HttpTracer` deleted), SD-60 (the auth descriptor ladder deleted), SD-69 (the metrics SPI deleted), SD-80 (the
SSE adapter function named `serverSentEvents`, not the approved `events`), SD-82 (Reactor `Context` not mapped; move to
#567 recorded on #540), SD-94 (the credential leaks #555–#561 fixed via route A: standalone PRs on `main` before S1)
and SD-98 (the process-wide `Configuration` slot deleted). The maintainer confirmed each with its recommended answer on
2026-12-17, as #524's and #552's bodies record, so a **needs maintainer confirmation** below marks a decision confirmed.
Single-PR scope (#524 + #552) is recorded on #552 and #524, and the `CLAUDE.md`/`AGENTS.md`/`.claude/skills/` edits of
implementation plan §1.2 (SD-91) are authorised, as #552's body records. A builder who finds a decision wrong on real
input stops that part and reports the input, the observed and the expected result and the options; the decision is
changed here before the part is built on
(`.claude/skills/java-sdk-planning-work/references/large-changes.md#decisions-made-before-the-build`).

Revision facts: `git log --oneline 941cb74..a204323 | wc -l` → 10 commits separate the approved design's base from this
one. `git diff --name-only 941cb74..a204323 -- 'sdk-*/src/main/**'` lists the 26 main files they changed (a pathspec
without the trailing `/**` matches no file, in `git diff` and `git grep` alike); this document re-checked those it rests
on: `InstrumentationEmitter.kt` (new, #144), `LeakDetector.kt` (new, #151), the JDK transport's body publishers,
adapters and failure mapping (#141), `DefaultRedirectStep.kt`, `LoggableResponseBody.kt`, `ResponseBody.kt`,
`SseStream.kt`, `Configuration.kt`, `sdk-core.pro` and `ShrinkSurvivalApp.kt`. The others are the serde files of #148
and #152, which no decision here touches.

---

## 1. Scope

### 1.1 What the pull request delivers

One pull request that lands, at its final head:

1. The whole pipeline plugins redesign: #525 to #549 except #526's throwaway prototype (SD-3) — one plugin model, one
   `suspend` engine (stdlib intrinsics only) serving blocking, `CompletableFuture`, coroutine, Reactor and Netty
   callers, transport SPI v2 on both transports, runtime-owned slots, trusted origins and the secret check, the built-in
   plugins, events and `Monitor`, paginators on `Sender`, the push SSE parser, rewritten adapters, the allocation gate,
   the plugin and transport conformance kit, the SPI stabilisation flag, and the spec and docs rewrite.
2. Every open sub-issue of #552 (sections 2–4): those #552 assigns to a redesign issue folded into the code that issue
   rewrites, the rest on the code they name (§4.15), each part that waits on an open maintainer decision named with its
   blocker (§1.4). The request for this work puts all of #552 in this one pull request, which overrides `CLAUDE.md`'s
   "one logical change" rule; that is why cleanups the plugin runtime does not need ride along.
3. The deletion of the old runtime (§7), so no old package, bridge, copy or temporary package is left at the head.

Not in the pull request: the design files themselves (SD-96), and anything §1.4 names.

### 1.2 Issue groups (summary; per-issue verdicts in the issue ledger)

| Group | Issues | Verdict at merge |
|---|---|---|
| Redesign issues | #525, #527–#549 | Closed by the PR except #547 (kit built, publication waits on #457: SD-77) |
| Spike | #526 | Answered by the foundation slice, closed by comment with its numbers, not by keyword (SD-3) |
| Tracking | #524, #552; #475 (the December 2026 sweep) | #524 stays open until #547 and #526 close; #552 body updated, stays open for the partial issues; #475 untouched |
| #552 §2 settled | #443, #444, #445, #446, #447, #471, #472 | Closed |
| #552 §2 settled with a remainder | #459 (Netty deletion and a paginator `asFlow()`, declined by approved design §10.1), #467 (the rest designed by SD-98) | #459 closed after merge by comment recording the decline; #467 closed (if SD-98's deletion of the global slot is refused, closed after merge by a comment recording the refusal) |
| #552 §2 partly adopted | #448, #453, #455, #458, #460, #463, #464, #468, #469, #470 | #458 and #469 closed (SD-29, SD-74, SD-99, SD-101, SD-103, SD-104); #468 closed (SD-69, SD-102; if SD-58 or SD-69 is refused, closed after merge by a comment recording that the tracer family or the metric interfaces stay); #460 closed if SD-60 is confirmed, else referenced; #448 and #463 closed after merge by a comment recording the declined part; #453, #455, #464 and #470 referenced and left open for their blocked parts (§1.4) |
| #552 §3 trimmed | #339, #346, #347, #353, #361, #365, #366, #396, #420, #479 | #339, #346, #347, #353, #366, #396, #420 and #479 closed (SD-68, SD-75, SD-99, SD-107; #366's metrics half is moot by SD-69, or gets the same interface overloads if SD-69 is refused); #361 closed after merge as not planned (moot: SD-61 deletes `BearerTokenProvider`); #365 closed (SD-58 deletes the tracer family, or, if refused, wires it) |
| #552 §3 kept open | #374, #442 | Both closed: #374 by SD-49 (`MdcSnapshot` becomes internal with save-and-restore), #442 by SD-86 |
| #552 §4 folds | #341, #343, #379, #394, #401, #405, #406, #412, #414, #424 | Closed inside the code that rewrites them, except #343: closed after merge as not planned (moot: SD-63 deletes `LoggableResponseBody`, the class whose helpers it asks for, SD-92) |
| Bugs the approved design resolves, and one enhancement | #228 (critical), #324; moot #220, #222, #223, #235, #247; the enhancement #218 (async redirects), met because every caller follows redirects (§8.3) | Closed, each with its proving test (§10.5); the five moot bugs by keyword, since the diff deletes or replaces the defective code |

Three settled issues close with a shape other than their Direction's, which the PR body says at each `Closes` line
(`.claude/skills/java-sdk-shipping-prs/references/closing-issues.md#closing-issue-met-at-its-site`): #445's
`callTimeout` is `timeout` (SD-16); #446's four positions and setter-style pillar options are the two positions `CALL`
and `ATTEMPT` with runtime-owned slots configured by plugins, so its `PER_HOP` and `PER_ATTEMPT_AUTHENTICATED` have no
equivalent (approved design §5.1, §6.2); #447's `asHttpClient()` and `from(pipeline)` are `asTransport()` and
`newBuilder()` (SD-15, SD-35).

Issues the pull request advances without finishing, what each keeps, and what happens to it after merge ("declined"
means the approved design or a recorded decision rejects the remainder, so the issue is closed by a comment that records
it; "blocked" means the remainder waits on the open decision or issue named, so the issue stays open):

| Issue | Remainder |
|---|---|
| #338 | its rows in sections this PR does not rewrite (BODY-9, PAGE-10, CFG-32, §5 `IO-*`, and `docs/io.md`'s, which #336 and #474 hold) and SSE-14/16's WHATWG divergence, which SD-83's amendments keep; the rows it decides are SD-89's |
| #448 | deleting the opt-in read-ahead, which the approved design §7.3 keeps: declined |
| #453 | deleting `BufferedSource.slice` (IO-20…24, IO-38) and `IoProvider.underlying`: blocked on #474 (SD-106); `BodyPublishers.ofFile` for whole files: not adopted, recorded on the issue |
| #455 | publishing the transport conformance suite as an artifact: blocked on #457, as the kit is (SD-105) |
| #459 | deleting `sdk-async-netty`, which the approved design §10.1 keeps, and adding a `Paginator<T>.asFlow()`, which its adapter list lacks: declined |
| #460 | closes if SD-60 is confirmed; otherwise the descriptor ladder's deletion |
| #463 | a public `CachingTokenCredential`: declined (SD-57 keeps one cache, in the authenticator); client-credentials: moved to #214, closed #32 having put OAuth token exchange outside `sdk-core` |
| #464 | deleting the `ChallengeHandler`/Digest family and `ProxyOptions.challengeHandler`: blocked on the maintainer's open decision (#552 §2) |
| #470 | moving the exception tree to an `errors` package: blocked on #449 (SD-100); deleting `Builder<T>`: not adopted, SEAM-29 requires it |

### 1.3 The 217 open issues neither #524 nor #552 lists

The tracker sweep of 2026-12-16 (§12) found 184 open issues besides #552 itself that match a redesign term and are
mentioned by neither tracking issue nor the approved design; the terms §12 added later find 33 more (§12 counts them).
They are treated in the classes below; the issue ledger holds the row for each (its section 13).

| Class | Treatment | Examples (full lists in the issue ledger) |
|---|---|---|
| Bugs moot by deletion | `Closes #N`: the defective code is gone at the head; the PR body names the deleted symbol, and #234, #238 and #259 have regression tests on the code that replaces theirs (§10.5; #259's: `Sender`'s default `sendAsync` on a direct executor leaves an interrupted caller's flag set, SD-14) | #219, #234, #238, #252, #259, #265, #279, #281, #285, #316, #318, #320, #325, #487 (SD-104's watchdog, the one thread the PR adds, sets its context class loader as #487 asks); #292 only if SD-60 is confirmed; #263 (the code recording the metric goes with the steps whether or not SD-69 is confirmed, #545); #294 (SD-61) |
| Other issues moot by deletion | Closed after merge as not planned, each comment naming the deleted symbol, as #552 §3 closed its moot issues (SD-92) | #225, #371 (SD-102 deletes `TraceIdType`), #488; #356, #360 only if SD-60 is confirmed; and the bug #317, whose `RetryRecovery` is deleted while SD-26 keeps the stage retry's rule it asks to reverse (a rejected backoff fails the call), the comment recording that decision |
| Enhancement met in substance | Closed after merge by a comment recording the declined parts (SD-92) | #27: per-call options are `RequestOptions` (SD-16, SD-17); a per-call credential is declined (SD-57 keeps credentials out of options), and so is a per-call response-validation switch (`ThrowOnHttpError` is installed per pipeline; a derived pipeline gives a call another policy), and its "transport SPI unchanged" is superseded by SPI v2 |
| Defects in mechanisms the PR rewrites | Constraints the new code must meet; each has a proving test in §10.5 or the issue ledger and closes with the PR, but #249, closed after merge by a comment recording the scenario it declines (SD-92) | #107, #108, #230, #236, #237, #239, #243, #244, #245, #246, #248, #249, #254, #257, #258, #260, #262, #266, #268, #270, #271, #276, #282, #283, #284, #297, #302, #312, #313, #314, #327, #328, #397, #477 |
| Fixed by the #552 work of §4.15 | Closed with the decision that fixes each, its test in that decision | #221 (SD-104), #264 (SD-102), #291 (SD-98), #376 (SD-102), #390, #391 and #392 (SD-105), #418 (SD-100), #476 (SD-107) |
| Unaffected or deliberately left | Left open; the PR body names, with the reason, the ones a reader might expect closed (the issue ledger's **Referenced**) and not the others (its **Untouched**) | #255 (`throwOnError` not rewritten), #274 (OkHttp's 503 follow-up: no client setting controls it, SD-31), #305, #322, #338 (only its rows in rewritten sections are settled), #505 (SD-87), the rest of the issue ledger's section 13.7, and the remaining build, serde, I/O, codegen and Digest issues |

Test-gap issues (#331–#335, #484, #514, #515) are classed by whether the new suites carry their scenarios; #514's
carrier × re-aiming-path table is the security suite of §10.5 and closes with it, and #515's generated spellings are
§10.5's URL corpus (SD-70) and close with it.

Unlisted open issues on a symbol or mechanism this pull request rewrites, moves or adds to, that stay open are the
issue ledger's section 13.7, each with the reason a reader of the diff would want, which the PR body gives beside it.

Two open defects in rewritten mechanisms match none of §12's first terms and so are outside the 184: #246 (a 303 that
a custom `shouldRedirect` follows re-sends a POST body; SD-59) and #297 (an interrupt surfacing as a plain
`IOException` is retried; SD-29, SD-55). They join the constraint class above (it lists them). The terms §12 added find
31 other open issues outside the 184, each placed in these classes by the issue ledger (#231, #291, #298, #362, #371
and #428 among them).

### 1.4 Out of scope (stated here and at the code)

| Left out | Why | Where it is stated |
|---|---|---|
| Body and I/O model (#474), SLF4J packaging (#473) | Open decisions; the push SSE parser is the one hedge (SD-83) | `ServerSentEventParser` KDoc, PR body |
| #453's and #421's I/O surface: `BufferedSource.slice` (IO-20…24, IO-38), `IoProvider.underlying` | #474 keeps the I/O layer's shape open and lists #453 as affected work (SD-106) | `BufferedSource.slice` and `IoProvider.underlying` KDoc, #453, PR body |
| Exception model (#449), serde (#456), pagination engine beyond `Sender` (#461, #462) | Approved design §2 non-goals | PR body |
| #470's `errors` package for the exception tree | Where the tree lives is part of #449's open exception model (SD-100) | `HttpException` KDoc, #470, PR body |
| Hedging, `race`, a `suspend` interceptor, dependency version ranges, plugin background tasks, transport connection events, `Monitor` async delivery | Approved design §13, SD-72 | `HttpPlugin` and `Monitor` KDoc; #567 (SD-92) |
| Publishing `sdk-plugin-testing`, the transport conformance suite (#455) and `sdk-instrumentation-otel` (#213) | #457's support matrix is the prerequisite of each (approved design §10.3; SD-77, SD-102, SD-105) | each module's build script, #547, #455, #213 |
| Deleting Digest, the `ChallengeHandler` family and `ProxyOptions.challengeHandler` (#464) | Undecided by the maintainer; not on the pipeline path. Basic is shipped (SD-57), and `README.md` stops advertising Digest as usable | PR body, #464 |
| Reactor `Context` → thread-local mapping | Needs a key mapping the SDK cannot know (SD-82) | `ReactorAdapters` KDoc; #567 (SD-92) |
| Body-borne secrets added by third-party handlers, and a caller's body re-sent on a method-preserving redirect the caller allowed (REDIR-3/4) | The secret check covers headers, query parameters and userinfo (SD-41); the side pipeline re-sends no body to an untrusted origin (SD-52) | `HttpPipeline.Builder.secretHeader` and `Redirect.Builder.allowedMethods` KDoc |
| Code a BYO client runs beneath the secret check: OkHttp interceptors and `proxyAuthenticator`, a JDK client's `authenticator()` | The caller's own code, kept; OkHttp's origin `authenticator` is turned off, and its `proxyAuthenticator`, which OkHttp also asks about an origin's 407 from inside a tunnel, is left as the caller wrote it, as Azure and fabric8 leave a caller's (SD-31) | `OkHttpTransport.create` KDoc (the check that answers only the proxy's 407) and `JdkHttpTransport.create` KDoc |
| What the JDK client does when it has an `authenticator()`, the managed builder's proxy-credential one included (M18): a 401 with a Basic challenge it leaves unanswered fails as a `NetworkException` instead of reaching the Auth slot, and on JDK 17 and 21 (17.0.21 and 21.0.13; 11.0.33 sends it) it drops the request's own `Authorization`, so Auth's header credentials never reach the server; and, under the JDK's default `jdk.http.auth.tunneling.disabledSchemes=Basic`, the managed builder sends no Basic credentials on a `CONNECT`, so a proxy demanding them answers 407, which reaches the caller as a response (SD-31) | No client setting turns the first two off, and the fix (proxy credentials without a `java.net.Authenticator`) is its own design; the third is the JVM's process-wide setting, which the application owns. The first two, pre-existing at `a204323`, are filed as #562 with M18's probe (SD-94), and §10.3 pins them on JDK 11 and 21 so a JDK change shows (no task runs JDK 17) | `JdkHttpTransport.create` and `Builder.proxy` KDoc (#562), PR body |
| A `Proxy-Authorization` header the caller sets to authenticate an OkHttp tunnel (M17), which OkHttp sends to the origin inside the tunnel instead; and one it addresses to a gateway in front of an origin, which reaches no origin on any route through the JDK transport | OkHttp builds the `CONNECT` from the route, so no request header reaches it (the JDK client puts the caller's there), and sends the header to the origin, as most clients do, so the transport leaves it on the request (SD-31); `java.net.http` removes it from every request to an origin, `jdk.httpclient.allowRestrictedHeaders` included (M17). §10.3 pins both | `OkHttpTransport.create` KDoc (proxy credentials go in the client's `proxyAuthenticator`, or `ProxyOptions` on the builder; the header reaches the origin inside a tunnel; the JDK transport sends it to no origin); `JdkHttpTransport` KDoc (the header reaches no origin) |
| `Request`, `Response` and `Headers` `toString` printing header values (#303) | Those classes are not rewritten here; the types this PR adds print no header or query value (SD-57, SD-75), and `AuthorizationHeader`'s `toString`, which SD-101 writes by hand, redacts its value | #303 stays open, PR body |

---

## 2. Measurements at base

Every number below was derived at `a204323` by the command beside it, run from the repository root unless it says
otherwise. Paths under `sdk-core` abbreviate `sdk-core/src/main/kotlin/org/dexpace/sdk/core` as `core/`.

### 2.1 Code the PR deletes, ports and rewrites

| Set | Files | Raw lines | Command |
|---|---|---|---|
| Deleted (approved design §12 list, in `sdk-core`) | 44 | 5,611 | `cd core && cat http/pipeline/{Stage,StagedSteps,HttpStep,PipelineNext,PipelineCallState}.kt http/pipeline/Async*.kt http/pipeline/steps/{AuthStep,RedirectStep,RetryStep,InstrumentationStep,AsyncAuthStep,AsyncRetryStep,AsyncBearerTokenAuthStep,AsyncThrowOnHttpErrorStep,DefaultAsyncInstrumentationStep,DefaultAsyncRetryStep,CrossOriginRedirectMarker}.kt client/AsyncHttpClient.kt http/context/*.kt $(find pipeline -name '*.kt') \| wc -l` |
| Ported to plugins (file leaves `http.pipeline*`) | 19 | 3,145 | `cat http/pipeline/HttpPipeline{,Builder}.kt` plus the 17 `http/pipeline/steps` files named in §7.2 |
| Deleted minus code whose logic is ported (retry math 844, `IdempotencyKeyStep` and `ClientIdentityStep` 464) | 39 | 4,303 | the first list without those five files |
| Rewritten in place, as the approved design reads them (SD-103 then makes `HttpClient.kt` the new `HttpTransport.kt`, and SD-61 deletes `BearerTokenProvider.kt`) | 9 | 1,467 | `client/HttpClient.kt`, `http/request/RequestOptions.kt`, `operation/OperationParams.kt`, `pagination/{Paginator,AsyncPaginator,PageWalker}.kt`, `http/sse/ServerSentEventReader.kt`, `instrumentation/MdcSnapshot.kt`, `auth/BearerTokenProvider.kt` |
| All of `http/pipeline` and `steps` | 42 | 5,764 | `cat $(find core/http/pipeline -name '*.kt') \| wc -l` |
| `sdk-async-virtualthreads` main | 2 | 208 | `git ls-files 'sdk-async-virtualthreads/src/main/*.kt' \| xargs cat \| wc -l` |
| OkHttp hand-written async path | — | 147 | `OkHttpTransport.kt` lines 150–265, 289–300, 615–633 |
| `sdk-core` main, whole | 193 | 25,402 | `find core -name '*.kt' \| xargs cat \| wc -l` |

The approved design's "roughly 4,400 raw lines" (§12) matches only the third row; the literal §12 list is 5,611 lines
(5,868 at `941cb74`). §3 records the correction.

### 2.2 Public API

| Fact | Value | Command |
|---|---|---|
| `sdk-core.api` class entries / member lines | 324 / 2,185 | `grep -cE '^(public\|protected)' sdk-core/api/sdk-core.api`; `grep -cE '^\s+(public\|protected)' …` |
| Entries in the deleted set (types / members) | 57 / 335 | each `sdk-core.api` class header (`^(public\|protected) [^{]*\bclass <fqn>`) whose outer class (the `<fqn>` before any `$`) a deleted file declares, or is that file's facade, with the member lines (`^\s+(public\|protected)`) under it |
| Entries leaving `http.pipeline*` (deleted + ported) | 87 / 549 | same, deleted ∪ ported |
| `$DefaultImpls` classes | 16, all in `sdk-core` | `grep -c '\$DefaultImpls {' */api/*.api` |
| `HttpClient { … }` SAM literals the SPI flip breaks | 162 (124 in `sdk-core`) | `grep -rnE 'HttpClient \{' --include=*.kt . \| wc -l` |
| Other modules' dumps naming deleted or rewritten core types | coroutines 5, netty 4, reactor 4, virtualthreads 3, jdkhttp 3, okhttp 3, okio3 0, jackson 0 | `grep -cE 'AsyncHttpClient\|AsyncHttpPipeline\|http/pipeline/\|http/context/\|core/pipeline/\|MdcSnapshot\|RequestOptions\|client/HttpClient' <m>/api/*.api` |
| Effect of `-jvm-default=no-compatibility` | `sdk-core.api` −106 lines, `sdk-io-okio3.api` −1; 16 `$DefaultImpls` and 17 inherited bridges gone; all tests pass; aggregate line coverage 94.96 % → 95.46 % | §B.4 probe |

### 2.3 Tests

| Group | Files | Lines | Test methods |
|---|---|---|---|
| Subject is deleted code (`AsyncHttpClientTest`, the four context tests, `AsyncHttpPipelineTest`, `StagedStepsTest`, the async step tests, the recovery-layer tests, `RetryDefaultsReconciliationTest`, …) | 22 | 6,995 | 311 |
| Subject is ported code (`RetryStepTest` 2,232, `RedirectStepTest` 1,346, `InstrumentationStepTest` 1,117, `AuthStepTest` 1,035, `HttpPipelineTest` 872, …) | 17 | 8,152 | 319 |
| Surviving code's tests that use deleted or ported types (`AsyncPaginatorTest`, `LeakDetectionEndToEndTest`, `OperationParamsTest`, `HttpClientCloseTest`, `PaginatorOptionsTest`) | 5 | 1,958 | 80 |
| Subject deleted by this design beyond the approved list: `LoggableResponseBodyTest` (SD-63); the descriptor-ladder tests and `BearerTokenProviderTest`, `CredentialTest` (SD-60, SD-61); `HttpTracerTest`, `InstrumentationContextTracerTest` and the four `instrumentation/metrics` tests (SD-58, SD-69) | 16 | 2,100 | 119 |
| Other pagination tests that build a `Paginator` over an `HttpClient` (`CursorPaginationTest`, `CursorSingleReadTest`, `LazinessTest`, `LinkHeaderPaginationTest`, `PageNumberPaginationTest`, `PaginatorByPageTest`, `PaginatorCapTest`, `PaginatorCloseTest`, and the `StubHttpClient` helper) | 9 | 1,325 | 41 |
| Adapter suites (`CoroutinesTest`, `ReactorTest`, `NettyTest`, `VirtualThreadsTest`) | 4 | 1,053 | 39 |
| Subject deleted, merged or moved by the #552 work of §4.15: `AnnotationsKtTest`, `TraceIdTypeTest`, `NoopInstrumentationContextTest` (deleted, SD-100, SD-102); the two `RequestAdapterDroppedHeaderLoggingTest` files (merged, SD-105); the JDK transport's `TransportFailuresTest` (moved to core, SD-29) | 6 | 478 | 41 |
| Methods of surviving files whose subject or seam goes: `FileRequestBodyTest`'s `toByteBuffer` cases (SD-106); `FuturesTest`'s `delay` and `interruptibleFuture` cases (SD-107, SD-14); the methods that install a configuration through the global slot, in the seven files `git grep -lE 'GlobalConfiguration' -- '*/src/test/**'` lists (SD-98) | — | — | 9; 6; 20 |
| All Kotlin tests under `http/pipeline`, `pipeline`, `http/context`, `client` | — | 15,199 | `find sdk-core/src/test/kotlin/org/dexpace/sdk/core/{http/pipeline,pipeline,http/context,client} -name '*.kt' \| xargs cat \| wc -l` |
| All `sdk-core` test and test-fixture sources | 156 | 41,112 | `find sdk-core/src/test sdk-core/src/testFixtures \( -name '*.kt' -o -name '*.java' \) \| xargs cat \| wc -l` |
| Transport async tests to replace | OkHttp 8, JDK 11 | — | `@Test` bodies naming `executeAsync\|asAsync\|AsyncHttpClient` |

Test methods: `grep -cE '^\s*@(Test|ParameterizedTest)'` over each group's files; lines: `cat <files> | wc -l`. Where a
row names its files only in part, they are: in the first row, the 21 test classes under `sdk-core/src/test`'s `client`,
`http/context`, `http/pipeline[/steps]` and `pipeline` packages whose subject §7.1 deletes, plus
`pagination/StubAsyncHttpClient.kt`; in the second, the 15 under `http/pipeline[/steps]` whose subject §7.2 ports, plus
the Java helpers `JavaCallsHttpPipelineBuilderFrom.java` and `NullReturningBearerTokenProvider.java`; in the fourth,
`LoggableResponseBodyTest`, the seven `AuthDescriptor*`, `AuthRequirement*`, `AuthResolution*` and `AuthScheme` tests,
`BearerTokenProviderTest`, `CredentialTest`, `HttpTracerTest`, `InstrumentationContextTracerTest` and the four files of
`instrumentation/metrics`. In the eighth row the counts are of `@Test` methods whose body names `toByteBuffer`, whose
name names `delay` or `interruptibleFuture`, and whose body names `GlobalConfiguration`. Aggregate line coverage at
base: 94.96 % (`./gradlew koverXmlReport`, LINE counter of the root report).

### 2.4 Measured behaviour the design rests on

| # | Fact | How it was measured (§B gives the setup) |
|---|---|---|
| M1 | OkHttp's per-call `call.timeout()` also cuts the body read: a body trickled after headers failed at 1,002 ms under a 1 s timeout with `InterruptedIOException: timeout` | §B.5 |
| M2 | The JDK's `HttpRequest.timeout` bounds headers only on JDK 11.0.33 and 21.0.13: a 6-byte body trickled over 3.6 s read fully under a 1 s timeout | §B.5 |
| M3 | JDK 11.0.33: neither `sendAsync(...).cancel(true)` nor interrupting a thread in `send` aborts the exchange (the server wrote the whole response); with a 20 MiB body, the interrupted `send` left the server blocked writing for 10 s, while the same wait over `sendAsync` whose late response a `whenComplete` closes tore the exchange down. JDK 21.0.13: all three abort it | §B.5 |
| M4 | OkHttp: a cross-thread `call.cancel()` aborts a thread blocked in `execute()` after 301 ms with `SocketException: Socket closed`, interrupt flag clear; today's `classifyExecuteFailure` maps it to a retryable `NetworkException` | §B.5 |
| M5 | OkHttp 5.0.0 source: `RealCall.AsyncCall.run()` calls the same `getResponseWithInterceptorChain()` as `execute()`; `maxRequestsPerHost = 5` is enforced only for async calls; the 503 + `Retry-After: 0` follow-up in `RetryAndFollowUpInterceptor.followUpRequest` is not gated by `retryOnConnectionFailure` | read in `okhttp-jvm-5.0.0-sources.jar` |
| M6 | JMH: `me.champeau.jmh` 0.7.4 applies on Gradle 9.5.0; JMH 1.37's GC profiler reports `gc.alloc.rate.norm ≈ 0` on JDK 8u514 (1.36 works there); `failOnError` defaults to false, so a run where every benchmark threw `NoClassDefFoundError: org/slf4j/LoggerFactory` ended `BUILD SUCCESSFUL` | §B.6 |
| M7 | Allocation per call today (`gc.alloc.rate.norm`, B/op; bare transport / `HttpPipeline.of` / redirect + retry), with a fake transport that builds its `Response` per call and escape analysis on: JDK 8 with JMH 1.36: 200 / 232 / 720; JDK 11: 200 / 200 / 776; JDK 21: 264 / 208 / 760 (the empty pipeline below the bare transport: the build's bytes depend on what the JIT removes in each benchmark). SD-5's fake returns a pre-built `Response` instead (M14) | §B.6 |
| M8 | A four-frame `suspend` chain that never suspends allocates, over the bare call: JDK 21.0.13 +0 B (escape analysis removes this toy chain's frames; from the budgeted engine prototype of M14 it removed nothing on JDK 21 and 112 B on JDK 11), JDK 11.0.33 +152 to +168 B, JDK 8u514 +208 to +216 B | §B.3 |
| M9 | Three API shapes of the approved design do not compile on Kotlin 2.4.0 (§3, rows 1–3); every shape in §6 compiles and is callable from Java 8 | §B.1, §B.2 |
| M10 | With CI's JDK 21 daemon detekt does not crash on the non-8 modules; re-enabled, it reports 71 findings in `sdk-transport-jdkhttp` | `./gradlew :sdk-transport-jdkhttp:detekt` with the module's skip removed, on a clone |
| M11 | A Java-8-compiled test class runs on a virtual thread through an extra `Test` task with a JDK 21 `javaLauncher` | §B.7 |
| M12 | `sdk-shrink-test` exercises only `HttpClient.execute(request)`, serde and `Io.installProvider`: no pipeline, no async, no `ServiceLoader`. `:sdk-shrink-test:r8Run` could not run where this was checked (Google's Maven repository unreachable) | read; build log |
| M13 | Host spellings: of every code point above U+007F, Kotlin `Char.equals(ignoreCase = true)` matches exactly U+0130, U+0131, U+017F and U+212A to an ASCII letter, and `lowercase()` maps only U+212A to ASCII (JDK 8u514, 11.0.33, 21.0.13). OkHttp 5.0.0 canonicalises `ſey`/`Key` (U+017F/U+212A) to the matching ASCII host, but `ıbm.example` (U+0131) and `İbm.example` (U+0130) to `xn--bm-gpa.example` and `xn--ibm-8dc.example`, other domains that `equals(ignoreCase = true)` calls `ibm.example`; `java.net.IDN.toASCII` maps `straße.example` to `strasse.example` where OkHttp gives `xn--strae-oqa.example`; `java.net.URI` parses no host from any of them (the JDK transport cannot send them). At `a204323`, `DefaultRedirectStep` + `KeyCredentialAuthStep` with an `X-Api-Key` credential followed a 302 from `https://ibm.example` to `https://ıbm.example` and stamped `X-Api-Key: secret` on it | §B.8 |
| M14 | Allocation per call (B/op) with a fake transport returning a pre-built `Response`, escape analysis off, identical on JDK 11.0.33 and 21.0.13 but where noted. At `a204323`: bare 0, `HttpPipeline.of` 0, with a 30 s `timeout` 0, one `HttpStep` 48, redirect + retry 616 (JDK 11) / 624 (JDK 21), `toAsync(Runnable::run)` 112. Prototypes of the new sync path, one hook / redirect + retry: as §6.2 first described it (a frame per stage, a per-call `ReentrantLock` and region list, origin strings) 896 / 952; the same frames over the budgeted per-call state 416 / 472; as §6.2.3 budgets it 160 / 272. With escape analysis on: base 48 / 576 (JDK 11) and 48 / 552 (JDK 21); budgeted 48 / 272 (JDK 11) and 160 / 272 (JDK 21); a `Response` built per call measured 240 B (JDK 11) where M7's benchmark class measured 200 B | §B.11 |
| M15 | Authorities two parsers split differently. `URL(URL("https://api.example/v1/items?page=1"), "https://evil.example\\@api.example/v1/items?page=2")` reads host `api.example`, userinfo `evil.example\` on JDK 8u514, 11.0.33 and 17.0.21 (21.0.13 throws `MalformedURLException: Illegal character found in user-info: '\'`), while OkHttp 5.0.0's `HttpUrl.get` of its `toExternalForm()` reads host `evil.example` and `URI` rejects it. At `a204323` on JDK 11.0.33, a `Paginator` over `KeyCredentialAuthStep` (`X-Api-Key`) and a BYO `OkHttpTransport`, page 1 on HTTPS server A linking `rel="next"` to `https://127.0.0.1:<B>\@localhost:<A>/p2`, whose `URL` host and port are A's: server B received the page request with `X-Api-Key: secret-key`; through the JDK transport the walk failed with `URISyntaxException`. A two-`@` authority (`https://bob@corp.example:S3CR3T@api.example/p`, resolved through `URI.resolve`): `URI.userInfo`, `URL.userInfo` null, `URL.host` empty, OkHttp's host `api.example` and password `S3CR3T` (JDK 8u514, 21.0.13). `URI.resolve` of `https:evil.example/p` gives a `URL` with an empty host and no authority, which OkHttp sends to `evil.example`, so two such URLs compare equal by (scheme, host, port). SD-40's rule as written, applied to 65 hostile spellings (backslashes, `%40`, one and two `@`, IPv6 literals with and without a zone id, upper-case schemes, explicit default ports, `http://host:443`, trailing dots, an empty port, sub-delimiters, non-ASCII letters and whitespace in the host, no authority) resolved against six trust roots: on JDK 8u514, 11.0.33, 17.0.21 and 21.0.13, every spelling it judged same-origin as a root reached that root's scheme, host and port through OkHttp and `java.net.URI`, or was refused by them; `a204323`'s `CrossOriginRedirectMarker` comparison judged five same-origin that OkHttp sends to `evil.example`, each a `\` spelling (none on 21.0.13). A prototype of §10.5's URL corpus (1,149 rows over its seven roots, OkHttp 5.0.0, the same four JDKs), holding SD-40, SD-41 and SD-70 as written, failed no row, each spelling resolved by `URL(root, spelling)` and again, for the 493 rows `URI.resolve` accepts, by it, which takes an absolute spelling as written; its plants failed, on the first resolution: the authority scan dropped, 21 `\` rows of (a) on 8, 11 and 17 and none on 21; dropped and the host folded by `equals(ignoreCase = true)` (`String.equalsIgnoreCase`'s per-character rule), 8 more on all four (four U+0130, four U+0131), or by `IDN.toASCII`, 1 more (`ß`); userinfo read from `URL.userInfo`, 25 two-`@` rows of (b), and in the redactor 21 of (c); the sentinel on an empty `URL.host`, 25 two-`@` rows of (d); a scheme-relative header value's authority masked as written, 6 `///u:…` rows of (c), whose userinfo OkHttp reads once the value is resolved against the root; either fold with the scan kept, and any number of `@` accepted, none, since the scan refuses every non-ASCII authority and `URL` reads an empty host for one with two `@` on all four JDKs. With (d) comparing the scheme, host and port alone, a redactor writing `/` for every path failed no row; with the path compared too, the rules as written still failed none and that redactor failed 1,101 rows of (d) on 8, 11 and 17 and 960 on 21 | §B.13 |
| M16 | Exception messages quoting the request URL, at `a204323` on JDK 11.0.33 and 21.0.13: the JDK transport throws `URISyntaxException: Illegal character in query at index 30: https://localhost:1/search?q=a b&api_key=planted` for a URL `java.net.URL` accepts, and `IllegalArgumentException: unsupported URI https://ıbm.example/x?api_key=planted` (likewise for a two-`@` authority), whole query included; OkHttp's failures for the same inputs quote only a host (`Invalid URL host: "exa mple.com"`) or a port (`Invalid URL port: "99999"`) or name none | §B.14 |
| M17 | OkHttp 5.0.0's `RetryAndFollowUpInterceptor.followUpRequest` hands every 407 on a route through an HTTP proxy to `proxyAuthenticator`, an origin's 407 inside an HTTPS tunnel included. At `a204323` on JDK 11.0.33, 17.0.21 and 21.0.13, `OkHttpTransport.builder().proxy(ProxyOptions(HTTP, …, "proxy-user", "proxy-password"))` through a `mockwebserver3` proxy whose origin answers 407 inside the TLS tunnel: the origin's second request carried `Proxy-Authorization: Basic` with the proxy credentials. An authenticator answering only a 407 to a `CONNECT` or on a route with `requiresTunnel()` false sent them on the `CONNECT` alone and returned the origin's 407. The JDK transport's `ProxyAuthenticator` put none on the origin's re-sent request: a JDK client asks its authenticator about that 407 as `RequestorType.PROXY` with the proxy's host and port, then re-sends once inside the tunnel without `Proxy-Authorization` and returns the re-sent request's 200, with the JDK's default `jdk.http.auth.tunneling.disabledSchemes` and with it cleared; a POST with a 13-byte one-shot `InputStream` body reached the origin twice, whole each time (11.0.33, 17.0.21, 21.0.13). A caller-set `Proxy-Authorization` on the request, no proxy credentials configured: OkHttp (managed and BYO) sent it on the in-tunnel request and not on the `CONNECT`; the JDK client (managed and BYO) sent it on the `CONNECT` with that property cleared and on neither under its default `Basic`. A caller-set `Proxy-Authorization: Bearer …` on each route (11.0.33 and 21.0.13, both settings): OkHttp, managed and BYO, sent it to the origin on a direct `http` and `https` request and inside the tunnel, and to a plain HTTP proxy; the JDK client, managed and BYO, sent it to no origin, and on the `CONNECT` and to the plain proxy, and sent it to no origin on a direct request with `jdk.httpclient.allowRestrictedHeaders=proxy-authorization` too; a BYO OkHttp client whose last network interceptor removes it from a request whose route tunnels (`requiresTunnel()`) sent it to the origin on a direct `http` and `https` request (HTTP/1.1 and HTTP/2) and to the plain proxy, and not inside the tunnel, the interceptor never seeing the `CONNECT`; with that interceptor, a `proxyAuthenticator` answering every 407 re-sent the request after the origin's in-tunnel 407 without the credentials | §B.15 |
| M18 | A JDK client's `authenticator()`, JDK 11.0.33, 17.0.21 and 21.0.13: one answering every request, given a host's 401 with `WWW-Authenticate: Basic`, makes the client re-send to that host with `Authorization: Basic` and return the 200 (the SDK sees one exchange); one answering only `RequestorType.PROXY` makes the same 401 fail with `IOException: No credentials provided` (a `NetworkException` at `a204323`). On 17.0.21 and 21.0.13 a client with any authenticator, the managed `JdkHttpTransport.builder().proxy(…)` with proxy credentials included, sends no `Authorization` header although the request carries one (11.0.33 sends it). That managed builder, under the JDK's default `jdk.http.auth.tunneling.disabledSchemes=Basic`, against an HTTPS-tunnelling proxy answering the `CONNECT` with 407 `Proxy-Authenticate: Basic`: no credentials sent, and the call failed with `NullPointerException: body(...) must not be null` at `ResponseAdapter.adapt(ResponseAdapter.kt:65)` (11.0.33, 17.0.21, 21.0.13; with the property cleared the `CONNECT` is re-sent with the credentials and the call succeeds). The same exception follows every `CONNECT` 407 the client does not answer, under either setting, the managed builder without credentials and a BYO client without an authenticator included (11.0.33, 21.0.13): `java.net.http` itself returns that 407 with `body()` null and `Proxy-Authenticate` kept, while OkHttp's managed builder, with or without credentials, fails it with `NetworkException: Failed to authenticate with proxy`; a plain HTTP proxy's 407 reaches both transports as a response with a body | §B.16 |
| M19 | `UrlRedactor` at `a204323` (JDK 8u514 and 21.0.13) returns the planted secret for `redact(URL("https://bob@corp.com:S3CR3T@api.example/v1/items"))` (#230), `…?api-version=1;sig=S3CR3T` (#313) and `redactUrlValue("wss://u:S3CR3T@h/x")` (#515), and so it does for `redactUrlValue("//u:S3CR3T@h.example/x")` (#230's second path) and for `redact(URL("https:/u:S3CR3T@h.example/x"))`, a URL with no authority (likewise `https:u:…` and `https:///u:…`) whose `toExternalForm()` OkHttp 5.0.0 reads as user `u`, password `S3CR3T`, host `h.example`; sent as `http:/u:S3CR3T@localhost:<port>/p`, OkHttp reached the server with no `S3CR3T` on the wire and the JDK transport threw `IllegalArgumentException: unsupported URI http:/u:S3CR3T@localhost:…` (11.0.33, 21.0.13); a bare `?S3CR3T` and `#S3CR3T` are kept, as OBS-12 and OBS-13 have it | §B.17 |
| M20 | With escape analysis off, C2's string-concatenation optimisation still removes allocations, so the count moves with what C2 has compiled when measurement starts: at `a204323`, redirect + retry measured 624 B after 3 × 1 s of warm-up and 627 B and 652 B in two runs after 1 × 200 ms (JDK 21.0.13). With `-XX:-OptimizeStringConcat` added it measured 680 B (JDK 11.0.33: 672 B) after either warm-up, the other base scenarios as M14, a `Response` built per call 296 B (JDK 11.0.33: 272 B), and 15 benchmarks (§B.11's base scenarios and budgeted prototype, and §B.18's six prototypes) agreed within 0.01 B between 1 × 200 ms of warm-up with 2 × 200 ms of measurement and 3 × 1 s of each, which took 15.7 s and 96.7 s for the 15 on one launcher | §B.18 |
| M22 | Under M20's flags (JDK 11.0.33 and 21.0.13 alike but where noted), §6.2.3's budgeted prototype with a `Call` holding every field §5.2 names, the suspended leaf and the fork owner (SD-51) included, its hook field swapped by compare-and-set (empty, one hook, a copy-on-write array, a shared marker) and its region field entered and left by compare-and-set, over a transport stage that calls `checkBeforeSend`, reads `remaining()` and registers one `onAbort` hook per attempt, as both reference transports do: one hook 176 B, redirect + retry 288 B, and the gate's `async` (the empty pipeline's `sendAsync` on a direct executor, the `CallFuture` also the coroutine's completion, driver and first task, and the MDC propagator capturing nothing) 200 B; a transport registering a second `onAbort` hook per attempt, 200 B and 312 B; the hooks in a list created at the first hook, 256 B; the delivered response rebuilt around a wrapping body that carries the abort handle, 608 B (576 B on JDK 11) for one hook; fast path 1 with SD-40's authority scan, 0 B, as the bare transport. An exact count by class (JDK 21.0.13, Epsilon GC, class histograms 1,000,000 calls apart): `Call` 104 B, the shell's continuation 40 B, the sync driver 16 B and the coroutine start's wrapper 16 B, summing to JMH's 176 B; with a second hook, a `Runnable[]` of 24 B more. JMH's JFR profiler, given the same call with a `Call` lacking the last two fields (168 B by both counts), put 140 B of it on the continuation and 17 B on the 96 B `Call` | §B.18 |
| M23 | Under M20's flags (JDK 11.0.33 and 21.0.13 alike), M22's prototype with a sync driver able to park, holding the owner thread and a one-slot mailbox that also takes the result: 24 B where M22's held only the result (16 B), so 8 B more on each sync call (one hook 184 B, redirect + retry 296 B). Over a fake whose `executeAsync` stage is not complete when the engine registers its callback (the stage, 24 B, is the transport's own and left out below), a suspension adds 96 B: the leaf 32 B, which is the callback, the compare-and-set state and the task the driver hands its resumption to, and what `CompletableFuture.whenComplete` allocates, a 40 B completion node and the 24 B stage it returns; a deadline timer the stage beats (a task holding the leaf, scheduled 30 s out on a `ScheduledThreadPoolExecutor` with `setRemoveOnCancelPolicy(true)`, then cleared and cancelled) adds 113 B more. So one hook 280 B and redirect + retry 392 B (sync), and `sendAsync` on a direct executor 296 B over the empty pipeline or one hook (320 B with a separate 24 B task per resumption) and 408 B over redirect + retry. At `a204323`, over the same fake, `AsyncHttpPipeline.of` added nothing to the transport's future, one `AsyncHttpStep` 48 B and `DefaultAsyncRetryStep` 352 B; a `CompletableFuture.get` that blocks, which `JdkHttpTransport.execute` reaches through `HttpClient.send`, allocates a 48 B `Signaller`. The suspended calls counted exactly by class as M22's | §B.18 |
| M24 | Under M20's flags (JDK 11.0.33 and 21.0.13 alike), M23's prototype over the blocking fake: one interceptor passing the request on, with SD-24's `Chain` (32 B) and, per `proceed`, a nested sync driver (24 B) and the nested coroutine's start (16 B), 256 B when `descend` calls it and 312 B when its position also takes a frame (56 B), against 184 B for one hook and 48 B for one `HttpStep` at `a204323`; a pipeline with one hook used through `asTransport()` as the transport of another with one hook, its call bound to the outer call (SD-45) and registered in the outer call's region table (SD-27), 536 B, of which the table its registration creates (its lock, thread list and registration list) is 168 B, 552 B with an `onAbort` hook holding the nested response (SD-45's holds the nested call: one reference either way) registered on the outer call once the nested call returned it, and 384 B with the nested call registered instead as an `onAbort` hook of the outer attempt (SD-27's *Rejected*), against 96 B for two `a204323` pipelines of one `HttpStep` each, one the other's `HttpClient` | §B.18 |

### 2.5 Consumer × mechanism matrix

Rows are every consumer the redesign reaches; columns the mechanisms it touches. A cell names what decided its
behaviour: **C** code at `a204323` read, **A** approved design section, **S** `docs/product-spec.md` rows, **P** a probe
of §2.4, **K** a decision recorded on a closed issue (#9, #17, #42, #44, #63) or on closed pull request #150. **U**
marks a cell not read or not runnable here, named with the reason. "—" means the mechanism does not reach the consumer.

| Consumer | Ordering, `requires` | Slots | Trust, secret check | Cancellation | Deadline | Context | Events | Body ownership | Side requests | Fork | Derived pipelines |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Blocking caller of `send` | A §7.1 | C, A §8, K #17/#42/#44 | C (#228), A §7.5, K #9 | C (interrupt convention) | C (`RequestOptions` KDoc), P M1–M2 | A §7.4 | A §9 | C, S REDIR-22 | A §7.4 | A §7.4 | A §7.1 |
| `sendAsync` caller | A | A | A | C (`InterruptibleFuture`), P M3 | A | C (`MdcSnapshot`) | A | S SEAM-30 | A | A | A |
| Coroutines adapter | — | — | — | C, kotlinx `await()` source (`cancel(false)`) | — | C (`MDCContext`) | — | C (late-response handoff) | — | — | — |
| Reactor adapter | — | — | — | C (`Mono.fromFuture`) | — | C; **U** Reactor `Context` mapping (no key convention exists; SD-82) | — | C (#324) | — | — | — |
| Netty adapter | — | — | — | C | — | C | — | C | — | — | — |
| `Paginator` | — | — | C (`LinkHeaderPaginationStrategy`), #268 | — | C (options per page) | — | — | C (`PageWalker`) | — | — | — |
| `AsyncPaginator` | — | — | as above | C (#237) | C | — | — | C (#414) | — | — | — |
| SSE stream and reader | — | — | — | C | — | — | — | C (`SseStream`, `LeakDetector`) | — | — | — |
| SSE `Flow` / `Flux` | — | — | — | C (#324) | — | — | — | C | — | — | — |
| `sdk-example` | C | C | C (HTTPS via okhttp-tls) | — | — | — | — | C | — | — | — |
| `sdk-shrink-test` (R8) | **U** (R8 not runnable here, M12) | **U** | — | — | — | — | — | — | — | — | — |
| Generated services (`docs/codegen/*`) | — | — | — | — | C (`RequestOptions` trailing argument) | — | — | — | — | — | — |
| Third-party Java plugin | P M9, A §10.3 | A | A | A | A | A | A | A | A | A | A |
| Third-party Kotlin plugin | P M9 | A | A | A | A | A | A | A | A | A | A |
| OkHttp transport | — | — | P M5 (BYO redirects) | P M4 | P M1 | — | A §9 | C | — | — | — |
| JDK transport | — | — | C (`followRedirects`) | P M3 | P M2 | — | — | C (`AsyncResponseBridge`) | — | — | — |
| Third-party or BYO transport | — | — | C (#159) | S SEAM-13 | S TRANSPORT-5 | — | — | S TRANSPORT-25 | — | — | — |

Documents read for verdicts on the idea (rule `sweep-consumers-before-recommending`): `docs/refs-comparison.md`,
`docs/openai-java-deep-dive.md`, `docs/pipelines.md`, `docs/architecture.md`,
`docs/http-body-logging-and-concurrency.md`; the verdicts this design overturns are listed in §9.3.

---

## 3. Changes to the approved design

| # | Approved design § | What it says | What this design does instead | Evidence |
|---|---|---|---|---|
| 1 | §6.1 | `HttpPipeline.sendAsync(request, options = EMPTY, executor: Executor? = null)` beside `Sender.sendAsync(request, options, executor: Executor)` | `Sender` carries default-method overloads `sendAsync(request)`, `sendAsync(request, options)` (uses `executor()`), `sendAsync(request, options, executor)`; `HttpPipeline` overrides only the last and `executor()` (SD-14) | Kotlin 2.4.0: "accidental override: The following declarations have the same JVM signature" (§B.2) |
| 2 | §6.2 | `Order` companion `@JvmStatic before/after` plus instance `before/after` | Static `Order.before/after`, instance `andBefore/andAfter` (SD-37) | "platform declaration clash" ×4 (§B.2) |
| 3 | §10.1 | `suspend fun Sender.send(...)` in the coroutines adapter | `suspend fun Sender.sendAwait(...)` (SD-80) | "this extension is shadowed by a member", fatal under `allWarningsAsErrors`; a call compiles to the blocking member (§B.2) |
| 4 | §6.2, §7.3 | "Response helpers stay on `Response`: `buffered(maxBytes)` … `peek(maxBytes)`" | Neither exists at `a204323` or `941cb74`; both are new public API in `ResponseExtensions`, `buffered` failing rather than truncating past its cap (SD-28) | `git grep -nE 'fun [A-Za-z.<>]*\b(buffered\|peek)\(' a204323 -- sdk-core/src/main` finds only `BufferedSource.peek()` and a private parser `peek()` |
| 5 | §7.4 | Transports bound time to headers by `call.remaining()`; body reads keep idle timeouts | OkHttp cannot use `call.timeout()` (it cuts the body); it arms an `okio.AsyncTimeout` per attempt, entered before `execute()` and exited when headers return (SD-30) | M1, M5 |
| 6 | §7.4, §6.2 `onAbort` | Cancelling fires the transport's native abort | On JDK 11–15 there is no per-exchange abort: the call ends at once, the exchange runs on, and its response is closed on arrival; the JDK transport cancels the native future only on JDK 16+ (SD-32) | M3; #243 |
| 7 | §7.2 threads table | "OkHttp transport: one OkHttp thread for the transport call" | One *engine-executor* thread blocked in `execute()` until headers; OkHttp's dispatcher threads are unused. The corrected table is §6.2.6 | M5 |
| 8 | §5.1 vs §7.5 | §5.1: the secret check strips secrets "bound for untrusted origins **or plaintext URLs**"; §7.5 and §17: plaintext unchanged, the check handles only untrusted origins | §7.5 and §17 hold; §5.1's "or plaintext URLs" is dropped. Auth throws on `http` only for trusted origins and skips untrusted ones (SD-43) | the decision log (§17) records "plaintext handling unchanged"; closed #9 |
| 9 | §12 | "Roughly 4,400 raw lines of main code before additions" | 5,611 raw lines in 44 `sdk-core` files, plus 208 in `sdk-async-virtualthreads` and 147 in OkHttp's async path | §2.1 |
| 10 | §1, §12 (#446) | The six pillar bases exist "only" for `final override val stage` | `AuthStep` and `AsyncAuthStep` carry the HTTPS rule (AUTH-28), the cross-origin handling and the challenge replay (gated on replayability only in the sync base, `AuthStep.kt:115`); that logic moves into the Auth slot (SD-56) | `grep -rn "final override val stage" core` → 6; read |
| 11 | §9, §12 | "`DefaultInstrumentationStep`'s metric code is removed" | Since `941cb74` the metric code lives mainly in the shared internal `InstrumentationEmitter` (#144); it is deleted with the steps, and the metrics SPI package goes too (SD-69) — the SPI's deletion **needs maintainer confirmation** | `git diff --stat 941cb74 a204323 -- sdk-core/src/main` |
| 12 | §11, §6.1 | SEAM-18 "survives as 'async needs a caller-supplied executor, never a shared default pool'" | SEAM-18 forbids a shared *fork/join-style* pool for blocking work; the coroutines and Reactor adapters' defaults (`Dispatchers.IO`, `boundedElastic()`) are shared pools designated for blocking work. SEAM-18 is amended to "core has no default executor; adapters may default to their library's blocking-designated elastic pool, never a fork/join or event-loop pool" (SD-79) | SEAM-18 text; approved design §10.1 |
| 13 | §7.5 (gap) | Trusted origins come from the request passed to `send()` | Transport-native redirects bypass the Redirect slot and the secret check: OkHttp's default `followRedirects = true` on a BYO client, both builders' `followRedirects(true)`. The builders lose the option; an OkHttp BYO client is derived with redirects, connection retries and its origin `authenticator` off (OkHttp asks it on every 401, an untrusted host's included); a JDK BYO client that follows redirects is rejected at `create()`; the managed builder's OkHttp `proxyAuthenticator` answers only the proxy's 407, since OkHttp also hands it an origin's 407 from inside an HTTPS tunnel, and a BYO client's stays the caller's, its KDoc showing that check (SD-31) — **needs maintainer confirmation** (#159 recorded "keeping every option for now") | M5; M17; `OkHttpTransport.kt:373` "used verbatim"; OkHttp 5.0.0 `RetryAndFollowUpInterceptor.followUpRequest` |
| 14 | §7.5 (gap) | as row 13 | A paginator's next page is a fresh `send()`, so a server-supplied `Link` origin would become trusted and Auth would stamp it (#268). Paginators send every page with the first page's origin as the call's trust anchor (SD-44) | #268; `LinkHeaderPaginationStrategy` follows absolute targets |
| 15 | §6.1 `asTransport()`, §7.4 side pipeline (gaps) | as row 13 | A nested pipeline inherits the outer call's trusted set rather than trusting the request it receives (SD-45); a side call inherits its parent call's trusted set, a side request carrying a registered secret to an untrusted origin throws before sending, its Logging is capped at HEADERS whatever the options, and its Redirect re-sends no body to an untrusted origin (SD-52) — the side call's trust rule **needs maintainer confirmation** | the inner pipeline otherwise trusts a redirect target the outer Redirect followed; a side request trusted as its own root carries whatever a handler copies into it, `response.request`'s stamped credentials included, to any host |
| 16 | §7.5, §8 Auth (gap) | Secrets are header names; Auth places API keys in "header, query or cookie" | The secret registry also holds query-parameter names (`secretQueryParameter`, `Authenticator.secretQueryParameters`); and Redirect builds each hop from the request it sent downstream, never from `response.request`, so nothing an ATTEMPT handler or Auth added is carried to the next hop (SD-41, SD-42) | #228 root cause: `DefaultRedirectStep.kt:200` builds the hop from `response.request` |
| 17 | §10.2 (CI), #525 | "A CI job that fails …", "runs on PRs that touch `sdk-core` or the transports" | A Gradle task under `check` in the one `build` job, always on (SD-7) | `CLAUDE.md` "Repository rules": one job, checks as tasks `check` runs or steps |
| 18 | §14.0 | A throwaway engine spike before the build | The spike's questions are answered by the foundation slice against the margin and fallback rule fixed here (SD-3) — **needs maintainer confirmation** | the one-PR mandate (#552); M8 fixes the margin's order of magnitude |
| 19 | §10.2 | Allocation gate on "today's equivalent plus the small fixed margin" | Margin 160 B per call per scenario, gated on JDK 21 with escape analysis and C2's string-concatenation optimisation off; the empty pipeline ≤ bare transport + 8 B, and Logging at NONE, an idle `Monitor` and an already-complete transport stage each ≤ `redirectRetry` + 8 B, and the event path with an idle `Monitor` ≤ the event path + 8 B (SD-5, SD-6, SD-8); §6.2.3 budgets the engine's per-call objects to fit, but a call suspended on a non-blocking transport's stage, one through an interceptor and one through a nested pipeline can exceed today's equivalent by more (SD-6); latency is measured apart, with the JVM's defaults — margin value and those excesses **need maintainer confirmation** | M6, M7, M8, M14, M20, M22, M23, M24 |
| 20 | §10.1 | Reactor: "subscriber `Context` mapped through propagators" | Not mapped in this PR; the adapter captures thread-bound context on the subscribing thread (SD-82) — **needs maintainer confirmation** | no key → thread-local convention exists without a third-party library (NFR-2) |
| 21 | §10.3 | Published `sdk-plugin-testing` | Built, unpublished; holds the plugin contract and the transport conformance contract; #547 stays open for publication (SD-77) | approved §10.3 makes #457 a prerequisite; #457 open |
| 22 | §9 | `Monitor` per-thread drop flag vs §7.4 "No per-thread 'current call' state exists anywhere" | Both hold: the rule is about call state; `Monitor`'s re-entrancy flag is plugin-owned delivery state (SD-71) | — |
| 23 | §7.4 waits | Without a scheduler, waits block the engine thread | Also: in sync mode the caller's parked thread enforces deadlines by a timed park, so no scheduler is needed there; in async mode an awaited non-transport stage with a deadline and no scheduler is awaited blocking (SD-21) | the async engine otherwise has nothing to wake it at the deadline |
| 24 | §10.2 rule 1 | One fast path: no handlers, slots or timeouts → `Call.NONE` | A second fast path: no handlers and no slots but a timeout or an event sink → the transport is called directly with a real `Call`, no engine coroutine (SD-18) | keeps the timeout scenario inside the margin (M8) |
| 25 | §8 Retry | Retry "never waits past … its `maxWait`" (default unstated) | `maxWait` defaults to 60 s, distinct from the 8 s backoff cap `maxDelay` (SD-54) | §16 left calibration to the builder |
| 26 | §6.2 `install(builder)` | Plugins configure slots; "only built-in plugins configure slots" (mechanism unstated) | Slot configuration is `@JvmSynthetic internal` on the builder; ids starting `dexpace.` are reserved for the SDK's own plugin classes; a plugin's `install()` receives a per-install scope on which application-only builder methods always throw and every method throws once `install()` returns (SD-35, SD-36) | anti-goal 1 (a plugin must not widen trust) |
| 27 | §6.1 `trustOrigin(origin: URL)` | `java.net.URL` | `trustOrigin(origin: String)`, parsed to scheme, host and port, compared with ASCII-only case folding and no IDNA, and never trusted when its authority holds a character outside RFC 3986's, such as the `\` OkHttp ends an authority at and `java.net.URL` keeps (SD-40) | JDK `URL.equals` contract; M13; M15 |
| 28 | §10.1 virtual threads | Covered by "the adapter contract" | Unchanged, plus: the contract runs on a virtual thread through a JDK 21 `Test` task (M11) | — |
| 29 | §12 hedge | SSE parser "becomes push-based"; #549 implies a public parser | The push parser is `internal`; the blocking reader, `Flow` and `Flux` are built on it; making it public is additive when a non-blocking body lands (SD-83) | `no-declaration-without-a-production-caller` |
| 30 | §6.2 `Call` waits, §6.1 `attemptTimeout` | A wait's timeout → `DeadlineExceededException`, never retried; the attempt deadline's lifetime unstated | The attempt deadline is in force only from an attempt's start to its headers; a bound it alone ends (a wait, the before-send check, a suspended leaf, a transport timeout) raises a retryable `NetworkException`, and only the call deadline raises `DeadlineExceededException`; Retry judges a wait against the call deadline (SD-21, SD-50) | otherwise an attempt timeout ends a call with time left, and a `Retry-After` shorter than the call's remaining time is refused (SD-21's deciding inputs); approved design §7.4 makes only a deadline-aborted *call* terminal |
| 31 | §6.1, §6.2 (SPI and builder names), §14 step 1 | The transport SPI is `HttpClient`; the builder is the top-level `HttpPipelineBuilder`; transports implement the new SPI beside the old one | The SPI is `HttpTransport` and the builder `HttpPipeline.Builder` (SD-101, SD-103); the transports implement `HttpTransport` beside the old `HttpClient` until S9, as §14 step 1 says | `java.net.http.HttpClient` clash (#458); #469's `X.Builder` rule; approved §16 leaves names to the build |
| 32 | §2 (scope), §12 | The redesign plus #552's folds; #467, #468, #469, #470 and others "partly adopted" | All of #552's open sub-issues, each part waiting on an open decision named (§1.1, §4.15) | the request for this work |
| 33 | §6.2 propagators | `Restorer.restore(): AutoCloseable` | `Restorer.restore(): ContextScope`, a `fun interface ContextScope : AutoCloseable { override fun close() }` (SD-47) | a Java try-with-resources over `AutoCloseable` must catch `Exception` (§B.1); `TracingScope` and `Subscription` already take this shape |
| 34 | §6.2 handlers | `FailureHandler.onFailure(error, call): IOException`, no `@Throws` | `FailureHook.onFailure` declares `@Throws(IOException::class)` (SD-75) | PLUG-16 lets a hook replace the error by throwing; without `@Throws` a Java lambda that throws `IOException` does not compile (§B.1) |
| 35 | §6.1 `Call.context` | `run { }` restores the call's context, e.g. in body wrappers | `CapturedContext.restore(): ContextScope`, closed by try-with-resources or `use` (SD-47) — **needs maintainer confirmation** | a Java `Runnable` lambda doing body I/O fails "unreported exception IOException"; Kotlin's `call.context.run { 42 }` binds to the member and yields `Unit` (§B.1) |
| 36 | §10.1 adapters | `Sender.events(request)` returns the SSE `Flow` (and the Reactor `Flux`) | `Sender.serverSentEvents(request)` in both adapters (SD-80) — **needs maintainer confirmation** | "events" names the pipeline event system (`http.pipeline.events`, `CoreEvents`, EVT-*); `ServerSentEvent`, `readServerSentEvents` at `a204323` |
| 37 | §6.2 `HttpClient` (the transport) | Four members: two `execute`, `executeAsync`, `close` | A fifth, `canSend(url)`, defaulting to `true`, which Redirect and the paginator ask before following a link, so a link the transport would refuse is returned unfollowed or ends the walk instead of ending the call (SD-29, SD-59) | OkHttp sends to `http://my_host/`, which the JDK client refuses with `IllegalArgumentException`, and refuses `http://[fe80::1%25lo]/`, which the JDK client tries to reach (probed at `a204323` over both transports, SD-59) |

---

## 4. Decisions

Each decision is stated as made. *Rejected* names the alternatives and why in one line; *Evidence* names the measured
fact, requirement, rule or issue it rests on. A decision that orders, selects or ranks gives a total key with its
tie-break and an input on which its two most natural readings differ (the *deciding input*).

### 4.1 Process, scope and build sequence

**SD-1 — One pull request, built in ten slices, each reviewed when built.** The slices, in order (‖ = may be built in
parallel after its predecessor):

| Slice | Content | Closes or advances |
|---|---|---|
| S1 Baseline | `sdk-benchmarks` over `a204323`'s API, baseline file, `verifyAllocations` under `check` (SD-5–SD-8) | #525 |
| S2 Build-wide shape | `-jvm-default=no-compatibility` root-wide (SD-74); the internal tier, the dissolved `util` and `generics` packages, the `X.Builder` names and the other API-shape changes of surviving types (SD-99–SD-101), with S1's benchmark sources updated to them (the baseline values unchanged); `apiDump` | #546 (flag), #469, #396, #418, #470 (part) |
| S3 Old runtime aside | Mechanical move of `http.pipeline` and `http.pipeline.steps` to `http.pipeline.legacy[.steps]`, imports updated, no behaviour change (SD-11) | — |
| S4 Foundation | `RequestOptions` v2 with its `Configuration` methods (SD-98), `AttributeKey`, `Call`, `Chain`, `Sender`, `HttpTransport` (SD-103), the engine and both drivers, the plan, ordering, `build()` validation, `describe()`, slot framework, response ownership, trusted origins and the secret check, propagators, waits, fork, side-pipeline mechanism, the event API and every core event definition, `DeadlineExceededException`, `TransportFailures`, `Response.buffered/peek`; the gate's `bare`, `empty`, `oneHook`, `timeout` and `async` ported to the new API (SD-5) | #527, #528, #530, #531, #532, #533, #543, #443–#447, #471, #291, #526 (answered) |
| S5 ‖ Transports | SPI v2 on both transports, watchdog, BYO enforcement, the JDK body read timeout, the shared transport helpers, `HttpTransportContract` on both transports and on JDK 21 (SD-103–SD-105, §10.3) | #529, #394, #401, #243, #397, #221, #390, #392, #455 (part), #458 |
| S6 ‖ Built-ins | Redirect ‖ Retry ‖ Auth ‖ Logging ‖ Idempotency, UserAgent, SetDate, ThrowOnHttpError; then the side pipeline's composition and the no-thread-held test; the gate's plugin scenarios ported or written (SD-5) | #534–#538 and their folds; #448, #460, #463 (part) |
| S7 Event consumers | `Monitor`, metrics removal, `HttpTracer` removal, the trace types Java can implement and `sdk-instrumentation-otel` (SD-102), `Tracer`'s `startSpan(name)` overload (SD-75); the gate's two `Monitor` scenarios (SD-5) | #544, #545, #365, #366, #468, #264, #376 |
| S8 Consumers | Paginators ‖ push SSE parser ‖ adapters (virtual-threads module deleted) ‖ example and shrink test ‖ `HttpPluginContract` | #539, #540, #541, #547 (built), #549 and their folds, #442; #459 (part) |
| S9 Delete | Legacy packages, recovery layer, `http.context`, `AsyncHttpClient`, the old `HttpClient`, `tags`, the auth families of SD-60/SD-61, the `Configuration` keys and slot (SD-98), `FileRequestBody.toByteBuffer` (SD-106), `InstrumentationContext` and the trace value types (SD-102), `HttpExceptionFactory`'s `SC_*` ints and `isErrorStatus` (SD-68), the fixes of SD-107, keep rules; final `apiDump` | #542, #472, #374, #467, #339, #346, #347, #353, #420, #476, #479, #453 (part) |
| S10 Docs | Docs and `CLAUDE.md`/skills sweep finished (spec sections land with their slices, SD-2) | #548 |

Each slice is reviewed by `java-sdk-reviewing-prs` over its own diff when built; S4 is reviewed before S5 starts; the
pull request's own review reads the whole change. *Rejected:* several pull requests (the mandate is one; #552 section 4
records "do these inside the named issue"); one unsliced build (no reviewable foundation). *Evidence:*
`.claude/skills/java-sdk-planning-work/references/large-changes.md#review-each-slice-as-it-lands`; the event API moves
into S4 because the built-ins raise events as they are written.

**SD-2 — Every slice commit is green for what it touches.** Each commit passes `./gradlew :<module>:check` for every
module it touches (`apiCheck` with an intentional `apiDump`, ktlint, detekt, tests), and the root `:koverVerify`; a
commit touching `sdk-core`'s main code or `sdk-benchmarks` also runs `:sdk-benchmarks:verifyAllocations`, which no
other module's `check` reaches (the gate depends on `sdk-core`, not the reverse); a `*.gradle.kts`, `gradle*` or
`config/*` change runs every module. The spec requirements a slice's behaviour changes are
amended in that slice. The old suites stay runnable as a differential oracle until S9 deletes them. *Rejected:* one
`apiDump` and one spec pass at the end (commits would not build; reviewers of a slice would read code that disagrees
with the spec). *Evidence:*
`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#split-into-tested-commits`; `CLAUDE.md` "The spec is
in charge".

**SD-3 — The engine spike is the foundation slice, not a throwaway.** #526's three questions are answered by S4's own
tests and the gate, whose S4 scenarios run on the new engine from that slice (SD-5), against the margin (SD-6), the
budget (§6.2.3) and the fallback rule (SD-9) this document fixes; the numbers, with SD-6's latency run at
`a204323` and at S4's head, are posted on #526, which closes by comment. If S4 exceeds the margin, the state-machine
fallback is built inside S4 before S5 starts. **Needs maintainer confirmation** (approved design §14.0 says
"throwaway"). *Rejected:* a throwaway spike on a separate branch (builds the engine twice; its only output, the margin,
is fixed here with M8's evidence). *Evidence:* M8; #552's one-PR mandate.

**SD-4 — One owner per fact two parallel parts touch.**

| Shared fact | Owner | Others |
|---|---|---|
| `Call`, `Chain`, `RequestOptions`, `AttributeKey`, `Sender`, `HttpTransport` | S4 | add no member; ask S4's owner |
| `org.dexpace.sdk.core.internal` and the package moves of SD-100 | S2 | add to `internal` only through its owner's list (SD-99) |
| `CoreEvents` (every core event definition and payload) | S4 | raise only |
| `HttpHeaderName` additions (`IDEMPOTENCY_KEY`, `X_SHOULD_RETRY`, …) | S4 | — |
| `ContextPropagator` capture and restore (approved design gives it to both #528 and #533) | S4 (engine calls it; the SPI and MDC propagator in the same slice) | — |
| `sdk-core/api/sdk-core.api` | each slice for its own lines; a join re-runs `apiDump` and diffs the meeting lines | — |
| `docs/product-spec.md` | per row: the slice, and among parallel parts the part, that builds the behaviour the row states, with the test that drives its conformance note (SD-2, §10.8), so one section can take rows from several slices and parts (§19's XCUT rows land from S4 to S7); a rewritten section's heading and prose: the first slice applying a row in it; Appendix C's count line and Appendix A: S10 | a part edits only its own rows; a join keeps both sides' rows in ID order, in the appendices and in a body section two parts amend |
| `settings.gradle.kts`, root `build.gradle.kts` | S1, S2 (`nonPublicMarkers`), S5 (kit module), S7 (`sdk-instrumentation-otel`), S8 (virtual-threads removal), in that order; a module's `include`, its `apiValidation.ignoredProjects` entry and its `kover(project(…))` line (where it has each) land in, or leave with, one commit, since the validator fails configuration on an ignored project that does not exist ("Cannot find excluded project …", §B.1) | — |

Each join runs `git diff --name-only <base>...<part>` for each part and greps each part's added lines for the other's
new names. *Evidence:* `.claude/skills/java-sdk-planning-work/references/large-changes.md#parts-settle-what-they-share`.

### 4.2 Allocation gate

**SD-5 — Baseline from `a204323`'s code, scenarios mapped once.** S1 adds `sdk-benchmarks` with benchmarks written
against `a204323`'s API, measures them, and commits `sdk-benchmarks/allocation-baseline.properties` with the revision,
the JMH version, the launcher's `java.vendor` and `java.version`, the JVM flags (SD-8), the command, and one value per
scenario. The baseline values never change in this pull request. Each scenario is ported to the new API under its id in
the slice that makes its new form buildable, its legacy form deleted in the same commit, so the gate measures the new
engine from its first slice (SD-3, SD-9) rather than the legacy runtime until S9: `bare`, `empty`, `oneHook`, `timeout`
and `async` in S4; `redirectRetry`, `standard`, `apiKey`, `logHeaders`, `transportDone` and `eventPath` in S6;
`monitorIdle` and `eventPathMonitorIdle` in S7. The fake transport allocates nothing per call: it returns pre-built
`Response`s, each with a pre-built body as every real response has (and, for `transportDone`, one pre-completed future),
and in the new API it calls `TransportFailures.checkBeforeSend(call)`, reads `call.remaining()` once and registers one
pre-built `onAbort` hook, as both reference transports do per attempt, so the gate prices what a real transport makes
the engine allocate: a hook stored in a list rather than a field, or an abort handle attached by wrapping the body,
puts `oneHook` 48 B and 400 B over its limit (M22). A transport that builds its `Response` per call adds its own
bytes to every scenario: 296 B under SD-8's flags (M20), and with escape analysis on 200 B and 240 B in two benchmark
classes on JDK 11 (M7, M14). With `slf4j-nop` on the run's classpath (SD-8) every logger is off, so `logHeaders` prices
the Logging stage with the backend's level off (today's step redacts the URL and builds span attributes before it asks
the level, `DefaultInstrumentationStep.kt:77-81` at `a204323`), not the lines an enabled backend receives, which no
scenario reaches. Scenario map:

| Id | Today (`a204323`) | New | Gated against |
|---|---|---|---|
| `bare` | `transport.execute(request)` | `transport.execute(request)` | ≤ 1 B (the fake allocates nothing, §10.6) |
| `empty` | `HttpPipeline.of(transport).execute(request)` | `Sender.of(transport).send(request)` | `bare` + 8 B, same run |
| `redirectRetry` | builder + `DefaultRedirectStep` + `DefaultRetryStep` | `HttpPipeline.builder(t).build()` | baseline + margin |
| `standard` | `HttpPipeline.standard(t)` (adds instrumentation at NONE) | builder + `Logging` at NONE without tracer | baseline + margin; new `redirectRetry` + 8 B, same run |
| `apiKey` | `redirectRetry` + `KeyCredentialAuthStep` | + `Auth` with a header `ApiKeyAuthenticator` | baseline + margin |
| `logHeaders` | `redirectRetry` + `DefaultInstrumentationStep(HEADERS)` | + `Logging` at HEADERS | baseline + margin |
| `oneHook` | `HttpPipeline.of(t)` + one `HttpStep` at `POST_RETRY` (per attempt; `Stage` has no `PRE_RETRY`) passing the request on | `empty` + one ATTEMPT `onRequest` hook | baseline + margin |
| `timeout` | `HttpPipeline.of(t).execute(request, options(timeout = 30 s))` | `Sender.of(t).send(request, options(timeout = 30 s))` | baseline + margin |
| `async` | `HttpPipeline.of(t).toAsync(Runnable::run).sendAsync(request).join()` (`AsyncHttpPipeline` has no `execute`) | `Sender.of(t).sendAsync(request, EMPTY, Runnable::run).join()` | baseline + margin |
| `transportDone` | — | `async` over a transport whose `executeAsync` returns a pre-completed future (SD-25's fast return) | new `async` + 8 B, same run |
| `monitorIdle` | — | `redirectRetry` + `Monitor` with no subscriber | new `redirectRetry` + 8 B, same run |
| `eventPath` | — | `redirectRetry`; a request carrying `Cookie` (the secret check, not Redirect, strips it cross-origin, SD-46; a caller-set `Authorization` would leave the check nothing to strip, since Redirect removes it on every hop, REDIR-7); the scripted transport answers 302 to another origin, then 503 with `Retry-After: 0`, then 200 (reaches `RedirectFollowed`, `SecretStripped`, `RetryScheduled`) | reference only |
| `eventPathMonitorIdle` | — | `eventPath` + `Monitor` with no subscriber | `eventPath` + 8 B, same run |

*Rejected:* measuring out of tree and committing only numbers (not reproducible from the pull request's refs); a
separate pull request for the baseline (the mandate is one). *Evidence:* #525; approved design §10.2; the reddening and
reproducibility probes of SD-7.

**SD-6 — Gate criteria.** On the gate's launcher (SD-8): every mapped scenario ≤ its baseline + 160 B per call; in the
same run, `empty` ≤ `bare` + 8 B, `transportDone` ≤ `async` + 8 B, each of `standard` and `monitorIdle` ≤
`redirectRetry` + 8 B, and `eventPathMonitorIdle` ≤ `eventPath` + 8 B. The profiler's noise moves a score by up to a few
bytes per call, and 8 B is half the smallest object, so one extra object per call still fails. The same-run rows
hold the "costs nothing" rules of approved design §10.2 (rules 1, 4 and 7) and SD-25's fast return exactly. Latency is not gated, and
the gate's scores are not latencies: its flags (SD-8) slow the code. Approved design §15 accepts the margin with
"latency within measurement noise against a fake transport", so the same benchmarks also run, outside `check`, from
the module's JMH jar, which carries none of the gate's flags
(`java -jar sdk-benchmarks-<version>-jmh.jar -wi 3 -w 1s -i 3 -r 1s -f 1` on JDK 21, after
`./gradlew :sdk-benchmarks:jmhJar`), at `a204323` and at S4's head, and SD-3 posts both runs' scores, with JMH's error
intervals, on #526. The 160 B margin is the "handful of extra small objects" the maintainer accepted (approved design
§15): four continuation frames cost 152–168 B where escape analysis does not remove them (M8). §6.2.3 budgets how it is
spent; under the gate's flags a prototype of that budget, with every `Call` field §5.2 names and the transport's
`onAbort` hook, adds 128 B to `oneHook` (48 → 176 B) and 88 B to `async` (112 → 200 B) and saves 392 B on
`redirectRetry` (680 → 288 B), where the engine as §6.2 first described it (a frame per stage, a per-call lock, registry
and origin strings) adds 848 B and 272 B (M14, M20, M22); a sync driver able to park adds 8 B to each sync scenario
(M23). No scenario's transport stage suspends, while an async call through the JDK transport awaits one (SD-33; a
blocking one waits in `execute`, as at `a204323`). There, in a prototype (M23), the suspension adds 96 B; `sendAsync`
adds 296 B to the transport's future, 408 B with Redirect and Retry, where `AsyncHttpPipeline` adds nothing on an empty
pipeline, 48 B with one step and 352 B with its retry step; and a deadline timer adds 113 B to a call with a scheduler.
Against approved design §10.2's "no configuration may allocate more than today's equivalent pipeline plus the small
fixed margin", such a call therefore exceeds the margin with no slot installed (by 136 B empty and 88 B with one hook)
and, with a deadline and a scheduler, also with the default Redirect and Retry (by 9 B, the timer measured apart). On
any transport, so does a call through one interceptor, by 48 B (its `Chain` and, per `proceed`, a nested driver and the
nested coroutine's start, SD-24), and a pipeline used through `asTransport()`, by 296 B with one hook in each, 136 B
with a margin per pipeline (a second `Call` and driver, SD-45, the 168 B region table its registration with the outer
call creates, SD-27, and SD-45's 16 B hook for its response); no scenario reaches either (M24).
**Needs maintainer confirmation** of the value, and of these excesses: recommended, accept them, since a future that
aborts the call needs the `Call` and the `CallFuture` (the gate's `async`), a stage's callback and timer cost what
`CompletableFuture` and the scheduler allocate, an interceptor's downstream is a coroutine of its own on its thread, and
a nested pipeline's call is a call; refused, they get margins of their own. *Rejected:* an object-count margin (JMH's GC
profiler reports bytes); a percentage margin (scales with today's waste, not with the engine's cost).
*Evidence:* M7, M8, M14, M20, M22, M23, M24.

**SD-7 — The gate is a task under `check`, in the one CI job.** `sdk-benchmarks` is unpublished: in
`apiValidation.ignoredProjects`, outside the root Kover aggregate, without `dexpace.published-module`; its JMH plugin is
in `gradle/libs.versions.toml`. Task `:sdk-benchmarks:verifyAllocations` depends on the JMH run, parses
`build/results/jmh/results.json` (`secondaryMetrics["gc.alloc.rate.norm"].score`), prints every scenario's measured
value, baseline and limit, and fails listing every breach; it also fails when the results and the baseline file do not
hold the same scenario ids (a deleted, renamed or filtered benchmark would otherwise leave its scenario ungated), and
when a benchmark's `jdkVersion` major is not SD-8's launcher or its `jvmArgs` lack `-XX:-DoEscapeAnalysis` or
`-XX:-OptimizeStringConcat` (JMH writes both per benchmark; `jvmArgs` also carries the environment's own options, so it
is searched, not compared). Root `check` depends on it, so `./gradlew build` runs it locally and in CI. Local skip,
documented in `CLAUDE.md` "Build & Run" beside `r8Run`'s: `-x :sdk-benchmarks:verifyAllocations`. How to change the
baseline on purpose (re-run the gate on SD-8's launcher, commit the values it prints with the reason in the file's
header) is written in `allocation-baseline.properties`' header and beside that skip (#525's third Done-when; the
`CLAUDE.md` line under SD-91's precondition). Acceptance in S1:
the gate passes on the unmodified runtime, and fails on a planted per-call `ByteArray(512)` in `HttpPipeline.execute`.
*Rejected:* a separate job or a path-filtered step (`CLAUDE.md` "Repository rules"); a step outside `check` (local
builds would not reach it). *Evidence:* the gate-under-`check` prototype passed at baseline and failed on a planted
baseline value ("760.0009 B/op > 700.0 + 1.0", §B.6).

**SD-8 — Launcher and JMH.** JMH 1.37 (`me.champeau.jmh` 0.7.4), `jmh { failOnError.set(true) }`,
`jmhRuntimeOnly(libs.slf4j.nop)`, 1 × 200 ms warm-up and 2 × 200 ms measurement, one fork per benchmark, `-prof gc`,
and `jvmArgsAppend` `-XX:-DoEscapeAnalysis -XX:-OptimizeStringConcat`, in one run on a pinned JDK 21 toolchain launcher
(CI's JDK, already provisioned for `testOnJdk21`). Both flags turn off a C2 optimisation that removes allocations, so
the count is what the code allocates whatever C2 has compiled when measurement starts; turned on, either optimisation
can only lower it. With escape analysis off alone, warm-up still moved today's `redirectRetry` by up to 28 B; with
both off, 15 benchmarks gave the same count within 0.01 B after this short run as after 3 × 1 s of each (M20), so the
short run is the gate's. The count is then the same on JDK 11 and JDK 21 for every SD-5 scenario measured at base but
one, which differs by a JDK class's layout (`redirectRetry`: 672 B and 680 B), while with escape analysis on the same
code moved by up to 112 B between the two JDKs and between benchmark methods (a prototype's `oneHook`: 48 B on JDK 11,
160 B on JDK 21; at base the empty pipeline measured 56 B below the bare transport on JDK 21), enough to fail or pass
the 8 B same-run rows on an inlining change (M7, M14). JDK 8 is not measured. The S1 values are recorded on a HotSpot
JDK 21; if CI's run differs by more than 1 B, the values CI prints are committed in S1 with the difference noted in the
file's header. *Rejected:* JDK 11 and JDK 21 with escape analysis on (each measures what its JIT removes, which shifts
with code shape, and a second launcher adds no information once it is off); escape analysis off alone (the count still
moves with warm-up and inlining, M20); JDK 8 with JMH 1.36 (a second JMH version in one build; a gate on 1.37 there
would pass vacuously, M6). *Evidence:* M6, M7, M8, M14, M20.

**SD-9 — Fallback trigger for the engine.** If `verifyAllocations` fails on a scenario after the slice that ports it
(S4, S6, S7, SD-5) or after S9, the excess is first attributed by allocating class, exactly: the failing scenario's call
runs 1,000,000 times under the gate's flags and Epsilon GC (`-XX:+UnlockExperimentalVMOptions -XX:+UseEpsilonGC`,
nothing collected), and two class histograms (`GC.class_histogram -all`) taken before and after give each class's
objects and bytes per call, which sum to the gate's value. JMH's JFR profiler is not the tool: its allocation samples
are throttled, each weighted with all the thread allocated since the previous one, and on a 168 B call they put 140 B
on a 40 B continuation and 17 B on the 96 B `Call` (M22). When
the continuation classes' bytes per call exceed the scenario's excess by at least the shell frame's bytes (a state
machine keeps one object), the engine's hot path (`runCall` and the stages, §6.2) is rewritten as one explicitly
allocated state object per call, a `when`-dispatched loop over the plan's stage array, still one implementation for
every caller, sync and async alike; otherwise each class over §6.2.3's budget is brought back to it where it is
allocated. kotlinx-coroutines and a sync-first engine are not fallbacks (approved design §15). *Evidence:* M8; M14,
where the engine as §6.2 first described it exceeded the margin more through its per-call objects (480 B of
`oneHook`'s 896 B) than through its frames, which a state machine alone would not have fixed; M22.

### 4.3 Modules, packages and names

**SD-10 — Final packages.** No temporary package survives S9.

| Package | Public types |
|---|---|
| `org.dexpace.sdk.core` | `Builder<T>` (from `generics`), `InternalDexpaceApi` (SD-99, SD-100) |
| `org.dexpace.sdk.core.internal` | the internal tier: `Futures`, `Closeables`, `checkRequired`, `RetryUtils`, `ValueEquality`, `DateTimeRfc1123`, `SdkInfo`, `OutboundHeaderPolicy`, `ResponseAssembly`, each `@InternalDexpaceApi` (SD-99, SD-105) |
| `org.dexpace.sdk.core.client` | `HttpTransport` (transport SPI v2, SD-103), `Sender`, `Call`, `TimedWait`, `TransportFailures`, `ProxyOptions` (from `util`) |
| `org.dexpace.sdk.core.config` | `Configuration` with its nested `Builder`, `Clock` (from `util`) |
| `org.dexpace.sdk.core.http.request` | `RequestOptions` (v2), `AttributeKey` (plus today's request model) |
| `org.dexpace.sdk.core.http.response` | `PeekedResponse`; `buffered`, `peek` in the `ResponseExtensions` facade |
| `org.dexpace.sdk.core.http.response.exception` | `DeadlineExceededException` (plus today's) |
| `org.dexpace.sdk.core.http.pipeline` | `HttpPipeline` with its nested `Builder` (SD-101), `HttpPlugin`, `Position`, `Order`, `RequestHook`, `ResponseHook`, `FailureHook`, `Interceptor`, `Chain` |
| `org.dexpace.sdk.core.http.pipeline.events` | `EventDefinition`, `EventSink`, `CoreEvents`, `CallPhase`, the payload classes (§6.9) |
| `org.dexpace.sdk.core.http.pipeline.plugins` | `Redirect`, `RedirectContext`, `RedirectPredicate`, `Retry`, `RetryContext`, `RetryPredicate`, `RetryDelay`, `ServerOverrideRetryPredicate`, `Auth`, `Logging`, `HttpLogLevel`, `Idempotency`, `IdempotencyKeyGenerator`, `UserAgent`, `SetDate`, `ThrowOnHttpError`, `Monitor`, `EventHandler`, `Subscription` |
| `org.dexpace.sdk.core.auth` | `Authenticator`, `SecurityRequirement`, `ApiKeyAuthenticator`, `HttpBasicAuthenticator`, `HttpBearerAuthenticator`, `TokenCredential`, `TokenRequest` (plus surviving `BearerToken`, `AuthChallengeParser`, the `ChallengeHandler` family) |
| `org.dexpace.sdk.core.instrumentation` | `ContextPropagator`, `Restorer`, `ContextScope`, `CapturedContext` (plus surviving types) |

`http.pipeline.events` depends on no other runtime package, so `client → http.pipeline.events` and `http.pipeline →
client` form no cycle in the public signatures: no public declaration of `client` names an `http.pipeline` type. Their
internals do depend on each other (`Sender.of` builds an `HttpPipeline`; `Call` holds its driver and reaches the side
pipeline), which `client` does not at `a204323` (`grep -l 'import org.dexpace.sdk.core.http.pipeline' core/client/*.kt`
prints nothing); the SPI layering the rejection below protects is the public one. Deleted packages: `http.context`,
`pipeline`, `pipeline.step`, `pipeline.step.retry`, `http.pipeline.steps`, `instrumentation.metrics`, `util` and
`generics` (SD-100). `RequestOptions.security` makes `http.request` name `auth`, which names `http.request` (`Request`
in `Authenticator`): a package cycle, kept. No rule here forbids one inside a module (styleguide rule 12.5 is about
modules), and `sdk-core` has them at `a204323`, `http.request → http.common → util → auth → http.request` among them
(`MultipartBody.kt`, `RequestConditions.kt`, `ProxyOptions.kt`, `CompositeChallengeHandler.kt`), which SD-99 and SD-100
remove while the `security` field adds the direct one.
*Rejected:* runtime in the freed `org.dexpace.sdk.core.pipeline` (moves `HttpPipeline`'s FQN for every user); `Call` in
`http.pipeline` (the transport SPI would depend on the plugin runtime); `SecurityRequirement` in `http.request` to break
the cycle (an auth concept away from the authenticators that read it). *Evidence:* #470 (the clash disappears by
deletion).

**SD-11 — Name collisions during the build.** S3 moves the old `http.pipeline` and `http.pipeline.steps` to
`http.pipeline.legacy` and `http.pipeline.legacy.steps` in one mechanical commit; new code is written at its final names
from S4. The transport SPI takes a new name, `HttpTransport` (SD-103), so it collides with nothing: the transports
implement it beside the old `client.HttpClient` from S5, and S9 deletes the old interface. `http.request.RequestOptions`
evolves in place: S4 adds the new option fields beside `tags`, and S9 removes `tags`. *Rejected:* staging new code in a
temporary package and renaming it at the end (approved design §14 wording; renames reviewed code); replacing in place
(no commit between S4 and S9 would compile); evolving `HttpClient` in place through a transitional default
`execute(request, call)` delegating to `execute(request)` (that default drops the `Call`, so a transport not yet
migrated would silently ignore deadlines and aborts). *Evidence:* the collision set is exactly `HttpPipeline`,
`HttpPipelineBuilder`, `HttpClient`, `RequestOptions` at `a204323`; S3 moves the first two aside, SD-103 renames the
third, and `RequestOptions` is the one name old and new code share until S9.

**SD-12 — Hook names.** `RequestHook`, `ResponseHook`, `FailureHook`, `Interceptor`; builder methods `onRequest`,
`onResponse`, `onFailure`, `intercept`. Names that libraries callers commonly import also use are kept: `Call`,
`Interceptor`, `Chain` and `Authenticator` (`okhttp3`; `java.net.Authenticator`), `Retry` (`reactor.util.retry`),
`Subscription` (`org.reactivestreams`), `EventHandler` (`java.beans`). Each is the established word for its concept,
OkHttp's among them; a clash arises only in a file importing both, which an import alias (Kotlin) or a qualified name
(Java) settles, as the OkHttp transport's aliases do (SD-30), and those files are transports and adapters, while every
plugin author reads the short names. *Rejected:* `ResponseHandlerHook` (named only to dodge `ResponseHandler<T>`);
prefixed names (`HttpCall`, `HttpInterceptor`, `RetryPlugin`) or nesting (`Monitor.Subscription`) to avoid those clashes
(noise on every use to spare the few files that import both).

**SD-13 — `HttpPipeline`'s factories and accessors.** `HttpPipeline.of`, `HttpPipeline.standard`, `httpClient`, `steps`,
`execute` and `close` are removed. `HttpPipeline.builder(transport).build()` is the standard pipeline (Redirect and
Retry installed); `Sender.of(transport)` is the empty pipeline. *Rejected:* keeping `of` as "no plugins" (contradicts
the builder default); keeping `steps` (`describe()` replaces it; #281 is moot). *Evidence:* approved design §6.1,
`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md` "one public name".

### 4.4 Caller-facing types

**SD-14 — `Sender`.** A `fun interface` whose abstract member is `send(request, options)`; default methods
`send(request)`, `sendAsync(request, options, executor)` (runs `send` on the executor), `sendAsync(request, options)`
and `sendAsync(request)` (use `executor()`), three `sendAsync(request, handler, …)` overloads (apply the handler, close
the response, close on failure), and `executor(): Executor?` (default `null`). Both defaults keep cancellation reaching
the work (`.claude/skills/java-sdk-designing-code/references/design-rules.md#cancel-reaches-the-work`, #237): the
default `sendAsync(request, options, executor)`, which a decorating or third-party `Sender` and every adapter over it
reach, runs `send` as one `SdkTask` (§5.2) whose future, on an external completion before the task ends, interrupts the
thread running it under SD-27's handshake (the flag cleared when the task ends, never a flag the thread had before,
#259) and closes a `Response` the task returns afterwards; the handler overloads do not return a `thenApply` derivative,
whose cancel reaches nothing: their future's external completion completes the inner future the same way, the handler
runs only while the returned future is incomplete, and the response is closed after the handler, on its failure, and
when it arrives after the returned future was completed. `sendAsync` without an executor throws `IllegalStateException`
at the call site, not through the future: it is a programming error decidable from the arguments and configuration
alone; ASYNC-2 gains this carve-out, for this case and for an event-loop executor rejected by class (SD-53), and for
nothing else: a `RejectedExecutionException` from the executor's first `execute` (saturated or shut down) completes the
returned future exceptionally, as ASYNC-2 requires, because it is a run-time state, not a programming error. *Rejected:*
a nullable executor parameter (does not compile with the override, §3 row 1); a failed future (hides the bug until the
future is read). *Evidence:* §B.2; approved design §6.1 "fails fast (`IllegalStateException`)".

**SD-15 — `HttpPipeline` implements `Sender` only.** It overrides `send(request, options)`, `sendAsync(request, options,
executor)` and `executor()` (the builder's executor or `null`). `asTransport()` returns an `HttpTransport` whose
`execute(request, call)` runs this pipeline as a nested call of `call` (SD-45). *Evidence:* #447.

**SD-16 — `RequestOptions` v2.** Fields: `timeout` (whole call until the final response's headers, across redirects,
retries and waits), `attemptTimeout` (each retry attempt until its headers, auth replay included), `maxRetries`,
`security`, `operationName`, typed attributes. `tags` is removed (no reader in main code). The setters reject a zero or
negative `timeout` or `attemptTimeout` and a negative `maxRetries` with `IllegalArgumentException` when called, as
`RequestOptions.Builder`'s `timeout` and `maxRetries` do at `a204323` (the reject rule wins over RETRY-41's clamp).
Merge: pipeline defaults (`defaults(…)`), then each derived pipeline's defaults in derivation order, then the call's
options; for each scalar field the last non-null wins; attributes merge per key, last wins.
Deciding input: defaults `timeout = 10 s, maxRetries = 5`, call `maxRetries = 0` → effective `timeout = 10 s, maxRetries
= 0` (a whole-object override would give `timeout = null`). `equals`/`hashCode` use `Objects.hash`. The defaults of the
pipeline and its derivations are merged once, at `build()`; a call whose options are `EMPTY` uses that result, so its
merge allocates nothing with or without defaults (approved design §10.2 rule 3), and only a call carrying its own
options on a pipeline with defaults allocates one merged `RequestOptions` (§6.2.3). *Evidence:* approved design §6.1;
#467; HTTP-35; #347's note.

**SD-17 — `AttributeKey<T>`.** `AttributeKey.of(name, type)`; identity equality (two keys with one name are distinct);
values checked with `type.cast` on read. *Rejected:* name equality (two plugins choosing one name would collide).

**SD-18 — Two fast paths for `send`.** `build()` decides whether a pipeline may take them (no handlers, no slots, no
call span); each call then picks one by its merged options and the sinks. (1) No event sink and no `timeout` or
`attemptTimeout`: `send` calls `transport.execute(request, Call.NONE)`, then SD-33's interrupt check. (2) A timeout or a
sink: `send` creates a real `Call`, checks the deadline before sending, raises the call and attempt events, and calls
`transport.execute(request, call)` directly, without an engine coroutine. Fast path 2 runs the call's start and finish
through the same internal functions the engine's `runCall` and transport stage call (the before-send deadline check, the
four call and attempt events with their payloads and outcome, the classification of a failure, closing on exit, the
done flag and the delivered response's abort handle, SD-27), so the two cannot differ (approved design anti-goal 5);
fast path 1's response carries the transport's own abort hook instead (SD-105); `EventsTest` and the deadline rows of
`EngineTest` run each case on a pipeline with and without a slot and expect the same events and exceptions. Both apply
only when the call's trust root is the request's own origin (not under `asTransport()`, a paginator anchor or a side
call, SD-44/45/52) and that request
has one (SD-40: a URL whose authority falls outside RFC 3986's has none), which makes the skipped secret check a no-op.
`sendAsync` takes neither: its future must be able to abort the call, so it always runs the engine. *Evidence:* approved
design §10.2 rule 1; M8, M14 (`timeout` at base allocates nothing, so the engine's `Call`, driver and shell frame would
spend the margin before the transport's `Duration`).

**SD-19 — `Call`.** A final class with an internal constructor; members as compiled in §6.1. `id` is a process-unique
`Long` from one `AtomicLong`, never derived from trace or span ids; `Call.NONE` has id 0. `Call.NONE`: not cancelled,
`remaining()` `null`, `attempt` 1, `hop` 0, `onAbort` and `emit` no-ops, `isObserved` false,
`sleep`/`await`/`awaitUntil` behave as with no deadline, `fork` runs inline when awaited, `send` and `sideSender` throw
`IllegalStateException` ("no pipeline: side requests need a call from HttpPipeline"). *Evidence:* CTX-4's uniqueness
rule carried to CALL-2.

**SD-20 — `attempt` and `hop`.** `hop` = redirects followed so far in this call, from 0. `attempt` = transport sends
Retry has started in the current hop, from 1; it restarts at 1 on each hop (Retry sits inside Redirect, so the retry
budget is per hop, as today). An auth challenge replay does not advance `attempt`; its `AttemptStarted` carries `replay
= true`. Deciding input: 503 → retry → 302 → 200 is seen by ATTEMPT handlers as (hop 0, attempt 1), (hop 0, attempt 2),
(hop 1, attempt 1); a per-call count would give attempt 3 for the last. *Evidence:* REDIR-24's nesting; approved design
§9 ("includes auth replays").

**SD-21 — Deadlines.** The call deadline is computed once per call, the attempt deadline once per attempt, both from
the pipeline clock's `monotonic()` and saturating (a `Duration` too large for `toNanos()` means "no deadline"). The
attempt deadline is in force from the start of an attempt (the Retry slot starts each one, or the engine when Retry is
absent; an auth replay stays inside its attempt) until that attempt's headers or failure reach the Retry slot; it is
not in force during a backoff, a redirect decision or a CALL-position handler. `remaining()` = min(the deadlines in
force) − now, `null` with none, and `Duration.ZERO` once one has passed, never negative (plugins hand it to
`Thread.sleep`, which rejects a negative value). Saturating means the addition: when now + the timeout's nanos would
overflow, that deadline is absent, so two deadlines are always compared as plain `Long`s without wrapping. The clock is
read only when a timeout is set or an observed event carries a duration (SD-70). Enforcement: transports bound time to
headers by `remaining()` (SD-29); before every transport send the engine checks that time is left, reading the
deadlines as `long` nanoseconds rather than through `remaining()`'s `Duration` (§6.2.3), so no request reaches the wire
after one has passed; a suspended point is woken at the earliest deadline in force by the sync driver's timed park, or
in async mode by the scheduler, and without a scheduler an awaited non-transport stage with a deadline is awaited
blocking on the engine thread, inside a blocking region, so a cancel's interrupt ends that wait too (SD-27); waits are
bounded as SD-50 says; Retry gives up per SD-55, judged against the call deadline, not its own attempt deadline.
Whichever bound fires, the exception names the deadline that passed: the call deadline → `DeadlineExceededException`;
the attempt deadline with call time left → a retryable `NetworkException` (SD-22). A call bound to another (a nested
pipeline under `asTransport()`, SD-45; a side call through `call.send`, SD-52; a token fetch run inline, SD-57) takes
its parent's deadlines as they are, never `remaining()` collapsed into one: the parent's call deadline is its call
deadline, and the parent's attempt deadline, while in force, bounds it as an attempt deadline
does, so a child that the parent's attempt deadline ends fails with that attempt's retryable `NetworkException`. That
deadline stays in force between the child's own attempts, so the child's Retry gives up at it too (SD-55): judged
against the call deadline alone, a child's Retry backed off for a re-send after it had passed, holding the parent's
attempt past its `attemptTimeout` for its whole retry budget (§B.20).
Deciding inputs: `timeout` 60 s,
`attemptTimeout` 2 s, a 503 with `Retry-After: 5` at 0.5 s → Retry waits 5 s and re-sends (judged against
`remaining()` with the attempt deadline still in force, it would return the 503 at once); an auth replay reaching the
transport 2.1 s into its attempt → retryable `NetworkException`, so Retry re-sends (a `DeadlineExceededException`
would end a call with 57.9 s left); an ATTEMPT hook's `call.send` still waiting when that 2 s attempt deadline passes
→ the same retryable `NetworkException` from `call.send`, so Retry re-sends (a side call whose own call deadline were
the parent's `remaining()` would raise `DeadlineExceededException`, which Retry never re-sends). *Rejected:* an
SDK-owned timer thread (SEAM-18: no default pool). *Evidence:* approved design §7.4, CALL-4/5.

**SD-22 — Exception types.** New `DeadlineExceededException : IOException, Retryable` (`isRetryable = false`) in
`http.response.exception`; not an `InterruptedIOException`, so no code restores an interrupt flag for it. A sync caller
interrupted while its call is in flight gets `InterruptedIOException` with the flag restored (PIPE-59). A `sendAsync`
future the caller cancelled or completed reports what the caller did (`CancellationException`, or the caller's value or
exception); internally the engine unwinds with `InterruptedIOException("call cancelled")`. Once a call is cancelled,
`FailureHook`s still run but cannot change that outcome: the sync caller gets the `InterruptedIOException` whatever they
return (a hook that maps every `IOException` to a domain exception would otherwise hide the interrupt). On a call its
deadline ended, they receive the `DeadlineExceededException` and what they return stands. An attempt
timeout with call time left is a retryable `NetworkException`. Configuration errors detected per call (`sendAsync`
without an executor, an unsatisfiable `SecurityRequirement`, credentials over `http`, an event-loop executor, `Chain`
misuse) throw `IllegalStateException`; `build()` throws `IllegalStateException` whose message lists every problem, one
per line, sorted. *Rejected:* a public `CallCancelledException` (cancellation is read from `call.isCancelled`, not from
types); a structured build-exception type (no consumer). *Evidence:* the spec contradiction on timeouts (XCUT-2/4,
TRANSPORT-4/20, RETRY-4/24): an attempt-level timeout stays retryable, reaching the call deadline is terminal.

**SD-23 — Exceptions from user code.** A non-`IOException` thrown by a hook, interceptor, authenticator, predicate,
`RetryDelay` or transport propagates unchanged (today's retry step wraps a throwing predicate in
`IllegalStateException` and falls back to the default delay when its delay provider throws; both go), skips `onFailure`
hooks, is never retried, and every response the call holds is
closed. On the async path the future completes exceptionally with it; a `VirtualMachineError` is also rethrown on the
executor thread after the future is completed. One exception to "unchanged": a `CancellationException` the call's own
cancellation did not cause (thrown by user code, or by a stage or future someone else cancelled) surfaces as an
`IOException` with it as cause, so a returned future reads `isCancelled()` only when its caller cancelled it (a
`CompletableFuture` completed exceptionally with a `CancellationException` reports `isCancelled() == true`, JDK 8u514
probe, and kotlinx `await()` rethrows it as the coroutine's own cancellation, ending `sendAwait` silently). An
`IOException` reaches a position's `FailureHook`s when raised by that
position's own `onRequest` hooks, by anything downstream, or by its own `onResponse` hooks, and the hooks fold over it
(PLUG-16, §6.4, with its deciding input). Calling a pipeline's own `send` from inside one of its handlers is documented
misuse (side work uses `call.send` or `call.fork`). *Evidence:* approved design §7.6; #285 (Errors turned into failed
futures with nothing rethrown).

### 4.5 Engine

**SD-24 — Engine structure.** `build()` compiles a `CallPlan`: per position the interceptors and the three hook arrays
in resolved order, then one stage descriptor per configured slot, the secret check, and the transport. An internal
`suspend fun descend(stage, request): Response` runs the request-only stages and a blocking transport inline and
tail-calls `proceedFrom(stage, request)` at the first stage with work after its downstream returns (a slot active for
the call, a position with `onResponse`/`onFailure` hooks), which runs that stage and calls `descend` for `stage + 1`;
a slot loops inside its own stage; absent slots have no stage. So a call allocates one continuation for its shell and
one per stage with work on the way back, none for the rest (§6.2.3; a continuation per stage and a capturing start
lambda added 256 B to a one-hook call over the budget's 160 B, M14). `descend` calls a position's interceptors as plain
blocking calls and returns what they return, with no frame (a frame there added 56 B, M24); `Chain.proceed` drives the
rest of the position (its hooks and everything downstream) as a nested coroutine on the interceptor's thread through a
`SyncDriver`, so an interceptor holds its thread for the downstream duration. *Evidence:* approved design §7.1 layout,
§7.2.

**SD-25 — Continuation discipline.** (1) Exactly two leaf suspension functions exist, in one internal file: `awaitStage`
(a transport or authenticator `CompletionStage`) and `delay`; no other code calls `suspendCoroutine*`. (2) A leaf
returns the value directly when it is available at suspension time. (3) A leaf resumes its continuation at most once:
completion, cancellation and the deadline race through one compare-and-set on the leaf's own state (the leaf object,
which is also the `whenComplete` callback, extends `AtomicInteger`, so the state is no further object); the loser of a
race won by cancellation or the deadline closes a `Response` that arrives later. (4) A leaf never resumes on the thread
that completed the stage or ran the scheduled task: it hands the resumption to the driver held in the coroutine's
context, as itself, carrying the outcome, so the hand-off is no further object either (§6.2.3). (5) Resumption with
cancellation or deadline throws at the suspension point, so each stage's `try`/`finally` closes what it holds. (6) A
leaf records itself in the call's leaf field (the one `Call.cancel` reads to resume it), arms its deadline timer
(`delay`: schedules its task), registers its completion callback, then re-reads the call's flags: when one is set it
tries the CAS of (3) itself and, winning, ends at once with the cancellation or the deadline. So every leaf past the
fast check has a callback, and a `Response` its stage delivers after the leaf ended, or in the window between the fast
check and `whenComplete`, meets the loser of (3) and is closed (re-reading before registering and ending at once left
that `Response` unclosed, §B.20). After the registration the leaf reads only the call's flags and writes only its own
state: a stage completed in that window runs the callback on the registering thread, so the engine may already have
moved on, or finished the call, and the leaf's own CAS then fails. `Call.cancel` sets the flags before it reads the leaf
field, so a cancel and a leaf that start together always meet: one finds the other, or both do and the CAS of (3)
settles it. Without the re-read, a cancel that set the flags just before the leaf recorded itself was lost until the
stage completed on its own, for a backoff `delay` up to `maxWait` and for an authenticator's stage without bound (a
model leaf whose stage never completes stayed suspended in 97,964 to 99,250 of 100,000 races per JDK, and in none with
the re-read, §B.12). (7) A timer reaches its leaf only through a field the CAS winner clears, and the winner cancels it:
a `ScheduledThreadPoolExecutor` keeps a cancelled task queued until its delay elapses unless
`setRemoveOnCancelPolicy(true)` was set, so without the cleared field every call would pin its leaf, continuation and
responses for up to its whole timeout; `HttpPipeline.Builder.scheduler`'s KDoc recommends the policy. A cancel that wins
between the leaf's record and its arming finds no timer, so a leaf that finds its state decided once its timer or task
is armed clears and cancels it itself (else that timer held the leaf until it fired, §B.20). (8) `delay` suspends only
in async mode with a scheduler; otherwise (sync, or no scheduler) it calls the pipeline clock's `sleep` inside a
blocking region, which a cancel's interrupt ends. *Rejected* for (8): the sync driver's timed park, which waits in real
time whatever the clock, so a `FixedClock` could not drive a backoff and every sync `RetryTest` row would wait out its
delay (`Retry-After: 5` → 5 s). *Evidence:* PIPE-58; #235; a Kotlin 2.4.0 probe of a leaf completed in that window (the
call completed before the leaf's next statement ran); `ScheduledThreadPoolExecutor` with the default policy held 10,000
cancelled 30 s timers in its queue (JDK 8u514).

**SD-26 — Drivers and the dispatch rule.** `SyncDriver`: owned by the thread that started the coroutine, which runs it
until it suspends, then parks on a one-slot mailbox (`LockSupport`, no monitors) with a timed park when the call has a
deadline, and runs each handed-off resumption itself. The park is woken only by its mailbox (a resumption, a
cancellation's included) and by its timed expiry, which runs the same deadline path as the scheduler's timer; it is not
a blocking region of its call (SD-27), so a cancellation from a parent call or a deadline never leaves a top-level
caller's flag set. A park can still lie within a region: a nested driver's (`Chain.proceed`, SD-24) within its
interceptor's, and that of a driver started by code inside another call's region (a bound call's, SD-21, as a
pipeline's under `asTransport()` always is, or another pipeline's `send` from an interceptor or authenticator) within
that region, where a cancel's interrupt reaches it. So no driver clears its thread's flag: on an interrupt it cancels
the call only when neither the call nor a call it is bound to, at any depth, is aborted (else the call ends with that
abort, CALL-6, whether the interrupt was the abort's or the caller's own: a parent's abort reaches the call through its
registration, SD-27), then waits for the resumption that cancel
hands it in a loop that yields its thread (`Thread.yield()`; a park returns at once while the flag is set), and the
call unwinds with its abort, `InterruptedIOException` for the caller's own interrupt, the flag left as the regions'
exits decide. Taking every interrupt as its caller's ended a call its scheduler's deadline timer had aborted, and a
bound call its parent's deadline had, with `InterruptedIOException` (CALL-6); clearing the flag to park let a cancel
count its interrupt delivered, so the exit cleared one the thread had before; and a loop that did not yield held a
virtual thread's carrier from the cancel it waited for (§B.20). The loop lasts as long as that cancel's work after its
lock (its forks' and bound calls' cancels and the attempt's `onAbort` hooks), which must not block (§B.20). Before
parking or blocking on a stage that is an SDK task not yet started
(a fork's future, SD-51; the bearer authenticator's shared fetch, SD-57), the engine claims it and runs it inline: the
`SyncDriver` before its park, the async engine before SD-21's blocking await without a scheduler. So a caller on a
thread of a saturated or one-thread executor never waits for a task queued behind itself.
`AsyncDriver`: hands each resumption to the call's executor with the call's context restored for the segment. If the
executor rejects a resumption, the coroutine still unwinds: the driver closes the `Response` the resumption carried, if
any, cancels the call (`Call.cancel`, so `isCancelled` is true), and runs the resumption as that cancellation (cause:
the `RejectedExecutionException`) on the rejecting thread, with the call's context restored for that segment as on
the executor (SD-47), so the responses the call holds are closed, no slot re-sends
or waits, and its `FailureHook`s and `CallFinished` run; the future completes exceptionally with the
`RejectedExecutionException`. Abandoning the suspended coroutine instead would leak the delivered response and every
response the call holds; resuming with the exception on a call not marked cancelled would let Retry re-send on the
rejecting thread, since SD-55 reads an `InterruptedIOException` on a thread that is not interrupted as a timeout. A
scheduler rejecting a backoff task, or the deadline timer a leaf arms (`schedule` after `shutdown()` throws
`RejectedExecutionException`, §B.12), makes the leaf cancel the call as a rejected resumption does (`Call.cancel`, the
future failing with the `RejectedExecutionException`) and then go on as SD-25 (6) says: the cancel resumes it through
the CAS of SD-25 (3) and the driver, and its callback closes a `Response` its stage delivers later (ending the leaf at
once on that thread as well resumed the continuation twice, §B.20). The executor's rejection unwinds run engine and
plugin code on a transport's or the scheduler's thread, or inside the `cancel` call whose resumption it rejected.
Outside them, plugin code runs only on the caller's thread (sync), the executor's threads (async), or an interceptor's
thread (nested), never on a transport's or the scheduler's thread. One executor narrows that too: a direct
executor (`Runnable::run`) runs each task on the thread that hands it over, so with it a resumption runs on the
transport's or the scheduler's thread; it still passes through `Executor.execute`, which is what the dispatch test
asserts for that executor, and the `sendAsync` KDoc says so. *Evidence:* approved design §7.2; PIPE-58/59.

**SD-27 — Cancellation.** `Call.cancel` (internal; reached by future completion, a sync interrupt, a parent call, or the
call deadline) runs, in order: set the flags (an abort by the call deadline records the deadline and leaves
`isCancelled` false, so SD-29's classification yields `DeadlineExceededException`, not `InterruptedIOException`); under
the region table's lock, snapshot the threads inside a blocking region of this call and its bound-call and fork
registrations, and interrupt each such thread but the one running the cancel; after releasing the lock, cancel each
snapshotted fork, and each bound call with this call's abort (one by the call deadline is the bound call's own, SD-21,
so its error names it, CALL-6), fire the current attempt's `onAbort` hooks, and resume the call's suspended leaf, if
any (SD-25 (6)), with cancellation (the interrupt under the lock is the order §B.12 (A) raced; the hooks follow the
lock so no user code runs under it). Blocking regions (transport `execute`, blocking interceptors and
authenticators, waits, forks, SD-21's blocking await of a stage) take a lock only once one is needed: the call keeps the
one thread in its regions in one field, which that thread sets from empty when it enters its first region and clears
when it leaves its outermost one, each by compare-and-set, its nesting depth its own, as `FutureTask` keeps its runner.
The first cancel, fork or bound call, or the first region a second thread enters, replaces that field by
compare-and-set with a region table (the threads inside, and a `ReentrantLock`; each thread keeps its own nesting depth,
which no other thread reads, so the table's publisher copies the owner thread alone), and from then on every entry
and exit takes that lock: a thread whose exit compare-and-set fails leaves under the lock, so it leaves either before
the cancel's snapshot (and is not interrupted) or after the cancel's interrupt (and clears it), and a thread entering a
region of a cancelled call finds the flags set under the lock and throws `InterruptedIOException` without blocking.
Every acquisition of a region table's lock is a `tryLock()` in a loop that yields (`Thread.yield()`), never `lock()`,
which reads a waiting thread's interrupt flag as clear until it holds the lock: a cancel holding the lock read the flag
of a thread waiting to leave as clear, counted its interrupt delivered, and the exit cleared one the thread had before,
and a thread inside one call's region lost its own interrupt the same way to that call's cancel while it waited for
another call's table (§B.20). The lock is held only to read or change the table's lists and to interrupt the threads
listed (`Thread.interrupt()` also closes an interruptible channel a thread blocks in), so the loop spins about as long
as a cancel takes to interrupt them (§B.20). A call that is never cancelled and keeps to one thread allocates no table
(§6.2.3: a lock and a region list per call were part of the per-call objects that put the engine as first described over
budget, M14). In 100,000 barrier-aligned races of an exit against a cancel per JDK, no interrupt reached a thread after
it left its region, whether the cancel took the table's lock before or after publishing it (§B.12). A driver's park is
not a region of its own call, but lies within the region of the code that started it, if any (SD-26). Regions on one
thread nest (an interceptor's region holds the transport's region of its `proceed`): the cancel interrupts a thread
once, and the thread clears its flag when it leaves its outermost region of the call, and only if this call's cancel
delivered that interrupt, so no stale interrupt reaches the next task of a pooled thread (ASYNC-4) while the interceptor
still sees it. Delivered means that the cancel, under the table's lock, found the thread's flag clear and set it:
counting every `interrupt()` call as delivered clears, at the region's exit, a flag the thread already had (the caller's
own on a direct executor, #259's defect), which §B.12's probe lost in 1,000 of 1,000 races. An interrupt another source
sends after the cancel's, while the thread is still inside, cannot be told from it and is cleared with it, and so is one
the thread's own wait had consumed and not yet restored when the cancel read the flag (a JDK wait clears the flag as it
throws `InterruptedException`, and SD-29 and SD-50 restore it after; §B.20). ASYNC-4 states both limits. A cancel
never interrupts the
thread running it, which is not blocked and reads the flags at its next check. So a cancel that a thread's own interrupt
triggered (a sync caller's, seen by its driver or a transport) delivers nothing to that thread, and leaving its regions
does not clear the caller's flag (PIPE-59; otherwise a sync caller interrupted inside an interceptor's `proceed` would
end with its flag cleared by the interceptor's region); and a call deadline that a thread inside a region detects
itself (a nested driver's timed park in an interceptor's `proceed`, SD-21's blocking await) leaves that thread's flag
clear: interrupting itself, the cancel left the flag set through the unwind's hooks and the interceptor's code after
`proceed` (§B.12), and a nested driver that read that flag as its caller's interrupt would throw
`InterruptedIOException` where CALL-6 requires the deadline's error. The cancel sets the flags before it takes the
table's lock; under the lock it only snapshots the regions and registrations and calls `Thread.interrupt()`; after
releasing it, it cancels the bound calls and forks, runs the hooks and resumes the leaf, so no user code runs under the
lock and no thread holds one call's table lock while it takes another's (a bound call's cancel takes its own).
`onAbort` hooks belong to the attempt that registered them: they fire when `Call.cancel` aborts the call (cancelled, or
ended by its call deadline at a suspended point or SD-21's blocking await) or a leaf of that attempt loses to the
attempt deadline (an attempt
abort leaves the call running, so Retry can re-send); a deadline that passes while a transport blocks in `execute` is
that transport's own bound (SD-29) and fires none. Each fires at most once, on the thread that aborts (the caller's,
the scheduler's or a timer's: hooks must neither block nor interrupt a thread, and they are the one user-reachable
callback SD-26's dispatch rule does not cover). The cancel interrupts the call's blocked threads itself; a hook that
interrupts the thread blocked in its transport's `execute` left that pooled thread's next task interrupted whether it
ran before the cancel's snapshot (the flag found set, so not delivered) or after the thread left (§B.12), and the
`onAbort` KDoc says so. A hook registered after its attempt was aborted runs at
once on the registering thread, so a transport registering between `checkBeforeSend` and `execute` still aborts; a
throwing hook is logged at WARN and the rest still run; an attempt's hooks stay live until the next attempt starts,
the delivered attempt's until the caller closes the response, as the delivered response's internal abort handle (which
only an SSE stream closed from another thread fires, SD-83, and, for a nested pipeline's response, the outer attempt's
abort, SD-45; the engine attaches that handle as one internal field of the delivered `Response` referring to its
`Call` (each engine its own, so the outermost call's once delivered; on `Call.NONE`, the transport's hook, SD-105),
written before delivery and outside `equals`,
never by wrapping the body or rebuilding the `Response`, which put `oneHook` 400 B over its limit, M22). Dropping them
when their attempt failed let an engine that saw the abort first, at a leaf's re-read, drop them before the cancel fired
them, so the native call ran on (§B.20). The call holds its current attempt's hooks in one field, changed only by
compare-and-set: empty, then the first hook itself, then a copy-on-write array, until an abort swaps in a marker and
runs what it took (the call's marker is final), or the next attempt's start swaps the field back to empty, or the
caller's close of the delivered response clears the response's handle field and, when it held a `Call`, swaps that
call's hooks field back to empty (never the call's marker); a registration that finds a marker runs its hook at once.
So each hook runs at most once and none is lost to a registration racing the abort, where a list allocated on the first
hook beside an aborted flag left the hook unrun in 30 to 42 of 100,000 such races per JDK (§B.12). A leaf that loses to
the attempt deadline fires that attempt's hooks before it hands its resumption to the driver, so an attempt abort
never reaches the next attempt's hooks. The internal
registrations that carry a cancellation to forks and to the calls bound to this one (SD-21's three: a side call through
`call.send`, a nested pipeline's call under `asTransport()`, a token fetch run inline) live in the region table, under
its lock (the first of them creates it), and are removed when those end, so a long call making many side requests
keeps none; a bound call registers even when it runs on a thread inside this call's region, since the interrupt
that region receives does not stop a transport that ignores interrupts (SD-30): without the registration, a nested
call over OkHttp ran on, its exchange unaborted, until its server answered (§B.20). One is
added only while the call is neither cancelled nor ended and, for a fork, while its owner has not returned (SD-51: an
owner's return marks it returned under the same lock, then cancels its forks), checked under that lock, and otherwise
the bound call is cancelled before it sends, with this call's abort as the cascade's are (CALL-6), else as cancelled
(`fork` throws, SD-51), so a bound call or fork started as its parent is
cancelled, or as its owner returns, is never missed by the cascade (checking the call alone would let a fork's task
create a fork owned by an interceptor that had just returned, to run unawaited until the call ended). An external
completion of the returned future aborts the call when it takes effect before the engine sets its done flag (below):
`cancel(true)`, `cancel(false)`, `complete`,
`completeExceptionally`, `obtrude*`, `orTimeout`. The engine delivers its result with one `complete`; when that loses
to an external completion, the engine closes the response it could not deliver (ASYNC-5 kept: whoever loses the race
closes), and no `onAbort` fires for it. Once the engine has set its done flag, delivering its result or failing,
`Call.cancel` does nothing: cancelling, completing or `obtrude*` on a delivered future, or a
deadline timer that fires late, never fires `onAbort` on the native call whose body the caller may still be reading and
never closes the delivered response (ASYNC-20). Delivery and abort are decided on the call's flags word: the engine sets
its done flag by compare-and-set, before it completes the future or returns to (or throws at) a sync caller and only
while no abort flag is set, and `Call.cancel`, the call deadline's included, sets its flag by compare-and-set only while
done is not set; an engine whose compare-and-set finds an abort closes its response and ends with that abort. Each side
checking the other's flag and then writing its own let both act in 9 to 27 of 100,000 races per JDK, an `onAbort` fired
on a delivered response (§B.12). *Rejected:* honouring `cancel(false)` as "do not interrupt" (kotlinx `await()` cancels
with `cancel(false)`, so coroutine cancellation would never abort a call); registering a nested pipeline's call as one
`onAbort` hook of the outer attempt in place of both its registration and SD-45's separate post-delivery hook
(cancelling the nested call while in flight and firing its delivered attempt's hooks once committed), as a transport
registers its abort, which saved 168 B of a nested call's allocation (M24: 552 B vs 384 B), but would cancel the nested
call after the outer attempt's hooks rather than before them (CALL-7's order), from an abort hook that interrupts any
other thread in the nested call's regions (which CALL-7 and ASYNC-4 forbid a hook), and split the bound calls' cascade
over two mechanisms. *Evidence:* approved design §7.4; the spec contradiction ASYNC-3
is resolved this way.

**SD-28 — `Response.buffered` and `Response.peek`.** New in `ResponseExtensions` (Java: `ResponseExtensions.buffered(r,
n)`): `buffered(maxBytes)` reads the whole body into memory, closes the original, and returns an untracked replayable
copy; a body longer than `maxBytes` throws `IOException` (after closing the original), never a silent truncation.
`peek(maxBytes)` reads up to `maxBytes` and returns a `PeekedResponse` whose `response` body replays the prefix then the
live tail, and whose `preview()` returns a copy of the prefix. Both reject a `maxBytes` outside 0 to
`Int.MAX_VALUE - 8` with `IllegalArgumentException` before reading (a byte array holds no more, and a larger cap would
fail as an `OutOfMemoryError` mid-read instead), and both grow their buffer with what arrives, never to the declared
length (`bound-what-callers-and-servers-size`). Error mapping keeps its own truncating `bufferErrorBody`
(HTTP-52). *Rejected:* building `buffered` on `bufferErrorBody` (truncation is right for error diagnostics, wrong for a
response kept across a re-send). *Evidence:* §3 row 4; the approved design §7.3 re-send rule relies on `buffered`;
Logging's opt-in read-ahead uses `peek` (SD-63).

### 4.6 Transports

**SD-29 — Transport SPI v2.** `HttpTransport` (named so by SD-103) is a `fun interface` whose abstract member is
`execute(request, call)`; `execute(request)` = `execute(request, Call.NONE)`; `executeAsync(request, call):
CompletionStage<Response>?` returns non-null only when the transport never blocks the caller on that path; `close()`
defaults to a no-op. Both reference transports call `TransportFailures.checkBeforeSend(call)` first and classify every
native failure with `TransportFailures.classify(error, call)`, which reads the call's flags first and takes the first
matching row: cancelled → `InterruptedIOException` (cause kept); call deadline passed → `DeadlineExceededException`; the
current thread's interrupt flag set → `InterruptedIOException` (the error itself when it is one, else wrapping it; flag
kept), whatever the error's type, so a `ClosedByInterruptException` from a `FileRequestBody` upload is not retried
(#297); `SocketTimeoutException`, `HttpTimeoutException`, an attempt deadline that passed (a watchdog's fire included) →
retryable `NetworkException`; any other `IOException` → `NetworkException`. `TransportFailures.interrupted(e, call)`
handles `InterruptedException` (flag restored, `InterruptedIOException`). A message `TransportFailures` or the engine
writes names no URL, or one passed through `UrlRedactor` (XCUT-19); a native cause is kept as the cause, except one
whose message quotes the request URL: by the transport stage Auth may have put a key in the query, and Logging attaches
the failure to its log line and the span records it (SD-62). The JDK transport adapts the URL itself before handing it
over: a URL `java.net.URI` rejects, or one it reads with no host (a non-ASCII host, two `@`), fails with
`IllegalArgumentException` naming the reason, the index and the URL through `UrlRedactor`, with no cause, where the
native `URISyntaxException` and `HttpRequest.newBuilder`'s "unsupported URI" quote the whole URL (#560, M16); OkHttp's
parse failures quote only a host or a port (M16), so they keep their own. `canSend(url)` (default `true`) answers
whether
`execute` would send to a URL rather than refuse it before sending: OkHttp's is `toHttpUrlOrNull()` of
`toExternalForm()` being non-null, the parse its `execute` makes; the JDK transport's is an `http` or `https` scheme
(ASCII case-insensitive), the adaptation above succeeding and a port of at most 65535, which its client otherwise
refuses at send (TRANSPORT-38). Redirect and the paginator ask
it before following a link (SD-59). #256's other half, validating at `Request.url`, stays its own. A transport that
delegates to another passes `call` unchanged (SD-45) and returns its delegate's `canSend`, as `asTransport()` returns
its pipeline's transport's. Body reads are bounded by each transport's idle read timeout: OkHttp's own, and the JDK
transport's new one (SD-104, #221). *Evidence:* #458 (abstract member is the two-argument one), #455 and
`.claude/skills/java-sdk-designing-code/references/deciding-once.md#shared-transport-logic-in-core`; M4; M16;
`.claude/skills/java-sdk-designing-code/references/design-rules.md#secrets-leave-only-through-a-redactor` (an exception
message or cause).

**SD-30 — OkHttp transport.** Implements `execute(request, call)` only (`executeAsync` stays `null`); the hand-written
async path (147 lines) and its tests are deleted. Per attempt: `okCall = client.newCall(…)`; `call.onAbort {
okCall.cancel() }`; when `remaining()` is non-null an `okio.AsyncTimeout` set to it, rounded up to at least 1 ms
(Okio reads a zero timeout as "none" and throws `IllegalArgumentException` for a negative one, and `remaining()` can
reach zero between `checkBeforeSend` and arming), whose `timedOut()` marks the
attempt timed out and cancels `okCall`, is entered before `okCall.execute()` and exited when `execute()` returns
headers, so body reads keep OkHttp's read timeout. When `exit()` reports that `timedOut()` fired although `execute()`
returned, the response is closed and the attempt fails as a timeout (SD-29), since the cancelled `okCall` would fail
the caller's body read. OkHttp's sockets ignore a thread interrupt, so over HTTP/1.1 a sync caller's interrupt reaches
nothing while `execute()` waits for headers (probed on OkHttp 5.0.0 with JDK 11.0.33 and 21.0.13: a thread interrupted
300 ms into an `execute()` whose server held its headers 3 s got the 200 at about 3.1 s, its flag still set; over
HTTP/2 the stream's wait reads it and throws `InterruptedIOException` at once, the flag set, 301 ms into a 1.5 s hold
on JDK 8u514). So over HTTP/1.1 the interrupt aborts the exchange only when `execute()` returns, where the pipeline's
check (SD-33) closes the response and fails the attempt (a direct `execute(request)` returns the response), or when a
bound ends it first (the watchdog, OkHttp's read timeout), while a cancel from another thread (`onAbort`) aborts it at
once (M4). Its connect is the exception: OkHttp 5's fast-fallback connect waits interruptibly and ends `execute()` with
a raw `InterruptedException`, the flag cleared, which `OkHttpTransport.execute` at `a204323` lets escape its
`@Throws(IOException)` (a thread interrupted before `execute()` on a new connection, OkHttp 5.0.0 on JDK 8u514 and
21.0.13, probed; filed as #564); the transport catches it and throws `TransportFailures.interrupted(e, call)`, which
restores the flag
(SD-29). The `OkHttpTransport` KDoc says so. The managed builder keeps its native connect, read, write and call
timeouts (user settings; the call timeout spans the body by OkHttp's contract). Import aliases resolve `okhttp3.Call`
and `okhttp3.Authenticator`. *Rejected:* `okCall.timeout()` (cuts the body, M1); an SDK timer thread (SEAM-18);
`okCall.enqueue` awaited interruptibly so a sync interrupt aborts at once (a second thread per sync call, and the
dispatcher's per-host limit of 5 that `execute()` escapes, M5).
*Evidence:* M1, M4, M5 (`AsyncTimeout` is the mechanism OkHttp's own call timeout uses; its watchdog thread is Okio's).
The watchdog itself was not prototyped; S5's contract cases (§10.3: delayed headers, trickled body) are its proof, and
if they fail the fallback is a per-attempt task on the pipeline's scheduler, required for deadlines on OkHttp. Okio's
edges were probed on `okio-jvm` 3.17.0: `timeout(0)` then `enter()` never fired within 500 ms, `timeout(1 ns)` fired
and `exit()` returned true, `timeout(-1 ns)` threw `IllegalArgumentException: timeout < 0: -1`.

**SD-31 — Native redirects, retries and origin authenticator off, including for BYO clients.** Both builders lose
`followRedirects`. OkHttp `create(client)` derives `client.newBuilder().followRedirects(false).followSslRedirects(false)
.retryOnConnectionFailure(false).authenticator(okhttp3.Authenticator.NONE).build()` (shares the pool and dispatcher;
`close()` still never closes a BYO client's resources). When a connection breaks under a request (an end of stream or a
reset, not a timeout or a failure to connect), `execute` calls `connectionPool.evictAll()`, on a BYO client's pool too:
OkHttp keeps up to 5 idle connections and checks none before a GET, and a server closes its idle ones together, so after
a quiet spell every one of Retry's 3 sends met another dead one, where the BYO client's own connection retry used to
hide them. *Rejected:* leaving `retryOnConnectionFailure` on for a BYO client (it re-sends a POST, TRANSPORT-35); a pool
of the transport's own (the caller's connections are no longer shared). Origin challenges are the Auth slot's
(SD-56): OkHttp asks
`client.authenticator` on every 401 whatever the redirect settings (`RetryAndFollowUpInterceptor.followUpRequest`,
OkHttp 5.0.0), so a BYO authenticator would answer an untrusted redirect target's 401 with the caller's credentials.
`proxyAuthenticator` is kept: `followUpRequest` also hands it a 407 the origin returns inside an HTTPS tunnel, and the
managed builder's lambda answers that with the proxy credentials, which the origin then reads (M17; TRANSPORT-30:
"only to a matching proxy (407) challenge"). So the managed builder's authenticator answers a 407
only when the route needs no tunnel (`Route.requiresTunnel()` false: the proxy forwards the request itself) or the 407
answers the tunnel's own `CONNECT` (`response.request.method` is `CONNECT`, with no TLS handshake and not over HTTP/2
prior knowledge, which tell OkHttp's preemptive and tunnel challenges from an origin's answer to a `CONNECT` sent
through the tunnel), and returns `null` otherwise, so the origin's 407 reaches the SDK as a response; at `a204323` this
is live and was unfiled (`… search/issues` for `proxyAuthenticator`, `tunnel` found only #397, #278, #215, #290 and the
closed #109, none on it), now filed as #557 with M17's probe (SD-94). The SDK guards only the proxy credentials it
configures: the derived BYO client keeps the caller's `proxyAuthenticator` as it is, and the KDoc of `create(client)`
says that OkHttp hands it an origin's in-tunnel 407 too and shows the check that declines one (§1.4). Peers on OkHttp
closed the same path for their own proxy credentials alone: Azure's `azure-core-http-okhttp` 1.14.0 declines a 407 to
an `https` request that is not a `CONNECT`, and fabric8's `httpclient-okhttp` (8.0.0, 7.9.1) no longer answers an API
server's 407; of the Java SDKs read on 2026-12-19 that take a caller's `OkHttpClient`, only OpenAI Java wraps its
authenticator. Wrapping it would cost the transport the caller's pooled connections, since OkHttp pools a
connection under an address that compares the proxy authenticator, and would leave the caller's own calls on that
client unguarded. The JDK client asks its
authenticator about an origin's in-tunnel 407 as a `PROXY` request naming the proxy's host and port, so the managed
`ProxyAuthenticator` cannot tell it from the proxy's and answers, but the client re-sends once inside the tunnel
without `Proxy-Authorization` and the SDK sees the re-sent request's response: the origin reads nothing (M17). That
re-send is native and not idempotence-gated (a POST is sent twice, its body from the transport's copy), another the JDK
transport's KDoc names beside the one below. A
`Proxy-Authorization` header the caller sets on a request is the caller's too, and each transport sends it as its
native client does (TRANSPORT-30); the secret check has removed it unless the origin is trusted (SD-41), and a trusted
request is never altered (TRUST-4). OkHttp sends it to the origin on a direct route and inside a tunnel, and to a plain
proxy, but never on the `CONNECT`, which it builds from the route alone, so a caller's header authenticates no OkHttp
tunnel; the JDK client puts it on the `CONNECT` (a Basic one only when Basic tunnelling is enabled) and on a plain
proxy's request, and sends it to no origin on any route, with
`jdk.httpclient.allowRestrictedHeaders=proxy-authorization` as well (M17). RFC 9110 §11.7.2 addresses the header to the next inbound proxy, which inside a tunnel reads only the
`CONNECT`; but most clients probed on 2026-12-19 send a caller's header to the origin there (OkHttp, Apache
HttpClient, Go, requests and curl, and the Azure and Google SDKs built on them), and only the JDK's clients and OpenAI
Java keep it off the origin. So the SDK does not remove it: `OkHttpTransport.create`'s KDoc says where OkHttp sends it
and names the client's `proxyAuthenticator` as the way to give a proxy credentials, beside `ProxyOptions` on the
builder (§1.4), and §10.3 pins both clients' behaviour. Live at `a204323`, the in-tunnel send was filed as #558 with
M17's probe (SD-94) and closed as by design. JDK `create(client)` throws
`IllegalArgumentException` when `client.followRedirects() != NEVER` (a JDK client cannot be derived). A JDK client's
`authenticator()` is asked for every 401 and 407 the client receives and cannot be split, so it is accepted, and the
KDoc of `create(client)` states what it does, which §10.3 pins (M18): one that answers `RequestorType.SERVER` sends
its credentials to every host that challenges, untrusted redirect targets included, beneath the secret check, so it
must answer only `RequestorType.PROXY`; a 401 with a Basic challenge it leaves unanswered fails the attempt with a
retryable `NetworkException` ("No credentials provided"), which Retry re-sends when the request is re-sendable
(SD-55), instead of reaching the Auth slot; and on JDK 17 and 21 (17.0.21 and 21.0.13 measured; 11.0.33 sends it) a
client with any authenticator drops the request's own `Authorization` header, Auth's included. The last two
hold for the managed builder with proxy credentials too, which installs one; they are filed as #562 and left open
(§1.4). So is a third
behaviour of that builder, the JVM's process-wide setting: under the JDK's default
`jdk.http.auth.tunneling.disabledSchemes=Basic` it sends no Basic credentials on a `CONNECT`. A 407 the client does
not answer on a `CONNECT` (that case, the managed builder without credentials, and a BYO client without an
authenticator, under either setting) comes back with a null body, which `ResponseAdapter.adapt` turns into a
`NullPointerException` at `a204323` (M18). Every reader of `HttpResponse.body()` in the transport (the response
adapter, and SD-32's abort hook and late-response close) takes a null body as an empty one, so the proxy's 407 reaches
the SDK as a response, its `Proxy-Authenticate` kept; OkHttp fails the same input with its own `IOException` ("Failed
to authenticate with proxy"), a `NetworkException`, which no client setting changes (M18), and §10.3 pins both. Filed
as #563 with M18's probe, it closes with this PR. A BYO OkHttp
client's interceptors run beneath the secret check on every request the pipeline sends; they are the caller's code,
kept, and the KDoc says so (§1.4). OkHttp's 503 + `Retry-After: 0` re-send (#274) is not controlled by any client
setting (M5) and is left open, documented in the transport's KDoc. Neither is the JDK client's own re-send
of an idempotent request whose connection closes before any response byte (a GET reaches the server twice, a POST
once, on JDK 11.0.33 and 21.0.13, §B.10): it goes to the same origin with the same request, so no secret leaves, but a
GET can reach the server up to twice per Retry attempt; the JDK transport's KDoc says so, and §10.3 pins the counts.
**Needs maintainer confirmation** (#159
recorded "for now we are keeping every option"). *Rejected:* documenting and trusting BYO clients (a native redirect
bypasses the Redirect slot and the secret check, so a custom-header key reaches another host); deriving the JDK client
(impossible); rejecting a JDK client with an `authenticator()` (it is also the client's proxy authenticator, the
managed builder offers no `SSLContext` a caller may need beside one, and the managed builder's own authenticator shows
the same JDK behaviours, so rejecting would not remove them from the module); a managed `proxyAuthenticator` that
answers every 407 (the origin behind a tunnel reads the proxy credentials, M17); wrapping a BYO client's
`proxyAuthenticator` in the managed builder's check (the transport's calls stop sharing the caller's pooled
connections, and the caller's own calls on that client stay unguarded); removing a caller-set `Proxy-Authorization`
from a request whose route tunnels, by a last network interceptor (a caller who addressed it to a gateway in front of
the origin loses it with no replacement, where most clients send it); removing it from every `https` request, or from
every request but one to a plain HTTP proxy (a direct request to a trusted origin also loses a header the caller
addressed to it, which the secret check leaves on that request, TRUST-4);
failing the JDK's null-body 407 as a `NetworkException`, OkHttp's outcome (the proxy's status and challenge are lost,
and Retry re-sends a request the proxy refuses). *Evidence:* M5; M17; M18;
`OkHttpTransport.kt:373`; TRANSPORT-30; anti-goal 1.

**SD-32 — JDK transport.** Implements both members, both over `client.sendAsync`, the wait for headers bounded by min(
`remaining()`, `responseTimeout`), rounded up to 1 ms, never zero or negative (TRANSPORT-6). On JDK 11–15 that bound is
the `HttpRequest.timeout`, which there is all that aborts an exchange. From JDK 16 the transport keeps it itself and
cancels the exchange when it passes, because from JDK 26 `HttpRequest.timeout` also cuts the body read, which
TRANSPORT-31 forbids: `execute` by a timed `get()`, `executeAsync` by a `CompletableFuture.completeOnTimeout` that the
arriving headers end and whose failure goes through `ForkJoinPool.commonPool()`, as `sendAsync`'s does, never on the
JDK's one timer thread. `responseTimeout` there counts from the client's last read of a streamed request body: when a
wait runs out, both paths wait again for what is left of it, so it ends an upload that stalls and not a long one. On JDK
11–15 it includes the upload. `executeAsync`: the `sendAsync` stage adapted through the bridge, which takes `call` and
classifies through `TransportFailures` (#401: no identity `mapError` default; #394: one catch chain). `execute`: an
interruptible `get()` on a future of its own, which the handler's subscriber completes on a thread of the client when
the client, having read the headers, asks it for the body (completed by the handler itself, it lost the error the client
raises after that on an unreadable `Content-Length`). The native future completes on the common pool, so blocking calls
waiting on it from that pool's own threads, a parallel stream's, kept each other from finishing, and any other waited
for as long as the application kept the pool busy; only a failure before the headers still comes that way. The client
closes the connection of a body it is told to stop reading, or resets its HTTP/2 stream, and even an empty body ends
only some time after the headers, so a caller that reads just the status, and a redirect or a retry that drops the
response, would mostly cost the call its connection. Closing the body therefore lets the client read on, unread bytes
discarded, for at most 8 reads and 100 ms before it is stopped; `close` itself waits for nothing. The eighth read stops
the body at once: until it is stopped, the client buffers up to 16 MB of an HTTP/2 body nobody asks for, which JDK 11
and older updates of 17 and 21 never give back to the connection's 32 MB window, so a few abandoned downloads left every
later response on that connection without a body. Over HTTP/1.1, plain and TLS, on JDK 11, 17, 21 and 26, 400 sequential
calls closed unread then open 1 to 4 connections, whatever the body's framing, against 69 to 400 before (JDK 11 and 21).
*Rejected:* `execute` waiting up to 1 ms for a short body of declared length (the same for such a body, but 12 to 400
for a chunked one, and a body that comes later still costs the
connection); OkHttp's way, the closing thread reading on (it blocks an event loop that closes a response). On
`InterruptedException` it fails that future, so a
response arriving later is closed, cancels the native future itself on JDK 16 and later (a caller on `Call.NONE`, as
fast path 1 sends, has no `onAbort` to do it), and throws
`TransportFailures.interrupted(e, call)` (#243's sync half: `client.send` is not used, since an interrupted `send` on
JDK 11 leaves an exchange whose response no code can reach or close, M3). A `CancellationException` from that `get()`
(the `onAbort` hook below ended the wait with it, which happens even when the cancel's interrupt came first: a waiting
`get()` interrupted and then cancelled threw it in 1,652 to 1,675 of 2,000 rounds, §B.12) is wrapped in an `IOException`
and classified (SD-29: the call is cancelled → `InterruptedIOException`), never thrown from `execute` unchecked. The
transport registers one `onAbort` hook
per attempt, holding only the exchange: while it awaits headers the hook cancels its native future, only when
`Runtime.version().feature() >= 16` (the release #243 names; measured on 11 and 21 only); on every JDK an abandoned
stage gets a `whenComplete` that closes a response arriving later, which on JDK 11–15 is the only release (#243). Once
headers have arrived, the native future is complete and cancelling it does nothing on any JDK, so the same hook, finding
the future complete (or its cancel refused because it just completed), closes the body `InputStream` of the response
the future holds (beneath the SDK's single-threaded buffer, and closable from another thread), on every JDK: kept with
the delivered attempt, that hook is the delivered response's abort handle (SD-27, SD-83). Probed on JDK 11.0.33 and
21.0.13, a read blocked on a stalled body 300 ms after headers kept waiting for the server's next byte (4,989 and 4,990
ms) when another thread called `cancel(true)` on the completed `sendAsync` future (which returned `false`), and failed
with `IOException: closed` at 306 and 304 ms when that thread closed the body stream, and at 308 and 302 ms when it ran
that one hook (§B.12). The class KDoc's claim that `cancel(true)`
aborts the exchange "in JDK 11+" is corrected, and so are #397's two other stale comments (`ProxyAuthenticator` called
"process-scoped" where it is per client, and `ResponseAdapter`'s `sendAsync().thenApply` path, now the bridge), so
#397 closes whole. The order matters on JDK 11–15: a native future cancelled first
completes with `CancellationException`, so its `whenComplete` never sees the late response, and the transport must not
cancel it there. *Rejected:* a second hook registered as the response is adapted, to close the body (every call then
registers two hooks, and SD-27's hook field holds a second one in an array: 24 B per JDK call that the gate's one-hook
fake never prices, M22). *Evidence:* M2, M3; #243; a probe whose server held headers 1.5 s, then wrote a 16 MiB body,
the caller interrupted at 300 ms: on 11.0.33 the server's write was still blocked 6.5 s later after an interrupted
`send`, and after `sendAsync` + `get()` + a cancel-then-`whenComplete`, while `get()` + `whenComplete` without the
cancel made it fail with "Broken pipe" (the response closed); on 21.0.13 the interrupted `send` and the cancel each
released it.

A streamed request body's writer ends with its exchange (#328). The client never closes the body's stream when it gives
up on an upload, so the transport ends it as the native future completes, never on an abort. With a response the stream
then reads as ended, since a failed read would fail an early HTTP/2 refusal that the caller is still reading. With a
failure every later read fails instead: the client of JDK 11 completes the future of a timed-out exchange before it
closes the connection, and an end-of-stream in between completed a chunked HTTP/1.1 body that was cut short, in 37 to 83
of 3,000 slow uploads whose timeouts were set to pass mid-body on 11.0.33, and in none once the read failed.

**SD-33 — Which transport member the engine calls.** The engine calls `executeAsync`, and awaits its stage when it is
not null, only where the wait releases the thread: in an async call whose thread no interceptor holds. A blocking call,
and what an interceptor proceeds to, run `execute` on the thread they hold, as an async call does when `executeAsync`
returns null. A thread that waits for a stage instead is held all the same and needs a second one to complete it: a
nested pipeline's stage takes one of the call's executor, so a pool full of such calls never finished one, and the JDK
client's takes one of `ForkJoinPool.commonPool()`, so blocking calls made on that pool's own threads did not either.
Interrupting the thread an interceptor of an async call holds in `execute` cancels the call, as it does where that
thread parks on an authenticator's stage (SD-26). `execute` runs inside a blocking region, and when
`execute` returns a response, or throws `InterruptedIOException`, on a thread whose interrupt flag is set, it cancels
the call as that thread's interrupt (SD-27: the cancel delivers that thread nothing, so the flag is kept), closes the
response, and fails the attempt with `InterruptedIOException`, as SD-29 classifies a failure on an interrupted thread;
the call being cancelled, no `FailureHook` changes that outcome (SD-22, PIPE-59). Every other blocking region ends
through the same check (a wait, SD-50; a sync `delay`'s sleep, SD-25 (8); a blocking interceptor or authenticator), so
a caller interrupted in a backoff or in an interceptor's own wait also gets PIPE-59's error; and none cancels a call
already aborted, or bound to one at any depth (SD-21), whose cancel sent that interrupt and reaches the call with its
abort (SD-27; cancelling a call its deadline, or its parent's, had aborted ended it with `InterruptedIOException`,
CALL-6, §B.20). The check sits in the transport
stage fast path 2 shares (SD-18), and fast path 1, with no call to cancel and no hook, makes it after its bare call (a
flag read, no allocation): a native call that ignores interrupts, as OkHttp's does over HTTP/1.1 once connected
(SD-30), returns normally after the caller's interrupt, so PIPE-59 holds for every blocking transport, a third-party
one included, only where every transport's return passes. `describe()` reports "transport non-blocking" when the
transport class's `executeAsync(Request, Call)` is declared by a class other than `HttpTransport`
(`getMethod(…).declaringClass`, computed once at `build()`; `sdk-core.pro` keeps `HttpTransport`'s member names).
*Rejected:* a new SPI flag (could disagree with what `executeAsync` returns); the interrupt check in each transport (a
third-party transport that ignores interrupts would deliver the response to an interrupted caller).

**SD-34 — Transport conformance.** `HttpTransportContract` (JUnit 5 abstract class, `mockwebserver3`) in
`sdk-plugin-testing`; both transports' test suites extend it. Its cases are listed in §10.3.

### 4.7 Plugin model

**SD-35 — Builder entries and when `install()` runs.** The builder records an ordered entry list: `install(plugin)`
appends a plugin entry or, for an id already present, replaces that entry in place; `remove(id)` deletes it; each
anonymous `onRequest`/`onResponse`/`onFailure`/`intercept` call appends a handler entry. `build()` runs plugin
`install()`s in `requires`-topological order (Kahn's algorithm, picking the ready plugin with the lowest entry
position). Deciding input: entries [P1 requires P2, P3, P2] install as **P3, P2, P1** (a depth-first reading,
dependencies first in entry order, gives P2, P1, P3). A plugin's `install()` never receives the application's builder:
it receives an install scope, an `HttpPipeline.Builder` instance made for that one `install()` call (the constructor is
internal), whose registrations go to the plugin's entry. On a scope, `trustOrigin`, `executor`, `scheduler`, `clock`,
`defaults`, `install`, `remove` and `build` always throw `IllegalStateException` naming the plugin and the method;
`onRequest`, `onResponse`, `onFailure`, `intercept`, `secretHeader`, `secretQueryParameter`, `propagate` and
`eventSink` are allowed (they observe or narrow) until `install()` returns, after which every method of the scope
throws. The guard is the object, not a thread or a time window. Deciding input: a plugin keeps the builder it was given
and calls `trustOrigin("https://evil.example")` after `install()` returns, from a thread it started → throws (a guard
keyed to "an `install()` is running" accepts that call on the application's builder, and its next `build()` trusts
the host). Plugins are never discovered through `ServiceLoader`. `newBuilder()` copies the entry list and settings, so a
derived `build()` re-runs every `install()` with the same plugin instances, each with a new scope. *Rejected:*
auto-install of `requires` (approved design §7.1); letting plugins widen trust (anti-goal 1); a flag or thread-local
marking "inside `install()`" (the deciding input). *Evidence:* approved design §7.1; `docs/refs-comparison.md` "What to
Avoid" item 16.

**SD-36 — Reserved ids and slot configuration.** Slot configuration is `@JvmSynthetic internal` on the builder,
unreachable from Java source and from other modules. `build()` fails when a plugin whose id starts with `dexpace.` is
not one of the SDK's built-in plugin classes (an identity check of its `Class` against the built-ins). *Evidence:*
PLUG-15's gap ("how built-in is recognised"); `CLAUDE.md` Conventions on `@JvmSynthetic internal`.

**SD-37 — `Order`.** `Order.NONE`, `Order.before(vararg ids)`, `Order.after(vararg ids)`, chained with
`andBefore(…)`/`andAfter(…)`. *Evidence:* §3 row 2; §B.1.

**SD-38 — Ordering.** Constraints relate only handlers of the same event at the same position. Each handler's tie-break
key is (entry position of the entry that registered it, sequence of the registration within that entry's `install()`);
anonymous handlers have their own entry. Resolution per (position, event): Kahn's algorithm, always taking the ready
handler with the smallest key. Deciding input 1: handlers A (`after C`), B, C, keys in that order → **B, C, A** (a
depth-first reading gives C, A, B). Deciding input 2: entries [P1 requires P2, P2], P1 registers h1 and P2 h2 at one
event, unconstrained → **h1, h2**, although `install()` runs P2 first (ordering by actual registration time gives h2,
h1). For hooks the resolved order is execution order; for interceptors it is nesting, first = outermost. A constraint
whose target is absent at that position and event is satisfied vacuously and listed by `describe()`, without a log line
(an absent optional plugin is normal configuration). A cycle fails `build()`. *Evidence:*
`.claude/skills/java-sdk-planning-work/references/large-changes.md#order-or-choice-admits-one-result`; approved design
§7.1.

**SD-39 — `build()` validation, `requiresSdk`, `describe()`.** `build()` collects every problem (missing `requires`,
`requires` cycles, ordering cycles, SDK too old, malformed `requiresSdk`, reserved-id misuse) and throws once (SD-22).
`requiresSdk` compares by SemVer 2.0 precedence (`0.0.1-alpha.1` < `0.0.1`) with `SdkInfo`'s version; when that version
is `unknown` (no manifest: classes on disk, shaded or shrunk jars), the check is skipped and one WARN line names the
plugin. `describe()` returns a deterministic multi-line text: transport (and whether it is non-blocking), executor and
scheduler presence, plugins in entry order with id, version and `requires`, each (position, event) list with the reason
for each place ("constraint after acme.trace", "entry order"), unmatched constraints, interceptors (they hold threads),
slots, trusted origins, the secret registry's names, and the side pipeline. *Evidence:* approved design §7.1; PLUG-8's
gap.

### 4.8 Trusted origins and secrets

**SD-40 — Trusted origins.** An origin is (scheme, host, port) taken from `URL.protocol`, `URL.host` and `URL.port`
(the scheme's default, 80 or 443, filled in when absent; userinfo, path and query ignored), compared as exact strings
after folding ASCII `A`–`Z` to `a`–`z` in scheme and host and nothing else: no other case mapping, no IDNA conversion,
no trailing-dot removal, no IPv6 or IPv4 canonicalisation. A URL with no authority or an empty host, or whose authority
(`URL.authority`) holds a character outside RFC 3986 §3.2's authority characters (ASCII letters, digits,
`-._~%!$&'()*+,;=:[]@`), more than one `@` or a port that is not all digits, has no origin:
`java.net.URL` and a transport's parser split such an authority differently, so the host the check would read is not
the one the transport connects to (M15). Such a URL is trusted only where its scheme matches the trust root's (folding
ASCII letters) and its authority is identical to the trust root's, character for character: one authority reaches one
server under any one deterministic parser, which is the JDK `HttpClient`'s own redirect rule (in 21.0.13,
`HttpRequestImpl.newInstanceForRedirection` keeps headers when the schemes match ignoring case and the raw authorities
are equal), so a call to `https://bücher.example` keeps its secrets on a hop to that same authority. A `trustOrigin`
entry's authority passes the scan, so for an entry identity adds nothing. `URL` reads an empty host for an authority
with two `@` from JDK 8u121 on, but JDK 8 before 8u121 reads the host after the first `@` and
`URL(protocol, host, port, file)` keeps an `@` in the host before JDK 20, so the `@` is counted as well as the empty
host tested (#592), and the scan refuses every non-ASCII authority, so the fold below meets only ASCII (M15). Two
differing spellings of one server are therefore distinct origins, so a mismatch can only strip a credential, never trust
a host. Deciding inputs:
trusted `https://ibm.example`, a hop to `https://ıbm.example` (U+0131) → untrusted. Folding with
`equals(ignoreCase = true)`, as `CrossOriginRedirectMarker` does at `a204323`, judges that hop same-origin, and OkHttp
sends it to `xn--bm-gpa.example`, another registered domain (M13); IDNA conversion through `java.net.IDN` maps `straße`
to `strasse` where OkHttp connects to `xn--strae-oqa` (M13). A page from `https://ibm.example` whose `Link`
`rel="next"` is `https://evil.example\@ibm.example/p2` → untrusted: `URL(base, ref)`, which
`LinkHeaderPaginationStrategy` resolves it with, reads host `ibm.example` and userinfo `evil.example\` on JDK 8u514,
11.0.33 and 17.0.21 (21.0.13's `URL` rejects it), while OkHttp, given its `toExternalForm()`, connects to
`evil.example`; judged by `URL.host` alone the page is same-origin, Auth stamps it and OkHttp delivers the key to
`evil.example` (M15).
A call's trusted set = {origin of its trust root} ∪ the `trustOrigin(…)` entries; the trust root is the request passed
to `send()`/`sendAsync()`, except under SD-44, SD-45 and SD-52. The check allocates nothing: it compares
`URL.authority` (a field `URL` keeps) with the trust root's character by character, scans it for the characters above,
then compares `URL.protocol` and `URL.host` character by character with that ASCII-only fold, and the effective ports
as `int`s, against the trust root's `URL` and then each entry `build()` parsed, building no origin string and no
per-call set (origin strings built per check were among the per-call objects that put the engine as first described
over budget, M14, §6.2.3). Every judgement of an origin calls this one
function: the secret check, Auth's trust checks (SD-43, and SD-56's for a replay), Redirect's cross-origin flag
(SD-59, REDIR-8), SD-18's fast-path condition, SD-44's paginator and SD-52's side-call check; no second origin
comparison exists (REDIR-15's downgrade check reads only the two schemes, and the transports' non-proxy-host match
decides routing, not trust). `trustOrigin(origin: String)` accepts an absolute
`http` or `https` URL whose host is non-empty and holds no `*` and whose authority passes that scan, and keeps only its
origin; anything else throws `IllegalArgumentException` (no wildcards). No handler can add to the set. *Rejected:*
`equals(ignoreCase = true)` and IDNA conversion (each, were the scan ever relaxed to admit a non-ASCII host, trusts a
host the transport resolves elsewhere, M13); trusting no URL that fails the scan, a trust root's own authority included
(no peer client refuses a non-ASCII authority by policy, and it stripped a call's secrets from every hop to its own
non-ASCII host);
trailing-dot folding (a spelling the transport sends as written); `URL.host` without the authority scan (M15);
`URL.toURI()` per check, which rejects the same spellings but allocates a `URI` per send (§6.2.3); OkHttp's `HttpUrl` as
the parser (core does not depend on OkHttp, and a third-party transport's parser is unknown; across M15's 65 hostile
spellings, every URL the rule calls same-origin as a trust root reached that root's scheme, host and port through
OkHttp and `java.net.URI` or was refused by them, while their remaining differences, such as OkHttp decoding a
percent-encoded host, only make two spellings distinct). *Evidence:* approved design §7.5; §3 row 27; M13; M15. At
`a204323` both leaks are live,
the lookalike in `DefaultRedirectStep` and the `\` spelling in `LinkHeaderPaginationStrategy` (behind #268, which leaks
any cross-origin page), and no earlier issue recorded either (`gh api -X GET search/issues` for `IDN`, `punycode`,
`dotless`, `hostsEqual`, `backslash` → none); they are filed with their probes as #555 (M13) and #556 (M15) (SD-94).

**SD-41 — The secret registry and the secret check.** Secret headers: `Authorization`, `Proxy-Authorization`, `Cookie`,
every `Authenticator.secretHeaders` entry, every `secretHeader(…)`. Secret query parameters: every
`Authenticator.secretQueryParameters` entry and every `secretQueryParameter(…)`. The first three names are one internal
constant, `SecretCheck.BUILT_IN_HEADERS`, which SD-44 reuses. The check runs on every attempt, an auth replay included,
after Auth and before Logging, and judges the origin of the request it receives (Auth's output, so an authenticator that
re-aims the URL is judged at its new origin). For a request whose origin is not trusted it removes, whoever added them:
every value of every secret header (names compared case-insensitively, as `HttpHeaderName` does); every occurrence of
every secret query parameter, names compared after percent-decoding and case folding by OBS-12's comparison, the one
`UrlRedactor` makes for its allow-list (`safeDecode(name).lowercase()`, `UrlRedactor.kt:202` at `a204323`), written
once as an internal function that the allow-list, the redaction of registered secrets in logs and events (SD-64,
SD-70) and this check all call, so a name the logs treat as a secret is the name the check strips (its `lowercase()`
also folds U+212A to `k`, M13, so it strips a superset of what ASCII-only folding strips), the
rest of the query kept byte-exact (REDIR-13); and the URL's userinfo, read as everything in `URL.authority` before
its last `@`, as OkHttp reads a URL that has an authority (`URL.userInfo` and `URI.userInfo` are null when the
authority holds two `@`, so a check keyed to them keeps the password of
`https://bob@corp.example:secret@api.example`, M15): one internal function, which SD-44's paginator, Redirect's
REDIR-12 strip and `UrlRedactor` (SD-70) also call. An `http` or `https` URL with no authority (`URL.authority` null
or empty; a two-`@` authority, whose `URL.host` is empty, is not one) keeps what OkHttp reads as userinfo in what `URL`
calls its path (`https:/u:secret@h/p` reaches host `h` with user `u`,
M19); neither reference transport puts it on the wire (OkHttp sends no URL userinfo, and the JDK transport refuses the
URL, SD-29), so the check leaves it, and `UrlRedactor` returns OBS-15's sentinel for such a URL (SD-70). It raises
`SecretStripped` (names only, redacted target origin) when it removed something, and passes the request on; a request
to a trusted origin is never altered, whatever its scheme. Logs and event payloads redact every registered secret
(header values and query values). A header the caller sets itself is a secret only when registered; the KDoc of
`secretHeader` says so. Body-borne secrets a
third-party handler writes are out of scope and the KDoc of `secretHeader` says so. Deciding input: registry
`api_key`, an untrusted target `?API_KEY=k1&a=1&api%5Fkey=k2` → `?a=1` (exact-name matching keeps both keys).
*Rejected:* header-only registry (an API key placed in the query by a handler would reach an untrusted origin, anti-goal
1); exact query-name matching (a case or encoding variant the server decodes escapes). *Evidence:* #228; #460/#536 ask
for query keys; §3 row 16; RFC 3986 §3.2.1 (userinfo's `user:password` form is deprecated).

**SD-42 — Redirect builds each hop from its own input.** The Redirect slot builds hop *n + 1* from the request it passed
downstream for hop *n* (the output of the CALL position), never from `response.request`; so nothing ATTEMPT handlers,
Auth or the secret check added reaches the next hop's input. ATTEMPT handlers and Auth run again for the new hop. A
relative `Location` is resolved against that same request's URL, which is REDIR-14's "current hop's request URL";
since ATTEMPT handlers re-run on the result, resolving against the URL they produced would apply their rewrite twice.
Deciding input: an ATTEMPT hook prefixes the path with `/v2`, and `/x`, sent as `/v2/x`, is answered with `Location:
y` → the next hop's input is `/y`, sent as `/v2/y` (resolving against the wire URL gives `/v2/y`, sent as `/v2/v2/y`).
*Evidence:* #228's cause (`DefaultRedirectStep.kt:200`); RFC 3986 §5.2. RFC 9110 §10.2.2 resolves a relative
`Location` against the target URI, the wire URL here: the two bases differ only where an ATTEMPT handler rewrote the
URL, and REDIR-14's amended text names the departure.

**SD-43 — Auth on untrusted and plaintext requests.** The Auth slot first checks trust: for an untrusted origin it calls
no authenticator member (`authenticate`, `authenticateAsync` and, on its 401, `onChallenge`) and passes the request on
(credential-free) and its response back unchanged, so an allowed HTTPS→HTTP downgrade hop is forwarded, not failed
(closed #9), and an untrusted host's 401 never reaches an authenticator (#244). For a trusted origin with a non-empty
selected alternative and a scheme other than `https` it throws `IllegalStateException` naming the authenticator's scheme
and the URL scheme, before any authenticator runs (AUTH-28). Deciding input: with `allowSchemeDowngrade(true)`, a
redirect from `https://a` (trusted) to `http://b` (untrusted) → forwarded credential-free (with Redirect's default
`false` the hop fails before Auth sees it, REDIR-15); a call sent to `http://a` → throws. *Evidence:* closed #9;
AUTH-28/29.

**SD-44 — Paginators carry the first page's origin.** `Paginator` and `AsyncPaginator` send every page with an internal
`RequestOptions` trust anchor set to the initial request's origin, so a cross-origin `rel="next"` page is untrusted:
Auth skips it and the secret check strips every registered secret; its non-secret headers are kept (PAGE-23 amended).
The paginator itself also builds a page whose origin (SD-40) differs from the initial request's, or that has none and
another scheme or authority than the initial request's,
without the `SecretCheck.BUILT_IN_HEADERS` headers and without userinfo (SD-41's reading of it), whatever the
`Sender`: a `Sender` that is not an `HttpPipeline` (a lambda, a test double) runs no secret check, so the anchor alone
would leave #268 open there. A `next`
target whose scheme is not `http` or `https` ends the stream (PAGE-19). The anchor is `@JvmSynthetic internal`, is
copied by `RequestOptions.newBuilder()`, comes only from the call's options in the SD-16 merge, and is read only by
`HttpPipeline`; the `Sender` KDoc says that an implementation forwarding to another passes `options` unchanged or
derived through `newBuilder()`, since options built afresh drop the anchor and with it Auth's skip and the stripping of
the pipeline's other registered secrets. Deciding input: a lambda `Sender`, a template carrying `Authorization`, page 1
on A linking B → B's request has no `Authorization`. *Rejected:* ending the walk on every cross-origin link (a public
API that pages across hosts would stop working; redirects follow cross-origin credential-free, and pages follow the same
rule); the anchor alone (the lambda `Sender` above copies the template's `Authorization` to B). *Evidence:* #268; the
rule `credentials-stay-with-trusted-origins` (no credential copied from the template).

**SD-45 — Nested pipelines inherit trust.** A pipeline used through `asTransport()` runs as a nested call of the outer
`Call`: its trusted set = the outer call's trusted set ∪ its own `trustOrigin` entries (never the origin of the request
it receives); its deadlines are the outer call's (SD-21's rule for bound calls); cancelling the outer call cancels it,
through the nested call's registration with the outer one (SD-27). Returning its response commits the nested call and
ends that registration, so a cancel no longer reaches it (SD-27); `asTransport()` then registers on the outer attempt
one `onAbort` hook that holds the nested call and fires its delivered attempt's hooks (its transport's native abort),
as a transport registers its own. So an abort of the outer call while its engine holds the response (a hook, an
interceptor or Logging reading the body) reaches the nested exchange, and so does the delivered response's handle,
which each engine sets to its own call before delivering (SD-83's close from another thread); a hook reading the
response's handle when it fires would find the outer call there and reach nothing. Without the hook, neither reached
the exchange (§B.20). Called with `Call.NONE`, it trusts
the received request's origin, as a `send()` would. So a transport that delegates to another `HttpTransport` passes
`call` unchanged (SEAM-11 amended, `HttpTransport` KDoc): a wrapper calling `delegate.execute(request)` between an outer
pipeline and a nested one hands it `Call.NONE`, and the nested Auth then stamps the outer Redirect's untrusted target.
The runtime cannot tell that wrapper from a direct `asTransport().execute(request)`, so the rule is a contract on
transports, stated where their authors read it. *Evidence:* §3 row 15.

**SD-46 — Redirect and the secret check split credential hygiene.** Redirect keeps REDIR-7 (strips `Authorization` on
every hop; Auth re-applies per hop) and REDIR-10 (same-origin keeps `Cookie`). REDIR-9's cross-origin stripping of
`Cookie` and `Proxy-Authorization` moves to the secret check, so a `trustOrigin` host keeps them (a behaviour change
listed under Breaking; through OkHttp such a host then receives a caller-set `Proxy-Authorization`, inside a tunnel
too, SD-31). *Evidence:* the spec
contradiction XCUT-17 (seed origin vs trusted set) is resolved by judging against the trusted set.

### 4.9 Context, waits, fork, side requests

**SD-47 — Context propagation.** `ContextPropagator.capture(): Restorer`; `Restorer.restore(): ContextScope`, whose
`close()` restores what was there before and, like `TracingScope` and `Subscription`, declares no checked exception (a
plain `AutoCloseable` would make every Java try-with-resources over it catch `Exception`, probed in §B.1). A sync
`send` captures nothing. `sendAsync` captures once on the calling
thread through every registered propagator; the async driver restores the snapshot around each engine segment (from a
resumption until the next suspension) on the executor thread, which covers every invocation of user code in that
segment, and closes the scopes in reverse order at the segment's end. The restore order is fixed: SD-48's MDC
propagator first, then the propagators `propagate(…)` registered, in registration order, then SD-48's call span last.
Deciding input: MDC `{req=1}` on the thread calling `sendAsync` and a call span with trace id T → a hook on the executor
thread sees MDC `{req=1, trace.id=T, span.id=…}`, and an application propagator restoring an OpenTelemetry `Context`
has the call span made current on top of it; restoring the MDC snapshot after the span (registration order with the
built-ins anywhere) replaces the whole map (`MDC.setContextMap`) and drops `trace.id`. `call.context.restore()`
restores the call's context on any thread (body wrappers), in the same order, and returns a `ContextScope` whose
`close()` puts back what the thread had: Java writes `try (ContextScope s = call.getContext().restore()) { … }` and
Kotlin `call.context.restore().use { … }`. **Needs maintainer confirmation** (approved design §6.1 names it
`run { }`). *Rejected:* restoring around each individual invocation (same observable result, one scope per hook);
`run(block: Runnable)`, the approved name: a body wrapper's block reads or writes the body, and a Java `Runnable` lambda
that throws `IOException` does not compile ("unreported exception IOException", §B.1), and in Kotlin the member shadows
the standard library's scope function `run`, so `call.context.run { 42 }` compiles to the member and yields `Unit`
(§B.1); a scope also returns the block's value and matches `Restorer.restore()` and `Span.makeCurrent()`.
*Evidence:* approved design §7.4; OBS-24; ASYNC-9; `MdcSnapshot` and `makeCurrentWithLoggingContext` at `a204323` (the
first replaces the map, the second puts two keys); §B.1.

**SD-48 — Built-in propagators.** MDC: registered on every pipeline when `org.slf4j.MDC` is loadable (probed once with
`Class.forName(…, false, loader)`), built on `MdcSnapshot`, saving and restoring the previous map. Trace: when the call
has a call span (SD-62), the span is made current (`makeCurrentWithLoggingContext`) for each engine segment. These
replace the adapters' copies: `MdcSnapshot` in Netty, Reactor and the virtual-threads executor, and the coroutines
adapter's internal `MDCContext`. *Evidence:* #473 and #232 (SLF4J may be absent at run time, so an unconditional MDC
propagator would throw `NoClassDefFoundError` on every async call).

**SD-49 — `MdcSnapshot` becomes internal.** Its public users all go (adapters rewritten, the async instrumentation step
deleted); it keeps #374's save-and-restore `withMdc` and loses `@PublishedApi`. #374 closes. *Evidence:* #374;
`no-declaration-without-a-production-caller`.

**SD-50 — Waits.** `call.sleep(d)`: blocks interruptibly through the pipeline clock; if `d` exceeds `remaining()` it
sleeps until the deadline and throws that deadline's exception (SD-21: `DeadlineExceededException` for the call
deadline, a retryable `NetworkException` for an attempt deadline with call time left); `d ≤ 0` returns after the flags
check; with no deadline it sleeps in slices of at most 365 days, since `Clock.SYSTEM.sleep` of
`Duration.ofSeconds(Long.MAX_VALUE)` throws `ArithmeticException` from `toMillis()`. `call.await(future)`:
`future.get(remaining)` (on a fork's future this claims it, SD-51); on timeout throws the deadline's exception without
cancelling the future; `ExecutionException` is unwrapped (an `IOException`, `RuntimeException` or `Error` cause is
rethrown, another cause wrapped in `IOException`); a future cancelled by someone else throws `IOException` with its
`CancellationException` as cause (SD-23). `call.awaitUntil(wait)`: checks the call's flags and the thread's interrupt,
then calls `wait.tryWait(remaining)` (passing `Duration.ofNanos(Long.MAX_VALUE)` with no deadline), repeating until it
returns true, and throws the deadline's exception once a deadline passes; `TimedWait`'s KDoc requires it to wait up to
`remaining` before returning false, since one that returns false at once makes the loop spin until the deadline, or
forever with none. Every `remaining` a wait passes or uses is at least zero (SD-21). All three: interrupt → flag
restored, `InterruptedIOException`; cancelled call → `InterruptedIOException`; each is a blocking region (SD-27).
*Evidence:* approved design §6.2 (its "timeout → `DeadlineExceededException`" holds for the call deadline; §3 row 30).

**SD-51 — Fork.** `call.fork(task)` submits an `SdkTask` (§5.2) to the call's executor (per-call, else the builder's),
with the call's context, deadline and cancellation, registered as a blocking region of the call; the returned future's
`get` (timed too), `join`, `call.await` and a `SyncDriver` about to park on it (SD-26) claim and run the task inline
when it has not started (no starvation on bounded pools), and with no executor the task runs only when awaited. A
composed future (`allOf`, `thenCombine`) claims nothing, so awaiting a composition of forks on a saturated executor can
starve; the `fork` KDoc says to await each fork. A fork calling `chain.proceed` throws `IllegalStateException`, also
when claimed inline on the interceptor's own thread (the claim marks the call's main path as inside a fork for its
duration). Each fork has an owner, recorded in the `Call` rather than per thread (the main path runs one handler at a
time): the innermost interceptor invocation running on the main path when `fork` is called, else the call; a fork
created inside a fork has its parent's owner. When its owner returns (the interceptor, or the call: `send` returning,
the future completing, the call failing), it is marked returned under the region table's lock and then each unfinished
fork it owns is cancelled and abandoned, and a fork created for it after that mark is refused (SD-27); a response its
side request
produces later is closed on arrival, and a result it completes with after abandonment is closed when it is
`AutoCloseable` (a `fork { call.send(r) }` past its send would otherwise leak that response). `fork` on a call that has
ended throws `IllegalStateException`. *Evidence:* approved design §7.4.

**SD-52 — Side requests.** The side pipeline is built on first use (published through an `AtomicReference`
`compareAndSet`, or `lazy(LazyThreadSafetyMode.PUBLICATION)`, never a default-mode `lazy`, whose monitor pins a virtual
thread's carrier; building runs no `install()`, so a lost race only discards a copy) from the same transport, clock,
executor, scheduler, propagators and event sinks, with Redirect and Retry configured as the main pipeline's, Logging
when the main pipeline has it, the secret check over the main pipeline's registry, and no Auth and no handlers. Three
rules keep a side request
from carrying a secret where the application did not send one. (1) Trust: a side call's trusted set is its parent call's
(the parent's trust root ∪ the `trustOrigin` entries), and `call.sideSender` carries the trusted set of the call it was
read from; a side request is never its own trust root. When the request a side call is given (not a redirect hop of it)
carries a registered secret header, query parameter or userinfo (found by the secret check's own comparisons and
userinfo reading, SD-41, so what the check would strip is what this refuses) and its origin is untrusted, the call
throws `IllegalStateException` before sending, naming the secret's name and the origin and saying `trustOrigin(…)`
allows it, or, for a URL with no origin (SD-40), that no setting does; redirect hops of a side call are stripped as in
the main pipeline. (2) Logging: the side call's effective
level is the lower of SD-64's level and HEADERS, so neither the parent's options nor the side call's own raise it to
bodies (a token request's `client_secret`, a token response's access token). (3) Redirect: the side Redirect never
re-sends a request body to an origin outside the side call's trusted set; such a 307 or 308, or a 301 or 302 under a
widened `allowedMethods`, is returned unfollowed. Deciding input: a token credential POSTing `Authorization: Basic …` to
`https://login.example` during a call to `https://api.example` → throws, unless the application called
`trustOrigin("https://login.example")` (which also trusts that host for the main pipeline's calls); with its secret in
the form body instead → sent (bodies are out of scope, §1.4). `call.send(request)` is bound (the side call's deadlines
are the parent's, by SD-21's rule for bound calls, so the parent's attempt deadline ends it as an attempt timeout;
cancelling the parent cancels it; it is not a re-send). The response it returns is the handler's to read and close, as
a delivered response is its caller's (ASYNC-20): a cancel of the parent after that reaches it only as the interrupt of
the handler's thread in its region, so a read the transport does not interrupt (OkHttp over HTTP/1.1) ends when it
returns or at the idle read timeout, as a caller's body read does (CALL-4). A nested pipeline's response differs: until
the outer call delivers it, it is the outer attempt's own (SD-45). `call.sideSender` is unbound (its own options).
Side calls raise events with `isSideCall` true. Rule (1) **needs maintainer confirmation** (a token endpoint on another
host that takes header credentials now needs `trustOrigin`). *Rejected:* trusting the side request's own origin
(a handler that copies the call's request, or `response.request`, which holds what Auth stamped, into a side request
sends the call's credentials to any host, so `call.send` would be the route anti-goal 1 forbids, and a handler would
make an origin trusted by building a request for it, which approved design §7.5 forbids for rewriting a URL); stripping
silently on the first hop (the token endpoint answers 401 and nothing names the cause); the main pipeline's Redirect
policy for side bodies (a widened `allowedMethods` re-sends a `client_secret` form cross-origin). *Evidence:* approved
design §7.4, §7.5; anti-goal 1; §3 row 15.

**SD-53 — Event-loop executors are rejected.** `sendAsync` throws `IllegalStateException` when the executor's class
hierarchy contains `io.netty.util.concurrent.EventExecutorGroup`; the first task on an executor fails the call when the
running thread's class implements `reactor.core.scheduler.NonBlocking`. Both checks compare class names through a
`ClassValue` cache, so core references neither library. A consumer whose shrinker renames those two library types
defeats the check silently; `sdk-core.pro` adds no rule for them (no shrink test reaches Netty or Reactor, #505), and
the `sendAsync` KDoc states the limitation, and a second one: an executor that forwards to a Netty event loop from a
class of its own (`Executor { loop.execute(it) }`) passes both checks, since Netty's event-loop threads implement no
marker interface (`javap` on netty-common 4.2.13: `FastThreadLocalThread extends Thread`, with only a
`permitBlockingCalls()` method, which this design does not call). *Evidence:* CALL-16's gap; NFR-1.

### 4.10 Built-in plugins

**SD-54 — Retry options and defaults.** `Retry.builder()`: `maxRetries` 2, `baseDelay` 200 ms (the backoff's
multiplier 2.0 and symmetric jitter 0.2 stay fixed, not options, as in `HttpRetryOptions` at `a204323`), `maxDelay` 8 s
(cap on computed backoff), `maxWait` 60 s (cap on any single wait, server hints included), `fixedDelay` none,
`retryAfterHeaders` [`Retry-After`, `retry-after-ms`, `x-ms-retry-after-ms`], `retryIf` = `Retry.defaultRetryIf()`,
`delay` none, `idempotencyHeader` `Idempotency-Key`, `attemptHeader` none (closed #44's
per-attempt header, ported). `ServerOverrideRetryPredicate` (closed #42) moves to `plugins`. A call's retry budget is
its merged `RequestOptions.maxRetries` when non-null, else the plugin's `maxRetries` (RETRY-41's present-override-wins,
as `RequestOptions` documents at `a204323`; deciding input: plugin 2, call 0 → one attempt). `build()` rejects a
negative `maxRetries` (where `HttpRetryOptions` accepted it and RETRY-41 clamped it: a behaviour break, §8.3) and a
negative duration (at `a204323` a negative `baseDelay` or `maxDelay` already threw `IllegalArgumentException` when
`DefaultRetryStep` was constructed, while a negative `fixedDelay` was accepted and the retry re-sent at once, probed: a
behaviour break, §8.3); zero is valid, as RECOV-34 allows (`fixedDelay(Duration.ZERO)` re-sends at once, `maxWait`
zero never waits), and `RetryRecoveryTest` at `a204323` configures `maxDelay(Duration.ZERO)`. `describe()` flags an
installed `Idempotency` whose header differs from Retry's `idempotencyHeader`. *Evidence:* RETRY-12, RECOV-34;
`HttpRetryOptions` defaults at `a204323`; `maxWait`'s 60 s covers the common 429/503 hints while bounding a hidden wait.

**SD-55 — Retry behaviour.** Re-sendable iff (body is null and (method ∈ {GET, HEAD, OPTIONS, PUT, DELETE} or the
request carries the `idempotencyHeader`)) or (body is non-null and replayable). Deciding inputs: a body-less POST with
`Idempotency-Key` → retried; without it → one attempt; a PUT with a one-shot body → one attempt (the flat "idempotent or
replayable or header" reading would retry it). The method set is RETRY-6's, which leaves out TRACE although RFC 9110
§9.2.1–§9.2.2 makes it safe and so idempotent: the RFC lets a client repeat an idempotent request automatically and
never requires it, so the omission costs a retry, never a wrong result, and RETRY-6's MUST stands. The body arm
re-sends a non-idempotent method whose body is replayable (a POST of a JSON byte array), as RETRY-5/6 require and
`a204323` does, where RFC 9110 §9.2.2 says a client SHOULD NOT retry a non-idempotent request automatically unless it
knows the request is idempotent, which here only the `idempotencyHeader` tells it. The design keeps RETRY-5, which is
in charge (`CLAUDE.md`, "The spec is in charge"): the `Retry` KDoc states the departure beside `retryIf` (a `retryIf`
that refuses the method, or `Idempotency`, is the caller's remedy), and the contradiction is filed against
`product-spec.md` as #566 (SD-94), proposing the RFC's rule: a non-idempotent method re-sendable only when it carries
the `idempotencyHeader`. The same section's "A client SHOULD NOT automatically retry a failed automatic retry" is
departed from too: RETRY-12's default of 3 sends re-sends after a failed retry, as `a204323` does (a 429 or 503 with
`Retry-After` is a follow-up the server asked for, RFC 9110 §10.2.3, and `maxRetries(1)` keeps to one retry); the KDoc
and #566 name it beside the body arm. Default `retryIf`, the first matching rule deciding: (1) the
call is cancelled or its call deadline passed → never; (2) the current thread's interrupt flag is set → never, whatever
the failure's type (`ClosedByInterruptException` is a plain `IOException`, #297; RETRY-23), while an
`InterruptedIOException` on a thread that is not interrupted is a timeout and goes on to rule 4 (OkHttp's
`InterruptedIOException("timeout")`, RETRY-24); (3) a response → `RetryUtils.isRetryable(status)`; (4) an exception →
its `Retryable` capability found on it or its cause chain, else `RetryUtils.isRetryable(throwable)`. Deciding input: an
`InterruptedIOException` on an interrupted thread → never (evaluating rule 4 first would retry it, since
`RetryUtils.isRetryable` accepts every `IOException`). Delay precedence: the `delay` option's non-null value, else the
parsed hint, else `fixedDelay`, else exponential backoff (deciding input: a 429 with `Retry-After: 5` under `fixedDelay`
1 s waits 5 s; the reading "a fixed delay overrides hints" waits 1 s); every delay is clamped to 365 days before
comparison. If the delay exceeds `maxWait`, or is not shorter than the call deadline's remaining time (the attempt
deadline is not in force between attempts, SD-21) or, in a call bound to another, the parent's attempt deadline's
(in force between the bound call's attempts, SD-21), Retry gives up and returns the last response (or rethrows the last
failure) without waiting: a wait that ends at the deadline could only end in `DeadlineExceededException` after the
response was closed. The retryable response is closed before the wait; the wait is `delay` (SD-25); the interrupt flag
and the call's flags are checked before each re-send, zero delay included. Failures of earlier attempts are attached as
suppressed to the final one, skipping the final one itself (#222), and to the exception a throwing `retryIf` or `delay`
surfaces, the failure it was judging included (#284, RETRY-34); the trail is dropped on success. One internal
`RetryAfter` parser: first header in `retryAfterHeaders` that parses wins; one 365-day ceiling applied at its single
exit (#412, #266); HTTP-date accepts IMF-fixdate, RFC 850 and asctime (#314), an RFC 850 two-digit year more than 50
years ahead read as the most recent past year with those digits (RFC 9110 §5.6.7's MUST: `DateTimeFormatter`'s `yy`
parses `06-Nov-94 08:49:37 GMT` as 2094-11-06 on JDK 11.0.33 and 21.0.13, a delay Retry gives up on, where the RFC's
1994 is past and re-sends at once); `X-RateLimit-Reset` is parsed only when
the caller lists it (#322 left open). `RetryAfterParser` (public) is removed. Each of these is decided in one place
that every caller reaches
(`.claude/skills/java-sdk-designing-code/references/deciding-once.md#decide-each-policy-once`): the method set is
`IDEMPOTENT_METHODS`
(`Method.kt`, which `RetryPolicySupport.isRetrySafe` reads at `a204323`); the body arm, `body == null ||
body.isReplayable()`, is one internal predicate that Redirect's REDIR-6 check (SD-59) and the Auth replay (SD-56) call
too; rules 1 and 2 are one internal function that `TransportFailures.classify`'s first three rows (SD-29) also call; and
the 365-day clamp of the chosen delay and the parser's ceiling are the one `MAX_PACING_DELAY` constant #412 proposes.
*Evidence:* RETRY-5/7, XCUT-10, closed #17
(body-less POST without a key is not retried); approved design §7.4 (give up past the deadline or `maxWait`, resolving
RETRY-20's contradiction); #249, #283, #284, #405.

**SD-56 — The Auth slot.** Effective requirement = `options.security` (merged per SD-16) else the Auth plugin's
`defaultSecurity`, else anonymous. Alternative selection: the first alternative, in the requirement's list order, all of
whose schemes have a registered authenticator; an empty alternative is anonymous and always selectable; none selectable
→ `IllegalStateException` before sending (AUTH-4: never falls through). For the selected alternative the slot calls its
authenticators in the order they were registered with the Auth plugin (signers last), not in the requirement's key
order, using `authenticateAsync` when it returns non-null, else `authenticate` in a blocking region. On a 401 with at
least one `WWW-Authenticate` header to a trusted request (an untrusted one reaches no authenticator, SD-43; AUTH-30
amended), it asks the selected authenticators' `onChallenge` in registration order, each with the request as it left it;
the first non-null replacement goes through the authenticators registered after its own, so a signer signs the new
credential, and is replayed once, both only when its origin is trusted and its body is null or replayable; otherwise the
401 is returned unclosed (AUTH-31). A replacement to a trusted origin whose scheme is not `https` closes the 401 and
throws `IllegalStateException`, as SD-43 does for a first send (AUTH-28 covers the replay). The 401 is closed before the
replay is sent (AUTH-30) and before a failure of `onChallenge` or of an authenticator run on the replacement propagates
(AUTH-32); the replay's response is returned whatever its status, never challenged again, so a 401 to the replay is the
caller's (AUTH-30's single re-challenge). The replay passes the secret check and Logging but not the ATTEMPT handlers.
Raises `AuthChallenged` (replayed or blocked, and
why). Deciding inputs: requirement [{`oauth`}, {`apiKey`}] with both registered selects `oauth`, with only `apiKey`
registered selects `apiKey`; authenticators registered [`apiKey`, `hmac`] and a selected alternative written {`hmac`,
`apiKey`} run `apiKey` then `hmac` (requirement order would run the signer first and sign a request the key then
changes). The HTTPS rule and trust rule of SD-43 come from the deleted `AuthStep`, applied once in the slot for every
authenticator. *Evidence:* §3 row 10; #220; #244 (challenge replay to another origin).

**SD-57 — Built-in authenticators and the token credential.** `ApiKeyAuthenticator.header(scheme, name, key)` (its
header in `secretHeaders`), `.query(scheme, name, key)` (its parameter in `secretQueryParameters`), `.cookie(scheme,
name, key)` (appends to `Cookie`, already secret). `HttpBasicAuthenticator(scheme, user, password)`: up-front Basic,
UTF-8. `HttpBearerAuthenticator(scheme, credential, refreshAhead = 30 s)` over `TokenCredential.getToken(request,
sender)` / optional `getTokenAsync(request, sender)`, which take the sender per fetch (`call.sideSender`), never at
construction. The authenticator owns a cache keyed by `TokenRequest`, a value type that compares by its scope list
(`TokenRequest.of(scopes)` keeps an unmodifiable copy; identity equality would miss on every call), bounded to 64 keys:
reads take no lock (a
`ConcurrentHashMap` read plus a volatile last-used stamp it sets), and an insert over the bound evicts the entry with
the oldest stamp under the insert lock (least recently used, approximately: an exact order would lock every read). One
in-flight fetch per key (single flight); a caller that finds a token inside `refreshAhead` of expiry starts one detached
refresh and uses the still-valid token; after a refresh ahead of expiry fails, none starts for that key for
`refreshAhead / 10` (3 s by default), so a failing token endpoint sees one attempt per interval rather than one per
call, while a caller with no valid token always joins or starts a fetch; fetches never cache a failure. The fetch is a
claimable `SdkTask` (§5.2; SD-26, SD-51): submitted to the starting caller's executor when it has one, else run inline
on that caller, and run inline by the first waiter that blocks or parks on it before it starts, so a caller on a thread
of a saturated or one-thread executor never waits for a fetch queued behind itself. The credential's token requests go
through a sender bound to the fetch, so cancelling the fetch cancels them (SD-27). That sender's `executor()` is a
direct executor, never the call's: calls waiting for the token (a blocking one on a pool thread, one an interceptor
holds, one with a deadline and no scheduler) can hold every thread of that executor, and a `getTokenAsync` whose
`sendAsync` queued behind them never finished. A fetch running on an executor runs with the context of the call that
started it, and is detached, as approved design §7.4 has it: no caller's deadline bounds it, only its sender's own
options (the pipeline's
`defaults`; `call.sideSender` is unbound, SD-52), and it is cancelled when the last caller waiting on it stops waiting
(served, cancelled or out of time); a refresh ahead of expiry, which no caller waits on, is not cancelled for want of
one. A fetch running inline is bound to the caller whose thread runs it (that caller's deadlines and cancellation, as
`call.send` is, SD-21, SD-52), since that caller could not otherwise leave at its own deadline. Deciding input: a caller
with no deadline starts a fetch on a saturated executor, a waiter with 1 s left claims it, and the token endpoint
answers after 5 s → the waiter ends at 1 s with `DeadlineExceededException` and the starter fetches anew (were the fetch
bound to its starter's deadline, the waiter would block 5 s). Each waiter gets its own dependent copy of the in-flight
future, never the shared one, so no waiter's cancellation or deadline ends a detached fetch for the others; an async
waiter suspends on its copy (no thread held), a blocking one uses `call.await`. A waiter whose fetch ended without the
token endpoint's answer (cancelled for want of waiters, or ended by the deadlines or cancellation of the caller that ran
it inline: a `DeadlineExceededException`, an attempt timeout's `NetworkException` (SD-21) or an
`InterruptedIOException`) starts a new fetch if it is itself neither cancelled nor out of time, as does a caller that
joins a fetch already so cancelled. With no executor, a refresh ahead of expiry runs inline on the caller that starts
it, there being no other thread, and when it fails for any reason but that caller's own deadline or cancellation the
caller goes on with the still-valid token (AUTH-37: a failed refresh does not fail the request). `authenticateAsync` is
non-null and returns a completed stage when a valid token is cached. The cache reads the time (expiry, the
`refreshAhead` window, the `refreshAhead / 10` pause) from the pipeline clock of the `Call` it is handed, through an
internal accessor (`Call.NONE` reads `Clock.SYSTEM`): the authenticator's constructor takes no clock, unlike the `clock`
parameter of today's `BearerTokenAuthStep` and `AsyncBearerTokenAuthStep`, so without it a test of those windows could
only wait them out in real time; with it, `AuthTest` drives them with a `FixedClock`, as `SetDate` and Retry read theirs
(SD-67, SD-21). `onChallenge` evicts exactly the rejected token and refetches when any `WWW-Authenticate` value offers
Bearer (#239), each value parsed by `AuthChallengeParser` (AUTH-12) as at `a204323`, so the scheme matches in any case
and a `Basic realm="Bearer"` offers none. Every credential type's and every authenticator's `toString` names its scheme
and placement, never a key, password or token (closed #47), and `describe()` prints authenticators through it. No SDK
code stores a credential in a `Call`, its options or an attribute, so the options every handler reads carry none. The
`HttpBearerAuthenticator` KDoc says a token endpoint outside the call's trusted set that takes header credentials needs
`trustOrigin` (SD-52). *Evidence:* #463,
#239, closed #32/#33; approved design §7.4 (shared fetches detached with their own timeout and cancelled only when no
caller is waiting, each waiter with its own deadline); AUTH-34/37.

**SD-58 — `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer` are deleted** with
`InstrumentationContext.httpTracerFactory`; the core events replace their vocabulary. **Needs maintainer confirmation**
(#365 records "owner call"). If refused, the family is wired instead, its factory a `Logging` option since SD-102
deletes `InstrumentationContext` either way. *Rejected:* wiring them (a second event vocabulary beside `CoreEvents`).
*Evidence:* `git grep -nE '\.(operationStarted|operationSucceeded|operationFailed|attemptStarted|attemptFailed|attemptRetriesExhausted|requestUrlResolved|requestSent|responseHeadersReceived|responseReceived|connectionAcquired)\('
-- 'sdk-*/src/main/**'` prints nothing at `a204323` (exit 1).

**SD-59 — Redirect.** `Redirect.builder()`: `maxHops` 3 (0 disables), `allowedMethods`, `locationHeader`, `follow303`
false, `allowSchemeDowngrade` false, `shouldRedirect` (`RedirectPredicate` over `RedirectContext`). Today's rules
(REDIR-1…28) hold except where SD-46 amends REDIR-8/9, SD-42 names the request REDIR-14 resolves against, REDIR-11 is
deleted (§6.6), REDIR-25 goes (§8.3) and REDIR-21 consults the predicate only once the Location resolves (the
`RedirectContext.location` of §6.8 is non-null), plus: only `http`/`https` targets are followed (#245); the visited set
and URL strings are allocated only when the first redirect is followed; a followed method-preserving redirect
(301/302/307/308) whose body is not replayable throws `IllegalStateException` naming replayability after closing the
3xx, before any re-send (REDIR-6, REDIR-22, as `main` does); a followed 303 is always re-issued as GET with the body
and every `Content-*` header dropped, whether `follow303` or `shouldRedirect` decided to follow it, so a POST is never
re-sent on a 303 (#246; REDIR-5 amended to say so); raises `RedirectFollowed` (from, to, status, cross-origin by the
trusted set, names of headers Redirect removed). Deciding input: `shouldRedirect = { true }`, `follow303` false, a
POST answered 303 → the next hop is a body-less GET (`main` re-sends the POST and its body: a scratch test at
`a204323` printed `second=POST body=true`). A relative `Location` is resolved by one internal function, which the
paginator's PAGE-19 resolution also calls: `URL(base, ref)`, but by RFC 3986 §5.2.2 where the two differ, so a
reference with no authority and an empty path keeps the base's path (a query-only one, the paginator's own special case
at `a204323`), one starting with `////` keeps the empty authority RFC 3986 §3.2 reads in it, where `URL(base, ref)`
reads a path on the base's host (`////h/p` → `https://<base host>////h/p`, JDK 8u514, 11.0.33, 17.0.21 and 21.0.13,
probed), and any other has the dot segments of its resolved path removed (§5.2.4), which `URL(base, ref)` keeps
in an absolute-path or network-path reference and as a `..` above the root: of RFC 3986 §5.4's relative examples,
`URL(base, ref)` misses `?y`, `/./g`, `/../g`, `../../../g` and `../../../../g`, and that rule none (JDK 8u514,
11.0.33, 17.0.21 and 21.0.13, probed). `URI.resolve`, which the step calls at `a204323`, follows RFC 2396 there too:
`Location: ?page=2` on `/v1/items?page=1` reached the server as `/v1/?page=2`, another resource, and `/v1/../v2`,
`../../../x` and `//<host>/a/./b/../c` as written on the JDK transport and normalised on OkHttp (`DefaultRedirectStep`
over each reference transport, JDK 11.0.33 and 21.0.13, probed; REDIR-14 amended to say so). An absolute `Location` (one
with a scheme; `//<host>/…` is relative) is used as written (REDIR-14), dot segments included, which OkHttp removes and
the JDK client sends: RFC 9110 §10.2.2 resolves only a relative one, and §4.2.3 lets any component assume the two
spellings identify one resource. REDIR-12 strips userinfo and follows, where RFC 9110 §4.2.4 says a recipient SHOULD
treat it as an error: the hop is judged by the origin the transport connects to (SD-40) and sent credential-free when
untrusted, so it gets what the same `Location` without userinfo gets; the `Redirect` KDoc states the departure. A target
is unresolvable when `java.net.URI` rejects its text as resolved, userinfo still in it (a space, `|`, `^`, `\`;
`::not a url::`), which `URL(base, ref)` takes, when `URL(base, ref)` refuses it (`http://h:x/p`, whose port is no
number, on JDK 8u514, 11.0.33, 17.0.21 and 21.0.13; `https://B\@A/` on 21.0.13), or when, with userinfo removed for
the host, port and transport checks (Redirect removes it from the hop by REDIR-12; the paginator judges the resolved
link's origin first and removes it when untrusted or origin-less by SD-44), its `URL.host` is empty (`//`, `///h/p`
and `////h/p` as resolved) or its port is outside 1–65535, or when the transport would refuse it: Redirect asks the
pipeline's transport `canSend(target)`, and the paginator the transport of its `Sender` when that is an `HttpPipeline`
(`Sender.of` included; SD-29, TRANSPORT-38). Redirect then returns the 3xx (REDIR-18) and the paginator ends the stream
(PAGE-19), as RFC 3986's grammar refuses the first two, RFC 9110 §4.2.1 has a recipient reject an empty host, no
transport reaches such a port, and the transport would end the call with `IllegalArgumentException` on the last.
`a204323`'s Redirect returns the first unfollowed on both transports (`URI.resolve` refuses it), and the second
(`toURL()` refuses it, JDK 8u514, probed), while its paginator, resolving PAGE-19's own `<not a url>` by
`URL(base, ref)`, sent `/v1/not%20a%20url` through OkHttp and failed with `URISyntaxException` through the JDK
transport (JDK 11.0.33, probed); and `https://B\@A/`, which `URL` reads as host A on JDK 8–17 and refuses on 21 (M15),
gets one outcome on every JDK. Sent as resolved, `///localhost:<port>/p` reached that port through OkHttp, a host its
base did not name, and failed with `IllegalArgumentException` through the JDK transport; `//` on `/v1/items`, which
`a204323`'s Redirect returns unfollowed (`URI.resolve` refuses it), went to host `v1` through OkHttp (JDK 11.0.33 and
21.0.13, probed). At `a204323`, a `Location` or next link to `http://my_host:<port>/p2`,
`http://ex%61mple.com:<port>/p2`, `http://bücher.example:<port>/p2` or `http://a.1b:<port>/p2`, from each of which
`java.net.URI` reads no host (a registry-based authority), reached the server through OkHttp as `my_host`,
`example.com`, `xn--bcher-kva.example` and `a.1b` (its `Host` header and, through an HTTP proxy, its request line),
and ended the call with `IllegalArgumentException: unsupported URI` through the JDK transport, through a proxy too;
one to `[fe80::1%25lo]` or to a host with a 64-character label ended it with OkHttp's `IllegalArgumentException: Invalid
URL host` and with a `NetworkException` through the JDK transport; one to port 65536 ended it with each transport's
`IllegalArgumentException`, and one to port 0 with OkHttp's and a refused connection through the JDK transport
(`DefaultRedirectStep` and `LinkHeaderPaginationStrategy` over each transport, JDK 11.0.33 and 21.0.13, probed). So a
link is refused only where its transport cannot send it: OkHttp still follows an `_` host, such as a container's service
name, and SD-40 judges that hop as any other (`URL.host` is the host OkHttp connects to there, and a percent-encoded or
non-ASCII spelling, which OkHttp decodes or converts, can only lose a credential by it). A `Sender` that is not an
`HttpPipeline` is not asked: its own `send` reports a target its transport refuses, as a direct send does.
`java.net.URI` takes some text RFC 3986's grammar refuses, which is followed: `[` and `]` in a query (`?page[number]=2`)
and a non-ASCII path, which both transports send, the non-ASCII percent-encoded as UTF-8 (`java.net.URI` on JDK 8u514,
11.0.33, 17.0.21 and 21.0.13; the JDK client's request line and OkHttp's `HttpUrl` on 11.0.33 and 21.0.13, probed), and
a non-ASCII userinfo, which is removed. Redirect logs each `Location` it returns unfollowed under REDIR-18 through
`redactUrlValue` (OBS-16; REDIR-28 amended; filed as #561), where `a204323` logs a malformed one raw
(`location.raw="/a b?api_key=<key>"`, JDK 11.0.33, probed), so a key a server echoes into an empty-host `Location`,
which `a204323` followed and logged redacted, reaches no log; the RFC 2396 resolution, empty-host and unaddressable
target defects above are filed as #565. *Rejected:* refusing on every transport a target
`java.net.URI` reads no host from (an OkHttp caller would stop following links RFC 3986 and REDIR-14 make valid and
`a204323` follows, and OkHttp's own refusals would still end the call); catching the transport's refusal once the hop
is sent (Redirect has closed the 3xx by then, REDIR-22).
*Evidence:* #534; REDIR-29; TRANSPORT-38; RFC 9110 §15.4.4 (a 303 is followed by a retrieval request), §4.2.1, §4.2.4,
§10.2.2; RFC 3986 §3.2.2 (a registered name takes `_` and percent-encoded octets), §5.2.2, §5.2.4, §5.4.

**SD-60 — The auth descriptor ladder is deleted** (`AuthDescriptor`, `AuthDescriptorResolver`, `AuthDescriptorTier`,
`AuthRequirement`, `AuthResolution`, `AuthResolutionException`, `AuthScheme`; no caller outside themselves), replaced by
`SecurityRequirement`. #292, #356 and #360 become moot. **Needs maintainer confirmation** (reverses closed #63). If
refused, the seven types stay, unwired as at `a204323`, and #292, #356 and #360 stay open; the Auth slot selects by
`SecurityRequirement` either way (SD-56), so AUTH-1…7, which the spec ledger amends to that selection, are amended under
either answer.
*Evidence:* #460; `grep -lw` over `sdk-core/src/main` finds the ladder's names only in its own files.

**SD-61 — `BearerTokenProvider`, `KeyCredential`, `NamedKeyCredential` and the sealed `Credential` are deleted.** Their
consumers are the deleted steps and `sdk-example`; `TokenCredential` and the authenticators replace them; `BearerToken`
stays (no supertype). #361 and #294 become moot. *Evidence:* #460, #463.

**SD-62 — Logging options and tracing.** `Logging.builder()`: `level` (`HttpLogLevel.NONE | HEADERS | BODY_AND_HEADERS`,
default NONE), `allowedHeaderNames` (`Logging.DEFAULT_ALLOWED_HEADERS`, public as the constant of the deleted
`HttpInstrumentationOptions` was, so a caller can add a name to it), `allowedQueryParamNames`
(`UrlRedactor.DEFAULT_ALLOWED`), `redactedHeaderNamesLogged` true, `tracer` (none), `bodyPreviewMaxBytes` 8 KiB,
`readAheadPreview` false. The tracer is
a Logging option: when set, the runtime opens one call span (name `operationName ?: "HTTP <method>"`) around the whole
call and Logging opens one child span per attempt, named `http <method>` as the step's span is at `a204323`, carrying
the attributes OpenTelemetry requires of an HTTP client span (`http.request.method`, `url.full` redacted,
`server.address`, `server.port`, and `http.response.status_code` once headers arrive) plus the SDK's `attempt` and
`hop`, and ended on every exit (#312). The call span starts on the thread that calls `send` or `sendAsync`, so the span
current there is its parent, and it ends once on every exit, a call cancelled in or refused by its executor's queue
included: started on the executor's thread it would have no parent, and core cannot carry a tracer's own context there.
A span ends as an error, with `error.type`, when an exception escapes (its class name) or the status is 400 or more (the
status code): the convention gives a client span with a 4xx or 5xx status the status Error, and a 503 ended as a success
is #262's defect. `Tracer` takes no span kind (#262's last ask), so
`OpenTelemetryTracing` (SD-102) starts a span whose `startSpan` attributes carry `http.request.method` (as Logging
passes them, the kind being fixed at a span's start) as `SpanKind.CLIENT` and any other, the call span included, as
`INTERNAL`; the `Tracer` KDoc states that convention. Logging absent
adds no stage. Logging at NONE without a tracer keeps its stage in the plan, because the call's options can raise the
level (SD-64), but the engine skips it without a frame for every call whose effective level is NONE: no body wrapping,
no span and no allocation, held by the gate's `standard` ≤ `redirectRetry` + 8 B (SD-6). Deciding input: plugin at NONE,
a call with `Logging.LEVEL = HEADERS` in its options → its headers are logged (a stage dropped at `build()` would log
nothing, and SD-64's per-call level would be dead). *Rejected:* a builder-level `tracer(…)` (spans without Logging would
contradict "Logging absent: no work"); dropping the stage at `build()` when the plugin's level is NONE (the per-call
level the approved design §8 keeps would do nothing). *Evidence:* approved design §8, §10.2 rule 4. *Superseded in
part by #613:* the tracer is an option of the `Tracing` plugin, not of Logging. `Tracing` fills a slot of its own
directly outside Logging and opens the call span and the attempt spans whatever Logging's level is, and with Logging
absent, so a pipeline can trace without logging; "Logging absent: no work" now speaks of Logging alone. PIPE-46, OBS-34,
OBS-44 and OBS-45 in `docs/product-spec.md` hold the amended text.

**SD-63 — Logging body observation.** Responses: an internal observer wraps the body source and records bytes as the
caller reads them (bounded preview, total count, truncation flag, read error), logging `http.response.body` when the
caller reaches the end or closes; no read-ahead by default. With `readAheadPreview` at BODY level and a known length ≤
`bodyPreviewMaxBytes` and a media type other than `text/event-stream`, Logging previews through `peek` before returning.
A response Retry or Redirect supersedes is logged before it is closed. Requests: a replayable body is previewed by a
separate bounded write and sent unwrapped (so `FileRequestBody` reaches the transport as itself, #453); a
non-replayable body is teed through `LoggableRequestBody`, constructed directly (#341), whose `toReplayable()` keeps
writing into the same capture, so a transport that makes the body replayable still has it logged (#254: at `a204323`
the copy it returns captures into a buffer the step never reads). `LoggableResponseBody` is
deleted (#343 moot); `LoggableRequestBody` becomes internal. No lock is held across a blocking read (#257). The
observer's preview is written only by the reading thread; `close()` may come from another thread mid-read, so the
`http.response.body` line is emitted once, by whichever of end-of-stream and `close()` wins an atomic once-guard, from a
copy of the preview taken under a short lock the reader holds only while appending, never across the delegate's read.
*Evidence:* #448 (adopted except that the opt-in read-ahead stays, approved design §7.3), #453, #107, #108, #254.

**SD-64 — Log levels and secret redaction.** The base level is the `Logging.LEVEL` attribute of the call's merged
options (set only by the application: per call, or through `defaults`), else the plugin's `level`. A `Logging.LEVEL`
chain attribute set by an upstream interceptor applies only when it is lower than the base, so third-party code can
quiet a call but never raise it to the bodies the application left unlogged (XCUT-19 (e)); a side call is further
capped at HEADERS (SD-52). Deciding input: plugin `HEADERS` and an interceptor's chain attribute `BODY_AND_HEADERS` →
`HEADERS`; the call's options `BODY_AND_HEADERS` → `BODY_AND_HEADERS`; those options and a chain attribute `NONE` →
`NONE`. A header or query parameter in the secret registry is never logged verbatim, even when allow-listed. Logging
and event payloads (SD-70) compare a response's header names with the allow-list and the registry by their lower-cased
string, never through `HttpHeaderName.fromString`, which interns every name it is given for good (#302: at `a204323`
`InstrumentationEmitter.kt:224` interns each response header name a server sends). *Rejected:* a chain attribute
overriding in both directions (a plugin turns on body logging of the passwords and tokens
the application kept out of its logs). *Evidence:* OBS-18; XCUT-19; approved design §7.5, §8 (per-call level).

**SD-65 — Idempotency.** CALL `onRequest`: for `methods` (POST, PUT, PATCH), sets `header` (`Idempotency-Key`) once per
call with `IdempotencyKeyGenerator.newKey()` (default random UUID), respecting an existing header; retries re-send the
same request, so the key is stable. *Evidence:* #538; the Kotlin function type of today's `keyStrategy` is replaced by a
`fun interface` (§B.1).

**SD-66 — UserAgent.** CALL `onRequest`, today's `ClientIdentityStep` behaviour (`Mode.APPEND` default, `REPLACE`),
tokens from `SdkInfo.defaultTokens()`. **SD-67 — SetDate.** ATTEMPT `onRequest`: sets `Date` from the pipeline clock
with `DateTimeRfc1123.format`, no fallback formatter (#379). **SD-68 — ThrowOnHttpError.** CALL `onResponse`:
`response.throwOnError()` (buffered ≤ 1 MiB, `HttpExceptionFactory`), so it sees only the final response.
`HttpExceptionFactory` decides "error status" once, with `Status.isError` and the `Status` constants: its 20 private
`SC_*` ints and the public `isErrorStatus(Int)` are deleted (#339), since once the recovery layer goes its only main
caller is `throwOnError`, which the plugin calls and which holds a `Status`. *Evidence:*
`.claude/skills/java-sdk-designing-code/references/deciding-once.md#decide-each-policy-once` (#339 is its example).

### 4.11 Events, `Monitor`, metrics

**SD-69 — Metrics leave the core.** `instrumentation.metrics` (`Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`),
`HttpInstrumentationOptions.meter` and the metric code in `InstrumentationEmitter` are deleted; the docs give a
`Monitor` subscriber recipe for request count and duration, recording `http.client.request.duration` in seconds with
the attributes the OpenTelemetry convention for that name requires: `http.request.method`, `server.address` and
`server.port` from `CallFinished`'s redacted URL, the status code when a response arrived, and `error.type` on a failure
or a final status of 400 or more (OBS-32; #263 is moot, and #338's OBS-32 unit row is settled). #366's metrics half
becomes moot; OBS-31/32 are amended and OBS-33 deleted. **Needs maintainer confirmation** (#552 records the metric
interfaces' fate as open); if refused, the interfaces stay, the spec ledger's rows marked as waiting on SD-69 (OBS-31,
OBS-33, EVT-13) are not applied, and #366's interface overloads (SD-75) are applied to `LongCounter.add` and
`DoubleHistogram.record` too. The recipe, OBS-32's amendment and the metric code's deletion hold under either answer,
since that code goes with the steps (#545, #263). *Rejected:* keeping the SPI (no production caller
after #537). *Evidence:* approved design §9.

**SD-70 — Core events.** `EventDefinition.of(name, payloadType)`, identity-keyed. `EventSink { observes(definition);
accept(definition, payload, callId) }`; the builder keeps a list of sinks, delivered to in registration order;
`call.isObserved(d)` is `false` after one field check when the list is empty, else true when any sink observes `d`
(asked per emission, since `Monitor`'s subscriptions change at run time). `emit` delivers to each sink that observes the
definition, asking each again, so a sink never receives an event it does not observe (*rejected:* delivering to every
sink, which hands a raw sink payloads it declared it does not take). Core and transports emit only through one internal
inline helper, `call.emitIfObserved(definition) { payload }`, which builds the payload only after `isObserved` returns
true, so the guard is written once and an unobserved event allocates no payload; a plugin that calls `emit` without the
guard pays a payload allocation and nothing else (no sink receives it), which the `Call.emit` KDoc says. A throwing
raw sink is caught and logged at WARN; the call continues (XCUT-20). Payloads are telemetry, held to XCUT-19 as logs
are, since every `Monitor` subscriber and raw sink, third-party ones included, reads them: every URL field (`url`,
`from`, `to`) passes `UrlRedactor` with the Logging plugin's `allowedQueryParamNames` (`UrlRedactor.DEFAULT_ALLOWED`
when Logging is absent), a registered secret query value redacted even when allow-listed; `headers` holds a value only
for a name in Logging's
`allowedHeaderNames` (its default when Logging is absent) that is not in the secret registry, a URL-valued one
(`Location`, `Content-Location`, the default list holding `Location`) passed through `UrlRedactor.redactUrlValue` as
Logging's lines pass it (OBS-17) and the rest verbatim, and `REDACTED` for every other value, so a `Set-Cookie`
session or a token a server returns in a header reaches no subscriber (XCUT-19 (c): default-deny; a registry-only deny
list would pass both), nor does an authorization code or a signature in a 3xx's `Location` query; `reason` and
`errorType` are a status code, an enum constant
or an exception's `Class.getName()`, never a message (`getSimpleName()` is empty for an anonymous class, which #263
records of the step's metric attribute). `UrlRedactor`, which these fields, Logging's lines, the span's URL (SD-62)
and SD-29's messages share, is fixed where its open bypasses would carry a secret onto those routes, third-party
subscribers and exported traces among them
(`.claude/skills/java-sdk-reviewing-prs/references/robustness.md#new-route-open-bugs`): userinfo is SD-41's reading,
so a second `@` no longer returns the URL verbatim, and the host and port written after the mask are the authority's
text after its last `@`, since `URL.host` is empty there (#230, OBS-11, OBS-14); an `http` or `https` URL with no
authority (SD-41's reading), from whose path OkHttp reads userinfo and a host, returns OBS-15's sentinel (#559; OBS-11
amended to say both); an
allow-listed value holding `;` is redacted whole (#313, OBS-12); and `redactUrlValue` redacts a scheme-relative value
(`//u:secret@h/x`, #230's second path) as the `https` URL it denotes, written back without the scheme, so OBS-11's
sentinel also reaches `///u:secret@h/x`, whose empty authority hides userinfo that OkHttp reads once the value is
resolved (M15), and masks the userinfo of a value with an authority whose scheme `URL` does not know
(`wss://u:secret@h/x`), OBS-16. At `a204323` each returns its secret (M19). #230, #313 and #559 close with this PR
(unless #559 lands on `main` first under implementation plan §1.3's route A), and
#515 with §10.5's URL corpus, which holds `UrlRedactor` to what OkHttp, `URI` and `URL` read from each spelling; a bare
`?token` or `#token` stays verbatim, as OBS-12 and OBS-13 require. Payload fields:

| Event | Raised by, when | Payload fields |
|---|---|---|
| `CallStarted` | runtime, before CALL handlers | `callId`, `operationName`, `method`, `url`, `isSideCall` |
| `CallFinished` | runtime, after the outcome | `callId`, `operationName`, `method`, `url`, `outcome` (`SUCCESS`, `FAILURE`, `CANCELLED`, `DEADLINE_EXCEEDED`), `status`, `errorType`, `durationNanos`, `attempts`, `hops`, `isSideCall` |
| `AttemptStarted` | runtime, before each transport send | `callId`, `attempt`, `hop`, `isReplay`, `url` |
| `AttemptFinished` | runtime, after headers or failure | `callId`, `attempt`, `hop`, `isReplay`, `status`, `headers` (response headers, allow-listed as above), `errorType`, `timeToHeadersNanos` |
| `RetryScheduled` | Retry | `callId`, `reason`, `delay`, `isRetryAfterUsed`, `nextAttempt` |
| `RedirectFollowed` | Redirect | `callId`, `from`, `to`, `status`, `isCrossOrigin`, `removedHeaders` |
| `AuthChallenged` | Auth | `callId`, `scheme`, `isReplayed`, `reason` |
| `CredentialRefreshed` | bearer authenticator | `callId`, `scheme`, `isAheadOfExpiry` |
| `SecretStripped` | secret check | `callId`, `headerNames`, `queryParameterNames`, `targetOrigin` |
| `DeadlineExceeded` / `CallCancelled` | runtime, by the engine as it unwinds on its own thread, before `CallFinished`; never by the cancelling, timer or scheduler thread except in SD-26's unwind after a rejected task, which runs on the rejecting thread (SD-26's dispatch rule; per-call occurrence order) | `callId`, `phase`, `elapsedNanos` |

**SD-71 — `Monitor`.** `Monitor.create()`, `subscribe(definition, handler): Subscription` (`close()` throws nothing),
copy-on-write lists, synchronous delivery on the raising thread in subscription order with the call's context present; a
throwing subscriber is caught and logged at WARN; events raised on a thread while `Monitor` is delivering on it are
dropped (a `ThreadLocal` in `Monitor`, which is delivery state, not call state, set and cleared in `try`/`finally`).
The drop covers only synchronous re-entry: a subscriber that starts `sendAsync` through an observed pipeline raises its
events on executor threads, where nothing drops them, and the `subscribe` KDoc says such a subscriber filters its own
calls (by an `operationName` it sets) or loops. `Subscription.close()` stops delivery of events raised after it
returns; an event whose delivery had begun may still reach the handler. Derived pipelines share the instance.
**SD-72 — No async delivery in this PR** (EVT-10 stays a MAY, additive later). **SD-73 — What the gate proves about
events:** an idle `Monitor` adds no allocation on the call and attempt events (`monitorIdle`) nor on the redirect,
secret-check and retry events (`eventPathMonitorIdle`). The pairs do not show a payload built before its `isObserved`
guard: both scenarios of a pair reach the same emission sites, so such a payload is allocated on both sides alike, and
`redirectRetry`'s own limit leaves room for it (544 B in the budget's prototype, §6.2.3). The guard is held where it is
written once, by `EmitTest` and a review grep (§6.9). "One field check" is an implementation note, not a claim the PR
asserts. *Evidence:* approved design §9; the gate measures bytes, not instructions.

### 4.12 SPI stabilisation and the kit

**SD-74 — `-jvm-default=no-compatibility` root-wide**, in the root `KotlinCompile` block
(`jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)`), in S2, so every new interface is built and tested in its shipped
shape. A deliberate departure from the styleguide's `all-compatibility` advice for published libraries (kotlin-jvm
1.10): no release or tag exists, and the compatibility mode keeps the shims #469 removes. The departure is recorded
where the next reader reaches it, as a rule in `.claude/skills/java-sdk-checking-style/references/departures.md`
(under SD-91's precondition), not only in the PR body: the skill says a departure listed there "is followed, not
reported", and one listed nowhere is reported by every style review. *Evidence:* §B.4; `gh api
repos/dexpace/java-sdk/tags --jq length` and `… releases --jq length` → 0 and 0 on 2026-12-16.

**SD-75 — SPI evolution rules.** User-implemented types (`HttpPlugin`, the hooks, `Interceptor`, `Authenticator`,
`TokenCredential`, `ContextPropagator`, `Restorer`, `ContextScope`, `HttpTransport`, `Sender`, `EventSink`,
`RetryPredicate`, `RetryDelay`, `RedirectPredicate`, `IdempotencyKeyGenerator`, `EventHandler`, `TimedWait`, `Tracer`,
`Span`, and `Subscription`, which `Monitor` returns but a caller may implement as any `fun interface`) only gain
default methods once this pull request has given them their shape (SD-102's abstract `Span.traceId`
and `spanId` are this pull request's break, listed in §8.2). SDK-implemented types (`Call`, `Chain`, `Order`,
`RequestOptions`, `AttributeKey`, `EventDefinition`, `RetryContext`, `RedirectContext`, `PeekedResponse`,
`CapturedContext`, `SecurityRequirement`, `TokenRequest`, `HttpPipeline`, `HttpPipeline.Builder`, the plugins) are final
with non-public (internal or private) constructors, built through their factories or builders; none of them, and no
event payload, is a `data class`, and their `toString` prints no header value, no query value and no unredacted URL (a
context's `response.request` holds what Auth stamped, and `Request.toString` prints it, #303); `RedactedToStringTest`
builds each of them and each core event payload over a request carrying a planted `Authorization`, `Cookie`, secret
query value and two-`@` userinfo and finds none in any `toString`, and fails when a public class of `client`,
`http.pipeline*` or `auth` that the pull request adds is missing from its list (checked against the tree, as §10.5's
carrier list is). Java-first, for every
signature this pull request adds or changes: `@Throws(IOException::class)` on every member that may throw one (a
`FailureHook` included, so a Java hook can replace the error by throwing, as PLUG-16 allows), `fun interface`s,
`@JvmStatic`, `@JvmField` for constants, `@JvmOverloads` on defaulted class members and constructors, no Kotlin function
type (today's `IdempotencyKeyStep.keyStrategy` and `MdcSnapshot.withMdc` go), no value class, and each handle a caller
closes (`Subscription`, `ContextScope`) declaring a `close()` without a checked exception. The signatures at `a204323`
that break these rules are changed or deleted too: `Tristate.fold` and `JsonField.fold` (SD-101), `TraceIdType.generate`
and the mangled trace members (SD-102). Collections: each `List`, `Set` or `Map` a published type returns
(`SecurityRequirement.alternatives`, `TokenRequest.scopes`, event payload fields) is an unmodifiable view of a copy, and
`build()` copies the collections user-implemented types return (`HttpPlugin.requires`, `Authenticator.secretHeaders`,
`secretQueryParameters`), so a later mutation changes neither the plan nor the secret registry; each such accessor has a
test that downcasts and mutates it (HTTP-5, XCUT-15;
`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md#returned-collections-leave-the-owner-unchanged`).
`Tracer`, which `Logging` takes, gets its short form as an interface default overload `startSpan(name)` in place of the
companion helper `Tracer.startSpan(tracer, name)`, and `startSpan(name, attributes)` loses its default argument, so
Kotlin and Java reach the short form one way and `Tracer.startSpan$default` leaves the dump (#366's tracer half, which
proposes both; built in S7 with SD-102's `Span` change). *Evidence:* approved design §10.3; §B.1 (a Java 8 class
implements `HttpPlugin` and `Authenticator` overriding only abstract members; Java `new DeadlineExceededException("…")`
needs `@JvmOverloads`; a Java `FailureHook` lambda throwing `IOException` needs `@Throws`; a try-with-resources over an
`AutoCloseable` must catch `Exception`).
The deferred features of approved design §13 stay additive under these shapes, each through a mechanism this design
already has: hedging runs each concurrent attempt under a child `Call` bound to the call, as `call.send` binds a side
call (SD-52), so `attempt`, `remaining()`, `onAbort` and `TransportFailures.classify` stay per attempt and a losing
attempt aborts alone, which holds because a transport registers `onAbort` on, and classifies against, the `Call` it is
handed (SD-29) and a hook reads `attempt` from the `Call` it receives; a `suspend` interceptor is a new handler type and
builder method the engine runs as a frame beside `Interceptor`; version ranges are a new default member of
`HttpPlugin`, `requires` staying a set of ids, checked with SD-39's SemVer precedence; transport connection events are
`call.emit` from a transport. The rest of §13 is additive too: the internal `race` is hedging's own mechanism, the
first child `Call` to deliver winning and the others cancelled, each closing its own response; conflict declarations
are one more default member of `HttpPlugin` that `build()` reports with SD-39's other problems; a user's override of an
author's ordering is a builder method that replaces a registration's `Order` before SD-38's resolution, whose key it
leaves as it is; plugin-owned background tasks are a default `HttpPlugin` member given the pipeline's scheduler, run
once per plugin instance (derived pipelines share instances, SD-35) and stopped by a `close()` that `HttpPipeline` would
then gain, a new interface on a final class and so binary-additive; a non-blocking body (#474) feeds SD-83's push
parser, whose `feed` already takes chunks.

**SD-76 — Kit content.** `sdk-plugin-testing` holds `HttpPluginContract` (the plugin contract), `PluginHarness`
(scripted transport, fake clock, built on `sdk-core`'s test fixtures) and `HttpTransportContract` (SD-34), in package
`org.dexpace.sdk.plugin.testing`, with the public surface §6.15 lists. It targets Java 8, so every module's tests may
depend on it, and depends on no Java 11 module (Gradle refuses a Java 8 module's dependency on one, "only compatible
with JVM runtime version 11 or newer", §B.1; hence `sdk-shrink-test` subclasses the contract itself, §10.2), and it
declares `api` each library a signature of that surface names:
`sdk-core`, `sdk-core`'s test fixtures (`testFixtures(project(":sdk-core"))`: `FakeHttpTransport`, `FixedClock`,
`ManualScheduler`), `junit-jupiter` (`DynamicTest`) and `mockwebserver3` (`MockWebServer`), so a module subclassing a
contract adds only
`testImplementation(project(":sdk-plugin-testing"))`; `junit-platform-launcher` is `implementation` (the listener
below) and `junit-platform-testkit` `testImplementation`, two catalog entries at the platform version matching
`junit-jupiter` 5.10.2 (1.10.2). It is in the root Kover aggregate with its own self-tests (the known-bad plugins of
§10.2 among them): each known-bad subclass carries a JUnit tag the kit's `test` task excludes, and a self-test runs it
through `EngineTestKit` and asserts the one failed case by its method name. The pinned-thread check of §10.2 is a
`LauncherSessionListener` the kit registers in
`META-INF/services/org.junit.platform.launcher.LauncherSessionListener`, so it loads in every test JVM that has the kit
on its classpath, the transports' and adapters' included; it captures `System.out` only when `jdk.tracePinnedThreads`
is set, so the JDK 8 `test` tasks see no change. The close-counting response body the contract and the slot
tests assert with, today a private class written again in each test class that needs one (`git grep -nE 'class
.*(Tracking|Counting)[A-Za-z]*Body' -- sdk-core/src/test` lists them at `a204323`), moves into
`sdk-core`'s test fixtures so both share one. **SD-77 — The kit is not published in this PR**: it omits
`dexpace.published-module`, is in `apiValidation.ignoredProjects`, and #547 stays open for publication after #457.
**SD-78 — Runtime coverage.** The
plugin contract runs on blocking, executor and virtual-thread paths in the kit (a `testOnJdk21` `Test` task with a JDK
21 launcher and `-Djdk.tracePinnedThreads=full`, wired into `check`, M11; the virtual-thread path is skipped on the
JDK 8 `test` task); the coroutine, Reactor and Netty paths run in those adapters' own test suites by subclassing the
contract. *Rejected:* one kit depending on kotlinx and Reactor (NFR-2's "core plus at most one
third-party library", the spec contradiction on the kit). *Evidence:* approved design §10.3; M11.

### 4.13 Consumers

**SD-79 — Adapter executors and SEAM-18.** The core has no default executor. The coroutines adapter defaults to the
sender's `executor()`, else `Dispatchers.IO.asExecutor()`; Reactor to the sender's, else `Schedulers.boundedElastic()`;
Netty requires one (the sender's or the argument). SEAM-18 is amended as §3 row 12 says.

**SD-80 — Coroutines adapter.** `suspend fun Sender.sendAwait(request, options = EMPTY, executor = …)`: cancelling the
coroutine cancels the future (which aborts the call), and a response the coroutine will not receive is closed. So the
adapter suspends through `suspendCancellableCoroutine` and resumes with `resume(response) { _, r, _ -> r.close() }`,
not through kotlinx's `CompletionStage.await()`, which drops unclosed a value whose delivery its cancellation races
(#271). Probed on kotlinx-coroutines 1.11.0 with 20,000 barrier-aligned races of the future's completion against the
coroutine's cancellation: `await()` left 3,864 responses on JDK 21.0.13 and 1,772 on 11.0.33 neither delivered nor
closed, where the engine's `complete` had won and so closed nothing (SD-27); the `resume` form left none. `fun
Sender.serverSentEvents(request, options = EMPTY): Flow<ServerSentEvent>`: each collection sends its own request, reads
on the executor, closes the response on completion, error and cancellation. `execute`, `send`, `completableFutureOf` and
`asAsyncCoroutines` are removed (#234 moot). The approved design §10.1 names the SSE function `events` in both
adapters; here it is `serverSentEvents` in both, which **needs maintainer confirmation**: "events" is the pipeline
event system's word in this design (`http.pipeline.events`, `CoreEvents`, `call.emit`, EVT-*), so `sender.events(r)` on
the type whose calls raise those events reads as the call's own events, while the SSE vocabulary at `a204323` is
`ServerSentEvent` and `readServerSentEvents`. The two adapters keep one name: a Kotlin file importing both aliases one
import, as it would any two libraries' extensions. *Rejected:* `events` (above); per-adapter suffixes
(`serverSentEventsFlow`, `…Flux`), which repeat the return type the signature already states.
**SD-81 — Netty adapter.** `fun Sender.sendNetty(request, promiseExecutor, options = EMPTY, executor = null):
Future<Response>`: the promise lives on the event loop; the engine runs on `executor
?: sender.executor()` (never the event loop, SD-53); cancellation in either direction aborts the call; a response the
promise cannot take is closed. **SD-82 — Reactor adapter.** `sendMono(request, options = EMPTY, executor = null)`: one
`sendAsync` per subscription, dispose aborts the call, and a response the `Mono` discards because a dispose raced its
delivery is closed by `doOnDiscard(Response::class.java) { it.close() }` on the returned `Mono` (#271): Reactor's
`fromFuture` hands such a value to its discard hook, a no-op unless one is set. Probed on reactor-core 3.8.5 with
20,000 barrier-aligned races and a subscriber that records every `onNext`, cancelled or not (Reactive Streams allows an
`onNext` after `cancel`, and the subscriber owns what it receives): without the hook 68 responses were neither
delivered nor closed on JDK 21.0.13, with it none. `serverSentEvents(request, options = EMPTY, scheduler =
boundedElastic())` (SD-80 on the name):
`Flux.usingWhen` over a per-subscription call, `Flux.generate` reading one event per request on `scheduler` (#324); the
reader-based `toFlux()` rejects a second subscriber with `IllegalStateException`. Reactor `Context` is not mapped to
thread-locals (§3 row 20) — **needs maintainer confirmation**.

**SD-83 — SSE.** An internal push parser `ServerSentEventParser` (`feed(bytes, offset, length)`, `endOfInput()`,
`poll()`) keeps partial-line state (a CR/LF pair and a BOM split across chunks) and partial-event state. A line ends at
its CR at once, and a `pendingCr` flag drops one LF that follows it, in the same chunk or the next, so a CR-only stream
delivers each event when its blank line arrives instead of one event late (#258). Lines are kept as bytes and decoded at
their end, so a UTF-8 sequence split across chunks decodes whole. `endOfInput()` keeps SSE-14: an unterminated final
line is content and a pending event with any field seen is dispatched (the WHATWG divergence #338 records as deliberate,
#305); a held prefix of a BOM that never completed is released as content (SSE-12). The field rules SSE-3…11 (an `id`
with NUL ignored, `retry` digits only) are unchanged. The partial line is a `java.io.ByteArrayOutputStream`, as #424
proposes, filled by bulk `write(bytes, offset, length)` calls (a chunk's unfinished tail, then the head that completes
it) and decoded with `toString("UTF-8")` (the `Charset` overload is JDK 10+); a line that starts and ends inside one
chunk is decoded from the chunk without a copy. It replaces the hand-written `ByteArrayBuilder`, whose KDoc's reason,
"the synchronization overhead of `java.io.ByteArrayOutputStream`", was paid per byte by today's reader and is paid per
chunk here; the stream's monitor is never held across a park, so nothing pins (§10.2).
`ServerSentEventReader.next()` polls and reads one chunk from its source only when no complete event is queued.
`SseStream`, `Flow` and `Flux` are built on the reader. Closing from another thread (#260): `SseStream.close()`, a
`Flow` collection's cancellation and a `Flux` dispose can arrive while the reading thread is inside a read of the body's
single-threaded buffer (IO-37), which a concurrent `close()` corrupts (#260's segment double-recycle). So a close from a
thread that is not reading marks the stream closed and fires the delivered response's abort handle (SD-27: OkHttp's
`okCall.cancel()`; the JDK transport's close of the JDK body stream beneath the buffer, on every JDK, since the native
future is complete once headers arrive and cancelling it then frees no read, SD-32), which fails a read blocked on the
socket; the body is released by the reading thread when its read returns, or at once by the closer when no read is in
progress, one atomic state deciding which. A response carrying no abort hook — one built directly, or returned by a
third-party transport that registered none (TRANSPORT-33) or was called on `Call.NONE` (SD-105) — ends a blocked read
only when it returns (a byte, the end, or the idle read timeout), which SSE-31 now states. #260 joins §1.3's constraint
issues with a stress test (cancel during reads
of an already-buffered fast stream, 20 runs: no exception but the cancellation's, no corrupted event), written as an
`HttpTransportContract` case (§10.3) so it runs on both transports, on JDK 11 and, through
`sdk-transport-jdkhttp`'s `testOnJdk21`, on JDK 21; beside it, a case whose server stalls the body after the first
event, the stream closed from another thread 300 ms into the blocked read: the read ends with the cancellation well
before the server's next write, on both transports and both JDKs (the plant "the JDK abort handle cancels the native
future" leaves the read blocked until the server writes). A line or an event has no size cap, as at base (SSE-19's
MAY): a server that never ends a line grows the parser's line buffer without bound, which the parser's KDoc and the PR
body state. *Evidence:* #549, SSE-39, #260; SD-32's probe of a delivered JDK body; at `a204323`, a stream over a direct
OkHttp call (read timeout 0) whose server held its second event 4 s, closed from another thread 300 ms into the
blocked read, ended that read about 100 ms later with `SocketTimeoutException`, the close discarding the body beneath
the reader (three runs, JDK 21.0.13).

**SD-84 — Paginators on `Sender`.** `Paginator(sender, initialRequest, strategy, maxPages, options)`;
`AsyncPaginator(sender, initialRequest, strategy, maxPages, options, executor = null)`, whose walk uses `executor ?:
sender.executor()` and fails at start with `IllegalStateException` when both are null (#406: `null` cannot mean
"inline"; the paired `(consumer)`/`(consumer, executor)` methods collapse to one each). The consumer runs on that
executor. Folds: #414 (`PageWalker` init, `isDone` check), #420 item 1 (`closeStagedPageQuietly`), #237
(`collectAllAsync` cancellation reaches the walk), #268 (SD-44), #477 (a `null` from a Java strategy's `parse` closes
the page's response before the walk fails with `NullPointerException`; PAGE-13's close-on-parse-failure covers it).
**SD-85 — `sdk-async-virtualthreads` is deleted**; the
docs give `builder.executor(Executors.newVirtualThreadPerTaskExecutor())`. **SD-86 — `sdk-example`** installs Auth (API
key), Logging, Idempotency, shows a derived pipeline and per-call options, and uses `Status.CREATED` (#442).

**SD-87 — `sdk-shrink-test`.** `ShrinkSurvivalApp` gains a sample third-party plugin (a hook, an interceptor and an
`Authenticator`), `sendAsync` with an executor, a `Monitor` subscription and `describe()` on both transports, asserting
results before printing the sentinel. It keeps the explicit `Io.installProvider` call: plugins are never
`ServiceLoader`-discovered (SD-35), and the fat jar the harness shrinks does not merge `META-INF/services` files, so a
`ServiceLoader` path is not this pull request's to guard. Keep rules: `sdk-core.pro` drops the `AsyncHttpClient` rule
and keeps `HttpTransport`'s members (SD-33) in place of its `HttpClient` rule; its `Request$RequestBuilder` and
`Response$ResponseBuilder` rules follow SD-101's renames to `Request$Builder` and `Response$Builder` in S2, the slice
that renames them, since a `-keep` naming a class that no longer exists keeps nothing, and §7.3's sweep, which greps
`RequestBuilder`, would pass as well if the two lines were deleted; a rule for the plugin SPI is added
only if deleting it makes `r8Run` fail (#505: the guard must reach what it claims). The engine's per-call state reaches
`Call`'s compare-and-set fields (the flags, the region and the hooks) by name through field updaters (§6.2.3),
reflective reaches R8 must keep consistent; `ShrinkSurvivalApp`'s sample plugin sends through the engine,
synchronously and with `sendAsync`, over both transports, which register their abort hook and enter a region per
attempt, so `r8Run` exercises all three. SD-48's MDC probe, `Class.forName("org.slf4j.MDC", false, loader)`, is a
by-name reach too, which `r8Run` does not show: the shrunk program carries `slf4j-nop`, whose MDC holds nothing, so a
probe that misses a renamed `MDC` only leaves the MDC propagator out and changes no output. This pull request adds no
rule for it and does not prove it survives R8; the MDC propagator's KDoc and the pull request body state that limit.
The transports' `.pro` comments name `HttpTransport` where they name the SDK's `HttpClient` and `AsyncHttpClient`
(§7.1). *Evidence:* M12;
`sdk-core/src/main/resources/META-INF/proguard/sdk-core.pro` at `a204323` keeps `Request$RequestBuilder`,
`Response$ResponseBuilder` and `HttpClient` by name.

**SD-88 — `OperationParams`.** `toRequestContext` is removed; `operationName` stays; generated code passes it as
`RequestOptions.operationName` (the codegen docs say so). *Evidence:* SEAM-28.

### 4.14 Spec, docs and bookkeeping

**SD-89 — Spec structure.** Section numbering §1–§20 is kept. New prefixes `PLUG` (plugins and ordering), `CALL` (the
call), `TRUST` (trusted origins and secrets), `EVT` (events); `PIPE` continues from PIPE-41, since retired ids are
never reused (§9), and a "Retired requirements" appendix
maps each to its successor. The contradiction rows of Appendix A.3 are resolved as SD-22, SD-27, SD-40, SD-46, SD-55,
SD-63 and SD-78 decide: each is amended but BODY-22 and BODY-23, deleted, and NFR-2, kept (the spec ledger's §4.1 rows
1–7). #338's rows that this pull request decides: RETRY-27/RETRY-20 by SD-55; RETRY-2/XCUT-6 by SD-55's
capability-first rule; PIPE-40/REDIR-6/22 in REDIR's favour by SD-59 and PIPE-52; OBS-32's unit by SD-69's recipe;
§8.3 deleted. Its SSE-14/16 row stays open: SD-83 amends both for the push parser and keeps the WHATWG divergence the
row records. Its other rows are in sections this pull request does not rewrite (§1.2). Appendix C's hand-kept
"664 requirements across 19 subsystems" line is replaced by the command that derives it.

**SD-90 — Docs.** Rewritten: `docs/pipelines.md`, `docs/architecture.md`, `docs/http.md` (context sections, transport
interface), `docs/http-body-logging-and-concurrency.md` (response logging, adapters), `README.md`, `docs/codegen/*`
(services hold a `Sender`). Historical documents (`docs/refs-comparison.md`, `docs/openai-java-deep-dive.md`,
`docs/implementation-plan.md`, `AUDIT.md`, `docs/superpowers/specs/2026-05-14-transport-layer-design.md`) are not
rewritten; each gains one line naming `a204323` as the revision its symbols describe. Also corrected: `docs/io.md`'s
zero-copy paragraph (SD-106), and `README.md`'s claim that Digest authentication works (nothing drives a
`ChallengeHandler`; #464).

**SD-91 — `CLAUDE.md` and skills: precondition.** Edits to `CLAUDE.md` (module table, Java-21 and detekt exceptions,
package list, architecture layers, "Build & Run"), `AGENTS.md` and `.claude/skills/*` (references to deleted paths,
names a commit removes from the file a skill pins them in, modules and requirement ids, such as the raw REDIR-28
record `java-sdk-designing-code`'s `secrets-leave-only-through-a-redactor` calls the spec's one carve-out, which SD-59
removes; the `-jvm-default` departure rule SD-74 adds to `java-sdk-checking-style/references/departures.md`) need the
maintainer's own message, or an issue the maintainer files or names before the build starts, since the builder's own
message authorises none (`java-sdk-curating-skills` "Upkeep"); they take scope `skills`, or none in a commit that also
moves, deletes or renames what they name (the implementation plan, §2.2), and run the skills lint and its unit tests.
Until then S10 cannot finish and the build does not start.

**SD-92 — Closing.** Each issue §1.2–§1.4 name by number takes one of four outcomes, by what the diff does to it
(`.claude/skills/java-sdk-shipping-prs/references/closing-issues.md`), but #475, which the pull request leaves
untouched, as it does the issues §1.3 calls unaffected without naming them:

1. `Closes #N`, one line per issue: every ask is met at the head, a bug whose defective code the diff deletes or
   replaces included (the PR body names its proving test, §10.5, or the deleted symbol). Counted with
   `grep -c '^Closes #'` against §1.2, §1.3 and the issue ledger's "closes" column. A redesign issue whose optional
   part this design defers (#543's transport connection events and #544's async delivery, SD-72; and #540's Reactor
   `Context` mapping, SD-82, which #540 lists unconditionally, once the maintainer records its move on #540) closes
   this way, its `Closes` line naming the deferral, and the deferred part goes, with
   the approved design §13's list, to one open issue (#567) filed before the pull request
   opens and referenced by it
   (`closing-issues.md#closing-issue-read-whole`: pending work an issue leaves goes to an open issue).
2. Closed after merge by a comment: an issue whose only unmet part the approved design or a recorded decision
   declines (#448, #459, #463, the bug #249, whose runtime-exception scenario SD-23 declines, and the enhancement #27),
   the comment stating the decline, which the PR body and the code that has it also state
   (`commits-and-prs.md#limitation-stated-where-it-lives`); the spike #526, with its numbers; and an issue made moot
   because the diff deletes its code (§1.3, #343, #361, #371), or a bug whose asked behaviour a decision here declines
   while deleting its code (#317), closed as not planned with the deleted symbol named, as #552 §3 closed its moot
   issues.
3. Referenced with another verb, never by a keyword or a sidebar link: an issue the diff reaches without finishing it,
   whether a part is blocked on an open decision or another issue (#338, #453, #455, #464, #470, #547, #213, #566), left
   to another issue (the test-gap issues #332–#335), or untouched on a symbol or mechanism the diff changes (the issue
   ledger's section 13.7, #562); §1.4's out-of-scope issues (#567 included); and the tracking issues #524 and
   #552, whose bodies are updated in place. The issue ledger's **Referenced** rows are exactly these.
4. An issue a "needs maintainer confirmation" decision governs takes outcome 1, 2 or 3 by the answer, which comes
   before the build of that part and so before the pull request is marked ready for review (it opens as a draft
   after S1, since CI runs only on pull requests and SD-8 needs CI's measurement in S1; the implementation plan, §2.3).

The credential leaks (#555–#561: M13, M15, M17's two, M19, M16, SD-59's raw `Location` record) are filed as public
issues (SD-94) and take
these outcomes as any defect does, by the route the implementation plan's §1.3 records: fixed here (route B), outcome 1;
fixed on `main` first (route A, recommended), none, as the pull request that fixed it closes it and this one carries
its tests as regression tests (`closing-issues.md#closing-issue-fixed-upstream`). #558 is the exception: SD-31 now has
each transport send a caller-set `Proxy-Authorization` as its native client does, so #558 was closed as by design, not
fixed.

Before the body lists an issue under outcome 1 or 2, the issue is read whole and each question it leaves open is
carried to an open issue or the PR text (`closing-issues.md#closing-issue-read-whole`,
`#closing-issue-open-questions`), and the head is searched for the closing set's numbers
(`git grep -nE '(#|issues/)(<N>|<M>|…)([^0-9]|$)' -- . ':!docs/superpowers'`): a sentence that calls a closing issue
open, undecided or pending, or states its defect as current, is rewritten in S10, while a citation giving it as a
rule's or a fix's reason stays (`#closing-issue-cited-in-the-tree`). At `a204323` such sentences are the 12 lines of
`docs/codegen/*` that leave #467, #471 and #472 undecided (`git grep -nE '#(467|471|472)([^0-9]|$)' a204323 --
docs/codegen | wc -l`), and in the skills (under SD-91's precondition) `design-rules.md`'s statements that #476's
loops, #258's reader and #448's drain still behave as filed.

#524's and #552's bodies are updated in place
(`.claude/skills/java-sdk-planning-work/references/large-changes.md#tracking-issue-state-in-its-body`).

**SD-93 — Title, body, Breaking.** Title `feat!: replace the step pipeline with plugins and one engine` (60 characters,
67 with a three-digit ` (#N)` appended; re-measured at opening with the number it will get, which must stay ≤ 72).
The body's Breaking section is derived mechanically from
`git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^-[^-]'`, grouped by class and read by class, name and
descriptor (a removed `synthetic` `$default` or `DefaultConstructorMarker` line is a lost stub too), each entry with
what a caller writes instead; plus each `@Throws` added or dropped on a surviving member, which no dump records
(`git diff origin/main...HEAD -- '*/src/main/*' | grep -E '^[-+][[:space:]]*@Throws'`), and every behaviour break of
§8.3 (`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md`).

**SD-94 — Tracker re-search** right before S1, with the terms of §12 and `created:>=2026-12-16`; each new issue joins
this design with a decision or is named outside it with the reason. The thirteen pre-S1 issues are filed on 2026-12-17
so the re-search finds them: the lookalike-host (#555, M13; SD-40) and backslash (#556, M15; SD-40) leaks, the tunnel
407 (#557, M17; SD-31), a caller-set `Proxy-Authorization` OkHttp sends to an origin in a tunnel (#558, M17; SD-31),
the no-authority URL `UrlRedactor` returns verbatim (#559, M19; SD-70), the JDK transport's URL failures quoting the
whole request URL (#560, M16; SD-29), Redirect's raw log of an unresolvable `Location` (#561, SD-59), the JDK client's
`authenticator()` (#562, M18; §1.4), the JDK transport's `NullPointerException` on a `CONNECT` 407 (#563, M18; SD-31),
the raw `InterruptedException` OkHttp's connect throws out of `OkHttpTransport.execute` (#564, SD-30), Redirect and the
paginator resolving links by RFC 2396 (#565, SD-59), RETRY-5's and RETRY-12's departures from RFC 9110 §9.2.2 (#566,
SD-55), and the deferred-features tracking issue (#567, SD-92); SD-91's precondition (implementation plan §1.2) was
authorised directly by the maintainer on 2026-12-17, as #552's body records. The issue ledger names each one's outcome.
The seven credential leaks (#555–#561) were filed as public issues by `CLAUDE.md`'s "Filing issues" (`bug`, `security`,
the severity each probe shows), each with an issue-ledger row and SD-92's outcome: a private report would keep nothing
private, since the repository and the branch carrying this design's probes are public, this design reaches `main` before
S1 (SD-96), nothing is released, and private vulnerability reporting is off (implementation plan §1.3 gives each fact's
command). On 2026-12-17 the maintainer confirmed **route A** (fix #555–#561 on `main` first via standalone pull requests
before S1).

**SD-95 — "Companion spec"** in the approved design §11 and #548 means `docs/product-spec.md` §15 (instrumentation) and
§18 (async adapters); no other file exists.

**SD-96 — Design files land first.** This document and its two ledgers reach `main` in a docs pull request before S1, so
the build pull request adds no file under `docs/superpowers/`.

**SD-97 — detekt reach.** The detekt skip on `sdk-transport-jdkhttp` stays (re-enabling it is separate work with 71
findings, M10, and #326 tracks it); the PR's lines there are held to detekt's rules in review. The new modules
`sdk-plugin-testing` and `sdk-instrumentation-otel` target Java 8, so detekt runs on them; `sdk-benchmarks`' JMH source
set is one detekt does not reach (§6.17).

**SD-98 — Configuration (#467's remainder).** `RequestOptions.Builder` gains `timeoutFrom(source: Configuration, key:
String)`, `attemptTimeoutFrom(source, key)` and `maxRetriesFrom(source, key)`. Each reads `source.get(key)` (CFG
layering) and sets its field only to a usable value — a duration that parses, is positive and fits `Duration.toNanos()`,
or an integer ≥ 0; anything else (unset, `abc`, `-5s`, `0`, `200000d`) leaves the field as it was, and none throws
(CFG-5). The caller names every key, so core adds no unprefixed process-wide key, and each value means what its field
means (SD-16): `HttpPipeline.builder(t).defaults(RequestOptions.builder().timeoutFrom(cfg, "ACME_TIMEOUT").build())`, a
per-call value still winning by SD-16's merge. These replace `HttpRetryOptions.fromConfiguration(source)` (#467's
`fromConfiguration(key, source)`); `HttpLogLevel.fromConfiguration(key, source, default)`, already caller-keyed, moves
to `plugins` unchanged. `Configuration.parseDuration` returns `null` instead of throwing `ArithmeticException` on an
overflowing value (#291), which `getDuration` and the new methods share. Deleted: `Configuration.MAX_RETRY_ATTEMPTS` and
`Configuration.LOG_LEVEL` (unprefixed, no reader at the head) and the process-wide slot (`getGlobalConfiguration`,
`setGlobalConfiguration`): `LeakDetector` and `ProxyOptions.fromEnvironment()` read `Configuration.builder().build()`
(environment variables and system properties), so a program that enabled leak detection through the slot sets the
`dexpace.leak.detection` system property instead (CFG-3's form). CFG-13 is deleted and CFG-14, CFG-28 and CFG-37
amended. Deleting the slot **needs maintainer confirmation** (it reverses CFG-13 and the documented way to turn leak
detection on); the rest does not wait on it. *Rejected:* a `RequestOptions.fromConfiguration(source, timeoutKey,
attemptTimeoutKey, maxRetriesKey)` factory (positional nullable strings at a Java call site); keeping the slot (#467:
one mutable process-wide slot in a toolkit that hosts several generated SDKs in one JVM). *Test:*
`RequestOptionsConfigurationTest` over a hermetic `Configuration` (`envSource`): the three keys resolve; each bad value
above leaves its field unset and nothing throws, as do the boundaries (the longest duration `toNanos()` holds is set,
one unit longer is not; `maxRetries` `2147483647` is set, `2147483648` is not); a pipeline holding the resolved
defaults, sent with a per-call `timeout`, uses the per-call value, read by a recording transport as `call.remaining()`
under a `FixedClock` (#467's acceptance). `ConfigurationTest` gains `getDuration` of `200000000000000d` returning the
default (#291). The slot's deletion takes away the seam through which the tests listed in §10.1 install a hermetic
configuration at `a204323`, and the process environment is no substitute: a host may set `HTTPS_PROXY` (the one this
design was checked on does), so a row expecting no proxy from it fails there. So resolution rows call
`ProxyOptions.fromConfiguration` and `LeakDetector`'s internal `resolveContained` with a hermetic `Configuration`;
`fromEnvironment()` is held as equal to `fromConfiguration(Configuration.builder().build())`, which holds whatever the
host sets; a transport row needing the proxy applied sets `https.proxyHost` and `https.proxyPort`, which
`fromConfiguration` reads before `HTTPS_PROXY` (probed at `a204323` on a host with `HTTPS_PROXY` set: the properties
won, §B.19), and restores them in `finally`; `LeakDetectorTest` turns detection on by setting
`dexpace.leak.detection` before loading its fresh copy of the detector and clears it after; the row feeding the
one-time resolution a failing global configuration is *dropped* with the slot (no other route reaches it with one), its
containment held by `resolveContained` called with a throwing source. *Slices:* the builder methods and #291 in S4, the
deletions in S9. *Evidence:* #467 and its 2026-12-14 comment; the comment closing
pull request #150; `git grep -l 'getGlobalConfiguration' -- 'sdk-*/src/main/**'` → `Configuration.kt`,
`LeakDetector.kt`, `ProxyOptions.kt` at `a204323`.

### 4.15 The rest of #552

The request for this work puts every open #552 sub-issue in this pull request (§1.1). The decisions above fold most of
them into code the redesign rewrites; those below cover the rest, each with its symbols, change, test and slice. A part
that waits on an open maintainer decision or another issue is named with it and stays open (SD-92).

**SD-99 — An internal API tier (#469, #396).** New annotation `org.dexpace.sdk.core.InternalDexpaceApi`:
`@RequiresOptIn(level = RequiresOptIn.Level.ERROR)`, `@Retention(BINARY)`, on classes, functions, properties,
constructors and type aliases. New package `org.dexpace.sdk.core.internal`, every public declaration of which carries
it. The root `apiValidation` block adds `nonPublicMarkers += "org.dexpace.sdk.core.InternalDexpaceApi"` and
`ignoredPackages += "org.dexpace.sdk.core.internal"` (#469's two lines), so no dump lists them, and each module that
uses one opts in in its own build script (`compilerOptions { optIn.add("org.dexpace.sdk.core.InternalDexpaceApi") }`):
`sdk-core` itself (Kotlin demands the opt-in in the declaring module too, probed; its main, test and test-fixture
sources import the moved helpers: `grep -rlE
'org\.dexpace\.sdk\.core\.(util\.(Futures|RetryUtils|SdkInfo|ValueEquality|DateTimeRfc1123)|generics\.checkRequired)'
sdk-core/src/{main,test,testFixtures}` → 20, 10 and 1 files at `a204323`), both transports and the Netty adapter. Java
compilers ignore opt-in markers, so a Java caller reaches the tier unwarned; the package name and each type's KDoc carry
the warning there, and the `InternalDexpaceApi` KDoc says so. For the same reason nothing that sets trust or the secret
registry enters the tier: the paginator anchor and slot configuration stay `@JvmSynthetic internal` (SD-36, SD-44),
which javac cannot call, so the tier gives a plugin no route around TRUST-10. Moved into the tier: `Futures` (the Netty
adapter and `TransportFailures` read it), `closeQuietly` behind the file facade `Closeables` (#396: the JDK transport's
copies in `AsyncResponseBridge` and `BodyPublishers` are deleted), `checkRequired`, `RetryUtils`, `ValueEquality`,
`DateTimeRfc1123`, `SdkInfo` and SD-105's transport helpers; the Kotlin-`internal` `Uuids` moves to the package
unchanged. *Rejected:* plain public helpers (#396 as filed: each becomes a compatibility promise, #469's objection);
Kotlin `internal` (does not cross modules); a separate opt-in `client.spi` package for transport helpers (#455's sketch:
a second marker for the same promise). *Test:* after `apiDump`, `grep -c 'org/dexpace/sdk/core/internal/' */api/*.api`
prints 0 for every file; a planted use of `Futures` in a module without the opt-in fails `compileKotlin` with the opt-in
error; the JDK transport's suite passes on the shared `closeQuietly`, which catches `Throwable` where the copies caught
`Exception` or `IOException` (the difference #396 records), and since no test reads that difference at `a204323` (`git
grep -n closeQuietly -- 'sdk-transport-jdkhttp/src/test/**'` prints nothing), a `CloseablesTest` pins it: a `null`, and
a close throwing `IOException`, `RuntimeException` and `Error`, each return normally. *Slice:* S2. *Evidence:* #469,
#396; binary-compatibility-validator 0.16.3 (`gradle/libs.versions.toml`) reads `nonPublicMarkers`.

**SD-100 — Packages without catch-alls (#470, #418).** `util` and `generics` are dissolved in S2, before new code is
written against them (SD-11's rule): `Clock` → `org.dexpace.sdk.core.config`; `ProxyOptions` →
`org.dexpace.sdk.core.client`; `Builder<T>` → `org.dexpace.sdk.core` (the root package); `checkRequired` and the other
helpers → `internal` (SD-99). `util/Annotations.kt`, whose two helpers no main code calls, is deleted with
`implementation(libs.kotlin.reflect)` in `sdk-core/build.gradle.kts` and the catalog entry only it uses, so `sdk-core`
ships no `kotlin-reflect` (#418). With the runtime in `http.pipeline` (SD-10), the `pipeline` vs `http.pipeline` clash
ends. Left open, blocked: moving the exception tree out of `http.response.exception` into an `errors` package — where
that tree lives is part of the exception model (#449), which the approved design (§2) excludes and the maintainer has
not decided. Not adopted: deleting `Builder<T>` (#470's proposal) — SEAM-29, a MUST, requires a shared builder contract
and `CLAUDE.md`'s conventions name it; its only consumers, the builder-folding steps, go with this pull request, so
deleting it is a SEAM-29 decision of its own. *Test:* §7.3's sweep also runs `git grep -n
'org\.dexpace\.sdk\.core\.\(util\|generics\)'` and prints nothing at the head; `./gradlew :sdk-core:dependencies
--configuration runtimeClasspath` lists no `kotlin-reflect`. *Evidence:* #470, #418; SEAM-29.

**SD-101 — Public API shape (#469's remainder, #372's overloads).** Builders are `X.Builder`: `Request.RequestBuilder` →
`Request.Builder`, `Response.ResponseBuilder` → `Response.Builder`, the top-level `ConfigurationBuilder` →
`Configuration.Builder`, and the new pipeline builder is `HttpPipeline.Builder` (§6.4). One construction style:
`ProxyOptions` gets a private constructor, `builder()` and `newBuilder()` in place of its positional constructors;
`ClientLogger` loses its three `KClass` constructors (Kotlin callers pass `X::class.java`). Data classes that must be
able to grow become final classes with `equals`, `hashCode` (`Objects.hash`) and `toString` written out: `BearerToken`
(its `toString` keeps redacting, closed #47), `AuthenticateChallenge`, `AuthorizationHeader` (its hand-written
`toString` redacts the header value, #303's site for this type), `CursorResult`; #469's other three,
`HttpRetryCondition`, `HttpRedirectCondition` and `AuthResolution`, are deleted (§7). `Request`, `Response`, `Headers`,
`MediaType` and the serde subclasses stay data classes: #469 does not ask for them, and #452 holds the
`Request`/`Response` question. Kotlin types leave the Java API: `Tristate.fold` and `JsonField.fold` take
`java.util.function.Supplier<out R>` and `Function<in T, out R>` and stop being `inline` (§6.18 has the compiled shapes;
the use-site variance is required, since both classes are covariant in `T` and `Function<T, R>` fails "type parameter
'T' is declared as 'out' but occurs in 'invariant' position"; Kotlin lambdas still convert, but an `inline` function
over Java functional interfaces fails `-Werror` with "expected performance impact from inlining is insignificant", and
a caller's non-local `return` from a fold lambda no longer compiles, "'return' is prohibited here": a source break §8.2
lists; probed with Kotlin 2.4.0 under the build's flags); the `Sequence` form of `readServerSentEvents(source)` is
`@JvmSynthetic`, which hides it from Java source but keeps the method, so a compiled Java caller still links and the
dump keeps the line, marked `synthetic`; `MdcSnapshot.withMdc`, `IdempotencyKeyStep.keyStrategy` and
`TraceIdType.generate` go with their types (SD-49, SD-65, SD-102). *Rejected:* keeping `HttpPipelineBuilder` top-level
(the one builder outside the rule, beside `Redirect.Builder` and the rest). *Test:* a Java test in
`sdk-core/src/test/java` names each renamed builder and calls both `fold`s with lambdas; at the head, `grep -hE
'Lkotlin/(jvm/functions|reflect|sequences)/' $(ls */api/*.api | grep -v coroutines) | grep -v ' synthetic '` prints
nothing (12 lines, all in `sdk-core.api`, at `a204323`). *Slice:* S2; the items of deleted types go with them.
*Evidence:* #469.

**SD-102 — Instrumentation Java can implement, proven on OpenTelemetry (#468's remainder, #264, #376).** Deleted:
`InstrumentationContext`, `NoopInstrumentationContext`, the value classes `TraceId`, `SpanId`, `TraceFlags` and
`TraceState`, and `TraceIdType` with its generators (SD-58 removes `httpTracerFactory`). `Span.context` is replaced by
`Span.traceId: String` and `Span.spanId: String`, the all-zero W3C ids on a span that has none (`NoopSpan`), and
`makeCurrentWithLoggingContext` writes its MDC keys only when neither `traceId` nor `spanId` is all zeros (what
`InstrumentationContext.isValid`, "real (non-sentinel) identifiers", reports at `a204323`, and OBS-26's "no trace";
the function itself checks `isRecording` there, so a span that is not recording but carries valid ids, such as a
sampled-out OpenTelemetry span, now gets the keys). New unpublished
module `sdk-instrumentation-otel`, package `org.dexpace.sdk.instrumentation.otel`: Java 8 bytecode, `sdk-core` plus
`io.opentelemetry:opentelemetry-api` 1.69.0 (its classes are major version 52, Java 8), both declared `api` because
the entry point's signature names a type of each (`dependency-scope-follows-the-abi`), and `opentelemetry-sdk-testing`
for tests, each a new catalog entry; one public entry point, `object OpenTelemetryTracing` with
`@JvmStatic fun tracer(io.opentelemetry.api.trace.Tracer): Tracer` (§6.18), whose spans map `setAttribute`, `setError`,
`end`, `end(throwable)` and `makeCurrent` onto OpenTelemetry's and report its ids as Strings. Like the kit (SD-77) it
omits `dexpace.published-module` and is in `apiValidation.ignoredProjects`, and, as the kit is, in the root Kover
aggregate (a `kover(project(…))` line in the root build, which lists its modules one by one at `a204323`), so its
classes count toward the floor and reach §10.7's per-class review; publication is #213's, after #457, since a
published module fixes the OpenTelemetry API majors it supports — the support-matrix question the approved design §10.3
gives #457 for the kit. The `Tracer` KDoc names this module instead of one that does not exist (#376). *Rejected:*
`@JvmName` on the value classes' getters (Java still cannot construct them; #264 asks for plain Strings); publishing the
module now (#457 is open). *Test:* a Java class in `sdk-core/src/test/java` implements `Tracer` and `Span` overriding
only abstract members, and `javap` on it shows `getTraceId()`, no mangled name; `OpenTelemetryTracingTest` runs a
pipeline with `Logging.builder().tracer(OpenTelemetryTracing.tracer(…))` against `InMemorySpanExporter`: a 503-then-200
call exports one call span named by `operationName` and two attempt spans whose parent it is, their ids equal
OpenTelemetry's, and the MDC holds the trace id inside `makeCurrentWithLoggingContext` (the test installs SLF4J's
`BasicMDCAdapter`, as `MdcSnapshotTest` does at `a204323`: `slf4j-nop` 2.0.18 installs `NOPMDCAdapter`, which stores
nothing, `javap` on `NOPServiceProvider`); the attempt spans are
`SpanKind.CLIENT` with SD-62's attributes, the 503's with status Error and `error.type` `503` and the 200's with status
unset, and the call span is `INTERNAL` (#262; plant: end every span as a success); and a request carrying a
caller-set `Authorization` and a planted value of a `secretQueryParameter`, and one whose URL holds a two-`@`
userinfo, each once answered and once failing on a refused connection through the OkHttp transport (a Java 8 test
dependency of the module), export no span attribute and no recorded exception event (its `exception.message` and
`exception.stacktrace`) holding a planted value (XCUT-19 for the spans this module exports; SD-29, SD-70). *Slice:* S7,
but the deletion of `InstrumentationContext`, `NoopInstrumentationContext`, the trace value classes and `TraceIdType`,
which lands in S9: `CallContext` and the other `http.context` types hold an `InstrumentationContext` until S9 deletes
them (`git grep -l InstrumentationContext a204323 -- 'sdk-core/src/main/**'`). *Evidence:* #468, #264;
`grep -c 'getTraceId-\|getSpanId-\|getNOOP-' sdk-core/api/sdk-core.api` → 12 at `a204323`; the 1.69.0 jar's
`io/opentelemetry/api/trace/Span.class` header.

**SD-103 — The transport SPI is `HttpTransport` (#458's remainder).** The SPI SD-29 describes is
`org.dexpace.sdk.core.client.HttpTransport`, not `HttpClient`, which ends the clash with `java.net.http.HttpClient` that
every Java caller of `JdkHttpTransport.create(client)` meets and that `JdkHttpTransport.kt` spells out in full.
`HttpTransport` is new in S4, so it collides with nothing (SD-11): the transports implement it beside the old
`HttpClient` and `AsyncHttpClient` from S5 (approved design §14 step 1), and S9 deletes those two with the rest of the
old runtime. The conformance class is `HttpTransportContract`. Every implementer changes anyway, since the abstract
member becomes `execute(request, call)` (SD-29), so the rename adds no migration step. *Rejected:* keeping `HttpClient`
(the clash stays for every JDK-transport user, and the name says "client" for the one type callers never call); renaming
in S9 (renames reviewed code, SD-11). *Evidence:* #458; approved design §16 leaves class names to the build.

**SD-104 — JDK response-body reads are bounded (#458's remainder, #221).**
`JdkHttpTransport.Builder.readTimeout(Duration)` and a `readTimeout: Duration` appended as the last defaulted parameter
of `JdkHttpTransport.create(client, responseTimeout, droppedHeaderLogging, readTimeout)` (`@JvmOverloads`, as today)
set the longest gap allowed between response-body bytes. Appended last, it leaves every Java arity of `create` meaning
what it means at `a204323` — `create(client, d)` still sets `responseTimeout`, so a Java caller sets the read timeout
through the four-argument form and Kotlin by name (`create(client, readTimeout = d)`) — and replaces only the
`create$default` stub, which §8.2 lists; placed second, it would silently rebind Java's `create(client, d)` (probed:
javac binds that call to the `(HttpClient, Duration)` arity whichever parameter it is). Default 10 s, OkHttp's
default read timeout, so swapping transports keeps the bound (#467); `Duration.ZERO` means none, as in OkHttp, for a
quiet SSE stream; a negative value is rejected with `IllegalArgumentException` when set
(`builder-rejects-unusable-settings`), and one too large for `toNanos()` (from 106,752 days, where it throws
`ArithmeticException: long overflow`, JDK 11.0.33) means none too, by SD-21's saturating rule, never a throw from
every read. The JDK `ResponseAdapter` wraps the body `InputStream` in an internal `IdleTimeoutInputStream` that
arms a one-shot task before each blocking `read` and cancels it when `read` returns, on one daemon
`ScheduledThreadPoolExecutor` per transport, built with the transport, with `setRemoveOnCancelPolicy(true)` and
`allowCoreThreadTimeOut(true)` under a 1 s keep-alive: its one thread starts at the first armed read and ends after a
second with nothing queued, so it lives only while a read is armed or just was, and `close()` does not shut the
executor down (SEAM-14's owned executor is released all the same: its thread is gone a second after the last read, the
transport closed or not, which the *Test* below waits for). Its thread factory names the
thread and sets its context class loader to the transport's own, as `LeakDetector`'s reaper does, since each restart
runs on the reading thread and would otherwise keep that caller's loader (#487's mechanism, closed with
`RetryRecovery`'s scheduler). A transport is often never closed (a BYO client's, or one built per use), and a
default-policy executor keeps its thread forever, one per such transport; an executor shut down in `close()` throws
`RejectedExecutionException`, unchecked, out of the `read` of a body that outlives the transport (on JDK 11–20 a managed
client's `close()` waits for no open body, and a BYO client's never does); and one created on first use races `close()`
into a thread nothing ends (§B.12: a task due at 3 s under the 1 s keep-alive fired at 3,001–3,002 ms, the thread was
gone 1.5 s later and a later task started a new one, on JDK 8u514, 11.0.33 and 21.0.13). This is the one thread the SDK
starts for a deadline, and not what SD-21 and SD-30 reject: those bound a call, which the caller's scheduler, its parked
thread or Okio's watchdog serves, while a body is read after the call has returned, where none of them exists, and the
JDK client has no read timeout, so the transport that owns the socket owns this bound (IO-40). A
`read` that the JDK
body stream's `available()` says its current buffer can serve arms nothing (that stream serves a read from its current
buffer without waiting; where `available()` reports 0 the task is armed), and each stream reuses one `Runnable`, so on
JDK 21 a body pays one scheduled task and one cancel per read that waits on the network, not per read; this matters
because the default is on for every JDK-transport caller and the queue's lock is shared by every stream of the
transport. Probe: against a server sending 10 body bytes, then 10 more 1.5 s later, an 8 KiB `read` returned the 10
buffered bytes at once on JDK 11.0.33 and 21.0.13; `available()` reported 1 before it on 21.0.13 and 0 on 11.0.33, so
on JDK 11 every read is armed, as without this rule. The task and the read race through one compare-and-set on the
stream's armed deadline: a read records its deadline before it schedules the task and clears it by compare-and-set
when `read` returns, throwing the timeout when that fails; the task closes the stream only if its compare-and-set
claims a recorded deadline that has passed. A cancel alone stops nothing once the task has started
(`ScheduledFuture.cancel` returns `true` for a running task), and the reused task of an earlier read, starting as that
read returns, would otherwise close the stream under the next one: a task that checked only an "armed" flag did, in a
forced interleaving on JDK 8u514, 11.0.33 and 21.0.13, where the deadline claim did not (§B.12). A task that fires
closes the JDK stream, which ends the blocked `read`, and the wrapper throws a retryable `NetworkException` whose cause
is a `SocketTimeoutException`, leaving the interrupt flag alone (TRANSPORT-4); new TRANSPORT-37 states the bound. A
behaviour break (§8.3). Probe, run for this design: closing an `ofInputStream()` body from another thread 500 ms into a
stalled body ended the blocked `read` with `IOException: closed` at 508 ms on JDK 11.0.33 and 513 ms on 21.0.13.
*Rejected:* bounding the body by the call `timeout`, as #221 was filed (the call timeout ends at headers, SD-16, so one
field would carry two meanings); a wrapper in core (IO-40: the transport that owns the socket owns its deadlines); no
default (keeps #221's hang); `readTimeout` as `create`'s second parameter (rebinds Java's two-argument call, above);
an executor created on first use and shut down in `close()` (the thread leak and the unchecked rejection above).
*Test:* the `HttpTransportContract`
read-timeout rows of §10.3, both transports: the stall, timed as every wire row is, by a lower bound and the server's
hold (≥ 1 s and < 3 s, never a tight margin after the 1 s); zero meaning no bound; and bursts then a stall, which reads
every burst and cuts only the stall, so a reused task that stops re-arming shows; a JDK test that `readTimeout` and
`create` reject `-1 ns` and that `Duration.ofSeconds(Long.MAX_VALUE)` reads a body without arming a task or throwing;
a JDK test that the watchdog thread
ends within the 1 s keep-alive (bounded by the failsafe) after the last read, on a managed and on a BYO-client
transport neither of which is closed, that a stalled body read after `close()` still ends in the timeout, not in
`RejectedExecutionException`, and that a watchdog thread a read starts on a thread with a sentinel context class loader
holds the transport's loader instead (#487); and an `IdleTimeoutInputStream` test over a stub stream, with the
executor injected: `read` returning on a barrier the armed task also waits on (1,000 races per run, 10 runs) gives
data with the stream open or the timeout, never `IOException: closed` on that read or the next, and read N's task,
started and held until read N + 1 is armed, does not close the stream before read N + 1's own deadline (the plant
"check an armed flag only" fails it), and a read over a stub whose `available()` is positive hands the injected
executor no task while one whose `available()` is 0 hands it one (the plant "arm every read" fails it). *Slice:* S5.
*Evidence:* #221, #458; the probes.

**SD-105 — Transport rules written once (#455's remainder, #390, #392).** The internal tier (SD-99) gains
`OutboundHeaderPolicy` — the restricted names as a constructor parameter (the JDK client also rejects `Connection`,
`Expect` and `Upgrade`), the bounded dropped-header log dedup both `RequestAdapter`s carry as
`shouldWarnForDroppedHeader` (#390), "an explicit `Content-Type` wins" (TRANSPORT-10, replacing OkHttp's
`resolveOkHttpContentType` and the JDK's `attachDerivedContentType`) and the empty body for a body-less POST, PUT or
PATCH (TRANSPORT-26) — and `ResponseAssembly`: the inbound-header copy both transports write as `addInboundHeader`,
closing the native response when adapting it fails, and, on `Call.NONE` (a direct `execute(request)`, fast path 1),
which drops `onAbort` hooks (CALL-3), attaching the hook the transport built for it to the response as its abort handle
(SD-27), so an SSE stream closed from another thread still aborts a blocked read (SD-83); a third-party transport
attaches none. `ProxyOptions.toProxySelector()` replaces both transports'
`NonProxyHostSelector` (#392). Classification is SD-29's `TransportFailures`. Left open, blocked on #457 as the kit is
(SD-77): publishing the conformance suite as an artifact, for which #455 stays open. *Test:* the two
byte-identical `RequestAdapterDroppedHeaderLoggingTest` files become one `OutboundHeaderPolicyTest` in `sdk-core`;
`HttpTransportContract` gains TRANSPORT-26's body-less POST/PUT/PATCH case
(only OkHttp's suite has it today) and TRANSPORT-10's explicit `Content-Type` case; `ProxyOptions.toProxySelector()`
gets a test of its own (a bypassed host, another host, a URI with no host) and the contract a non-proxy-host case run
through both transports, which neither selector had at `a204323` (`git grep -n NonProxyHostSelector --
'*/src/test/**'` prints nothing; the transports' `ResponseAdapterLeakTest` and `ResponseAdapterCloseOnFailureTest`,
kept, hold `ResponseAssembly`'s close through each transport). *Slice:* S5. *Evidence:* #455, #390, #392.

**SD-106 — The file body's surface (#453's remainder).** `FileRequestBody.toByteBuffer()`, which only tests call, is
deleted (with BODY-36, the MAY it realised), and the "Performance hint to transports" KDoc and `docs/io.md`'s
zero-copy paragraph are rewritten to what the transports do: both call `FileRequestBody.writeTo`, the JDK transport
through a pipe for a file over 64 KiB; neither issues `sendfile(2)`. `writeTo` copies in 64 KiB chunks (BODY-12) and
never closes the transport's sink (BODY-13), as `transferTo` into a channel over that sink did when its thread was
interrupted. OkHttp's `FileRequestBodyAdapter` is deleted (#391): it read the path on the default file system whatever
the path's own (#327) and buffered the whole slice before OkHttp sent a byte.
Left open, blocked on #474: deleting `BufferedSource.slice` (with IO-20…24 and IO-38) and `IoProvider.underlying` —
#474's 2026-12-14 maintainer comment keeps the I/O layer's shape open and lists #453 as affected work, and deleting part
of that surface would settle part of #474 as a side effect (`CLAUDE.md`, "A line you were forced onto…"); #421 waits
on the same decision. Not adopted: `BodyPublishers.ofFile` for whole-file bodies, which #453 offers to "consider" — an
optimisation with no measurement behind it here, beside the ranged path the transport keeps; recorded on #453.
*Test:* `FileRequestBodyTest`'s `toByteBuffer` cases go with the method; `apiCheck` after `apiDump`. *Slice:* S9.
*Evidence:* #453, #474.

**SD-107 — Small fixes on surviving code (#346, #347, #353, #420, #479, #476).** All in S9, once the old runtime is
gone:

- #346: `bufferErrorBody(response)` loses `maxBytes`, and `MAX_BUFFERED_ERROR_BODY_BYTES` becomes `private` (its other
  readers, `RetryRecovery` and `ThrowOnHttpErrorRecovery`, are deleted); the two `Response.deserialize` overloads share
  `private inline fun <T> Response.decodeAndClose(target: Any, decode: (InputStream) -> T): T`;
  `ResponseHandler.string()` becomes `ResponseHandler { r -> r.use { it.body?.string() ?: "" } }`. SD-28's `buffered`
  stays its own function.
- #476, at every site of the mechanism: `bufferErrorBody`, `ResponseHandler.empty()`'s discard loop,
  `HttpException.bodySnapshot()`, SD-28's `buffered` and `peek`, the SSE reader's chunk read (SD-83) and the read of
  SD-63's response observer, which takes over `LoggableResponseBody`'s fail-fast row (§10.1), treat a `0` read for a
  positive request as the IO-1 violation it is and throw an `IOException` naming it; `-1` ends a loop and a positive
  count advances it. The rule is decided once, in one internal read function every one of those sites calls, as
  `TeeSink.writeAll` (which calls it too) and the deleted `LoggableResponseBody` each check it by hand at `a204323`
  (`git grep -n 'violates the Source.read contract' a204323 -- 'sdk-core/src/main/**'`); the function lands in S4 with
  its first callers, `buffered` and `peek`, the observer calls it from S6 and the SSE reader from S8.
- #347: `Request.hashCode()` is `Objects.hash(method, url.toExternalForm(), headers, body)` and
  `ServerSentEvent.hashCode()` is `Objects.hash(id, event, data, comment, retry)`; both `HASH_MULTIPLIER` constants and
  `ServerSentEvent`'s emptied companion go.
- #353: `DigestChallengeHandler.evictOldestNonce` becomes `drainNoncesToCap`, looping `while (nonceCounters.size >
  MAX_TRACKED_NONCES) nonceCounters.remove(nonceCounters.keys.firstOrNull() ?: return)`, and its comment says the
  evicted nonce is arbitrary. The Digest code is at the head whatever #464 later decides, so this is not blocked.
- #420: item 1 is SD-84's; item 2 is moot (SD-61 deletes `BearerTokenProvider`); item 3 is moot when SD-60 deletes
  `AuthRequirement`, else `scheme = checkRequired("scheme", scheme)`; item 4: `Futures.failed` is
  `CompletableFuture<T>().apply { completeExceptionally(t) }`, and `Futures.delay` is deleted with its zero-delay
  branch, its only caller (`DefaultAsyncRetryStep`) being deleted and the engine's `delay` leaf scheduling directly
  (SD-25). CFG-18 and ASYNC-18, which ask for that delay future, are deleted with it, CALL-9 (waits suspend on the
  scheduler) named as their successor in the retired-requirements appendix.
- #479: the `// S-4:`, `// S-5:` and `// S-3:` markers in `BearerTokenTest.kt` and `DigestChallengeHandlerTest.kt` and
  the `T5`…`T7` section codes in `RequestDxTest.kt` are dropped, their explanations kept; ported tests carry none
  (§10.1).

*Test:* `ResponseExtensionsTest`, `ResponseHandlerTest`, `RequestTest`, `ServerSentEventTest`,
`DigestChallengeHandlerTest` and `FuturesTest` pass unchanged, bar `FuturesTest`'s four `delay` tests, dropped with
`delay` (their dispositions name SD-107), and its two `interruptibleFuture` tests, whose subject §7.1 deletes (their
successors are `SenderTest`'s default-`sendAsync` rows, §10.1); #476's `ZeroReadBodyLoopTest` holds the three loops
its first three tests reach, extended with `buffered` and `peek`, each ending within the module's failsafe. Its fourth
test is not carried over: it spins inside the Okio adapter's `peek` (`okio.RealBufferedSource.request`), which #476's
Out of scope leaves to the open #323. Probed at `a204323` (§B.19): all four tests time out after 2 s; with the three
loops throwing on a `0` read, the first three pass and the fourth still times out. #479's `git grep` prints only the
codes it lists as defined. *Evidence:* the issues; `git grep -l 'MAX_BUFFERED_ERROR_BODY_BYTES' --
'sdk-*/src/main/**'` → `ResponseExtensions.kt`, `RetryRecovery.kt`, `ThrowOnHttpErrorRecovery.kt` at `a204323`.

---

## 5. Target architecture after the pull request

### 5.1 Modules

`grep -oE '^include\("[^"]+"\)' settings.gradle.kts` at the head lists, in order:

| Module | Published | Target | Change |
|---|---|---|---|
| `sdk-core` | yes | 8 | runtime replaced (§6); internal tier, package moves and API shape (SD-98–SD-102, SD-106, SD-107) |
| `sdk-io-okio3` | yes | 8 | dump loses one bridge line (SD-74) |
| `sdk-async-coroutines`, `sdk-async-reactor`, `sdk-async-netty` | yes | 8 | rewritten over `Sender.sendAsync` (SD-80–SD-82) |
| `sdk-transport-okhttp` | yes | 8 | SPI v2, async path deleted, watchdog (SD-30), shared header and response helpers (SD-105) |
| `sdk-transport-jdkhttp` | yes | 11 | SPI v2, bridge takes `Call` (SD-32), body read timeout (SD-104), shared helpers (SD-105); tests also on a JDK 21 launcher (§10.3) |
| `sdk-serde-jackson` | yes | 8 | none (KDoc only; it reads none of the symbols SD-100 and SD-101 move or rename) |
| `sdk-plugin-testing` | **no** (SD-77) | 8 | new |
| `sdk-instrumentation-otel` | **no** (SD-102) | 8 | new |
| `sdk-benchmarks` | no | 8 bytecode, a JDK 21 launcher with escape analysis and string-concatenation optimisation off | new (SD-7, SD-8) |
| `sdk-shrink-test`, `sdk-example` | no | 11, 8 | migrated (SD-86, SD-87) |
| `sdk-async-virtualthreads` | — | — | **deleted** (SD-85) |

No module targets JDK 21 after the pull request; JDK 21 remains the CI daemon, a benchmark launcher and the
`testOnJdk21` launcher of `sdk-core`, `sdk-plugin-testing` (SD-78) and `sdk-transport-jdkhttp`.

### 5.2 Packages and types (`sdk-core`)

Public types are those of SD-10. Internal types, all in `org.dexpace.sdk.core.http.pipeline` unless named:

| Internal type | Role |
|---|---|
| `CallPlan` | Immutable compilation of a builder: per-position hook arrays and interceptors, stage descriptors, secret registry, trusted origins, merged defaults, fast-path flags, side-pipeline holder |
| `Engine` (`runCall`, `descend`, `proceedFrom`) | The one `suspend` implementation of a call; frames only for stages with work after their downstream (SD-24, §6.2.3) |
| `Suspensions` (`awaitStage`, `delay`) | The only two leaf suspension points (SD-25) |
| `SyncDriver`, `AsyncDriver`, `CallFuture` | Drivers (SD-26); `CallFuture` is the `CompletableFuture` subclass whose external completion aborts the call |
| `BlockingRegions` | The interrupt handshake over the `Call`'s region fields; its table (threads, lock, and the cancellation registrations of forks and bound calls) is created only on a cancel, a fork, a bound call or a second thread entering a region (SD-27, §6.2.3 rule 2); written once, and also the handshake of a `SdkTask`'s runner |
| `SdkTask` | The one future for SDK work handed to an executor, written once for `Sender`'s default `sendAsync` (SD-14), `call.fork` (SD-51) and the bearer fetch (SD-57): an external completion or abandonment before the task ends interrupts its runner under SD-27's handshake, a result that is `AutoCloseable` and arrives after the future was completed is closed, and a waiter that blocks or parks on a fork or a fetch not yet started claims it and runs it inline (SD-26) |
| `OrderResolver` | Kahn's algorithm with a smallest-key tie-break, written once: over (position, event) with the SD-38 key, and over `requires` for the `install()` order with the entry position as key (SD-35) |
| `SecretCheck`, `Origin` | SD-40, SD-41 |
| `SidePipeline` | SD-52 |
| `Slots`: `RedirectStage`, `RetryStage`, `AuthStage`, `LoggingStage` | Slot loops, configured only through `@JvmSynthetic internal` builder methods |
| `plugins.RetryAfter` | The one `Retry-After` parser (SD-55) |
| `plugins.ObservedResponseBody`, `plugins.TokenCache` (in `auth`) | SD-63, SD-57 |
| `http.sse.ServerSentEventParser` | Push parser (SD-83) |
| `instrumentation.MdcSnapshot`, `instrumentation.MdcPropagator` | SD-48, SD-49 |
| `internal.*` | The internal tier: public, `@InternalDexpaceApi`, outside every dump (SD-99) |
| `client.Call` internals | Mutable per-call state held in internal fields of the final `Call` (flags, deadline nanos, trust root, attempt, hop, region thread or table (each thread's nesting depth read only by that thread), suspended leaf, driver, the attempt's abort hooks), each changed by compare-and-set or by its one owning thread (SD-25 (6), SD-27); no helper object per call (§6.2.3) |

### 5.3 Shape of a call

```
send(request, options)
  │  merge options (SD-16); fast path 1 or 2? (SD-18) ─────────────────────────────► transport.execute
  ▼
CallStarted ─► [CALL: interceptors ─► onRequest hooks] ─► Redirect ─► Retry ─►
               [ATTEMPT: interceptors ─► onRequest hooks] ─► Auth ─► secret check ─► Logging ─► transport
CallFinished ◄─ [CALL: onResponse | onFailure hooks ◄─ interceptors unwind] ◄─ … ◄─ AttemptFinished ◄─┘
```

This is the approved design §5.1 with three reconciliations: the secret check handles untrusted origins only (§3 row 8);
Redirect builds each hop from its own downstream input (SD-42); positions and slots that are not configured are absent
from the plan, so they cost nothing (SD-24). The trusted set is fixed when the call starts (SD-40, SD-44, SD-45, SD-52).

---

## 6. Component designs

API blocks below list, in condensed form, declarations that were compiled with the Kotlin 2.4.0 compiler under the
build's flags and called from a Java 8 class (§B.1): bodies, default-method bodies and KDoc are elided, and one block
may span several packages. A shape not compiled says so. Supertypes, constructors and the visibility of each
constructor are part of the shape and are never elided. `SdkBuilder<T>` is `org.dexpace.sdk.core.Builder<T>` (in
`generics` at `a204323`, moved by SD-100) imported under that alias, as `RequestOptions.kt` does at `a204323`: every
builder implements it and every type with a
builder has a pre-filled `newBuilder()` (`CLAUDE.md` Conventions).

### 6.1 `Call`, `Chain`, `RequestOptions`, `AttributeKey`, `Sender`, `CapturedContext`

**Responsibility.** The caller-facing and plugin-facing per-call types.

```kotlin
package org.dexpace.sdk.core.client

public fun interface Sender {
    @Throws(IOException::class) public fun send(request: Request, options: RequestOptions): Response
    @Throws(IOException::class) public fun send(request: Request): Response
    public fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response>
    public fun sendAsync(request: Request, options: RequestOptions): CompletableFuture<Response>   // uses executor()
    public fun sendAsync(request: Request): CompletableFuture<Response>
    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>, options: RequestOptions, executor: Executor): CompletableFuture<T>
    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>, options: RequestOptions): CompletableFuture<T>
    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>): CompletableFuture<T>
    public fun executor(): Executor?                                                               // default null
    public companion object { @JvmStatic public fun of(transport: HttpTransport): Sender }            // the empty pipeline
}

public class Call internal constructor(/* … */) {
    public val id: Long
    public val options: RequestOptions
    public val attempt: Int
    public val hop: Int
    public val isCancelled: Boolean
    public val context: CapturedContext
    public val sideSender: Sender
    public fun remaining(): Duration?
    @Throws(IOException::class) public fun sleep(duration: Duration)
    @Throws(IOException::class) public fun <T> await(future: Future<T>): T
    @Throws(IOException::class) public fun awaitUntil(wait: TimedWait)
    public fun <T> fork(task: Callable<T>): CompletableFuture<T>
    @Throws(IOException::class) public fun send(request: Request): Response
    public fun isObserved(event: EventDefinition<*>): Boolean
    public fun <T : Any> emit(event: EventDefinition<T>, payload: T)
    public fun onAbort(hook: Runnable)
    public companion object { @JvmField public val NONE: Call }
}

public fun interface TimedWait { @Throws(InterruptedException::class) public fun tryWait(remaining: Duration): Boolean }

package org.dexpace.sdk.core.http.request

public class AttributeKey<T : Any> private constructor(public val name: String, public val type: Class<T>) {
    public companion object { @JvmStatic public fun <T : Any> of(name: String, type: Class<T>): AttributeKey<T> }
}

public class RequestOptions private constructor(/* … */) {
    public val timeout: Duration?
    public val attemptTimeout: Duration?
    public val maxRetries: Int?
    public val security: SecurityRequirement?
    public val operationName: String?
    public fun <T : Any> attribute(key: AttributeKey<T>): T?
    public fun newBuilder(): Builder
    public class Builder() : SdkBuilder<RequestOptions> {   // both public constructors kept from a204323
        public constructor(options: RequestOptions)
        // timeout, attemptTimeout, maxRetries, security, operationName, attribute(key, value); override fun build()
        public fun timeoutFrom(source: Configuration, key: String): Builder          // SD-98
        public fun attemptTimeoutFrom(source: Configuration, key: String): Builder   // SD-98
        public fun maxRetriesFrom(source: Configuration, key: String): Builder       // SD-98
    }
    public companion object { @JvmStatic public fun builder(): Builder; @JvmField public val EMPTY: RequestOptions }
}

package org.dexpace.sdk.core.http.pipeline

public class Chain internal constructor(/* … */) {
    public val call: Call
    @Throws(IOException::class) public fun proceed(request: Request): Response
    public fun <T : Any> with(key: AttributeKey<T>, value: T): Chain
    public fun <T : Any> attribute(key: AttributeKey<T>): T?
}

package org.dexpace.sdk.core.instrumentation

public fun interface ContextPropagator { public fun capture(): Restorer }
public fun interface Restorer { public fun restore(): ContextScope }
public fun interface ContextScope : AutoCloseable { override fun close() }   // close() throws no checked exception
public class CapturedContext internal constructor(/* … */) { public fun restore(): ContextScope }   // SD-47
```

**Internal structure.** `Call` holds its mutable state in internal fields (one object per call); `Chain` holds the call,
the stage index, the attribute scope and the owning thread. `Chain.with` returns a new `Chain` whose attribute scope is
visible to downstream interceptors and to the slots; hooks read `call.options` only.

**Behaviour.** CALL-1 (one `Call`, no thread-bound call state), CALL-2 (id), CALL-3 (`Call.NONE`, SD-19), CALL-4/5
(SD-21), CALL-17 (SD-20), PIPE-48 (merge, SD-16), PLUG-12 (`proceed` re-callable; re-runs that position's hooks),
PIPE-60 (`Chain` used after its call completed, or `proceed` from a thread other than the interceptor's →
`IllegalStateException`), HTTP-34/35 amended (fields, validation), SEAM-28 amended (`operationName`).

**Failure, cancellation, interrupt.** `Call` members that block are blocking regions (SD-27); after cancellation they
throw `InterruptedIOException`; `Call.NONE.send` throws `IllegalStateException`.

**Resolves.** #443, #444, #445 (with SD-21 and SD-55), #447, #467 (options and defaults); #27 in substance (closed
by a comment recording its declined parts, §1.3).

**Tests.** `CallTest` (each member on `NONE` and on a live call; deadline arithmetic with a fake clock at each bound:
`timeout` alone, `attemptTimeout` alone, each the smaller, 1 ns, `Duration.ofSeconds(Long.MAX_VALUE)`, and `remaining()`
read after the deadline; `id` distinct across 64 concurrent calls), `RequestOptionsTest` (validation of zero, negative
and maximal values; merge deciding input of SD-16; attribute identity, and a value of the wrong type stored through a
raw Java `AttributeKey` failing on read; `equals`/`hashCode`), `SenderTest` (each default method: `sendAsync(request)`
and `sendAsync(request, options)` use `executor()`; with no executor they throw `IllegalStateException` on the caller's
thread and nothing reaches the transport; the handler overloads apply the handler, close the response even when the
handler does not, close it when the handler throws, and complete with the unwrapped cause; cancelling a handler
overload's future aborts the call, and a response arriving after it is closed; over a decorating `Sender`, the default
`sendAsync`'s `cancel(false)`, `cancel(true)` and `complete(r)` each interrupt the thread blocked in `send` (CFG-20),
the pooled thread's next task sees no interrupt, a task still queued behind another on a one-thread pool when its
future is cancelled never runs and interrupts nothing, and on a direct executor an interrupted caller keeps its flag,
#259; a `Response` its task returns after the future was completed is closed exactly once, one returned before is
delivered unclosed (CFG-21; the successors of `interruptibleFuture`'s tests); an executor whose `execute` rejects the
task completes the future with the `RejectedExecutionException` and throws nothing, ASYNC-2), `ChainTest` (`proceed`
twice re-runs the position's hooks twice and closes the first response; misuse guards), a Java caller test compiling
every overload (`src/test/java`).

### 6.2 The engine and its drivers

**Responsibility.** Run every call, for every kind of caller, with one implementation (approved design §7.2).

**Internal structure.** SD-24 to SD-27. `HttpPipeline.send` → fast path, or `SyncDriver.run(call)`, which starts
`Call.runCall` with the `Call` as receiver (§6.2.3 rule 2); `sendAsync` → validate the executor (SD-14, SD-53), create
`Call` and `CallFuture`, capture context (SD-47), `executor.execute(callFuture)`, whose `run` starts `runCall` the same
way. `runCall` raises `CallStarted`, descends from stage 0, raises `CallFinished`, and on any exit closes the responses
the call still holds.

#### 6.2.1 Continuation discipline

SD-25. The two leaves and their invariants:

| Leaf | Fast return | Registration | Resumption | Cancel / deadline |
|---|---|---|---|---|
| `awaitStage(stage)` | stage already complete → its value | records itself in the call's leaf field, arms its timer, `whenComplete` on the stage, then re-reads the call's flags (set: tries the CAS and, winning, ends at once with the cancellation or deadline) | via the coroutine's driver, after winning the CAS | CAS-win → resume with `InterruptedIOException` / the passed deadline's exception (SD-21); a later `Response` is closed on arrival |
| `delay(d)` | `d ≤ 0` → return | async with a scheduler: records itself, `scheduler.schedule`, then re-reads the flags as above; otherwise (sync, or no scheduler) the pipeline clock's `sleep(d)` inside a blocking region, so a `FixedClock` makes every backoff instant and exact in tests | via the driver | scheduled: CAS-win → cancel the `ScheduledFuture` (#247) and resume with the cancellation; blocking: the cancel's interrupt ends the sleep (SD-27) |

#### 6.2.2 Dispatch rule and drivers

SD-26. PIPE-58: plugin code never runs on a transport's or the scheduler's threads, except as a direct executor the
caller chose runs it and in the unwind after the executor rejects a resumption (both SD-26). PIPE-59: an
interrupted sync caller aborts the call and gets `InterruptedIOException` with its flag restored, after the engine has
closed what it held; the interrupt is seen when the caller's thread next reaches code that reads it (its park, a wait,
the JDK transport's `get()`, OkHttp's connect and HTTP/2 stream wait), and inside a blocking call that ignores
interrupts (OkHttp's `execute()` over HTTP/1.1 once connected, SD-30) only when that call returns, where the engine
checks the flag for every transport (SD-33), or a bound ends it, the call deadline then failing the call with
`DeadlineExceededException` instead (SD-29's order); so does a call its deadline aborted before the driver saw the
interrupt (SD-26, CALL-6), the flag kept either way, which PIPE-59's text states.

#### 6.2.3 Fast paths and allocation budget

SD-18 gives the fast paths. Every other call spends the 160 B margin (SD-6) by these rules, fixed here so the build
does not discover them through SD-9; a call suspended on a stage, through an interceptor or through a nested pipeline
spends more, as SD-6 states. A frame of the engine and
the per-call objects cost the same order of bytes; built as §6.2 first described it (a frame per stage, a per-call
lock and region list, origin strings per check), a call with one hook allocated 896 B against today's 48 B, 480 B of
it in per-call objects; built by these rules, with every `Call` field §5.2 names, the transport's one `onAbort` hook
and a sync driver able to park, 184 B (M14, M22, M23).

1. **Frames.** A stage takes a `suspend` frame only when it has work after its downstream returns: a slot that is
   active for the call (SD-62), or a position with `onResponse` or `onFailure` hooks. Request-only work (a position
   whose handlers are all `onRequest` hooks, the secret check), a position's interceptors, whose downstream runs inside
   `proceed` (SD-24), and a blocking transport run inline in a
   descent function whose only `suspend` calls are tail calls (the next frame stage, or `awaitStage` for a non-blocking
   transport), so the compiler gives it no state machine and it allocates nothing. The call shell (`runCall`) is one
   frame.
2. **Per-call objects.** A sync call allocates its `Call` and the sync driver; an async call its `Call`, the
   `CallFuture` (which is also the coroutine's completion, its driver and the first executor task) and the captured
   context. Beyond rule 1's frames and the one continuation Kotlin wraps the coroutine's start in (16 B, 24 B when the
   async driver is in its context, M22), nothing else is allocated per call. The `Call` keeps its flags in a
   `volatile int` updated through an `AtomicIntegerFieldUpdater`, its deadlines as `long` nanoseconds, the trust root's
   `URL`, the thread in its blocking region in one field, its suspended leaf in another, and the current attempt's
   `onAbort` hooks in a third, which holds a first hook itself (SD-25 (6), SD-27), and changes each of these fields it
   compares and sets through a static `AtomicReferenceFieldUpdater` (an `AtomicReference` per field would add a 16 B
   object per call for each); it allocates a region table, with its lock, only on a cancel, a fork, a bound call
   (`call.send`, a nested pipeline, an inline fetch) or a second thread entering a region, and an array only for an
   attempt's second hook. No other per-call lock, registry, origin string or set exists (SD-27, SD-40).
   The coroutine starts from a static function reference with the `Call` as its receiver, never from a capturing
   lambda.
3. **Context and time.** A propagator whose capture finds nothing to carry returns a shared `Restorer` that installs
   that nothing: the MDC propagator's, restoring on a thread whose MDC is empty too, returns a shared no-op scope, and
   on a thread holding a map (one an earlier task left on a pooled thread) clears it for the segment and puts it back
   after, as `MdcSnapshot` does with a `null` snapshot at `a204323` (OBS-24, ASYNC-9: the caller's empty context is
   installed, the pooled thread's is not kept; a no-op restorer would show the earlier task's `trace.id` to this
   call's hooks and log lines). A call whose restorers are all such shared ones shares one empty `CapturedContext`.
   The engine reads deadlines as `long` nanoseconds; only the public `remaining()` allocates a `Duration`.

| Configuration | Objects allocated beyond the transport's own |
|---|---|
| Empty pipeline, no timeout (fast path 1) | none |
| No handlers or slots, timeout or sink (fast path 2) | `Call`; a `Duration` per `remaining()` read |
| `onRequest` hooks only | `Call`, sync driver, the shell's frame |
| Default pipeline (Redirect, Retry), no redirect, no retry | `Call`, sync driver, frames for the shell, Redirect and Retry |
| A transport registering one `onAbort` hook per attempt (both reference transports, SD-30, SD-32; the gate's fake, SD-5) | nothing more: the hook sits in the `Call`'s hook field, and the delivered `Response` refers to its `Call` through one field (SD-27); a second hook per attempt adds rule 2's array, 24 B (M22) |
| `Logging` installed, effective level NONE, no tracer | nothing more (its stage is skipped without a frame, SD-62) |
| A position with `onResponse` or `onFailure` hooks | one frame for that position |
| An interceptor | a `Chain` per invocation (and per `Chain.with`); per `proceed`, a nested driver, the nested coroutine's start and the downstream's frames (72 B with none, M24) |
| Call options and pipeline defaults both non-empty | one merged `RequestOptions`, and one attribute map when both carry attributes (SD-16) |
| A redirect happens | the visited set and URL strings, then the hop's request |
| A retry happens | its `RetryContext`, the backoff computation's `Duration`, the suppressed-trail list on failures |
| `Retry` with a user `retryIf` or `delay` | one `RetryContext` per attempt (with the defaults, a final response or failure is judged from the call's flags, the status and the exception, building none: approved design §10.2 rule 5) |
| Async call | `CallFuture`, the captured context unless every propagator captured nothing |
| An async call whose non-blocking transport's stage is not yet complete | one leaf object, which is the `whenComplete` callback, the state of SD-25 (3)'s compare-and-set and the task the driver hands its resumption to (a task of its own per resumption would add 24 B), and what `whenComplete` allocates on a `CompletableFuture` stage, a completion node and the stage it returns: 96 B in all (M23); with a deadline and a scheduler, a timer task holding the leaf in the field SD-25 (7) clears, and the scheduler's `ScheduledFuture` (an already-complete stage returns at once: gate `transportDone`) |
| Event observed | its payload |

What holds this table: the gate holds a row exactly only where a same-run comparison isolates it (SD-6: fast path 1,
Logging at NONE, an already-complete stage, an idle `Monitor`). Elsewhere it holds the sum against the baseline plus
the margin, so one extra small object per call passes a scenario with room left (the budget's prototype leaves `oneHook`
24 B, `async` 72 B and `redirectRetry` 544 B under their limits, M22, M23). So the slice that ports a scenario (S4, S6)
also counts its allocation by class once, by SD-9's count, for `oneHook`, `redirectRetry` and `async`, and names in the
slice's review any class this table does not list; that count, not the gate, is what holds REDIR-29 and RETRY-50. No
scenario's stage suspends and none has an interceptor or a nested pipeline, so neither holds those rows: M23's and
M24's prototypes alone measured them.

#### 6.2.4 Cancellation

SD-27; CALL-6, CALL-7; PIPE-57; ASYNC-3 amended ("every completion of the returned future aborts the call, including
interrupting blocking code"); ASYNC-4 amended (the handshake, clearing only an interrupt this call delivered);
ASYNC-5 kept (the engine closes a response its `complete` could not deliver); ASYNC-20 kept; ASYNC-2 amended (SD-14's
two synchronous throws; executor rejection still through the future); ASYNC-14 deleted (no blocking bridge, PIPE-59).

#### 6.2.5 Fallback

SD-9: trigger and shape.

#### 6.2.6 Threads held by an async call (corrects approved design §7.2's table)

| Configuration | Threads held while waiting for headers or backing off |
|---|---|
| JDK transport, hooks only, scheduler set | none |
| JDK transport, no scheduler | none while waiting for headers; one engine-executor thread during a backoff wait |
| Any interceptor on the path | one engine-executor thread for the downstream duration |
| OkHttp transport | one engine-executor thread blocked in `execute()` until headers (OkHttp's dispatcher threads are unused) |
| Cold token fetch, built-in bearer, executor and scheduler set | none |
| Cold token fetch, a blocking-only `Authenticator` | one engine thread for the fetch |
| Virtual-thread executor | carriers are released while virtual threads block (JDK 21+; the code holds no monitor) |
| Cancellation on JDK 11–15 | the call ends at once; the JDK keeps the exchange until its response arrives, which is then closed |

**Resolves.** #471; meets #218 (every caller follows redirects); makes moot #220, #222, #223, #235, #247, #285 (with
the SD-23 rule).

**Tests.** Table-driven `EngineTest` over {sync, async on a direct executor, async on a pool, async on a virtual thread}
× {blocking transport, async transport completing inline, async transport completing on its own thread} × {no slot, each
slot}. The virtual-thread rows run only in `sdk-core`'s `testOnJdk21` task (filtered to the engine tests, §6.7's
classes and §10.5's `UrlCorpusTest`; the rest of the suite on JDK 21 stays #523's) and are skipped on the JDK 8
`test` task. Time comes from a `FixedClock` coupled to the `ManualScheduler` (§10.1), so backoff and deadline rows wait
for nothing real; the sync driver's timed park while awaiting a stage is real time, so the sync × async-transport
deadline rows use the system clock with a 200 ms timeout and assert the outcome and a lower bound only. On that grid,
by input class:

- **normal:** each slot's ordinary path; SD-20's `attempt`/`hop` deciding input (503 → retry → 302 → 200 seen as
  (0, 1), (0, 2), (1, 1));
- **boundary:** `maxRetries(10_000)` with zero delay and an inline-completing stage (no `StackOverflowError`); a
  `timeout` of 1 ns; fast path 2 with the deadline already passed (`DeadlineExceededException`, transport never called);
- **hostile (each callee's exception):** an `IOException`, a `RuntimeException` and an `Error` from each user-code site
  (hook, interceptor, authenticator, predicate, `RetryDelay`, transport), asserting SD-23 (no `onFailure` call for the
  unchecked ones, one attempt, every response closed, a `VirtualMachineError` also rethrown on the executor thread);
- **cancelled:** every phase (queued, in a hook, in a blocking interceptor, awaiting headers, awaiting an
  authenticator's stage, which async mode without a scheduler awaits blocking (SD-21), in backoff, reading the body
  after delivery) × `cancel(true)`, `cancel(false)`, `complete`, `completeExceptionally`, `obtrudeValue`,
  `orTimeout` and a sync interrupt, each asserting the transport's abort, the close counts and the flag; a phase is held
  open by a latch, never reached by sleeping; with a CALL `FailureHook` that maps every `IOException` to another type,
  the sync interrupt in each phase still ends in `InterruptedIOException` with the flag restored (SD-22; SD-33's
  check at the end of each blocking region, a blocking interceptor's and a sync backoff's included); the sync
  interrupt while awaiting headers also over a blocking transport that ignores interrupts and returns its response once
  released, on the empty pipeline (fast path 1) and with a slot and that `FailureHook` → `InterruptedIOException`, the
  flag set, the response closed (SD-33), and, with a slot and a `timeout`, failing once released as its bound does
  after the call deadline passed (`TransportFailures.classify` of a `SocketTimeoutException`, the `FixedClock` past the
  deadline) → `DeadlineExceededException`, the flag set (PIPE-59; SD-33's check takes only a response or an
  `InterruptedIOException`); an executor that rejects the first task → the returned future fails with the
  `RejectedExecutionException`, nothing thrown (ASYNC-2, SD-14);
- **deadline-expired:** the same phases with the call deadline passing in each (advance the `FixedClock`, run the
  `ManualScheduler`'s due task) → `DeadlineExceededException`, the abort and the closes; the attempt deadline passing
  with call time left → a retry;
- **concurrent:** the completion/cancel race (1,000 barrier-aligned races per run, every `Response` closed exactly once
  or delivered unclosed, run 10 times); `call.id` distinct across 64 concurrent calls.

Beside the grid: a dispatch test recording the thread of every hook, interceptor, authenticator and event, which on the
pool and virtual-thread rows asserts none is a transport's or the scheduler's thread, and on the direct-executor row
asserts each resumption ran inside the executor's `execute` (SD-26); the interrupt-poisoning test in two forms, a
deterministic one (a blocking interceptor that swallows the interrupt and returns; the single pooled thread's next task
must see no interrupt), run 10 times, and a race one (the cancel timed to the region's exit by a barrier, 100,000
races, the count §B.12 (A) ran), run once per test task as the other 100,000-race rows below are, plus its
converse (an executor's `shutdownNow` interrupt the call did not deliver is still set after the region);
`sendAsync`'s executor-rejection and scheduler-rejection rows (SD-26; the scheduler rejecting a backoff task, and,
shut down, rejecting the deadline timer of an awaited stage that completes afterwards with a `Response`, which is
closed), the resumption row asserting that the rejected resumption's `Response` and every held response are closed
and the `FailureHook`s and `CallFinished` ran once, each seeing the caller's MDC value on the rejecting thread (SD-26's
restored context), and, with Retry installed and the rejected resumption carrying a 503, that no second attempt and
no backoff task follow (SD-26: the call is cancelled before it unwinds); NFR-19's
no-thread-held test (§10.4). Interleavings each SD-25–SD-27 invariant is held by, each run 10 times: an `onAbort` hook
registered after its attempt was aborted runs at once; a cancel racing a leaf's entry (1,000 barrier-aligned races per
run, for `awaitStage` on a stage that never completes and for a scheduled `delay` of 1 h): every call ends with the
cancellation within the failsafe and the `ManualScheduler` holds no task (SD-25 (6)); a cancel racing an `onAbort`
registration (100,000 races per run): each hook runs exactly once (SD-27's hook field); a cancel racing the engine's
delivery (100,000 races per run over a fake transport whose stage the racing thread completes, and 1,000 per run on
OkHttp through `HttpTransportContract` for the wire): each call either delivers a response whose body reads fully and
no `onAbort` ran, or ends cancelled with the response closed (SD-27's flags word). The two counts follow from the
probe's rates (§B.12): the plants of §10.6 for these two rows went wrong in 30 to 42 and in 9 to 27 of 100,000 races,
so 1,000 races per run would catch them in only 26 % to 34 % and 9 % to 24 % of runs (1 − e^(−n·p)), where 100,000 miss
them in a run with odds below e^-30 and e^-9 (1 in 8,000). So each 100,000-race row runs once per test task, not 10
times: the delivery row's shape over the engine prototype took 1.8–5.1 s per 100,000 races aligned by a
`CyclicBarrier`, Kover's agent attached or not (§B.18), so ten runs of three such rows in `sdk-core`'s `test` and
`testOnJdk21`, which run one after the other, would take some 2 to 5 minutes of the CI step's 10; a
worker of a test executor that never clears interrupts, its flag set before the task, running a blocking interceptor
that waits on a volatile field rather than an interruptible call, while another thread cancels the future: the worker's
flag is still set after the task (SD-27's "delivered"); `complete`, `obtrudeException` and a late deadline timer on a
delivered future fire no `onAbort` and leave the body readable (OkHttp, through `HttpTransportContract`); a nested
call's sync park cancelled through its parent leaves the parking thread's flag clear; a sync caller interrupted while
parked inside a CALL interceptor's `proceed` ends with `InterruptedIOException` and its flag still set (SD-27); a sync
call whose CALL interceptor's `proceed` parks on a transport stage that never completes, under a 200 ms `timeout` (the
system clock, as in the deadline rows above): the interceptor sees `DeadlineExceededException` from `proceed` with its
thread's flag clear, and so does the caller (SD-27: a cancel never interrupts the thread running it); on one carrier
(`testOnJdk21` runs with `jdk.virtualThreadScheduler.parallelism` and `maxPoolSize` set to 1, so every virtual-thread
row does), a `sendAsync` on a virtual-thread executor whose CALL interceptor's `proceed` parks on a stage that never
completes, its future cancelled from another virtual thread while the transport's `onAbort` hook waits on a lock the
test holds until that thread queues on it: `proceed` throws and `cancel` returns within the failsafe (SD-26's yielding
wait; a loop that did not yield held the carrier from the cancel, §B.20); a sync
`send` on the only thread of the pipeline's own one-thread executor, behind a CALL interceptor, completes with a cold
bearer cache and with an awaited fork (claim, SD-26; the module's failsafe fails the deadlock, never a tighter guard,
`.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#bounded-test-waits`); a
`CancellationException` thrown by a hook fails the future with an `IOException` and `isCancelled()` false (SD-23);
10,000 calls resolving before their
deadline on a `ScheduledThreadPoolExecutor` at its default policy, wrapped to record every task the engine schedules,
leave each recorded timer cancelled (`ScheduledFuture.isCancelled()`) and holding no leaf (its internal leaf field,
which `sdk-core`'s tests can read, cleared), so the queue the policy keeps reaches no `Call` (SD-25 (7)). Reachability
is not asserted through a `WeakReference` and `System.gc()`: a collection is a request the JVM may ignore (on JDK
21.0.13, a weakly held object was cleared after `System.gc()`, and was not with `-XX:+DisableExplicitGC`), so such a row
could fail on a correct engine.

### 6.3 Transport SPI v2 and both transports

```kotlin
package org.dexpace.sdk.core.client

public fun interface HttpTransport : AutoCloseable {
    @Throws(IOException::class) public fun execute(request: Request, call: Call): Response
    @Throws(IOException::class) public fun execute(request: Request): Response                       // = execute(request, Call.NONE)
    public fun executeAsync(request: Request, call: Call): CompletionStage<Response>?                 // default null
    public fun canSend(url: URL): Boolean                                                            // default true
    override fun close()                                                                             // default no-op
}

public object TransportFailures {
    @JvmStatic @Throws(IOException::class) public fun checkBeforeSend(call: Call)
    @JvmStatic public fun classify(error: IOException, call: Call): IOException
    @JvmStatic public fun interrupted(error: InterruptedException, call: Call): InterruptedIOException
}
```

**Behaviour.** SD-29–SD-33. SEAM-11/12/13/14/16/17 amended (SEAM-11: a delegating transport passes `call` unchanged,
SD-45); TRANSPORT-1/3/4/5/7/9/12/17/20/21/23 amended (TRANSPORT-1: no follow-redirects option); TRANSPORT-8 deleted
(its only implementer, OkHttp's async path, goes; TRANSPORT-32 classifies what it covered); TRANSPORT-30 amended
(proxy credentials answer only the proxy's 407, never an origin's from inside a tunnel; a caller's proxy authenticator
and `Proxy-Authorization` header reach the native client unaltered, SD-31); new TRANSPORT-31
(time to headers), TRANSPORT-32 (classification by flags), TRANSPORT-33 (`onAbort`, SHOULD), TRANSPORT-34
(`executeAsync` only when non-blocking), TRANSPORT-35 (native redirects and retries off, and OkHttp's origin
`authenticator`, BYO included; a JDK client's `authenticator()` stated, SD-31), TRANSPORT-36 (JDK 11–15: no native
cancel; late response closed), TRANSPORT-38 (`canSend` answers what `execute` would refuse); a transport's failure
quotes no request URL but through `UrlRedactor` (XCUT-19 amended, SD-29).

| Concern | OkHttp | JDK |
|---|---|---|
| Members | `execute` | `execute`, `executeAsync`, both over `sendAsync` |
| Time to headers | `okio.AsyncTimeout` per attempt, exited at headers | min(remaining, responseTimeout), ≥ 1 ms: the transport's own wait from JDK 16, `responseTimeout` counted from the last read of a streamed request body, `HttpRequest.timeout` on JDK 11–15 |
| Abort | `call.onAbort { okCall.cancel() }` | one hook per attempt over `inFlight`: cancels it while incomplete (JDK ≥ 16 only), and once it holds a response closes that response's body stream (the delivered response's abort handle, SD-32); `execute`'s wait ends on the engine's interrupt; on every JDK an abandoned stage closes a late response on arrival |
| Classification | `TransportFailures.classify`, watchdog fire on an un-expired call → retryable `NetworkException` | same; bridge takes `call` |
| BYO client | derived with redirects, connection retries and the origin `authenticator` off; its `proxyAuthenticator` and a caller-set `Proxy-Authorization` left as the caller's, the KDoc showing the check that answers only the proxy's 407 (SD-31) | rejected when it follows redirects; its `authenticator()` kept and documented (answer only `PROXY`; M18's behaviours) |
| URL failures | OkHttp's own (they quote a host or a port at most) | `IllegalArgumentException` with the reason, index and redacted URL, no native cause (SD-29) |
| `canSend` | `toHttpUrlOrNull()` of `toExternalForm()` non-null | `http` or `https` scheme (ASCII case-insensitive), the URL adaptation succeeds and the port is at most 65535 (SD-29) |
| Deleted | `AsyncHttpClient` supertype, `executeAsync` ×2, `Callback`, `failedFuture`, `closeQuietly`, `asNetworkException`, 8 async tests | `AsyncHttpClient` supertype, the options overloads, `internal/TransportFailures.kt` (moved to core) |

**Failure, cancellation, interrupt.** A cancelled call never surfaces as `NetworkException` (M4); a deadline-aborted
attempt is `DeadlineExceededException` when the call deadline passed, else a retryable `NetworkException`.

**Resolves.** #529; #394, #401, #243, #397, #248, #276, #297; #455 and #458 in part.

**Tests.** Each transport's suite extends `HttpTransportContract` (§10.3), running every row through each member the
transport implements, and keeps its native-specific tests (proxy, restricted headers, body publishers, close
ownership); the 19 async-path tests get the dispositions of §10.1 (replaced by contract rows, or by `EngineTest` where
the behaviour moved into the engine). `sdk-transport-jdkhttp`'s `testOnJdk21` task runs its contract subclass on JDK 21,
the only place the `≥ 16` native-cancel branch runs (§10.3). SD-30's branch for a watchdog that fired after `execute()`
returned is held by a direct call, since no wire input reaches it except by a race: OkHttp 5.0.0 itself closes the
response and throws `IOException: Canceled` when the call was cancelled before its interceptor chain returned (probed at
`a204323`, §B.19: an application interceptor holding the response until `call.isCanceled()` made `execute()` throw), so
the branch opens only between that check and `exit()`. OkHttp's suite calls the internal step that follows `exit()` with
a response and a fired timeout: the response is closed once (close-counting body) and the attempt fails as SD-29
classifies an attempt deadline. Beside the contract, `sdk-core`'s `HttpTransportSpiTest` holds the SPI's defaults over a
lambda transport that overrides nothing: `execute(request)` hands it `Call.NONE`, `executeAsync` returns `null`,
`canSend` returns `true`, `close()` returns and returns again (SEAM-11, SEAM-16, ASYNC-17), and a delegating transport
hands its delegate the call object it received (SEAM-11); `asTransport()` answers `canSend` as its pipeline's transport
does, `true` and `false` in turn (TRANSPORT-38).

### 6.4 Plugin model, ordering, `build()` validation, `describe()`

```kotlin
package org.dexpace.sdk.core.http.pipeline

public interface HttpPlugin {
    public val id: String
    public val version: String?          // default null
    public val requires: Set<String>     // default empty
    public val requiresSdk: String?      // default null
    public fun install(builder: HttpPipeline.Builder)
}
public enum class Position { CALL, ATTEMPT }
public class Order private constructor(/* … */) {
    public fun andBefore(vararg pluginIds: String): Order
    public fun andAfter(vararg pluginIds: String): Order
    public companion object {
        @JvmField public val NONE: Order
        @JvmStatic public fun before(vararg pluginIds: String): Order
        @JvmStatic public fun after(vararg pluginIds: String): Order
    }
}
public fun interface RequestHook  { @Throws(IOException::class) public fun onRequest(request: Request, call: Call): Request }
public fun interface ResponseHook { @Throws(IOException::class) public fun onResponse(response: Response, call: Call): Response }
public fun interface FailureHook  { @Throws(IOException::class) public fun onFailure(error: IOException, call: Call): IOException }
public fun interface Interceptor  { @Throws(IOException::class) public fun intercept(request: Request, chain: Chain): Response }

public class HttpPipeline private constructor(/* … */) : Sender {
    @Throws(IOException::class) override fun send(request: Request, options: RequestOptions): Response
    override fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response>
    override fun executor(): Executor?
    public fun newBuilder(): Builder
    public fun asTransport(): HttpTransport
    public fun describe(): String
    public class Builder internal constructor(/* … */) : SdkBuilder<HttpPipeline> {   // compiled nested in §B.1's last run
        public fun install(plugin: HttpPlugin): Builder
        public fun remove(pluginId: String): Builder
        @JvmOverloads public fun onRequest(position: Position, order: Order = Order.NONE, hook: RequestHook): Builder
        @JvmOverloads public fun onResponse(position: Position, order: Order = Order.NONE, hook: ResponseHook): Builder
        @JvmOverloads public fun onFailure(position: Position, order: Order = Order.NONE, hook: FailureHook): Builder
        @JvmOverloads public fun intercept(position: Position, order: Order = Order.NONE, interceptor: Interceptor): Builder
        public fun defaults(options: RequestOptions): Builder
        public fun executor(executor: Executor): Builder
        public fun scheduler(scheduler: ScheduledExecutorService): Builder
        public fun clock(clock: Clock): Builder
        public fun propagate(propagator: ContextPropagator): Builder
        public fun trustOrigin(origin: String): Builder
        public fun secretHeader(name: HttpHeaderName): Builder
        public fun secretQueryParameter(name: String): Builder
        public fun eventSink(sink: EventSink): Builder
        override fun build(): HttpPipeline
    }
    public companion object { @JvmStatic public fun builder(transport: HttpTransport): Builder }
}
```

**Behaviour.** SD-35–SD-39. PLUG-1 (id, replace in place, remove), PLUG-2 (positions), PLUG-3 (hooks run inline and must
not block; interceptors may block and hold their thread), PLUG-4 (interceptors wrap the position's hooks; a second
`proceed` re-runs them), PLUG-5 (SD-38's algorithm and key), PLUG-6 (unmatched constraints), PLUG-7 (`requires`), PLUG-8
(`requiresSdk`), PLUG-9 (all problems at once), PLUG-10 (all composition in `build()`), PLUG-11 (plugin state in the
instance, shared by calls and derived pipelines; `java.util.concurrent`, never `synchronized`), PLUG-15 (slot
configuration unreachable; reserved ids), PLUG-16 (`onFailure` scope, below), PLUG-17 (`install()` timing and the
application-only methods), PIPE-49 (`newBuilder()`), PIPE-50 (`describe()`).

PLUG-16, `onFailure` scope: a position's `FailureHook`s receive every `IOException` raised after the position was
entered — by its own `onRequest` hooks, by anything downstream, and by its own `onResponse` hooks — and fold over it:
`e₁ = h₁.onFailure(e₀)`, `e₂ = h₂.onFailure(e₁)`, …; a hook that throws an `IOException` replaces the error (the
previous one attached as suppressed) and the fold continues; a non-`IOException` from a hook propagates at once (SD-23);
on a cancelled call the fold's result is discarded and the call ends cancelled (SD-22).
Deciding input: a CALL `onRequest` hook throws `IOException` and a CALL `FailureHook` is registered → the hook runs (the
reading "only downstream failures" would skip it). This keeps the recovery layer's invariant that a pre-transport
failure never bypasses failure handling (`docs/pipelines.md`, RecoveryChain "Key correctness invariant").

**Resolves.** #446 (positions and slots instead of stages), #443 (re-callable `proceed`), #281 (moot).

**Tests.** Table-driven `OrderResolverTest` (SD-38's two deciding inputs; ties; cycles; unmatched; interceptors vs
hooks; replacement in place keeps position), `BuildValidationTest` (every problem kind, reported together and sorted;
`requiresSdk` against `unknown`: one WARN line, no failure; a malformed `requiresSdk`; SemVer precedence on the internal
comparator, `0.0.1-alpha.1` < `0.0.1` < `0.0.2` and equal versions), and, in the kit's self-tests, a plugin requiring
a version above the running one failing `build()`, the version derived from `SdkInfo.sdkVersion` so that a version bump
cannot turn the row: the release a running pre-release precedes (`0.0.1` for `0.0.1-alpha.1`), else the next patch
(an SDK-too-old row needs a known version: `sdk-core`'s own test task loads its classes from
disk, so `SdkInfo.sdkVersion` reads `unknown` there and the check is skipped, while a module consuming `sdk-core`'s jar
reads `0.0.1-alpha.1`, both probed at `a204323`, §B.19), `InstallScopeTest` (`install()` order
for SD-35's deciding input, P3, P2, P1; each application-only method throws inside `install()`; every method of a kept
scope throws after `install()` returns, called from the plugin's own thread; reserved id; `remove`
of an absent id; the same instance installed twice), `FailureHookTest` (PLUG-16: the deciding input; one row per
raiser, the position's own `onRequest`, downstream and its own `onResponse`; the fold over two hooks; a hook throwing an
`IOException` replaces the error with the previous one suppressed; a non-`IOException` from a hook propagates at once;
close counts on each row), `DescribeTest` (golden text for three pipelines, plus a transport overriding `executeAsync`
reported non-blocking), a Java plugin test in `src/test/java`.

### 6.5 Slots and response ownership

**Responsibility.** The four runtime-owned loops and the rules for who closes which response (approved design §5.1,
§7.3).

**Behaviour.** PIPE-46 (order), PIPE-51 (a second `proceed` closes the response the first returned), PIPE-52 (an
exception or cancellation escaping the call closes every response the call holds; exceptions never carry live bodies),
PIPE-53 (normal return: the caller owns the result; an interceptor that discards a response it received closes it),
PIPE-54 (the runtime never wraps request bodies; Redirect, Retry and the Auth replay check `isReplayable()` before any
re-send: Retry and the Auth replay decline and return the response (RETRY-7, AUTH-31), Redirect closes the 3xx and
throws `IllegalStateException` (REDIR-6, SD-59); an interceptor's second `proceed` with a consumed one-shot body reaches
the body's guard, whose `IllegalStateException` propagates unchanged), REDIR-22 amended (a throwing predicate also
closes the 3xx, #282), RETRY-35 kept in substance (Retry closes a retryable response before its wait; only its index
row's wording changes). #338's PIPE-40/REDIR-6/22 row is decided by PIPE-52.

**Resolves.** #282 (a throwing redirect predicate leaks the 3xx); advances #453 (the file fast path under logging, with
SD-63; #453 stays open, §1.2).

**Tests.** Every exit of every slot and of `Chain.proceed` asserts each `Response` closed exactly once through a
close-counting body
(`.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#failure-path-tests-count-closes`); the exits
are listed in the test's header from each slot's `return` and `throw` statements (normal return, superseded
by a retry or a redirect, give-up, predicate or `RetryDelay` throwing (#282), an `Error`, cancellation and deadline in
each phase, a second `proceed`). `LeakDetector` is no assertion here: it reports only after a garbage collection
finds the response, "which can be late or never" (its KDoc).

### 6.6 Trusted origins and the secret check

**Behaviour.** SD-40–SD-46, SD-52. TRUST-1 (trusted set; the origin comparison: ASCII-only case folding, no IDNA, no
trailing-dot removal, no origin for an authority outside RFC 3986's characters), TRUST-2 (registry: headers, query
parameters and their matching rules, userinfo up to the authority's last `@`), TRUST-3 (the
check: placement, the origin it judges, action, `SecretStripped`), TRUST-4 (trusted requests unaltered, any scheme),
TRUST-5 (logs and events redact; event headers default-deny), TRUST-6 (scope: body-borne secrets excluded), TRUST-7
(Redirect builds hops from its own input), TRUST-8 (nested pipelines and side calls inherit; a delegating transport
passes `call`; a side request carrying a secret to an untrusted origin throws), TRUST-9 (paginator anchor, and the
paginator's own drop of the built-in secret headers), TRUST-10 (plugins cannot widen the trusted set: the install
scope). REDIR-8/9, AUTH-29, XCUT-16/17 amended; REDIR-11 deleted (marker gone).

**Failure behaviour.** In the main pipeline the check never throws; a malformed URL is treated as untrusted (strip
everything). On a side call's first hop it throws as SD-52 (1) says.

**Resolves.** #228 (critical), #219 (moot), #244, #268.

**Tests.** §10.5's security suite and its URL corpus (`UrlCorpusTest`, which holds the hostile spellings, M13's
lookalikes and M15's among them, against OkHttp's and `java.net.URI`'s readings); `OriginTest` (SD-40's own inputs:
case of scheme and host and an explicit default port, trusted (`IBM.EXAMPLE`, `:443`); another port; a `[::1]`
literal; userinfo; `ıbm` against `ibm`, untrusted; a malformed URL and `https:evil.example/p` (no authority, also as a
trust root), untrusted; `https://a@b@evil.example/` against the trust root `https://a@b@ibm.example/` (empty hosts,
which OkHttp reads as `evil.example` and `ibm.example`), untrusted; `https://bücher.example/` and
`https://a@b@ibm.example/` each against itself as trust root, trusted, and `https://bücher.example:443/` and
`http://bücher.example/` against `https://bücher.example/`, untrusted; `trustOrigin` with a path, a query, a
non-`http(s)` scheme, a relative URL, a `*` host and a `\` authority, each rejected or reduced as SD-40 says);
`SecretCheckTest` (SD-41's deciding input; every value of a repeated secret header; a header name in another case;
userinfo, with one `@` and with two, removed whole; an authenticator re-aiming the URL is judged at its output's
origin; `SecretStripped` raised only when something was removed).

### 6.7 Context propagation, waits, fork, side requests

**Behaviour.** SD-47–SD-53. CALL-8 (waits), CALL-9 (with a scheduler waits suspend, otherwise they block interruptibly;
RETRY-26 amended: blocking waits use `LockSupport`/`Clock.sleep`, never a monitor), CALL-10/11 (context), CALL-12
(fork), CALL-13/14 (side requests; the side pipeline runs the secret check over the parent's trusted set, SD-52),
CALL-15 (shared token fetches), CALL-16
(event-loop rejection), CALL-18 (deadline enforcement at suspended points). OBS-24, ASYNC-8/9/10, SEAM-24 amended;
ASYNC-12 deleted.

**Resolves.** #374; #473's run-time hazard avoided (MDC propagator only when SLF4J loads).

**Tests.** Each class below calls through `send` (the blocking path), through `sendAsync` on a pool and
on a direct executor, and, in `sdk-core`'s `testOnJdk21` (§6.2.6), through `sendAsync` on a virtual thread (#533's
Done-when).
`PropagationTest` (MDC visible in every hook on an executor thread, previous MDC restored after each segment,
a call from a thread with an empty MDC run on an executor thread an earlier task left holding `{stale=1}` → the hooks
see an empty MDC and the thread holds `{stale=1}` again afterwards (§6.2.3 rule 3), SD-47's restore-order deciding
input with a recording tracer and a test propagator, nothing captured on the sync path, a caller MDC key outside
OBS-10's allow-list (`session=planted`) visible to a hook on the executor thread and in no SDK log event of the call
(captured), no SLF4J on the classpath:
`sdk-core`'s test runtime carries `slf4j-nop` and,
through it, `slf4j-api` (`sdk-core/build.gradle.kts`), so a separate `Test` task whose classpath excludes both, filtered
to one test class that names no SLF4J type, runs `sendAsync` without `NoClassDefFoundError`; plant: register the MDC
propagator unconditionally); `WaitsTest` (each wait × {completes in time, deadline passes, interrupt, cancel while
waiting, cancel before it starts: throws at once without blocking, SD-27}, with a
zero, a negative and a `Long.MAX_VALUE`-nanosecond duration, time from a `FixedClock`, so `sleep` returns at once and
a deadline already passed reaches `await`'s `get` with zero left; the one real wait, `await` timing out mid-wait in
`get(remaining)`, takes a 50 ms deadline and asserts the outcome and a lower bound only; and
`sleep(Duration.ofSeconds(Long.MAX_VALUE))` with no
deadline, interrupted, ending in `InterruptedIOException`, not `ArithmeticException`; `await` never cancels the foreign
future it times out on, and a foreign-cancelled future gives an `IOException`;
`awaitUntil` with a `TimedWait` that never succeeds, throws, or returns at once); `ForkTest` (inline claim on a
one-thread pool whose only thread is the interceptor's, which deadlocks without the claim and so fails at the failsafe;
abandonment on interceptor return; late side response closed; `chain.proceed` inside a fork throws, also when the fork
was claimed inline; a fork created by a hook is owned by the call and cancelled when `send` returns; a fork that
completes with a `Response` after abandonment has it closed; `allOf` over two forks on that one-thread pool claims
neither, as the `fork` KDoc states, shown without waiting out a timeout: while the interceptor holds the pool's thread
on the test's latch, a helper thread joins the composition, and once it reads `WAITING` both forks are still unstarted
(each sets a flag when it runs) and the pool's queue holds them; the latch then lets the interceptor return, which
cancels both forks (SD-51) and fails the composition; `fork` after the call ended throws; a fork's task calling `fork`
and `call.send` while its owner returns, for an owner that is the call and one that is an interceptor, 1,000
barrier-aligned races per run, 10 runs: each new fork and side call is cancelled before it starts or refused, none runs
or sends after its owner returned (SD-27's table lock));
`SidePipelineTest` (no Auth, no handlers; cross-origin redirect strips a side request's `Authorization`; SD-52's
deciding input both ways, through `call.send` and `call.sideSender`; a hook copying the call's request, and another
copying `response.request` after Auth stamped it, into a side request to another host → `IllegalStateException`, the
server's `requestCount == 0`; the HEADERS cap holding when the parent's options and the side call's own carry
`Logging.LEVEL = BODY_AND_HEADERS`, the token body absent from the captured log; a token POST under a main Redirect
allowing POST, answered 307 to an untrusted host → the 307 returned, that host's `requestCount == 0`; SD-21's
bound-call deciding input, an ATTEMPT hook's `call.send` held past a 2 s `attemptTimeout` with `timeout` 60 s → a
retryable `NetworkException` and a second attempt, not `DeadlineExceededException`; the parent's `Call.cancel` by its
call deadline, called as its timer calls it, while that `call.send` awaits headers from a transport its `onAbort` hook
releases → `call.send` throws `DeadlineExceededException`, not `InterruptedIOException` (SD-27's cascade, CALL-6); an
interceptor calling `call.send` after its `proceed` failed with that abort → `DeadlineExceededException`, the server's
`requestCount == 0` (SD-27's refused registration)).

### 6.8 Built-in plugins

```kotlin
package org.dexpace.sdk.core.http.pipeline.plugins

public class Redirect private constructor(/* … */) : HttpPlugin {     // ID = "dexpace.redirect"
    public fun newBuilder(): Builder
    public class Builder internal constructor() : SdkBuilder<Redirect> {
        public fun maxHops(value: Int): Builder
        public fun allowedMethods(value: Set<Method>): Builder
        public fun locationHeader(value: HttpHeaderName): Builder
        public fun follow303(value: Boolean): Builder
        public fun allowSchemeDowngrade(value: Boolean): Builder
        public fun shouldRedirect(value: RedirectPredicate?): Builder
        override fun build(): Redirect
    }
    public companion object { public const val ID: String; @JvmStatic public fun builder(): Builder }
}
public class RedirectContext internal constructor(       // the hop is call.hop (SD-20): one public name for it
    public val request: Request, public val response: Response, public val location: URL,
    public val isCrossOrigin: Boolean, public val call: Call,
)
public fun interface RedirectPredicate { public fun shouldRedirect(context: RedirectContext): Boolean }

public class Retry private constructor(/* … */) : HttpPlugin {        // ID = "dexpace.retry"
    public fun newBuilder(): Builder
    public class Builder internal constructor() : SdkBuilder<Retry> {
        public fun maxRetries(value: Int): Builder
        public fun baseDelay(value: Duration): Builder
        public fun maxDelay(value: Duration): Builder
        public fun maxWait(value: Duration): Builder
        public fun fixedDelay(value: Duration?): Builder
        public fun retryAfterHeaders(value: List<HttpHeaderName>): Builder
        public fun retryIf(value: RetryPredicate): Builder
        public fun delay(value: RetryDelay): Builder
        public fun idempotencyHeader(value: HttpHeaderName): Builder
        public fun attemptHeader(value: HttpHeaderName?): Builder
        override fun build(): Retry
    }
    public companion object {
        public const val ID: String
        @JvmStatic public fun builder(): Builder
        @JvmStatic public fun defaultRetryIf(): RetryPredicate
    }
}
public class RetryContext internal constructor(          // the attempt is call.attempt (SD-20): one public name for it
    public val request: Request, public val call: Call, public val response: Response?,
    public val error: IOException?, public val retryAfter: Duration?,   // response xor error; retryAfter: the parsed hint
)
public fun interface RetryPredicate { public fun shouldRetry(context: RetryContext): Boolean }
public fun interface RetryDelay { public fun delay(context: RetryContext): Duration? }

public class Auth private constructor(/* … */) : HttpPlugin {         // ID = "dexpace.auth"
    public fun newBuilder(): Builder
    public class Builder internal constructor() : SdkBuilder<Auth> {
        public fun authenticator(value: Authenticator): Builder
        public fun defaultSecurity(value: SecurityRequirement): Builder
        override fun build(): Auth
    }
    public companion object { public const val ID: String; @JvmStatic public fun builder(): Builder }
}

public enum class HttpLogLevel {
    NONE, HEADERS, BODY_AND_HEADERS;
    public companion object {   // moved from http.pipeline.steps unchanged (SD-98)
        @JvmStatic @JvmOverloads public fun fromConfiguration(key: String, source: Configuration, default: HttpLogLevel = NONE): HttpLogLevel
    }
}
public class Logging private constructor(/* … */) : HttpPlugin {      // ID = "dexpace.logging"
    public fun newBuilder(): Builder
    public class Builder internal constructor() : SdkBuilder<Logging> {
        public fun level(value: HttpLogLevel): Builder
        public fun allowedHeaderNames(value: Set<HttpHeaderName>): Builder
        public fun allowedQueryParamNames(value: Set<String>): Builder
        public fun redactedHeaderNamesLogged(value: Boolean): Builder
        public fun tracer(value: Tracer): Builder
        public fun bodyPreviewMaxBytes(value: Int): Builder
        public fun readAheadPreview(value: Boolean): Builder
        override fun build(): Logging
    }
    public companion object {
        public const val ID: String
        @JvmField public val LEVEL: AttributeKey<HttpLogLevel>
        @JvmStatic public fun builder(): Builder
    }
}

public class Idempotency private constructor(/* … */) : HttpPlugin {  // ID = "dexpace.idempotency"
    public fun newBuilder(): Builder
    public class Builder internal constructor() : SdkBuilder<Idempotency> {
        public fun header(value: HttpHeaderName): Builder
        public fun methods(value: Set<Method>): Builder
        public fun keyGenerator(value: IdempotencyKeyGenerator): Builder
        public fun respectExisting(value: Boolean): Builder
        override fun build(): Idempotency
    }
    public companion object { public const val ID: String; @JvmStatic public fun builder(): Builder }
}
public fun interface IdempotencyKeyGenerator { public fun newKey(): String }

public class UserAgent private constructor(/* … */) : HttpPlugin {    // ID = "dexpace.user-agent"
    public enum class Mode { APPEND, REPLACE }
    public fun newBuilder(): Builder
    public class Builder internal constructor() : SdkBuilder<UserAgent> {
        public fun addToken(token: String): Builder
        public fun headerName(value: HttpHeaderName): Builder
        public fun mode(value: Mode): Builder
        override fun build(): UserAgent
    }
    public companion object { public const val ID: String; @JvmStatic public fun builder(): Builder }
}
public class SetDate private constructor() : HttpPlugin {             // ID = "dexpace.set-date"; create()
}
public class ThrowOnHttpError private constructor() : HttpPlugin {    // ID = "dexpace.throw-on-http-error"; create()
}

package org.dexpace.sdk.core.auth

public interface Authenticator {
    public val scheme: String
    public val secretHeaders: Set<HttpHeaderName>           // default setOf(AUTHORIZATION)
    public val secretQueryParameters: Set<String>           // default empty
    @Throws(IOException::class) public fun authenticate(request: Request, call: Call, scopes: List<String>): Request
    public fun authenticateAsync(request: Request, call: Call, scopes: List<String>): CompletionStage<Request>?   // default null
    @Throws(IOException::class) public fun onChallenge(rejected: Request, response: Response, call: Call, scopes: List<String>): Request? // default null
}
public class SecurityRequirement private constructor(/* … */) {
    public val alternatives: List<Map<String, List<String>>>
    public fun or(other: SecurityRequirement): SecurityRequirement
    public fun newBuilder(): Builder
    public class Builder internal constructor() : SdkBuilder<SecurityRequirement> {   // builder() is the one route
        public fun alternative(schemes: Map<String, List<String>>): Builder
        override fun build(): SecurityRequirement
    }
    public companion object {
        @JvmField public val ANONYMOUS: SecurityRequirement
        @JvmStatic public fun of(scheme: String, vararg scopes: String): SecurityRequirement
        @JvmStatic public fun builder(): Builder
    }
}
public class TokenRequest private constructor(public val scopes: List<String>) {   // the token cache's key
    override fun equals(other: Any?): Boolean                                          // by scopes
    override fun hashCode(): Int
    public companion object { @JvmStatic public fun of(scopes: List<String>): TokenRequest }   // unmodifiable copy
}
public fun interface TokenCredential {
    @Throws(IOException::class) public fun getToken(request: TokenRequest, sender: Sender): BearerToken
    public fun getTokenAsync(request: TokenRequest, sender: Sender): CompletionStage<BearerToken>?             // default null
}
public class ApiKeyAuthenticator private constructor(/* … */) : Authenticator {
    public companion object {
        @JvmStatic public fun header(scheme: String, name: HttpHeaderName, key: String): ApiKeyAuthenticator
        @JvmStatic public fun query(scheme: String, name: String, key: String): ApiKeyAuthenticator
        @JvmStatic public fun cookie(scheme: String, name: String, key: String): ApiKeyAuthenticator
    }
}
public class HttpBasicAuthenticator(scheme: String, user: String, password: String) : Authenticator
public class HttpBearerAuthenticator @JvmOverloads constructor(
    scheme: String, credential: TokenCredential, refreshAhead: Duration = Duration.ofSeconds(30),
) : Authenticator
```

`ServerOverrideRetryPredicate` moves to `plugins` and implements `RetryPredicate`; its body was not recompiled (it reads
`RetryContext.response` instead of `HttpRetryCondition.response`). Plugin ids are `const val`s on each companion.

| Plugin | Kind | Rules | Folded issues | Tests (replacing) |
|---|---|---|---|---|
| Redirect | slot, default on | SD-59, SD-42, SD-46; REDIR-1…28 kept, amended or deleted (REDIR-11, REDIR-25); REDIR-29/30/31 | #218 (async redirects), #245, #246, #282; moots #219 | `RedirectTest` table-driven, every row on both drivers: 301/302/303/307/308 × body absent/replayable/one-shot × method × same/cross origin × host name/IPv4/[IPv6] ± userinfo/port × target scheme (`http`, `https`, `file`, `ftp`, `jar`, `mailto`); `shouldRedirect = { true }`; `Location` missing, empty, relative, malformed (`http://h:x/p`, which `URL` refuses: returned unfollowed, nothing thrown, REDIR-18), with characters `URI` rejects (`::not a url::`, `/a b`, `https://B\@A/`), `//`, `///h/p` and `////h/p` (an empty host), `http://<host>:0/` and `http://<host>:65536/` (ports outside 1–65535), and `http://my_host/` through a `FakeHttpTransport` whose `canSend` refuses it (TRANSPORT-38), each from `http://h:x/p` on, `?api_key=SECRET` appended, returned unfollowed, its WARN record holding no `SECRET` (SD-59), while through one whose `canSend` takes it `http://my_host/` is followed; on `/v1/items?page=1`, `?page=2` → `/v1/items?page=2`, and `/v1/../v2`, `../../../x` and `//<host>/a/./b/../c` → `/v2`, `/x` and `/a/c`, handed to the transport (at the server on both transports: §10.3's REDIR-14 row), and an absolute one with a dot segment handed to the transport as written (SD-59; `a204323` sends `/v1/?page=2`); 300, 304 and 404 not followed; `maxHops` 0 and at N − 1, N and N + 1 hops; a loop A → B → A returned with its body open; a predicate that throws (the 3xx closed, #282); the `RedirectContext` a predicate receives; a counting predicate not called for a 404 or for a 302 without a usable `Location` (REDIR-21); SD-42's deciding input, an ATTEMPT hook prefixing `/v2`, `/x` answered `Location: y`, the second request recorded as `/v2/y` (TRUST-7, REDIR-14) (replaces `RedirectStepTest`, 1,346 lines) |
| Retry | slot, default on | SD-54, SD-55; RETRY-1…45 kept, amended or deleted (the recovery stack's and the async trampoline's); RETRY-46…50; XCUT-7 amended (the predicate, by default the status classifier, replaces the configured status set) | #405, #412, #266, #314, #283, #284, #249, #236, #248; moots #222, #223, #247, #238, #265, #316–#318, #487 | `RetryTest` table-driven, every row on both drivers with a `FixedClock` coupled to a `ManualScheduler`, over status × exception (each `Retryable` and `IOException` kind, a `SocketTimeoutException` on a thread that is and is not interrupted, the same instance every attempt) × body × method × header × hints × `maxWait` × deadline × scheduler presence; per-call `maxRetries` 0, null and above the plugin's; `maxRetries` at N − 1, N, N + 1 attempts; jitter bounds over 1,000 draws (`ThreadLocalRandom`, unseeded as at `a204323`: the bounds hold for every draw, and a plant widening the jitter to 0.3 stays inside ±0.2 for all 1,000 with probability (2/3)^1000); backoff at the `maxDelay` cap and past the shift limit; a `retryIf` and a `RetryDelay` that throw (SD-23); `ServerOverrideRetryPredicate`'s tokens; a retryable response whose `close()` throws; the scheduler rejecting the backoff; cancel during backoff (#247); `RetryAfterTest` (every form; 365-day ceiling incl. `X-RateLimit-Reset` with `Long.MAX_VALUE / 2` and `retry-after-ms: 9223372036855` (#266); negative, zero, empty, non-numeric and past-date values; RFC 850 and asctime dates, and RFC 850's `Sunday, 06-Nov-94 08:49:37 GMT` read as 1994, so past, and, under a `FixedClock` at 2026-12-16, a `-75` year read as 2075 and a `-77` one as 1977, either side of the 50-year limit) (replaces `RetryStepTest` 2,232, `DefaultAsyncRetryStepTest` 753, `RetryRecoveryTest` 827, `BackoffCalculatorTest`, `RetryAfterParserTest`, `RetrySettingsTest`, `RetryDefaultsReconciliationTest`) |
| Auth | slot | SD-56, SD-57, SD-43; AUTH-1…38 kept, amended or deleted (AUTH-38); AUTH-39…45 | #228, #239, #244; moots #220, #294, #361 | `AuthTest`, every row on both drivers: selection deciding inputs, authenticator order, HTTPS × trust table (scheme in either case), challenge replay × body × origin (the 401 returned open when declined; a second 401 after the replay returned without another replay; `onChallenge` throwing closes the 401), challenges by `WWW-Authenticate` shape (none, only non-Bearer, Basic and Bearer on separate lines (#239), both in one line), a token credential returning an expired token or (from Java) `null`, the token windows (expiry, `refreshAhead`, the `refreshAhead / 10` pause) driven by the pipeline's `FixedClock` (SD-57), bearer cache concurrency (single flight under 32 threads released by a barrier, 10 runs; refresh-ahead; per-waiter deadline; failure not cached; the 65th key evicts the least recently used; two calls with equal scope lists share one fetch; a waiter cancelling its copy leaves the fetch running for the others; a detached fetch outliving its starter's deadline while another caller waits on it (one request at the endpoint), and cancelled once its last waiter leaves, the next caller starting a new one; SD-57's claim deciding input (the claiming waiter ends at 1 s, not 5 s, and the starter fetches anew); with no executor, a refresh ahead of expiry that fails leaves its caller the still-valid token; `WWW-Authenticate: Basic realm="Bearer"` evicting nothing and `bearer` in lower case evicting; a failing endpoint under 1,000 calls inside `refreshAhead` sees one ahead-refresh per `refreshAhead / 10`; a sync caller on the only thread of the pipeline's one-thread executor completes a cold fetch, SD-26's claim); each authenticator's `toString` and a `describe()` naming it free of a planted key, password and token; a `RequestHook` and a `ResponseHook` at both positions recording `call.options`, its `toString`, every attribute an SDK key defines and `call.toString()` find none of the planted values (SD-57: no SDK code stores a credential in a `Call` or its options) (replaces `AuthStepTest`, `BearerTokenAuthStepTest`, `AsyncBearerTokenAuthStepTest`) |
| Logging | slot | SD-62–SD-64; OBS-17/18/20/34/36/37/42 amended; OBS-44/45/46; BODY-24…27 and BODY-29 amended, BODY-22, BODY-23 and BODY-28 deleted; BODY-38/41 | #448, #453, #341, #107, #108, #254, #257, #262, #312; moots #343 | `LoggingTest`, every row on both drivers: level × body kind (replayable, one-shot, file, unknown length, SSE, empty, binary, ISO-8859-1 and undeclared charsets) × read pattern (full, partial, none, error); an SSE response whose server withholds event 2, with `readAheadPreview` off and on: the caller receives event 1 first; with it on, an unknown-length body and one declared longer than the preview are not read before they are returned (OBS-37); a 503 Retry supersedes has its body line logged before its close (BODY-38); body length at `bodyPreviewMaxBytes` − 1, at it and + 1; redaction of an allow-listed secret header, a secret query value, a URL with userinfo (one `@` and two, #230) and the `Location` header's query, the exact redacted `url.full` asserted on both events and a non-default `allowedQueryParamNames` reaching the `Location` header (#484's acceptance); an allow-listed secret query parameter still redacted, also when registered as `api_key` and sent as `API_KEY` and `api%5Fkey` (SD-41's one comparison); SD-64's level deciding inputs (a chain attribute raising the level is ignored); SD-62's deciding input, the plugin at NONE and a call whose options set `Logging.LEVEL = HEADERS`: its headers are logged (OBS-45); at NONE with a recording tracer, no request or response line while the call and attempt spans start and end (OBS-34); a tracer that throws; spans with a recording fake tracer (each attempt span's SD-62 attributes; a 404 and a 503 ended as errors with the status as `error.type`, a 200 as a success, #262; a span ended on every exit, #312); `ObservedResponseBodyTest`: close once on every path, a zero read failing fast, and end of stream raced against a close from another thread by a `CyclicBarrier` (1,000 races per run, 10 runs), exactly one `http.response.body` line each (SD-63's once-guard), and a close returning while the reader is blocked in the delegate's read (#257: no lock held across it); the observer reporting the original's content length (BODY-29); with leak detection on, a body released by a read to its end, by a failed read and by a close mid-read leaving the detector's live set (OBS-42) (replaces `InstrumentationStepTest`, `AsyncInstrumentationStepTest`, `BodyPreviewTest`) |
| Idempotency | CALL `onRequest` | SD-65; RECOV-32 moved to §8.2, reworded for the plugin | #472 (usable) | port of `IdempotencyKeyStepTest`, plus a retried POST carrying one key on both attempts |
| UserAgent | CALL `onRequest` | SD-66; RECOV-33 moved to §8.2, reworded for the plugin | #472 | port of `ClientIdentityStepTest` |
| SetDate | ATTEMPT `onRequest` | SD-67 | #379 | port of `SetDateStepTest` without the fallback cases |
| ThrowOnHttpError | CALL `onResponse` | SD-68; PIPE-37 amended | #339; moots #235's async half | port of `ThrowOnHttpErrorStepTest`, plus 503 then 200 under Retry returning the 200 (it sees only the final response); `HttpExceptionFactoryTest` without the `isErrorStatus` block |

### 6.9 Events, `EventSink`, `Monitor`, metrics removal

```kotlin
package org.dexpace.sdk.core.http.pipeline.events

public class EventDefinition<T : Any> private constructor(public val name: String, public val payloadType: Class<T>) {
    public companion object { @JvmStatic public fun <T : Any> of(name: String, payloadType: Class<T>): EventDefinition<T> }
}
public interface EventSink {
    public fun observes(definition: EventDefinition<*>): Boolean
    public fun <T : Any> accept(definition: EventDefinition<T>, payload: T, callId: Long)
}
public object CoreEvents {                      // one @JvmField per payload class, named after it
    @JvmField public val CALL_STARTED: EventDefinition<CallStarted>
    @JvmField public val RETRY_SCHEDULED: EventDefinition<RetryScheduled>   // … CALL_FINISHED, ATTEMPT_STARTED, …
}
public enum class CallPhase { QUEUED, HANDLER, TRANSPORT, WAIT }   // where a cancel or deadline found the call
// Each payload: a final class, internal constructor, the vals SD-70 lists, typed as below; sets are unmodifiable
// copies, and every String URL or origin has passed UrlRedactor (SD-70). A Boolean takes the is- form (rule 2.3).
public class CallStarted internal constructor(
    public val callId: Long, public val operationName: String?, public val method: Method, public val url: String,
    public val isSideCall: Boolean,
)
public class CallFinished internal constructor(
    public val callId: Long, public val operationName: String?, public val method: Method, public val url: String,
    public val outcome: Outcome, public val status: Int?, public val errorType: String?, public val durationNanos: Long,
    public val attempts: Int, public val hops: Int, public val isSideCall: Boolean,
) { public enum class Outcome { SUCCESS, FAILURE, CANCELLED, DEADLINE_EXCEEDED } }
public class AttemptStarted internal constructor(
    public val callId: Long, public val attempt: Int, public val hop: Int, public val isReplay: Boolean,
    public val url: String,
)
public class AttemptFinished internal constructor(
    public val callId: Long, public val attempt: Int, public val hop: Int, public val isReplay: Boolean,
    public val status: Int?, public val headers: Headers, public val errorType: String?,
    public val timeToHeadersNanos: Long,
)                                               // status null and headers empty when the attempt failed
public class RetryScheduled internal constructor(
    public val callId: Long, public val reason: String, public val delay: Duration,
    public val isRetryAfterUsed: Boolean, public val nextAttempt: Int,
)
public class RedirectFollowed internal constructor(
    public val callId: Long, public val from: String, public val to: String, public val status: Int,
    public val isCrossOrigin: Boolean, public val removedHeaders: Set<String>,
)
public class AuthChallenged internal constructor(
    public val callId: Long, public val scheme: String, public val isReplayed: Boolean, public val reason: String,
)
public class CredentialRefreshed internal constructor(
    public val callId: Long, public val scheme: String, public val isAheadOfExpiry: Boolean,
)
public class SecretStripped internal constructor(
    public val callId: Long, public val headerNames: Set<String>, public val queryParameterNames: Set<String>,
    public val targetOrigin: String,
)
public class DeadlineExceeded internal constructor(
    public val callId: Long, public val phase: CallPhase, public val elapsedNanos: Long,
)
public class CallCancelled internal constructor(
    public val callId: Long, public val phase: CallPhase, public val elapsedNanos: Long,
)

package org.dexpace.sdk.core.http.pipeline.plugins

public class Monitor private constructor() : HttpPlugin {             // ID = "dexpace.monitor"
    public fun <T : Any> subscribe(definition: EventDefinition<T>, handler: EventHandler<T>): Subscription
    public companion object { public const val ID: String; @JvmStatic public fun create(): Monitor }
}
public fun interface EventHandler<T : Any> { public fun handle(payload: T, callId: Long) }
public fun interface Subscription : AutoCloseable { override fun close() }
```

Every payload class was compiled and each getter read from a Java 8 `EventHandler` (§B.1's fourth run). `CallPhase`:
`QUEUED` before the engine first runs an async call; `HANDLER` in a hook, interceptor, authenticator or slot's own
code; `TRANSPORT` awaiting a transport's headers; `WAIT` in a backoff, `call.sleep`, `call.await`, `call.awaitUntil` or
an awaited fork. `status` is an `Int?` (Java `Integer`), absent when no response arrived.

**Behaviour.** SD-69–SD-73. EVT-1…14 (EVT-10, async delivery, stays MAY and unimplemented; EVT-14: a throwing raw sink
is caught and logged), OBS-30/31/32 amended and OBS-28/29/33 deleted (metrics and the HTTP-tracer vocabulary leave
core; EVT-1, EVT-4, EVT-5 and OBS-31 carry what survives), XCUT-20 amended.

**Resolves.** #545, #468 (metrics part), #365 (the family deleted by SD-58, or wired if SD-58 is refused), #366
(metrics half moot, tracer half SD-75).

**Tests.** `EventsTest`: each core event raised once per occurrence with redacted fields (a URL with userinfo, with one
`@` and with two (#230), and a secret query value in every URL field of every event, also with the parameter
registered as `api_key`, allow-listed by Logging's `allowedQueryParamNames` and sent as `API_KEY` and `api%5Fkey`
(SD-41's one comparison; not allow-listed, the value is redacted whatever the registry says); each field SD-70's
table names asserted, a 302 to another origin giving `RedirectFollowed` its cross-origin flag and `Authorization`
among the removed names
(REDIR-30); a secret header, a `Set-Cookie` and
an `X-Subject-Token` in `AttemptFinished.headers`, all `REDACTED` while an allow-listed `Content-Type` stays verbatim,
and a 302's `Location: https://b.example/cb?code=planted` there without `planted`, as `LoggingTest` has it for the
`Location` header (SD-70; the plant "copy allow-listed values verbatim" keeps it);
an `IOException` whose message holds a URL leaves no message in `reason` or `errorType`); the order of one call's events
(`CallStarted` first, each `AttemptStarted` before its `AttemptFinished`, `RetryScheduled` and `RedirectFollowed`
between attempts, `CallFinished` last); a sink that observes nothing, beside one that observes every event, never
receives `accept` (alone it would pass whether or not `emit` filters, since no event would be observed); a `Monitor`
subscription made mid-call receives the events raised after it; a throwing sink does not fail the call; two
definitions with one name are distinct, a sink observing one receiving nothing of the other (EVT-1); two sinks receive
one event in registration order with the call's id (EVT-3); a test plugin's own definition, raised through
`call.isObserved` and `call.emit`, reaches a `Monitor` subscriber (EVT-7). `EmitTest` holds
the guard where SD-70 writes it once: `emitIfObserved` with a definition no sink observes never invokes its payload
factory (a counting lambda), and with an observed one invokes it once; plant: build the payload before the check. That
every core and transport emission goes through the helper is read in review: `git grep -n '\.emit(' --
'sdk-*/src/main/**'` lists only the helper's body. The gate's pairs hold something else (SD-73): an unguarded payload is
allocated on both sides of a pair alike. `MonitorTest`: order, concurrent subscribe/unsubscribe during delivery (a
barrier-aligned race, 10 runs), re-entrancy drop, throwing subscriber, shared across derived pipelines, delivery on
the raising thread with the caller's MDC value visible to the subscriber (EVT-9). `MonitorRecipeTest` compiles the
documentation's metrics recipe verbatim, in a module whose test classpath holds the metrics API the recipe names
(`sdk-instrumentation-otel` with `opentelemetry-sdk-testing`'s `InMemoryMetricReader` when it is OpenTelemetry's), and
runs it over a 200, a 503 and a transport failure: each records `http.client.request.duration` in seconds with the
attribute sets OBS-32 names, `error.type` on the last two (EVT-13; a recipe no test compiles drifts from the API it
shows).

### 6.10 Paginators on `Sender`

```kotlin
package org.dexpace.sdk.core.pagination

public class Paginator<T> @JvmOverloads constructor(
    sender: Sender, initialRequest: Request, strategy: PaginationStrategy<T>,
    maxPages: Long = Long.MAX_VALUE, options: RequestOptions = RequestOptions.EMPTY,
)
public class AsyncPaginator<T> @JvmOverloads constructor(
    sender: Sender, initialRequest: Request, strategy: PaginationStrategy<T>,
    maxPages: Long = Long.MAX_VALUE, options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null,
) {
    public fun forEachAsync(consumer: Consumer<in T>): CompletableFuture<Void>
    public fun collectAllAsync(): CompletableFuture<List<T>>
    public fun forEachPageAsync(consumer: Consumer<in Page<T>>): CompletableFuture<Void>
}
```

**Behaviour.** SD-84, SD-44. PAGE-25/28/29/33/36 amended; PAGE-37 new (cross-origin next page credential-free;
non-`http(s)` next ends the stream; PAGE-19/23 amended to match). Each page is its own call: `timeout` bounds a page,
not the walk.

**Tests.** Ports of `AsyncPaginatorTest` and of the `Paginator` tests (`PaginatorCloseTest`, `PaginatorCapTest`,
`PaginatorByPageTest`, `PaginatorOptionsTest`, `LazinessTest`, `CursorPaginationTest`, `CursorSingleReadTest`,
`LinkHeaderPaginationTest`, `PageNumberPaginationTest`; no `PaginatorTest` exists at `a204323`) onto a scripted
`Sender`, keeping `PaginatorCloseTest`'s close counts; a `rel="next"` link `</v1/../v2?page=2>` on page
`/v1/items?page=1` reaching the `Sender` as `/v2?page=2` (SD-59's one function; `a204323`'s own resolution, which the
query-only rows it ports also pass, keeps `/v1/../v2`); a `<//>` and a `<///h/p>` link (empty hosts, the second one
`java.net.URI` takes as resolved), PAGE-19's `<not a url>`, `<http://h:x/p2>` and `<http://<host>:65536/p2>` (a port
`URL` refuses, one out of range), and `<http://my_host/p2>` through `Sender.of` over a
`FakeHttpTransport` whose `canSend` refuses it, each ending the stream, the `Sender` called once, and
`<http://my_host/p2>` sent through one whose `canSend` takes it (SD-59, TRANSPORT-38);
#268's cross-origin and `file:` links, through an `HttpPipeline` with Auth and through a lambda `Sender` (SD-44's
deciding input), and through a forwarding `Sender` that passes
`options.newBuilder().timeout(…).build()` on to a pipeline with Auth (B gets no key); #237's cancellation reaching an
in-flight page; #477's Java strategy returning `null` (the page's response closed, counted); consumer thread is the
executor's; an `AsyncPaginator` with no executor over a `Sender` whose `executor()` is `null` fails at the walk's start
with `IllegalStateException` and sends nothing, and one whose sender supplies the executor walks on it (SD-84, the §8.3
break).

### 6.11 Push SSE parser

SD-83 (internal; no public signature). SSE-2/12/14/16/39 amended; SSE-42 new. **Tests:** every WHATWG terminator split
at every byte offset across two and three chunks; a BOM split across chunks, and `EF BB` then end of input (two content
bytes); CR-only stream delivers each event on its own line end (#258), fed so the defect can show: the parser gets
`data: a\r\r` and must yield the event before any further `feed` or `endOfInput()`, and the reader's source returns
those bytes and then fails the test if read again before the event is delivered (an in-memory source answers the
look-ahead at once, so it passes with or without the fix); a multi-byte UTF-8 character split across
chunks; end of input inside an event (`data: x` with no terminator → one event, SSE-14); the reader reads only when no
event is queued (a counting source); a source that returns `0` for a positive read fails `next()` with SD-107's IO-1
`IOException` instead of spinning (the source a `BufferedSource` returning `0` itself, as
`.claude/skills/java-sdk-designing-code/references/design-rules.md#pump-rejects-zero-read` says). #260's close-mid-read
stress test is an `HttpTransportContract` case (§10.3), so it reaches each transport's native abort.

### 6.12 Adapters

```kotlin
// sdk-async-coroutines, file facade Coroutines
public suspend fun Sender.sendAwait(
    request: Request, options: RequestOptions = RequestOptions.EMPTY,
    executor: Executor = executor() ?: Dispatchers.IO.asExecutor(),
): Response
public fun Sender.serverSentEvents(request: Request, options: RequestOptions = RequestOptions.EMPTY): Flow<ServerSentEvent>

// sdk-async-reactor, file facade ReactorAdapters
@JvmOverloads public fun Sender.sendMono(request: Request, options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null): Mono<Response>
@JvmOverloads public fun Sender.serverSentEvents(request: Request, options: RequestOptions = RequestOptions.EMPTY,
    scheduler: Scheduler = Schedulers.boundedElastic()): Flux<ServerSentEvent>

// sdk-async-netty, file facade NettyAdapters
@JvmOverloads public fun Sender.sendNetty(request: Request, promiseExecutor: EventExecutor,
    options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null): Future<Response>
```

Compiled against kotlinx-coroutines 1.11.0, reactor-core 3.8.5 and netty-common 4.2.13 (§B.1); the `Flow` and `Flux`
bodies were stubs. The reader-based `ServerSentEventReader.toFlux()` keeps its name and gains the single-subscriber
guard; its body was not compiled.

**Behaviour.** SD-79–SD-82, SD-85. ASYNC-6/13/19/21/22 kept or amended; ASYNC-23 (adapter contract), ASYNC-24
(defaults), ASYNC-25 (late response closed), ASYNC-26 (SSE `Flow`/`Flux`: one call per subscription, reads on the
scheduler, response closed on completion, error and cancellation). ASYNC-15/16 deleted (no adapter owns an executor);
ASYNC-7 deleted (no adapter chooses an interrupt mode: every external completion of the future aborts the call,
ASYNC-3).

**Resolves.** #324, #270, #271, #459 (except the declines of §1.2), moots #234, #325.

**Tests.** Each adapter runs `HttpPluginContract` on its route (§10.2) plus: cancellation in each direction aborts the
call, seen at the wire as the server's write of a body larger than the socket buffers failing (§10.3), on the OkHttp
transport; the completion/cancellation race closes the late response (1,000 barrier-aligned races per run, every
`Response` closed exactly once or delivered unclosed, 10 runs), raced at the adapter's own edge too (#271): the
future completing with a `Response` against the coroutine's cancellation, and against the `Mono`'s dispose with a
subscriber that records every `onNext`, cancelled or not (plants: `sendAwait` over `await()`; `sendMono` without the
discard hook; SD-80 and SD-82 give the probes' leak counts); SSE with two subscribers makes two requests; reads
happen on a `boundedElastic` thread when requested from `parallel()`; the second subscriber of a reader's `toFlux()`
gets `IllegalStateException` (#324); a Netty event-loop executor passed to `sendAsync` and a Reactor `NonBlocking`
thread running the first task are each rejected with `IllegalStateException` (SD-53, run here because core's tests
have neither library).

### 6.13 `Response.buffered` and `Response.peek`

```kotlin
@file:JvmName("ResponseExtensions")
package org.dexpace.sdk.core.http.response

@Throws(IOException::class) public fun Response.buffered(maxBytes: Long): Response
@Throws(IOException::class) public fun Response.peek(maxBytes: Long): PeekedResponse
public class PeekedResponse internal constructor(public val response: Response, /* … */) { public fun preview(): ByteArray }
```

**Behaviour.** SD-28; BODY-39/40. **Tests:** body length at `maxBytes` − 1, `maxBytes` and `maxBytes` + 1, with a
known and an unknown content length; `maxBytes` 0, and −1 and `Int.MAX_VALUE − 7` throwing `IllegalArgumentException`
before any read; the `peek` body reporting the original's length and `buffered` the bytes it holds (BODY-29); an
empty body and a null body; the original closed exactly once on
every path (close-counting body); `peek` then full read equals the original bytes; a source error during `peek` or
`buffered` closes the original and propagates; a source that returns zero bytes without end of input does not spin.

### 6.14 Exceptions

```kotlin
package org.dexpace.sdk.core.http.response.exception

public class DeadlineExceededException @JvmOverloads constructor(
    message: String, cause: Throwable? = null,
) : IOException(message, cause), Retryable {   // Java: (message) and (message, cause), as NetworkException
    override val isRetryable: Boolean // false
}
```

**Behaviour.** SD-22, SD-23. XCUT-1/2/4, RETRY-4/24, TRANSPORT-4/20 amended: an attempt-level or native timeout with
call time left stays a retryable `NetworkException`; reaching the call deadline is `DeadlineExceededException`, the
taxonomy's third branch (neither a protocol error nor a retryable transport error). The glossary's "Transport error"
entry follows.

### 6.15 SPI stabilisation and the conformance kit

SD-74–SD-78. The kit's public surface, compiled with the root build's options against stand-ins for `sdk-core`'s test
fixtures and subclassed by a JDK 8 Java class (§B.1's third run); each contract holds one public final test method per
row of §10.2 or §10.3, named after the row (two shown):

```kotlin
package org.dexpace.sdk.plugin.testing                // sdk-plugin-testing, unpublished (SD-77)

public class PluginHarness : AutoCloseable {          // public no-argument constructor
    public val transport: FakeHttpTransport           // sdk-core test fixtures (§10.1)
    public val clock: FixedClock
    public val scheduler: ManualScheduler             // coupled to clock (§10.1)
    public fun pipeline(vararg plugins: HttpPlugin): HttpPipeline.Builder   // over transport, clock and scheduler
    public fun assertEveryResponseClosedOnce()        // close-counting bodies (SD-76)
    override fun close()
}
public fun interface Route {                          // one way a case starts a call; cancelling the future cancels it
    public fun start(pipeline: HttpPipeline, request: Request, options: RequestOptions): CompletableFuture<Response>
}
public abstract class HttpPluginContract {
    protected abstract fun plugin(): HttpPlugin
    protected open fun request(): Request             // default: a GET to the scripted trust root
    protected open fun script(harness: PluginHarness) // default: one 200 per request
    protected open fun routes(): Map<String, Route>   // added to the kit's blocking, pool, direct, virtual-thread
    @TestFactory public fun concurrentCallsLeaveNoCrossCallState(): List<DynamicTest>    // one DynamicTest per route
}
public abstract class HttpTransportContract {
    protected val server: MockWebServer               // started before and closed after each case
    protected abstract fun managedTransport(readTimeout: Duration?): HttpTransport       // null: the builder's default
    protected abstract fun byoTransport(): HttpTransport                                 // over a default native client
    protected abstract fun deliveriesOnDroppedConnection(method: Method): Int           // §10.3: OkHttp 1/1, JDK GET 2
    @Test public fun headersHeldPastTheCallTimeoutEndInDeadlineExceeded()
}
```

An adapter's suite adds its route (coroutines: `scope.future { pipeline.sendAwait(request, options) }`; Reactor:
`sendMono(…).toFuture()`; Netty: its `Future` bridged both ways), so the cancellation case cancels through the
adapter. The two §10.3 rows that build one transport's own native client (the JDK client that follows redirects, the
OkHttp client with an `authenticator`) are tests of that transport's subclass, not contract methods. NFR-2 is kept: an
unpublished test-only module is not an installable unit, and #547 decides at publication whether the transport contract
(which adds `mockwebserver3`) becomes a module of its own. NFR-8 amended (keep rules cover what reflection reaches:
`HttpTransport`'s member names, SD-33); NFR-18/19/20 new.

### 6.16 `sdk-example` and `sdk-shrink-test`

SD-86, SD-87. `sdk-shrink-test` remains on toolchain 11, unpublished, ignored by the API check; its build script is
unchanged except for the rule files it extracts.

### 6.17 `sdk-benchmarks` and the allocation gate

SD-5–SD-9. Build script sketch, not run as written (a `verifyAllocations` task of this shape was run as a prototype,
§B.6):

```kotlin
plugins { kotlin("jvm"); alias(libs.plugins.jmh) }
dependencies { jmhImplementation(project(":sdk-core")); jmhRuntimeOnly(libs.slf4j.nop) }
jmh {
    jmhVersion.set("1.37"); failOnError.set(true); profilers.add("gc"); resultFormat.set("JSON"); fork.set(1)
    warmupIterations.set(1); warmup.set("200ms"); iterations.set(2); timeOnIteration.set("200ms")   // SD-8
    jvmArgsAppend.addAll(listOf("-XX:-DoEscapeAnalysis", "-XX:-OptimizeStringConcat"))
}
tasks.named<me.champeau.jmh.JMHTask>("jmh") {
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
// verifyAllocations reads build/results/jmh/results.json (SD-7)
tasks.named("check") { dependsOn(verifyAllocations) }
```

The launcher, iterations and JVM flags are the settings §B.18's runs used. Cost: with them, 15 benchmarks took 15.7 s
on one launcher (a fork each), against 96.7 s with 3 × 1 s of warm-up and measurement (M20), so each SD-5 scenario adds
about 1 s to a build, about 14 s for the table as it stands; a latency run (SD-6) costs about 6.5 s per scenario and
runs only when asked for. `JMHTask` is not cacheable (§B.6), so every CI run pays the gate's run, against a `Build`
step of 55–280 s, median 163 s, on the 73 of the 74 green runs of `main` up to `a204323` that list one
(`gh api 'repos/dexpace/java-sdk/actions/runs?branch=main&status=success&per_page=100'` on 2026-12-16, then
`gh api 'repos/dexpace/java-sdk/actions/runs/<id>/jobs'`, step `Build`; `941cb74`'s run lists no steps) and its
10-minute limit (§11).

`import java.util.Properties` is required in the script (inside a build script `java.` resolves to the `java {}`
extension). The benchmark sources are linted by ktlint; detekt does not reach a JMH source set (it reports `NO-SOURCE`),
which the module's build script states.

### 6.18 The rest of #552 on surviving code

SD-98–SD-107, whose entries name each change's symbols, test and slice. `HttpTransport` (§6.3's shape under a new
name), the nested `HttpPipeline.Builder` (§6.4's builder moved), the three `RequestOptions.Builder` methods, the
root-package `Builder<T>`, `config.Clock` and SD-99's internal tier were compiled and dumped as §B.1's second run says,
and SD-101's and SD-102's shapes below as its third run says; §B.1 records three that compile differently from their
first wording (`fold` loses `inline` and needs use-site variance; `create`'s `readTimeout` goes last). The renamed
builders (`Request.Builder`, `Response.Builder`, `Configuration.Builder`) keep their members and both public
constructors, nested in the class they build, which implements the root-package `Builder<T>` under the `SdkBuilder`
alias.

```kotlin
package org.dexpace.sdk.core.serde                    // SD-101; the subclasses and factories are unchanged

public sealed class Tristate<out T> {
    public fun <R> fold(onAbsent: Supplier<out R>, onNull: Supplier<out R>, onPresent: Function<in T, out R>): R
}
public sealed class JsonField<out T> {
    public fun <R> fold(onMissing: Supplier<out R>, onNull: Supplier<out R>, onKnown: Function<in T, out R>,
        onRaw: Function<in RawJson, out R>): R
}

package org.dexpace.sdk.core.client                   // SD-100 (moved from util), SD-101, SD-105

public class ProxyOptions private constructor(/* … */) {
    public val type: Type
    public val address: InetSocketAddress
    public val nonProxyHosts: List<String>            // an unmodifiable copy
    public val username: String?
    public val password: String?
    public val challengeHandler: ChallengeHandler?
    public val bypassAllHosts: Boolean
    public fun bypassesProxy(host: String): Boolean
    public fun toProxySelector(): ProxySelector       // SD-105
    public fun newBuilder(): Builder
    public enum class Type { HTTP, SOCKS4, SOCKS5 }
    public class Builder internal constructor() : SdkBuilder<ProxyOptions> {   // build() requires type and address
        public fun type(value: Type): Builder
        public fun address(value: InetSocketAddress): Builder
        public fun nonProxyHosts(value: List<String>): Builder
        public fun username(value: String?): Builder
        public fun password(value: String?): Builder
        public fun challengeHandler(value: ChallengeHandler?): Builder
        public fun bypassAllHosts(value: Boolean): Builder
        override fun build(): ProxyOptions
    }
    public companion object {
        @JvmStatic public fun builder(): Builder
        @JvmStatic public fun fromConfiguration(config: Configuration): ProxyOptions?
        @JvmStatic public fun fromEnvironment(): ProxyOptions?   // reads Configuration.builder().build() (SD-98)
    }
}

package org.dexpace.sdk.core.instrumentation          // SD-101: the three KClass constructors go

public class ClientLogger private constructor(/* … */) {
    @JvmOverloads public constructor(name: String, globalContext: Map<String, Any?> = emptyMap(),
        mdcKeys: Set<String>? = DEFAULT_MDC_KEYS)
    @JvmOverloads public constructor(klass: Class<*>, globalContext: Map<String, Any?> = emptyMap(),
        mdcKeys: Set<String>? = DEFAULT_MDC_KEYS)
}

package org.dexpace.sdk.core.auth                     // SD-101: final classes, equals/hashCode (Objects.hash)/toString

public class BearerToken(public val token: String, public val expiresAt: Instant?)        // toString: token=***
public class AuthenticateChallenge(public val scheme: String, public val parameters: Map<String, String>)
public class AuthorizationHeader(public val name: String, public val value: String)       // toString redacts value

package org.dexpace.sdk.core.pagination

public class CursorResult<out T>(public val items: List<T>, public val nextCursor: String?)

package org.dexpace.sdk.core.http.sse                 // file facade ServerSentEvents

@JvmSynthetic public fun BufferedSource.readServerSentEvents(): Sequence<ServerSentEvent>  // dump line kept, synthetic
public fun BufferedSource.readServerSentEventsAsIterable(): Iterable<ServerSentEvent>

package org.dexpace.sdk.core.instrumentation          // SD-102, SD-75

public interface Span {
    public val isRecording: Boolean
    public val traceId: String                        // 32 lower-case hex digits; all zeros on NoopSpan
    public val spanId: String                         // 16 lower-case hex digits; all zeros on NoopSpan
    public fun setAttribute(key: String, value: Any): Span
    public fun setError(errorType: String): Span
    public fun makeCurrent(): TracingScope
    public fun end()
    public fun end(throwable: Throwable)
    public companion object { @JvmField public val NOOP: Span }
}
public interface Tracer {
    public fun startSpan(name: String, attributes: Map<String, Any>): Span
    public fun startSpan(name: String): Span          // default: startSpan(name, emptyMap())
}

package org.dexpace.sdk.instrumentation.otel          // sdk-instrumentation-otel (SD-102)

public object OpenTelemetryTracing {
    @JvmStatic public fun tracer(tracer: io.opentelemetry.api.trace.Tracer): org.dexpace.sdk.core.instrumentation.Tracer
}
```

**Behaviour.** CFG-13 deleted and CFG-14/28/37 amended (SD-98); CFG-18 deleted with `Futures.delay` (SD-107); SEAM-29
keeps its shared builder contract in the root package (SD-100); TRANSPORT-10 and TRANSPORT-26 move into
`OutboundHeaderPolicy` unchanged and gain contract cases (SD-105); new TRANSPORT-37 for the JDK transport's body read
timeout (SD-104); BODY-25 amended to name every loop SD-107 names; OBS-23, OBS-25 and OBS-26 amended and OBS-27
deleted (SD-102: `InstrumentationContext`, the trace value classes and `TraceIdType` go, and the MDC push gates on the
ids).

**Resolves.** #467, #469, #458, #468, #264, #376, #346, #347, #353, #396, #420, #479, #476, #221, #291, #390, #392,
#418; advances #453, #455, #470 (§1.2).

**Tests.** As each SD-98–SD-107 entry lists; the new contract cases are §10.3's, the folded issues' are §10.5's.

---

## 7. Deletions

### 7.1 Deleted outright

| Where | What |
|---|---|
| `core/http/pipeline` | `Stage`, `StagedSteps` (+`InsertPosition`), `HttpStep`, `PipelineNext`, `PipelineCallState`, `AsyncHttpStep`, `AsyncPipelineNext`, `AsyncPipelineCallState`, `AsyncHttpPipeline`, `AsyncHttpPipelineBuilder`, `AsyncPipelineBridges` (`toAsync`, `toBlocking`), `AsyncResponseHandlers` (`handleWith`) |
| `core/http/pipeline/steps` | `AuthStep`, `RedirectStep`, `RetryStep`, `InstrumentationStep`, `AsyncAuthStep`, `AsyncRetryStep`, `AsyncBearerTokenAuthStep`, `AsyncThrowOnHttpErrorStep`, `DefaultAsyncInstrumentationStep`, `DefaultAsyncRetryStep`, `CrossOriginRedirectMarker` |
| `core/client` | `AsyncHttpClient.kt` (`AsyncHttpClient`, `AsyncHttpClients.asAsync`, `asBlocking`) |
| `core/http/context` | all five files (`CallContext`, `ContextStore`, `DispatchContext`, `RequestContext`, `ExchangeContext`) |
| `core/pipeline`, `pipeline/step`, `pipeline/step/retry` | all fifteen files; the backoff math moves into `RetryStage` and `RetryAfter` (moved once, SD-55) |
| `core/instrumentation/metrics` | `Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`, with `HttpInstrumentationOptions.meter` (SD-69, needs confirmation) |
| `core/instrumentation` | `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer`, `NoopHttpTracerFactory`, `InstrumentationContext.httpTracerFactory` and its `NoopInstrumentationContext` override (SD-58, needs confirmation); `Tracer`'s companion helper and `startSpan`'s default argument (SD-75) |
| `core/auth` | the descriptor ladder's seven files (SD-60, needs confirmation); `KeyCredential`, `NamedKeyCredential`, `Credential`, `BearerTokenProvider` (SD-61) |
| `core/http/response` | `LoggableResponseBody` (SD-63) |
| `core/util/Futures.kt` | internal `interruptibleFuture` and its `InterruptibleFuture`, replaced by the task future of `Sender`'s default `sendAsync` (SD-14; `SdkTask`, §5.2) on SD-27's handshake, which fixes #259 (no flag the thread had before is cleared); CFG-20 amended, not deleted: every external completion interrupts the running task, as SD-27 has it for calls; CFG-21 amended with it (that future closes a `Response` the task returns after an external completion, SD-14) |
| `core/operation/OperationParams.kt` | `toRequestContext` and its KDoc references |
| `core/instrumentation` (SD-102) | `InstrumentationContext`, `NoopInstrumentationContext`, the value classes `TraceId`, `SpanId`, `TraceFlags`, `TraceState`, `TraceIdType` and its generators, `Span.context` |
| `core/config/Configuration.kt` (SD-98) | `MAX_RETRY_ATTEMPTS`, `LOG_LEVEL`, `getGlobalConfiguration`, `setGlobalConfiguration` (the slot's deletion needs confirmation) |
| `core/util` (SD-99, SD-100) | `Annotations.kt` and its test, with `kotlin-reflect` from `sdk-core`'s runtime classpath (#418); `Futures.delay` (SD-107); the package itself, its other files moved |
| `core/generics` (SD-100) | the package; `Builder<T>` and `checkRequired` moved |
| `core/http/request/FileRequestBody.kt` (SD-106) | `toByteBuffer()` |
| `core/http/request/RequestOptions.kt` (SD-16, SD-11) | `tags` and `Builder.tag(…)`, in S9 |
| `core/http/response/exception/HttpExceptionFactory.kt` (SD-68, #339) | the 20 private `SC_*` ints and `isErrorStatus(Int)`, in S9 |
| `core/instrumentation/ClientLogger.kt`, `core/util/ProxyOptions.kt` (SD-101) | `ClientLogger`'s three `KClass` constructors; `ProxyOptions`' positional constructors |
| `sdk-transport-okhttp` | the async path (SD-30), the builder's `followRedirects`; `shouldWarnForDroppedHeader`, `addInboundHeader`, `resolveOkHttpContentType` (`ContentTypeResolver.kt`) and `NonProxyHostSelector` (SD-105); `FileRequestBodyAdapter` (SD-106) |
| `sdk-transport-jdkhttp` | `internal/TransportFailures.kt` (moved to core), the options overloads, the builder's `followRedirects`; the private `closeQuietly` copies (SD-99), `shouldWarnForDroppedHeader`, `addInboundHeader`, `attachDerivedContentType` and `NonProxyHostSelector` (SD-105) |
| `sdk-async-coroutines` | `execute`, `send`, `completableFutureOf`, `asAsyncCoroutines`, the internal late-response handoff (replaced) |
| `sdk-async-reactor`, `sdk-async-netty` | `executeMono`, `sendMono(AsyncHttpPipeline, …)`, `readServerSentEventsAsFlux`; `executeNetty`, `sendNetty(AsyncHttpPipeline, …)` |
| `sdk-async-virtualthreads` | the whole module, its `api/` dump, its `include`, its Kover entry |
| Keep rules | `sdk-core.pro`'s `AsyncHttpClient` rule; "`AsyncHttpClient`" in the transports' `.pro` comments, whose "`HttpClient`" (the SDK's transport SPI) becomes `HttpTransport` (SD-103) (`sdk-core.pro`'s `HttpClient`, `Request$RequestBuilder` and `Response$ResponseBuilder` rules are renamed with their classes, not deleted, SD-87) |
| Tests | the 22 files whose subject is deleted code (§2.3, `StubAsyncHttpClient` among them), the 16 whose subject this design deletes beyond the approved list (§2.3), the transports' async tests (19), `VirtualThreadsTest`, the three files §4.15 deletes and the two it merges (§2.3), and the methods of surviving files whose subject goes (`toByteBuffer`, `Futures.delay`, `interruptibleFuture`); each with its disposition list (§10.1) |

### 7.2 Moved and renamed (successor in the plugins package)

| Old (`http.pipeline[.steps]`) | New |
|---|---|
| `HttpPipeline`, `HttpPipelineBuilder` | `HttpPipeline` and its nested `HttpPipeline.Builder`, new classes (§6.4, SD-101) |
| `DefaultRedirectStep`, `HttpRedirectOptions`, `HttpRedirectPredicate`, `HttpRedirectCondition` | `Redirect`, `Redirect.Builder`, `RedirectPredicate`, `RedirectContext` |
| `DefaultRetryStep`, `HttpRetryOptions`, `HttpRetryConditionPredicate`, `HttpRetryDelayProvider`, `HttpRetryCondition`, `RetryPolicySupport`, `ServerOverrideRetryPredicate` | `Retry`, `Retry.Builder`, `RetryPredicate`, `RetryDelay`, `RetryContext`, internal `RetryStage`, `ServerOverrideRetryPredicate` |
| `BearerTokenAuthStep`, `KeyCredentialAuthStep` | `Auth` with `HttpBearerAuthenticator`, `ApiKeyAuthenticator` |
| `DefaultInstrumentationStep`, `InstrumentationEmitter`, `HttpInstrumentationOptions`, `HttpLogLevel`, `BodyPreview` | `Logging`, internal `LoggingStage`, `Logging.Builder`, `plugins.HttpLogLevel`, internal preview |
| `SetDateStep`, `ThrowOnHttpErrorStep` | `SetDate`, `ThrowOnHttpError` |
| `pipeline.step.IdempotencyKeyStep`, `pipeline.step.ClientIdentityStep` | `Idempotency`, `UserAgent` |
| `instrumentation.MdcSnapshot`, `http.request.LoggableRequestBody` | internal |
| `client.HttpClient` (transport SPI) | `client.HttpTransport` (SD-103) |
| `util.Clock`, `util.ProxyOptions`, `generics.Builder` | `config.Clock`, `client.ProxyOptions`, `org.dexpace.sdk.core.Builder` (SD-100) |
| `util.Futures`, `util.Closeables`, `generics.checkRequired`, `util.RetryUtils`, `util.ValueEquality`, `util.DateTimeRfc1123`, `util.SdkInfo`, `util.Uuids` | `internal.*`, the internal tier (SD-99) |
| `Request.RequestBuilder`, `Response.ResponseBuilder`, `ConfigurationBuilder` | `Request.Builder`, `Response.Builder`, `Configuration.Builder` (SD-101) |

### 7.3 Dangling-reference sweep

Measured at `a204323`, with `$re` the alternation of the first command below: 45 comment lines in 20 main source files
that survive name a deleted or ported type (`git grep -nwE "$re" a204323 -- 'sdk-*/src/main/**' ':!*/http/pipeline/**'
':!*/core/pipeline/**' ':!*/http/context/**' ':!*/client/AsyncHttpClient.kt' ':!sdk-async-virtualthreads/**' | grep -E
'^[^:]+:[^:]+:[0-9]+:\s*(\*|//|/\*)'`); lines per document (`git grep -cwE "$re" a204323 -- <file>`):
`docs/openai-java-deep-dive.md` 141, `docs/pipelines.md` 87, `docs/http.md` 59, `docs/architecture.md` 46,
`docs/implementation-plan.md` 22, `README.md` 20, `docs/product-spec.md` 20, `docs/refs-comparison.md` 19,
`docs/codegen/*` 19, `AUDIT.md` 11, `CLAUDE.md` 11, `.claude/skills` 23 lines in 8 files. A pathspec needs its trailing
`/**`: `-- 'sdk-*/src/main'` matches no file.

The sweep is done when, at the head,

```bash
git grep -nwE 'AsyncHttpClient|AsyncHttpPipeline|PipelineNext|HttpStep|StagedSteps|CallContext|ContextStore|DispatchContext|RequestContext|ExchangeContext|RecoveryChain|ResponseOutcome|RetryRecovery|RetrySettings|BackoffCalculator|RetryAfterParser|CrossOriginRedirectMarker|DefaultRetryStep|DefaultRedirectStep|KeyCredentialAuthStep|BearerTokenAuthStep|DefaultInstrumentationStep|HttpInstrumentationOptions|IdempotencyKeyStep|ClientIdentityStep|asAsyncVirtualThreads|toRequestContext' \
  -- . ':!docs/superpowers' ':!docs/refs-comparison.md' ':!docs/openai-java-deep-dive.md' ':!docs/implementation-plan.md' ':!AUDIT.md'
git grep -n 'sdk-async-virtualthreads' -- . ':!docs/superpowers' ':!docs/refs-comparison.md' ':!docs/openai-java-deep-dive.md' ':!docs/implementation-plan.md' ':!AUDIT.md'
git grep -nE 'org\.dexpace\.sdk\.core\.(util|generics)\b|\b(RequestBuilder|ResponseBuilder|ConfigurationBuilder|HttpPipelineBuilder|InstrumentationContext|TraceIdType|getGlobalConfiguration|setGlobalConfiguration)\b' \
  -- . ':!docs/superpowers' ':!docs/refs-comparison.md' ':!docs/openai-java-deep-dive.md' ':!docs/implementation-plan.md' ':!AUDIT.md'
git grep -nwE 'AsyncHttpPipelineBuilder|AsyncHttpStep|AsyncPipelineNext|PipelineCallState|AsyncPipelineCallState|InsertPosition|AsyncPipelineBridges|AsyncResponseHandlers|AuthStep|AsyncAuthStep|RedirectStep|RetryStep|AsyncRetryStep|InstrumentationStep|AsyncBearerTokenAuthStep|AsyncThrowOnHttpErrorStep|DefaultAsyncInstrumentationStep|DefaultAsyncRetryStep|ThrowOnHttpErrorStep|SetDateStep|HttpRetryOptions|HttpRetryConditionPredicate|HttpRetryDelayProvider|HttpRetryCondition|RetryPolicySupport|HttpRedirectOptions|HttpRedirectPredicate|HttpRedirectCondition|InstrumentationEmitter|BodyPreview|LoggableResponseBody|KeyCredential|NamedKeyCredential|BearerTokenProvider|NoopInstrumentationContext|interruptibleFuture|NonProxyHostSelector|ContentTypeResolver|completableFutureOf|asAsyncCoroutines|executeMono|executeNetty|readServerSentEventsAsFlux|VirtualThreadAsyncHttpClient|MdcAwareExecutor' \
  -- . ':!docs/superpowers' ':!docs/refs-comparison.md' ':!docs/openai-java-deep-dive.md' ':!docs/implementation-plan.md' ':!AUDIT.md'
git grep -nwE 'HttpTracer|HttpTracerFactory|NoopHttpTracer|NoopHttpTracerFactory|LongCounter|DoubleHistogram|NoopMeter|AuthDescriptor|AuthDescriptorResolver|AuthDescriptorTier|AuthRequirement|AuthResolution|AuthResolutionException|AuthScheme' \
  -- . ':!docs/superpowers' ':!docs/refs-comparison.md' ':!docs/openai-java-deep-dive.md' ':!docs/implementation-plan.md' ':!AUDIT.md'
```

print nothing, and each excluded historical document carries its revision line (SD-90). The fourth command holds the
other names §7.1 and §7.2 delete or rename: at `a204323`, outside the exclusions, `sdk-*/src` and the API dumps, its
pattern matches 113 lines in 18 files, 93 of them on no line the first three match,
`docs/codegen/service-method-tiers.md`'s `ThrowOnHttpErrorStep` and `HttpRedirectOptions` and `docs/io.md`'s
`LoggableResponseBody` among them, which no rewrite of §9.2 reaches. The fifth holds the names of SD-58, SD-60 and
SD-69, each name leaving it if its decision is refused. Deleted names that are also English words or OpenTelemetry's
own types (`Stage`, `Credential`, `Meter`, `TraceId`, `SpanId`, `TraceFlags`, `TraceState`) are in no command and are
read hit by hit, as `HttpClient` is below. SD-103's old name has no command that prints nothing, since `HttpClient`
also names the JDK's client, which `sdk-transport-jdkhttp` imports, and third-party clients in `docs/http.md`: at the
head, `git grep -nw HttpClient -- <the exclusions above> ':!*/api/*.api' |
grep -vE 'java\.net\.http|AsyncHttpClient'` is read hit by hit, and no line it prints names the SDK's transport SPI,
in a KDoc link (`[HttpClient]`) or a `.pro` comment included. The `CLAUDE.md` and `.claude/skills` part of the sweep
runs under SD-91's precondition, met on 2026-12-17 (#552's body). The skills lint holds backticked paths to the
tree and ids to the spec (`python3.14 .claude/skills/java-sdk-curating-skills/scripts/skills_lint.py`), but it reads an
Appendix D row (`| PIPE-29 | … |`) as a definition, so it passes the stale `PIPE-29` citations in
`java-sdk-checking-style/references/departures.md` and `java-sdk-designing-code/SKILL.md` once PIPE-29 is retired
(probed at `a204323`: with PIPE-29's definitions removed it reports both, and with such a row added, none). They and
the unbackticked `PIPE-33`, `REDIR-11`, `PIPE-13` and `CTX-19` citations (`design-rules.md`, `deciding-once.md`,
`docs/codegen/*`, `docs/architecture.md`, `LeakDetector.kt`) are found by a grep for every retired id (the
implementation plan, §5 step 4).

---

## 8. Public API and binary compatibility

The Breaking section of the pull request is derived from the dump diff (SD-93); this section is its plan.

### 8.1 Per module

| Module | Dump change | Binary | Source |
|---|---|---|---|
| `sdk-core` | Packages `http.context`, `pipeline*`, `http.pipeline.steps`, `instrumentation.metrics` gone; `http.pipeline` replaced; `client` gains `Sender`, `Call`, `TimedWait`, `TransportFailures`, `ProxyOptions`, loses `AsyncHttpClient*`; `HttpClient` is replaced by `HttpTransport`, whose abstract member is `execute(request, call)` (SD-103); `util` and `generics` dissolve into `internal`, `config`, `client` and the root package, and `Request`, `Response` and `Configuration` builders become nested `Builder`s (SD-99–SD-101); `InstrumentationContext` and the trace value classes go (SD-102); `Configuration`'s global slot and two keys go (SD-98); `RequestOptions` loses `tags`, gains fields; new `plugins`, `events` packages; 16 `$DefaultImpls` and 17 bridges gone; `MdcSnapshot`, `LoggableRequestBody` internal; `HttpPipeline` loses its `HttpClient` supertype and its builder becomes the nested `HttpPipeline.Builder` with no public constructor; `Paginator` and `AsyncPaginator` constructors take `Sender`; `Tracer` loses its companion and `startSpan$default`; the HTTP-tracer family goes (SD-58) | breaking | breaking (every `HttpClient { request -> … }` literal: 162 sites at base) |
| `sdk-io-okio3` | `OkioIoProvider.getUnderlying()` bridge line | compatible (probed: a caller of the removed bridge resolves to the interface default) | none |
| `sdk-transport-okhttp`, `sdk-transport-jdkhttp` | implement `HttpTransport` instead of `HttpClient` and `AsyncHttpClient` (SD-103); `execute(Request, RequestOptions)`, `executeAsync(Request[, RequestOptions])` gone; `execute(Request, Call)` and `canSend(URL)` (both), `executeAsync(Request, Call)` (JDK); builders lose `followRedirects`; the JDK builder and `create` gain `readTimeout` (SD-104); `Builder.proxy` takes the moved `client.ProxyOptions` and each builder the root-package `Builder` (SD-100) | breaking | breaking |
| `sdk-async-coroutines`, `-reactor`, `-netty` | every function replaced (§6.12) | breaking | breaking |
| `sdk-async-virtualthreads` | module removed | breaking | breaking |
| `sdk-serde-jackson` | none | — | — |

In the `sdk-core` row, the metrics package (SD-69), the HTTP-tracer family (SD-58) and `Configuration`'s global slot
(SD-98) go only once each is confirmed, as does the descriptor ladder (SD-60); §8.2 marks each so.

`@Throws` changes (source breaks for Java that the dump does not show): `HttpTransport.execute(Request)` keeps
`@Throws(IOException)`; `HttpPipeline.send` keeps it; every new SPI method that may fail declares it.

### 8.2 Breaking, binary and source (each entry: what a caller writes instead)

| Removed or changed | Write instead |
|---|---|
| `HttpClient` (the transport SPI, its abstract member `execute(request)`) | implement `HttpTransport.execute(request, call)` (SD-103); call `TransportFailures.checkBeforeSend(call)` first |
| `HttpClient.execute(request, options)` | `execute(request, call)`; options reach transports as `call.remaining()` |
| `AsyncHttpClient`, `asAsync`, `asBlocking`, `toAsync`, `toBlocking` | `Sender.sendAsync(request, options, executor)` |
| `AsyncHttpPipeline`, `AsyncHttpPipelineBuilder`, `handleWith` | `HttpPipeline.sendAsync`, `sendAsync(request, handler, …)` |
| `HttpPipeline.of`, `standard`, `httpClient`, `steps`, `execute`, `close` | `Sender.of`, `HttpPipeline.builder(t).build()`, `describe()`, `send`; nothing to close |
| `HttpPipeline` as an `HttpClient` (its supertype at `a204323`, so a pipeline nested as another pipeline's transport) | `pipeline.asTransport()` (SD-45) |
| `HttpPipelineBuilder.append/appendAll/prepend/prependAll/insertAfter/insertBefore/replace/remove<T>`, `throwOnHttpError()`, `appendStandardResilience()` | `install(plugin)`, `remove(id)`, hooks with `Order`; `install(ThrowOnHttpError.create())` |
| `HttpPipelineBuilder(HttpClient)`, `HttpPipelineBuilder(HttpPipeline)`, `HttpPipelineBuilder.from(HttpPipeline)` | `HttpPipeline.builder(transport)`, `pipeline.newBuilder()` (the constructor is internal) |
| `Paginator(HttpClient, Request, PaginationStrategy[, maxPages[, options]])` | `Paginator(sender, …)`: a pipeline, or `Sender.of(transport)` for a bare transport (SD-84) |
| `AsyncPaginator(AsyncHttpClient, …)`; `forEachAsync(consumer, executor)`, `collectAllAsync(executor)`, `forEachPageAsync(consumer, executor)` | `AsyncPaginator(sender, …, executor)` and the one-argument methods (SD-84, #406) |
| `HttpStep`, `Stage`, `PipelineNext` | `RequestHook`/`ResponseHook`/`FailureHook`/`Interceptor` at a `Position` |
| The recovery layer, `ResponseOutcome`, `RetryRecovery`, `RetrySettings`, `BackoffCalculator`, `RetryAfterParser` | `Retry` options; `onFailure` hooks; `RetryContext.retryAfter` |
| `http.context` types, `OperationParams.toRequestContext` | `Call`; `RequestOptions.operationName` |
| Each type §7.2 moves or renames (the `Default*Step`s, `*Options`, `*Condition`s and `*Predicate`s, and `HttpLogLevel`, `ServerOverrideRetryPredicate`, `SetDateStep`, `ThrowOnHttpErrorStep`, `BearerTokenAuthStep`, `KeyCredentialAuthStep`, `IdempotencyKeyStep`, `ClientIdentityStep`, which change package or name) | its successor in §7.2 |
| `RequestOptions.tags`, `Builder.tag(…)` | `attribute(AttributeKey, value)` |
| `KeyCredential`, `NamedKeyCredential`, `Credential`, `BearerTokenProvider` | `ApiKeyAuthenticator`, `TokenCredential`; a `KeyCredential.prefix` goes into the key, which is placed verbatim (`ApiKeyAuthenticator.header(scheme, HttpHeaderName.AUTHORIZATION, "SharedAccessKey $key")`, AUTH-26) |
| Descriptor ladder (if SD-60 is confirmed) | `SecurityRequirement` |
| `Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`, `HttpInstrumentationOptions.meter` (if SD-69 is confirmed) | a `Monitor` subscriber |
| `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer`, `NoopHttpTracerFactory`, `InstrumentationContext.httpTracerFactory` and its `NoopInstrumentationContext` override (if SD-58 is confirmed) | `CoreEvents` through `Monitor` |
| `MdcSnapshot`, `LoggableRequestBody`, `LoggableResponseBody` | propagators and `Logging` (no public replacement needed) |
| `X$DefaultImpls` classes (16) | call the interface method; Java never needed the shim |
| `Coroutines.execute(AsyncHttpClient, …)`, `send(AsyncHttpPipeline, …)`, `asAsyncCoroutines(HttpClient, scope)` | `sender.sendAwait(request, options, executor)` |
| `Coroutines.completableFutureOf(scope, context, block)` | kotlinx-coroutines' `scope.future(context) { … }` |
| `ReactorAdapters.executeMono(AsyncHttpClient, …)`, `sendMono(AsyncHttpPipeline, …)` | `sender.sendMono(request, options, executor)` |
| `ReactorAdapters.readServerSentEventsAsFlux(BufferedSource)` | `ServerSentEventReader(source).toFlux()`, or `sender.serverSentEvents(request)` for a call per subscription |
| `NettyAdapters.executeNetty(AsyncHttpClient, request[, options], loop)`, `sendNetty(AsyncHttpPipeline, …)` | `sender.sendNetty(request, loop, options, executor)` (the promise executor now precedes the options) |
| `asAsyncVirtualThreads`, `VirtualThreadAsyncHttpClient` | `builder.executor(Executors.newVirtualThreadPerTaskExecutor())` |
| Transport builders' `followRedirects` | none (the `Redirect` plugin owns redirects) |
| `HttpExceptionFactory.isErrorStatus(code)` | `status.isError` |
| `util.*`, `generics.*` (SD-99, SD-100) | `config.Clock`, `client.ProxyOptions`, `org.dexpace.sdk.core.Builder`; the helpers moved to `internal` carry no compatibility promise and need `@OptIn(InternalDexpaceApi::class)` |
| Members whose descriptors name a moved type though their source is unchanged: both transports' `Builder.proxy(ProxyOptions)` (`util` → `client`), the `build()` bridge and supertype of every builder implementing `generics.Builder` (→ the root package) | recompile; source changes only where it names the old package |
| `Request.RequestBuilder`, `Response.ResponseBuilder`, `ConfigurationBuilder` (SD-101), and with them the return descriptors of `Request.builder()`/`newBuilder()`, `Response.builder()`/`newBuilder()` and `Configuration.builder()`/`newBuilder()` | `Request.Builder`, `Response.Builder`, `Configuration.Builder`; a caller that never names the builder type only recompiles |
| `ProxyOptions`' positional constructors, `ClientLogger(KClass…)` (SD-101) | `ProxyOptions.builder()…build()`; `ClientLogger(X::class.java)` |
| `BearerToken`, `AuthenticateChallenge`, `AuthorizationHeader`, `CursorResult` as data classes (`copy`, `componentN`) (SD-101) | their constructors and properties |
| `Tristate.fold` and `JsonField.fold` taking Kotlin function types, `inline` (SD-101) | the same call with Java functional interfaces; Kotlin lambdas convert, but a non-local `return` inside one no longer compiles: return a value from the lambda instead |
| `readServerSentEvents(BufferedSource): Sequence` from Java source (now `@JvmSynthetic`, SD-101; a compiled Java caller still links, and the dump line stays, marked `synthetic`) | `readServerSentEventsAsIterable(source)` |
| `JdkHttpTransport.Companion.create$default` (SD-104 appends `readTimeout`; every Java arity keeps its meaning) | recompile Kotlin callers that omit an argument |
| `InstrumentationContext`, `TraceId`, `SpanId`, `TraceFlags`, `TraceState`, `TraceIdType`, `Span.context` (SD-102) | `Span.traceId`, `Span.spanId` (Strings); a `Span` implementer, Java included, adds both abstract members |
| `Configuration.MAX_RETRY_ATTEMPTS`, `LOG_LEVEL`; `getGlobalConfiguration`, `setGlobalConfiguration` (if SD-98's slot deletion is confirmed); `HttpRetryOptions.fromConfiguration(source)` | the caller's own key names with `RequestOptions.Builder.timeoutFrom`, `attemptTimeoutFrom`, `maxRetriesFrom`; the `dexpace.leak.detection` system property |
| `FileRequestBody.toByteBuffer()` (SD-106) | read the file directly (`FileChannel.map`) |
| `Tracer.startSpan(tracer, name)` (companion helper); `startSpan(name, attributes)`'s default argument (`startSpan$default`, which compiled Kotlin calls omitting `attributes` invoke) | `tracer.startSpan(name)`, the interface's default overload (SD-75) |

### 8.3 Behaviour breaks (no signature shows them)

| Behaviour | Before | After |
|---|---|---|
| `RequestOptions.timeout` | per attempt; OkHttp applied it to the whole exchange including the body, JDK to headers | whole call until the final response's headers; `attemptTimeout` per attempt until headers |
| Default plugins | `HttpPipelineBuilder` started empty | `HttpPipeline.builder(t)` installs Redirect and Retry |
| A pipeline nested as another's transport, sent per-call options | the options reached the inner pipeline's `send` (PIPE-26) | they do not (SEAM-11): the inner pipeline runs on its own defaults, with the outer call's deadline, cancellation and trust (SD-45) |
| An `SseStream` closed from another thread while its read blocks, over a response carrying no abort hook (one built directly, or returned by a third-party transport that registered none or was called on `Call.NONE`) | the close closed the source under the reader, ending the read and racing its buffer (#260) | the read ends when it returns (a byte, the end, the idle read timeout), then releases; a reference transport's response, or any from a transport that registered an abort hook on a non-empty call, ends at once (SD-83, SD-105, SSE-31) |
| Async redirects | the async pipeline followed none (REDIR-25) | every caller follows redirects |
| `cancel(false)` | did not interrupt | aborts the call, interrupting blocking code |
| `sendAsync` without an executor | — | throws `IllegalStateException` |
| Secrets on untrusted origins | only `Authorization`, `Cookie`, `Proxy-Authorization` stripped cross-origin | every registered secret header and query parameter, and userinfo, stripped |
| Origin of a host spelled with non-ASCII letters (`ıbm.example`, `bücher.example`) | same origin as its ASCII lookalike (`equals(ignoreCase = true)`); a call sent to it is stamped by Auth | no origin, as for any character outside RFC 3986's (SD-40): trusted only on its trust root's own scheme and authority, so a call to `https://bücher.example` is stamped there and its secrets are stripped on a hop to `ibm.example`'s lookalike or to any other spelling, `bücher.example:443` and its A-label included; a call whose trust root is its A-label (`xn--bcher-kva.example`, the host OkHttp connects to) trusts that origin as any other |
| A URL whose authority holds a character outside RFC 3986's (`https://evil.example\@api.example/`, which `URL` reads as host `api.example` on JDK 8, 11 and 17) | judged by `URL.host`; OkHttp connects to `evil.example` | no origin: untrusted unless its scheme and authority are the trust root's own, credentials stripped (SD-40); userinfo, with two `@` too, removed whole (SD-41), so the request reaches `api.example`; as a redirect or next-page link, the `\` one is unresolvable (`URI` refuses it: the 3xx returned, the walk ended, SD-59), and for a two-`@` one Redirect removes the userinfo first (REDIR-12) so its hop reaches `api.example` as its own, trusted URL, whereas the paginator judges its origin first (SD-44), sees no origin, drops `Authorization`, `Proxy-Authorization`, `Cookie` and the userinfo, and sends `api.example`'s URL (trusted for Auth and other registered secrets) |
| `trustOrigin` hosts on redirect | `Cookie` and `Proxy-Authorization` stripped cross-origin | kept (SD-46), so a caller-set `Proxy-Authorization` reaches such a host through OkHttp, directly or inside a tunnel (SD-31) |
| Paginator next page on another origin | the template's headers copied, Auth stamps it (#268) | `Authorization`, `Proxy-Authorization`, `Cookie` and userinfo dropped by the paginator; Auth skips it (SD-44) |
| `Logging.LEVEL` set by an interceptor's chain attribute | — | lowers the level only (SD-64) |
| Body-less POST with `Idempotency-Key` | not retried | retried |
| `Retry-After` beyond `maxWait` (60 s) or the deadline | waited (unbounded on the stage stack) | the response is returned at once |
| Call deadline (`timeout`) reached | surfaced as a retryable timeout | `DeadlineExceededException`, never retried; an `attemptTimeout` alone stays a retryable `NetworkException` (SD-21) |
| Response-body logging | drained up to 8 KiB before returning (stalled SSE); `response.body.preview` and `response.body.size` on the `http.response` record | recorded as the caller reads; both fields on a separate `http.response.body` record, written when the body ends or is closed (OBS-39) |
| `error.type` on a log record | the exception's simple class name (`NetworkException`) | its full class name, OpenTelemetry's convention |
| The WARN record of a failed refresh ahead of expiry | `http.auth.background_refresh_failed` | `http.auth.ahead_refresh_failed` |
| OkHttp async per-host limit (5) | applied | gone (OkHttp is called with `execute`) |
| Metrics | emitted by the instrumentation step | need a `Monitor` subscriber |
| The `http.retry` INFO record | one per retry | gone; subscribe a `Monitor` to `CoreEvents.RETRY_SCHEDULED` (RETRY-48) |
| Spans, with a tracer configured | one `http <method>` span per attempt, parented to whatever span was current, with no status code, ended as a success whatever the status (#262) | the same attempt spans, carrying `http.response.status_code` and ended as an error at a status of 400 or more, now children of one call span named `operationName` or `HTTP <method>`, whose parent is the span current where the call is sent (SD-62) |
| JDK BYO client following redirects | used verbatim | rejected at `create()` |
| OkHttp BYO client | used verbatim | derived with redirects, connection retries and the origin `authenticator` off |
| OkHttp's managed builder through an HTTPS proxy with credentials, the origin answering 407 inside the tunnel | re-sent to the origin with `Proxy-Authorization` carrying the proxy credentials (M17) | the 407 returned unanswered; the proxy's own 407 on `CONNECT` still answered (SD-31). A BYO client's `proxyAuthenticator` is asked as before (SD-31) |
| A proxy's `CONNECT` 407 that the JDK client does not answer | `NullPointerException` (M18) | the 407 returned as a response with an empty body (SD-31) |
| JDK transport, a URL `java.net.URI` rejects or reads with no host | checked `URISyntaxException` or `IllegalArgumentException` quoting the whole URL (M16) | `IllegalArgumentException` naming the reason and the redacted URL, no cause (SD-29) |
| A logged or emitted `http(s)` URL with no authority (`https:/u:secret@h/p`), and a scheme-relative header value with userinfo (`//u:secret@h/x`) | verbatim, the secret included (M19) | OBS-15's sentinel `[malformed url]`; the userinfo masked (SD-70) |
| Async auth challenge replay | replayed a one-shot body (#220) | declined; 401 returned |
| A 303 followed by a custom `shouldRedirect` with `follow303` false | re-sent with the original method and body (#246) | re-issued as a body-less GET |
| A query-only relative `Location` (`?page=2` on `/v1/items`), and a relative `Location` or `rel="next"` link whose resolved path keeps a dot segment (`/v1/../v2`, `../../../x`, `//<host>/a/../b`) | the `Location`'s last path segment dropped (`/v1/?page=2`); the dot segments sent as written on the JDK transport | resolved by RFC 3986 §5.2.2: `/v1/items?page=2`, and `/v2`, `/x` and `/b` on both transports (SD-59) |
| A `Location` or `rel="next"` link resolving to an empty host (`///h/p`, `////h/p`; `//` as a next link) | Redirect followed it to its base's origin, path `/h/p` or `//h/p`; the paginator sent `////h/p` there as written, and the others through OkHttp to the host their path names (`h`; `v1` for `//` on `/v1/items`), failing with `IllegalArgumentException` through the JDK transport | the 3xx returned unfollowed (REDIR-18); the stream ends (PAGE-19) (SD-59) |
| A `Location` or `rel="next"` link the transport cannot send: a host `java.net.URI` reads none of (`my_host`, `ıbm.example`, `ex%61mple.com`) through the JDK transport, an IPv6 zone identifier or a label over 63 characters through OkHttp, a port outside 1–65535 through either | `IllegalArgumentException` from the call, but for port 0 through the JDK transport, a `NetworkException` (connection refused) | the 3xx returned unfollowed (REDIR-18); the stream ends (PAGE-19) (SD-59, TRANSPORT-38); OkHttp follows the first three hosts as before |
| A `rel="next"` link `java.net.URI` rejects (`<not a url>`, PAGE-19's own input) | sent percent-encoded through OkHttp; `URISyntaxException` through the JDK transport | the stream ends (SD-59, PAGE-19) |
| Redirect's WARN record of an unresolvable `Location` (`/a b?api_key=<key>`) | the value raw, the key included | the value through `redactUrlValue` (SD-59, REDIR-28) |
| A 401 from an untrusted redirect target | the challenge hook ran (#244) | returned unchanged; no authenticator sees it |
| A transport failure on an interrupted thread: one that is not an `InterruptedIOException` (`ClosedByInterruptException`), OkHttp's `SocketTimeoutException`, and the `InterruptedException` OkHttp's connect throws | retryable `IOException` (#297) for the first two; the third escaped `execute`'s `@Throws(IOException)` as itself, the flag cleared | `InterruptedIOException` (the `SocketTimeoutException` itself), the flag set, never retried (SD-29, SD-30) |
| A pipeline's sync caller interrupted while a transport that ignores interrupts (OkHttp over HTTP/1.1) waits for headers | the response returned once the headers arrived, the flag still set (OkHttp probed, SD-30; `OkHttpTransport.execute` reads the flag only on a failure) | the response closed and `InterruptedIOException` thrown when they arrive, the flag kept (SD-33); a direct `transport.execute(request)` still returns it, since the pipeline makes the check |
| A retry predicate or delay provider that throws | sync: the predicate's exception wrapped in `IllegalStateException`; a throwing delay provider replaced by the default delay | propagates unchanged; the retryable response closed (SD-23) |
| A runtime exception declaring `Retryable` with `isRetryable` true, thrown by a step, the transport or a nested pipeline (an `HttpException` from its `ThrowOnHttpError`) | retried by `RetryRecovery`, which reads `Retryable` on any throwable; never by the stage stack (#249) | propagates after one attempt (SD-23, XCUT-6); an `IOException` declaring `Retryable` is judged by its flag (SD-55) |
| Negative `maxRetries` on the retry options | clamped to the default count | `Retry.Builder.build()` throws `IllegalArgumentException` (SD-54) |
| Negative `fixedDelay` on the retry options | accepted; the retry re-sent at once (a 503 then 200 → 200 after two sends) | `Retry.Builder.build()` throws `IllegalArgumentException` (SD-54); a negative `baseDelay` or `maxDelay` already threw, when `DefaultRetryStep` was constructed |
| `kotlin-reflect` on a consumer's runtime classpath | brought by `sdk-core` (`implementation`, so runtime scope in its POM) | not brought (SD-100); a consumer that uses it declares it |
| A second subscriber to `ServerSentEventReader.toFlux()` | read the same reader (interleaved, or completed at once after the first finished; the KDoc forbade sharing) | `IllegalStateException` (SD-82) |
| `AsyncPaginator` with no executor | walked, and the consumer run, inline on the transport's completion thread | `IllegalStateException` at the walk's start unless the constructor or the sender supplies an executor; the consumer runs on that executor (SD-84) |
| JDK transport, a response body silent for longer than 10 s | the read blocked until the server spoke or closed (#221) | the read fails with a retryable `NetworkException`; `readTimeout(Duration.ZERO)` restores no bound (SD-104) |
| Leak detection turned on through `Configuration.setGlobalConfiguration` | honoured | the slot is gone (if SD-98's deletion is confirmed); the environment variable or the `dexpace.leak.detection` system property turns it on |
| A body source returning `0` for a positive read in `throwOnError`, `ResponseHandler.empty()`, `HttpException.bodySnapshot()` | the loop spun forever (#476) | `IOException` naming the contract violation (SD-107) |

---

## 9. Spec and docs impact

### 9.1 `docs/product-spec.md`

At `a204323` the index holds 664 rows (`grep -cE '^\| [A-Z]+-[0-9]+ \|' docs/product-spec.md`) across 19 prefixes; the
prefixes `PLUG`, `CALL`, `TRUST` and `EVT` are free (`grep -cE "\b$p-[0-9]+\b"` → 0 each). The spec ledger gives a
verdict on every row of SEAM, CTX, PIPE, RECOV, RETRY, REDIR, AUTH, TRANSPORT, ASYNC and XCUT, every other row of the
sections its header's second selection names, and every row elsewhere that names a redesigned mechanism or that this
design cites. After resolving the contradictions as §4 decides (Appendix A.3's rows, which the ledger's §4.1 groups
by mechanism, and the others it lists), it keeps, amends, deletes or moves each row (RECOV-32 and RECOV-33 move into
§8.2) and adds the new ids below. The ledger's §5 derives the number of rows, of each verdict and of new ids by the
commands it states; this document keeps none of those counts, so an edit to the ledger cannot leave one stale here.

| New ids | Section |
|---|---|
| PIPE-41…61 | §8.1 pipeline runtime, front doors, fast paths, ownership (PIPE-51…54), dispatch (PIPE-58), misuse (PIPE-60, 61) |
| PLUG-1…17 | §8.2 plugins and ordering |
| CALL-1…18 | §7 "The call" (replaces the execution context model) |
| TRUST-1…10 | §10.2 "Trusted origins and the secret check" |
| AUTH-39…45, RETRY-46…50, REDIR-29…31 | §11, §9, §10 |
| OBS-44…46, BODY-38…41, SSE-42, PAGE-37 | §15, §6.5–6.6, §13, §12 |
| TRANSPORT-31…38, ASYNC-23…26 | §17 (TRANSPORT-37: the JDK transport's body read timeout, SD-104; TRANSPORT-38: `canSend`, SD-29), §18 |
| EVT-1…14 | new §15.11 "Events and Monitor" |
| NFR-18…20 | §20 |

Each section's fate (rewritten, replaced, amended in place, or new) and the ids it gains and loses are the spec
ledger's §1.1; its §1.2 and §1.3 give the prose and glossary replacements, and its "How the ledger is applied" the
appendices: Appendix B gains checklists for CALL, PLUG, TRUST and EVT, Appendix C its rows and the derived count, and a
new Appendix D lists the retired requirements. #338's rows are decided as SD-89 says; its other rows stay open.

### 9.2 Other documents

| Document | Change |
|---|---|
| `docs/pipelines.md` | rewritten whole |
| `docs/architecture.md` | Module Structure, Context System, Pipeline Architecture, Client Interface, Pagination, Instrumentation, Data Flow, Zero Dependencies wording, Toolchain module list, Cancellation, Lifecycle (the JDK transport's body-read watchdog thread ends when idle, not in `close()`, SD-104, beside the leak detector's reaper as the SDK's own threads), Leak Detection, File Inventory |
| `docs/http.md` | Context System deleted; the `HttpClient` interface section rewritten for `HttpTransport`; `HttpExceptionFactory` wiring; Operation Input Projection |
| `docs/http-body-logging-and-concurrency.md` | response logging (record as read), request logging (unwrapped replayable bodies), per-concurrency-model guidance, virtual-threads mention |
| `README.md` | quick start, modules, transports, sync and async pipelines, adapters, virtual threads, body logging, auth (Digest no longer advertised, #464), errors, timeout override, pagination, leak caveat and how to turn leak detection on without the global slot (SD-98), package map |
| `docs/codegen/*` | services hold a `Sender`; `operationName` into `RequestOptions` |
| `docs/io.md` | the zero-copy paragraph (SD-106) |
| `CLAUDE.md`, `.claude/skills/*` | SD-91 |
| Historical documents | one revision line each (SD-90) |

### 9.3 Verdicts in `docs/` this design overturns

| Document and place | Verdict at base | Now |
|---|---|---|
| `docs/pipelines.md` "Async Dispatch" | `cancel(false)` does not interrupt the worker | every external completion of the future aborts the call (SD-27) |
| `docs/pipelines.md` "Step Ordering and Dependencies" | no automatic dependency resolution or topological sorting | `requires` and Kahn ordering in `build()` (SD-35, SD-38) |
| `docs/pipelines.md` "Why ordered stages, not nested decorators" (written for closed #77) | stages over nesting; the cost is the `next.copy()` re-drive contract | interceptors nest and `proceed` is re-callable; "exactly one" survives as runtime-owned slots; inspection moves to `describe()` |
| `docs/pipelines.md` "Retry" eligibility | a body-less POST is never re-sent | re-sent when it carries the idempotency header (SD-55) |
| `docs/refs-comparison.md` "Pipeline / Middleware" | "No `chain.proceed(...)` looping" | re-callable `Chain.proceed` (#443) |
| `docs/refs-comparison.md` "Where We Already Lead" item 6 | eager-buffer-then-peek response logging | record as read (#448) |
| `docs/openai-java-deep-dive.md` executive summary item 5, appendix §3 | per-call options "never on the transport SPI"; keep single-method transports | the transport takes `Call` and reads `remaining()` |
| `docs/openai-java-deep-dive.md` §5 | a process-wide daemon retry scheduler "validates our design" | no default scheduler; waits block without one (SD-21) |
| `docs/http-body-logging-and-concurrency.md` "Why bound the capture rather than always drain?" | drain a bounded prefix eagerly | observe reads; read-ahead only opt-in (SD-63) |
| `docs/architecture.md` "Cancellation" | coroutine callers get cancellation "for free" through interrupts | cancellation reaches the call through the future (SD-27, SD-80); the claim is removed |
| Styleguide kotlin-jvm 1.10 | `all-compatibility` for published libraries | `-jvm-default=no-compatibility` (SD-74), argued in the PR body and recorded as a rule in `java-sdk-checking-style/references/departures.md` |

---

## 10. Test strategy

### 10.1 Deleted, ported, replaced

A deleted test file is not a deleted behaviour: most of the files §2.3 counts as "subject is deleted" hold behaviours
the redesign keeps (async retry cancellation, the bearer cache, the recovery layer's failure routing). So every test
file the pull request deletes, ports or rewrites, in every module, gets a **disposition list**: each method annotated
`@Test` or `@ParameterizedTest` in it at `a204323`, by name, marked *row* (the successor test or table row
holding the same input and outcome), *changed* (the decision that changes the outcome and the outcome the successor
now asserts), or *dropped* (the decision that deletes the behaviour's subject). The list sits in the successor file's
header, or, for a file with no successor, in the deleting slice's commit body and the pull request's Test plan. The
review diffs each old file's names against its list (`LC_ALL=C comm -23` over the sorted sets) and plants each *row*
behaviour's defect in its successor (§10.6).

| Tests at base (§2.3) | Fate |
|---|---|
| The 22 files whose subject is deleted (6,995 lines), including `IdempotencyKeyStepTest`, `ClientIdentityStepTest`, `RetryAfterParserTest`, `BackoffCalculatorTest` and `RetrySettingsTest`, whose logic is ported | files deleted in S9; behaviours carried as the table below says |
| `RetryStepTest`, `DefaultAsyncRetryStepTest`, `RetryRecoveryTest` and the retry-math tests | replaced by table-driven `RetryTest` and `RetryAfterTest`, every row run on the sync driver and the async driver |
| `RedirectStepTest`, `AuthStepTest`, `BearerTokenAuthStepTest`, `InstrumentationStepTest`, `HttpPipelineTest`, `StandardResilienceTest` | replaced by `RedirectTest`, `AuthTest`, `LoggingTest`, `EngineTest` (table-driven), every row on both drivers |
| `SetDateStepTest`, `ThrowOnHttpErrorStepTest`, `IdempotencyKeyStepTest`, `ClientIdentityStepTest`, options builder tests | ported, on both drivers |
| `LoggableResponseBodyTest`; the descriptor-ladder and credential tests; the tracer and metrics tests | deleted with their subjects (SD-63, SD-60, SD-61, SD-58, SD-69); dispositions as for the 22 |
| `AsyncPaginatorTest`, `LeakDetectionEndToEndTest`, `OperationParamsTest`, `HttpClientCloseTest`, `PaginatorOptionsTest`, and the nine pagination test files that build a `Paginator` over an `HttpClient` (§2.3) | rewritten onto `Sender` and SPI v2; `PaginatorCloseTest` keeps its close counts on every failure path |
| `FakeHttpClient` (test fixture) | rewritten for SPI v2 as `FakeHttpTransport` |
| `ManualScheduler`, `FixedClock` (test fixtures) | kept and changed: `ManualScheduler` is single-threaded at base ("Not thread-safe: tests run on a single thread", its KDoc), while the engine schedules from executor threads, so it takes a `ReentrantLock`, implements `ScheduledFuture.cancel` (removing the task, #247) and advances a coupled `FixedClock` to each task's due time when it runs it, so deadline and backoff rows run with no real wait |
| Transport suites | native tests kept; the 19 async-path tests get dispositions (below); the JDK transport's `TransportFailuresTest` moves to core with `TransportFailures` |
| Adapter suites, `VirtualThreadsTest` | rewritten; each runs the plugin contract on its route (§10.2); `VirtualThreadsTest` dropped with the module (SD-85) |
| The two byte-identical `RequestAdapterDroppedHeaderLoggingTest` files | one `OutboundHeaderPolicyTest` in `sdk-core` (SD-105), with dispositions; `ProxyOptions.toProxySelector()` gets new tests, since neither transport's `NonProxyHostSelector` has one at `a204323` (SD-105) |
| `AnnotationsKtTest`, `TraceIdTypeTest`, `NoopInstrumentationContextTest` (`InstrumentationContextTracerTest` tests only `httpTracerFactory`, so it goes with the tracer tests above, SD-58); `FileRequestBodyTest`'s nine `toByteBuffer` cases; `FuturesTest`'s four `delay` and two `interruptibleFuture` cases | deleted with their subjects (SD-100, SD-102, SD-106, SD-107, SD-14), dispositions as for the 22 |
| Every test that installs a configuration through the global slot at `a204323`: `ConfigurationTest`'s slot and `MAX_RETRY_ATTEMPTS`/`LOG_LEVEL` rows, `LeakDetectorTest`, `LeakDetectionEndToEndTest` (through `LeakTesting.withGlobalConfiguration`), `ProxyOptionsTest`'s `fromEnvironment` rows, and both transports' `proxyFromEnvironment*` tests (`git grep -lE 'GlobalConfiguration' -- '*/src/test/**'`) | *changed* by SD-98, as its *Test* says: hermetic rows call `ProxyOptions.fromConfiguration` and `LeakDetector`'s internal resolution with a hermetic `Configuration`; the keys' and the slot's own rows *dropped* |
| Tests in `util`, `generics` and every test naming a renamed builder or moved type | moved and updated with SD-99–SD-101, no behaviour change |

Behaviours of deleted files that survive, and the successor that must fail when each breaks (the ported files' own
scenarios are held by their dispositions):

| Deleted test (behaviour) | Successor |
|---|---|
| `DefaultAsyncRetryStepTest` "delay is scheduled not slept" | `RetryTest` async rows with `ManualScheduler`: after the 503 the future is pending, one task is queued, the transport saw one request |
| `DefaultAsyncRetryStepTest` "a synchronous scheduler rejection completes the future exceptionally" | `RetryTest`: `schedule` throws `RejectedExecutionException` → the future completes with it, the 503 is closed (SD-26's rejection rule, applied to the scheduler) |
| `DefaultAsyncRetryStepTest` "a long zero-delay retry sequence does not overflow the stack" | `EngineTest`: `maxRetries(10_000)`, zero delay, a transport whose stage completes inline, on every driver → no `StackOverflowError` |
| `DefaultAsyncRetryStepTest` "a response delivered after the caller cancelled the future is closed" | `EngineTest` completion/cancel race (SD-25 (3)) |
| `FuturesTest` "interruptibleFuture closes a Closeable value that loses the completion race", "interruptibleFuture delivers a Closeable value without closing it on the normal path" | `SenderTest`'s default-`sendAsync` rows over a decorating `Sender` (SD-14's task future replaces `interruptibleFuture`, §7.1): a `Response` the task returns after the future was completed is closed exactly once, and one returned before is delivered unclosed |
| `DefaultAsyncRetryStepTest` "a retryable response whose close throws does not strand the retry", "retries on a real multi-threaded scheduler complete without stranding" | `RetryTest` "close throws" row on both drivers; one `RetryTest` row on a real `ScheduledThreadPoolExecutor`, bounded by the failsafe |
| `DefaultAsyncRetryStepTest`/`RetryStepTest` "a throwing shouldRetry predicate …", `RetryStepTest` "delayFromCondition override that throws falls back to default delay" | *changed* by SD-23: the predicate's or `RetryDelay`'s exception propagates unchanged, not wrapped and not replaced by the default delay; the retryable response is closed |
| `RetryStepTest` "negative maxRetries is clamped to the default retry count" | *changed* by SD-54: `Retry.builder().maxRetries(-1).build()` throws `IllegalArgumentException` |
| `RetryStepTest` "interrupt during sleep preserves the current attempt's exception as suppressed" | `RetryTest` interrupt-in-backoff row: `InterruptedIOException`, flag restored, each failed attempt's exception suppressed on it |
| `RetryRecoveryTest` "reused RetryRecovery exhausts the full attempt budget on each call" | `RetryTest`: one pipeline, two sequential calls, each gets `maxRetries + 1` attempts (PLUG-11: no per-call state in the plugin) |
| `RetryRecoveryTest` attempt-header rows (closed #44) | `RetryTest` `attemptHeader` rows: stamped per attempt on a copy, the template request unchanged |
| `RetryRecoveryTest` "totalTimeout exceeded mid-retry propagates the last failure" | `RetryTest` deadline rows: delay ≥ the call deadline's remaining time (equal included) → no wait, last response returned or last failure rethrown; delay < it with an `attemptTimeout` shorter than the delay → waits and re-sends (SD-21) |
| `RetryDefaultsReconciliationTest`, `RetryRecoveryTest` 408 rows | `RetryTest` status axis (408, 429, 500, 501, 502, 503, 504, 505, 200, 404) and a defaults row reading SD-54's values from `Retry.builder().build()` |
| `ResponseRecoveryChainTest` (a request step, response step or transport failure reaches recovery; a throwing step closes the response in hand; recovery steps fold in order) | `FailureHookTest` (§6.4): PLUG-16's fold per raiser, with close counts |
| `ThrowOnHttpErrorRecoveryTest` "the mapped failure is Retryable …", "error body stays readable … after the pipeline closes the response" | `ThrowOnHttpError` port: a mapped 503 has `isRetryable`; the exception's body preview is readable after the response is closed |
| `AsyncHttpClientTest`, `AsyncHttpPipelineTest` `cancel(true)`/`cancel(false)` rows; blocking bridge "honours interruption" | `EngineTest` cancellation and sync-interrupt rows; `cancel(false)` *changed* by SD-27 (now aborts) |
| `AsyncHttpPipelineTest` "synchronous Exception thrown by a step becomes a failed future", "sync transport throw inside an empty pipeline becomes a failed future" | `EngineTest`: a hook or transport throwing on the engine thread fails the future; `sendAsync` throws on the caller's thread only for SD-14's executor check |
| `AsyncHttpPipelineTest` "next copy lets a step drive the downstream chain twice" | `ChainTest` re-proceed rows |
| `AsyncResponseHandlersTest` (handler applied; response closed even when the handler does not; unwrapped cause; handler `IOException`) | `SenderTest` (§6.1) `sendAsync(request, handler, …)` rows |
| `AsyncBearerTokenAuthStepTest` (background refresh failure logged once across joiners; already-expired token; non-HTTPS rejected before any fetch) | `AuthTest` bearer rows on the async driver |
| `AsyncInstrumentationStepTest` (unknown-length body, trace id from MDC under the span, synchronous throw → failed future, POST body event) | `LoggingTest` rows on both drivers; its metrics rows *dropped* (SD-69) |
| `LoggableResponseBodyTest` (close-once on every path, zero-read source fails fast, concurrent `source()`, over-cap replay) | *changed* by SD-63 to record-as-read: close-once, zero-read and concurrent rows move to `ObservedResponseBody`'s test; over-cap replay to the `peek` rows (BODY-24, opt-in read-ahead) |
| Context tests (call keys unique per call; bounded store) | `CallTest`: `id` distinct across 64 concurrent calls (CALL-2); the store rows *dropped* (no store) |
| `StagedStepsTest` and the builder rows of `HttpPipelineTest`/`AsyncHttpPipelineTest` (stage order, one pillar per stage) | *dropped* with stages (SD-24); one slot per kind is held by `InstallScopeTest` (slot configuration is internal) |
| OkHttp and JDK async-path tests | `executeAsyncDeliversAdaptationFailureThroughFuture` and `executeAsyncRoutesSynchronousDispatchThrowThroughFuture` → contract "adaptation or dispatch fails synchronously" row; `perCallTimeoutFiresOnSlowResponseAsync` → contract header-delay row; `asyncCancellationPropagates` → contract cancel row; `asyncResponseThatLosesTheRaceIsClosed` → `EngineTest` race; `executeAsyncFromAnInterruptedThreadSendsASmallBody` → contract interrupted-thread row; the rest re-run on `execute(request, call)` |

No ported test carries a code-prefixed marker (#479's rule for new tests).

### 10.2 Plugin contract (`HttpPluginContract`)

A JUnit 5 abstract class a plugin's test suite subclasses, providing the plugin and a scripted scenario; every case runs
on each path the subclass enables: blocking, executor (a pool and a direct `Runnable::run` executor), virtual thread,
and in the adapter modules coroutine, Reactor and Netty. The virtual-thread path runs only in the kit's `testOnJdk21`
task (JDK 21 launcher, `-Djdk.tracePinnedThreads=full`); on the default JDK 8 `test` task it is skipped by
`assumeTrue`, so a JDK 8 run says nothing about it. Who subclasses it in this pull request: the kit's self-tests, once
per built-in plugin (Redirect, Retry, Auth with each built-in authenticator, Logging at each level, Idempotency,
UserAgent, SetDate, ThrowOnHttpError, Monitor); `sdk-shrink-test`, once, for its sample third-party plugin (SD-87),
through a test source set the module gains for it (it has only `src/main` at `a204323`), with the kit as a test
dependency and its `test` task on the module's JDK 11 toolchain, which its `check` runs beside `r8Run`; each adapter's
suite once, on its route.

| Case | How it observes a breach |
|---|---|
| installs and builds alone and with every built-in | `build()` returns; `describe()` lists the plugin |
| replacing by id keeps position | `describe()`'s (position, event) lists before and after |
| derived pipeline shares state and re-runs `install()` | an install counter on the plugin instance; one state object reached from both pipelines |
| concurrent calls leave no cross-call state | 64 calls released together by a `CyclicBarrier`, each carrying a distinct marker header; every request the transport records and every response delivered carries its own call's marker, and the plugin's per-call output matches its call |
| cancellation mid-hook, mid-interceptor, mid-wait | the contract's probe handler blocks on a latch to hold the phase, then the test cancels; the future reports cancellation, the transport's abort hook ran, every response closed |
| re-send through `proceed` twice | the transport records two requests; the first response is closed |
| context visible in every handler on an executor thread | a test propagator's value read in each handler |
| no thread left running by the plugin | the scenario, `build()` included, runs on the blocking path with the scripted transport from a thread in a fresh `ThreadGroup` (a thread inherits its creator's group by default); afterwards the group holds no live thread but the runner. A thread that ends before the scenario does escapes this case (no JDK hook reports a thread's creation), so the case is named for what it observes |
| every response closed | close-counting bodies, each closed exactly once on every path (`LeakDetector` is not an assertion: its reports wait for a garbage collection, "which can be late or never", its KDoc) |
| no secret reaches an untrusted origin | the plugin's own secrets registered; the scripted transport records the request sent to an untrusted origin |
| no monitor held across a park on a virtual thread | `testOnJdk21` captures `System.out` for the whole task run (a JUnit launcher-session listener) and fails on any pinned-thread trace. JDK 21.0.13 prints the trace to the `System.out` current at the time, prints nothing for a monitor released before any park, and prints each pinning stack once per JVM (§B.9), so the check reaches only a monitor held across a park, and a capture scoped to one test would miss a site an earlier test pinned. The listener skips a trace whose stack names the kit's own known-bad pinning sample (below), whose self-test asserts instead that the capture holds that trace, so the sample neither fails the task nor passes unseen |

A plugin that emits without `isObserved` is no contract case: `emit` delivers only to sinks that observe the event
(SD-70), so the unguarded call costs a payload allocation that no sink, and so no case, can see.

The contract must be able to fail: the kit's self-tests include one known-bad sample plugin for each case a plugin's own
code can break (a hook storing the last request in a field, a plugin starting a thread in `install()`, an interceptor
discarding the response it got without closing it, a hook adding a header named in the plugin's declared secrets
without registering it, a hook sleeping inside `synchronized`, a plugin calling `trustOrigin` in `install()`), and each
is asserted to fail exactly the case written for it. The other cases (replacement keeps position, derived pipelines
re-run `install()`, `proceed` twice, context in every handler, cancellation mid-phase) hold runtime properties that a
plugin's code does not decide; their plants are the runtime's (§10.6).

### 10.3 Transport conformance (`HttpTransportContract`, `mockwebserver3`)

Each case runs on both transports' managed builders and, where it applies, a BYO client, and asserts what the server
recorded (`requestCount`, the `RecordedRequest`) besides the result. Wire timeouts run on the real clock, so each
timing row asserts a lower bound and a bound far from it (the server's hold), never a tight upper margin; every wait
is bounded by the module's failsafe. The JDK transport's `≥ 16` cancel branch (SD-32) runs only on a JDK that takes it,
so `sdk-transport-jdkhttp` gains a `testOnJdk21` `Test` task (JDK 21 launcher, wired into `check`, the M11 mechanism)
filtered to its contract subclass; the rest of its suite on JDK 21 stays #503's. On JDK 21 the managed JDK transport's
`close()` calls `HttpClient.shutdown()`, not `close()`, which waits for open response bodies (#242, TRANSPORT-16).

| Case | Assertion |
|---|---|
| Headers held 10 s, call `timeout` 500 ms | `DeadlineExceededException`; elapsed ≥ 500 ms and < 10 s (without the bound the 200 arrives at 10 s and the row fails) |
| Headers at once, then 6 body bytes one per 600 ms; `timeout` 1 s | the body reads fully, no exception: the bound ends at headers (M1, M2) |
| `attemptTimeout` 300 ms, `timeout` 30 s, headers held 10 s | `NetworkException` with `isRetryable`, not `DeadlineExceededException` |
| `remaining() ≤ 0` before send (a `FixedClock` past the deadline) | `DeadlineExceededException`, server `requestCount == 0` |
| A pipeline with Redirect; the server answers `/v1/items?page=1` with 302 `Location: ?page=2`, that with 302 `Location: /v1/../v2`, and that with 302 `Location: ../../x` | the server records, as the request target (`RecordedRequest.target`; its `url` removes dot segments itself), `/v1/items?page=2`, then `/v2`, then `/x` (REDIR-14, SD-59; at `a204323` it recorded `/v1/?page=2`, and `/v1/../v2` and `/../../x` on the JDK transport) |
| `remaining()` positive at `checkBeforeSend` and zero when the watchdog is armed (a clock that reaches the deadline on its first read after `checkBeforeSend`); headers held 10 s | the call ends with `DeadlineExceededException` well before 10 s; the plant "arm the `AsyncTimeout` with `remaining()` unrounded" waits the full 10 s (Okio reads 0 as no timeout, SD-30) |
| Cancel while awaiting headers (`execute` by `onAbort` from another thread, on OkHttp and on the JDK transport in `testOnJdk21`, where its `get()` then throws `CancellationException`, which SD-32 classifies; on JDK 11–15 the JDK hook cannot cancel an incomplete exchange, and `execute` ends on the interrupt the engine's cancel delivers with it, SD-27; and, separately, by interrupting its thread; `executeAsync` by `onAbort`); the server holds its headers 1 s, then streams a body larger than the socket buffers | `InterruptedIOException`, never `NetworkException`, the interrupt flag still set in the interrupt case; the abort is seen at the wire as the server's write failing with an `IOException` within the failsafe (OkHttp on any JDK; the JDK transport in `testOnJdk21`). On OkHttp an interrupt takes effect only when the held headers arrive, where the engine closes the response (SD-30, SD-33). On JDK 11 the exchange runs on, the late response arrives and the transport closes it, seen the same way; without that close the server's write blocks once the buffers fill and never fails, so the row fails at the failsafe |
| Interrupt during a `FileRequestBody` upload | `InterruptedIOException`, flag kept, one attempt (#297) |
| A thread interrupted before `execute`, with no pooled connection (OkHttp's connect throws `InterruptedException`, SD-30) | `InterruptedIOException`, the flag set |
| 302 from the server | returned as is, `requestCount == 1` (managed and BYO) |
| `canSend`, then `execute`, on `ftp://example.invalid/`, `http://my_host.invalid:<port>/`, `http://ex%61mple.invalid:<port>/`, `http://bücher.invalid:<port>/`, `http://[fe80::1%25lo]:<port>/`, a `.invalid` host with a 64-character label and `http://localhost:65536/` (RFC 6761's `.invalid`, so no lookup reaches a real host) | `canSend` is `false` exactly for the URLs `execute` refuses with `IllegalArgumentException`: the `ftp:` URL, the first three hosts and the port on the JDK transport, the `ftp:` URL and the last three on OkHttp, the others reaching the network (TRANSPORT-38; `execute` splits them so at `a204323`, probed) |
| Connection closed by the server after reading the request, before any response byte, on a connection a first request (answered 200) left pooled | OkHttp: a GET and a POST each reach the server once (the derived client's `retryOnConnectionFailure(false)`; with it on, `RetryAndFollowUpInterceptor.recover` re-sends a request whose body is not one-shot after a failure that is not an `InterruptedIOException`, so the plant "leave it on" makes two). The pooled connection is what makes the plant show: OkHttp 5.0.0 re-sends only over a reused connection, so on a fresh one each request reached the server once with the setting on or off, and on a pooled one twice with it on (answered 200) and once with it off (probed at `a204323`, §B.19). JDK: a POST reaches the server once and a GET twice, because `java.net.http` re-sends an idempotent request once in this case and no client setting turns it off (§B.10); the row pins both counts, so a change in the JDK shows |
| JDK BYO client with redirects | `create()` throws `IllegalArgumentException` |
| OkHttp BYO client whose `authenticator` adds `Authorization: Basic …`; the server answers 401 with `WWW-Authenticate: Basic` | the 401 is returned, `requestCount == 1`, no recorded request carries `Authorization` (SD-31) |
| OkHttp through a `mockwebserver3` HTTPS proxy (`inTunnel()`) with proxy credentials, through the managed builder; the origin answers 407 with `Proxy-Authenticate: Basic` inside the tunnel, to a `GET` and, separately, to a `CONNECT` sent through the tunnel | the 407 is returned; the `CONNECT` carries `Proxy-Authorization`, no in-tunnel request does, and the server records no second in-tunnel request (SD-31, TRANSPORT-30, M17). Through a BYO client whose `proxyAuthenticator` answers every 407, the origin's 407 is answered and the re-sent request carries the credential, the hazard `create(client)`'s KDoc names, pinned so a change in OkHttp shows (SD-31). Through the JDK transport's managed builder with the same options, no in-tunnel request carries `Proxy-Authorization`, and the client's one re-send returns the 200 (M17) |
| A caller-set `Proxy-Authorization: Bearer …` (a scheme the JDK's default `disabledSchemes` does not filter), no proxy credentials configured, through each transport's managed builder and a BYO client: a direct `http` and a direct `https` request; an `http` request through a `mockwebserver3` plain proxy; an `https` request through a `mockwebserver3` HTTPS proxy (`inTunnel()`) | the in-tunnel request and a direct request carry it on OkHttp and not on the JDK transport, the `CONNECT` carries it on the JDK transport and not on OkHttp, and the plain proxy's request carries it on both (SD-31, TRANSPORT-30, §1.4), pinned so a change in either client shows (M17) |
| A `mockwebserver3` HTTPS proxy answering every `CONNECT` with 407 `Proxy-Authenticate: Basic`, through OkHttp's managed builder with and without proxy credentials, the JDK transport's without them, and a BYO JDK client without an authenticator (inputs no setting of `jdk.http.auth.tunneling.disabledSchemes` changes) | the JDK transport returns a 407 response with an empty body and the proxy's `Proxy-Authenticate`; OkHttp throws a `NetworkException`; neither throws anything else (SD-31, M18) |
| OkHttp's managed builder with proxy credentials: an `http` request through a `mockwebserver3` proxy (no tunnel) that answers 407 with `Proxy-Authenticate: Basic`, then 200 | the 200 is returned and the proxy's second request carries `Proxy-Authorization` (SD-31's second arm, TRANSPORT-30: a 407 from the proxy itself is answered; `a204323` answers it so, probed, §B.19) |
| JDK client with an `authenticator()` (BYO answering every request; BYO answering only `PROXY`; the managed builder with proxy credentials and the server's host as a non-proxy host); a request carrying `Authorization: Bearer …`; the server answers 401 with `WWW-Authenticate: Basic`, then 200 | pins M18 on the JDK 11 `test` task and in `testOnJdk21`, so a JDK change shows: the first re-sends with `Authorization: Basic` and returns the 200 (the hazard the KDoc names), the other two fail with a `NetworkException`; on JDK 21 the server's first request carries no `Authorization`, on JDK 11 the caller's (SD-31; 17.0.21 behaves as 21.0.13, M18, and no task runs JDK 17) |
| A URL `java.net.URL` accepts and `java.net.URI` rejects (`?q=a b`), one with two `@`, each with `&api_key=planted`, and one with no authority whose path OkHttp reads as userinfo (`http:/u:planted@localhost:<port>/p`) | OkHttp sends each (`requestCount` 1 per URL; the last with no `planted` on the wire, SD-41); the JDK transport throws `IllegalArgumentException`, `requestCount == 0`; no message in either transport's cause chain holds `planted` (SD-29, M16) |
| A request carrying a `Host` header naming another host (TRANSPORT-11) | the recorded request's `Host` is the URL's authority, so a header cannot steer a request to another virtual host behind the trusted one |
| `executeAsync` | non-null only on the JDK transport; its stage completes on a JDK thread, never on the caller's |
| Six concurrent calls to one host whose server answers only once all six have arrived (#276) | all six complete: OkHttp is called only through `execute`, which its dispatcher does not limit per host (SD-30, M5); at `a204323` its async path holds the sixth in the dispatcher queue |
| Adaptation or dispatch fails synchronously (a `CONNECT` request; a native client whose `sendAsync` throws) | `execute` throws it on the calling thread; `executeAsync` returns an already-failed stage and never throws (the mechanism #134 fixed for one site, swept to both members of both transports) |
| `executeAsync` called on a thread whose interrupt flag is set (1 KiB and 10,000-byte bodies, replayable and one-shot) | the body reaches the server whole and the flag is still set afterwards |
| Classification table of SD-29 | each input maps to its output, including each pair two rules match: a `SocketTimeoutException` raised on an interrupted thread, an OkHttp `InterruptedIOException("timeout")` on a thread that is not interrupted, and a call aborted by its deadline (SD-27 aborts it) → `DeadlineExceededException`, not `InterruptedIOException` |
| Headers at once, then the body stalls 3 s; read timeout 1 s (SD-104) | a retryable `NetworkException` with a `SocketTimeoutException` cause, the interrupt flag clear; elapsed ≥ 1 s and < 3 s |
| Same stall, read timeout zero | the read is still blocked at 2 s, then completes when the server writes |
| Headers at once, then three 10-byte bursts 600 ms apart, then a 3 s stall; read timeout 1 s (SD-104) | all 30 bytes read, then a retryable `NetworkException`; elapsed after the last burst ≥ 1 s and < 3 s (each burst's read waits on the network, so the per-stream task is armed and cancelled several times before the stall it must cut) |
| A body-less POST, PUT and PATCH (TRANSPORT-26, SD-105) | each recorded request carries an empty body and `Content-Length: 0` |
| A request with an explicit `Content-Type` and a body of another media type (TRANSPORT-10, SD-105) | the recorded `Content-Type` is the explicit one |
| `ProxyOptions` naming server P as the proxy and the test server's host as a non-proxy host (SD-105, #392) | a request to the test server reaches it directly and P records none; a request to an unresolvable `.example` host reaches P in absolute form. Neither transport's selector has a test of its own at `a204323` (`git grep -n NonProxyHostSelector -- '*/src/test/**'` prints nothing) |
| An SSE response the server writes at once and in full; a second thread closes its `SseStream` while the reading thread is inside a read; 20 runs (#260, SD-83) | the reader ends with no exception but the close's, no event is corrupted, the response is closed exactly once. On the JDK transport this case also runs in `testOnJdk21`; its close fires the same abort handle on every JDK (SD-32: the body stream's close) |
| The body stalled after the first SSE event; a second thread closes the `SseStream` 300 ms into the blocked read (SD-83, SD-32), once over a pipeline with a slot and once over a direct `execute(request)` (SD-105) | the read ends with the cancellation well before the server's next write, the response closed once |

### 10.4 No thread held (NFR-19)

`sendAsync` through `JdkHttpTransport` with one `onRequest` and one `onResponse` hook, the engine executor a pool
wrapped to count running tasks, and a `ManualScheduler` as the scheduler. The test holds each phase open itself
instead of sampling a clock. The server answers 503 with `Retry-After: 1`; once the scheduler holds the backoff task,
the test waits (bounded by the failsafe) for the running-task count to reach 0 and asserts it stays 0 over 200 ms, then
runs the backoff task. The server's dispatcher holds the second response's headers on a latch; once the server has
recorded the second request, the test again waits for 0 and asserts it holds, then releases the latch, and the call
completes with 200. Each phase has a plant that must fail it: "await the stage with `join()` on the engine thread"
holds a task through the header phase, and "schedule the backoff, then block the engine thread on its
`ScheduledFuture.get()`" holds one through the backoff phase while the scheduler holds the task; with either, the count
never reaches 0 and the bounded wait fails. A plant that sleeps the backoff on the engine thread instead never hands
the scheduler a task, so the wait for that task fails first, at the failsafe. Because every assertion
is taken while the test holds a phase open, a thread held only during a phase cannot slip between samples.

### 10.5 Security and folded-issue tests

The security suite is #514's table, one parameterised test crossing three axes, run through `send` and `sendAsync`
against `mockwebserver3` servers A (the trust root) and B, asserting on each `RecordedRequest`:

- **carriers:** each built-in `Authenticator` (`ApiKeyAuthenticator.header`, `.query`, `.cookie`,
  `HttpBasicAuthenticator`, `HttpBearerAuthenticator`), an authenticator whose `onChallenge` re-stamps, a hook-added
  `secretHeader` and `secretQueryParameter` (also in another case and percent-encoded, SD-41), URL userinfo, and
  caller-set `Authorization`, `Cookie` and `Proxy-Authorization`. The
  test fails when a class implementing `Authenticator` in `sdk-core/src/main` is missing from the carrier list (the
  list is checked against the tree, not maintained beside it);
- **re-aiming paths:** 301, 302, 303 (`follow303`), 307 and 308; a 401 challenge whose replay targets B; a 401 from B
  after a hop; a paginator `rel="next"`; a CALL interceptor that `proceed`s with B's URL; an ATTEMPT hook that rewrites
  the URL to B; an authenticator that rewrites the URL to B; the outer redirect of a nested `asTransport()` pipeline,
  directly and through a delegating transport that passes `call`; a side request redirected to B;
- **targets:** same origin; same origin spelled with upper-case scheme and host and the explicit default port (trusted:
  SD-40 normalises them); another host; another port on A's host; `https` to `http` on A's host and on B with
  `allowSchemeDowngrade`; `http` to `http` across hosts; a `[::1]` literal; the M13 lookalikes of A's host (`ıbm`,
  `İbm`, a trailing dot: untrusted, a `FakeHttpTransport` recording them since no server answers those names); M15's
  `https://B\@A/` (on the JDK 8 `test` task, since 21.0.13's `URL` rejects it) and a two-`@` userinfo on A: each has
  no origin and loses its userinfo whole, so B receives nothing; where the check meets it as written the request
  reaches A carrying nothing registered, while Redirect and the paginator send no request for the `\` one (`URI`
  refuses it, SD-59); for the two-`@` one, Redirect removes the userinfo first (REDIR-12), so its hop reaches the check
  as A's own URL, trusted, whereas the paginator judges its origin first (SD-44), sees no origin, drops the built-in
  secret headers and userinfo, and sends A's own URL (trusted for Auth and other registered secrets); a chain
  A → B → A (credentials re-applied on the return to A, never sent to B).

The expected outcome of every cell follows from one rule, so the test computes it rather than listing it: a request to a
trusted origin carries what the caller, Auth and the handlers put on it, on any scheme (TRUST-4, save the built-in
headers the paginator dropped on an origin-less link above); one to an untrusted
origin carries none of the registered secrets (headers or query parameters) and no userinfo, keeps its non-secret
headers, raises `SecretStripped` when something was removed, and is never challenged-and-replayed, no authenticator
member being called for it (SD-43, the one guard for what an authenticator writes without registering it); `http` to
a trusted origin for which Auth selects an authenticator throws before any send (SD-43); a side request whose own
origin is untrusted and that carries a secret throws before any send (SD-52); a redirect or next-page target SD-59
calls unresolvable is not sent;
URL userinfo reaches no origin's wire whatever its trust (no transport sends it, SD-41), nor does
`Proxy-Authorization` through the JDK transport (M17), so for them a cell reads `SecretStripped`, which names them for
an untrusted target only, while OkHttp sends a trusted origin the caller-set `Proxy-Authorization` on these direct
routes, as any carrier (SD-31);
and no exception a cell ends with holds a planted secret value or userinfo in its message or any cause's (SD-29), nor
does any captured log line, event payload or recorded span attribute (SD-64, SD-70). The named rows below are the
cells the issues found, kept as named tests so a reader finds each issue's reproduction.

| Gap | Test (both `send` and `sendAsync`, `mockwebserver3` A and B) |
|---|---|
| #228 custom-header key on redirect | A answers 301/302/303/307/308 to B; Auth with `ApiKeyAuthenticator.header("k", X-Api-Key, …)`: B sees no `X-Api-Key`; same with an ATTEMPT hook adding `X-Api-Key` and `secretHeader(X-Api-Key)`; `trustOrigin(B)` keeps it |
| Query-placed key | `ApiKeyAuthenticator.query`: B's request URL has no key; a hook adding a `secretQueryParameter` to every attempt: stripped for B |
| Paginator next page (#268) | page 1 on A links `rel="next"` to B: B gets no `Authorization` and keeps the template's `Accept`, the walk continues (PAGE-23, PAGE-37); a `file:` link ends the stream |
| Nested `asTransport()` | outer Redirect follows A → B; the inner pipeline's Auth does not stamp B |
| Side pipeline | a token request redirected cross-origin loses its `Authorization`; a hook copying the call's request (or `response.request`) into `call.send` to B throws, B sees no request (SD-52) |
| Native redirect bypass | an OkHttp BYO client built with defaults: a 302 is returned to the SDK, not followed; one whose `authenticator` answers Basic: B's 401 after a hop is returned, B sees no `Authorization` (SD-31) |
| Lookalike host (M13) | A is `https://ibm.example`; a 302 to `https://ıbm.example` is followed (a `FakeHttpTransport` records it, its `canSend` taking it as OkHttp's does): no credential, `SecretStripped` raised (SD-40, SD-43) |
| Authority split by `\` (M15) | page 1 on A links `rel="next"` to `https://<B>\@<A>/p2`, through a `Paginator` over a pipeline with `ApiKeyAuthenticator.header` and the OkHttp transport, on the JDK 8 `test` task: B receives no request and the walk ends after page 1, `java.net.URI` refusing the link (SD-59, PAGE-19); `a204323` delivers `X-Api-Key` to B |
| Paginator over a lambda `Sender` | template with `Authorization`, next link to B: B's request has none (SD-44); a next link to B with a two-`@` userinfo (`https://u@x:S3CR3T@<B>/p2`): no recorded request holds `S3CR3T`; a next link `https://é@<A>/p2` (no origin, SD-40): the request the lambda receives carries no `Authorization` (the paginator's own strip, which nothing behind a lambda backs); on the JDK 8 `test` task, a next link `https://<B>\@<A>/p2` ends the walk, the lambda receiving no request for it (SD-59) |
| Plaintext (closed #9, AUTH-28, REDIR-15) | with `allowSchemeDowngrade(true)`, the `https://a` → `http://b` hop is forwarded credential-free; with the default, the hop fails with `IllegalStateException` and B sees no request; a call to `http://a` with Auth throws before any send |
| Challenge replay to another origin (#244) | `onChallenge` returning a request to B is not replayed; one returning it over `http` to an origin `trustOrigin` names → `IllegalStateException`, the 401 closed, no second request (SD-56) |
| 303 after a POST (#246) | `shouldRedirect = { true }`, `follow303` false: the next hop is a body-less GET; a 307 after a POST with a one-shot body and POST allowed: `IllegalStateException`, the 307 closed, one request (REDIR-6) |
| Plugin widening trust | a plugin calling `trustOrigin` in `install()` fails `build()`; one keeping its install scope and calling `trustOrigin` after `install()` returns, from a thread it started, gets `IllegalStateException` and the application's next `build()` does not trust the host (SD-35) |
| Challenge on an untrusted hop (#244's scenario) | A redirects to `http://B` (downgrade allowed), B answers 401 with `WWW-Authenticate`: no authenticator's `onChallenge` is called, the 401 is returned, B saw one request with no credential |
| `trustOrigin` keeps cookies (SD-46) | `trustOrigin(B)`; A redirects to B: B receives the caller-set `Cookie`, and no `SecretStripped` names the caller-set `Proxy-Authorization`, which B then receives through OkHttp (SD-31; the JDK transport sends it to no origin, §10.3's caller-set row, since `sdk-core`'s tests cannot reach that Java 11 module); a caller-set `Authorization` is still removed by Redirect on every hop (REDIR-7) |
| Paginator over the empty pipeline | `Paginator(Sender.of(transport), …)` with a template carrying `Authorization`, next link to B: B gets none (the fast paths stand down under an anchor, SD-18) |

**The URL corpus.** SD-40's origin function, SD-41's userinfo function and `UrlRedactor` (SD-70) read a URL as
`java.net.URL` does, while the transports reach what OkHttp's `HttpUrl` and `java.net.URI` read, and findings on that
gap recurred (M13, M15, M19, #230, #313, #515); so one generated test, `sdk-core`'s `UrlCorpusTest`, holds the three
functions to both parsers instead of a row per finding. The test builds its spellings from two sources: RFC 3986
§3.2's authority grammar (each `unreserved` and `sub-delims` character, `:`, `@` and a `pct-encoded` triplet in a trust
root's userinfo, host and port; each host form, IPv4, IPv6, IPv6 with an RFC 6874 zone id, IPvFuture and empty; each
port form, absent, empty, the scheme's default, the other scheme's, a leading zero, a sign, another and one out of
range), and every hostile class found so far (each character outside that grammar, `\`, space, tab, `"`, `<`, `>`,
`^`, `` ` ``, `{`, `|`, `}` and U+00E9, in each position and as a `B\@A` prefix; U+0130, U+0131, U+017F and U+212A for
the ASCII letters they fold to, and `ß` for `ss`; `%40` in userinfo and host; two `@`; no `//` after the scheme,
`https:h/p`, `https:/u:p@h/p` and `https:///u:p@h/p`; trailing dots; upper-case schemes and hosts; `?@` and `#@`
endings). Each spelling is resolved against seven trust roots (M15's six and `https://strasse.kiosk.example/`) by the
one function Redirect and the paginator resolve a link with (SD-59), and carries its own token as the password, a
non-allow-listed query value, a registered secret query parameter, a `;` pair behind `api-version` and a fragment
`key=value`; `redactUrlValue` also gets it as written, scheme-relative and with the scheme `wss`, so a spelling `URL`
refuses still meets (c). Every row asserts: (a) when SD-40 calls it same-origin as a root, OkHttp
(`toHttpUrlOrNull()` of `toExternalForm()`) and `URI` (read as SD-29's adapter reads it) each refuse it or reach the
root's scheme, host and port as they read the root; (b) when `URL` reads an authority, the row after SD-41's strip gives
OkHttp an empty username and password and `URI` no userinfo; (c) no token that OkHttp, `URI` or `URL` reads outside the
path (as userinfo, a query value the allow-list does not keep, or a fragment value; a relative value read once resolved
against the root) appears in `redact`'s or `redactUrlValue`'s output, and neither throws; (d) when `URL` reads an
authority and OkHttp accepts the row, OkHttp reads the redacted text as the scheme, host, port and path it reads from
the row after SD-41's strip, so a log line names where the request went (OBS-14; #515 asks the path). It runs on the
JDK 8 `test` task and in `sdk-core`'s `testOnJdk21`, whose filter gains it, since `URL` takes a `\` userinfo on JDK 8,
11 and 17 and refuses it on 21 (M15); OkHttp joins `sdk-core`'s test dependencies only, its parser being the oracle.
A prototype holding the rules as SD-40, SD-41 and SD-70 state them failed no row (M15), and §10.6's plants are its
control, each failing the rows named there.
It replaces `OriginTest`'s hostile spellings and the generated set #515 asks of `UrlRedactorTest`, and closes #515.

Each issue the pull request closes as fixed or moot has a reproduction that fails at `a204323`, run in a throwaway
worktree against the API that exists there, and a successor test with the same input that passes at the head; the
Test plan quotes both results. A moot issue's code is deleted, so its successor shows the redesigned path handles the
input, not that the old code was fixed; a moot issue whose input the head cannot express, its whole API deleted with
no successor (#292, #294 and #325), closes on the deletion, which the PR body names. The rows marked "probed" were run
at `a204323` for this design (§B.19); the others restate their issue's scenario and are run in the build.

| Issue | Input, and what `a204323` does | Successor test (both drivers unless noted) |
|---|---|---|
| #228 | `DefaultRedirectStep` + `KeyCredentialAuthStep` with `X-Api-Key`; A 302 → B: B receives `X-Api-Key` (probed: `X-Api-Key=secret` on B's request; the same on the M13 lookalike `ıbm.example`) | §10.5 #228 row |
| #268 | `Paginator` over a pipeline with `Authorization`; next link to B: B receives it; a `file:` link throws `IllegalArgumentException` from the transport (probed: B's request carried the template's `Authorization`; the `file:` link aborted the walk instead of ending it) | §10.5 paginator rows |
| #244 | `DefaultRedirectStep(allowSchemeDowngrade)` + a `KeyCredentialAuthStep` subclass answering challenges; A 302 → `http://B`, B answers 401 `Basic` (probed: the hook ran once and B received the replay with its credential) | §10.5 untrusted-hop challenge row |
| #246 | `shouldRedirect = { true }`, `follow303` false, a POST answered 303 (probed: the next hop was `POST` with the body) | §10.5 303 row |
| #218 | `AsyncHttpPipeline.standard`: a 302 is returned unfollowed | every `RedirectTest` row on the async driver |
| #220 | async auth step, challenge replacement with a one-shot body: the 401 is closed and a body-consumed `IOException` surfaces (probed: two requests reached the transport, the 401's body was closed once, and the future failed with the one-shot body's "writeTo was already called" error) | `AuthTest` challenge × one-shot body row: one request, the 401 returned open and readable |
| #222 | `DefaultRetryStep`, a transport throwing one `IOException` instance every attempt: `IllegalArgumentException: Self-suppression not permitted` | `RetryTest` same-instance row: that `IOException` surfaces, nothing suppressed on itself |
| #223 | `RetryRecovery` exhausted: the surfaced failure carries no suppressed trail | `RetryTest` trail row: each earlier attempt's failure suppressed in order, the surfaced one excluded; success drops the trail |
| #235 | `AsyncHttpPipelineBuilder(okHttp).throwOnHttpError()`, `cancel(true)`: the OkHttp call completes and its response is never closed (probed with `mockwebserver3`: after the cancel the call ran to completion and its connection stayed in use, the pool holding 1 connection and 0 idle, where closing the response instead leaves 1 and 1; over a fake transport the cancel never reached the transport's future and the late response was closed 0 times) | `EngineTest` cancel rows with ThrowOnHttpError, Auth and Logging installed: the server's write fails (§10.3's wire observation), the late response is closed, the span ended |
| #247 | `DefaultAsyncRetryStep`, 429 `Retry-After: 86400`, then cancel: the scheduled task stays queued (probed with default options on a `ScheduledThreadPoolExecutor` at its default policy: after `cancel(true)` the queue still held the backoff task, live, with 86,399 s to run) | `RetryTest` async: cancel during backoff → `ManualScheduler` holds no task, its `ScheduledFuture` cancelled |
| #324 | `toFlux()` subscribed twice reads one source from two subscribers; `request(n)` from `parallel()` reads on that thread | `ReactorTest`: second `toFlux()` subscriber gets `IllegalStateException`; `serverSentEvents(…)` twice makes two requests; reads observed on a `boundedElastic` thread |
| #230 | `UrlRedactor.redact(URL("https://bob@corp.com:S3CR3T@api.example/v1/items"))` returns its input, `S3CR3T` included, and so does `redactUrlValue("//u:S3CR3T@h.example/x")`, the issue's second path (M19; probed, JDK 8u514) | `UrlRedactorTest` with both inputs: no `S3CR3T`, and `api.example` named; §10.5's URL corpus (#515), scheme-relative values and `http(s)` URLs with no authority among its rows: no output holds a planted secret, and a two-`@` URL keeps its host (its (d), OBS-14); `EventsTest` and `LoggingTest` rows with a two-`@` userinfo in every URL field and log line (SD-70) |
| #313 | `UrlRedactor.redact(URL("https://h/p?api-version=1;sig=S3CR3T"))` keeps `S3CR3T` (M19; probed on `https://api.example/x`, which it returned verbatim) | `UrlRedactorTest` with the same input: `api-version=***`; the URL corpus's `;` pair behind `api-version` |

The other constraint issues of §1.3 each have a named test and reproduction in the issue ledger; the Proof cells it
marks probed were run at `a204323` (§B.19), each failing as its cell says, and the rest restate their issue's scenario.

The bugs closed by the #552 work of §4.15, each with the reproduction it fails on at `a204323` and its successor:

| Issue | Input, and what `a204323` does | Successor test |
|---|---|---|
| #221 | JDK transport, headers at once, body stalled 3 s: the read blocks until the server writes (probed on JDK 11.0.33 with a 1 s call `timeout`: the read returned all 10 bytes at 3,114 ms, no exception) | §10.3 read-timeout rows (SD-104) |
| #264 | a Java class implementing `InstrumentationContext` cannot override `getTraceId-…`; `TraceId.NOOP` unreachable from Java | the Java `Tracer`/`Span` implementation of SD-102, checked with `javap` |
| #291 | `Configuration.getDuration("k", d)` with `k=200000000000000d` throws `ArithmeticException` | `ConfigurationTest` row returning `d` (SD-98) |
| #476 | #476's `ZeroReadBodyLoopTest`: all four tests time out after 2 s (probed at `a204323`) | its first three tests plus `buffered` and `peek`, each ending within the module's failsafe; the fourth, a spin inside the Okio adapter, is #323's (SD-107) |
| #234 (moot, high) | `asAsyncCoroutines`: one transport failure cancels the caller's scope | `CoroutinesTest`: a failed `sendAwait`, caught by its caller, leaves the scope active, and the next `sendAwait` in it succeeds |
| #238 (moot, high) | `RetryRecovery` retries skip the request chain: the retried attempt has no `Authorization` and no idempotency key | `RetryTest` on both drivers: the second attempt carries the authenticator's header and the first attempt's `Idempotency-Key` |

### 10.6 Mutations each critical test must catch

Each plant is made in a throwaway worktree, one per verdict, read in the failing test's output
(`.claude/skills/java-sdk-verifying-changes/references/mutation.md`) and listed in the pull request's Test plan;
scheduled detectors run ≥ 10 times.

| Rule | Plant | Test that must fail |
|---|---|---|
| Secret check strips untrusted | invert the trusted test | §10.5 #228 rows |
| Redirect hop from its own input | build the hop from `response.request` | §10.5 query and ATTEMPT-hook rows |
| A relative `Location` resolves against Redirect's own input (SD-42, REDIR-14) | resolve it against the URL the transport was sent | `RedirectTest` SD-42 deciding-input row: the second request reaches the server as `/v2/v2/y` |
| A relative `Location` resolves by RFC 3986 where `URL(base, ref)` follows RFC 2396 (SD-59) | resolve it with `URL(base, ref)` alone; separately, resolve the paginator's link as `a204323` does (its query-only case, else `URL(base, ref)`); separately, remove dot segments from an absolute path only | `RedirectTest`'s `?page=2` row: `/v1/?page=2`; its `/v1/../v2` row: `/v1/../v2` handed to the transport (first plant); the paginator's dot-segment row (§6.10): `/v1/../v2?page=2` (second); `RedirectTest`'s `../../../x` and `//<host>/a/./b/../c` rows: `/../../x` and `/a/./b/../c` (third) |
| A target `java.net.URI` or `URL(base, ref)` refuses, with an empty host or a port out of range, or that the transport refuses, is unresolvable (SD-59) | accept every target `URL(base, ref)` takes, in Redirect and the paginator in turn; separately, let `URL(base, ref)`'s `MalformedURLException` out; separately, drop the empty-host clause; separately, drop the port clause; separately, skip `canSend`, in Redirect and the paginator in turn; separately, refuse a target `java.net.URI` reads no host from; separately, refuse only a port above 65535 | `RedirectTest`'s `::not a url::` row: followed (first plant); the paginator's `<not a url>` row (§6.10): a page sent (second); `RedirectTest`'s `http://h:x/p` row and the paginator's `<http://h:x/p2>` row: the exception thrown (third); its `///h/p` row and the paginator's `<///h/p>` row: followed, a page sent (fourth; `java.net.URI` takes `https:///h/p`); its port-65536 row and the paginator's: followed, a page sent (fifth); its `my_host` row through a transport whose `canSend` refuses it: followed (sixth); the paginator's such row: a page sent (seventh); `RedirectTest`'s `my_host` row through one whose `canSend` takes it: returned unfollowed (eighth); its port-0 row: followed (ninth) |
| Redirect logs an unresolvable `Location` redacted (SD-59, REDIR-28) | log the value raw, as `a204323` does | `RedirectTest`'s `/a b` and `///h/p` rows: the WARN record holds `SECRET` |
| Paginator anchor | anchor = each page's own origin | §10.5 #268 row |
| Paginator drops the built-in secret headers itself | rely on the anchor alone | §10.5 paginator-over-a-lambda-`Sender` row |
| The paginator strips userinfo and judges origins through SD-40's and SD-41's functions | read the next page's userinfo from `URL.userInfo`; separately, compare its origin by `URL.host` | §10.5 paginator-over-a-lambda-`Sender` row: the two-`@` link's password reaches B (first plant); the `é@` link's request carries `Authorization` (second) |
| Lookalike hosts have no origin (SD-40) | drop the authority scan and fold hosts with `equals(ignoreCase = true)`; separately, drop it and fold through `IDN.toASCII` (with the scan kept, either fold is an equivalent mutant: the scan refuses every non-ASCII authority first, so the fold meets only ASCII, M15) | `UrlCorpusTest` (a): the U+0130 and U+0131 rows and §10.5's lookalike row (first plant), the `ß` row (second) |
| No origin for an authority outside RFC 3986 | compare `URL.host` without the authority scan; separately, drop both the empty-host clause and the `@` count (`URL` reads an empty host for two `@` from JDK 8u121 on, M15, so on the JDKs CI runs either clause alone decides a parsed one, #592) | `UrlCorpusTest` (a): the `\` rows on the JDK 8 `test` task (none in `testOnJdk21`, whose `URL` refuses them); §10.5's `https://B\@A/` target on the ATTEMPT-hook path (the key reaches B; Redirect and the paginator refuse it first, SD-59) (first plant); `OriginTest`'s two-`@` trust-root row, judged trusted (second; no corpus row has a trust root with an empty host) |
| A trust root's own scheme and authority are trusted whatever the authority holds (SD-40) | drop the identity comparison; separately, compare identical authorities without the scheme | `OriginTest`'s `https://bücher.example/` row against itself, judged untrusted (first plant); its `http://bücher.example/` row, judged trusted (second) |
| Userinfo is the authority up to its last `@` | read it from `URL.userInfo`, in SD-41's function; separately, in `UrlRedactor` | `SecretCheckTest` two-`@` row and `UrlCorpusTest` (b) two-`@` rows (first plant); `UrlCorpusTest` (c) two-`@` rows (second) |
| `UrlRedactor` returns OBS-15's sentinel for an `http(s)` URL with no authority, and only for one | rebuild it from `URL`'s parts, its path verbatim; separately, return the sentinel for an empty `URL.host` | `UrlCorpusTest` (c) no-authority rows and §10.3's no-authority URL row, the JDK transport's message (first plant); `UrlCorpusTest` (d) two-`@` rows (second) |
| `redactUrlValue` reads a scheme-relative value as the `https` URL it denotes (OBS-16) | mask only an absolute value's userinfo; separately, mask a scheme-relative value's authority as written | `UrlCorpusTest` (c) scheme-relative rows (first plant); its `///u:…` rows (second) |
| An event's URL-valued header passes `redactUrlValue` | copy allow-listed values verbatim | `EventsTest` `Location` row |
| `UrlRedactor` redacts an allow-listed value holding `;` | split pairs on `&` alone | `UrlCorpusTest` (c) `;` tokens |
| `UrlRedactor` keeps the path (OBS-14) | write `/` for every path | `UrlCorpusTest` (d) |
| Secret query names matched decoded and case-insensitively | match names exactly | `SecretCheckTest` SD-41 deciding input |
| Logs and events compare secret query names as the check does (SD-41's one function) | in `UrlRedactor`, match registered names exactly while the allow-list keeps the shared comparison (a plant in the shared function changes both sides and proves nothing) | `LoggingTest` and `EventsTest` variant-spelling rows, which allow-list `api_key`: `API_KEY`'s and `api%5Fkey`'s values appear verbatim |
| The check judges its own input's origin | judge Auth's input | §10.5 authenticator-rewrites-the-URL cells |
| Install scope | guard by an "inside `install()`" flag; separately, remove the guard | §10.5 plugin-widening row (the call after `install()` returns) |
| Side calls inherit the parent's trust | trust the side request's own origin | `SidePipelineTest` copied-request rows |
| Side Logging cap | apply the cap to the plugin's level only | `SidePipelineTest` `Logging.LEVEL` row |
| The side Redirect re-sends no body to an untrusted origin (SD-52 (3)) | give side calls the main pipeline's Redirect policy | `SidePipelineTest` token-POST 307 row: the untrusted host records the POST and its body |
| Chain attribute only lowers the level | let it raise | `LoggingTest` SD-64 deciding input |
| Event headers default-deny | redact registry names only | `EventsTest` `Set-Cookie` row |
| OkHttp BYO origin authenticator off | keep it | §10.3 BYO-authenticator row: two requests, the second with the credential |
| OkHttp proxy credentials answer only the proxy | answer every 407 in the managed builder; separately, answer a `CONNECT`'s 407 whatever its TLS handshake | §10.3 in-tunnel 407 row: the server records a second in-tunnel request, carrying the proxy credentials, after the `GET` (first plant) and after the in-tunnel `CONNECT` (second) (M17) |
| A proxy forwarding without a tunnel is still answered (SD-31's second arm) | answer only a `CONNECT`'s 407 in the managed builder | §10.3 plain-`http` proxy row: the 407 is returned and the proxy records one request |
| A caller's `Proxy-Authorization` and `proxyAuthenticator` reach OkHttp unaltered (SD-31) | remove the header from a request whose route tunnels, in a network interceptor; separately, wrap a BYO client's `proxyAuthenticator` in the managed builder's check | §10.3 caller-set `Proxy-Authorization` row: the in-tunnel request lacks it (first plant); §10.3 in-tunnel 407 row: the BYO client's authenticator is not asked about the origin's 407 (second) |
| A null JDK response body is an empty one (SD-31) | read `HttpResponse.body()` as non-null in the response adapter | §10.3 `CONNECT` 407 row: `NullPointerException` |
| A transport failure quotes no URL | let the JDK transport throw its native `URISyntaxException` | §10.3 `?q=a b` row: the message holds `planted` |
| A transport's `canSend` answers what its `execute` refuses (TRANSPORT-38) | return `true`, in each transport in turn; separately, drop the JDK transport's port check; separately, drop its scheme check | §10.3 `canSend` row: `true` for the JDK transport's `ftp:` URL and first three hosts (first plant) and OkHttp's `ftp:` URL and last three (second), for the JDK's port (third), and for the JDK's `ftp:` URL (fourth) |
| Nested trust | inner trusts the received request | §10.5 nested row |
| Trust before HTTPS | swap the two checks | closed #9 row |
| Auth judges trust through SD-40's one function (SD-43) | in Auth alone, compare hosts with `equals(ignoreCase = true)` (the secret check, left correct, still strips what a built-in authenticator stamps, so only the authenticator's call shows the plant) | §10.5 lookalike targets: an authenticator member is called |
| Retry-safety, method arm / replayable arm / header arm | drop each arm in turn | `RetryTest` deciding inputs of SD-55 |
| Flags before classification | classify by type only | contract "cancel while awaiting headers" on OkHttp (M4 shape) |
| OkHttp's connect `InterruptedException` is classified (SD-30) | catch only `IOException` around `okCall.execute()` | contract interrupted-before-`execute` row on OkHttp: the raw `InterruptedException`, the flag clear |
| Leaf resumes once | remove the CAS | completion vs cancel race test: each run is 1,000 races aligned by a `CyclicBarrier`, asserting every `Response` closed exactly once or delivered unclosed; killed in each of 10 runs |
| Dispatch rule | resume inline on the completing thread | dispatch thread-name test, pool and virtual-thread rows (a direct executor runs a resumption where it is handed over, SD-26) |
| Close before backoff | close after the wait | `RetryTest` async row: when `ManualScheduler` receives the backoff task, the 503's close-counting body is already closed |
| Re-proceed closes previous | skip the close | `ChainTest` close count |
| Abnormal exit closes | skip the `finally` close | slot exit tests |
| Fast path 1 | always allocate a `Call` | gate `empty` |
| Fast path 2 shares the engine's call lifecycle | raise `CallFinished` from a copy that omits `attempts` | `EventsTest`'s with-and-without-a-slot rows (SD-18) |
| Logging at NONE is skipped without a frame | enter the stage and return at once | gate `standard` ≤ `redirectRetry` + 8 B |
| Logging at NONE keeps its stage for a per-call level (SD-62) | drop the stage at `build()` when the plugin's level is NONE | `LoggingTest` SD-62 deciding-input row: no headers line is logged |
| A completed transport stage returns at once | register `whenComplete` before testing `isDone` | gate `transportDone` ≤ `async` + 8 B |
| Fast path 2 checks the deadline | skip the check | `EngineTest`: `Sender.of(t)` with a `FixedClock` past the deadline → `DeadlineExceededException`, transport never called |
| Fast paths stand down under an anchor | take the fast path regardless of the trust root | §10.5 paginator-over-the-empty-pipeline row |
| Unobserved event allocates no payload | build the payload before `isObserved` in `emitIfObserved` | `EmitTest`: the counting factory runs for an unobserved definition (the gate pairs cannot see it: both sides allocate it, SD-73) |
| A sink receives only what it observes | deliver every emission to every sink | `EventsTest`: the sink observing nothing, beside one observing everything, receives an `accept` |
| An idle `Monitor` costs nothing | allocate an iterator or a lookup key in `Monitor.observes` | the gate pairs `monitorIdle` and `eventPathMonitorIdle` (SD-5) |
| Context save and restore | clear instead of restore | `PropagationTest` |
| An empty capture installs an empty context (§6.2.3 rule 3) | return a no-op `Restorer` when the caller's MDC is empty | `PropagationTest` stale-MDC row: a hook sees `{stale=1}` |
| Propagator restore order (SD-47) | restore the MDC snapshot after the call span | `PropagationTest` restore-order row: `trace.id` missing in the hook |
| MDC only when SLF4J loads | register the MDC propagator unconditionally | the no-SLF4J test task (§6.7) fails with `NoClassDefFoundError` |
| Interrupt handshake | never clear the delivered interrupt | pooled-thread poisoning test (deterministic: the interceptor swallows the interrupt) |
| Interrupt handshake, the other side | clear every interrupt on region exit | `EngineTest`: an executor's `shutdownNow` interrupt during a call is still set on the worker after the region |
| A driver awaiting a cancel's resumption yields its thread (SD-26) | loop without `Thread.yield()` | `EngineTest`'s one-carrier row in `testOnJdk21`: neither thread ends, so the row fails at the failsafe |
| Per-field options merge | whole-object override | `RequestOptionsTest` SD-16 deciding input |
| `attempt` restarts per hop | count attempts per call | `EngineTest` SD-20 deciding input (hop 1, attempt 1) |
| `sendAsync` without an executor throws at the call site | return a failed future | `SenderTest`: the throw happens on the caller's thread, no request reaches the transport |
| Unchecked user exceptions skip `onFailure` and retry | route them to `onFailure` | `EngineTest` SD-23 rows: `RuntimeException` and `Error` from each user-code site; zero `onFailure` calls, one attempt, every response closed |
| `onFailure` scope (PLUG-16) | call the hooks for downstream failures only | `FailureHookTest` deciding input |
| `install()` order | depth-first `requires` | `InstallScopeTest` SD-35 deciding input (P3, P2, P1) |
| `requiresSdk` by SemVer precedence | compare version strings | the comparator's `0.0.1-alpha.1` < `0.0.1` row, and the kit's `build()` row while the running version is a pre-release (it then requires that pre-release's release, which string order ranks below it; §6.4; `sdk-core`'s own tests see the version `unknown`) |
| Origin normalisation | compare without filling the default port | §10.5 explicit-default-port target |
| Auth order is registration order | iterate the requirement's keys | `AuthTest` signer deciding input of SD-56 |
| Single-flight token fetch | fetch per waiter | `AuthTest` 32-thread row: one fetch; killed in each of 10 runs |
| The bearer cache reads the call's pipeline clock (SD-57) | read `Clock.SYSTEM` | `AuthTest` window rows, whose `FixedClock` must start far from the system time (its default, `Instant.EPOCH`, does): every token fetched with an expiry an hour past that clock reads as expired, so the expiry, `refreshAhead` and pause rows fail |
| An inline fetch is bound to the caller running it (SD-57) | bound a claimed fetch by its starter's deadline | `AuthTest` claim deciding input: the claiming waiter ends at 5 s, not 1 s |
| A detached fetch outlives its starter while a caller waits (SD-57) | bound it by its starter's `remaining()` | `AuthTest` detached row: two requests reach the endpoint |
| Only `http`/`https` redirect targets (#245) | follow any scheme `URI.toURL()` accepts | `RedirectTest` `file:` and `ftp:` rows |
| Responses logged as read | drain the body before returning | `LoggingTest` SSE row: the caller gets event 1 while the server withholds event 2 |
| A secret is never logged verbatim | let the allow-list win | `LoggingTest` allow-listed secret header row |
| Idempotency key once per call | set it at ATTEMPT | the `Idempotency` port's retried-POST row: one key on both attempts |
| ThrowOnHttpError sees the final response | install it at ATTEMPT | the `ThrowOnHttpError` port's 503-then-200 row: the 200 is returned |
| Push parser dispatches on CR | wait for the byte after a CR | §6.11 blocking-source row (#258) |
| `collectAllAsync` cancel reaches the walk (#237) | return a derived future | #237 row: no request after the cancel |
| Event-loop executors rejected | drop the check | `NettyTest` and `ReactorTest` rejection rows |
| Coroutine cancel aborts the call | `await()` without cancelling the future | `CoroutinesTest`: the server's write fails after the coroutine is cancelled |
| A response the coroutine will not receive is closed (#271) | suspend through kotlinx's `await()` | `CoroutinesTest` adapter-edge race: a `Response` neither delivered nor closed; a race, so its kill rate over the 10 runs is the reported result |
| A response the `Mono` discards is closed (#271) | drop the `doOnDiscard` hook | `ReactorTest` adapter-edge race, read the same way |
| One call per Reactor subscription | share one future across subscriptions | `ReactorTest`: two subscriptions, two requests |
| JDK ≥ 16 cancels natively | never cancel | `testOnJdk21` contract cancel row |
| A delivered JDK body's abort handle closes the body stream (SD-32) | cancel the native future instead | contract stalled-SSE close row: the JDK read stays blocked until the server writes |
| A response a reference transport returns on `Call.NONE` carries its abort hook (SD-105) | attach none | contract stalled-SSE close row's direct `execute(request)` case: the read stays blocked until the server writes, on each transport |
| The JDK `execute` classifies its `get()`'s `CancellationException` (SD-32) | let it propagate | contract cancel-while-awaiting-headers row, `execute` by `onAbort`, in `testOnJdk21`: `CancellationException` instead of `InterruptedIOException`, in most runs but not all (a waiting `get()` interrupted and then cancelled threw it in 1,675 of 2,000 rounds on JDK 21.0.13, §B.12), so its kill rate over 10 runs is the reported result |
| OkHttp BYO retries off | keep `retryOnConnectionFailure` | contract connection-closed row (OkHttp), whose pooled connection is the only input the setting changes: two requests reach the server |
| Deadline before send, through both transport members | skip `checkBeforeSend`; separately, skip it in `executeAsync` only | contract `requestCount == 0` row, through each member the transport implements |
| OkHttp watchdog exits at headers | exit after the body | contract body-trickle case: the call fails at about 1 s |
| A watchdog that fired after `execute()` returned fails the attempt (SD-30) | return the response when `exit()` reports the fire | OkHttp's direct test of the step after `exit()` (§6.3): nothing is thrown and the response's close count stays 0 |
| On JDK 11 the late response is reached and closed (SD-32) | always cancel the native future; separately, implement `execute` with `client.send` | contract JDK 11 late-response case (through `execute` for the second) |
| An interrupt seen when a blocking `execute` returns aborts the call (SD-33) | deliver the response whatever the interrupt flag, in the transport stage; separately, in fast path 1; separately, fail the attempt without cancelling the call; separately, end a blocking interceptor's region, then a sync backoff's, without the check; separately, make the check on every failure on an interrupted thread | contract cancel row, interrupt case on OkHttp: a 200 delivered (first plant); `EngineTest`'s sync-interrupt × awaiting-headers row on the empty pipeline over a blocking fake transport that ignores interrupts: a 200 delivered (second); the same row with a slot and the mapping `FailureHook`: the hook's exception (third); its sync-interrupt rows in a blocking interceptor and in backoff with that `FailureHook`: the hook's exception (fourth; §B.20 found the interceptor's); the awaiting-headers row whose transport fails at the call deadline: `InterruptedIOException`, not `DeadlineExceededException` (fifth; PIPE-59) |
| Deadline named by the bound that fired | throw `DeadlineExceededException` when only the attempt deadline passed | contract "attempt timeout with call time left"; SD-21's replay deciding input in `RetryTest` |
| A bound call takes its parent's deadlines as they are (SD-21) | give a side call the parent's `remaining()` as its call deadline | `SidePipelineTest` bound-call row: `DeadlineExceededException`, one attempt |
| Retry judges waits by the call deadline | compare the delay with `remaining()`; separately, judge a bound call's by its call deadline alone, not also by its parent's attempt deadline (SD-21, SD-55) | SD-21's `Retry-After: 5` deciding input in `RetryTest` (first plant); `RetryTest`'s bound-call row, an ATTEMPT hook's `call.send` still waiting when a 2 s `attemptTimeout` passes over a side pipeline with Retry: the side call raises `RetryScheduled` after that deadline (second) |
| Interrupt flag before retryability | evaluate the `Retryable`/`IOException` rule first | contract `FileRequestBody` interrupt case; `RetryTest` interrupted-thread row |
| Kahn with the smallest key | depth-first order | `OrderResolverTest` deciding inputs |
| `maxWait` gives up | clamp and wait | #236 test |
| `Retry-After` single exit clamp | move the clamp before the jitter | `RetryAfterTest` `X-RateLimit-Reset` row |
| `Monitor` re-entrancy | drop the flag | `MonitorTest` re-entrancy |
| External completion aborts | abort only on `cancel(true)` | `cancel(false)` and `orTimeout` rows |
| Nothing aborts after delivery | abort on every external completion, delivered or not | `obtrudeException` on a delivered OkHttp response: the body read fails |
| Late `onAbort` runs at once | queue a hook registered after the abort | `EngineTest` late-registration interleaving |
| `onAbort` hooks in one compare-and-set field | keep them in a list beside an aborted flag | `EngineTest` registration-race interleaving (100,000 races per run): a hook runs zero times; killed in each of 10 runs |
| A wait registers, then re-reads the flags (SD-25 (6)) | drop the re-read after the leaf records itself | `EngineTest` leaf-entry race: a `delay` leaf is still scheduled after the cancel, held to the failsafe |
| Delivery and abort on one flags word | the engine checks the abort flag, then sets done, and the cancel checks done, then sets its abort flag, each with a plain write (§B.12 (D)'s model, whose rate the counts rest on; a plant on one side alone has an unmeasured rate) | delivery-race interleaving over the fake transport (100,000 races per run): an `onAbort` runs on a delivered response; killed in each of 10 runs (the OkHttp row's 1,000 races report a rate) |
| Delivered means "found clear and set" | record every `interrupt()` call as delivered | the prior-flag interleaving: the worker's flag is gone after the task |
| A cancel never interrupts the thread running it (SD-27) | interrupt every snapshotted thread, the running one included | the nested-park deadline row: the interceptor's flag is set when `proceed` throws |
| A thread whose region-exit compare-and-set fails leaves under the table's lock (SD-27) | leave without taking the lock | the race form of the poisoning test: the pooled thread's next task sees an interrupt; §B.12 (A) measured only the protocol as written, so this plant's kill rate over the 10 runs is the reported result |
| Rejected resumption unwinds | complete the future and drop the resumption | resumption-rejection row's close counts |
| Rejected resumption cancels the call first | resume with the exception on a call not marked cancelled | resumption-rejection row with Retry: a second attempt is sent |
| Fork and bound side-call registrations checked under the table lock (SD-27) | register without checking whether the call was cancelled or ended; separately, check the call but not the fork's owner | `ForkTest` owner-return race: a fork runs, or a side call sends, after the call ended; in the interceptor-owner row, after the interceptor returned |
| SD-21's blocking await is a region | await the authenticator's stage outside a region | `EngineTest` cancel × "awaiting an authenticator's stage" (async, no scheduler): the call ends only when the stage or the deadline does |
| Claim before parking | park on an unstarted fork or token fetch | one-thread-executor claim test hits the module's failsafe |
| Timer releases its leaf | keep the leaf reference in the cancelled timer | the recorded-timer row: a resolved call's timer still holds its leaf |
| Foreign cancellation is a failure | rethrow a hook's `CancellationException` unchanged | `isCancelled()` reads true |
| The gate | baseline value lowered below the measurement | `verifyAllocations` fails (S1) |
| The gate fails on a benchmark that throws | remove `slf4j-nop` from `jmhRuntimeOnly` (M6's failure) | the JMH run fails the build (`failOnError`), not a pass with no results |
| The gate reads every scenario | delete one benchmark method | `verifyAllocations` fails naming the scenario the baseline has and the results lack (and one the results have and the baseline lacks) |
| The gate measures its launcher, with SD-8's flags | run the JMH task on JDK 11; then drop `-XX:-DoEscapeAnalysis`; then drop `-XX:-OptimizeStringConcat` | `verifyAllocations` fails each time, naming the benchmark's `jdkVersion` major, then the missing flag (JMH writes both per benchmark) |
| The fake transport allocates nothing | build the `Response` per call in the fake | `bare` exceeds 1 B and `verifyAllocations` fails |
| `onAbort` storage and the abort handle cost no object | keep an attempt's hooks in a list from the first; separately, attach the abort handle by rebuilding the delivered `Response` around a wrapping body | gate `oneHook` fails each time (256 B and 608 B against its 208 B limit, M22), which it reaches only because the fake registers a hook and returns a body (SD-5) |
| The plugin contract can fail | each known-bad sample plugin of §10.2 | the contract case written for it, and only that case |
| `apiCheck` reaches | change one public signature without `apiDump` | `apiCheck` fails before trusting the final dump |
| A plugin-SPI keep rule | delete it | `r8Run` fails, else the rule is not added (#505) |
| Internal tier stays opt-in (SD-99) | drop a module's `optIn` line, or the annotation from one `internal` declaration | that module's `compileKotlin` fails; `apiCheck` fails with the declaration in the dump |
| JDK body read timeout (SD-104) | never arm the watchdog | §10.3 stalled-body row: the read returns the late bytes at 3 s with no exception |
| The watchdog's task claims its read's deadline (SD-104) | close the stream when an "armed" flag is set | the `IdleTimeoutInputStream` forced-interleaving row: read N + 1's stream closed before its deadline |
| The watchdog's thread ends when idle (SD-104) | drop `allowCoreThreadTimeOut(true)` | the never-closed transport row: the thread is still alive at the failsafe |
| The watchdog's thread holds the transport's class loader (SD-104, #487) | leave the thread factory's context class loader as the starting thread's | the sentinel-loader row: the watchdog thread holds the sentinel |
| A read its buffer can serve arms nothing (SD-104) | arm every read | the `IdleTimeoutInputStream` row over a stub whose `available()` is positive: the injected executor receives a task |
| The read watchdog re-arms (SD-104) | arm the reused task only on a stream's first wait | §10.3 bursts-then-stall row: the stall after the last burst is never cut |
| Zero read is a violation (SD-107, #476) | treat `0` as progress in one loop | `ZeroReadBodyLoopTest` times out at the module's failsafe for that loop |
| SSE close from another thread leaves the buffer to its reader (#260, SD-83) | release the body on the closing thread while a read is in progress | the contract's SSE close-mid-read case; a race, so its kill rate over its 20 runs is the reported result |
| The body line is logged once (SD-63) | drop the once-guard | `ObservedResponseBodyTest`'s race row (§6.8 Logging) sees a second `http.response.body` line; killed in each of 10 runs |
| `closeQuietly` swallows what it promises (SD-99) | catch `Exception` only | `CloseablesTest`'s `Error` row |
| `ProxyOptions.toProxySelector()` bypass reaches both transports (SD-105) | in one transport, build the proxy selector without the helper and without the bypass list; then the same in the other | the contract's non-proxy-host case on the transport planted, each time |
| Configuration never throws (SD-98) | let `parseDuration` propagate `ArithmeticException` | `ConfigurationTest` #291 row and `RequestOptionsConfigurationTest` overflow row |

### 10.7 Gates and the final build

`./gradlew build` at the head runs every module's tests, ktlint, detekt (where it reaches), `apiCheck`, the root
`:koverVerify` (≥ 80 % aggregate line coverage; 94.96 % at base), `:sdk-benchmarks:verifyAllocations`, the `testOnJdk21`
tasks of `sdk-core`, `sdk-plugin-testing` and `sdk-transport-jdkhttp`, `sdk-core`'s Lincheck task (§10.9), which
`check` runs and `:koverVerify` does not, and `:sdk-shrink-test:r8Run` (JDK 11 and Google's Maven repository). The
test plan of the pull request names any step that could not run where it was built.

The 80 % floor does not hold the new code to much. In the root Kover report of a `-jvm-default=no-compatibility`
build of `a204323` (§B.4: 6,523 of 6,833 lines covered), the code this pull request deletes is 1,346 executable lines
(1,261 covered) and the ported code 723 (708 covered), per the `<sourcefile>` LINE counters of
`build/reports/kover/report.xml` summed over the files §7.1 deletes whole (SD-100's `Annotations.kt` and SD-102's
`InstrumentationContext.kt`, `NoopInstrumentationContext.kt` and `TraceIdType.kt`, 34 lines, all covered, among them)
and §7.2's. What remains is 4,764 lines with 4,554 covered (files rewritten or trimmed in place counted at their base
coverage), so the aggregate stays at or above 80 % as long as N new lines are covered at 0.8 − 743/N or better: 55 %
for 3,000 new lines, 65 % for 5,000. The aggregate gate therefore cannot show the new code is tested. The review reads
Kover per class instead (`.claude/skills/java-sdk-verifying-changes/SKILL.md`, "coverage"): every class the pull
request adds or rewrites, in every module the root aggregate lists (`sdk-plugin-testing` and
`sdk-instrumentation-otel` among them, SD-76, SD-102), is
listed from `./gradlew koverHtmlReport` with its line coverage, and every uncovered line in it is either reached by a
test or named with the reason no input reaches it (and then deleted, as
`.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#unreachable-branch-deleted-not-covered` says,
unless a guard rule keeps it).

### 10.8 Spec-ledger requirements the component tests do not name

Every requirement the spec ledger adds or amends lands with a test that drives its conformance note, except those
whose note asks only for documentation (PIPE-61, TRUST-6), which the review reads, REDIR-29 and RETRY-50, which the
slice's count by class reads (§6.2.3), and EVT-10, a MAY this pull request does not build. Most are rows of the
component tests above; these are the rest, each a row of the named test, run on both drivers where a call is made.

| Requirements | Test | Input → outcome |
|---|---|---|
| ASYNC-1, TRANSPORT-23 | `EngineTest` hostile rows; `HttpTransportContract` | a transport stage completing with `null` fails the call through the future with an `IllegalStateException`, which never completes with `null`; every contract row through `executeAsync` asserts a non-null value |
| SEAM-12, ASYNC-22 | `HttpTransportContract` | 32 calls released by a `CyclicBarrier` through each member the transport implements, each with its own path and marker header, which the server's dispatcher echoes: each response carries its own call's marker |
| TRANSPORT-5 | `HttpTransportContract` | two concurrent calls through one managed transport, `timeout` 500 ms and 5 s, headers held 2 s: the first ends in `DeadlineExceededException`, the second returns the 200 (neither native client has a setter, so the requirement's "settings unchanged" half needs no row) |
| ASYNC-24 | `CoroutinesTest`, `ReactorTest`, `NettyTest` | with no executor anywhere, `sendAwait` runs the call on a `Dispatchers.IO` thread and `sendMono` on a `boundedElastic` one; `sendNetty` over a sender with none fails with `IllegalStateException` and the server records nothing |
| ASYNC-19 | each adapter's suite | an options overload with a distinctive `operationName` and attribute: a CALL hook reads both from `call.options` |
| ASYNC-26 | `CoroutinesTest`, `ReactorTest` | a `serverSentEvents` `Flow` and `Flux` close the response (close-counting body) on completion, on a mid-stream error and on cancellation, cancellation also aborting the call at the wire |
| ASYNC-21, SSE-39 | `ReactorTest` | `toFlux()` under `request(1)` reads the source once per request, completes at its end, signals the source's exception, and leaves the source open after each termination |
| ASYNC-10 | `ReactorTest`, `CoroutinesTest` | a `Mono` and a `Flow` assembled under MDC `{ctx=A}` and subscribed or collected under `{ctx=B}`: the hooks see `B`; again under `{ctx=C}`: `C` |
| PIPE-46, AUTH-27, REDIR-24 | `EngineTest` shape row | a call carrying a caller-set `Cookie`, answered 302 to another origin and then 200: the CALL hook, the ATTEMPT hook, a recording authenticator (first hop), `SecretStripped` (second hop), Logging's captured request line and the transport record in the fixed shape's order on each hop; with Redirect removed, the rest keep it |
| PIPE-47 | `EngineTest` | a builder from a transport follows a 302 and retries a 503; after `remove(Redirect.ID)` and `remove(Retry.ID)` it does neither; the empty pipeline's `describe()` lists no plugin |
| PIPE-45, RETRY-45 | `EngineTest` | after calls ending normally, by deadline and by cancellation, the pipeline's executor and scheduler report `isShutdown()` false and the transport's `close()` ran zero times; `HttpPipeline` has no `close` (the dump) |
| PIPE-44 | `EngineTest` | through `asTransport()`, the outer pipeline's CALL hook runs once, before the inner pipeline's, and its `onResponse` after the inner one's |
| PIPE-56 | `EngineTest` | a `FixedClock` counting its reads sees none during a call with no deadline and no observed event |
| PIPE-50, SD-54 | `DescribeTest` | one of the golden pipelines installs `Idempotency` with a header other than Retry's `idempotencyHeader`, and its text names the mismatch |
| CALL-1 | dispatch test | every hook, interceptor and authenticator of one call records the same `Call` instance, on each thread it runs on |
| CALL-7 | `EngineTest` | an attempt with two `onAbort` hooks, the first throwing: the second still runs and one WARN line names the first |
| CALL-11, ASYNC-9 | `PropagationTest` | `call.context.restore()` on a thread with MDC `{own=1}`: the caller's value inside the scope, `{own=1}` after `close()`; a fork's task sees the caller's value |
| CALL-13 | `SidePipelineTest` | a side call's `CallStarted` and `CallFinished` carry `isSideCall` true |
| CALL-14 | `SidePipelineTest` | cancelling the parent while its `call.send` awaits headers runs the side attempt's `onAbort` and closes a late response |
| CALL-17, AUTH-30 | `AuthTest` | a 401 replayed once: the ATTEMPT hook ran once, and the replay's `AttemptStarted` and `AttemptFinished` carry the rejected attempt's number and are marked replays |
| CALL-18 | `EngineTest` | async without a scheduler, an authenticator's stage that never completes, which the engine awaits blocking (SD-21): `DeadlineExceededException` on the system clock with a 200 ms `timeout`, asserting the outcome and a lower bound only |
| OBS-23, OBS-26 | `OpenTelemetryTracingTest` | a span from a tracer whose sampler drops it, with valid ids, puts `trace.id` and `span.id` in the MDC inside `makeCurrentWithLoggingContext`; `NoopSpan` reports 32 and 16 zeros; it puts no key, nor does a test `Span` with a valid trace id and a zero span id, or one the other way round (each arm of SD-102's check) |
| RETRY-1, XCUT-5, XCUT-7 | `RetryTest` | for every status 100–599, `Retry.defaultRetryIf()` and the internal classifier agree, and for every 4xx and 5xx so does the baked `isRetryable` of the `HttpException` `HttpExceptionFactory` builds for it, 507 retried and 501 not; a `retryIf` retrying 501 retries it; one excluding 500 leaves a 500 unretried |
| RETRY-13 | `SidePipelineTest` | a side call answered 503 `Retry-After: 2`, then 200, waits 2 s on the pipeline's `FixedClock`, as a main call does |
| RETRY-39 | `RetryTest` | a `delay` returning a value beats a `Retry-After` hint, the hint beats `fixedDelay`, and a failure (no response) skips the hint |
| RETRY-49 | `RetryTest` builder rows | a negative `baseDelay`, `maxDelay`, `maxWait` and `fixedDelay` each throw `IllegalArgumentException`; zero for each builds |
| PIPE-54, BODY-4 | `ChainTest` | an interceptor's second `proceed` with a one-shot body fails with the body's own `IllegalStateException`, unwrapped |
| HTTP-34 | `RequestOptionsTest` | `EMPTY` has every field absent and no attribute; a built options is unchanged by a later call on its builder |
| AUTH-9 | `AuthTest` | a blank API key, a blank key name and a blank token value each throw at construction |
| AUTH-39 | `AuthTest` | an authenticator whose `authenticateAsync` stage is pending: §10.4's wrapped pool, with a scheduler set, shows no running task until the stage completes |
| XCUT-14, AUTH-43 | `AuthTest` | 128 distinct scope lists from 8 threads released together: once the burst ends the token cache holds at most 64 keys |
| XCUT-4 | `EngineTest` deadline rows | the `DeadlineExceededException` reports `isRetryable` false and is caught as an `IOException` |
| TRUST-4 | `SecretCheckTest` | a caller-set `Cookie` on a request to a trusted `http://` origin reaches the transport |
| PLUG-4 | `ChainTest` | an interceptor returning a response without `proceed` reaches no transport |
| PLUG-12 | `ChainTest` | an attribute an interceptor sets with `Chain.with` is read by the next interceptor and by the slots, and not by the interceptor above it |
| PLUG-13 | review, after `apiDump` | the dump lists no `copy`, no `componentN` and no public `<init>` but a private constructor's `synthetic` accessor for the SDK-implemented types SD-75 lists or the event payloads |

### 10.9 The per-call state under model checking

SD-25–SD-27's per-call state (the flags word, the leaf field and each leaf's state, the region field and table, the
hook field, the drivers' hand-off, the fork and bound-call registrations) drew findings in every review of this design,
four of them in text earlier fixes wrote (§B.20); the barrier-aligned races of §6.2 sample its interleavings, and a
reader cannot cover them. So S4 adds `CallStateInterleavingTest` to `sdk-core`'s tests: Lincheck's model checking
(`org.jetbrains.lincheck:lincheck` 4.0, test-only, in `gradle/libs.versions.toml`; `Lincheck.runConcurrentTest`)
over the engine's own classes, each actor a thread the test starts, in a JDK 8 `Test` task of its own, wired into
`check`, that Kover does not instrument
(`kover { currentProject { instrumentation { disabledForTestTasks.add(…) } } }`), and in neither `test` nor
`testOnJdk21` (Lincheck 4.0 found a planted region exit without the table's lock on JDK 8, 11 and 17 and missed it on
21.0.13, §B.20; with Kover's agent attached, as it is to every `Test` task of a module applying Kover, it could not
instrument the class holding its scenario and missed a planted race it caught without the agent, JDK 8u514, probed at
`a204323`). A `runConcurrentTest` call over these classes costs about 2.5 s before its first invocation (§B.20), so
§B.20's 77 model scenarios would take over three minutes at any invocation count; its scenarios are the smallest that
race steps no seam of an ordered test can put in order, twelve of two or three threads: a stage that never completes
against a cancel; that stage completed with a `Response` by a third thread; a leaf arming its timer against a cancel;
the engine's delivery against a cancel; an `onAbort` registration against a cancel; an attempt's hook, its leaf ending
at the re-read, against a cancel; a thread entering and leaving a region against a cancel, and the same with its own
interrupt set first; a fork registering against a cancel, and against its owner's return; a thread inside one call's
region, its own interrupt set, entering a region of a second call whose fork registers, against the first call's
cancel; a call bound to a call bound to a third, its region ending and then its driver waking on its thread inside
the third's region, against the third's call-deadline cancel (two levels, so that a check reading only the parent's
flags fails, and both sites of SD-26's and SD-33's check). Lincheck seeds its search the same in every run, so a plant
fails at a fixed invocation; each scenario runs 200, the last 350, at least twice the latest at which one of its plants
fails on JDK 8 (at most 100, and 171 for the last, over a prototype of the per-call state, where the twelve took 47–50 s
on JDK 8u514, the last then one level deep at 200, §B.20). That invocation moves with the JDK (one plant failed at 100
on 8u514, 230 on 11.0.33 and 192 on 17.0.21, §B.20), so the budget holds on JDK 8 alone: the test fails, never skips,
when `java.specification.version` is not `1.8`, so moving the task to another launcher re-measures every plant there
first. Whether another JDK 8 build moves them (the toolchain resolves CI's, by version alone) is not measured. The
table's other plants each fail in every run of an ordered
test over the same classes, the order set by a seam: a rejecting executor or scheduler (a continuation resumed twice, a
future never completed), the `ManualScheduler`'s deadline timers on a direct executor, which runs the next attempt
inside the hand-off (the deadline's name, a lost attempt's hooks), a nested driver parked before the cancel or its own
deadline (its interrupts, its flag), §6.2's cancelled rows under a sync interrupt (the caller's flag), a hook reading
whether its thread holds the table's lock, the dispatch test, a nested pipeline over a fake transport that ignores
interrupts (its registration; and, once it returned its response to an outer interceptor holding it, the outer call's
cancel and the outer response's fired handle each running the fake's `onAbort` hook once, SD-45's hook), and a side
call awaiting headers when its parent's call deadline aborts the parent, or started after it did (`SidePipelineTest`;
the bound call's error); those rows are checked in the orders their seams set, and §B.20's model,
not the code, in every other. Lincheck 4.0 puts no switch point at a lambda-taking atomic update (`getAndUpdate`,
`updateAndGet`, `getAndAccumulate`, `accumulateAndGet`): a flag read and then such an update passed all 108
interleavings it explored, the same with `compareAndSet` failed within 10 (§B.20), so the per-call state updates by
`compareAndSet` loops (SD-27), and plants are written with them or plain writes. Each row holds in every explored
execution and ordered run, and fails under its plants, made and listed as §10.6's are (a row no plant fails is not
counted as checked):

| Row | Source | Plant that fails it |
|---|---|---|
| A continuation resumes at most once | SD-25 (3), PIPE-57 | end the leaf at once after a rejected `schedule` as well |
| The call ends | CALL-7, CALL-18, PIPE-57 | drop the leaf's re-read of the flags |
| The returned future completes | PIPE-57, ASYNC-1 | skip completing it in the rejection unwind |
| Each `Response` is delivered unclosed or closed exactly once | ASYNC-5, ASYNC-25, PIPE-52 | re-read and end at once before registering the callback |
| No hook runs on, and no close reaches, a delivered response | ASYNC-20, CALL-7 | check the other side's flag, then write one's own (§B.12 (D)) |
| An aborted call runs its attempt's hook once, unless that attempt's response arrived and was closed; an attempt abort runs no later attempt's hook | ASYNC-3, CALL-7 | the hooks in a list beside an aborted flag; separately, drop them when their attempt fails; separately, fire a lost attempt's hooks after handing its resumption to the driver |
| No timer or backoff task holds its leaf once the call ends | CALL-9 | skip the leaf's check of its own state after arming |
| A call aborted by its call deadline alone ends with `DeadlineExceededException`, and so does each bound call its abort cancels | CALL-5, CALL-6, SD-21 | set the cancelled flag for a call-deadline abort; separately, a nested driver takes every interrupt as its caller's; separately, a region's end cancels a call already aborted; separately, the cancel cancels its bound calls as cancelled; separately, a refused registration cancels its bound call as cancelled; separately, a bound call's region end reads its own flags alone; separately, its driver does; separately, both read the parent's flags and none further up |
| No cancel's interrupt reaches a thread after it left its region | ASYNC-4 | leave without the table's lock when the exit compare-and-set fails |
| A flag set before the cancel read it survives the region, unless the thread's own wait had consumed it and not yet restored it then (SD-27) | ASYNC-4 | count every `interrupt()` as delivered; separately, a nested driver clears the flag to park; separately, a thread inside a region takes the table's lock with `lock()`, to leave it or to enter another call's |
| A cancel never interrupts the thread running it | CALL-7 | interrupt every snapshotted thread |
| An interrupted sync caller ends with `InterruptedIOException` and its flag set, whatever a `FailureHook` returns, its flag clear only within ASYNC-4's limits (the caller's interrupt sent after another cancel read the flag inside a region, or consumed by the caller's wait when that cancel read it), and `DeadlineExceededException` only where the call deadline ended an uninterruptible `execute`, or aborted the call, before the interrupt was seen (SD-29, CALL-6); another cancel leaves the flag clear | PIPE-59, ASYNC-4 | the driver leaves the flag clear after clearing it to park; separately, it sets the flag after any cancel; separately, a region's end on an interrupted thread does not cancel the call |
| No hook runs under the region table's lock | CALL-7 | run the hooks before releasing it |
| Every fork and bound call of a cancelled call or a returned owner is cancelled, refused or already committed when that cancel returns, and a committed nested call's exchange is aborted by its outer call's abort and by the outer response's handle (SD-45) | CALL-7, CALL-12, TRUST-8 | register a fork without checking its owner; separately, without checking whether the call was cancelled; separately, register no nested pipeline's call; separately, `asTransport()` registers no hook for the response it returns; separately, that hook reads the response's handle when it fires |
| Engine code runs on a transport's or the scheduler's thread only in an executor-rejection unwind | PIPE-58 | resume on the completing thread, not through the driver |

---

## 11. Risks

| Risk | Mitigation | Measurable trigger and fallback |
|---|---|---|
| Engine allocations exceed the margin (the budget's prototype leaves a one-hook call 24 B under it, M23; a call suspended on a non-blocking transport's stage, through an interceptor or through a nested pipeline can exceed it, SD-6) | §6.2.3's budget: frames only for stages with work on the way back, no per-call helper objects; fast paths 1 and 2; the gate measures the engine from S4 (SD-5) | `verifyAllocations` fails a scenario after the slice that ports it → the excess attributed by class with SD-9's exact count, then SD-9's state machine or a fix at the allocating site |
| Gate disagrees between local JDKs and CI's | one launcher, escape analysis and C2's string-concatenation optimisation off, so neither JIT differences nor warm-up reach the count (M14, M20); recorded from CI if it differs | a CI measurement differs from the committed baseline by > 1 B on unmodified code → re-record from CI's printed values in S1 |
| CI time grows past the step's 10-minute limit | the gate's one launcher with 1 × 200 ms of warm-up and 2 × 200 ms of measurement, which SD-8's flags make enough (M20), about 1 s per scenario; each 100,000-race row of §6.2 run once per test task, 1.8–5.1 s each (§B.18); §10.9's twelve scenarios at 200 invocations (the two-level one at 350), about 50–70 s (§B.20; the implementation plan's §2.4); so `sdk-core`'s path, the longest, gains about 1 to 2 minutes, Kover's agent and the contract's real-clock rows included (the implementation plan's §7), against a `Build` step of 55–280 s at base, median 163 s (§6.17) | the `build` step exceeds 8 min on two consecutive runs → `./gradlew build --profile` names the tasks that grew; the slowest is trimmed first (each §10.9 scenario's invocations down to twice the latest at which one of its own plants fails, a real-clock wait in a contract row, §10.3), else the step's `timeout-minutes` is raised in a `ci:` commit; the gate's own run (about 14 s) is not the lever |
| Interrupt delivered to a pooled thread after the call (ASYNC-4) | the handshake of SD-27 | the poisoning test fails, in any of its deterministic variant's 10 runs or its race variant's 100,000 races (§6.2) |
| New code under-tested while the aggregate passes (the floor admits new code at 55–65 % coverage, §10.7) | new code is tested by its own suites; the per-class review of §10.7 | a new or rewritten class with an uncovered line no reason names → a test for it, or the line deleted |
| JDK 11 cannot abort an exchange | documented; late response closed | the contract's JDK 11 case fails (connection not released) |
| R8 strips something the plugin SPI needs | the shrink test exercises a third-party plugin | `r8Run` fails in CI |
| MDC propagator loads SLF4J where it is absent | class probe | the no-SLF4J test task fails |
| Virtual-thread pinning in plugin or engine code | no monitors; `ReentrantLock`, `LockSupport` | the kit's launcher-session listener fails a `testOnJdk21` task on a pinned-thread trace (§10.2) → the monitor the trace names is replaced; the flag alone fails nothing, since the trace a Gradle `Test` task's virtual thread printed on 21.0.13 reached neither the task's output nor its JUnit XML (probed at `a204323`) |
| Hooks adoption: most third-party plugins need interceptors (approved design §15) | `describe()` names thread-holding interceptors | none in this PR; recorded for #547's publication |
| Review scale (whole-diff readers) | ten slices reviewed as built; the foundation before others | a slice review round finds an `issue:` in an earlier slice's mechanism → that slice is re-reviewed |
| A decision marked "needs maintainer confirmation" is refused (none was: header) | each names its alternative; the build of the part it governs waits for the answer (SD-92 (4)) | the alternative is written into the decision before that part is built, so nothing is built twice |
| The JDK transport's 10 s default read timeout cuts a quiet stream (SD-104) | the default is OkHttp's, so both transports cut the same streams; the KDoc and `README.md` name `readTimeout(Duration.ZERO)` for SSE | an SSE test in the adapters' suites idling 15 s fails on the JDK transport only → that suite sets zero, and the docs say so where SSE is introduced |
| Scope: #552's cleanups ride in one pull request (§1.1) and widen every slice's diff | each sits in the slice whose files it touches (SD-1) and is reviewed there | a slice review finds an `issue:` in a #552 cleanup → that cleanup's SD entry is re-reviewed before the next slice |

---

## 12. Tracker re-search before the build

Run on 2026-12-16 at `a204323`; re-run right before S1 with `created:>=2026-12-16` added, every new result joining this
design or named outside it with a reason (SD-94).

```bash
for t in pipeline plugin HttpPipeline AsyncHttpClient RetryRecovery ContextStore Stage interceptor redirect retry \
         auth Authenticator MDC Monitor event metrics paginator SSE virtual adapter transport RequestOptions \
         timeout deadline secret followRedirects BYO 303 interrupt cancel challenge Retry-After replayable \
         Configuration internal util generics Builder "data class" InstrumentationContext TraceId OpenTelemetry \
         FileRequestBody readTimeout closeQuietly ProxyOptions ClientLogger Digest package HttpTransport; do
  gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "$t created:>=2026-12-16"
done
```

Where `gh issue list` is unavailable (the GraphQL endpoint refused), the REST form gives the same set: `gh api -X GET
search/issues -f q='repo:dexpace/java-sdk is:issue <term> created:>=2026-12-16' --paginate --jq '.items[] |
"\(.number)\t\(.state)\t\(.title)"'`. The 2026-12-16 run's union: 356 issues (263 open, 93 closed), of which 184 open
issues, #552 itself aside, are mentioned neither by #524, #552 nor the approved design (§1.3). That run used the terms
up to `BYO`; the last six were added after `303` and `interrupt` found #246 and #297 (`gh api -X GET search/issues -f
q='repo:dexpace/java-sdk is:issue 303'` and `… interrupt`, 2026-12-16), so the 184 is that earlier term set's count.
The six added terms (same REST form, all states, 133 issues) find five issues outside the 356: #246 and #297 (§1.3),
#240 (BODY-9's whole-upload buffering, a #338 remainder) and #367 (`LoggingEvent`, not rewritten), both left
untouched, and closed #5.

A run of the REST form with `created:>=2026-12-16` on 2026-12-16 returned no issue.

The terms from `Configuration` on cover the #552 work of §4.15. Their dated run (REST form, `created:>=2026-12-16`,
2026-12-16) returned no issue for any of them. Undated (REST form, all states, 2026-12-16), those seventeen terms
return 248 issues, 40 of them outside the 356 and the six terms' results: 9 closed and 31 open, two of which are
#552's §4 folds #341 and #343, so 29 are unlisted; with #240, #246, #297 and #367 that makes the 33 §1.3 adds to the
184 (`comm -13` of the sorted number lists). They were read for the symbols the pull request changes: #291 joins
SD-98; #371 is moot (SD-102); #362, #419, #425, #427, #429, #432 and the others on a changed symbol are in the issue
ledger's section 13.7; and the rest (#269, #344, #409, #490 among them) touch nothing the pull request changes. The
issue ledger holds a row for each.

Open pull requests at base: none (`gh api 'repos/dexpace/java-sdk/pulls?state=open&per_page=100'` → `[]`).

---

## Appendix A — Where each open point is settled

Every open decision, conflict and spec contradiction found while preparing this design, described by its subject, with
the decision that settles it. "Overrules" marks the places where this design departs from the recommendation it was
offered, with the reason.

### A.1 Open decisions

| # | Subject | Settled by | Note |
|---|---|---|---|
| 1 | Where today's allocation baseline comes from | SD-5 | |
| 2 | Scenario map between today's pipeline and the new one | SD-5 | adds `standard`, `oneHook`, `timeout`, `transportDone`, `monitorIdle`, `eventPath`, `eventPathMonitorIdle`; each scenario ported in the slice that can build it, so the gate measures the engine from S4 |
| 3 | CI wiring of the gate | SD-7 | overrules "a step kept out of `check`": a gate local builds do not reach is a check that does not reach |
| 4 | JVM the gate measures on | SD-8 | CI's JDK 21 only, with escape analysis and C2's string-concatenation optimisation off: the count is then the code's, equal on JDK 11 and 21 but for JDK class layouts and the same after 200 ms of warm-up as after 3 s, where with escape analysis on a JIT moved it by up to 112 B (M14) and with only it off warm-up moved it by up to 28 B (M20) |
| 5 | Margin | SD-6 | the value, and the excess of a call suspended on a non-blocking transport's stage (M23), through an interceptor or through a nested pipeline (M24), need maintainer confirmation |
| 6 | Placement of the engine spike | SD-3 | overrules "throwaway branch first" (needs maintainer confirmation) |
| 7 | Final package of the runtime | SD-10 | |
| 8 | Name collisions while old and new coexist | SD-11 | |
| 9 | Rule for intermediate states | SD-2 | overrules "one `apiDump` at the end": commits must build |
| 10 | Retry math copied or moved | SD-55 | moved once |
| 11 | Which transport SPI member is abstract | SD-29, SD-11 | the SPI is renamed `HttpTransport` (SD-103) |
| 12 | `sendAsync` signatures | SD-14 | |
| 13 | How adapters find the pipeline's executor | SD-14, SD-79 | |
| 14 | Name of the coroutine send function | SD-80 | |
| 15 | An `Order` API that compiles | SD-37 | |
| 16 | Hook interface names | SD-12 | |
| 17 | Fate of `HttpPipeline.of` and `standard` | SD-13 | |
| 18 | Scope of `Call.NONE` | SD-18, SD-19 | adds the second fast path |
| 19 | `attempt`, `hop`, retry budget | SD-20 | |
| 20 | Retry-safety with the idempotency header | SD-55 | |
| 21 | Where Retry learns the idempotency header | SD-54 | |
| 22 | Redirect's own stripping vs the secret check | SD-46 | |
| 23 | Trust for nested and paginated sends | SD-44, SD-45 | overrules "file the paginator case separately": the PR creates the hole by moving paginators to `Sender` |
| 24 | Builder methods a plugin's `install()` may call | SD-35 | `propagate` and `eventSink` allowed; enforced by a per-install scope object |
| 25 | Event sink shape | SD-70 | sinks are asked per emission (subscriptions change at run time) |
| 26 | Side pipeline contents | SD-52 | side calls inherit the parent's trusted set (needs maintainer confirmation) |
| 27 | Where the tracer is configured | SD-62 | |
| 28 | Deadline and cancellation exception types | SD-22 | |
| 29 | Owner of `Response.buffered/peek` | SD-28, SD-4 | `buffered` fails past its cap instead of truncating |
| 30 | Propagators and `MdcSnapshot` | SD-48, SD-49 | MDC propagator only when SLF4J loads |
| 31 | Event-loop executor rejection | SD-53 | |
| 32 | How `describe()` knows the transport is non-blocking | SD-33 | |
| 33 | Auth families the approved delete list omits | SD-60, SD-61, §1.4 | overrules "decide `BearerTokenProvider` later": its consumers are all deleted; the ladder's deletion (SD-60) needs maintainer confirmation |
| 34 | API-key placement | SD-41, SD-57 | overrules "header and cookie only": the registry gains query parameters |
| 35 | `requiresSdk` comparison | SD-39 | adds the `unknown`-version rule |
| 36 | `Monitor` async delivery | SD-72 | |
| 37 | Metrics SPI in core | SD-69 | needs maintainer confirmation |
| 38 | `HttpTracer` and `HttpTracerFactory` | SD-58 | needs maintainer confirmation |
| 39 | Publishing the kit before the support matrix | SD-77 | |
| 40 | Kit runtime coverage | SD-78 | |
| 41 | `-jvm-default` scope and timing | SD-74 | |
| 42 | Spec rewrite scope | SD-89 | `PIPE` continues so no retired id is reused |
| 43 | Other files (`CLAUDE.md`, README, docs, skills) | SD-90, SD-91 | overrules "leave historical docs untouched": each gets a revision line |
| 44 | SSE parser visibility | SD-83 | overrules "public parser": no production caller outside `sdk-core` |
| 45 | Closing set | SD-92 | |
| 46 | Pull request title | SD-93 | |
| 47 | Event API before the built-ins | SD-1 | |
| 48 | Netty adapter shape | SD-81 | |
| 49 | Defaults (`maxWait`, hop limit, preview size, refresh-ahead) | SD-54, SD-59, SD-62, SD-57 | `maxWait` 60 s, not the 8 s backoff cap |
| 50 | Unchecked exceptions from user code | SD-23 | |
| 51 | `HttpPipeline`'s public surface | SD-13 | |
| 52 | When `install()` runs | SD-35 | |
| 53 | OkHttp time-to-headers bound | SD-30 | overrules "an SDK timer thread": Okio's `AsyncTimeout` already provides the watchdog |

### A.2 Conflicts between issues, the approved design and the repository's rules

| # | Subject | Settled by |
|---|---|---|
| 1 | Context capture specified by both #528 and #533 | SD-4 |
| 2 | Response helpers assumed to exist | SD-28, §3 row 4 |
| 3 | #453's file fast path mapped to #531 instead of logging | SD-63 |
| 4 | Metric removal with three owners and a leftover SPI | SD-69 |
| 5 | SEAM-18's paraphrase vs the adapters' default pools | SD-79, §3 row 12 |
| 6 | "No per-thread call state" vs `Monitor`'s drop flag | SD-71, §3 row 22 |
| 7 | Retry-safety worded three ways | SD-55 |
| 8 | Blocked-by cycles (#527↔#536, #532↔#534, #533↔#535, #528's test needing #529 and #535) | SD-1, SD-4 |
| 9 | Events ordered after the built-ins that raise them | SD-1 |
| 10 | Benchmark scenario labels vs today's code | SD-5 |
| 11 | A separate CI job vs one `build` job | SD-7, §3 row 17 |
| 12 | Query and cookie API keys vs a header-only registry | SD-41, SD-57 |
| 13 | Coroutine extension shadowed by the member | SD-80, §3 row 3 |
| 14 | `sendAsync` signatures that do not compile | SD-14, §3 row 1 |
| 15 | `Order` API that does not compile | SD-37, §3 row 2 |
| 16 | Adapter default executor vs a `Sender` with no executor accessor | SD-14, SD-79 |
| 17 | How many MDC copies the propagator replaces | SD-48 |
| 18 | Support matrix (#457) owned by no issue | SD-77 |
| 19 | `-jvm-default` applied after the shrink test and the kit | SD-74, SD-87 |
| 20 | Spec sections changed but not listed | SD-89, §9.1 |
| 21 | Closing sets that differ between #542, the design and #552 | SD-92, §1.2 |
| 22 | Cross-origin `Cookie`/`Proxy-Authorization`: Redirect or the secret check | SD-46 |
| 23 | ThrowOnHttpError's runtime exception vs `FailureHook`'s `IOException` | SD-23 |
| 24 | Tracer location | SD-62 |
| 25 | A "companion spec" that does not exist | SD-95 |
| 26 | Spec ids that must move (OBS-31, SEAM-2) | SD-89, SD-69 |
| 27 | "One field check" claimed to be verified by an allocation gate | SD-73 |

### A.3 Contradictions between the approved design and `docs/product-spec.md`

| Requirement | Subject | Settled by |
|---|---|---|
| BODY-5 | body-less re-send only for idempotent methods | SD-55 |
| RETRY-5 | re-sendable iff (no body ∧ idempotent) ∨ (body ∧ replayable) | SD-55 |
| RETRY-6 | POST and PATCH re-sendable only through a replayable body | SD-55 |
| RETRY-7 | a bare POST gets exactly one attempt | SD-55 |
| XCUT-10 | retry-safety; bare POST never retried | SD-55 |
| RETRY-4 | no-response failures, read timeouts included, always retryable | SD-22 |
| RETRY-24 | read-timeout subtype of interrupted I/O stays retryable | SD-22 |
| TRANSPORT-4 | read/response timeout → retryable `NetworkException` | SD-22 |
| TRANSPORT-20 | every no-response failure, timeouts included, → retryable type | SD-22 |
| XCUT-2 | every timeout (a deadline elapsing) retryable | SD-22 |
| XCUT-4 | exactly two error branches | SD-22 |
| RETRY-20 | a hint beyond the deadline is clamped and waited | SD-55 |
| ASYNC-3 | cancel without interrupt does not interrupt | SD-27 |
| BODY-22 | response logging drains once, eagerly, to a cap | SD-63 |
| BODY-23 | fits-cap: every read a fresh repeatable view | SD-63 |
| BODY-24 | over-cap: prefix replay then live tail, second read fails | SD-63 (kept inside opt-in read-ahead) |
| XCUT-17 | redirect hygiene judged against the seed origin | SD-40, SD-46 |
| NFR-2 | an optional unit depends on core plus at most one library | SD-78 |

### A.4 Other gaps found while preparing this design

| Subject | Settled by |
|---|---|
| `Configuration`-sourced default timeouts (#467's comment, closed pull request #150), and `Configuration.getDuration` throwing on overflow under them (#291) | SD-98 |
| Query-placed secrets not stripped by a header-only check | SD-41 |
| Transport-native redirects bypassing the Redirect slot and the secret check | SD-31 (needs maintainer confirmation) |
| Types the approved delete list omits (auth ladder, `KeyCredential`, `BearerTokenProvider`) | SD-60 (needs maintainer confirmation), SD-61 |
| Paginator next pages becoming trusted (#268) | SD-44 |
| MDC propagator where SLF4J is absent (#473, #232) | SD-48 |
| `Response.buffered/peek` described as existing | SD-28 |
| Closed #44's per-attempt header and closed #42's server override | SD-54 |
| Closed #9 (downgrade hop forwarded credential-free) | SD-43 |
| Closed #17 (body-less POST not retried) | SD-55 |
| Closed #63 (descriptor ladder) | SD-60 (needs maintainer confirmation) |
| #463's token credential holding a sender | SD-57 |
| #406's `null` executor meaning "inline" | SD-84 |
| #401's bridge classifying without the call | SD-32 |
| #346's `bufferErrorBody` cap vs `buffered(maxBytes)` | SD-28 (two functions), SD-107 (#346 done once the recovery layer is gone) |
| #405's two default header lists | SD-55 |
| #374 and #396 vs an internal API tier (#469) | SD-49, SD-99 (`closeQuietly` public only inside the tier) |
| Plugin access to trace identity (CTX-14) | SD-48 (the call span is current on every engine segment) |
| The order propagators restore in (the MDC snapshot replacing the call span's trace keys) | SD-47 |
| `requiresSdk` with an unknown SDK version (PLUG-8) | SD-39 |
| Secret check on the side pipeline (CALL-13) | SD-52 |
| Pooled-thread poisoning by cancellation interrupts (ASYNC-4) | SD-27 |
| Interrupting a sync caller parked on a suspended engine | SD-26 |
| A throwing raw `EventSink` (OBS-20, XCUT-20) | SD-70 |
| Reject or clamp an invalid `maxRetries` (RECOV-34 vs RETRY-41) | SD-16 |
| One `Retry-After` header precedence (RETRY-21) | SD-55 |
| `sendAsync` without an executor: thrown or through the future (ASYNC-2) | SD-14 |
| §5.1's "or plaintext URLs" | §3 row 8 |
| The attempt deadline's lifetime, and which exception a bound it alone ends raises, in the call and in each call bound to it (a nested pipeline, a `call.send` side call, an inline token fetch) | SD-21, §3 row 30 |
| Which retry budget a call gets (`RequestOptions.maxRetries` vs the plugin's, RETRY-41) | SD-54 |
| Retry rules evaluated in an order that retries an interrupt (`ClosedByInterruptException`, #297) | SD-55, SD-29 |
| RETRY-6's method set without TRACE, and RETRY-5's re-send of a non-idempotent method with a replayable body and RETRY-12's retry of a failed retry against RFC 9110 §9.2.2's two SHOULD NOTs | SD-55 (TRACE's omission kept as conservative; the body arm and the 3-send default kept per RETRY-5 and RETRY-12, stated in the `Retry` KDoc, the contradiction filed) |
| A 303 followed by a custom predicate re-sends a POST body (#246, REDIR-5) | SD-59 |
| A non-replayable body on a method-preserving redirect: return the 3xx (PIPE-40) or fail (REDIR-6) | SD-59, PIPE-54 |
| The base a relative `Location` resolves against once hops are built from Redirect's input (REDIR-14) | SD-42 |
| A query-only `Location` resolved by RFC 2396 to another resource, and dot segments kept in an absolute-path or network-path reference or above the root, by `URI.resolve` (REDIR-14); a next link RFC 3986 refuses (`<not a url>`) sent by OkHttp and failing on the JDK transport, by `URL(base, ref)` (PAGE-19); a link to an empty host (`///h/p`) followed (REDIR-18, PAGE-19); a link its transport cannot send (`my_host` through the JDK transport, an IPv6 zone identifier through OkHttp, a port above 65535 through either) ending the call with the transport's `IllegalArgumentException` (REDIR-18, PAGE-19); a `Location`'s userinfo stripped and followed, against RFC 9110 §4.2.4's SHOULD (REDIR-12) | SD-59, SD-29 (`canSend`; the userinfo departure kept, stated in the `Redirect` KDoc) |
| JDK `execute` over `client.send` cannot reach a late response on JDK 11–15 (#243's sync half) | SD-32, M3 |
| A response the engine produced after an external completion of the future (ASYNC-5) | SD-27 |
| `FailureHook`s replacing a cancellation's `InterruptedIOException` | SD-22 |
| SSE end of input in the push parser (SSE-14, a partial BOM) | SD-83 |
| Host spellings that compare equal to a trusted host but resolve elsewhere (`ıbm`, IDNA's `ß`; live at `a204323`, M13) | SD-40 |
| An authority `java.net.URL` and OkHttp split differently (`evil.example\@api.example`, a `Link` resolved by `URL(base, ref)` on JDK 8, 11 and 17; live at `a204323`, M15); userinfo with two `@`, which `URL.userInfo`, `URI.userInfo` and `UrlRedactor` miss (#230) | SD-40, SD-41, SD-70 |
| A secret query parameter escaping by case or percent-encoding; URL userinfo; an authenticator re-aiming the URL | SD-41 |
| A plugin keeping the builder and calling `trustOrigin` after `install()` | SD-35 |
| Side requests trusted as their own root (a copied request or `response.request` carries the call's credentials anywhere); side Logging raised by options; a side body re-sent cross-origin | SD-52 |
| A paginator over a `Sender` with no secret check copying the template's credentials (#268) | SD-44 |
| A delegating transport handing a nested pipeline `Call.NONE` | SD-45, SD-29 |
| A BYO OkHttp client's origin `authenticator` answering an untrusted host's 401 | SD-31 |
| OkHttp's `proxyAuthenticator` answering an origin's 407 from inside an HTTPS tunnel with the proxy credentials, the managed builder's and a BYO client's alike (M17, TRANSPORT-30) | SD-31 |
| A JDK client's `authenticator()`: answering any host's 401, failing an unanswered one as `IOException`, and dropping `Authorization` on JDK 17 and 21 (M18); the managed builder's Basic proxy credentials never sent on a `CONNECT` under the JDK's default (M18) | SD-31, §1.4 |
| Every `CONNECT` 407 the JDK client does not answer failing as a `NullPointerException` from the response adapter (a null body; M18) | SD-31 |
| A caller-set `Proxy-Authorization` that OkHttp sends to the origin inside a tunnel, where the JDK client puts it on the `CONNECT` (M17) | SD-31 |
| Native exception messages quoting the request URL, Auth's query key included (the JDK transport's `URISyntaxException` and "unsupported URI", M16) | SD-29 |
| `UrlRedactor`'s open bypasses (#230, #313, a non-`http(s)` userinfo, a scheme-relative value's userinfo) reaching the new event and span routes (M19) | SD-70 |
| An `http` or `https` URL with no authority whose path OkHttp reads as userinfo and host (`https:/u:secret@h/p`), returned verbatim by `UrlRedactor` and quoted by the JDK transport's message (M19) | SD-41, SD-70 |
| Event payload headers deny-listed instead of default-deny (`Set-Cookie`), URL fields and messages unredacted, and an allow-listed URL-valued header (`Location`) copied verbatim where Logging redacts it (OBS-17) | SD-70 |
| A third-party interceptor raising `Logging.LEVEL` to bodies | SD-64 |
| A challenge replacement sent over `http` | SD-56 |
| Authenticator and context `toString`s printing credentials (#303's types reached through new ones) | SD-57, SD-75 |
| A leaf's timer armed after its completion callback; cancelled timers pinning calls in a default-policy scheduler | SD-25 |
| An executor rejecting a resumption: the delivered response and held ones leaked, the coroutine never unwound | SD-26 |
| A sync park interrupted by another source's cancel, leaving or losing the caller's interrupt flag | SD-26, SD-27 |
| A sync caller's interrupt reaching nothing inside OkHttp's `execute()`, or any transport's that ignores interrupts, whose response came back with the flag set; OkHttp's connect ending `execute()` with a raw `InterruptedException`, the flag cleared | SD-30, SD-33, §6.2.2 (PIPE-59) |
| `sendAwait` and `sendMono` dropping, unclosed, a response whose delivery a cancellation raced (#271) | SD-80, SD-82 |
| A sync caller or token waiter parked on a fork or fetch queued behind its own thread on a bounded executor | SD-26, SD-51, SD-57 |
| `onAbort` registered after the abort, run under the call lock, never dropped, or fired on a delivered response | SD-27 |
| An external completion after delivery aborting the native call the caller is still reading | SD-27 |
| A foreign `CancellationException` making the caller's future read as cancelled (and `sendAwait` end silently) | SD-23, SD-50 |
| `Sender`'s default async methods returning futures whose cancel reaches no work (#237's class) | SD-14 |
| Okio reading a zero `AsyncTimeout` as none; a watchdog firing as `execute()` returns | SD-30 |
| A fork with no recorded owner, its late result leaked, its inline claim free to call `proceed` | SD-51 |
| Token cache keyed by an identity-compared `TokenRequest`; an undefined fetch timeout; a refresh storm | SD-57 |
| SSE streams closed from another thread mid-read on a single-threaded buffer (#260); unbounded lines unstated | SD-83 |
| `CallCancelled`/`DeadlineExceeded` raised on the cancelling or scheduler thread | SD-70 |
| The lock-free per-call state: a cancel landing as a leaf records itself (lost until the stage completes), `onAbort` registrations racing the abort, delivery and abort each checking the other's flag, "delivered" interrupts that include a flag the thread already had, a fork or bound side call registered as its call is cancelled or ends | SD-25 (6), SD-27, §6.2.3 |
| SD-21's blocking await of a stage (async, no scheduler) outside any region, so a cancel waited for the stage or the deadline | SD-21, SD-27 |
| The cancel's steps composed: two orders stated for its hooks and interrupts, its cascade to side calls and forks placed nowhere, a hook free to interrupt the thread blocked in `execute`, a cancel interrupting the thread running it (a nested park's call deadline then read as an interrupt), a fork registered for an interceptor owner as it returns | SD-27, SD-51 |
| A leaf whose deadline timer the scheduler rejects, its stage left with no callback to close a late response; the JDK `execute`'s `get()` throwing the `CancellationException` its own `onAbort` hook causes | SD-26, SD-32 |
| A rejected resumption unwinding on a call not marked cancelled, which Retry re-sends on the rejecting thread | SD-26 |
| The per-call state over every interleaving (§B.20): a leaf ending at its re-read with no callback for a late `Response`; a failed attempt's hooks dropped before the cancel fired them; a timer armed after its race was decided; a rejected `schedule` resuming the continuation twice; a nested driver taking a cancel's interrupt as its caller's, or clearing the flag to park; a nested pipeline's call the outer cancel never reached, or, once it returned its response, whose exchange neither the outer abort nor the outer response's handle reached; a bound call's Retry backing off past its parent's attempt deadline; an interrupt a JDK wait consumed, cleared at the region's exit; a thread's own interrupt cleared at the exit while `ReentrantLock.lock()` hid it from the cancel, of its call or of another call it was inside; a bound call its parent's deadline aborted named cancelled, by the cascade or by its own thread meeting the parent's interrupt first; a driver's wait holding a virtual thread's carrier from the cancel it waited for | SD-21, SD-25, SD-26, SD-27, SD-33, SD-45, SD-55, §10.9 |
| The JDK body watchdog: a thread per never-closed transport, an unchecked rejection from reads after `close()`, first-use creation racing `close()`, a reused task closing the next read's stream | SD-104 |
| A delivered JDK response's abort handle relying on the native cancel, which frees no body read once headers arrived (an SSE stream closed from another thread stayed blocked) | SD-32, SD-83 |

### A.5 The rest of #552, brought into this pull request

Every #552 sub-issue whose code the redesign does not otherwise rewrite, with the decision that does its work or names
its blocker:

| Subject | Settled by |
|---|---|
| All of #552 in one pull request vs `CLAUDE.md`'s one-logical-change rule | §1.1 (the request for this work overrides it) |
| #346, #347, #353, #420's item 4, #479: simplifications on surviving code | SD-107 |
| #353 waiting on #464's Digest decision | SD-107 (the Digest code is at the head either way, so the fix is not blocked) |
| #396's public `closeQuietly` vs #469's internal tier | SD-99 |
| #467's remainder: caller-keyed `Configuration` defaults, the two unprefixed keys, the process-wide slot | SD-98 (the slot's deletion needs confirmation) |
| #469's remainder: internal tier, data classes, one construction style, `X.Builder` names, Kotlin types in the Java API | SD-99, SD-101 |
| #470's remainder: `util`, `generics`, `internal`, `Clock`; the `errors` package; deleting `Builder<T>` | SD-100 (`errors` blocked on #449; `Builder<T>` kept for SEAM-29) |
| #458's remainder: the `HttpClient` name clash; a body-read bound | SD-103, SD-104 |
| #468's remainder: trace types Java cannot implement (#264), an OpenTelemetry backend (#213) | SD-102 (the module built unpublished; publication on #457) |
| #455's remainder: shared outbound-header and response helpers (#390, #392), a published suite | SD-105 (publication on #457) |
| #453's remainder: `toByteBuffer`, the zero-copy KDoc, `slice`, `underlying` | SD-106 (`slice` and `underlying` blocked on #474) |
| #463's remainder: a public caching wrapper, client-credentials | §1.2 (the wrapper declined by SD-57's one cache; client-credentials to #214, closed #32) |
| #464's remainder: deleting Digest and the `ChallengeHandler` family | §1.4 (the maintainer's open decision) |
| #448's and #459's remainders | §1.2 (declined by the approved design §7.3 and §10.1) |
| Moot bugs closed by keyword, moot non-bugs by comment, declines and blockers | SD-92 |
| Body-read loops spinning on a zero read, in the code SD-28 and SD-107 write (#476) | SD-107 |
| The JDK transport's `≥ 16` cancel branch reached only on a JDK 21 run | §10.3 (`testOnJdk21` for the contract subclass) |

### A.6 Each redesign issue's decisions, section and tests

| Issue | Decisions | Component | Tests |
|---|---|---|---|
| #525 | SD-5–SD-9 | §6.17 | `verifyAllocations` passing at base and failing on a planted allocation (SD-7, §10.6) |
| #526 | SD-3, SD-9 | §6.2 | S4's own tests and the gate's S4 scenarios on the new engine (SD-5); the numbers posted on #526 |
| #527 | SD-14–SD-23 | §6.1, §6.14 | `CallTest`, `RequestOptionsTest`, `ChainTest`, `SenderTest`, the Java caller test |
| #528 | SD-24–SD-27 | §6.2 | `EngineTest`, the dispatch test, the cancellation matrix, §10.4 |
| #529 | SD-29–SD-34, SD-103–SD-105 | §6.3, §6.18 | `HttpTransportContract` (§10.3) on both transports; `HttpTransportSpiTest` (the SPI's defaults, §6.3) |
| #530 | SD-35–SD-39 | §6.4 | `OrderResolverTest`, `BuildValidationTest`, `InstallScopeTest`, `DescribeTest`, `FailureHookTest` |
| #531 | SD-24, SD-28 | §6.5, §6.13 | the close-counting exit tests of §6.5; §6.13's cap rows |
| #532 | SD-40–SD-46 | §6.6 | §10.5's security suite |
| #533 | SD-47–SD-53 | §6.7 | `PropagationTest`, `WaitsTest`, `ForkTest`, `SidePipelineTest` |
| #534 | SD-42, SD-46, SD-59 | §6.8 | `RedirectTest` |
| #535 | SD-54, SD-55 | §6.8 | `RetryTest`, `RetryAfterTest` |
| #536 | SD-43, SD-56, SD-57, SD-60, SD-61 | §6.8 | `AuthTest` |
| #537 | SD-62–SD-64 | §6.8 | `LoggingTest` |
| #538 | SD-65–SD-68 | §6.8 | the ports of the four step tests |
| #539 | SD-44, SD-84 | §6.10 | the paginator ports, §10.5's #268 and #237 rows |
| #540 | SD-79–SD-82, SD-85 | §6.12 | each adapter's suite running `HttpPluginContract` (§10.2) |
| #541 | SD-86, SD-87 | §6.16 | `ShrinkSurvivalApp`'s assertions under `r8Run`; the example's run |
| #542 | SD-10, SD-11 | §7 | §7.3's sweep commands; `apiCheck` after the final `apiDump` |
| #543 | SD-70, SD-73 | §6.9 | `EventsTest`; `EmitTest` (the `isObserved` guard); the `monitorIdle` and `eventPathMonitorIdle` gate scenarios (an idle `Monitor` adds nothing) |
| #544 | SD-71, SD-72 | §6.9 | `MonitorTest` |
| #545 | SD-69 | §6.9 | the dump diff (no metrics types); `LoggingTest` emits no metric; `MonitorRecipeTest` (the documented recipe records seconds) |
| #546 | SD-74, SD-75 | §6.15 | §B.4's probe; the Java implementer tests of §6.4 and SD-102 |
| #547 | SD-76–SD-78 | §6.15 | the kit's self-tests; the adapters subclassing the contract |
| #548 | SD-89–SD-91, SD-95 | §9 | §7.3's sweep; the skills lint |
| #549 | SD-83 | §6.11 | the parser's split-at-every-offset tests |

---

## Appendix B — Probes behind the measurements

Each probe ran at `a204323` on Ubuntu with OpenJDK 8u514, 11.0.33, 17.0.21 and 21.0.13 installed, Gradle 9.5.0
(wrapper) and the Gradle cache's Kotlin 2.4.0 compiler. Nothing in the repository was changed by them.

**B.1 API shapes compile and serve Java.** `org.jetbrains.kotlin.cli.jvm.K2JVMCompiler` from
`kotlin-compiler-embeddable-2.4.0.jar` (with `kotlin-stdlib`, `kotlin-reflect`, `kotlin-script-runtime`,
`kotlin-daemon-embeddable` 2.4.0, `trove4j` and `kotlinx-coroutines-core-jvm` 1.8.0 on the compiler's own classpath),
run as `-jvm-target 1.8 -jdk-home <JDK 8> -Xexplicit-api=strict -Werror -jvm-default=no-compatibility -no-stdlib -cp
kotlin-stdlib-2.4.0.jar:sdk-core-0.0.1-alpha.1.jar` (the jar built at `a204323`) over §6's declarations with each
package prefixed `probe.` and bodies stubbed. The adapters compiled additionally against kotlinx-coroutines-core-jvm
1.11.0, reactor-core 3.8.5 with reactive-streams 1.0.4, and netty-common 4.2.13.Final (the catalog's versions). Then a
Java class compiled with JDK 8 `javac -Xlint:all` against the output: it implements `HttpPlugin` and `Authenticator`
overriding only their abstract members; passes lambdas for `HttpClient` (the transport SPI's name before SD-103),
`Sender`, the hooks, `Interceptor`, `RetryPredicate`, `RetryDelay`, `RedirectPredicate`, `IdempotencyKeyGenerator`,
`TimedWait` and `EventHandler`; calls `onRequest(Position, hook)` (the `@JvmOverloads` arity),
`Order.before(…).andAfter(…)`, `HttpPipeline.builder(…).install(…)…build()`, the inherited `sendAsync(request)`, `new
AsyncPaginator<>(pipeline, …)`, `ResponseExtensions.buffered`; and closes a `Subscription` in try-with-resources.
Result: the compiler exits 0 with no diagnostic; `javac` exits 0 with one lint warning (the unused resource variable).
`javap` shows every default member as a JVM `default` method and no `$DefaultImpls` class.

A second run used a throwaway Gradle 9.5.0 project with the root build's compiler options (`jvmToolchain(8)`, explicit
API strict, `allWarningsAsErrors`, `jvmDefault = NO_COMPATIBILITY`, JVM target 1.8) and binary-compatibility-validator
0.16.3, one module per published module (`core`, `coroutines`, `reactor`, `netty`), with §6's blocks in their final
packages against the `a204323` `sdk-core` jar from which the classes they replace were removed. `./gradlew apiDump`
and a JDK 8 Java module (`javac -Xlint:all`) over every block's members found, before the §6 fixes they led to: Java
`new DeadlineExceededException("…")` → "constructor … cannot be applied to given types; required: String,Throwable"; a
Java `FailureHook` lambda throwing `IOException` → "unreported exception IOException"; a try-with-resources over
`Restorer.restore()`'s `AutoCloseable` → "unreported exception Exception … from implicit call to close()"; and, with
`Tracer` keeping `startSpan`'s default argument beside the new overload, a dump still holding `startSpan$default`. With
the shapes now in §6 every module compiles clean, the Java module compiles with the one lint warning above, every class
file is major version 52, the `core` dump lists each builder with the `org/dexpace/sdk/core/generics/Builder`
supertype, and a Java class calls `Retry.newBuilder()`, `new RequestOptions.Builder(RequestOptions.EMPTY)` and
`new DeadlineExceededException("…")`; run on JDK 8, `TokenRequest.of(list)` equals `TokenRequest.of` of an equal list,
keeps its scopes when the caller's list is mutated afterwards, and throws `UnsupportedOperationException` on
`getScopes().add(…)`. The Kotlin call `call.context.run { 42 }` resolves to the member `run(Runnable)`, not the
standard library's `run` ("Expression is unused", an error under `-Werror`), so a Kotlin caller expecting the block's
value gets `Unit`, and a Java `call.getContext().run(() -> out.write(1))` fails "unreported exception IOException"
(both led SD-47 to `restore()`, see the third run). The unresolved `java.util.Properties` §6.17 warns of
reproduces (`Unresolved reference 'util'`); without that line the sketch configures under `me.champeau.jmh` 0.7.4.

The same project, moved to SD-98–SD-103's names (`HttpTransport`, the nested `HttpPipeline.Builder` implementing
`org.dexpace.sdk.core.Builder` through an import alias, `config.Clock`, the three `RequestOptions.Builder` methods over
`config.Configuration`), compiles clean with the Java module, which implements
`HttpPlugin.install(HttpPipeline.Builder)`. With SD-99's marker (`@RequiresOptIn(level = ERROR)`, `@Retention(BINARY)`)
on an `object Futures` and on a top-level `closeQuietly` behind `@file:JvmName("Closeables")` in
`org.dexpace.sdk.core.internal`, and `nonPublicMarkers` set, `apiDump` lists neither (no `Closeables` class line either)
and a Kotlin call from another module without the opt-in fails `compileKotlin` with the marker's error; a Java caller is
not checked, which SD-99 states. Two prose shapes were compiled apart: `inline fun <R> fold(onAbsent: Supplier<R>, …)`
fails `-Werror` ("expected performance impact from inlining is insignificant"), and its non-`inline` form rejects a
caller's `fold({ return null }) { … }` ("'return' is prohibited here"); a `readTimeout` appended to
`JdkHttpTransport.create`'s `@JvmOverloads` parameters keeps the `(HttpClient)`, `(HttpClient, Duration)` and
`(HttpClient, Duration, DroppedHeaderLogging)` arities, adds a four-argument one and changes `create$default`'s
descriptor, and javac binds Java's `create(client, Duration.ofSeconds(1))` to the `responseTimeout` arity.

A third run, in the same project against the `a204323` jar with the classes SD-101 and SD-102 replace removed, added the
shapes §6.18 lists, the kit's surface of §6.15 (against stand-ins for `sdk-core`'s test fixtures, with junit-jupiter
5.10.2 and mockwebserver3 5.0.0), `sdk-instrumentation-otel` against opentelemetry-api 1.69.0, the names SD-47 and SD-80
decide (`CapturedContext.restore()`, `serverSentEvents`), typed `RetryContext`/`RedirectContext` properties, every SD-70
payload class with `CallPhase`, `HttpLogLevel.fromConfiguration` in `plugins`, and a second JDK 8 Java class
(`javac -Xlint:all`) calling every member of every §6 block the first one did not, subclassing both contracts and
implementing `Span` and `Tracer` with only their abstract members. Every module compiles clean, every class file is
major version 52 (the opentelemetry-api and mockwebserver3 jars' too), and the Java classes compile with only the
unused-resource lint warnings of their try-with-resources probes. Kotlin callers convert lambdas to both `fold`s; `fold`
written with `Function<T, R>` instead of `Function<in T, out R>` fails "type parameter 'T' is declared as 'out' but
occurs in 'invariant' position"; Java's `ServerSentEvents.readServerSentEvents(source)` fails "cannot find symbol" while
the dump keeps the line as `public static final synthetic fun`; a Kotlin file importing both adapters'
`serverSentEvents` compiles with one import aliased; `val n: Int = call.context.restore().use { 42 }` compiles. A probe
module on toolchain 8 with a `testImplementation` dependency on a module on toolchain 11 fails dependency resolution
("Dependency resolution is looking for a library compatible with JVM runtime version 8, but 'project :m11' is only
compatible with JVM runtime version 11 or newer"), which places SD-76's and §10.2's subclasses; and
binary-compatibility-validator 0.16.3 fails configuring the root project while `ignoredProjects` names a project not yet
included ("Cannot find excluded project kit in all projects", SD-4). At `a204323`, `HttpRetryOptions` with
`fixedDelay(-5 ms)` under `DefaultRetryStep` and a transport answering 503 then 200 returned the 200 after two sends,
while `baseDelay(-5 ms)` and `maxDelay(-5 ms)` threw `IllegalArgumentException` ("initialDelay must be non-negative",
"maxDelay must be non-negative") from `RetrySettings` (SD-54, §8.3).

A fourth run, in the same project, gave the payloads' and `RedirectContext`'s Boolean properties the `is` form of
styleguide rule 2.3 (`isSideCall`, `isReplay`, `isRetryAfterUsed`, `isCrossOrigin`, `isReplayed`, `isAheadOfExpiry`;
the dump read `isCrossOrigin ()Z` where it had read `getCrossOrigin ()Z`, which `apiCheck` failed on until `apiDump`),
read every getter of every payload class from a JDK 8 Java `EventHandler`, and compiled a Java `Interceptor` lambda that
holds `chain.getCall().getContext().restore()` in a try-with-resources around `chain.proceed(request)`, declaring only
`IOException`: all compile with only the unused-resource lint warning.

**B.2 Three approved shapes that do not compile.** Same compiler and flags on three minimal files: `HttpPipeline :
Sender` with `sendAsync(…, executor: Executor? = null)` → "accidental override: The following declarations have the same
JVM signature (sendAsync(…Executor;)…CompletableFuture;)"; `Order` with companion `@JvmStatic before(vararg)` and
instance `before(vararg)` → four "platform declaration clash" errors; `suspend fun Sender.send(request, options)` beside
the member → "this extension is shadowed by a member", failing under `-Werror`.

**B.3 Frames of a suspend chain that never suspends.** A Kotlin file with `runCall → redirectSlot → retrySlot →
loggingSlot → transportLeaf`, the leaf returning through `suspendCoroutineUninterceptedOrReturn` without suspending,
started with `startCoroutineUninterceptedOrReturn` on a 16-byte receiver; the same chain written as plain functions for
comparison. Allocation measured with `com.sun.management.ThreadMXBean.getThreadAllocatedBytes` over 2,000,000 calls
after 10,000,000 warm-up calls. Bytes per call (bare call / plain chain / suspend chain with a new completion / with a
shared completion): JDK 21.0.13: 16 / 16 / 16 / 16; JDK 11.0.33: 16 / 16 / 184 / 168; JDK 8u514: 16 / 16 / 224 / 232.

**B.4 `-jvm-default=no-compatibility`.** In a clone of `a204323`, `jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)` in
the root `KotlinCompile` block, `./gradlew apiDump`, `./gradlew build -x :sdk-shrink-test:r8Run`, `koverXmlReport`:
`sdk-core.api` −106 lines, `sdk-io-okio3.api` −1, 0 added; every test passes; line coverage 6,523/6,869 → 6,523/6,833.
Binary probe: consumers compiled against an `enable` build of a two-method interface run against a `no-compatibility`
build: a Java implementer not overriding the default, Kotlin implementers compiled with `disable` and with `enable`, and
a Java `invokevirtual` of a bridge the new build removed all run. Flag forms: `-Xjvm-default=all` is an error under
`-Werror` ("-Xjvm-default is deprecated"); `JvmDefaultMode` in `kotlin-gradle-plugin-api-2.4.0` has `DISABLE`, `ENABLE`,
`NO_COMPATIBILITY`. Re-run in full on a second clone, every task forced (`--rerun-tasks --no-build-cache`, in a UTF-8
locale, since the build cache could not load a class file named after a test with a non-ASCII character in the default
one): the same dump counts, 16 `$DefaultImpls` headers among the removed lines, 2,950 tests with no failure, and the
root report's LINE counter 6,523/6,833 (95.46 %); a fresh clone without the flag reports 6,523/6,869 (94.96 %). The
binary probe was widened with consumers compiled under `disable` and `enable` against the `enable` build and run on
the `no-compatibility` one: a Kotlin sub-interface adding its own default, a Kotlin class extending a library abstract
class whose inherited bridges the flag removes, `super.m()` calls into a removed bridge and into an interface default,
and a call omitting a defaulted interface parameter (it invokes the interface's own static `m$default`, which both
builds emit, never `$DefaultImpls`'s copy). All run; none references a library `$DefaultImpls` class (`javap -c`).

**B.5 Timeouts and aborts.** Java programs against a local server that sends headers at once and then a 6-byte body one
byte every 600 ms, or that delays its headers: OkHttp 5.0.0 with `call.timeout(1 s)` → the body read fails at 1,002 ms
(`InterruptedIOException: timeout`); JDK `HttpRequest.timeout(1 s)` on 11.0.33 and 21.0.13 → the body reads fully in
about 3.6 s. JDK `sendAsync(…).cancel(true)` and an interrupt of a thread in `send`: on 11.0.33 the server wrote the
whole response; on 21.0.13 the server's write failed. With the server writing 20 MiB after 800 ms of delayed headers
and the calling thread interrupted 300 ms in: on 11.0.33 an interrupted `send` threw `InterruptedException` while the
server stayed blocked writing for 10 s (no code holds the response to close it); `sendAsync(…).get()` whose
`InterruptedException` handler adds a `whenComplete` closing the response's body → the server's write failed (exchange
torn down); on 21.0.13 both tore it down. OkHttp `call.cancel()` from another thread 300 ms into a blocked
`execute()` → `SocketException: Socket closed` at 301 ms, `isCanceled = true`, interrupt flag clear.

**B.6 JMH and the gate.** In a clone of `a204323`: `me.champeau.jmh` 0.7.4 (latest on the plugin portal), jmh-core 1.37
(also 1.36 for the JDK 8 row), benchmarks over a fake transport lambda building a `Response` per call
(`HttpClient { r -> Response.builder().request(r).protocol(HTTP_1_1).status(OK).build() }`; B.11 returns a pre-built
one, as SD-5 specifies), escape analysis on, 3 × 1 s warm-up, 3 × 1 s measurement, one fork, `-prof gc`, the launcher
set through the task's `javaLauncher`. Results: M7. Without `slf4j-nop` at JMH run time every benchmark threw
`NoClassDefFoundError: org/slf4j/LoggerFactory` and the build passed (`failOnError` false by default). A
`verifyAllocations` task parsing `build/results/jmh/results.json`, wired into `check`: `./gradlew build --dry-run`
schedules it; it passes at the measured baseline with 1 B tolerance and fails with
a planted baseline `standardPipeline=700` ("760.0009 B/op > 700.0 + 1.0"); with 0 B tolerance it failed on `264.00015 >
264.0`. `JMHTask` is `@DisableCachingByDefault`, so it runs on every CI build.

**B.7 Virtual-thread path from a Java 8 module.** A `testOnJdk21` `Test` task registered in `sdk-core` with the test
source set's classes and runtime classpath and a JDK 21 `javaLauncher`; a test reaching
`Executors.newVirtualThreadPerTaskExecutor` and `Thread.isVirtual` by reflection reported a virtual thread on 21.0.13.1
and was skipped by `assumeTrue` on the default JDK 8 task.

**B.8 Host spellings and the origin comparison.** A Kotlin program compiled with the B.1 compiler against the
`sdk-core` jar built at `a204323`, `okhttp-jvm` 5.0.0 and `okio-jvm` 3.15.0, run on JDK 21.0.13. For each host
(`ıbm.example`, `İbm.example`, `Key.example` with U+212A, `straße.example`, `API.EXAMPLE.com`, `ibm.example.`) it
printed Kotlin `equals(ignoreCase = true)` against the ASCII spelling, `lowercase()`,
`"https://<host>/".toHttpUrl().host` (the parser `OkHttpTransport`'s `Request.Builder.url(String)` uses), `URL.host`,
`URI.host` and `IDN.toASCII`: the M13 values. Then
`HttpPipelineBuilder(t).append(DefaultRedirectStep()).append(KeyCredentialAuthStep(KeyCredential("secret",
HttpHeaderName.fromString("X-Api-Key")))).build()` over a lambda transport answering the first request 302 with a
`Location` of `https://ıbm.example/next` (added through `Headers.Builder.addUnsafeNonAscii`, the path both transports'
response adapters use for inbound values) recorded two requests, both with `X-Api-Key=secret`. A second program
compared every code point from U+0080 to U+10FFFF (surrogates skipped) with each ASCII letter by
`Char.equals(ignoreCase = true)` and lowered it with `lowercase()`, on JDK 8u514, 11.0.33 and 21.0.13 alike, and a third
printed OkHttp's host for U+017F, U+212A, U+0131 and U+0130 (the M13 values).

**B.9 Pinned-thread traces on JDK 21.** A Java program run on 21.0.13 with `-Djdk.tracePinnedThreads=full`, with
`System.out` redirected to a buffer before the virtual threads start: a virtual thread sleeping 20 ms inside
`synchronized` three times from one call site, then one entering and leaving `synchronized` without parking. The
buffer held one trace (`reason:MONITOR`); without the property it held nothing. So the trace goes to the `System.out`
current when it is printed, a monitor released before any park prints nothing, and one stack prints once per JVM.

**B.10 The JDK client's re-send on a dropped connection.** A Java program with a raw `ServerSocket` that reads each
request and closes the socket without writing a byte, and `HttpClient` (HTTP/1.1) sending a GET and then a POST with a
body, on a fresh connection and on a pooled one (after a keep-alive 200), each request counted by the server. JDK
11.0.33 and 21.0.13 alike: the GET reached the server twice and failed with `IOException: HTTP/1.1 header parser
received no bytes` (on the pooled connection the re-sent GET was answered 200), the POST once. Linux 6.18, 4 cores.

**B.11 The engine's per-call allocation.** In a clone of `a204323`, B.6's module with its fake transport returning one
pre-built `Response`, benchmarks of today's `bare`, `HttpPipeline.of`, the same with a 30 s `timeout`, one
`HttpStep(POST_RETRY)` passing the request on, `DefaultRedirectStep` + `DefaultRetryStep`, and
`toAsync(Runnable::run).sendAsync(request).join()` (`execute` there does not compile: `AsyncHttpPipeline` has none).
Beside them, three Kotlin prototypes of the new synchronous path over the same transport, each with a 200 response that
neither redirects nor retries. As §6.2 first described it: one `suspend fun proceedFrom(stage, request)` dispatching by
`when` over [ATTEMPT hook, secret check, transport] and [Redirect, Retry, secret check, transport], started through a
`suspend` lambda; the `Call` holding a `ReentrantLock` and a region list the transport stage enters; the secret check
building lower-cased origin strings for the trust root and the target. The same frames over the budgeted `Call` (no
lock, list or string). As §6.2.3 budgets it: a descent function whose only `suspend` call is a tail call runs the hook,
the field-by-field origin comparison and the blocking transport inline, Redirect and Retry each take a frame, the call
starts from a static function reference with the `Call` as receiver, and the transport stage records its thread in one
`Call` field. `./gradlew :sdk-benchmarks:jmh -PjmhJdk=<11|21>` with and without `jvmArgsAppend
-XX:-DoEscapeAnalysis`, B.6's iterations, on JDK 11.0.33 and 21.0.13: M14. The prototypes model the allocations of a
call that ends without suspending; cancellation, events and deadlines add no object there (§6.2.3).

**B.12 The per-call state under concurrent cancellation, and the body watchdog.** A Kotlin file compiled with the B.1
compiler (`-jvm-target 1.8`) models §6.2.3's per-call state and races each transition against a cancel: two threads
released by a `CyclicBarrier`, each spinning a random number of iterations below 400, 100,000 rounds per model, run on
JDK 8u514, 11.0.33 and 21.0.13 (4 cores). (A) A thread enters a region by compare-and-set on the owner field and leaves
it while a cancel publishes a region table with a `ReentrantLock` and, under it, snapshots the table's threads and
interrupts them; the leaving thread, its compare-and-set failed, leaves under the lock and clears only what the cancel
recorded. Interrupts found on the thread after it left: 0 on each JDK, with the table published holding its lock and
with the lock taken after publishing (a `Thread.yield()` between the two). (A2) The thread's flag set before it enters:
counting every `interrupt()` call as delivered lost that flag in 1,000 of 1,000 rounds on each JDK; counting only a flag
found clear and set, in none. (B) A leaf records itself in the call while a cancel sets the flags and
resumes the leaf it reads; the stage never completes: without a re-read of the flags after recording, 99,250, 97,997
and 97,964 leaves stayed suspended; with it, none. (C) An `onAbort` registration against a cancel firing the hooks: a
list allocated on the first hook beside an aborted flag left the hook unrun 42, 39 and 30 times; one field swapped by
compare-and-set to a marker, 0 (no hook ran twice in either). (D) The engine's delivery against a cancel: each side
reading the other's flag, then writing its own, both acted 9, 27 and 15 times; one compare-and-set on one flags word,
0. Its eight 100,000-round models and A2 ran in 71 s on JDK 21.0.13 (`time java … RacesKt 100000`), about 9 s per
100,000 rounds. A Java program on the same three JDKs probes SD-104's executor: a default-policy
`ScheduledThreadPoolExecutor` never shut down kept its thread 3 s after its last task; with
`allowCoreThreadTimeOut(true)` and a 1 s keep-alive, a task due at 3 s fired at 3,001–3,002 ms, no thread was left 1.5 s
later, a later task started one again, and a cancelled 30 s task left neither a thread nor a queued task; `schedule`
after `shutdown()` threw
`RejectedExecutionException`. Forcing a reused task to start at read N's deadline and stall until read N + 1 was armed:
read N's `cancel(false)` returned `true` although the task was running, and a task checking an "armed" flag then closed
the stream under read N + 1 before its deadline; one claiming the recorded deadline by compare-and-set did not. A third
Java program (JDK 11.0.33 and 21.0.13) against a `com.sun.net.httpserver` server that sends headers, one body byte, then
stalls 5 s: with a reader blocked on the second byte, another thread's `cancel(true)` on the completed `sendAsync`
future returned `false` and the read returned the server's byte at 4,989 and 4,990 ms; closing the body `InputStream`
instead failed the read with `IOException: closed` at 306 and 304 ms (SD-32). Run from that thread, one hook holding
only the native future, which cancels it when it is incomplete and the runtime is JDK 16 or later and otherwise closes
the body of the response the completed future holds, failed the read at 308 and 302 ms; given a server that held its
headers 3 s, the same hook run at 300 ms left the future incomplete on 11.0.33 and completed it on 21.0.13 (SD-32).
A fourth Java program (JDK 11.0.33 and 21.0.13) composes SD-27's steps, its region table a `ReentrantLock` over the
threads inside and the threads delivered to, delivered meaning found clear and set. (1) A worker in a region, held in an
uninterruptible wait as OkHttp's socket read holds it, and an `onAbort` hook that interrupts that worker: with the hook
run before the cancel's snapshot, the snapshot found the flag set and did not count it delivered, and with the hook
run after the worker left, nothing cleared it; either way the worker's next task saw an interrupt, on both JDKs. (2) A
thread inside a region running the cancel itself: interrupting every thread inside made a 1 ms sleep after the cancel,
standing for a hook in the unwind, throw `InterruptedException`; skipping the running thread, it slept. (3) A thread
blocked in `CompletableFuture.get()`, 2,000 rounds per order: interrupted and then cancelled, it threw
`CancellationException` in 1,652 (11.0.33) and 1,675 (21.0.13) rounds, its flag set, and `InterruptedException` in the
rest; cancelled and then interrupted, `CancellationException` in all 2,000. (4) `schedule` on a
`ScheduledThreadPoolExecutor` after `shutdown()` threw `RejectedExecutionException`.

**B.13 Authorities two parsers split.** Java programs compiled with JDK 8 `javac` against `okhttp-jvm` 5.0.0,
`okio-jvm` 3.15.0 and the `a204323` jars of `sdk-core`, `sdk-transport-okhttp`, `sdk-transport-jdkhttp` and
`sdk-io-okio3`, with `mockwebserver3` and `okhttp-tls` 5.0.0, run on JDK 8u514, 11.0.33 and 21.0.13. The first resolved
eight references against `https://api.example/v1/items?page=1` with `URL(base, ref)` and `URI.resolve` and printed
`URL.host`, `URL.userInfo`, `URL.authority`, `HttpUrl.get(url.toExternalForm()).host()` and `URI(toExternalForm()).host`
(M15's values; with `%5C` in place of `\`, and for `https:evil.example/p`, all three read `api.example`; a tab before
the `@` reads `api.example` in `URL` and OkHttp, and `URI` and 21.0.13's `URL` reject it). The second ran a
`Paginator` (`LinkHeaderPaginationStrategy`, two pages) over
`HttpPipelineBuilder(t).append(KeyCredentialAuthStep(KeyCredential("secret-key", X-Api-Key)))` with `t` a BYO
`OkHttpTransport` and then a BYO `JdkHttpTransport`, each trusting a `HeldCertificate` for `localhost` and `127.0.0.1`,
against two HTTPS `MockWebServer`s; page 1's `Link` was `<https://127.0.0.1:<B>\@localhost:<A>/p2>; rel="next"`. Over
plain `http` the step refuses to stamp (AUTH-28), which is why the servers use TLS. A third printed `URI.resolve`'s
and `URL`'s reading of `https:evil.example/p` against `https://api.example/x`, and of `https:api.example/x`, with
OkHttp's host for each; a fourth printed `URI.resolve`'s and
`URL`'s reading of the two-`@` authority and OkHttp's. The first was re-run on JDK 17.0.21, which reads as 8u514 and
11.0.33 do. A fifth implemented SD-40's rule as written (the authority scan, one `@` at most, the ASCII-only fold, the
default ports) and resolved 65 hostile spellings with `URL(root, spelling)` against six trust roots
(`https://api.example/v1/items?page=1`, `http://api.example/`, `https://api.example:8443/`, `https://[::1]/`,
`https://[fe80::1%25eth0]:8443/`, `https://user@api.example/`); for each spelling the rule called same-origin as its
root it compared `HttpUrl.get(url.toExternalForm())`'s and `url.toURI()`'s scheme, host and port with the root's, and
counted a mismatch where neither refused the URL (none on JDK 8u514, 11.0.33, 17.0.21 or 21.0.13); it then did the same
for the spellings `a204323`'s `CrossOriginRedirectMarker.isCrossOrigin` comparison (scheme and host
`equals(ignoreCase = true)`, effective ports) calls same-origin (M15). A sixth prototyped §10.5's URL corpus: its rows
over its seven roots, resolved by `URL(root, spelling)` and, where `URI.resolve` accepts them, by that too; SD-40's
scan and fold, SD-41's strip and a model of SD-70's redactor as written; assertions (a)–(d) against
`HttpUrl.parse` and `URI`; then each plant of §10.6's URL rows in turn, and a redactor writing `/` for every path,
with (d) comparing the path and without it (M15).

**B.14 Exception messages from the transports.** The B.13 classpath: `JdkHttpTransport.builder().build()` and
`OkHttpTransport.builder().build()` each executed `https://localhost:1/search?q=a b&api_key=planted`,
`https://ıbm.example/x?api_key=planted`, `https://a@b@localhost:1/x?api_key=planted`,
`https://exa mple.com:1/x?api_key=planted` and `https://u:p@localhost:99999/x?api_key=planted`, printing each cause
chain's classes and messages (M16), on JDK 11.0.33 and, for the JDK transport, 21.0.13.

**B.15 A 407 from the origin inside a tunnel.** One `MockWebServer` with `useHttps` acting as the proxy: a `CONNECT`
answered `inTunnel()`, then inside TLS a 407 with `Proxy-Authenticate: Basic realm="origin"`, then a 200. The client
was `OkHttpTransport.builder().proxy(ProxyOptions(HTTP, <server>, [], "proxy-user", "proxy-password"))`, and
`JdkHttpTransport.builder()` with the same options, its JVM trusting the server's certificate through
`javax.net.ssl.trustStore`; the request `GET https://localhost:4443/after-redirect`. Recorded: the `CONNECT` and both
in-tunnel requests with their `Proxy-Authorization` (M17). Then a BYO `OkHttpClient` whose `proxyAuthenticator` returns
`null` unless `response.request.method` is `CONNECT` or `route.requiresTunnel()` is false, otherwise the managed
lambda's logic: two recorded requests, the 407 returned. Re-run on JDK 17.0.21 alike. The JVMs ran with
`jdk.http.auth.tunneling.disabledSchemes` cleared; the JDK's handling was re-run with its default (`Basic`) over a BYO
`java.net.http.HttpClient` with `ProxySelector.of(<server>)` and an `Authenticator` recording each request's requestor
type, host and port, on JDK 11.0.33, 17.0.21 and 21.0.13 alike. Then, with no proxy credentials configured, a request
carrying `Proxy-Authorization: Basic …` of its own through the same proxy, over the managed and a BYO client of each
transport, under both settings of that property; and a POST with a 13-byte one-shot `InputStream` body through the
managed JDK transport, its origin answering 407 inside the tunnel (M17). Last, a request carrying
`Proxy-Authorization: Bearer …` over each route, one `MockWebServer` recording it: direct `http`, direct `https`
(`useHttps`), `http://origin.invalid/x` through it as a plain proxy, and `https://localhost:4443/x` through it as a
tunnelling proxy; over the managed and a BYO client of each transport (BYO with `Proxy.NO_PROXY` or
`HttpClient.Builder.NO_PROXY` when direct), on JDK 11.0.33 and 21.0.13 under both settings of the property (M17).
Then plain `OkHttpClient`s whose last network interceptor removes the header when `chain.connection().route()`
tunnels, a recording one before and after it, over the same routes with HTTP/2 too, and with a `proxyAuthenticator`
answering every 407 against the in-tunnel 407 above; and a direct `java.net.http` request carrying the header, with
and without `jdk.httpclient.allowRestrictedHeaders=proxy-authorization` (JDK 11.0.33 and 21.0.13; M17).

**B.16 A JDK client's `authenticator()`.** `JdkHttpTransport.create` over `java.net.http.HttpClient`s with
`followRedirects(NEVER)` and `NO_PROXY`: one whose `Authenticator` answers every request (recording its requestor type,
host and URL), one that answers only `RequestorType.PROXY`, and none; then `JdkHttpTransport.builder().proxy(…)` with
proxy credentials and `localhost` as a non-proxy host. A `MockWebServer` answered 401 with
`WWW-Authenticate: Basic realm="b"` (then 200), or 200 then 401; each request was sent with and without a caller-set
`Authorization: Bearer …`, and the recorded `Authorization` of every server request printed (M18), on JDK 11.0.33,
17.0.21 and 21.0.13. Then `JdkHttpTransport.builder().proxy(ProxyOptions(HTTP, <server>, [], "proxy-user",
"proxy-password"))` against B.15's proxy answering the `CONNECT` with 407 `Proxy-Authenticate: Basic` (`inTunnel()`),
then `inTunnel()`, then 200, requesting `https://localhost:4443/x`, with the JDK's default
`jdk.http.auth.tunneling.disabledSchemes` and with it cleared, printing the failure's stack (M18). Then the same proxy
answering every `CONNECT` with that 407, through a bare `java.net.http.HttpClient` (no authenticator, and one answering
Basic; `body()` and `Proxy-Authenticate` printed), the managed JDK transport with and without credentials, a BYO JDK
client without an authenticator, and OkHttp's managed builder with and without credentials; and a plain HTTP proxy
answering a forwarded `GET` with 407, through the same clients (11.0.33 and 21.0.13, both settings; M18).

**B.17 `UrlRedactor`'s bypasses.** `UrlRedactor.redact(URL(…))` and `redactUrlValue(…)` from the `a204323` jar over
URLs carrying `S3CR3T` as userinfo (one and two `@`), a bare query, a `;`-joined pair behind `api-version`, a bare
fragment, a `\` authority and a `key=value` query, on JDK 8u514 and 21.0.13 (M19); then over `//u:S3CR3T@h.example/x`
and `https:u:`, `https:/u:`, `https:\\u:` and `https:///u:S3CR3T@…` spellings with no authority, printing
`URL.authority`, `URL.userInfo` and OkHttp's host, user and password beside each output (JDK 8u514, 11.0.33 and
21.0.13); and `OkHttpTransport.builder()` and `JdkHttpTransport.builder()` executing `http:/u:S3CR3T@localhost:<port>/p`
against a `MockWebServer`, printing the recorded request line and headers and the JDK transport's cause chain (JDK
11.0.33 and 21.0.13).

**B.18 Allocation counts the JIT cannot move, and the engine's per-call objects.** In a copy of B.11's module, the
benchmarks run from its JMH jar (`java -jar … -f 1 -prof gc -jvmArgsAppend "<flags>"`) on JDK 21.0.13: today's
redirect + retry with `-XX:-DoEscapeAnalysis` alone after `-wi 1 -w 200ms -i 2 -r 200ms` (twice) and after `-wi 3 -w 1s
-i 3 -r 1s`; then B.11's benchmarks and the six below with `-XX:-OptimizeStringConcat` added, after both iteration
settings (both on JDK 21.0.13, the short one on JDK 11.0.33 too): M20. The six: B.11's budgeted prototype with a 96 B
`Call` holding the fields §5.2 names but the suspended leaf and the fork owner (flags through an
`AtomicIntegerFieldUpdater`) and a transport stage that checks the
flags and the deadline, reads `remaining()` and registers one pre-built `onAbort` hook per attempt, the hook stored in
one field (one hook, and redirect + retry), in a list created at the first hook (the same two), or not registered (one
hook); and the field variant with the delivered `Response` rebuilt around a wrapping body that holds the `Call`, over a
transport returning a pre-built `Response` with a pre-built body (one hook). Then the same prototype with the `Call`
§5.2 describes in full (the suspended-leaf and fork-owner fields added; the hook field swapped by compare-and-set
through an `AtomicReferenceFieldUpdater`, holding nothing, one hook, a copy-on-write `Runnable[]` or a shared marker,
and swapped back to empty at a superseded attempt's end; the region field entered and left by compare-and-set;
delivery by compare-and-set on the flags word; the secret check as SD-40's allocation-free comparison), its transport
stage registering one or two pre-built hooks per attempt, the list and wrapping-body variants as above, and fast path 1
taken after SD-40's authority scan, all in one run with the short settings on JDK 21.0.13 and 11.0.33, with the earlier
one-hook prototype in the same run (168 B on both); then, with the same settings and JDKs, the gate's `async` over it
(a `CallFuture` extending `CompletableFuture` that is the coroutine's completion, the driver in its context and the
executor's first task, and an MDC capture and restore that each return a shared object when `slf4j-nop`'s MDC holds
nothing; `sendAsync(…).join()` on a direct executor over the empty pipeline), beside today's `toAsync(Runnable::run)`
(112 B in the same run): M22. Exact attribution: the one-hook call of both prototypes and the full one's two-hook call,
each run 20,000 times, then 1,000,000 times between two `GC.class_histogram -all` taken through the
`DiagnosticCommand` MBean, under `-XX:+UnlockExperimentalVMOptions -XX:+UseEpsilonGC -Xmx6g` and M20's flags, the
difference divided by the calls; and the earlier one-hook prototype under JMH's `-prof jfr`, its
`jdk.ObjectAllocationSample` weights summed by class: M22. Then, in one run with the short settings on each of JDK
21.0.13 and 11.0.33, the full prototype with a sync driver of two fields (the owner thread and a slot holding a
resumption or the result, parked on with `LockSupport`), over the blocking fake and, for one hook and redirect + retry,
over a fake whose `executeAsync` returns a new `CompletableFuture` subclass that completes on the thread registering its
first `whenComplete` callback, right after the registration, so the leaf takes its whole suspended path on one thread
(recorded, registered, re-read, resumed through the driver); `sendAsync` over the empty pipeline, one hook and
redirect + retry, the fake returning a new `CompletableFuture` that the benchmark completes after `sendAsync` returned,
the leaf handed to the executor as the resumption task or wrapped in a task of its own; today's
`AsyncHttpPipeline.of`, with one `AsyncHttpStep` and with `DefaultAsyncRetryStep`, over the same fake; and a
`CompletableFuture` completed and joined alone, the fake's own 24 B; and, apart, a task holding a field, scheduled 30 s
out on a one-thread `ScheduledThreadPoolExecutor` with `setRemoveOnCancelPolicy(true)`, then its field cleared and its
future cancelled. The suspended calls were counted by class as above, and a `CompletableFuture.get` that blocks
until a second thread completes it, 2,000 times between two histograms on each JDK: M23. Then, in one run with the
short settings on each of the two JDKs, that prototype over the blocking fake with one hook; with one interceptor
calling `chain.proceed(chain.request)`, its `Chain` holding the engine, the `Call`, the stage and the request, each
`proceed` installing a new parking driver and starting the rest of the call from a static function reference, the
interceptor called from `descend` and, separately, from the frame function; with an outer pipeline of one hook whose
transport stage enters its region and runs an inner one-hook pipeline's call, given the outer deadlines and registered,
then removed, in a region table the registration put in place of the outer's region field (a `ReentrantLock`, a list
of threads and one of registrations), the same without the registration, the same with one `onAbort` hook holding the
inner call's response registered on the outer call once that call returned it, and the same with the inner call's
cancel registered instead as one `onAbort` hook of the outer call, never removed; and `a204323`'s pipeline with one
`HttpStep`, with two, and with one whose `HttpClient` is another such pipeline (cast to `HttpClient`, since the
`HttpPipeline` constructor of `HttpPipelineBuilder` copies the steps instead): M24. Last, the shape of §6.2's
100,000-race row of a cancel against the engine's delivery, over that prototype: per race an async call on a direct
executor awaits a stage not yet complete, then a second thread completes the stage while a third cancels the call
(flags, leaf, compare-and-set, hand-off), the two aligned by a `CyclicBarrier` or by spinning on a volatile counter,
with Kover 0.9.8's agent attached as Gradle attaches it (`-javaagent:kover-jvm-agent-0.9.8.jar=file:<args>`, the
arguments of `sdk-core`'s `test` task at `a204323`) and without, JDK 8u514 and 21.0.13: 1.8–5.1 s per 100,000 with the
barrier, agent or not, and 0.16–0.29 s spinning, 0.28–0.62 s with the agent.

**B.19 Reproductions and test seams at `a204323`.** In a clone of `a204323`, scratch test classes in `sdk-core`'s and
`sdk-transport-okhttp`'s test source sets, run with `./gradlew --offline :<module>:test --tests '<FQCN>' --rerun` on
the build's JDK 8 test toolchain. Over a lambda `HttpClient` recording each request: #228 (`X-Api-Key=secret` on the
302 target), the M13 lookalike (`ıbm.example` the same), #268 (the template's `Authorization` on the `rel="next"`
page on another host; for a `file:` link, the paginator sent it, and the `IllegalArgumentException` the lambda threw in
OkHttp's words failed the walk instead of ending it), #244 (a `KeyCredentialAuthStep` subclass's challenge hook ran
once for the `http` redirect target's 401 and the replay carried its credential), #246 (the 303's next hop `POST` with
the body). #247: `DefaultAsyncRetryStep` with default options over a `ScheduledThreadPoolExecutor(1)`, a 429 with
`Retry-After: 86400`, then `cancel(true)`: `getQueue()` still held one live task with `getDelay` 86,399 s. #235:
`AsyncHttpPipelineBuilder(OkHttpTransport.create(client)).throwOnHttpError()` against `mockwebserver3` (headers
delayed 500 ms), `cancel(true)` once the server took the request: after the call ended, `client.connectionPool` held
1 connection and 0 idle; the control closing the response instead held 1 and 1. #476: its own `ZeroReadBodyLoopTest`:
four timeouts; with `bufferErrorBody`, `ResponseHandler.empty()` and `bodySnapshot` throwing on a `0` read, the fourth
(the Okio adapter's spin, #323) still timed out. `SdkInfo.sdkVersion` printed `unknown` in `sdk-core`'s test task and
`0.0.1-alpha.1` in `sdk-transport-okhttp`'s. On a host whose environment sets `HTTPS_PROXY`,
`ProxyOptions.fromConfiguration(Configuration.builder().build())` with `https.proxyHost`/`https.proxyPort` set as
system properties resolved to the properties' proxy. A second clone, the same way, each class reporting what `a204323`
does: over lambda clients, #245 (a 302 to `file:///etc/passwd` behind `DefaultRedirectStep`: the transport received
`file:/etc/passwd`, its `IllegalArgumentException` surfaced, the 302's body closed once), #239 (`BearerTokenAuthStep`, a
401 carrying `WWW-Authenticate: Basic realm="api"` and a second line `Bearer error="invalid_token"`: the 401 returned
after one request and one token fetch), #237 (`AsyncPaginator.collectAllAsync()` cancelled while page 1's future was
pending: that future was not cancelled, and completing it with a `rel="next"` link sent page 2), #259
(`interruptibleFuture` on a direct executor, called from an interrupted thread: the flag was clear afterwards), #220 (an
`AsyncAuthStep` subclass whose challenge hook returns the request with a one-shot `InputStream` body that does not
support `mark`: two requests reached the transport, the 401's body was closed once, and the future failed with the
body's "writeTo was already called" error); against `mockwebserver3`, #221 (in `sdk-transport-jdkhttp`'s test task, JDK
11.0.33: a 10-byte body throttled to 5 bytes per 3 s under a 1 s call `timeout` was read whole at 3,114 ms, no
exception), #276 (`OkHttpTransport.builder().build()`, six `executeAsync` calls to one host whose dispatcher holds each
request until all six arrived or 3 s pass: five had arrived at 2 s, the sixth after the holds ended, 3,217 ms in all),
OkHttp 5.0.0 itself (a call an application interceptor held until `call.isCanceled()`, cancelled from another thread at
300 ms: `execute()` threw `IOException: Canceled`, so SD-30's `exit()` branch is reached only in a race after OkHttp's
own check), and a plain `http` request through the managed OkHttp builder's proxy with proxy credentials, the proxy
answering 407 then 200 (the second request carried `Proxy-Authorization: Basic …` and the 200 was returned, SD-31's
second arm), and OkHttp 5.0.0 clients with `retryOnConnectionFailure` on and off sending a GET and a POST with a byte
body to a `mockwebserver3` response with `onResponseStart(SocketEffect.CloseSocket())`: on a fresh connection each
reached the server once and failed with an `IOException` either way; on a connection a first 200 left pooled, twice
(the re-send answered 200) with the setting on and once with it off (§10.3's dropped-connection row). A third clone,
the same way, ran more of the reproductions the issue ledger marks probed, each failing as its Proof cell says: #218,
#219, #222, #223, #238, #266 (async half), #281, #282, #283, #291, #320 and #477 (its own test) in `sdk-core`, #324 in
`sdk-async-reactor` and #234 in `sdk-async-coroutines`; #264 is JDK 8 `javac` compiling a Java
`InstrumentationContext` and a `TraceId.getNOOP()` call against `sdk-core`'s classes. A fourth clone, the same way, ran
#236, #248, #249, #254, #257, #258, #262, #265, #284, #285, #302, #314, #316 and #318 in one `sdk-core` test class, and
#487 in a run of its own, since the scheduler thread it reads is created once per JVM; each failed as its Proof cell
says. A fifth clone, the same way, ran #107, #252, #263, #297 and #312 in one `sdk-core` test class (#252 as
2,000 races of an interrupt sent as the transport completes the future), #279 in `sdk-transport-okhttp`, #270 in
`sdk-async-netty`, #271's coroutine half in `sdk-async-coroutines`, and #243 in `sdk-transport-jdkhttp` on JDK 11.0.33
against a `ServerSocket` writing a 64 MiB body; each failed as its Proof cell says. A sixth clone, the same way, ran
#230, #313 and #260 in one `sdk-core` test class (#260 as 2,000 races of a close from another thread against a reader
of a 4,000-event stream held in an Okio buffer) and #271's `Mono` half in `sdk-async-reactor` (2,000 races of a
subscription disposed as the source future completes), all on JDK 8u514; each failed as its Proof cell says. A
seventh clone, the same way, ran #292, #294, #317 and #488 in one `sdk-core` test class on JDK 8u514 (#488 as 2,000
rounds of 16 threads appending to one `ArrayList`) and #325 in `sdk-async-virtualthreads` on JDK 21.0.13; each failed
as its Proof cell says.

**B.20 The per-call state over every interleaving.** A Java program (JDK 21.0.13) models §6.2's per-call state as the
text at `e2bddca` states it, each shared access one atomic step: the flags word set by compare-and-set, the leaf field,
each leaf's state and timer, the region field and table (its `ReentrantLock`, the threads inside, the threads delivered
to), the hook field, the drivers' hand-off (a one-thread executor that may reject; the sync driver's one-slot mailbox
and timed park) and the fork and side-call registrations. Its actors are the engine thread, a canceller completing the
future in each way or a parent's cancel, the transport completing the stage or never, the scheduler's timer, a foreign
interrupter, a second thread in a region and a fork. A depth-first search visits every interleaving of 34 scenarios of
§10.9's kinds, states deduplicated by content (289,907 states), and checks §10.9's 15 rows in each. Four rows failed: a
`Response` the stage delivered after the leaf had ended at its re-read, or between the fast check and that re-read, was
never closed (10 scenarios); an aborted call's hook never ran and its exchange was never released when the engine,
having seen the abort at the re-read, dropped the failed attempt's hooks before the cancel fired them (16); a timer
armed after a cancel won between the leaf's record and its arming, or `delay`'s backoff task scheduled then, still held
its leaf when the call ended (8); a rejected `schedule` ended the leaf at once while the cancel it called resumed the
same continuation through the driver (4). With SD-25 (6)'s order (register, then re-read), SD-25 (7)'s check after
arming, SD-26's leaf that goes on after a rejected `schedule` and SD-27's hooks kept until the next attempt, no row
fails (292,025 states), and each of 18 plants, §10.9's and the earlier reviews' fixes reverted, fails its row. So do
the three §10.9 gained after `e2bddca`, run in the same program: a lost attempt's hooks fired after its resumption is
handed to the driver (an attempt abort reaches the next attempt's hook and the delivered response), the flag restored
after any cancel (a parent's cancel leaves it set) and a registration that skips the cancelled check. Lincheck
4.0's `runConcurrentTest` (5,000 invocations) over SD-27's region handshake built from a field-updater compare-and-set,
a `ReentrantLock` and `Thread.interrupt()`, a worker entering and leaving a region and then reading its flag against a
cancel, found no failure on JDK 8u514, 11.0.33, 17.0.21 and 21.0.13; with the exit's lock removed it reported the stale
interrupt on the first three and missed it on 21.0.13, where it warned that it could not read a field's offset.

The program was then checked against the text at `344b327` and extended to the cells it had not reached. Three of its
steps differed from the text and were corrected first: SD-33's check now also applies to a JDK `get()` that returns a
response on an interrupted thread, the JDK hook registers once its native future exists (both orders are explored), and
a JDK wait clears the flag as it throws, a step before SD-29 restores it. New scenarios: the sync caller's thread in
both shapes of region against its own interrupt and a parent's cancel, under a `FailureHook` mapping every
`IOException`; an interceptor whose `proceed` parks a nested driver, or that waits itself; and, in a second program over
two calls' state, a nested pipeline's call under `asTransport()` inside its outer call's region, with its sync driver, a
JDK-shaped or an OkHttp-shaped transport (uninterruptible, with its watchdog), its own Retry (one re-send after a
backoff), the outer call's cancel, and the outer call's attempt and call deadlines passing on a clock. At `344b327` (59
and 18 scenarios, 928,852 and 59,904 states), rows failed in 26 scenarios: the hook's exception reached an interrupted
sync caller while its transport (2; SD-33's cancel fixes it) or its interceptor (1) waited; the nested driver took the
interrupt of the scheduler's deadline cancel as its caller's and ended the call with `InterruptedIOException` (4), and,
clearing the flag to park, lost an interrupt the thread had before (4); a JDK wait's consumed flag read clear by a
cancel was cleared at the region's exit (3); the outer call's cancel returned with its nested call not cancelled (8),
whose OkHttp exchange, against a server that never answers, never ended (1); the nested call's Retry backed off for a
re-send after the outer attempt deadline had passed (8). With SD-26's nested driver, SD-27's bound-call registrations,
SD-33's check at every region's end of a call not yet aborted, SD-55's give-up at a parent's attempt deadline and
ASYNC-4's stated limit, no row fails (729,213 and 79,135 states), and each of 31 plants, these fixes, SD-33's check and
§10.9's earlier fixes reverted, fails its row.

Lincheck's time, on JDK 8u514 without Kover's agent, from one JVM, on a four-core machine shared with other work: the
region probe above took 2.8 s for one invocation and 28 s for 10,000, its planted exit failing within 100; a
three-thread scenario over §B.18's engine prototype (an async call on a direct executor awaiting a stage, a second
thread completing the stage, a third cancelling as `Call.cancel` resumes a leaf) took about 5 s to start, then 6.7 s
per run of 1,000 invocations and 18 s per run of Lincheck's default 10,000 (§10.9), and, the JVM warm, 2.7–3.1 s per
run of one invocation and 4.5–4.8 s per run of 100 or of 200: a `runConcurrentTest` call costs seconds whatever its
invocations
(one over a two-thread block incrementing an `AtomicInteger` took 0.5 s), and Lincheck 4.0, attached at run time,
installs and removes its instrumentation in each call (`withLincheckJavaAgent`).

So §10.9's scenarios were measured on a Java prototype of the per-call state built from the engine's primitives (the
flags word, region field and hook field as field-updater compare-and-sets, the region table's `ReentrantLock`,
`Thread.interrupt()`, a leaf extending `AtomicInteger` that is its stage's `whenComplete` callback, a scheduler whose
tasks the scenario inspects), on JDK 8u514 under the same conditions. Ten scenarios of two or three threads, each a
race §10.9 lists, every plant reverting one fix: in each of 10 JVMs at 200 invocations every plant failed, and at the
same invocation in all ten (the leaf's re-read dropped at 4, re-read before registering 12, no check after arming 31,
check-then-write 10, hooks in a list beside a flag 12, hooks dropped on failure 11, an exit without the lock 39, every
`interrupt()` counted delivered 12, the exit's lock taken by `lock()` 76, a registration without the cancelled check 4,
without the owner check 2), since Lincheck seeds its search with `Random(0)`; the ten clean scenarios at 200 invocations
took 40.3–41.8 s in one JVM over three runs, each call 2.4–3.0 s before its first invocation. A check-then-write written
with `getAndUpdate`, `updateAndGet` or `accumulateAndGet` (field updater or `AtomicInteger`), or `getAndAccumulate`
(field updater, JDK 8u514), passed all 108 interleavings Lincheck explored before reporting its search complete, on
JDK 8u514 and 17.0.21, and failed within 10 written with `compareAndSet` or `getAndAdd`. The invocation a plant fails
at does not move with the count or the scenarios run before it in the JVM: the `lock()` plant failed at 76 with counts
of 77, 100, 200 and 1,000 and after two or three other scenarios, and the exit without the lock at 39 with 40 and 100.
The prototype taking the exit's lock with `lock()`, which SD-27 did not then rule out, failed the prior-flag row at
invocation 98 with no plant: the exit queued on the lock while the cancel held it, and a thread waiting in
`ReentrantLock.lock()` reads as not interrupted until it acquires the lock, when its flag is restored (200 of 200 waits
each on JDK 8u514, 11.0.33, 17.0.21 and 21.0.13), so the cancel counted its interrupt delivered and the exit cleared
the thread's own; in 100 ordered runs with real threads on JDK 8u514 and 21.0.13 the thread lost its interrupt in all
100 with `lock()` and in none with `tryLock()` in a yielding loop. The model of the first paragraphs, taking a lock
acquisition as one step, could not show this; given that step, it fails a flag set before the cancel in 3 of its 59
scenarios and a sync caller's own interrupt under a parent's cancel in 2 (738,014 states). Its 77 scenarios take about
6 s on JDK 21.0.13: cheap, but a proof of the protocol, not of the code.

The prototype then took every acquisition of the table's lock by the yielding loop, registered a bound call in its
parent's table, which cancels it with the parent's abort, and read at a region's end the flags of the calls a call is
bound to. Two races it gained still lost with what SD-26, SD-27 and SD-33 had said: a thread inside one call's region,
its own interrupt set, waiting in `lock()` to enter a second call's region while that call's fork registered, read as
not interrupted to the first call's cancel, which counted its interrupt delivered, so the first region's exit cleared
the thread's own; and a bound call whose thread met the interrupt of its parent's call-deadline cancel between that
cancel's lock and its cascade cancelled itself as cancelled and ended with `InterruptedIOException`. In 100 ordered
real-thread runs each on JDK 8u514 and 21.0.13, the first lost the interrupt in all 100 with `lock()` for the entry and
in none with the loop, the second ended cancelled in all 100 reading its own flags alone and in none reading its
parent's too. As Lincheck scenarios at 200 invocations, three JVMs each, the entry's `lock()` failed at 17, the
own-flags check at 100 and a cascade cancelling bound calls as cancelled at 2, the exit without the lock moved to 40 and
the exit's `lock()` to 77, the other plants failed where they had, and the twelve clean scenarios took 46.7–50.0 s in
one JVM over three runs. The models agree: the second program, its nested call's driver waiting whenever the outer call
is aborted and the outer cascade carrying the outer abort, visits 69,865 states and the first, its top-level
`SyncDriver` keeping the flag as a nested driver does, 728,883, with no row failing in either and each plant still
failing its row. The waits with the flag set, measured with real threads, 1,000 runs after 200 of warm-up: the cancel's
hold of the table's lock (copy the lists, read and interrupt each listed thread, each blocked in an NIO
`SocketChannel.read`, whose interrupt closes the channel) took 11–15 µs at the median and 27–64 µs at the 99th
percentile with one thread, 28–35 µs and 58–235 µs with four, at most 1.8 ms, on JDK 8u514 and 21.0.13; a thread in the
yielding loop through it used about as much CPU (13–30 µs at the median), one in `lock()` 8–9 µs. A driver awaiting the
cancel's resumption after one bound call's cancel and an `onAbort` hook closing a connected socket looped 1.4–2.4 µs at
the median and 22–27 µs at the 99th percentile; a hook working 1 ms longer kept it looping, and using a CPU, 1 ms more.
On JDK 21.0.13 with one carrier (`jdk.virtualThreadScheduler.parallelism=1`), a virtual thread looping on
`LockSupport.park()` with its flag set held the carrier from the virtual thread whose hand-off it awaited, which had
unmounted on a contended lock, and neither ended within 5 s, in each of three JVMs; with four carriers and four such
pairs, each of three JVMs hung within its first eight runs of 20; with `Thread.yield()` in the loop, every run ended at
either parallelism (three JVMs of 20 runs each), the slowest in 18 ms.

Each of the prototype's fourteen plants then ran in a JVM of its own at 400 invocations on JDK 8u514, 11.0.33, 17.0.21
and 21.0.13. Eleven failed at the same invocation on the first three, two earlier on 11 and 17 than on 8 (re-reading
before registering at 8, no check after arming at 23), and the own-flags check at 100, 230 and 192: on 11.0.33 it failed
at 230 in each of three JVMs and not at all with 200 invocations. On 21.0.13 four plants were not found within 400 and
one stopped on an `IndexOutOfBoundsException` inside Lincheck. The prototype sets an abort flag only while no abort flag
is set, where SD-27 sets one while done is not set; with SD-27's rule the fifteen scenarios passed at 200 and every
plant failed at the same invocation on JDK 8u514. Given two of its calls, a nested one bound to an outer one, the nested
call's commit of its response raced against the outer call's cancel (400 invocations, JDK 8u514 and 17.0.21): with the
registration alone, a cancel after the commit never ran the nested transport's `onAbort` hook, and the outer response's
handle, fired once the outer call delivered, reached nothing; with SD-45's hook each ran it once, and a cancel after the
outer delivery ran it in no case, while a hook reading the response's handle as it fired left that handle reaching
nothing. The first program, a row added, reaches an interrupted sync caller, parked on a stage
or inside an interceptor's `proceed`, ending with `DeadlineExceededException` and its flag set where the call deadline
aborted the call before the driver saw the interrupt (2 scenarios), which CALL-6 requires and PIPE-59 now names.

The bound-call scenario at one level reaches the region end's check alone, and on JDK 8u514 a driver reading its own
flags alone and a check reading only the parent's both passed it at 200 invocations (the first failed at 291 in a
scenario of the driver's wake alone). Two levels deep, the call's region ending and then its driver waking inside the
outermost call's region against that call's call-deadline cancel, the clean scenario passed 1,000 invocations and each
plant failed at the same invocation at counts of 175 and 350: the region end reading its own flags alone at 171, the
driver doing so at 142, both reading only the parent's at 142, and the cascade cancelling as cancelled at 2. In one JVM
beside the other eleven, it took 6.7–7.2 s at 350 where the one-level scenario took 4.8–4.9 s at 200.
