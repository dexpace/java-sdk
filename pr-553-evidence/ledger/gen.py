#!/usr/bin/env python3
"""Generate the issue ledger from the row data below and the fetched titles."""
import sys

LEDGER = sys.argv[1]
TITLES = {}
STATE = {}
for line in open("titles.tsv", encoding="utf-8"):
    n, state, reason, title = line.rstrip("\n").split("\t")
    TITLES[int(n)] = title
    STATE[int(n)] = (state, reason)
TITLES[150] = "feat: add per-phase timeout value type to sdk-core (pull request, closed unmerged)"
STATE[150] = ("closed", "unmerged")

UNLISTED = [int(x) for x in open("unl.txt").read().split()]

C, CM, NP, R, U, A = "**Closes**", "**Comment**", "**Not planned**", "**Referenced**", "**Untouched**", "**Closed already**"

rows_by_group = []
seen = set()


def group(title, intro, rows):
    rows_by_group.append((title, intro, rows))
    for r in rows:
        n = r[0]
        assert n not in seen, n
        seen.add(n)


# ---------------------------------------------------------------- 1. redesign
group("1. Redesign issues", "#524's sub-issues #525 and #527–#549. A shape this design changes is stated at the issue's "
      "`Closes` line (§3 names each change and its evidence).", [
    (525, "done", C, "SD-5–SD-9, §6.17", "`verifyAllocations` passes on the unmodified runtime and fails on a planted per-call `ByteArray(512)` in `HttpPipeline.execute` (SD-7); the gate plants of §10.6", "Shape: a task under `check` in the one `build` job, run by every build rather than a CI job filtered to `sdk-core` and the transports (§3 row 17); the baseline-update procedure is documented with the local skip (SD-7)"),
    (527, "done", C, "SD-14–SD-23, §6.1, §6.14", "`CallTest`, `RequestOptionsTest`, `ChainTest`, `SenderTest`, the Java caller test", "Shape: `Sender`'s `sendAsync` overloads (§3 row 1); `Monitor`'s per-thread drop flag is delivery state, not call state (SD-71)"),
    (528, "done", C, "SD-18, SD-24–SD-27, §6.2", "`EngineTest` grid, the dispatch test, the cancellation matrix, §10.4's no-thread-held test; gate `oneHook` and `async`", "—"),
    (529, "done", C, "SD-29–SD-34, SD-103–SD-105, §6.3", "`HttpTransportContract` (§10.3) on both transports, its JDK subclass also on JDK 21", "Shape: the SPI is `HttpTransport` (SD-103); OkHttp bounds time to headers with an `okio.AsyncTimeout`, not `call.timeout()` (§3 row 5)"),
    (530, "done", C, "SD-35–SD-39, §6.4", "`OrderResolverTest`, `BuildValidationTest`, `InstallScopeTest`, `DescribeTest`, `FailureHookTest`", "Shape: static `Order.before/after` with `andBefore/andAfter` (§3 row 2); ties broken by entry position (SD-38)"),
    (531, "done", C, "SD-24, SD-28, §6.5, §6.13", "§6.5's close-counting exit tests; §6.13's cap rows", "—"),
    (532, "done", C, "SD-40–SD-46, §6.6", "§10.5's security suite (its cells include #532's four Done-when cases); `OriginTest`, `SecretCheckTest`", "Shape: the registry also holds query parameters and userinfo (SD-41); the approved design §5.1's \"or plaintext URLs\" is dropped (§3 row 8)"),
    (533, "done", C, "SD-47–SD-53, §6.7", "`PropagationTest`, `WaitsTest`, `ForkTest`, `SidePipelineTest`, on blocking, executor and virtual-thread paths", "Shape: a bound only the attempt deadline ends raises a retryable `NetworkException` (§3 row 30); side calls inherit the parent's trusted set (SD-52)"),
    (534, "done", C, "SD-42, SD-46, SD-59, §6.8", "`RedirectTest`, which holds `RedirectStepTest`'s cases by disposition (§10.1)", "—"),
    (535, "done", C, "SD-54, SD-55, §6.8", "`RetryTest`, `RetryAfterTest`", "Shape: retry-safety is SD-55's rule, not the flat \"or\" of its scope (a PUT with a one-shot body gets one attempt); the math moves once (Appendix A.1 row 10)"),
    (536, "done", C, "SD-43, SD-56, SD-57, SD-60, SD-61, §6.8", "`AuthTest`; §10.5's Auth rows", "—"),
    (537, "done", C, "SD-62–SD-64, §6.8", "`LoggingTest`; gate `standard` and `logHeaders`", "Shape: Logging at NONE keeps a stage the engine skips without a frame (SD-62)"),
    (538, "done", C, "SD-65–SD-68, §6.8", "Ports of `IdempotencyKeyStepTest`, `ClientIdentityStepTest`, `SetDateStepTest`, `ThrowOnHttpErrorStepTest`, with §6.8's added rows", "—"),
    (539, "done", C, "SD-44, SD-84, §6.10", "The paginator ports; §10.5's #268 and #237 rows", "Shape: `AsyncPaginator` walks on `executor ?: sender.executor()` and fails at start with neither (SD-84)"),
    (540, "done", C, "SD-79–SD-82, SD-85, §6.12", "Each adapter's suite subclassing `HttpPluginContract` (§10.2), plus §6.12's rows", "Shape: the coroutine function is `sendAwait` (§3 row 3). Not built: Reactor `Context` mapped through propagators (SD-82, needs maintainer confirmation), carried to the deferred-features issue (SD-92)"),
    (541, "done", C, "SD-86, SD-87, §6.16", "`ShrinkSurvivalApp`'s assertions under `r8Run`; the example's run", "`r8Run` needs Google's Maven repository; the Test plan names where it ran (§10.7)"),
    (542, "done", C, "SD-10, SD-11, §7", "§7.3's sweep commands print nothing; `apiCheck` after the final `apiDump`; `:koverVerify`", "Its Done-when's moot issues are rows of §12 below"),
    (543, "done", C, "SD-70, SD-73, §6.9", "`EventsTest`; gate `monitorIdle` and `eventPathMonitorIdle`", "Not built: the optional transport connection events (§1.4), carried to the deferred-features issue (SD-92). \"One field check\" is not asserted; the gate shows no allocation (SD-73)"),
    (544, "done", C, "SD-71, SD-72, §6.9", "`MonitorTest`", "Not built: the optional async delivery executor (SD-72; EVT-10 stays a MAY), carried to the deferred-features issue (SD-92)"),
    (545, "done", C, "SD-69, §6.9", "The dump diff lists no `instrumentation.metrics` type; `LoggingTest` emits no metric; the docs' `Monitor` recipe", "SD-69 needs maintainer confirmation; refused, the metric interfaces stay and #545 still closes, since the steps whose metric code it removes are deleted either way"),
    (546, "done", C, "SD-74, SD-75, §6.15", "§B.4's probe (the 16 `$DefaultImpls` gone); the Java implementer tests of §6.4 and SD-102", "—"),
    (547, "partly done", R, "SD-76–SD-78, §6.15", "The kit's self-tests (each known-bad sample plugin fails exactly its case, §10.2)", "Publication (`dexpace.published-module`) blocked on #457 (SD-77)"),
    (548, "done", C, "SD-89–SD-91, SD-95, §9", "§7.3's sweep; the skills lint and its unit tests", "Its `CLAUDE.md` and skills part waits on SD-91's precondition, met before the build starts"),
    (549, "done", C, "SD-83, §6.11", "§6.11's split-at-every-offset tests", "Shape: the parser is internal; making it public is additive (§3 row 29)"),
])

