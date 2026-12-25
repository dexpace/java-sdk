# Pipeline plugins — issue ledger

**Date:** 2026-12-16 · **Checked against:** `a204323`; issue states and titles read on 2026-12-16 at
12:45 UTC (pre-S1 issues #555–#567 filed on 2026-12-17) · **Status:** confirmed by maintainer 2026-12-17 with the design
it belongs to (every recommended answer confirmed; route A confirmed for #555–#561) · **Design:**
`docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (section, `SD-n` and measurement `Mn` references,
its §2.4, below are its) ·
**Tracking:** #552, #524

This ledger gives each issue the design names, and each open issue its tracker searches return, one row: its verdict
when the pull request merges, how it closes, where the design settles it, what proves it, and what stays open. The
design keeps the summaries (§1.2, §1.3) and the closing decision (SD-92); the rows derive from them. Where a row and
the design disagree, the design is corrected rather than the row read to fit it.

## How to read a row

**Verdict at merge:** `done` (every ask met at the head, in the shape the row's last column names where it differs
from the issue's), `fixed` (a defect gone at the head, proved by the named test), `moot` (the code the issue is about is
deleted), `partly done` (a remainder is declined or blocked, named in the last column), `answered` (the spike),
`tracking`, `out of scope` (a non-goal, an open decision or a prerequisite the design names), `left open` (the pull
request touches the issue's symbol or mechanism without doing what it asks), `unaffected`, and for closed issues
`followed` or `reversed` (the design follows or departs from their recorded decision).

**How it closes** (SD-92, `.claude/skills/java-sdk-shipping-prs/references/closing-issues.md`):

| Token | Meaning |
|---|---|
| **Closes** | One `Closes #N` line in the PR body (section 16); every ask met at the head, or the defective code deleted or replaced |
| **Comment** | Closed by a comment, never a keyword or a sidebar link: after merge, recording the declined part, or, for #526, with the foundation slice's numbers |
| **Not planned** | Closed after merge as not planned, the comment naming the deleted symbol or the decision |
| **Referenced** | Named in the PR body with another verb (`closing-issues.md#negated-keyword-still-closes`) and left open |
| **Untouched** | Not named; the diff does not reach it |
| **Closed already** | Closed before this pull request |

A row governed by a decision marked "needs maintainer confirmation" shows the outcome under the design's recommended
answer, then the outcome if it is refused. The answer comes before the build of that part, so before the pull request
is marked ready for review (SD-92 item 4).

**Proof** names the test that must pass at the head. For a defect it also says what `a204323` does on the same input,
the issue's own reproduction; each is run at `a204323` in a throwaway worktree and at the head, and the Test plan quotes
both results (§10.5). Before the pull request is marked ready, and again before a report says it closes an issue, each
closing issue is re-read whole, comments included, and its `updatedAt` recorded
(`closing-issues.md#closing-issue-read-whole`); the states and titles here are those of 2026-12-16.

## Tracker searches this ledger rests on

The design's §12 loop, run on 2026-12-16 through the REST form, since `gh issue list` reaches GraphQL, which refused:

```bash
for t in <term>…; do
  gh api -X GET search/issues -f q="repo:dexpace/java-sdk is:issue $t" -f per_page=100 --paginate \
    --jq '.items[] | "\(.number)\t\(.state)"'
done | sort -n -u
```

- **The terms up to `BYO`** (`pipeline` … `secret`, `followRedirects`, `BYO`): 356 issues, 263 open and 93 closed.
  #524's body, #552's body and the approved design mention 78 of the open ones (`grep -oE '#[0-9]+'` over the two
  bodies, read with `gh api repos/dexpace/java-sdk/issues/<N> --jq .body`, and the approved design's file); with
  #552 itself they make 79, which sections 1–12 hold; the other 184 open issues are mentioned by none of them (§1.3).
- **The six terms `303`, `interrupt`, `cancel`, `challenge`, `Retry-After`, `replayable`:** 133 issues, five of them
  outside the 356: #246, #297, #240 and #367 open, #5 closed.
- **The seventeen terms from `Configuration` to `HttpTransport`** (`Configuration`, `internal`, `util`, `generics`,
  `Builder`, `"data class"`, `InstrumentationContext`, `TraceId`, `OpenTelemetry`, `FileRequestBody`, `readTimeout`,
  `closeQuietly`, `ProxyOptions`, `ClientLogger`, `Digest`, `package`, `HttpTransport`): 248 issues, 40 of them outside
  the 356 and the six terms' results, 31 open and 9 closed. Two of the 31 are #552's section 4 folds #341 and #343, so
  29 are unlisted.
- **With `created:>=2026-12-16`** added, no term can return an issue: `gh api -X GET search/issues -f
  q='repo:dexpace/java-sdk is:issue created:>=2026-12-16' --jq .total_count` printed 0 at 13:12 UTC. SD-94 re-runs
  the dated loop before S1.

So section 13 holds 217 open issues, the 184 and the 33 the later terms add (`comm -13` of the sorted number lists).
States and titles come from one read of every issue, 447 issues of which 333 open, on 2026-12-16 at 12:45 UTC:

```bash
gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=100' --paginate \
  --jq '.[] | select(.pull_request == null) | [.number, .state, .title] | @tsv'
```

Closed issues appear only where the design names them or follows or departs from their decision (section 14), or
where #552 closed them as moot (section 10); the other closed search results record no decision this pull request
meets. The design also cites merged pull requests (#134, #141, #144, #148, #151, #152); those are not issues and have
no row.

## Issues the design files before S1

Filed on 2026-12-17 as #555–#567 (SD-94's seven credential leaks as public issues #555–#561; the six other pre-S1 issues
as #562–#567). On 2026-12-17 the maintainer confirmed **route A** (implementation plan §1.3): #555–#561 are fixed on
`main` via standalone pull requests before S1, after which each row becomes **Closed already** with no `Closes` line
(SD-92). SD-91's precondition (§1.2 of the implementation plan) was authorised directly by the maintainer, as #552's
body records (so no separate tracking issue is needed for SD-91).

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #555 | DefaultRedirectStep: non-ASCII lookalike host judged same-origin and sent credentials | fixed | **Closes** (route B; **Closed already** under route A, implementation plan §1.3) | SD-40, SD-94 | `OriginTest` and `UrlCorpusTest` (M13; `a204323` sends credentials to `ıbm.example` lookalike) | Route A (recommended) fixes on `main` first, removing the `Closes` line (SD-92) |
| #556 | LinkHeaderPaginationStrategy: backslash in next-link authority sends credentials to foreign host | fixed | **Closes** (route B; **Closed already** under route A, implementation plan §1.3) | SD-40, SD-44, SD-94 | `UrlCorpusTest` and §10.5's paginator `\` row on JDK 8 (M15; `a204323` sends credentials to `evil.example`) | Route A (recommended) fixes on `main` first, removing the `Closes` line (SD-92) |
| #557 | OkHttp: proxyAuthenticator sends proxy credentials to origin answering 407 inside HTTPS tunnel | fixed | **Closes** (route B; **Closed already** under route A, implementation plan §1.3) | SD-31, SD-94 | `HttpTransportContract` in-tunnel 407 row on OkHttp's managed builder (M17; `a204323` sends proxy credentials to origin) | Route A (recommended) fixes on `main` first, removing the `Closes` line (SD-92). A BYO client's `proxyAuthenticator` stays the caller's, `OkHttpTransport.create`'s KDoc showing the check that declines an origin's 407 (SD-31) |
| #558 | OkHttp: caller-set Proxy-Authorization forwarded to origin inside HTTPS tunnel | followed | **Closed already** (as by design) | SD-31, SD-94 | `HttpTransportContract` caller-set `Proxy-Authorization` row pins OkHttp sending it to the origin inside a tunnel and the JDK transport to none (M17) | Each transport sends a caller-set `Proxy-Authorization` as its native client does, as most clients do; `OkHttpTransport.create`'s KDoc says where OkHttp sends it (SD-31) |
| #559 | UrlRedactor: http(s) URL with no authority returned verbatim with userinfo | fixed | **Closes** (route B; **Closed already** under route A, implementation plan §1.3) | SD-41, SD-70, SD-94 | `UrlRedactorTest` and `UrlCorpusTest` no-authority rows (M19; `a204323` returns `https:/u:secret@h/p` verbatim) | Route A (recommended) fixes on `main` first, removing the `Closes` line (SD-92) |
| #560 | JDK transport: URL failures quote full request URL with query secrets and userinfo | fixed | **Closes** (route B; **Closed already** under route A, implementation plan §1.3) | SD-29, SD-94 | `HttpTransportContract` JDK URL-failure rows (M16; `a204323` quotes full URL in `URISyntaxException` or `IllegalArgumentException`) | Route A (recommended) fixes on `main` first, removing the `Closes` line (SD-92) |
| #561 | DefaultRedirectStep: unresolvable Location logged raw with query secrets | fixed | **Closes** (route B; **Closed already** under route A, implementation plan §1.3) | SD-59, REDIR-28, SD-94 | `RedirectTest` unresolvable-`Location` WARN rows (SD-59; `a204323` logs `location.raw` verbatim with query key) | Route A (recommended) fixes on `main` first, removing the `Closes` line (SD-92) |
| #562 | JDK transport: client authenticator() fails unanswered Basic 401 and drops Authorization on JDK 17 and 21 | left open | **Referenced** | §1.4, SD-31, §10.3 | §10.3 M18 pins on JDK 11 and 21 | Proxy credentials without `java.net.Authenticator` is its own design (§1.4); cited in `JdkHttpTransport.create` and `Builder.proxy` KDoc |
| #563 | JDK transport: unanswered proxy CONNECT 407 throws NullPointerException | fixed | **Closes** | SD-31, §10.3 | `HttpTransportContract` proxy `CONNECT` 407 row on JDK transport (M18; `a204323` throws `NullPointerException` in `ResponseAdapter.adapt`) | — |
| #564 | OkHttp: interrupt during connect escapes execute as raw InterruptedException with flag cleared | fixed | **Closes** | SD-30, SD-29, §10.3 | `HttpTransportContract` interrupted-connect row on OkHttp (SD-30; `a204323` lets raw `InterruptedException` escape with flag cleared) | — |
| #565 | Redirect and paginator: links resolve by RFC 2396 and follow empty-host or unaddressable targets | fixed | **Closes** | SD-59, REDIR-14, REDIR-18, PAGE-19, TRANSPORT-38 | `RedirectTest` and paginator §10.5 link-resolution rows (SD-59; `a204323` drops path on `?page=2`, keeps dot segments on JDK, follows `<not a url>`, `///h/p` and unaddressable hosts) | — |
| #566 | product-spec.md: decide whether RETRY-5 and RETRY-12 follow RFC 9110 §9.2.2 | out of scope | **Referenced** | SD-55 | — | Open spec decision; design keeps RETRY-5 and RETRY-12 (`CLAUDE.md`, "The spec is in charge") and cites #566 in `Retry` KDoc |
| #567 | Pipeline redesign: track deferred features from the pipeline plugins redesign | tracking | **Referenced** | SD-92, SD-72, SD-82, §1.4 | — | Tracks approved design §13 deferred features plus `Monitor` async delivery (SD-72), Reactor `Context` mapping (SD-82) and #543 transport connection events; cited in `HttpPlugin`, `Monitor` and `ReactorAdapters` KDoc |

## 1. Redesign issues

#524's sub-issues #525 and #527–#549. A shape this design changes is stated at the issue's `Closes` line (§3 names each
change and its evidence).

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #525 | Pipeline redesign P0: JMH benchmarks and an allocations-per-call CI gate | done | **Closes** | SD-5–SD-9, §6.17 | `verifyAllocations` passes on the unmodified runtime and fails on a planted per-call `ByteArray(512)` in `HttpPipeline.execute` (SD-7); the gate plants of §10.6 | Shape: a task under `check` in the one `build` job, run by every build rather than a CI job filtered to `sdk-core` and the transports (§3 row 17); the baseline-update procedure is documented with the local skip (SD-7). The 160 B margin, and the excesses SD-6 names for a call suspended on a non-blocking transport's stage, through an interceptor and through a nested pipeline, need maintainer confirmation (SD-6); refused, the confirmed answer replaces them and #525 still closes |
| #527 | Pipeline redesign P1: Call, Chain, RequestOptions, AttributeKey and Sender | done | **Closes** | SD-14–SD-23, §6.1, §6.14 | `CallTest`, `RequestOptionsTest`, `ChainTest`, `SenderTest`, the Java caller test | Shape: `Sender`'s `sendAsync` overloads (§3 row 1); `Monitor`'s per-thread drop flag is delivery state, not call state (SD-71) |
| #528 | Pipeline redesign P1: the suspend engine (sync and async drivers) | done | **Closes** | SD-18, SD-24–SD-27, §6.2 | `EngineTest` grid, the dispatch test, the cancellation matrix, §10.4's no-thread-held test; gate `oneHook` and `async` | — |
| #529 | Pipeline redesign P1: transport SPI v2 (execute(request, call) + optional executeAsync) | done | **Closes** | SD-29–SD-34, SD-103–SD-105, §6.3 | `HttpTransportContract` (§10.3) on both transports, its JDK subclass also on JDK 21 | Shape: the SPI is `HttpTransport` (SD-103); OkHttp bounds time to headers with an `okio.AsyncTimeout`, not `call.timeout()` (§3 row 5) |
| #530 | Pipeline redesign P1: plugin model, positions, hapi-style ordering, build() validation | done | **Closes** | SD-35–SD-39, §6.4 | `OrderResolverTest`, `BuildValidationTest`, `InstallScopeTest`, `DescribeTest`, `FailureHookTest` | Shape: static `Order.before/after` with `andBefore/andAfter` (§3 row 2); ties broken by entry position (SD-38) |
| #531 | Pipeline redesign P1: runtime-owned slots and response-ownership rules | done | **Closes** | SD-24, SD-28, §6.5, §6.13 | §6.5's close-counting exit tests; §6.13's cap rows | — |
| #532 | Pipeline redesign P1: trusted origins and the pre-send secret check | done | **Closes** | SD-40–SD-46, §6.6 | §10.5's security suite (its cells include #532's four Done-when cases); `OriginTest`, `SecretCheckTest`, §10.5's URL corpus | Shape: the registry also holds query parameters and userinfo (SD-41); the approved design §5.1's "or plaintext URLs" is dropped (§3 row 8) |
| #533 | Pipeline redesign P1: context propagation, waits, fork and side requests | done | **Closes** | SD-47–SD-53, §6.7 | `PropagationTest`, `WaitsTest`, `ForkTest`, `SidePipelineTest`, on blocking, executor and virtual-thread paths | Shape: a bound only the attempt deadline ends raises a retryable `NetworkException` (§3 row 30); side calls inherit the parent's trusted set (SD-52); `call.context.restore()` replaces the approved `run { }` (SD-47). SD-47 and SD-52's trust rule need maintainer confirmation; refused, `run { }` and a side request trusted as its own root, and #533 still closes |
| #534 | Pipeline redesign P2: built-in Redirect plugin | done | **Closes** | SD-42, SD-46, SD-59, §6.8 | `RedirectTest`, which holds `RedirectStepTest`'s cases by disposition (§10.1) | — |
| #535 | Pipeline redesign P2: built-in Retry plugin | done | **Closes** | SD-54, SD-55, §6.8 | `RetryTest`, `RetryAfterTest` | Shape: retry-safety is SD-55's rule, not the flat "or" of its scope (a PUT with a one-shot body gets one attempt); the math moves once (Appendix A.1 row 10) |
| #536 | Pipeline redesign P2: built-in Auth plugin (Authenticator SPI and SecurityRequirement) | done | **Closes** | SD-43, SD-56, SD-57, SD-60, SD-61, §6.8 | `AuthTest`; §10.5's Auth rows | — |
| #537 | Pipeline redesign P2: built-in Logging plugin (logs and spans, no metrics) | done | **Closes** | SD-62–SD-64, §6.8 | `LoggingTest`; gate `standard` and `logHeaders` | Shape: Logging at NONE keeps a stage the engine skips without a frame (SD-62) |
| #538 | Pipeline redesign P2: built-in Idempotency, UserAgent, SetDate and ThrowOnHttpError plugins | done | **Closes** | SD-65–SD-68, §6.8 | Ports of `IdempotencyKeyStepTest`, `ClientIdentityStepTest`, `SetDateStepTest`, `ThrowOnHttpErrorStepTest`, with §6.8's added rows | — |
| #539 | Pipeline redesign P3: move paginators to Sender | done | **Closes** | SD-44, SD-84, §6.10 | The paginator ports; §10.5's #268 and #237 rows | Shape: `AsyncPaginator` walks on `executor ?: sender.executor()` and fails at start with neither (SD-84) |
| #540 | Pipeline redesign P3: rewrite the async adapters over sendAsync; delete sdk-async-virtualthreads | done | **Closes** | SD-79–SD-82, SD-85, §6.12 | Each adapter's suite subclassing `HttpPluginContract` (§10.2), plus §6.12's rows | Shape: the coroutine function is `sendAwait` (§3 row 3), and the SSE function is `serverSentEvents` in both adapters where #540 names `events` (§3 row 36, SD-80). Not built: Reactor `Context` mapped through propagators (SD-82), carried to #567 once the maintainer records that move on #540, which lists it unconditionally (SD-92 item 1). SD-80's name and SD-82 need maintainer confirmation; refused, the function is `events` or the mapping is built, and #540 still closes |
| #541 | Pipeline redesign P3: migrate sdk-example and sdk-shrink-test | done | **Closes** | SD-86, SD-87, §6.16 | `ShrinkSurvivalApp`'s assertions under `r8Run`; the example's run | `r8Run` needs Google's Maven repository; the Test plan names where it ran (§10.7) |
| #542 | Pipeline redesign P4: delete the old runtime; new classes take their final names | done | **Closes** | SD-10, SD-11, §7 | §7.3's sweep commands print nothing; `apiCheck` after the final `apiDump`; `:koverVerify` | Its Done-when's moot issues are rows of §12 below |
| #543 | Pipeline redesign P5: core events (EventDefinition, emission points, event sink) | done | **Closes** | SD-70, SD-73, §6.9 | `EventsTest`; `EmitTest` (the `isObserved` guard); gate `monitorIdle` and `eventPathMonitorIdle` | Not built: the optional transport connection events (§1.4), carried to #567 (SD-92). "One field check" is not asserted: the gate shows an idle `Monitor` adds no allocation, and `EmitTest` holds the `isObserved` guard (SD-73) |
| #544 | Pipeline redesign P5: Monitor plugin | done | **Closes** | SD-71, SD-72, §6.9 | `MonitorTest` | Not built: the optional async delivery executor (SD-72; EVT-10 stays a MAY), carried to #567 (SD-92) |
| #545 | Pipeline redesign P5: move metrics out of the core into event subscribers | done | **Closes** | SD-69, §6.9 | The dump diff lists no `instrumentation.metrics` type; `LoggingTest` emits no metric; the docs' `Monitor` recipe | SD-69 needs maintainer confirmation; refused, the metric interfaces stay and #545 still closes, since the steps whose metric code it removes are deleted either way |
| #546 | Pipeline redesign P6: stabilise the plugin SPI for third-party libraries | done | **Closes** | SD-74, SD-75, §6.15 | §B.4's probe (the 16 `$DefaultImpls` gone); the Java implementer tests of §6.4 and SD-102 | — |
| #547 | Pipeline redesign P6: publish sdk-plugin-testing (HttpPluginContract, PluginHarness) | partly done | **Referenced** | SD-76–SD-78, §6.15 | The kit's self-tests (each known-bad sample plugin fails exactly its case, §10.2) | Publication (`dexpace.published-module`) blocked on #457 (SD-77) |
| #548 | Pipeline redesign: rewrite the product spec and docs for the plugin model | done | **Closes** | SD-89–SD-91, SD-95, §9 | §7.3's sweep; the skills lint and its unit tests | Its `CLAUDE.md` and skills part runs under SD-91's precondition, met on 2026-12-17 (#552's body) |
| #549 | Pipeline redesign: make the SSE parser push-based (hedge for #474) | done | **Closes** | SD-83, §6.11 | §6.11's split-at-every-offset tests | Shape: the parser is internal; making it public is additive (§3 row 29) |

## 2. Spike

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #526 | Pipeline redesign P0: spike the stdlib-only suspend engine | answered | **Comment** with S4's numbers, not by keyword | SD-3, SD-9, §6.2 | S4's own tests and the gate's S4 scenarios on the new engine (SD-5) | SD-3 needs maintainer confirmation: the foundation slice replaces the throwaway prototype its Done-when asks for; refused, a throwaway prototype answers it first, and it still closes by comment with the numbers |

## 3. Tracking issues

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #524 | Tracking: pipeline plugins redesign | tracking | **Referenced** | SD-92 | — | Stays open until #526 and #547 close; its body is updated in place |
| #552 | Tracking: refactoring existing code on main for the pipeline plugins redesign | tracking | **Referenced** | SD-92 | — | Body updated in place; stays open for #453, #455, #464 and #470 (and #460 if SD-60 is refused) |
| #475 | Tracking: December 2026 repository sweep (bugs, gaps, simplifications, design) | tracking | **Untouched** | — | — | The December 2026 sweep's tracking issue; it lists many issues this pull request closes, and its body is not edited here |

## 4. #552 section 2: settled

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #443 | Make the pipeline chain immutable and re-callable; delete PipelineNext.copy() | done | **Closes** | SD-24, §6.1, §6.4 (PLUG-12) | `ChainTest`: `proceed` twice re-runs the position's hooks and closes the first response | — |
| #444 | Replace the four context types and the global ContextStore with one per-call Call and typed attributes | done | **Closes** | SD-16, SD-17, SD-19, SD-62, SD-88, §6.1 | `CallTest`; §7.3's sweep (no `CallContext`, `ContextStore`, `toRequestContext`, `CrossOriginRedirectMarker`); `OpenTelemetryTracingTest`'s call span named by `operationName` | — |
| #445 | Add an overall call deadline (callTimeout and attemptTimeout) | done | **Closes** | SD-16, SD-21, SD-55 | `CallTest` deadline rows; `RetryTest` deadline rows; §10.3's header-delay row | Shape: `callTimeout` is `timeout`; a hint past the deadline returns the response instead of being clamped (SD-55) |
| #446 | Turn the five pillar stages into typed builder settings and cut Stage down to positions that differ | done | **Closes** | SD-24, SD-36, §6.4, §6.5 | `InstallScopeTest` (slot configuration unreachable), `OrderResolverTest` | Shape: two positions and runtime-owned slots; `PER_HOP` and `PER_ATTEMPT_AUTHENTICATED` have no equivalent (§1.2) |
| #447 | Stop making HttpPipeline implement HttpClient (offer an asHttpClient() view) | done | **Closes** | SD-13, SD-15, SD-35, §6.4, §6.12 | The dump diff (`HttpPipeline` has no `HttpClient` supertype); §10.5's nested `asTransport()` row | Shape: `asTransport()` and `newBuilder()` for `asHttpClient()` and `from(pipeline)` |
| #471 | Decision: async execution strategy (keep native async with shared policy, or go sync-first) | done | **Closes** | SD-24–SD-27, §6.2 | `EngineTest`; §7.3's sweep (no async twin) | — |
| #472 | Decision: retire the recovery-chain layer (org.dexpace.sdk.core.pipeline) and the context chain | done | **Closes** | SD-54, SD-55, SD-65, SD-66, §7.1, §7.2 | §7.3's sweep; `RetryTest`'s `attemptHeader` rows (closed #44's header, ported) | — |

## 5. #552 section 2: settled with a remainder

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #459 | Fold the four async adapter modules into two and make cancellation behave the same everywhere | partly done | **Comment** after merge, recording the decline | SD-27, SD-80–SD-82, SD-85, §6.12 | `EngineTest`'s `cancel(false)` rows (it aborts the call); §7.1 deletes the virtual-threads module, `completableFutureOf` and `asAsyncCoroutines` | Deleting `sdk-async-netty`, and adding the `Paginator<T>.asFlow()` its proposal lists: declined by the approved design §10.1, whose adapters keep Netty and have no paginator `Flow`; its `SseStream.asFlow()` and `toFlux()` are `Sender.serverSentEvents` and `ServerSentEventReader.toFlux()` (SD-80, SD-82) |
| #467 | One configuration model: pipeline-held defaults, a richer per-call RequestOptions, same timeout meaning on every transport | done | **Closes** (if SD-98's slot deletion is refused: comment after merge recording it) | SD-16, SD-31, SD-98, §6.1 | `RequestOptionsTest`'s merge deciding input; `RequestOptionsConfigurationTest` (#467's acceptance) | Deleting the process-wide slot needs maintainer confirmation |

## 6. #552 section 2: partly adopted

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #448 | Record response bodies for logging as the caller reads them, not by reading ahead | partly done | **Comment** after merge, recording the decline | SD-63, §6.8 | `LoggingTest`'s SSE row: the caller receives event 1 while the server withholds event 2 | Deleting the opt-in read-ahead: declined (approved design §7.3) |
| #453 | Delete unused I/O and file-body surface, and keep the file fast path working under logging | partly done | **Referenced** | SD-63, SD-106 | `LoggingTest`'s file-body row: a `FileRequestBody` reaches the transport unwrapped under body logging | `BufferedSource.slice` and `IoProvider.underlying` blocked on #474; `BodyPublishers.ofFile` not adopted, recorded on the issue |
| #455 | Write the transport rules once in core and publish a transport conformance suite (TCK) | partly done | **Referenced** | SD-29, SD-34, SD-105 | `HttpTransportContract`; `OutboundHeaderPolicyTest`; the `toProxySelector()` test | Publishing the suite blocked on #457 |
| #458 | Make execute(request, options) the single abstract transport method | done | **Closes** | SD-29, SD-103, SD-104 | The dump diff (abstract member `execute(Request, Call)`); §10.3's read-timeout rows | — |
| #460 | Auth: named Authenticators and a per-call SecurityRequirement instead of the descriptor ladder and AuthStep subclasses | done | **Closes** if SD-60 is confirmed, else referenced | SD-41, SD-56, SD-57, SD-60, SD-61 | `AuthTest`; §10.5's carriers | If SD-60 is refused: the descriptor ladder's deletion |
| #463 | OAuth2: move token caching into a scope-keyed TokenCredential and ship client-credentials | partly done | **Comment** after merge, recording the decline | SD-57 | `AuthTest`'s bearer-cache rows | A public `CachingTokenCredential`: declined (one cache, in the authenticator); client-credentials: to #214 (closed #32) |
| #464 | Delete the unwired ChallengeHandler/Digest family and add up-front Basic auth | partly done | **Referenced** | SD-57, SD-90 | `AuthTest`'s `HttpBasicAuthenticator` rows | Deleting Digest, the `ChallengeHandler` family and `ProxyOptions.challengeHandler`: blocked on the maintainer's decision |
| #468 | Instrumentation: keep only what is emitted, make it implementable from Java, prove it with an OTel backend | done | **Closes** (if SD-58 or SD-69 is refused: comment after merge recording what stays) | SD-58, SD-62, SD-69, SD-102 | `OpenTelemetryTracingTest`; the Java `Tracer`/`Span` implementer checked with `javap` | Publishing `sdk-instrumentation-otel` is #213's, after #457 |
| #469 | Add an internal-API tier and do the pre-1.0 API cleanups ($DefaultImpls, data classes, dual constructors, builder names) | done | **Closes** | SD-74, SD-99, SD-101 | §B.4's probe; SD-99's dump grep (0 internal lines) and opt-in plant; SD-101's Java builder test and `Lkotlin/` grep | — |
| #470 | Package structure: one pipeline package tree, no catch-all packages | partly done | **Referenced** | SD-10, SD-100 | §7.3's sweep (no `util`, `generics`); `:sdk-core:dependencies` lists no `kotlin-reflect` | The `errors` package blocked on #449; deleting `Builder<T>` not adopted (SEAM-29) |

## 7. #552 section 2: out of scope by name, open decisions, prerequisite

Named by #552 or the approved design, and not sub-issues of #552.

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #449 | Redesign the exception model: one root, request context in HttpException, honest transport-failure classification | out of scope | **Referenced** | §1.4, SD-22 | — | Approved design §2 non-goal; `DeadlineExceededException` joins today's exception tree |
| #456 | Shrink Serde to two typed methods and one type token | out of scope | **Referenced** | §1.4 | — | Approved design §2 non-goal |
| #461 | Pagination: make Page a closed plain value and delete CloseablePages | out of scope | **Referenced** | §1.4, SD-84 | — | Approved design §2 non-goal; paginators only take a `Sender` |
| #462 | Pagination: one code-generation-friendly engine (nextPage + auto-pager); delete the second front-end | out of scope | **Referenced** | §1.4, SD-84 | — | As #461 |
| #473 | Decision: how the SDK depends on SLF4J (declared dependency vs no-op fallback) | out of scope | **Referenced** | §1.4, SD-48 | — | Open decision; the MDC propagator registers only when SLF4J loads |
| #474 | Decision: I/O layer (java.io at the body seam vs keep the SDK-owned I/O layer with a default provider) | out of scope | **Referenced** | §1.4, SD-83, SD-106 | — | Open decision; the push SSE parser is its one hedge, and `slice` and `underlying` wait on it |
| #457 | Packaging: publish a BOM and a version/support matrix (plus the dependency-scope fixes) | out of scope | **Referenced** | SD-77, SD-102, SD-105 | — | Prerequisite of publishing the kit, the conformance suite and `sdk-instrumentation-otel` |

## 8. #552 section 3: trimmed

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #339 | Use Status in HttpExceptionFactory instead of private SC_* constants | done | **Closes** | SD-68 | `HttpExceptionFactoryTest` without the `isErrorStatus` block; the dump diff | — |
| #346 | Deduplicate the ResponseExtensions deserialize overloads and ResponseHandler.string() | done | **Closes** | SD-107 | `ResponseExtensionsTest` and `ResponseHandlerTest` pass unchanged | — |
| #347 | Replace hand-written hashCode in Request and ServerSentEvent with Objects.hash | done | **Closes** | SD-16, SD-107 | `RequestTest` and `ServerSentEventTest` pass unchanged | — |
| #353 | DigestChallengeHandler: fix the misleading evictOldestNonce name and its stale eviction comment | done | **Closes** | SD-107 | `DigestChallengeHandlerTest` passes unchanged | Not blocked on #464 (Appendix A.5); the replay risk on eviction stays #289's |
| #361 | Use Futures.failed in BearerTokenProvider.fetchAsync and fix its wrong KDoc | moot | **Not planned** after merge | SD-61, §7.1 | — | `BearerTokenProvider` is deleted |
| #365 | HttpTracer and HttpTracerFactory are never called: delete or wire them (owner call) | done | **Closes** | SD-58 | The dump diff (no `HttpTracer` family) | SD-58 needs maintainer confirmation; refused, the family is wired as a `Logging` option and #365 still closes. Shape: of the docs it names, `docs/architecture.md`'s Instrumentation section is rewritten (§9.2), while `docs/implementation-plan.md` and `docs/refs-comparison.md` keep their mentions under SD-90's revision line |
| #366 | Replace the Java static-helper companions on Tracer, LongCounter and DoubleHistogram with interface overloads | done | **Closes** | SD-69, SD-75 | The dump diff (`Tracer.startSpan$default` gone, `startSpan(name)` an interface default) | Metrics half moot by SD-69; if SD-69 is refused, the same overloads on `LongCounter.add` and `DoubleHistogram.record` |
| #396 | Replace the private closeQuietly copies in the JDK transport with one shared helper | done | **Closes** | SD-99 | The JDK transport's suite on the shared `closeQuietly` | Shape: public only inside the opt-in internal tier (#469) |
| #420 | Use the existing util helpers at call sites that re-implement closeQuietly, Futures.failed and checkRequired | done | **Closes** | SD-60, SD-61, SD-84, SD-107 | `FuturesTest` (bar its four `delay` tests); the `AsyncPaginatorTest` port | Item 2 moot (SD-61); item 3 moot if SD-60 is confirmed, else `checkRequired` |
| #479 | sdk-core: remove the remaining internal short-code markers from comments | done | **Closes** | SD-107, §10.1 | #479's own `git grep` prints only the codes it lists as defined | — |

## 9. #552 section 3: kept open by #552

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #374 | MdcSnapshot.withMdc duplicates the MDC install logic and leaks getSnapshot() into the public ABI | done | **Closes** | SD-48, SD-49 | `PropagationTest`: the previous MDC is restored after each segment | Shape: `MdcSnapshot` becomes internal |
| #442 | sdk-example: use Status.CREATED instead of its own 201 constant | done | **Closes** | SD-86 | `sdk-example` builds and runs, using `Status.CREATED` | — |

## 10. #552 section 3: closed as moot before this pull request

Closed as not planned on 2026-12-15, each closing comment naming the redesign issue that deletes its code; this pull
request deletes that code.

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #364 | Shorten the interrupt handling in AsyncHttpClient.asBlocking | moot | **Closed already** | §7.1 (`AsyncHttpClient.asBlocking`) | — | — |
| #377 | Move the duplicated retry hooks and logging into RetryPolicySupport | moot | **Closed already** | SD-55, §7.2 (`RetryPolicySupport` folds into `RetryStage`) | — | Its closing comment asks the change where the code is carried: one Retry slot, so no duplicate hooks or logging (SD-55) |
| #378 | HttpPipeline.toAsync re-implements HttpClient.asAsync | moot | **Closed already** | §7.1 (`AsyncPipelineBridges`) | — | — |
| #380 | Async retry driver: remove an unreachable catch and single-use helpers | moot | **Closed already** | §7.1 (`DefaultAsyncRetryStep`) | — | — |
| #381 | Sync retry loop: replace runCatching/Result with try/catch and fix the wrong 'Errors are not caught' KDoc | moot | **Closed already** | SD-55, §7.2 (`DefaultRetryStep`) | — | As #377: the Retry slot's loop is new code, its catch rule stated once (SD-23) |
| #382 | Options builders: define defaults once and drop withMaxRetries | moot | **Closed already** | SD-54, §7.2 (`HttpRetryOptions`) | — | As #377: `Retry.Builder` defines each default once (SD-54) |
| #383 | Use Status constants instead of local SC_* ints in the auth and redirect steps | moot | **Closed already** | §7.1, §7.2 (the auth and redirect steps) | — | As #377: the Redirect and Auth slots use the `Status` constants |
| #384 | StagedSteps: remove internal repetition | moot | **Closed already** | §7.1 (`StagedSteps`) | — | — |
| #385 | ThrowOnHttpErrorStep and its async twin re-check what throwOnError() already checks | moot | **Closed already** | SD-68, §7.1 (`ThrowOnHttpErrorStep` and its async twin) | — | As #377: `ThrowOnHttpError` calls `throwOnError()` and re-checks nothing (SD-68) |
| #386 | AuthStep and AsyncAuthStep duplicate the marker removal and the HTTPS message | moot | **Closed already** | SD-56, §7.1 (`AuthStep`, `AsyncAuthStep`) | — | — |
| #387 | Bearer token steps: share one token cache and clean up the async helpers | moot | **Closed already** | SD-57, §7.2 (the bearer steps) | — | As #377: one token cache, in `HttpBearerAuthenticator` (SD-57) |
| #388 | Merge PipelineCallState and AsyncPipelineCallState into one generic class | moot | **Closed already** | §7.1 (the call-state classes) | — | — |
| #389 | Small http-pipeline cleanups (dead close, a Java 9 KDoc reference, one-line helpers, never-null simpleName fallbacks) | moot | **Closed already** | §7.1 (`http.pipeline`) | — | — |
| #395 | OkHttp: drop private helpers that duplicate sdk-core or are used once | moot | **Closed already** | SD-30 (OkHttp's async path) | — | — |
| #403 | RetryRecovery: remove the dead fitsInDeadline check and single-use helper types | moot | **Closed already** | §7.1 (`RetryRecovery`) | — | — |
| #407 | Delete PipelineStep<T, V>, a base type nobody uses directly | moot | **Closed already** | §7.1 (`PipelineStep`) | — | — |
| #410 | RetryRecovery.awaitDelay rebuilds Futures.delay | moot | **Closed already** | §7.1 (`RetryRecovery`) | — | — |
| #411 | The recovery chains unwrap and re-wrap outcomes by hand | moot | **Closed already** | §7.1 (the recovery chains) | — | — |
| #415 | ClientIdentityStep: remove the extra layer and the KDoc that claims nonexistent @JvmOverloads | moot | **Closed already** | SD-66, §7.2 (`ClientIdentityStep`) | — | As #377: `UserAgent`'s KDoc claims no `@JvmOverloads` it lacks (SD-75) |
| #416 | Deduplicate the 'can this request be re-sent?' check across the two retry layers | moot | **Closed already** | SD-55 (one retry-safety predicate) | — | As #377: one retry-safety predicate (SD-55) |
| #430 | Virtual-thread MdcAwareExecutor overrides seven methods that nothing calls | moot | **Closed already** | SD-85 (`MdcAwareExecutor`) | — | — |
| #434 | Async adapters: merge the options/no-options overload pairs into one function | moot | **Closed already** | SD-80–SD-82 | — | — |
| #441 | Reactor: Flux.using with an empty cleanup is just Flux.defer | moot | **Closed already** | SD-82 (`readServerSentEventsAsFlux`) | — | — |
| #483 | Instrumentation: compute url.full, the span name and the start time once in InstrumentationEmitter, and correct its KDoc | moot | **Closed already** | SD-62, §7.2 (`InstrumentationEmitter`) | — | As #377: `Logging` computes `url.full`, the span name and the start time once per attempt (SD-62) |

## 11. #552 section 4: folds into rewritten code

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #405 | Retry-After parsing: one dispatch table and one header list instead of three copies | done | **Closes** | SD-55 | `RetryAfterTest` (one parser; the first header in `retryAfterHeaders` that parses wins); the dump diff (`RetryAfterParser` gone) | Shape: moved once, not fixed before a copy (one pull request) |
| #412 | Use Duration clamps and define the 365-day Retry-After ceiling once | done | **Closes** | SD-55 | `RetryAfterTest`'s 365-day ceiling rows, `X-RateLimit-Reset` of `Long.MAX_VALUE / 2` included | `clampToDeadline` is moot: Retry gives up past the deadline (SD-55) |
| #341 | Deduplicate the bounded(...) factories and snapshot(maxBytes) in LoggableRequestBody/LoggableResponseBody | done | **Closes** | SD-63 | `LoggingTest`'s one-shot request-body row (teed through `LoggableRequestBody` constructed directly) | The `LoggableResponseBody` half is moot (deleted) |
| #343 | LoggableResponseBody: use existing helpers instead of hand-rolled closeQuietly/asIOException | moot | **Not planned** after merge | SD-63 | — | `LoggableResponseBody` is deleted |
| #379 | SetDateStep's fallback date formatter can never succeed | done | **Closes** | SD-67 | The `SetDateStepTest` port without the fallback cases | — |
| #394 | JDK transport: the sync execute catch chain repeats mapTransportFailure | done | **Closes** | SD-29, SD-32 | §10.3's classification table through `execute` | — |
| #401 | JDK transport: remove bridgeAsyncResponse's test-only mapError parameter | done | **Closes** | SD-32 | §10.3's classification table through `executeAsync` (the bridge takes `call`) | — |
| #406 | AsyncPaginator: collapse three method pairs that differ only by an optional Executor | done | **Closes** | SD-84 | The `AsyncPaginator` port's executor rows | Shape: `null` means the sender's executor, else `IllegalStateException`, not "run inline" |
| #414 | AsyncPaginator.Walk and PageWalker: small redundancies | done | **Closes** | SD-84 | The `AsyncPaginatorTest` port | — |
| #424 | ServerSentEventReader: replace the hand-written ByteArrayBuilder | done | **Closes** | SD-83 | §6.11's tests | Shape: a push parser has no source to `peek`; the partial line is a `ByteArrayOutputStream`, as #424 proposes |

## 12. Bugs the approved design resolves, and one enhancement

Each reproduction is run at `a204323` in a throwaway worktree and its successor at the head; the Test plan quotes both
(§10.5).

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #228 | Cross-origin redirect forwards a custom-header KeyCredential (e.g. X-Api-Key) to the foreign host | fixed | **Closes** | SD-40–SD-42, §6.6 | §10.5's #228 row. At `a204323`, probed (design §B.19): `DefaultRedirectStep` + `KeyCredentialAuthStep` with `X-Api-Key`, A 302 → B: B receives `X-Api-Key` | — |
| #324 | Reactor SSE Flux has no single-subscriber guard and blocks the requesting thread | fixed | **Closes** | SD-82, §6.12 | `ReactorTest`: a second `toFlux()` subscriber gets `IllegalStateException`; `serverSentEvents(…)` twice makes two requests; reads on `boundedElastic`. At `a204323`, probed (design §B.19): a second subscriber to one reader's `toFlux()` got the source's next event, not an error, and a subscription made on `parallel()` read on `parallel-1` | — |
| #218 | Add an opt-in AsyncRedirectStep for sync/async redirect parity | done | **Closes** | SD-59, §8.3 | Every `RedirectTest` row on the async driver. At `a204323`, probed (design §B.19): `AsyncHttpPipeline.standard` returned a 302 unfollowed after one request | An enhancement, met because every caller follows redirects |
| #220 | Gate the async 401 re-challenge replay on body replayability and stop closing the caller-owned 401 | moot | **Closes** | SD-56 | `AuthTest`'s challenge × one-shot body row: one request, the 401 returned open. At `a204323`, probed (design §B.19): two requests reach the transport, the 401 is closed once, and the body's "writeTo was already called" `IllegalStateException` fails the future | — |
| #222 | Skip the surfaced exception when attaching the prior-attempt trail in the synchronous retry step | moot | **Closes** | SD-55 | `RetryTest`'s same-instance row. At `a204323`, probed (design §B.19; `HttpRetryOptions.fixed(2, ZERO)`, three sends): `IllegalArgumentException: Self-suppression not permitted` surfaced in place of the `IOException` | — |
| #223 | Attach the prior-attempt suppressed trail on terminal failure in the recovery-chain retry step (RETRY-34) | moot | **Closes** | SD-55 | `RetryTest`'s trail row. At `a204323`, probed (design §B.19; `maxAttempts(3)`, a new `NetworkException` per attempt): the third surfaced with nothing suppressed | — |
| #235 | Async pipeline steps break cancellation: cancel never reaches the transport, and late responses and spans leak | moot | **Closes** | SD-27, §6.2 | `EngineTest`'s cancel rows with ThrowOnHttpError, Auth and Logging. At `a204323`, probed (design §B.19): `cancel(true)` leaves the OkHttp call running and its response unclosed | — |
| #247 | Cancelling an async retry cancels neither the in-flight attempt nor the backoff timer | moot | **Closes** | SD-25, §6.2.1 | `RetryTest` async: cancel during backoff leaves no queued task. At `a204323`, probed (design §B.19): 429 `Retry-After: 86400`, then cancel: the task stays queued | — |

## 13. Open issues neither tracking issue lists

The 184 of §1.3 and the 33 the later search terms add, by class. Classes follow §1.3's table, with the test gaps
and the issues left open as their own subsections.

### 13.1 Bugs moot by deletion

The defective code is gone at the head; the PR body names the deleted symbol and, where there is one, the successor test
with the reproduction it fails on at `a204323`.

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #219 | Strip the internal cross-origin redirect marker at the terminal dispatch boundary so it never reaches the wire | moot | **Closes** | SD-40, §6.6 | §10.5's suite; `git grep -n CrossOriginRedirectMarker` prints nothing at the head. At `a204323`, probed (design §B.19): through `HttpPipeline.standard`, a 302 from `https://a.example` to `https://b.example` sent the hop with `X-Dexpace-Internal-Cross-Origin-Redirect: 1` | The marker header is deleted |
| #234 | asAsyncCoroutines: one transport failure cancels the caller's scope and permanently breaks the client | moot | **Closes** | SD-80 | `CoroutinesTest`: a failed `sendAwait`, caught, leaves the scope active and the next call succeeds. At `a204323`, probed (design §B.19; `asAsyncCoroutines(CoroutineScope(Dispatchers.IO))`): one `IOException` cancelled the scope, and the next call failed with `JobCancellationException` without reaching the transport | — |
| #238 | RetryRecovery retries skip the request chain (no auth header, no idempotency key on retried attempts) | moot | **Closes** | SD-55, §7.1 | `RetryTest`: the second attempt carries the authenticator's header and the first attempt's `Idempotency-Key`. At `a204323`, probed (design §B.19; a `RecoveryChain` whose request chain adds `Authorization` and runs `IdempotencyKeyStep`, `RetryRecovery` re-sending a PUT after a `NetworkException`): the re-sent request carried neither | — |
| #252 | AsyncHttpClient.asBlocking() leaks a Response when an interrupt races completion | moot | **Closes** | §7.1 | `EngineTest`'s sync-interrupt rows: every response closed. At `a204323`, probed (design §B.19; the caller interrupted as the transport completes the future, 2,000 races): in 123 on JDK 8u514 `asBlocking()` threw `InterruptedIOException` while the completed `Response` stayed open, a rate, not a count to match | `asBlocking` is deleted |
| #259 | interruptibleFuture / toAsync clear the caller's interrupt flag when the task runs inline | moot | **Closes** | SD-14, SD-27 | `SenderTest`: on a direct executor an interrupted caller keeps its flag. At `a204323`, probed (design §B.19): `interruptibleFuture` clears it | — |
| #265 | RetryRecovery: retried responses skip responseSteps | moot | **Closes** | SD-55, §7.1 | `RetryTest`: an ATTEMPT `onResponse` hook sees every attempt's response and a CALL one the final response. At `a204323`, probed (design §B.19; `ThrowOnHttpErrorRecovery` as a response step, `RetryRecovery` as a recovery step, a 503 then a 404): two sends, the 404 returned as a success | — |
| #279 | OkHttp onFailure reports body-write RuntimeExceptions as cancellation and post-close rejection as retryable | moot | **Closes** | SD-30 | §10.3's classification table through OkHttp's `execute`. At `a204323`, probed (design §B.19): OkHttp's async path reports a body-write `IllegalStateException` as `InterruptedIOException("canceled due to …")`, the original only suppressed, and a call on a closed transport as `NetworkException("executor rejected")`, retryable | OkHttp's async path (`onFailure`) is deleted |
| #281 | HttpPipeline.steps and AsyncHttpPipeline.steps write through to the live pipeline | moot | **Closes** | SD-13 | The dump diff (no `HttpPipeline.steps`); `DescribeTest`. At `a204323`, probed (design §B.19): `Collections.reverse` over `pipeline.steps`, which accepts `set`, made the next call run two steps in reverse order | — |
| #285 | DefaultAsyncInstrumentationStep turns Errors (OOM, StackOverflowError) into failed futures | moot | **Closes** | SD-23 | `EngineTest`'s hostile rows: an `Error` from each user-code site, also rethrown on the executor thread. At `a204323`, probed (design §B.19): a `StackOverflowError` from the step after `DefaultAsyncInstrumentationStep` becomes a failed future, where without that step `sendAsync` throws it | — |
| #316 | RetryRecovery budget check never fires and Retry-After is shortened to the budget | moot | **Closes** | SD-55, §7.1 | `RetryTest`'s deadline rows: a hint past the call deadline returns the response at once. At `a204323`, probed (design §B.19; `totalTimeout` 30 s, 29 s elapsed on the recovery's clock, `Retry-After: 120`): the wait was scheduled for 1,000 ms and the request sent again | — |
| #318 | RetryRecovery does not retry a raw IOException from a custom transport | moot | **Closes** | SD-55, §7.1 | `RetryTest`'s exception axis: a raw `IOException` from a custom transport is retried. At `a204323`, probed (design §B.19; `maxAttempts(3)`): `RetryRecovery` sent once and passed the custom transport's `ConnectException` through | — |
| #320 | RequestRecoveryChain keeps the caller's mutable step list (RECOV-14) | moot | **Closes** | SD-75, §7.1 | SD-75's accessor tests: `build()` copies what user-implemented types return. At `a204323`, probed (design §B.19): a step added to the caller's `ArrayList` after building ran on the next `recover` | `RequestRecoveryChain` is deleted |
| #325 | Virtual-thread adapter: cancellation KDoc is wrong and close() can hang after an interrupt | moot | **Closes** | SD-85 | At `a204323`, probed (design §B.19; a blocking client that ignores interrupts, JDK 21.0.13): `close()` had not returned 2 s after its thread was interrupted, and `cancel(true)` interrupted the task's virtual thread, which the KDoc says it does not | The virtual-threads module is deleted |
| #487 | RetryRecovery: the shared retry scheduler thread keeps the first retrying caller's context class loader | moot | **Closes** | SD-21, SD-104, §7.1 | SD-104's test: a watchdog thread a read starts on a thread with a sentinel context class loader holds the transport's loader. At `a204323`, probed (design §B.19; the first retry made from a thread whose context class loader is a sentinel): the `dexpace-retry-scheduler` thread it created holds the sentinel | `RetryRecovery`'s scheduler is deleted; the thread the PR adds for a deadline, SD-104's watchdog, sets its context class loader as #487 asks |
| #292 | AuthDescriptor and AuthRequirement expose mutable collections to Java | moot | **Closes** if SD-60 is confirmed, else untouched | SD-60 | At `a204323`, probed (design §B.19): a two-requirement descriptor's `requirements` is an `ArrayList` that a cast clears, leaving the descriptor empty, and a requirement's `oauthScopes` and `oauthParams` take `add` and `put` | The descriptor ladder is deleted |
| #263 | http.client.request.duration is recorded in ms, but the OpenTelemetry convention for that name is seconds | moot | **Closes** | SD-69, §6.9 | The docs' `Monitor` recipe records seconds (`MonitorRecipeTest`, design §6.9). At `a204323`, probed (design §B.19; a recording `Meter`, a clock advancing 1.5 s across the call): the step creates `http.client.request.duration` with unit `ms` and records `1500.0` | The code that records `http.client.request.duration` goes with the steps whether SD-69 is confirmed or not (#545) |
| #294 | BearerTokenProvider.fetchAsync default implementation loses the interrupt flag | moot | **Closes** | SD-61 | At `a204323`, probed (design §B.19; a provider sleeping on an interrupted thread): the future failed with the raw `InterruptedException` and the caller's flag was clear | `BearerTokenProvider` is deleted |

### 13.2 Other issues moot by deletion, and one declined bug

Closed after merge as not planned, each comment naming the deleted symbol, as #552 section 3 closed its moot issues
(SD-92).

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #225 | Add a runnable recovery-chain dispatch example and selection guidance for the two pipeline layers | moot | **Not planned** after merge | §7.1 | — | The recovery layer is deleted |
| #488 | ContextStoreTest: 16 threads append to an unsynchronized list, which can fail the test or its cleanup | moot | **Not planned** after merge | §7.1 | At `a204323`, probed (design §B.19; the test's shape, 16 threads released by a latch each appending to one `ArrayList`, 2,000 rounds): 4 rounds lost an add and 2 left a `null` slot (a race, so the rate is the result) | `ContextStoreTest` is deleted with its subject |
| #356 | Make AuthDescriptorResolver an object and inline its single-use helpers | moot | **Not planned** after merge if SD-60 is confirmed, else untouched | SD-60 | — | `AuthDescriptorResolver` is deleted |
| #360 | Inline the AuthResolutionException message builder | moot | **Not planned** after merge if SD-60 is confirmed, else untouched | SD-60 | — | `AuthResolutionException` is deleted |
| #371 | TraceIdType: inline single-use generator functions | moot | **Not planned** after merge | SD-102 | — | `TraceIdType` is deleted |
| #317 | RetryRecovery: a scheduler RejectedExecutionException replaces the real error | moot | **Not planned** after merge | SD-26, §10.1 | `RetryTest`'s scheduler-rejection row. At `a204323`, probed (design §B.19; a 503 with a 10 ms backoff on a shut-down scheduler): `invoke` threw the `RejectedExecutionException`, nothing suppressed | `RetryRecovery` is deleted; SD-26 keeps the stage retry's rule (a rejected backoff fails the call with the `RejectedExecutionException`, the 503 closed), which #317 asks to reverse, so the comment records that decision |

### 13.3 An enhancement met in substance

Closed after merge by a comment recording the parts it declines (SD-92).

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #27 | Add a per-call options channel on the request context | partly done | **Comment** after merge, recording the declines | SD-16, SD-17, SD-57 | `RequestOptionsTest` (per-call fields and attributes, per-field merge) | An enhancement: a per-call credential is declined (SD-57: no credential in options; `security` selects among registered authenticators), and so is a per-call response-validation switch (`ThrowOnHttpError` is installed per pipeline, approved design §8; a call wanting another policy goes through a derived pipeline, `newBuilder()`); its "transport SPI unchanged" is superseded by SPI v2 |

### 13.4 Defects in mechanisms the pull request rewrites

Constraints the new code meets, each with the named test that proves it and, for a defect, what `a204323` does on the
same input (the issue's own reproduction).

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #107 | Sync instrumentation step eagerly drains unknown-length response bodies, stalling time-to-first-byte under BODY_AND_HEADERS | fixed | **Closes** | SD-63 | `LoggingTest`'s SSE row. At `a204323`, probed (design §B.19; `BODY_AND_HEADERS`, an unknown-length body whose source stalls after `data: a\n\n`): `send()` returned only once the source was released, the sync step draining the body before returning | — |
| #108 | Emit the true body size (and a truncation flag) in instrumentation, not just the preview-capped size | done | **Closes** | SD-63 | `LoggingTest`: body length at `bodyPreviewMaxBytes` − 1, at it and + 1, logging the true size and the truncation flag | — |
| #236 | Retry-After delay is not bounded by maxDelay (Retry-After: 3600 parks the thread for an hour per attempt) | fixed | **Closes** | SD-54, SD-55 | 503 `Retry-After: 3600`, `maxWait` 10 s → returned at once, `requestCount == 1`. At `a204323`, probed (design §B.19; default `HttpRetryOptions`, a clock recording each sleep): the step slept `PT1H`, then sent the request again | — |
| #237 | AsyncPaginator.collectAllAsync(): cancelling the returned future doesn't stop the page walk | fixed | **Closes** | SD-14, SD-84 | `collectAllAsync` cancelled → the server records no request after the cancel. At `a204323`, probed (design §B.19): the walk runs on; page 1's future was not cancelled, and page 2 was requested after the cancel | — |
| #239 | Bearer 401 refresh ignores a Bearer challenge in a second WWW-Authenticate header (revoked token stays cached) | fixed | **Closes** | SD-57 | `AuthTest`: 401 with `Basic` and `Bearer` challenges on separate `WWW-Authenticate` lines → the token is evicted and refetched. At `a204323`, probed (design §B.19): only the first line is read; the 401 returned after one request and one token fetch | — |
| #243 | JDK 11-15: cancel/interrupt does not stop the exchange, and the late response is never closed | fixed | **Closes** | SD-32 | §10.3's JDK 11 late-response row (the server's write fails). At `a204323`, probed (design §B.19; JDK 11.0.33, `executeAsync` cancelled before headers): the cancelled exchange keeps its connection with unread data, the server's write of a 64 MiB body neither finished nor failed within 3 s | — |
| #244 | AuthStep challenge hook can send Basic/Digest credentials cross-origin or over plain HTTP | fixed | **Closes** | SD-43, SD-56 | §10.5's challenge-replay and untrusted-hop rows. At `a204323`, probed (design §B.19; a `KeyCredentialAuthStep` subclass): its challenge hook ran for the `http` redirect target's 401, and the replay carried the credential there | — |
| #245 | Redirects to non-HTTP schemes (ftp:, file:, jar:) are followed | fixed | **Closes** | SD-59 | `RedirectTest`'s `file:` and `ftp:` rows: the 3xx returned, no second request. At `a204323`, probed (design §B.19): `Location: file:///etc/passwd` is followed: the transport received `file:/etc/passwd`, its `IllegalArgumentException` surfaced, the 302 closed | — |
| #246 | A custom shouldRedirect predicate with follow303=false re-sends a POST body on 303 | fixed | **Closes** | SD-59 | §10.5's 303-after-POST row. At `a204323`, probed (design §B.19): a scratch test printed `second=POST body=true` | — |
| #248 | Retry steps decide interrupt-vs-timeout by exception type and force-set the interrupt flag | fixed | **Closes** | SD-29, SD-55 | §10.3's classification pairs: OkHttp's `InterruptedIOException("timeout")` on a thread that is not interrupted is retried and leaves the flag clear. At `a204323`, probed (design §B.19; `HttpRetryOptions.fixed(2, ZERO)`): one send, the exception surfaced, the flag set | — |
| #249 | Stage retry ignores the Retryable capability, so the two retry stacks disagree | partly done | **Comment** after merge, recording the decline | SD-23, SD-55 | `RetryTest`'s exception axis: an `IOException : Retryable` with `isRetryable` false is not retried, alone and as the cause of a plain `IOException`. At `a204323`, probed (design §B.19; `HttpRetryOptions.fixed(2, ZERO)`): the stage stack sent each three times (`RetryUtils.isRetryable` reads only the type) | The issue's other scenarios are declined: a non-`IOException`, `Retryable` or not (an `HttpException` from a nested pipeline's `ThrowOnHttpError` included), propagates after one attempt (SD-23, XCUT-6), so a nested `ThrowOnHttpError` belongs at the outer pipeline's CALL position (PIPE-37). The first scenario is an ask this declines, so no keyword closes #249 (SD-92 item 2) |
| #254 | LoggableRequestBody.toReplayable() disconnects the logger's capture (JDK transport logs size=0) | fixed | **Closes** | SD-63 | `LoggingTest`: a one-shot body that the transport makes replayable (`toReplayable()`, as a third-party transport may) is logged with its bytes. At `a204323`, probed (design §B.19; a 5-byte one-shot `BufferedSource` body): the copy `LoggableRequestBody.toReplayable` returns wrote 5 bytes while the original's `snapshot()`, which the step reads, held 0, so size 0 is logged | The JDK transport's own call that showed it is gone since #141; the defect lives in `LoggableRequestBody`, which this pull request keeps and fixes: its `toReplayable()` writes into the same capture (SD-63) |
| #257 | LoggableResponseBody holds its lock during blocking network reads, so close() can't interrupt them | fixed | **Closes** | SD-63 | `ObservedResponseBody`'s test: `close()` from another thread returns while a read is blocked. At `a204323`, probed (design §B.19; a drain blocked in the delegate's read): `close()` from another thread was still waiting on the lock the drain holds after 1 s | — |
| #258 | SSE streams with CR-only line endings deliver each event one message late | fixed | **Closes** | SD-83 | §6.11's blocking-source CR row. At `a204323`, probed (design §B.19; a source that stalls after `data: a\r\r`): no event within 1 s, event `a` only once the source ended | — |
| #260 | Closing an SseStream from another thread races the non-thread-safe Okio buffer | fixed | **Closes** | SD-83 | SD-83's stress test: cancel during reads of a buffered fast stream, OkHttp and JDK 21, 20 runs, no exception but the cancellation's. At `a204323`, probed (design §B.19; a close from another thread against a reader of a 4,000-event stream in an Okio buffer, 2,000 races, JDK 8u514): the closing thread clears the Okio buffer the reading thread is using, so in 20 and 16 races of two runs the reader failed with okio's `NullPointerException` or `ArrayIndexOutOfBoundsException`, or the closer's `close()` with okio's `EOFException` from `Buffer.clear` (a race, so the rate is the result) | — |
| #262 | HTTP spans never record the status code or mark 4xx/5xx as errors | fixed | **Closes** | SD-62 | `LoggingTest` with a recording tracer: a 503 attempt span carries the status and is marked as an error. At `a204323`, probed (design §B.19; a recording tracer): the 503's span received `end()` alone, no status attribute and no error | — |
| #266 | retry-after-ms is not clamped: async overflow (ArithmeticException) or a near-infinite sleep | fixed | **Closes** | SD-55 | `RetryAfterTest`: `retry-after-ms: 9223372036855` clamped, no `ArithmeticException`, no wait past `maxWait`. At `a204323`: the millisecond forms skip the 365-day clamp, so the async retry fails with `ArithmeticException` (probed, design §B.19: `DefaultAsyncRetryStep`'s future failed with `ArithmeticException: long overflow` after one send) and the sync one sleeps for the hint | — |
| #268 | Link-header pagination follows cross-origin and non-HTTP links with the template's Authorization header | fixed | **Closes** | SD-44 | §10.5's paginator rows (a pipeline with Auth, a lambda `Sender`, the empty pipeline, a `file:` link). At `a204323`, probed (design §B.19): B receives the template's `Authorization` | — |
| #270 | Netty bridge leaks a Response when the Netty future is cancelled before completion | fixed | **Closes** | SD-81 | `NettyTest`'s completion/cancellation race (1,000 aligned races, 10 runs, every `Response` closed once or delivered). At `a204323`, probed (design §B.19; the promise cancelled while its event loop was busy, then the source completed): the bridge ignores `trySuccess`'s `false`, and the `Response` was closed 0 times | — |
| #271 | Coroutine suspend facades and the Mono facade drop the Response on a cancel/complete race | fixed | **Closes** | SD-80, SD-82 | The same race in `CoroutinesTest` and `ReactorTest`. At `a204323`: a `Response` completing as `withTimeout` or `Mono.timeout` cancels is neither delivered nor closed (the coroutine facade probed, design §B.19: the future completed, then the job cancelled before its resumption ran, the `Response` neither delivered nor closed; the `Mono` facade probed too: a subscription disposed as the source future completed, 2,000 races, left 122 `Response`s neither delivered nor closed on JDK 8u514) | — |
| #276 | OkHttp async: 5 concurrent calls per host by default, and queue time isn't covered by the per-call timeout | fixed | **Closes** | SD-30, §8.3 | A contract row: six concurrent calls to one host whose server answers only once all six arrived complete. At `a204323`, probed (design §B.19): OkHttp's async path holds the sixth in its dispatcher queue; five had reached the server at 2 s, the sixth only after their 3 s holds ended | OkHttp is called only through `execute`, which its dispatcher does not limit per host (M5) |
| #282 | A throwing redirect predicate leaks the 3xx response | fixed | **Closes** | SD-23, §6.5 | §6.5's exit tests: a throwing `shouldRedirect` closes the 3xx. At `a204323`, probed (design §B.19): the predicate's exception surfaced and the 302's body was closed 0 times | — |
| #283 | Sync retry with zero delay never checks the interrupt flag and keeps re-sending | fixed | **Closes** | SD-55 | `RetryTest`: zero delay, thread interrupted between attempts → no further send. At `a204323`, probed (design §B.19; `HttpRetryOptions.fixed(5, ZERO)`, the thread interrupted during the first send of a 503): six sends, the 503 returned, the flag still set | — |
| #284 | Sync retry leaks the response when logging or sleep throws, and a throwing predicate drops the failure trail | fixed | **Closes** | SD-23, SD-55 | `RetryTest`: a `RetryDelay` returning `ChronoUnit.FOREVER.getDuration()` is clamped; a throwing predicate or delay closes the response (SD-23) and surfaces its exception with every earlier attempt's failure, the one it was judging included, as suppressed (SD-55, RETRY-34). At `a204323`, probed (design §B.19): the `FOREVER` delay surfaced `ArithmeticException: long overflow` with the 503 closed 0 times; a predicate throwing on the second failure surfaced its `IllegalStateException` with nothing suppressed | — |
| #297 | An interrupt during FileRequestBody.writeTo surfaces as a retryable IOException | fixed | **Closes** | SD-29, SD-55 | §10.3's `FileRequestBody` interrupt row: `InterruptedIOException`, flag kept, one attempt. At `a204323`, probed (design §B.19; `HttpRetryOptions.fixed(2, ZERO)`, the thread interrupted as the first send writes the body): the `ClosedByInterruptException` is classified retryable, the upload sent three times, and that exception surfaced with the flag set | — |
| #327 | OkHttp file upload reopens the path on the default filesystem (zipfs/Jimfs paths upload the wrong file) | fixed | **Closes** | SD-106 | `OkHttpTransportTest.fileRequestBodyIsReadFromItsOwnFileSystem`: the bytes of a zip archive's entry reach the server. At `a204323`, probed: the upload failed with `FileNotFoundException`, or, where a file with the entry's path was on disk, sent that file's bytes | — |
| #277 | OkHttp: a failed unknown-length body write ends the HTTP/2 stream cleanly (truncated body) | fixed | **Closes** | SD-105 | `OkHttpTransportContractTest.failedBodyOfUnknownLengthNeverReachesAnHttp2ServerAsComplete`: the server dispatches no request for a body that fails after 4 KiB. Before, probed: it dispatched a `POST` with those 4 KiB as the whole body | — |
| #328 | JDK streaming upload: the writer thread can be stranded when the JDK abandons the upload | fixed | **Closes** | SD-32 | `JdkHttpTransportContractTest.uploadTheServerEndsEarlyReleasesItsWriter` on JDK 11 and 21: the writers of 512 KB uploads the server resets, refuses early or never answers all return. At `a204323`, probed (10 uploads per ending over HTTP/2): 10 of 10 writers stayed parked for each ending on JDK 11.0.33, and 8, 3 and 10 of 10 on JDK 21.0.13 | On JDK 11–15 a cancelled call's writer lasts as long as its exchange (TRANSPORT-36) |
| #230 | UrlRedactor leaks credentials when the URL's userinfo contains more than one '@' | fixed | **Closes** | SD-70 | `UrlRedactorTest`: `redact(URL("https://bob@corp.com:S3CR3T@api.example/v1/items"))` keeps no secret and names `api.example`, with a query too (OBS-14); `redactUrlValue("//u:S3CR3T@h.example/x")`, the issue's second path, keeps no secret. At `a204323`, probed (design §B.19; JDK 8u514): both are returned verbatim, `S3CR3T` included (M19) | Fixed where `Logging`, every event payload and SD-29's messages carry URLs |
| #313 | UrlRedactor: a ';' separator gets past an allow-listed query parameter | fixed | **Closes** | SD-70 | `UrlRedactorTest`: an allow-listed `api-version=1;sig=S3CR3T` is redacted whole. At `a204323`, probed (design §B.19): `redact` of `https://api.example/x?api-version=1;sig=S3CR3T` returns it verbatim (M19) | As #230 |
| #302 | HttpHeaderName.fromString interns header names without bound when logging is on | fixed | **Closes** | SD-64, SD-70 | `LoggingTest` at HEADERS: 1,000 responses each with a distinct header name leave `HttpHeaderName`'s intern map (read reflectively) the same size. At `a204323`, probed (design §B.19): the map grew from 76 to 1,076 entries, since `InstrumentationEmitter.kt:224` interns every name | The new header comparisons never call `HttpHeaderName.fromString` per response header |
| #312 | Instrumentation post-processing failures leak the span and the live response; sync double-records metrics | fixed | **Closes** | SD-62, §6.5 | `LoggingTest`: a failure escaping after the attempt span started (a transport failure, a body wrapper that throws) ends the span once with the error and closes every response; a throwing tracer propagates, as OBS-20 says, and leaves no response open. At `a204323`, probed (design §B.19; a `Meter` whose `record` throws): a throw in the async step's post-processing failed the future with it, the span never ended and the response was closed 0 times | Its metrics half is moot: the code that records metrics goes with the steps whether SD-69 is confirmed or not (#545) |
| #314 | Obsolete HTTP-date formats (RFC 850, asctime) are rejected; RFC 9110 requires accepting them | fixed | **Closes** | SD-55 | `RetryAfterTest`'s RFC 850 and asctime rows, `Sunday, 06-Nov-94 08:49:37 GMT` read as 1994 (RFC 9110 §5.6.7). At `a204323`, probed (design §B.19; the clock a minute before that date): both forms parse to `null` where the IMF-fixdate gives `PT1M`, so the backoff applies | — |
| #397 | Fix stale and wrong KDoc in the JDK transport (cancel propagation, ProxyAuthenticator scope) | done | **Closes** | SD-32 | Review reads the three comments at the head | All three of its stale comments are corrected (SD-32) |
| #477 | Pagination: a null from a Java PaginationStrategy leaks the page response | fixed | **Closes** | SD-84 | The paginator ports: a Java strategy returning `null` closes the page's response (counted). At `a204323`, probed (design §B.19) with #477's own test: both paginators surfaced a `NullPointerException`, the page's response closed 0 times | — |

### 13.5 Fixed by the #552 work of §4.15

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #221 | Bound response-body reads on the JDK transport under the single per-call timeout | fixed | **Closes** | SD-104 | §10.3's read-timeout rows. At `a204323`, probed (design §B.19; JDK 11.0.33, 5 bytes per 3 s under a 1 s `timeout`): the read blocks until the server writes, the body read whole at 3,114 ms | Shape: the bound is the builder's `readTimeout` between body bytes (default 10 s), not the per-call `timeout` #221 names, which ends at the final headers (SD-16, SD-104); #221's comment names #150's per-phase `readTimeout`, which closing #150 left to the transport builders (#41) |
| #264 | Java cannot implement InstrumentationContext or use the value-class NOOP constants (mangled names) | fixed | **Closes** | SD-102 | The Java `Tracer`/`Span` implementation checked with `javap`. At `a204323`, probed (design §B.19; JDK 8 `javac`): a Java class implementing `InstrumentationContext` does not compile (`does not override abstract method getTraceState-0Ay6N4s()`), nor does `TraceId.getNOOP()` (`cannot find symbol`) | — |
| #291 | Configuration.getDuration can throw ArithmeticException, violating CFG-5's never-throw rule | fixed | **Closes** | SD-98 | `ConfigurationTest`: `getDuration` of `200000000000000d` returns the default. At `a204323`, probed (design §B.19): `ArithmeticException: long overflow` | — |
| #376 | Tracer KDoc names an OpenTelemetry module that doesn't exist | done | **Closes** | SD-102 | The `Tracer` KDoc names `sdk-instrumentation-otel` | — |
| #390 | Move the duplicated dropped-header logging from both transports into sdk-core | done | **Closes** | SD-105 | `OutboundHeaderPolicyTest` replaces the two byte-identical tests | — |
| #391 | OkHttp: fold FileRequestBodyAdapter and ContentTypeResolver into SdkRequestBodyAdapter | done | **Closes** | SD-105, SD-106 | `git grep -n -e FileRequestBodyAdapter -e ContentTypeResolver -- '*.kt'` prints nothing at the head | Shape: `SdkRequestBodyAdapter` has no file branch; `FileRequestBody.writeTo` reads the file |
| #392 | Deduplicate NonProxyHostSelector across both transports (ProxyOptions.toProxySelector()) | done | **Closes** | SD-105 | One `ProxyOptions.toProxySelector()` test replaces both selector tests | — |
| #418 | Delete util/Annotations.kt and drop kotlin-reflect from sdk-core's runtime dependencies | done | **Closes** | SD-100 | `:sdk-core:dependencies --configuration runtimeClasspath` lists no `kotlin-reflect` | — |
| #476 | http/response: body-read loops spin forever when a source returns 0 bytes | fixed | **Closes** | SD-107 | `ZeroReadBodyLoopTest`'s first three tests, extended with `buffered` and `peek`, end within the failsafe. At `a204323`, probed (design §B.19): all four time out after 2 s | Its fourth test spins inside the Okio adapter, which #476's Out of scope leaves to #323 |

### 13.6 Test gaps

Classed by whether the new suites carry each scenario the issue lists.

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #331 | Add missing tests for the stage HTTP pipeline (key credential on cross-origin redirect, async cancel, 303, ftp:/file:) | done | **Closes** | §10.5 | Each bullet has a successor: §10.5's #228 row, `EngineTest`/`RetryTest` cancel rows (#235, #247), `RetryTest`'s same-instance row (#222), `RedirectTest`'s `ftp:`/`file:` rows (#245), §10.5's 303 row (#246) | Its subject, the stage pipeline, is deleted; the scenarios are carried |
| #332 | Add missing tests for pagination and the recovery chain (collectAllAsync cancel, huge retry-after-ms, dot segments) | partly done | **Referenced** | §10.5, SD-55, SD-84 | Carried: #237's, #266's and #223's scenarios; #238's and #265's are moot with a regression row | The `.`/`..` path-parameter test (#267) and the blank-next-link test (#315) stay |
| #333 | Add missing instrumentation tests (HeaderValueRedactor, multi-@ userinfo, throwing tracer/meter, async cancel) | partly done | **Referenced** | SD-62, SD-69, SD-70 | Carried: `Location` redaction, multi-`@` userinfo (#230's `UrlRedactorTest` row), a throwing tracer, streaming bodies, async cancel (`LoggingTest`, `EngineTest`); the metric rows are moot | A `Content-Location` row through `Logging` stays (`LoggingTest` names `Location` only) |
| #334 | Add missing async-adapter and shrink tests (ServiceLoader under R8, coroutine orphan close, virtual-thread cancel, no-SLF4J) | partly done | **Referenced** | SD-80–SD-82, SD-85, SD-87 | Carried: the late-response close race; the virtual-thread rows are moot | `ServiceLoader` under R8 (SD-87 keeps the explicit install), a no-SLF4J adapter round trip and the Tristate tests (#269, #272) stay |
| #335 | Transport spec clauses with no real test (native cancel, explicit Content-Type, 503 Retry-After, concurrency, JDK 21 close) | partly done | **Referenced** | §10.3, SD-105 | Carried: TRANSPORT-7 at the wire, TRANSPORT-10, TRANSPORT-26, OkHttp's derived retry setting | TRANSPORT-8's OkHttp-internal cancel, the concurrency clauses, TRANSPORT-16 on JDK 21 (#242), TRANSPORT-18's writer-side failure and #274's 503 stay |
| #484 | Instrumentation steps: no test asserts the redacted url.full or the forwarded query allow-list | done | **Closes** | SD-62, SD-70 | `LoggingTest` on both drivers asserts the exact redacted `url.full` on both events and a non-default `allowedQueryParamNames` reaching the `Location` header; #484's plant (log `request.url.toString()`) fails it | — |
| #514 | auth: test every credential carrier through every path that re-aims a request | done | **Closes** | §10.5 | §10.5's security suite, whose carrier list is checked against the tree | — |
| #515 | UrlRedactor: test with a secret in every URL component and spelling | done | **Closes** | SD-70, §10.5 | §10.5's URL corpus (`UrlCorpusTest`): spellings generated from RFC 3986's authority grammar and every hostile class found, a secret token in every slot, no token any of OkHttp, `URI` and `URL` reads outside the path surviving `redact` or `redactUrlValue`, and the scheme, host, port and path kept (OBS-11…16); `redactUrlValue("wss://u:S3CR3T@h/x")` and an `http(s)` URL with no authority (`https:/u:S3CR3T@h/x`) among its rows. At `a204323`: both return the secret (M19) | Shape: the corpus is in `sdk-core` with OkHttp as a test-only dependency, its parser the oracle, where the issue asks for no new dependency; the no-authority spelling joins the scheme list (SD-70) |

### 13.7 Left open on a symbol or mechanism the pull request touches

Each is named in the PR body with the reason here, so a reader of the diff does not take it as closed.

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #41 | Add a per-phase Timeout value type (connect/read/write/request) | left open | **Referenced** | SD-16 | — | No per-phase timeout type: per-phase settings stay on the transport builders, as the comment closing pull request #150 decided |
| #159 | Reconsider transport-config surface: delegate pass-through settings to the underlying client | left open | **Referenced** | SD-31 | — | SD-31 drops `followRedirects` from both builders and derives a BYO OkHttp client with redirects, connection retries and its origin `authenticator` off (its item 2; needs maintainer confirmation, reversing "keeping every option for now"; refused, the builders keep the option and #159 stays open as now); the rest of the transport-config surface is its own |
| #212 | Add transport-agnostic response decompression and Accept-Encoding negotiation | left open | **Referenced** | §6.4 | — | Written against the step pipeline; after this pull request it is a plugin, its Direction to be restated |
| #213 | Add sdk-instrumentation-otel: wire the observability seams to an OpenTelemetry backend | left open | **Referenced** | SD-102 | — | `sdk-instrumentation-otel` is built unpublished; publication waits on #457 |
| #214 | Add an OAuth2 BearerTokenProvider adapter module (client-credentials and refresh-token grants) | left open | **Referenced** | SD-57 | — | Takes #463's client-credentials; its adapter implements `TokenCredential`, not the deleted `BearerTokenProvider` |
| #215 | Add a challenge-driving AUTH pillar step for end-to-end Basic and Digest authentication | left open | **Referenced** | SD-56 | — | A challenge-driven Basic/Digest flow is an `Authenticator.onChallenge`; Digest waits on #464 |
| #216 | Add a proactive client-side rate-limiter pipeline step (token bucket) | left open | **Referenced** | SD-50 | — | As #212; a rate limiter waits through `Call.awaitUntil` |
| #217 | Add a byte-transfer progress primitive for uploads and downloads | left open | **Referenced** | SD-63 | — | As #212; progress would observe bodies as `Logging` does |
| #231 | ProxyOptions writes proxy credentials from HTTPS_PROXY to WARN logs | left open | **Referenced** | SD-100, SD-101 | — | `ProxyOptions` moves to `client` and becomes builder-only; its credential logging is untouched |
| #428 | Fix stale and wrong text in ProxyOptions | left open | **Referenced** | SD-100, SD-101 | — | As #231; its text is untouched |
| #232 | SLF4J 2.x is required at runtime but never declared (NoClassDefFoundError without it, NoSuchMethodError on 1.7) | left open | **Referenced** | SD-48 | — | The MDC propagator registers only when SLF4J loads, so no new call path needs SLF4J; the packaging question is #473's |
| #242 | JDK transport close() can block indefinitely on JDK 21+ while a response body is open | left open | **Referenced** | SD-104, §10.3 | — | `close()` is not rewritten (SD-104 leaves its watchdog executor alone); §10.3's rows close their bodies first |
| #393 | JDK transport: remove the dead ownedExecutor wiring | left open | **Referenced** | SD-104 | — | The dead `ownedExecutor` branch of `close()` is untouched |
| #398 | Add MediaType.parseOrNull to replace the duplicated Content-Type try/catch in both ResponseAdapters | left open | **Referenced** | SD-105 | — | `ResponseAssembly` takes the header copy and the close on failure, not the Content-Type parse |
| #399 | JDK transport: inline default-timeout constants that only feed the Builder | left open | **Referenced** | SD-104 | — | SD-104 adds a read-timeout default beside the constants #399 inlines; they are untouched |
| #253 | 'Immutable' models expose their internal mutable collections (MediaType.parameters constants are mutable from Java) | left open | **Referenced** | SD-16, SD-75 | — | SD-16 removes `RequestOptions.tags`, one of its sites; the HTTP models' collections stay its own |
| #506 | HTTP models: test every public collection accessor by downcasting and mutating it | left open | **Referenced** | SD-75 | — | SD-75 tests each collection a new type returns by downcasting; the HTTP models' accessors stay its own |
| #255 | A failed error-body read hides the HTTP error behind a plain IOException (status lost) | left open | **Referenced** | SD-68 | — | `throwOnError` is not rewritten |
| #274 | OkHttp silently re-sends a 503 with Retry-After: 0 once, including POSTs | left open | **Referenced** | SD-31 | — | No OkHttp client setting controls its 503 follow-up (M5); the transport's KDoc says so |
| #275 | OkHttp per-call timeout cannot exceed the client's read/connect/write timeouts | left open | **Referenced** | SD-30, SD-32 | — | By design: the call deadline is an upper bound and a transport's own timeouts stay bounds below it; left for the maintainer to close as such |
| #278 | SOCKS proxy settings are silently ignored (JDK goes direct; OkHttp drops SOCKS credentials) | left open | **Referenced** | SD-105 | — | `ProxyOptions.toProxySelector()` replaces both `NonProxyHostSelector`s with today's behaviour; SOCKS handling is its own |
| #286 | AuthChallengeParser drops every parameter after an empty list element | left open | **Referenced** | SD-57 | — | SD-57's Bearer-challenge detection reads `AuthChallengeParser`, which is not rewritten |
| #287 | A token68 starting with '/' drops the whole auth challenge | left open | **Referenced** | SD-57 | — | As #286 |
| #289 | Digest nonce-counter eviction is not harmless, contrary to its documentation | left open | **Referenced** | SD-107 | — | SD-107's #353 change keeps the eviction's behaviour and calls the evicted nonce arbitrary; the replay risk and AUTH-19's claim wait with Digest on #464 |
| #256 | Request.url(String) accepts non-URI URLs; OkHttp encodes them while the JDK transport throws URISyntaxException | left open | **Referenced** | SD-29 | — | The JDK transport now fails a URL `java.net.URI` rejects with an `IllegalArgumentException` quoting no secret; OkHttp still encodes and sends it, and validating at `Request.url` is its own |
| #323 | Okio adapter deviates from the I/O contracts (write(n+1) AIOOBE, 0-byte read spin, skip(-1)) | left open | **Referenced** | SD-107 | — | #476's fourth test spins inside the Okio adapter's `peek`; the adapter's contract fixes are its own |
| #298 | FileRequestBody position+count can overflow, and its constructor throws an undeclared checked exception | left open | **Referenced** | SD-106 | — | SD-106 rewrites `FileRequestBody`'s KDoc and deletes `toByteBuffer`; its constructor's checks are untouched |
| #303 | toString() on Headers, Request, Response and AuthorizationHeader prints credentials | left open | **Referenced** | SD-57, SD-75, SD-101, §1.4 | — | `Request`, `Response` and `Headers` are not rewritten; the new types and `AuthorizationHeader` print no header value |
| #304 | ServerSentEvent.data exposes a mutable list | left open | **Referenced** | SD-83 | — | The push parser replaces the reader's internals; `ServerSentEvent` keeps its surface |
| #308 | SseStream/TypedSseStream release can throw self-suppression and replace the real error | left open | **Referenced** | SD-83 | — | As #304, for `SseStream` and `TypedSseStream` |
| #309 | TypedSseStream mishandles a Java mapper that returns null | left open | **Referenced** | SD-83 | — | As #308 |
| #422 | Remove dead public SSE surface (ServerSentEventListener, readServerSentEventsAsIterable, isEmpty) | left open | **Referenced** | SD-83, SD-101 | — | As #304; SD-101 names `readServerSentEventsAsIterable` as the Java route to the `Sequence` form, which #422 proposes deleting |
| #423 | SseStream: collapse three factories into one | left open | **Referenced** | SD-83 | — | As #308 |
| #465 | SSE: one response-owning typed EventStream with map, and a mapper that sees the whole event | left open | **Referenced** | SD-80, SD-82, SD-83 | — | As #304; the adapters' `serverSentEvents(…)` own one response per subscription |
| #305 | SSE end-of-stream dispatch and last-event-id handling diverge from WHATWG | left open | **Referenced** | SD-83 | — | SSE-14's end-of-input dispatch is kept, the divergence #338 records as deliberate |
| #319 | Pagination strategies reuse a one-shot request body for pages 2..N | left open | **Referenced** | SD-84 | — | Pagination strategies are the pagination engine (#461, #462), beyond taking a `Sender` |
| #321 | Pagination spins forever on a repeated cursor with the default maxPages = Long.MAX_VALUE | left open | **Referenced** | SD-84 | — | As #319, for the walk's termination |
| #417 | Unused pagination surface: Page.previous/first/last links and PagingOptions offset/pageSize/pageIndex | left open | **Referenced** | SD-84 | — | As #319 |
| #322 | X-RateLimit-Reset sent as delta-seconds is read as a 1970 epoch, causing an immediate retry | left open | **Referenced** | SD-55 | — | `X-RateLimit-Reset` is parsed only when the caller lists it |
| #326 | Detekt is disabled on three modules even in CI, where it would not crash | left open | **Referenced** | SD-85, SD-97 | — | The virtual-threads module, one of the three detekt skips, is deleted; the JDK transport's skip stays |
| #400 | Move the JDK-11/21 toolchain overrides and the detekt-disable block into a root convention | left open | **Referenced** | SD-85, SD-97 | — | As #326 |
| #329 | Transport builders accept timeouts that break or disable every request (Duration.ZERO, sub-millisecond) | left open | **Referenced** | SD-104 | — | The new `readTimeout` takes `Duration.ZERO` as no bound, as OkHttp does; the builders' other timeouts keep its gap |
| #336 | SSE/IO test gaps, and docs/io.md contradicts ServiceLoader auto-discovery | left open | **Referenced** | SD-83, SD-106 | — | SD-106 rewrites another paragraph of `docs/io.md`; the CR test is carried by §6.11 and the `interruptibleFuture` test is moot |
| #485 | Leak detection docs: say that closing only a body's source and dropping an SseStream are reported, and why the live set needs no XCUT-14 cap | left open | **Referenced** | SD-82, SD-98 | — | README's leak caveats are rewritten for SD-98 and `readServerSentEventsAsFlux` is deleted; its two README items and §15.10's stay |
| #497 | Spec: 30 requirements are defined only in Appendix C; decide whether index rows are normative | left open | **Referenced** | SD-89 | — | Of its 30 index-only rows, RECOV-17…31 and RECOV-34 retire with the recovery layer and RECOV-32 and RECOV-33 move into §8.2's body; which text is normative stays its decision |
| #502 | JDK transport: document the body length-mismatch failure and fix two inaccurate KDoc comments | left open | **Referenced** | SD-31, SD-32 | — | The JDK transport's class KDoc is edited for redirects, re-sends and cancellation; the length-mismatch sentence is its own |
| #338 | product-spec.md: resolve internal contradictions (RETRY-27/20, RETRY-2/XCUT-6, PIPE-40/REDIR-6, OBS-32, BODY-9, §8.3) | left open | **Referenced** | SD-89, §1.2 | — | Decided: its RETRY-27/20, RETRY-2/XCUT-6, PIPE-40/REDIR-6/22, OBS-32 and §8.3 rows (SD-89). Left: SSE-14/16's divergence, which SD-83's amendments keep, and its rows in sections not rewritten |
| #348 | Declare the 8 KiB I/O chunk size once instead of four times | left open | **Referenced** | SD-63 | — | One of its four sites, `LoggableResponseBody`, is deleted; the other three stay |
| #350 | Fix wrong comments in the HTTP models (HttpExceptions, ResponseExtensions, RequestBody, QueryParams, HttpHeaderName) | left open | **Referenced** | SD-107 | — | SD-107 rewrites the bodies of the `deserialize` overloads, not the `@throws` it corrects |
| #362 | Simplify Configuration.parseDuration | left open | **Referenced** | SD-98 | — | SD-98 adds only #291's catch to `Configuration.parseDuration`; its simplification is its own |
| #372 | ClientLogger cleanups (duplicate MDC constants, single-use helpers, KClass constructor overloads, stale KDoc) | left open | **Referenced** | SD-101 | — | SD-101 removes `ClientLogger`'s `KClass` constructors; its other cleanups are untouched |
| #373 | Span.NOOP and NoopSpan are two public names for one singleton | left open | **Referenced** | SD-102 | — | SD-102 replaces `Span.context` with `traceId` and `spanId`; `Span.NOOP` and `NoopSpan` both stay |
| #408 | Fix retry docs that describe behaviour the code no longer has | left open | **Referenced** | SD-89, SD-90 | — | The documents it corrects are partly rewritten; it keeps the items outside the rewritten sections |
| #495 | docs/codegen: fix the SERDE-27, redirect, PIPE-citation and overload claims in the service-layer docs | left open | **Referenced** | SD-90 | — | As #408 |
| #496 | Spec: fix the §18 SEAM-17 pointer, the requirement-format legend, and Appendix B's stated scope | left open | **Referenced** | SD-89 | — | As #408 |
| #499 | CLAUDE.md: list the spec, codegen and release docs and the current serde types; add the docs to the README table | left open | **Referenced** | SD-91 | — | As #408 |
| #419 | Delete the dead util/Uuids.kt (and spec CFG-32) | left open | **Referenced** | SD-99 | — | `util` is dissolved, so SD-99 moves `Uuids` into the internal tier unchanged; deleting it is its own |
| #425 | Simplify the DateTimeRfc1123 parser | left open | **Referenced** | SD-99 | — | As #419, for `DateTimeRfc1123` |
| #427 | SdkInfo.javaVendor and SdkInfo.osName are unused | left open | **Referenced** | SD-99 | — | As #419, for `SdkInfo`'s two unused properties |
| #429 | ValueEquality is public with no callers: delete or keep (owner call) | left open | **Referenced** | SD-99 | — | As #419: `ValueEquality` moves into the opt-in tier, out of the dump, with no production caller; the owner's keep-or-delete call stays open |
| #421 | Remove unused I/O contract members (slice, readUtf8Line, bufferedSink, buffer) | left open | **Referenced** | SD-106 | — | Waits on #474, as #453's I/O part does |
| #454 | Spec: describe body behaviour instead of freezing I/O-library internals; fix the doc drift | left open | **Referenced** | SD-106 | — | As #421 |
| #432 | Move the test wiring repeated in ten module scripts into the root build | left open | **Referenced** | SD-7, SD-76, SD-102 | — | The three new modules' build scripts repeat the test wiring it moves to the root |
| #450 | Encode request/response body ownership rules in the types | left open | **Referenced** | SD-101 | — | Body ownership in the types is its own design |
| #451 | Bound and expose every hidden full-body buffering path on the request side | left open | **Referenced** | SD-101 | — | Request-side buffering is its own design |
| #452 | Model fixes: redact toString, drop data class on Request/Response, make Response.body non-null | left open | **Referenced** | SD-101 | — | `Request` and `Response` stay data classes; SD-101 converts only the classes #469 names |
| #466 | Operations: Serde-encoded body at assembly, path params that keep /, and per-operation metadata | left open | **Referenced** | SD-88 | — | Per-operation metadata beyond `RequestOptions.operationName` and attributes |
| #478 | JDK transport: default-mode by lazy initializes the body-writer executor under a monitor | left open | **Referenced** | SD-104 | — | `RetryRecovery`'s scheduler, one of its two sites, is deleted; `BodyPublishers`' executor is untouched; SD-104's watchdog executor is built with the transport, never through a default-mode `lazy` |
| #482 | Cross-transport behavioral divergences between the OkHttp and JDK transports | left open | **Referenced** | §10.3 | — | `HttpTransportContract` settles the divergences its cases cover; the issue lists more |
| #494 | Response.deserialize and jsonHandler: a zero-length body (e.g. a 204) is not treated as missing (SERDE-27) | left open | **Referenced** | SD-107 | — | The two `deserialize` overloads share one helper, where the fix then lands once; the fix is a SERDE-27 behaviour change |
| #503 | JDK transport: run the module's tests on JDK 21 as well as JDK 11 | left open | **Referenced** | §10.3 | — | Only the JDK transport's contract subclass runs on JDK 21 |
| #505 | sdk-shrink-test: the R8 guard still passes with 58 of the 60 shipped keep-rule directives deleted one at a time | left open | **Referenced** | SD-87 | — | A plugin-SPI keep rule is added only if deleting it makes `r8Run` fail |
| #507 | build: fail when a published API dump holds a name Java cannot call | left open | **Referenced** | SD-101 | — | A build rule; SD-101's grep holds this pull request to it |
| #508 | build: forbid ::addSuppressed callable references in main sources | left open | **Referenced** | SD-55 | — | A build rule; SD-55's suppressed-trail rule holds this pull request to it |
| #512 | detekt: forbid synchronized, @Synchronized and default-mode lazy in main sources | left open | **Referenced** | SD-52, SD-104 | — | A build rule; the pull request adds no `synchronized` and no default-mode `lazy` |
| #523 | CI: test the Java 8 modules on newer JDKs too | left open | **Referenced** | SD-78, §6.2, §10.3 | — | `testOnJdk21` runs only the engine tests, §6.7's classes, §10.5's URL corpus, the kit and the JDK contract tests; the rest of the suites stay its own |

### 13.8 Unaffected

Matched a search term without touching anything the pull request changes. "(§12)" marks the issues the design's §12
names as left untouched.

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #55 | Generate two-tier raw/cooked service methods | unaffected | **Untouched** | — | — | Codegen |
| #66 | Capture strict structured-output JSON-schema encoding rules | unaffected | **Untouched** | — | — | Codegen |
| #69 | Emit a Spring Boot starter per generated API | unaffected | **Untouched** | — | — | Codegen |
| #164 | Spike: choose the reporting level when field("event") collides with the event-name tag | unaffected | **Untouched** | — | — | `ClientLogger` event-field diagnostics |
| #165 | Spike: revisit the throttle granularity of the dropped-event-field diagnostic | unaffected | **Untouched** | — | — | As #164 |
| #166 | Spike: add test coverage for event-key dedup edge cases | unaffected | **Untouched** | — | — | As #164 |
| #224 | docs: document response caching, cookie storage, and connection-pool sizing as deliberate non-goals | unaffected | **Untouched** | — | — | Documents non-goals |
| #233 | sdk-core plus a transport without sdk-io-okio3 fails every call with 'No IoProvider installed' | unaffected | **Untouched** | — | — | `IoProvider` resolution |
| #240 | RequestBody.create(BufferedInputStream, len) calls mark(len) and buffers the whole upload in memory | unaffected | **Untouched** | — | — | `RequestBody.create` (§12) |
| #251 | Digest auth fails for non-ASCII usernames/realms and hashes non-Latin-1 passwords as '?' | unaffected | **Untouched** | — | — | Digest (#464) |
| #267 | Path parameters '.' and '..' allow dot-segment path injection in OperationRequestAssembler | unaffected | **Untouched** | — | — | `OperationRequestAssembler` |
| #269 | Tristate: a missing key decodes as Null instead of Absent (a PATCH round-trip clears fields) | unaffected | **Untouched** | — | — | Tristate decoding (§12) |
| #273 | No module declares api(...) dependencies, so consumers get compile errors for types in public signatures | unaffected | **Untouched** | — | — | Published dependency scopes; no published module is added |
| #280 | JDK protocol mapping throws NoWhenBranchMatchedException for HTTP/3 (JDK 26+) | unaffected | **Untouched** | — | — | JDK protocol mapping |
| #288 | Digest -sess without qop produces a response the server can never verify | unaffected | **Untouched** | — | — | Digest (#464) |
| #290 | Digest uri is wrong for proxy authentication (absolute-form / CONNECT) | unaffected | **Untouched** | — | — | Digest (#464) |
| #293 | BasicChallengeHandler accepts a username containing ':' (RFC 7617) | unaffected | **Untouched** | — | — | `BasicChallengeHandler` (#464) |
| #295 | Outbound non-ASCII header validation can be bypassed (addUnsafeNonAscii, Headers copy/addAll, Request.headers) | unaffected | **Untouched** | — | — | `Headers` validation |
| #306 | One bad ServiceLoader entry aborts all IoProvider discovery | unaffected | **Untouched** | — | — | `IoProvider` discovery |
| #307 | The same IoProvider loaded by two classloaders is reported as ambiguous | unaffected | **Untouched** | — | — | `IoProvider` discovery |
| #311 | TeeSink.write(Buffer, n) throws IndexOutOfBoundsException instead of IOException when n exceeds the source | unaffected | **Untouched** | — | — | `TeeSink` |
| #330 | build-logic cannot auto-provision its JDK 21 toolchain (foojay resolver missing from its settings) | unaffected | **Untouched** | — | — | `build-logic` toolchain |
| #342 | MediaType.parse re-implements of(); remove the empty isHeaderUnsafe wrapper | unaffected | **Untouched** | — | — | `MediaType` |
| #344 | MultipartBody.Part.file/serialized repeat RequestBody.create | unaffected | **Untouched** | — | — | `MultipartBody` (§12) |
| #345 | Headers.entries()/QueryParams.entries() copy maps by hand; QueryParams.parse has redundant checks | unaffected | **Untouched** | — | — | `Headers`, `QueryParams` |
| #349 | Remove Method.method, an alias of name | unaffected | **Untouched** | — | — | `Method` |
| #351 | DigestChallengeHandler: replace hand-rolled hex encoding with Kotlin's toHexString | unaffected | **Untouched** | — | — | Digest (#464) |
| #352 | DigestChallengeHandler: remove dead defensive helpers and verbose challenge selection | unaffected | **Untouched** | — | — | Digest (#464) |
| #354 | Fold CompositeChallengeHandler into ChallengeHandler.of and drop the unreachable isProxy default | unaffected | **Untouched** | — | — | `ChallengeHandler` family (#464) |
| #355 | Share the RFC 7230 token check and quoted-string formatting between auth and http/common | unaffected | **Untouched** | — | — | Token checks in `auth` and `http.common` |
| #357 | Tidy the AuthChallengeParser loop and cursor | unaffected | **Untouched** | — | — | `AuthChallengeParser` internals |
| #358 | Derive DigestAlgorithm.fromString from the enum entries | unaffected | **Untouched** | — | — | Digest (#464) |
| #359 | Make DigestChallengeHandler's companion object private | unaffected | **Untouched** | — | — | Digest (#464) |
| #363 | Remove the duplicated Authorization/Proxy-Authorization header choice in Basic and Digest | unaffected | **Untouched** | — | — | Basic and Digest handlers (#464) |
| #367 | LoggingEvent: route six field(...) overloads through one private put() | unaffected | **Untouched** | — | — | `LoggingEvent` (§12) |
| #368 | Remove the double DEBUG check in the dropped-event-field diagnostic | unaffected | **Untouched** | — | — | `ClientLogger` diagnostics |
| #375 | HeaderValueRedactor: tighten visibility and nullability | unaffected | **Untouched** | — | — | `HeaderValueRedactor`, which `Logging` calls unchanged |
| #404 | Write the quote-aware header splitter once instead of three times | unaffected | **Untouched** | — | — | Header splitting in pagination and `MediaType` |
| #409 | Simplify the pagination strategies' parse bodies and inline RequestRebuilder.withUrl | unaffected | **Untouched** | — | — | Pagination strategies (§12) |
| #426 | TypeRef.rawClass is unused and partly unreachable | unaffected | **Untouched** | — | — | `TypeRef` |
| #433 | SlicedOkioBufferedSource re-implements what Okio already does | unaffected | **Untouched** | — | — | Okio `slice` (#474) |
| #435 | serde-jackson Extensions.kt re-implements Jackson built-ins | unaffected | **Untouched** | — | — | Serde |
| #436 | Okio adapter: remove duplicated read/write paths and a redundant require(1L) | unaffected | **Untouched** | — | — | Okio adapter |
| #437 | Remove unused or duplicated build config (junit-jupiter, retired OSSRH snapshot repo, wrong per-module comments) | unaffected | **Untouched** | — | — | Build configuration |
| #438 | JacksonObjectMappers.defaultObjectMapper as one builder chain; fix a broken KDoc link | unaffected | **Untouched** | — | — | Serde |
| #439 | TristateModule: remove the empty public Companion and an unreachable branch | unaffected | **Untouched** | — | — | Serde |
| #440 | OkioBufferedSource: replace the secondary constructor with default arguments | unaffected | **Untouched** | — | — | Okio adapter |
| #480 | OkHttp transport completes a known-length upload whose body swallowed the over-length rejection | unaffected | **Untouched** | — | — | OkHttp upload |
| #481 | JDK transport: replace the PipedInputStream body pipe with a lock-based bounded pipe | unaffected | **Untouched** | — | — | JDK body pipe |
| #489 | sdk-serde-jackson: JsonFieldModule KDoc corrections and a missing @JsonUnwrapped container test | unaffected | **Untouched** | — | — | Serde |
| #490 | sdk-serde-jackson: nested JsonField levels each re-buffer their subtree, so decode cost grows with depth × size (undocumented) | unaffected | **Untouched** | — | — | Serde (§12) |
| #491 | sdk-serde-jackson: OpenEnum doc and SERDE-35 corrections, and two tests that do not pin what they claim | unaffected | **Untouched** | — | — | Serde |
| #492 | sdk-serde-jackson: decode OpenEnum map keys through of(String) instead of Jackson's constructor fallback | unaffected | **Untouched** | — | — | Serde |
| #498 | docs/release-automation.md: correct the ruleset, OSSRH, metadata and masking statements, and tighten the workflow outline | unaffected | **Untouched** | — | — | Release documentation |
| #500 | JDK transport: eager body copy allocates a whole flushed chunk before the declared-length check | unaffected | **Untouched** | — | — | JDK body copy |
| #501 | Spec: TRANSPORT-18 tests a SHOULD as required and ties the length-mismatch type to the copy bound | unaffected | **Untouched** | — | — | Spec TRANSPORT-18 |
| #504 | JDK transport: test request-body streaming over HTTP/2 with TLS, the default protocol | unaffected | **Untouched** | — | — | JDK HTTP/2 test |
| #510 | build: hold each published module's dependency scopes to its API dump | unaffected | **Untouched** | — | — | Dependency-scope build rule |
| #511 | detekt: run the type-resolved rules in check | unaffected | **Untouched** | — | — | detekt configuration |
| #513 | build: give every test a default JUnit timeout | unaffected | **Untouched** | — | — | JUnit timeouts |
| #516 | AuthChallengeParser and MediaType: round-trip test over every spelling RFC 9110 and RFC 7235 allow | unaffected | **Untouched** | — | — | Parser round-trip tests |
| #518 | detekt: turn on TooGenericExceptionCaught and SwallowedException | unaffected | **Untouched** | — | — | detekt configuration |
| #519 | detekt: turn on the UndocumentedPublic rules | unaffected | **Untouched** | — | — | detekt configuration |
| #521 | detekt: turn the WildcardImport backstop back on | unaffected | **Untouched** | — | — | detekt configuration |
| #522 | detekt: turn on the default-off rules the styleguide names | unaffected | **Untouched** | — | — | detekt configuration |

## 14. Closed issues the design names or follows

Closed issues (and one closed pull request) whose recorded decision the design follows or departs from, and one the
searches found that records none.

| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |
|---|---|---|---|---|---|---|
| #5 | feat: io modular solution | unaffected | **Closed already** | §12 | — | Found by the six later search terms; its I/O module work records no decision this pull request meets |
| #9 | AuthStep rejects a non-HTTPS cross-host redirect instead of proceeding without a credential | followed | **Closed already** | SD-43 | §10.5's plaintext row | A downgrade hop to an untrusted origin is forwarded credential-free |
| #14 | Bounded response-body capture can loop forever on a Source that returns 0 bytes | followed | **Closed already** | SD-63, SD-107, §10.1 | `ObservedResponseBody`'s zero-read row | A zero read is a contract violation, at every body loop (#476) |
| #17 | Body-less non-idempotent requests (e.g. bare POST) are no longer retried — document and test | followed | **Closed already** | SD-55 | `RetryTest`'s deciding inputs | A body-less POST without the idempotency header gets one attempt |
| #23 | Wire HttpExceptionFactory.fromResponse into the error path | followed | **Closed already** | SD-68 | The `ThrowOnHttpError` port | `HttpExceptionFactory` stays the error path |
| #31 | Add an async retry step at the RETRY stage | followed | **Closed already** | SD-25, SD-55 | `RetryTest`'s async rows | Async retry is the one Retry slot on the async driver |
| #32 | Add an async bearer-auth step with background token refresh | followed | **Closed already** | SD-57 | `AuthTest`'s refresh-ahead rows | Background refresh kept; OAuth token exchange stays outside `sdk-core` (#214) |
| #33 | Evict a bearer token on a 401 challenge instead of waiting for the expiry margin | followed | **Closed already** | SD-57 | `AuthTest`'s challenge rows | `onChallenge` evicts exactly the rejected token |
| #37 | Collapse HttpResponseException into HttpException and hoist a Retryable interface | followed | **Closed already** | SD-55 | `RetryTest`'s exception axis | The `Retryable` capability decides first |
| #38 | Reconcile divergent retry defaults and backoff formulas | followed | **Closed already** | SD-54 | `RetryTest`'s defaults row | One backoff and one set of retry defaults |
| #42 | Ship an opt-in server-driven retry predicate (X-Should-Retry) | followed | **Closed already** | SD-54 | `RetryTest`'s `ServerOverrideRetryPredicate` rows | The predicate moves to `plugins` |
| #44 | Optional per-attempt retry-count request header | followed | **Closed already** | SD-54 | `RetryTest`'s `attemptHeader` rows | Ported as Retry's `attemptHeader` option |
| #45 | Opt-in resource leak detector (log-only, no auto-close) | followed | **Closed already** | SD-98 | `LeakDetectorTest`'s system-property route | Leak detection stays opt-in; the global-slot route goes if SD-98 is confirmed |
| #46 | HttpLogLevel.fromEnv with a caller-supplied key and source | followed | **Closed already** | SD-98 | — | `HttpLogLevel.fromConfiguration` stays caller-keyed |
| #47 | Redact secrets in KeyCredential and NamedKeyCredential toString() | followed | **Closed already** | SD-57, SD-101 | `AuthTest`'s `toString` rows | No credential type or authenticator prints a secret |
| #48 | Add a checkRequired(name, value) builder helper | followed | **Closed already** | SD-99 | — | Builders keep `checkRequired`, now in the internal tier |
| #63 | Generate per-operation auth descriptors with a precedence ladder | reversed | **Closed already** | SD-60 | — | The descriptor ladder is deleted if SD-60 is confirmed; the PR body says why |
| #77 | Document why the HTTP pipeline uses ordered stages rather than nested client decorators | reversed | **Closed already** | §9.3 | — | The approved design replaces ordered stages; §9.3 rewrites the section written for #77 (pull request #86) |
| #122 | Decide whether executeAsync should catch Exception or RuntimeException for adaptation failures | followed | **Closed already** | §10.3 | §10.3's synchronous-failure row | `executeAsync` keeps routing adaptation failures through its stage, `execute` throws them |
| #150 | feat: add per-phase timeout value type to sdk-core (pull request, closed unmerged) | followed | **Closed already** | SD-16 | — | Per-phase timeouts stay on the transport builders (#41) |

## 15. Counts

Derived from the rows, never kept by hand. With `F=docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md`:

```bash
grep -cE '^\| #[0-9]+ \|' "$F"                                     # rows
grep -E '^\| #[0-9]+ \|' "$F" | awk -F' \\| ' '{print $3}' | sort | uniq -c   # by verdict
grep -E '^\| #[0-9]+ \|' "$F" | awk -F' \\| ' '{print $4}' | grep -oE '^\*\*[A-Za-z ]+\*\*' | sort | uniq -c
grep -E '^\| #[0-9]+ \|' "$F" | awk -F' \\| ' '$4 ~ /if SD-/' | wc -l      # rows a confirmation decides
```

358 rows, one per number (each number appears in one row; #150 is a closed pull request, every other number an issue).

| Verdict | Rows |
|---|---|
| left open | 77 |
| unaffected | 66 |
| done | 67 |
| moot | 54 |
| fixed | 47 |
| followed | 18 |
| partly done | 14 |
| out of scope | 8 |
| tracking | 4 |
| reversed | 2 |
| answered | 1 |

| How it closes | Rows |
|---|---|
| **Closes** | 136 |
| **Referenced** | 97 |
| **Untouched** | 66 |
| **Closed already** | 45 |
| **Not planned** | 8 |
| **Comment** | 6 |

6 rows change outcome if a confirmation is refused: #292, #356, #360, #460, #467, #468. Refused, #292, #356 and #360 are
untouched, #460 is referenced, and #467 and #468 are closed after merge by a comment; the **Closes** count then falls by
four and the **Not planned** count by two. Separately, each of the credential-leak issues #555–#557 and #559–#561 fixed
on `main` first under implementation plan §1.3's route A moves from **Closes** to **Closed already**; #558 is closed
already, as by design (SD-31).

## 16. The PR body's closing block

As it should appear under the recommended answers, one keyword per issue (`closing-issues.md#closing-keywords`); each
proving test is in the Test plan. The lines after the `Closes` lines use no closing keyword before a number, so they
close nothing (`closing-issues.md#negated-keyword-still-closes`). SD-91's precondition was authorised directly by the
maintainer (implementation plan §1.2; #552's body), so it takes no `Closes` line. The six credential-leak lines
(#555–#557, #559–#561) hold where this pull request fixes the leak (implementation plan §1.3's route B); one fixed on
`main` first (route A) has no line, its issue closed by that fix (SD-92). #558 has none, closed as by design (SD-31).

```text
Closes #107
Closes #108
Closes #218 — every caller follows redirects (§8.3)
Closes #219 — deleted: `CrossOriginRedirectMarker`
Closes #220 — the Auth slot replays only a replayable body (SD-56)
Closes #221 — the JDK builder's `readTimeout` bounds each body read, not the call `timeout` (SD-104)
Closes #222 — the Retry slot skips the surfaced exception (SD-55)
Closes #223 — deleted: `RetryRecovery`
Closes #228
Closes #230
Closes #234 — deleted: `asAsyncCoroutines`
Closes #235 — cancelling the future aborts the call (SD-27)
Closes #236
Closes #237
Closes #238 — deleted: `RetryRecovery`
Closes #239
Closes #243
Closes #244
Closes #245
Closes #246
Closes #247 — deleted: `DefaultAsyncRetryStep`
Closes #248
Closes #252 — deleted: `AsyncHttpClient.asBlocking`
Closes #254
Closes #257
Closes #258
Closes #259 — deleted: `interruptibleFuture`
Closes #260
Closes #262
Closes #263 — no SDK code records the metric (SD-69, #545)
Closes #264
Closes #265 — deleted: `RetryRecovery`
Closes #266
Closes #268
Closes #270
Closes #271
Closes #276
Closes #277
Closes #279 — deleted: OkHttp's async path
Closes #281 — deleted: `HttpPipeline.steps`
Closes #282
Closes #283
Closes #284
Closes #285 — deleted: `DefaultAsyncInstrumentationStep`
Closes #291
Closes #292 — deleted: the descriptor ladder
Closes #294 — deleted: `BearerTokenProvider`
Closes #297
Closes #302
Closes #312
Closes #313
Closes #314
Closes #316 — deleted: `RetryRecovery`
Closes #318 — deleted: `RetryRecovery`
Closes #320 — deleted: `RequestRecoveryChain`
Closes #324
Closes #325 — deleted: `sdk-async-virtualthreads`
Closes #327
Closes #328
Closes #331
Closes #339
Closes #341
Closes #346
Closes #347
Closes #353
Closes #365
Closes #366
Closes #374
Closes #376
Closes #379
Closes #390
Closes #391
Closes #392
Closes #394
Closes #396 — public only inside the opt-in internal tier (SD-99)
Closes #397
Closes #401
Closes #405
Closes #406 — `null` means the sender's executor, not inline (SD-84)
Closes #412
Closes #414
Closes #418
Closes #420
Closes #424 — a `ByteArrayOutputStream` in the push parser (SD-83)
Closes #442
Closes #443
Closes #444
Closes #445 — `callTimeout` is `timeout`; a hint past the deadline returns the response (SD-16, SD-55)
Closes #446 — two positions and runtime-owned slots; no `PER_HOP` or `PER_ATTEMPT_AUTHENTICATED` (approved design §5.1)
Closes #447 — `asTransport()` and `newBuilder()` (SD-15, SD-35)
Closes #458
Closes #460
Closes #467
Closes #468
Closes #469
Closes #471
Closes #472
Closes #476
Closes #477
Closes #479
Closes #484
Closes #487 — deleted: `RetryRecovery`'s scheduler
Closes #514
Closes #515 — a differential corpus with OkHttp as a test-only dependency of `sdk-core` (§10.5)
Closes #525 — the gate is a task under `check`, run by every build (§3 row 17)
Closes #527
Closes #528
Closes #529 — the transport SPI is `HttpTransport` (SD-103)
Closes #530 — static `Order.before/after` with `andBefore/andAfter` (SD-37)
Closes #531
Closes #532 — secrets also include query parameters and userinfo (SD-41)
Closes #533 — a bound only the attempt deadline ends raises a retryable `NetworkException` (SD-21)
Closes #534
Closes #535 — retry-safety as SD-55 states it
Closes #536
Closes #537
Closes #538
Closes #539 — `AsyncPaginator` needs an executor (SD-84)
Closes #540 — `sendAwait` and `serverSentEvents` (SD-80); Reactor `Context` mapping goes to #567
Closes #541
Closes #542
Closes #543 — transport connection events go to #567
Closes #544 — async delivery goes to #567 (SD-72)
Closes #545
Closes #546
Closes #548
Closes #549 — the parser is internal (SD-83)
Closes #555
Closes #556
Closes #557
Closes #559
Closes #560
Closes #561
Closes #563
Closes #564
Closes #565

- Left open, partly done (the remainder named in the issue ledger): #332, #333, #334, #335, #453, #455, #464, #470, #547
- Left open on a symbol or mechanism this pull request touches: #41, #159, #212, #213, #214, #215, #216, #217, #231,
  #232, #242, #253, #255, #256, #274, #275, #278, #286, #287, #289, #298, #303, #304, #305, #308, #309, #319, #321,
  #322, #323, #326, #329, #336, #338, #348, #350, #362, #372, #373, #393, #398, #399, #400, #408, #417, #419,
  #421, #422, #423, #425, #427, #428, #429, #432, #450, #451, #452, #454, #465, #466, #478, #482, #485, #494, #495,
  #496, #497, #499, #502, #503, #505, #506, #507, #508, #512, #523
- Out of scope, open decisions and prerequisites: #449, #456, #457, #461, #462, #473, #474
- Tracking, bodies updated in place: #524, #552
- After merge, by a comment recording the declined part: #27 (a per-call credential or response-validation switch),
  #249 (retrying a runtime exception that declares `Retryable`), #448 (deleting the opt-in read-ahead), #459
  (deleting `sdk-async-netty`, a paginator `asFlow()`), #463 (a public `CachingTokenCredential`); #526 by a comment
  with S4's numbers
- After merge, as not planned: #225, #317, #343, #356, #360, #361, #371, #488
- Deferred features (approved design §13, SD-72, SD-82): #567
- Filed before S1 and left open: #562 (the JDK client's `authenticator()` behaviour, M18); #566 (RETRY-5 and RETRY-12
  against RFC 9110, SD-55)
```

If a confirmation is refused, the block changes as section 15 says: the `Closes` lines of #292 (SD-60), #460 (SD-60),
#467 (SD-98) and #468 (SD-58, SD-69) go, #460 joins the partly-done list, #467 and #468 the comment list, and #356 and
#360 leave the not-planned list. For any of #555–#561 fixed on `main` first (implementation plan §1.3's route A), its
`Closes` line is dropped, as that pull request closes it (SD-92).

Check, before opening and after each body edit, with `B` the body's file (`B="$F"` checks the block above): the
numbers after `Closes` equal the **Closes** rows, and GitHub's linked set equals them
(`closing-issues.md#closing-sidebar-link`):

```bash
diff <(grep -E '^\| #[0-9]+ \|' "$F" | awk -F' \\| ' '$4 ~ /^\*\*Closes/ {print substr($1, 4)}' | sort -n) \
     <(grep -oE '^Closes #[0-9]+' "$B" | grep -oE '[0-9]+' | sort -n)
gh pr view <N> -R dexpace/java-sdk --json closingIssuesReferences --jq '.closingIssuesReferences[].number' | sort -n
```