group("2. Spike", "", [
    (526, "answered", CM + " with S4's numbers, not by keyword", "SD-3, SD-9, §6.2", "S4's own tests and the gate's S4 scenarios on the new engine (SD-5)", "SD-3 needs maintainer confirmation: the foundation slice replaces the throwaway prototype its Done-when asks for"),
])

group("3. Tracking issues", "", [
    (524, "tracking", R, "SD-92", "—", "Stays open until #526 and #547 close; its body is updated in place"),
    (552, "tracking", R, "SD-92", "—", "Body updated in place; stays open for #453, #455, #464 and #470 (and #460 if SD-60 is refused)"),
    (475, "tracking", U, "—", "—", "The December 2026 sweep's tracking issue; it lists many issues this pull request closes, and its body is not edited here"),
])

group("4. #552 section 2: settled", "", [
    (443, "done", C, "SD-24, §6.1, §6.4 (PLUG-12)", "`ChainTest`: `proceed` twice re-runs the position's hooks and closes the first response", "—"),
    (444, "done", C, "SD-16, SD-17, SD-19, SD-62, SD-88, §6.1", "`CallTest`; §7.3's sweep (no `CallContext`, `ContextStore`, `toRequestContext`, `CrossOriginRedirectMarker`); `OpenTelemetryTracingTest`'s call span named by `operationName`", "—"),
    (445, "done", C, "SD-16, SD-21, SD-55", "`CallTest` deadline rows; `RetryTest` deadline rows; §10.3's header-delay row", "Shape: `callTimeout` is `timeout`; a hint past the deadline returns the response instead of being clamped (SD-55)"),
    (446, "done", C, "SD-24, SD-36, §6.4, §6.5", "`InstallScopeTest` (slot configuration unreachable), `OrderResolverTest`", "Shape: two positions and runtime-owned slots; `PER_HOP` and `PER_ATTEMPT_AUTHENTICATED` have no equivalent (§1.2)"),
    (447, "done", C, "SD-13, SD-15, SD-35, §6.4, §6.12", "The dump diff (`HttpPipeline` has no `HttpClient` supertype); §10.5's nested `asTransport()` row", "Shape: `asTransport()` and `newBuilder()` for `asHttpClient()` and `from(pipeline)`"),
    (471, "done", C, "SD-24–SD-27, §6.2", "`EngineTest`; §7.3's sweep (no async twin)", "—"),
    (472, "done", C, "SD-54, SD-55, SD-65, SD-66, §7.1, §7.2", "§7.3's sweep; `RetryTest`'s `attemptHeader` rows (closed #44's header, ported)", "—"),
])

group("5. #552 section 2: settled with a remainder", "", [
    (459, "partly done", CM + " after merge, recording the decline", "SD-27, SD-80–SD-82, SD-85, §6.12", "`EngineTest`'s `cancel(false)` rows (it aborts the call); §7.1 deletes the virtual-threads module, `completableFutureOf` and `asAsyncCoroutines`", "Deleting `sdk-async-netty`: declined by the approved design §10.1"),
    (467, "done", C + " (if SD-98's slot deletion is refused: comment after merge recording it)", "SD-16, SD-31, SD-98, §6.1", "`RequestOptionsTest`'s merge deciding input; `RequestOptionsConfigurationTest` (#467's acceptance)", "Deleting the process-wide slot needs maintainer confirmation"),
])

group("6. #552 section 2: partly adopted", "", [
    (448, "partly done", CM + " after merge, recording the decline", "SD-63, §6.8", "`LoggingTest`'s SSE row: the caller receives event 1 while the server withholds event 2", "Deleting the opt-in read-ahead: declined (approved design §7.3)"),
    (453, "partly done", R, "SD-63, SD-106", "`LoggingTest`'s file-body row: a `FileRequestBody` reaches the transport unwrapped under body logging", "`BufferedSource.slice` and `IoProvider.underlying` blocked on #474; `BodyPublishers.ofFile` not adopted, recorded on the issue"),
    (455, "partly done", R, "SD-29, SD-34, SD-105", "`HttpTransportContract`; `OutboundHeaderPolicyTest`; the `toProxySelector()` test", "Publishing the suite blocked on #457; #391's OkHttp adapter fold left open"),
    (458, "done", C, "SD-29, SD-103, SD-104", "The dump diff (abstract member `execute(Request, Call)`); §10.3's read-timeout rows", "—"),
    (460, "done", C + " if SD-60 is confirmed, else referenced", "SD-41, SD-56, SD-57, SD-60, SD-61", "`AuthTest`; §10.5's carriers", "If SD-60 is refused: the descriptor ladder's deletion"),
    (463, "partly done", CM + " after merge, recording the decline", "SD-57", "`AuthTest`'s bearer-cache rows", "A public `CachingTokenCredential`: declined (one cache, in the authenticator); client-credentials: to #214 (closed #32)"),
    (464, "partly done", R, "SD-57, SD-90", "`AuthTest`'s `HttpBasicAuthenticator` rows", "Deleting Digest, the `ChallengeHandler` family and `ProxyOptions.challengeHandler`: blocked on the maintainer's decision"),
    (468, "done", C + " (if SD-58 or SD-69 is refused: comment after merge recording what stays)", "SD-58, SD-62, SD-69, SD-102", "`OpenTelemetryTracingTest`; the Java `Tracer`/`Span` implementer checked with `javap`", "Publishing `sdk-instrumentation-otel` is #213's, after #457"),
    (469, "done", C, "SD-74, SD-99, SD-101", "§B.4's probe; SD-99's dump grep (0 internal lines) and opt-in plant; SD-101's Java builder test and `Lkotlin/` grep", "—"),
    (470, "partly done", R, "SD-10, SD-100", "§7.3's sweep (no `util`, `generics`); `:sdk-core:dependencies` lists no `kotlin-reflect`", "The `errors` package blocked on #449; deleting `Builder<T>` not adopted (SEAM-29)"),
])

group("7. #552 section 2: out of scope by name, open decisions, prerequisite", "Named by #552 or the approved design, "
      "and not sub-issues of #552.", [
    (449, "out of scope", R, "§1.4, SD-22", "—", "Approved design §2 non-goal; `DeadlineExceededException` joins today's exception tree"),
    (456, "out of scope", R, "§1.4", "—", "Approved design §2 non-goal"),
    (461, "out of scope", R, "§1.4, SD-84", "—", "Approved design §2 non-goal; paginators only take a `Sender`"),
    (462, "out of scope", R, "§1.4, SD-84", "—", "As #461"),
    (473, "out of scope", R, "§1.4, SD-48", "—", "Open decision; the MDC propagator registers only when SLF4J loads"),
    (474, "out of scope", R, "§1.4, SD-83, SD-106", "—", "Open decision; the push SSE parser is its one hedge, and `slice` and `underlying` wait on it"),
    (457, "out of scope", R, "SD-77, SD-102, SD-105", "—", "Prerequisite of publishing the kit, the conformance suite and `sdk-instrumentation-otel`"),
])

group("8. #552 section 3: trimmed", "", [
    (339, "done", C, "SD-68", "`HttpExceptionFactoryTest` without the `isErrorStatus` block; the dump diff", "—"),
    (346, "done", C, "SD-107", "`ResponseExtensionsTest` and `ResponseHandlerTest` pass unchanged", "—"),
    (347, "done", C, "SD-16, SD-107", "`RequestTest` and `ServerSentEventTest` pass unchanged", "—"),
    (353, "done", C, "SD-107", "`DigestChallengeHandlerTest` passes unchanged", "Not blocked on #464 (Appendix A.5); the replay risk on eviction stays #289's"),
    (361, "moot", NP + " after merge", "SD-61, §7.1", "—", "`BearerTokenProvider` is deleted"),
    (365, "done", C, "SD-58", "The dump diff (no `HttpTracer` family)", "SD-58 needs maintainer confirmation; refused, the family is wired as a `Logging` option and #365 still closes"),
    (366, "done", C, "SD-69, SD-75", "The dump diff (`Tracer.startSpan$default` gone, `startSpan(name)` an interface default)", "Metrics half moot by SD-69; if SD-69 is refused, the same overloads on `LongCounter.add` and `DoubleHistogram.record`"),
    (396, "done", C, "SD-99", "The JDK transport's suite on the shared `closeQuietly`", "Shape: public only inside the opt-in internal tier (#469)"),
    (420, "done", C, "SD-60, SD-61, SD-84, SD-107", "`FuturesTest` (bar its four `delay` tests); the `AsyncPaginatorTest` port", "Item 2 moot (SD-61); item 3 moot if SD-60 is confirmed, else `checkRequired`"),
    (479, "done", C, "SD-107, §10.1", "#479's own `git grep` prints only the codes it lists as defined", "—"),
])

group("9. #552 section 3: kept open by #552", "", [
    (374, "done", C, "SD-48, SD-49", "`PropagationTest`: the previous MDC is restored after each segment", "Shape: `MdcSnapshot` becomes internal"),
    (442, "done", C, "SD-86", "`sdk-example` builds and runs, using `Status.CREATED`", "—"),
])

MOOT_552 = {
    364: "§7.1 (`AsyncHttpClient.asBlocking`)", 377: "SD-55, §7.2 (`RetryPolicySupport` folds into `RetryStage`)",
    378: "§7.1 (`AsyncPipelineBridges`)", 380: "§7.1 (`DefaultAsyncRetryStep`)", 381: "SD-55, §7.2 (`DefaultRetryStep`)",
    382: "SD-54, §7.2 (`HttpRetryOptions`)", 383: "§7.1, §7.2 (the auth and redirect steps)", 384: "§7.1 (`StagedSteps`)",
    385: "SD-68, §7.1 (`ThrowOnHttpErrorStep` and its async twin)", 386: "SD-56, §7.1 (`AuthStep`, `AsyncAuthStep`)",
    387: "SD-57, §7.2 (the bearer steps)", 388: "§7.1 (the call-state classes)", 389: "§7.1 (`http.pipeline`)",
    395: "SD-30 (OkHttp's async path)", 403: "§7.1 (`RetryRecovery`)", 407: "§7.1 (`PipelineStep`)",
    410: "§7.1 (`RetryRecovery`)", 411: "§7.1 (the recovery chains)", 415: "SD-66, §7.2 (`ClientIdentityStep`)",
    416: "SD-55 (one retry-safety predicate)", 430: "SD-85 (`MdcAwareExecutor`)", 434: "SD-80–SD-82",
    441: "SD-82 (`readServerSentEventsAsFlux`)", 483: "SD-62, §7.2 (`InstrumentationEmitter`)",
}

CARRY = {
    377: "Its closing comment asks the change where the code is carried: one Retry slot, so no duplicate hooks or logging (SD-55)",
    381: "As #377: the Retry slot's loop is new code, its catch rule stated once (SD-23)",
    382: "As #377: `Retry.Builder` defines each default once (SD-54)",
    383: "As #377: the Redirect and Auth slots use the `Status` constants",
    385: "As #377: `ThrowOnHttpError` calls `throwOnError()` and re-checks nothing (SD-68)",
    387: "As #377: one token cache, in `HttpBearerAuthenticator` (SD-57)",
    415: "As #377: `UserAgent`'s KDoc claims no `@JvmOverloads` it lacks (SD-75)",
    416: "As #377: one retry-safety predicate (SD-55)",
    483: "As #377: `Logging` computes `url.full`, the span name and the start time once per attempt (SD-62)",
}
group("10. #552 section 3: closed as moot before this pull request", "Closed as not planned on 2026-12-15, each closing "
      "comment naming the redesign issue that deletes its code; this pull request deletes that code.",
      [(n, "moot", A, d, "—", CARRY.get(n, "—")) for n, d in sorted(MOOT_552.items())])

group("11. #552 section 4: folds into rewritten code", "", [
    (405, "done", C, "SD-55", "`RetryAfterTest` (one parser; the first header in `retryAfterHeaders` that parses wins); the dump diff (`RetryAfterParser` gone)", "Shape: moved once, not fixed before a copy (one pull request)"),
    (412, "done", C, "SD-55", "`RetryAfterTest`'s 365-day ceiling rows, `X-RateLimit-Reset` of `Long.MAX_VALUE / 2` included", "`clampToDeadline` is moot: Retry gives up past the deadline (SD-55)"),
    (341, "done", C, "SD-63", "`LoggingTest`'s one-shot request-body row (teed through `LoggableRequestBody` constructed directly)", "The `LoggableResponseBody` half is moot (deleted)"),
    (343, "moot", NP + " after merge", "SD-63", "—", "`LoggableResponseBody` is deleted"),
    (379, "done", C, "SD-67", "The `SetDateStepTest` port without the fallback cases", "—"),
    (394, "done", C, "SD-29, SD-32", "§10.3's classification table through `execute`", "—"),
    (401, "done", C, "SD-32", "§10.3's classification table through `executeAsync` (the bridge takes `call`)", "—"),
    (406, "done", C, "SD-84", "The `AsyncPaginator` port's executor rows", "Shape: `null` means the sender's executor, else `IllegalStateException`, not \"run inline\""),
    (414, "done", C, "SD-84", "The `AsyncPaginatorTest` port", "—"),
    (424, "done", C, "SD-83", "§6.11's tests", "Shape: a push parser has no source to `peek`; the partial line is a `ByteArrayOutputStream`, as #424 proposes"),
])

group("12. Bugs the approved design resolves, and one enhancement", "Each reproduction is run at `a204323` in a "
      "throwaway worktree and its successor at the head; the Test plan quotes both (§10.5).", [
    (228, "fixed", C, "SD-40–SD-42, §6.6", "§10.5's #228 row. At `a204323`: `DefaultRedirectStep` + `KeyCredentialAuthStep` with `X-Api-Key`, A 302 → B: B receives `X-Api-Key`", "—"),
    (324, "fixed", C, "SD-82, §6.12", "`ReactorTest`: a second `toFlux()` subscriber gets `IllegalStateException`; `events(…)` twice makes two requests; reads on `boundedElastic`. At `a204323`: `toFlux()` twice reads one source; `request(n)` from `parallel()` reads on that thread", "—"),
    (218, "done", C, "SD-59, §8.3", "Every `RedirectTest` row on the async driver. At `a204323`: `AsyncHttpPipeline.standard` returns a 302 unfollowed", "An enhancement, met because every caller follows redirects"),
    (220, "moot", C, "SD-56", "`AuthTest`'s challenge × one-shot body row: one request, the 401 returned open. At `a204323`: the 401 is closed and a body-consumed `IOException` surfaces", "—"),
    (222, "moot", C, "SD-55", "`RetryTest`'s same-instance row. At `a204323`: `IllegalArgumentException: Self-suppression not permitted`", "—"),
    (223, "moot", C, "SD-55", "`RetryTest`'s trail row. At `a204323`: an exhausted `RetryRecovery` surfaces no suppressed trail", "—"),
    (235, "moot", C, "SD-27, §6.2", "`EngineTest`'s cancel rows with ThrowOnHttpError, Auth and Logging. At `a204323`: `cancel(true)` leaves the OkHttp call running and its response unclosed", "—"),
    (247, "moot", C, "SD-25, §6.2.1", "`RetryTest` async: cancel during backoff leaves no queued task. At `a204323`: 429 `Retry-After: 86400`, then cancel: the task stays queued", "—"),
])

# ---------------------------------------------------------------- 13. unlisted
U131 = [
    (219, "moot", C, "SD-40, §6.6", "§10.5's suite; `git grep -n CrossOriginRedirectMarker` prints nothing at the head", "The marker header is deleted"),
    (234, "moot", C, "SD-80", "`CoroutinesTest`: a failed `sendAwait`, caught, leaves the scope active and the next call succeeds. At `a204323`: one transport failure cancels the caller's scope", "—"),
    (238, "moot", C, "SD-55, §7.1", "`RetryTest`: the second attempt carries the authenticator's header and the first attempt's `Idempotency-Key`. At `a204323`: neither", "—"),
    (252, "moot", C, "§7.1", "`EngineTest`'s sync-interrupt rows: every response closed", "`asBlocking` is deleted"),
    (259, "moot", C, "SD-14, SD-27", "`SenderTest`: on a direct executor an interrupted caller keeps its flag. At `a204323`: `interruptibleFuture` clears it", "—"),
    (265, "moot", C, "SD-55, §7.1", "`RetryTest`: an ATTEMPT `onResponse` hook sees every attempt's response and a CALL one the final response. At `a204323`: a retried 404 skips `responseSteps`", "—"),
    (279, "moot", C, "SD-30", "§10.3's classification table through OkHttp's `execute`", "OkHttp's async path (`onFailure`) is deleted"),
    (281, "moot", C, "SD-13", "The dump diff (no `HttpPipeline.steps`); `DescribeTest`", "—"),
    (285, "moot", C, "SD-23", "`EngineTest`'s hostile rows: an `Error` from each user-code site, also rethrown on the executor thread", "—"),
    (316, "moot", C, "SD-55, §7.1", "`RetryTest`'s deadline rows: a hint past the call deadline returns the response at once. At `a204323`: the hint is shortened to the budget", "—"),
    (318, "moot", C, "SD-55, §7.1", "`RetryTest`'s exception axis: a raw `IOException` from a custom transport is retried", "—"),
    (320, "moot", C, "SD-75, §7.1", "SD-75's accessor tests: `build()` copies what user-implemented types return", "`RequestRecoveryChain` is deleted"),
    (325, "moot", C, "SD-85", "—", "The virtual-threads module is deleted"),
    (487, "moot", C, "SD-21, SD-104, §7.1", "SD-104's test: a watchdog thread a read starts on a thread with a sentinel context class loader holds the transport's loader", "`RetryRecovery`'s scheduler is deleted; the thread the PR adds for a deadline, SD-104's watchdog, sets its context class loader as #487 asks"),
    (292, "moot", C + " if SD-60 is confirmed, else untouched", "SD-60", "—", "The descriptor ladder is deleted"),
    (263, "moot", C, "SD-69, §6.9", "The docs' `Monitor` recipe records seconds", "The code that records `http.client.request.duration` goes with the steps whether SD-69 is confirmed or not (#545)"),
    (294, "moot", C, "SD-61", "—", "`BearerTokenProvider` is deleted"),
]
U132 = [
    (225, "moot", NP + " after merge", "§7.1", "—", "The recovery layer is deleted"),
    (488, "moot", NP + " after merge", "§7.1", "—", "`ContextStoreTest` is deleted with its subject"),
    (356, "moot", NP + " after merge if SD-60 is confirmed, else untouched", "SD-60", "—", "`AuthDescriptorResolver` is deleted"),
    (360, "moot", NP + " after merge if SD-60 is confirmed, else untouched", "SD-60", "—", "`AuthResolutionException` is deleted"),
    (371, "moot", NP + " after merge", "SD-102", "—", "`TraceIdType` is deleted"),
    (317, "moot", NP + " after merge", "SD-26, §10.1", "`RetryTest`'s scheduler-rejection row", "`RetryRecovery` is deleted; SD-26 keeps the stage retry's rule (a rejected backoff fails the call with the `RejectedExecutionException`, the 503 closed), which #317 asks to reverse, so the comment records that decision"),
]
U133 = [
    (107, "fixed", C, "SD-63", "`LoggingTest`'s SSE row. At `a204323`: the sync step drains an unknown-length body before returning", "—"),
    (108, "done", C, "SD-63", "`LoggingTest`: body length at `bodyPreviewMaxBytes` − 1, at it and + 1, logging the true size and the truncation flag", "—"),
    (236, "fixed", C, "SD-54, SD-55", "503 `Retry-After: 3600`, `maxWait` 10 s → returned at once, `requestCount == 1`. At `a204323`: the caller parks for an hour per attempt", "—"),
    (237, "fixed", C, "SD-14, SD-84", "`collectAllAsync` cancelled → the server records no request after the cancel. At `a204323`: the walk runs on", "—"),
    (239, "fixed", C, "SD-57", "`AuthTest`: 401 with `Basic` and `Bearer` challenges on separate `WWW-Authenticate` lines → the token is evicted and refetched. At `a204323`: only the first line is read", "—"),
    (243, "fixed", C, "SD-32", "§10.3's JDK 11 late-response row (the server's write fails). At `a204323`: the cancelled exchange keeps its connection with unread data", "—"),
    (244, "fixed", C, "SD-43, SD-56", "§10.5's challenge-replay and untrusted-hop rows. At `a204323`: a challenge hook re-sends Basic credentials to the foreign host", "—"),
    (245, "fixed", C, "SD-59", "`RedirectTest`'s `file:` and `ftp:` rows: the 3xx returned, no second request. At `a204323`: `Location: file:///etc/passwd` is followed and the transport throws", "—"),
    (246, "fixed", C, "SD-59", "§10.5's 303-after-POST row. At `a204323`: a scratch test printed `second=POST body=true`", "—"),
    (248, "fixed", C, "SD-29, SD-55", "§10.3's classification pairs: OkHttp's `InterruptedIOException(\"timeout\")` on a thread that is not interrupted is retried and leaves the flag clear. At `a204323`: not retried, flag set", "—"),
    (249, "fixed", C, "SD-55", "`RetryTest`'s exception axis: a `RuntimeException : Retryable` with `isRetryable` true is retried. At `a204323`: never", "—"),
    (254, "fixed", C, "SD-63", "`LoggingTest`: a one-shot body that the transport makes replayable (`toReplayable()`, as a third-party transport may) is logged with its bytes. At `a204323`: the copy `LoggableRequestBody.toReplayable` returns captures into a buffer the step never reads, so size 0 is logged", "The JDK transport's own call that showed it is gone since #141; the defect stays in `LoggableRequestBody`, which this pull request keeps"),
    (257, "fixed", C, "SD-63", "`ObservedResponseBody`'s test: `close()` from another thread returns while a read is blocked. At `a204323`: `close()` waits on the lock the drain holds", "—"),
    (258, "fixed", C, "SD-83", "§6.11's blocking-source CR row. At `a204323`: `data: a\\r\\r` is delivered only when the next bytes arrive", "—"),
    (260, "fixed", C, "SD-83", "SD-83's stress test: cancel during reads of a buffered fast stream, OkHttp and JDK 21, 20 runs, no exception but the cancellation's", "—"),
    (262, "fixed", C, "SD-62", "`LoggingTest` with a recording tracer: a 503 attempt span carries the status and is marked as an error. At `a204323`: the span ends as a success with no status", "—"),
    (266, "fixed", C, "SD-55", "`RetryAfterTest`: `retry-after-ms: 9223372036855` clamped, no `ArithmeticException`, no wait past `maxWait`", "—"),
    (268, "fixed", C, "SD-44", "§10.5's paginator rows (a pipeline with Auth, a lambda `Sender`, the empty pipeline, a `file:` link). At `a204323`: B receives the template's `Authorization`", "—"),
    (270, "fixed", C, "SD-81", "`NettyTest`'s completion/cancellation race (1,000 aligned races, 10 runs, every `Response` closed once or delivered)", "—"),
    (271, "fixed", C, "SD-80, SD-82", "The same race in `CoroutinesTest` and `ReactorTest`", "—"),
    (276, "fixed", C, "SD-30, §8.3", "A contract row: six concurrent calls to one host whose server answers only once all six arrived complete. At `a204323`: OkHttp's async path holds the sixth in its dispatcher queue", "OkHttp is called only through `execute`, which its dispatcher does not limit per host (M5)"),
    (282, "fixed", C, "SD-23, §6.5", "§6.5's exit tests: a throwing `shouldRedirect` closes the 3xx", "—"),
    (283, "fixed", C, "SD-55", "`RetryTest`: zero delay, thread interrupted between attempts → no further send", "—"),
    (284, "fixed", C, "SD-23, SD-55", "`RetryTest`: a `RetryDelay` returning `ChronoUnit.FOREVER.getDuration()` is clamped; a throwing predicate or delay closes the response (SD-23)", "—"),
    (297, "fixed", C, "SD-29, SD-55", "§10.3's `FileRequestBody` interrupt row: `InterruptedIOException`, flag kept, one attempt", "—"),
    (230, "fixed", C, "SD-70", "`UrlRedactorTest`: `redact(URL(\"https://bob@corp.com:S3CR3T@api.example/v1/items\"))` keeps no secret. At `a204323`: the URL is returned verbatim (M19)", "Fixed where `Logging`, every event payload and SD-29's messages carry URLs"),
    (313, "fixed", C, "SD-70", "`UrlRedactorTest`: an allow-listed `api-version=1;sig=S3CR3T` is redacted whole. At `a204323`: the secret is returned (M19)", "As #230"),
    (302, "fixed", C, "SD-64, SD-70", "`LoggingTest` at HEADERS: 1,000 responses each with a distinct header name leave `HttpHeaderName`'s intern map (read reflectively) the same size. At `a204323`: `InstrumentationEmitter.kt:224` interns every name", "The new header comparisons never call `HttpHeaderName.fromString` per response header"),
    (312, "fixed", C, "SD-62, §6.5", "`LoggingTest`: a throwing tracer ends no call; the span is ended once with the error and every response closed", "Its metrics half is moot (SD-69)"),
    (314, "fixed", C, "SD-55", "`RetryAfterTest`'s RFC 850 and asctime rows", "—"),
    (397, "done", C, "SD-32", "Review reads the three comments at the head", "All three of its stale comments are corrected (SD-32)"),
    (477, "fixed", C, "SD-84", "The paginator ports: a Java strategy returning `null` closes the page's response (counted)", "—"),
]
U134 = [
    (221, "fixed", C, "SD-104", "§10.3's read-timeout rows. At `a204323`: headers at once, body stalled 3 s: the read blocks until the server writes", "—"),
    (264, "fixed", C, "SD-102", "The Java `Tracer`/`Span` implementation checked with `javap`. At `a204323`: a Java class cannot override `getTraceId-…`", "—"),
    (291, "fixed", C, "SD-98", "`ConfigurationTest`: `getDuration` of `200000000000000d` returns the default. At `a204323`: `ArithmeticException`", "—"),
    (376, "done", C, "SD-102", "The `Tracer` KDoc names `sdk-instrumentation-otel`", "—"),
    (390, "done", C, "SD-105", "`OutboundHeaderPolicyTest` replaces the two byte-identical tests", "—"),
    (392, "done", C, "SD-105", "One `ProxyOptions.toProxySelector()` test replaces both selector tests", "—"),
    (418, "done", C, "SD-100", "`:sdk-core:dependencies --configuration runtimeClasspath` lists no `kotlin-reflect`", "—"),
    (476, "fixed", C, "SD-107", "`ZeroReadBodyLoopTest`'s first three tests, extended with `buffered` and `peek`, end within the failsafe. At `a204323`: all four time out after 2 s", "Its fourth test spins inside the Okio adapter, which #476's Out of scope leaves to #323"),
]
U135 = [
    (331, "done", C, "§10.5", "Each bullet has a successor: §10.5's #228 row, `EngineTest`/`RetryTest` cancel rows (#235, #247), `RetryTest`'s same-instance row (#222), `RedirectTest`'s `ftp:`/`file:` rows (#245), §10.5's 303 row (#246)", "Its subject, the stage pipeline, is deleted; the scenarios are carried"),
    (332, "partly done", R, "§10.5, SD-55, SD-84", "Carried: #237's, #266's and #223's scenarios; #238's and #265's are moot with a regression row", "The `.`/`..` path-parameter test (#267) and the blank-next-link test (#315) stay"),
    (333, "partly done", R, "SD-62, SD-69, SD-70", "Carried: `Location` redaction, multi-`@` userinfo (#230's `UrlRedactorTest` row), a throwing tracer, streaming bodies, async cancel (`LoggingTest`, `EngineTest`); the metric rows are moot", "A `Content-Location` row through `Logging` stays (`LoggingTest` names `Location` only)"),
    (334, "partly done", R, "SD-80–SD-82, SD-85, SD-87", "Carried: the late-response close race; the virtual-thread rows are moot", "`ServiceLoader` under R8 (SD-87 keeps the explicit install), a no-SLF4J adapter round trip and the Tristate tests (#269, #272) stay"),
    (335, "partly done", R, "§10.3, SD-105", "Carried: TRANSPORT-7 at the wire, TRANSPORT-10, TRANSPORT-26, OkHttp's derived retry setting", "TRANSPORT-8's OkHttp-internal cancel, the concurrency clauses, TRANSPORT-16 on JDK 21 (#242), TRANSPORT-18's writer-side failure and #274's 503 stay"),
    (484, "done", C, "SD-62, SD-70", "`LoggingTest` on both drivers asserts the exact redacted `url.full` on both events and a non-default `allowedQueryParamNames` reaching the `Location` header; #484's plant (log `request.url.toString()`) fails it", "—"),
    (514, "done", C, "§10.5", "§10.5's security suite, whose carrier list is checked against the tree", "—"),
    (515, "done", C, "SD-70", "`UrlRedactorTest`'s generated spellings, the sentinel in every slot (OBS-11…16); `redactUrlValue(\"wss://u:S3CR3T@h/x\")` keeps no secret. At `a204323`: it returns the secret (M19)", "—"),
]
U136 = [
    (41, "left open", R, "SD-16", "—", "No per-phase timeout type: per-phase settings stay on the transport builders, as the comment closing pull request #150 decided"),
    (159, "left open", R, "SD-31", "—", "SD-31 drops `followRedirects` from both builders and derives a BYO OkHttp client with redirects, connection retries and its origin `authenticator` off (its item 2; needs maintainer confirmation, reversing \"keeping every option for now\"); the rest of the transport-config surface is its own"),
    (212, "left open", R, "§6.4", "—", "Written against the step pipeline; after this pull request it is a plugin, its Direction to be restated"),
    (213, "left open", R, "SD-102", "—", "`sdk-instrumentation-otel` is built unpublished; publication waits on #457"),
    (214, "left open", R, "SD-57", "—", "Takes #463's client-credentials; its adapter implements `TokenCredential`, not the deleted `BearerTokenProvider`"),
    (215, "left open", R, "SD-56", "—", "A challenge-driven Basic/Digest flow is an `Authenticator.onChallenge`; Digest waits on #464"),
    (216, "left open", R, "SD-50", "—", "As #212; a rate limiter waits through `Call.awaitUntil`"),
    (217, "left open", R, "SD-63", "—", "As #212; progress would observe bodies as `Logging` does"),
    (231, "left open", R, "SD-100, SD-101", "—", "`ProxyOptions` moves to `client` and becomes builder-only; its credential logging is untouched"),
    (428, "left open", R, "SD-100, SD-101", "—", "As #231; its text is untouched"),
    (232, "left open", R, "SD-48", "—", "The MDC propagator registers only when SLF4J loads, so no new call path needs SLF4J; the packaging question is #473's"),
    (242, "left open", R, "SD-104, §10.3", "—", "`close()` is not rewritten (SD-104 leaves its watchdog executor alone); §10.3's rows close their bodies first"),
    (393, "left open", R, "SD-104", "—", "The dead `ownedExecutor` branch of `close()` is untouched"),
    (398, "left open", R, "SD-105", "—", "`ResponseAssembly` takes the header copy and the close on failure, not the Content-Type parse"),
    (399, "left open", R, "SD-104", "—", "SD-104 adds a read-timeout default beside the constants #399 inlines; they are untouched"),
    (253, "left open", R, "SD-16, SD-75", "—", "SD-16 removes `RequestOptions.tags`, one of its sites; the HTTP models' collections stay its own"),
    (506, "left open", R, "SD-75", "—", "SD-75 tests each collection a new type returns by downcasting; the HTTP models' accessors stay its own"),
    (255, "left open", R, "SD-68", "—", "`throwOnError` is not rewritten"),
    (274, "left open", R, "SD-31", "—", "No OkHttp client setting controls its 503 follow-up (M5); the transport's KDoc says so"),
    (275, "left open", R, "SD-30, SD-32", "—", "By design: the call deadline is an upper bound and a transport's own timeouts stay bounds below it; left for the maintainer to close as such"),
    (278, "left open", R, "SD-105", "—", "`ProxyOptions.toProxySelector()` replaces both `NonProxyHostSelector`s with today's behaviour; SOCKS handling is its own"),
    (286, "left open", R, "SD-57", "—", "SD-57's Bearer-challenge detection reads `AuthChallengeParser`, which is not rewritten"),
    (287, "left open", R, "SD-57", "—", "As #286"),
    (289, "left open", R, "SD-107", "—", "SD-107's #353 change keeps the eviction's behaviour and calls the evicted nonce arbitrary; the replay risk and AUTH-19's claim wait with Digest on #464"),
    (256, "left open", R, "SD-29", "—", "The JDK transport now fails a URL `java.net.URI` rejects with an `IllegalArgumentException` quoting no secret; OkHttp still encodes and sends it, and validating at `Request.url` is its own"),
    (323, "left open", R, "SD-107", "—", "#476's fourth test spins inside the Okio adapter's `peek`; the adapter's contract fixes are its own"),
    (298, "left open", R, "SD-106", "—", "SD-106 rewrites `FileRequestBody`'s KDoc and deletes `toByteBuffer`; its constructor's checks are untouched"),
    (303, "left open", R, "SD-57, SD-75, SD-101, §1.4", "—", "`Request`, `Response` and `Headers` are not rewritten; the new types and `AuthorizationHeader` print no header value"),
    (304, "left open", R, "SD-83", "—", "The push parser replaces the reader's internals; `ServerSentEvent` keeps its surface"),
    (308, "left open", R, "SD-83", "—", "As #304, for `SseStream` and `TypedSseStream`"),
    (309, "left open", R, "SD-83", "—", "As #308"),
    (422, "left open", R, "SD-83, SD-101", "—", "As #304; SD-101 names `readServerSentEventsAsIterable` as the Java route to the `Sequence` form, which #422 proposes deleting"),
    (423, "left open", R, "SD-83", "—", "As #308"),
    (465, "left open", R, "SD-80, SD-82, SD-83", "—", "As #304; the adapters' `events(…)` own one response per subscription"),
    (305, "left open", R, "SD-83", "—", "SSE-14's end-of-input dispatch is kept, the divergence #338 records as deliberate"),
    (319, "left open", R, "SD-84", "—", "Pagination strategies are the pagination engine (#461, #462), beyond taking a `Sender`"),
    (321, "left open", R, "SD-84", "—", "As #319, for the walk's termination"),
    (417, "left open", R, "SD-84", "—", "As #319"),
    (322, "left open", R, "SD-55", "—", "`X-RateLimit-Reset` is parsed only when the caller lists it"),
    (326, "left open", R, "SD-85, SD-97", "—", "The virtual-threads module, one of the three detekt skips, is deleted; the JDK transport's skip stays"),
    (400, "left open", R, "SD-85, SD-97", "—", "As #326"),
    (329, "left open", R, "SD-104", "—", "The new `readTimeout` takes `Duration.ZERO` as no bound, as OkHttp does; the builders' other timeouts keep its gap"),
    (336, "left open", R, "SD-83, SD-106", "—", "SD-106 rewrites another paragraph of `docs/io.md`; the CR test is carried by §6.11 and the `interruptibleFuture` test is moot"),
    (485, "left open", R, "SD-82, SD-98", "—", "README's leak caveats are rewritten for SD-98 and `readServerSentEventsAsFlux` is deleted; its two README items and §15.10's stay"),
    (497, "left open", R, "SD-89", "—", "RECOV-17…34, 18 of its 30 index-only rows, retire with the recovery layer; which text is normative stays its decision"),
    (502, "left open", R, "SD-31, SD-32", "—", "The JDK transport's class KDoc is edited for redirects, re-sends and cancellation; the length-mismatch sentence is its own"),
    (338, "left open", R, "SD-89, §1.2", "—", "Only its rows in sections this pull request rewrites are decided"),
    (348, "left open", R, "SD-63", "—", "One of its four sites, `LoggableResponseBody`, is deleted; the other three stay"),
    (350, "left open", R, "SD-107", "—", "SD-107 rewrites the bodies of the `deserialize` overloads, not the `@throws` it corrects"),
    (362, "left open", R, "SD-98", "—", "SD-98 adds only #291's catch to `Configuration.parseDuration`; its simplification is its own"),
    (372, "left open", R, "SD-101", "—", "SD-101 removes `ClientLogger`'s `KClass` constructors; its other cleanups are untouched"),
    (373, "left open", R, "SD-102", "—", "SD-102 replaces `Span.context` with `traceId` and `spanId`; `Span.NOOP` and `NoopSpan` both stay"),
    (391, "left open", R, "SD-105", "—", "SD-105 deletes `ContentTypeResolver.kt`; folding `FileRequestBodyAdapter` into `SdkRequestBodyAdapter` stays"),
    (408, "left open", R, "SD-89, SD-90", "—", "The documents it corrects are partly rewritten; it keeps the items outside the rewritten sections"),
    (495, "left open", R, "SD-90", "—", "As #408"),
    (496, "left open", R, "SD-89", "—", "As #408"),
    (499, "left open", R, "SD-91", "—", "As #408"),
    (419, "left open", R, "SD-99", "—", "`util` is dissolved, so SD-99 moves `Uuids` into the internal tier unchanged; deleting it is its own"),
    (425, "left open", R, "SD-99", "—", "As #419, for `DateTimeRfc1123`"),
    (427, "left open", R, "SD-99", "—", "As #419, for `SdkInfo`'s two unused properties"),
    (429, "left open", R, "SD-99", "—", "As #419: `ValueEquality` moves into the opt-in tier, out of the dump, with no production caller; the owner's keep-or-delete call stays open"),
    (421, "left open", R, "SD-106", "—", "Waits on #474, as #453's I/O part does"),
    (454, "left open", R, "SD-106", "—", "As #421"),
    (432, "left open", R, "SD-7, SD-76, SD-102", "—", "The three new modules' build scripts repeat the test wiring it moves to the root"),
    (450, "left open", R, "SD-101", "—", "Body ownership in the types is its own design"),
    (451, "left open", R, "SD-101", "—", "Request-side buffering is its own design"),
    (452, "left open", R, "SD-101", "—", "`Request` and `Response` stay data classes; SD-101 converts only the classes #469 names"),
    (466, "left open", R, "SD-88", "—", "Per-operation metadata beyond `RequestOptions.operationName` and attributes"),
    (478, "left open", R, "SD-104", "—", "`RetryRecovery`'s scheduler, one of its two sites, is deleted; `BodyPublishers`' executor is untouched; SD-104's watchdog executor is built with the transport, never through a default-mode `lazy`"),
    (482, "left open", R, "§10.3", "—", "`HttpTransportContract` settles the divergences its cases cover; the issue lists more"),
    (494, "left open", R, "SD-107", "—", "The two `deserialize` overloads share one helper, where the fix then lands once; the fix is a SERDE-27 behaviour change"),
    (503, "left open", R, "§10.3", "—", "Only the JDK transport's contract subclass runs on JDK 21"),
    (505, "left open", R, "SD-87", "—", "A plugin-SPI keep rule is added only if deleting it makes `r8Run` fail"),
    (507, "left open", R, "SD-101", "—", "A build rule; SD-101's grep holds this pull request to it"),
    (508, "left open", R, "SD-55", "—", "A build rule; SD-55's suppressed-trail rule holds this pull request to it"),
    (512, "left open", R, "SD-52, SD-104", "—", "A build rule; the pull request adds no `synchronized` and no default-mode `lazy`"),
    (523, "left open", R, "SD-78, §6.2, §10.3", "—", "`testOnJdk21` runs only the engine, propagation, kit and JDK contract tests; the rest of the suites stay its own"),
]
UNAFF = {
    55: "Codegen", 66: "Codegen", 69: "Codegen", 164: "`ClientLogger` event-field diagnostics", 165: "As #164",
    166: "As #164", 224: "Documents non-goals", 233: "`IoProvider` resolution", 240: "`RequestBody.create` (§12)",
    251: "Digest (#464)", 267: "`OperationRequestAssembler`",
    269: "Tristate decoding (§12)", 273: "Published dependency scopes; no published module is added",
    277: "OkHttp's request-body adapter", 280: "JDK protocol mapping", 288: "Digest (#464)", 290: "Digest (#464)",
    293: "`BasicChallengeHandler` (#464)", 295: "`Headers` validation", 306: "`IoProvider` discovery",
    307: "`IoProvider` discovery", 311: "`TeeSink`", 327: "OkHttp's file-body adapter",
    328: "JDK body publisher", 330: "`build-logic` toolchain", 342: "`MediaType`", 344: "`MultipartBody` (§12)",
    345: "`Headers`, `QueryParams`", 349: "`Method`", 351: "Digest (#464)", 352: "Digest (#464)",
    354: "`ChallengeHandler` family (#464)", 355: "Token checks in `auth` and `http.common`",
    357: "`AuthChallengeParser` internals", 358: "Digest (#464)", 359: "Digest (#464)",
    363: "Basic and Digest handlers (#464)", 367: "`LoggingEvent` (§12)", 368: "`ClientLogger` diagnostics",
    375: "`HeaderValueRedactor`, which `Logging` calls unchanged", 404: "Header splitting in pagination and `MediaType`",
    409: "Pagination strategies (§12)", 426: "`TypeRef`", 433: "Okio `slice` (#474)", 435: "Serde",
    436: "Okio adapter", 437: "Build configuration", 438: "Serde", 439: "Serde", 440: "Okio adapter",
    480: "OkHttp upload", 481: "JDK body pipe", 489: "Serde", 490: "Serde (§12)", 491: "Serde", 492: "Serde",
    498: "Release documentation", 500: "JDK body copy", 501: "Spec TRANSPORT-18", 504: "JDK HTTP/2 test",
    510: "Dependency-scope build rule", 511: "detekt configuration", 513: "JUnit timeouts",
    516: "Parser round-trip tests", 518: "detekt configuration", 519: "detekt configuration",
    521: "detekt configuration", 522: "detekt configuration",
}
U137 = [(n, "unaffected", U, "—", "—", r) for n, r in sorted(UNAFF.items())]

group("13.1 Bugs moot by deletion", "The defective code is gone at the head; the PR body names the deleted symbol and, "
      "where there is one, the successor test with the reproduction it fails on at `a204323`.", U131)
group("13.2 Other issues moot by deletion, and one declined bug", "Closed after merge as not planned, each comment "
      "naming the deleted symbol, as #552 section 3 closed its moot issues (SD-92).", U132)
group("13.3 An enhancement met in substance", "Closed after merge by a comment recording the parts it declines (SD-92).", [
    (27, "partly done", CM + " after merge, recording the declines", "SD-16, SD-17, SD-57", "`RequestOptionsTest` (per-call fields and attributes, per-field merge)", "An enhancement: a per-call credential is declined (SD-57: no credential in options; `security` selects among registered authenticators), and its \"transport SPI unchanged\" is superseded by SPI v2"),
])
group("13.4 Defects in mechanisms the pull request rewrites", "Constraints the new code meets, each with the named "
      "test that proves it and, for a defect, what `a204323` does on the same input (the issue's own reproduction).",
      U133)
group("13.5 Fixed by the #552 work of §4.15", "", U134)
group("13.6 Test gaps", "Classed by whether the new suites carry each scenario the issue lists.", U135)
group("13.7 Left open on a symbol or mechanism the pull request touches", "Each is named in the PR body with the reason "
      "here, so a reader of the diff does not take it as closed.", U136)
group("13.8 Unaffected", "Matched a search term without touching anything the pull request changes. \"(§12)\" marks the "
      "issues the design's §12 names as left untouched.", U137)

group("14. Closed issues the design names or follows", "Closed issues (and one closed pull request) whose recorded "
      "decision the design follows or departs from, and one the searches found that records none.", [
    (5, "unaffected", A, "§12", "—", "Found by the six later search terms; its I/O module work records no decision this pull request meets"),
    (9, "followed", A, "SD-43", "§10.5's plaintext row", "A downgrade hop to an untrusted origin is forwarded credential-free"),
    (14, "followed", A, "SD-63, SD-107, §10.1", "`ObservedResponseBody`'s zero-read row", "A zero read is a contract violation, at every body loop (#476)"),
    (17, "followed", A, "SD-55", "`RetryTest`'s deciding inputs", "A body-less POST without the idempotency header gets one attempt"),
    (23, "followed", A, "SD-68", "The `ThrowOnHttpError` port", "`HttpExceptionFactory` stays the error path"),
    (31, "followed", A, "SD-25, SD-55", "`RetryTest`'s async rows", "Async retry is the one Retry slot on the async driver"),
    (32, "followed", A, "SD-57", "`AuthTest`'s refresh-ahead rows", "Background refresh kept; OAuth token exchange stays outside `sdk-core` (#214)"),
    (33, "followed", A, "SD-57", "`AuthTest`'s challenge rows", "`onChallenge` evicts exactly the rejected token"),
    (37, "followed", A, "SD-55", "`RetryTest`'s exception axis", "The `Retryable` capability decides first"),
    (38, "followed", A, "SD-54", "`RetryTest`'s defaults row", "One backoff and one set of retry defaults"),
    (42, "followed", A, "SD-54", "`RetryTest`'s `ServerOverrideRetryPredicate` rows", "The predicate moves to `plugins`"),
    (44, "followed", A, "SD-54", "`RetryTest`'s `attemptHeader` rows", "Ported as Retry's `attemptHeader` option"),
    (45, "followed", A, "SD-98", "`LeakDetectorTest`'s system-property route", "Leak detection stays opt-in; the global-slot route goes if SD-98 is confirmed"),
    (46, "followed", A, "SD-98", "—", "`HttpLogLevel.fromConfiguration` stays caller-keyed"),
    (47, "followed", A, "SD-57, SD-101", "`AuthTest`'s `toString` rows", "No credential type or authenticator prints a secret"),
    (48, "followed", A, "SD-99", "—", "Builders keep `checkRequired`, now in the internal tier"),
    (63, "reversed", A, "SD-60", "—", "The descriptor ladder is deleted if SD-60 is confirmed; the PR body says why"),
    (77, "reversed", A, "§9.3", "—", "The approved design replaces ordered stages; §9.3 rewrites the section #77 added"),
    (122, "followed", A, "§10.3", "§10.3's synchronous-failure row", "`executeAsync` keeps routing adaptation failures through its stage, `execute` throws them"),
    (150, "followed", A, "SD-16", "—", "Per-phase timeouts stay on the transport builders (#41)"),
])

# ---------------------------------------------------------------- checks
unl = set(UNLISTED)
in13 = {r[0] for g in rows_by_group if g[0].startswith("13.") for r in g[2]}
missing = unl - in13
extra = in13 - unl
assert not missing, sorted(missing)
assert not extra, sorted(extra)
for t, _, rows in rows_by_group:
    for r in rows:
        assert r[0] in TITLES, r[0]
        if t.startswith("10.") or t.startswith("14."):
            assert STATE[r[0]][0] == "closed", r[0]
        else:
            assert STATE[r[0]][0] == "open", (r[0], STATE[r[0]])


exec(open("render.py", encoding="utf-8").read())
