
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
| S2 Build-wide shape | `-jvm-default=no-compatibility` root-wide, `apiDump` (SD-74) | #546 (flag), #469 (that part) |
| S3 Old runtime aside | Mechanical move of `http.pipeline` and `http.pipeline.steps` to `http.pipeline.legacy[.steps]`, imports updated, no behaviour change (SD-11) | — |
| S4 Foundation | `RequestOptions` v2, `AttributeKey`, `Call`, `Chain`, `Sender`, transitional `HttpClient`, the engine and both drivers, the plan, ordering, `build()` validation, `describe()`, slot framework, response ownership, trusted origins and the secret check, propagators, waits, fork, side-pipeline mechanism, the event API and every core event definition, `DeadlineExceededException`, `TransportFailures`, `Response.buffered/peek` | #527, #528, #530, #531, #532, #533, #543, #526 (answered) |
| S5 ‖ Transports | SPI v2 on both transports, watchdog, BYO enforcement, `HttpClientContract` | #529, #394, #401, #243, #397, #455 (part), #458 (part) |
| S6 ‖ Built-ins | Redirect ‖ Retry ‖ Auth ‖ Logging ‖ Idempotency, UserAgent, SetDate, ThrowOnHttpError; then the side pipeline's composition and the no-thread-held test | #534–#538 and their folds |
| S7 Event consumers | `Monitor`, metrics removal, `HttpTracer` removal | #544, #545, #365 |
| S8 Consumers | Paginators ‖ push SSE parser ‖ adapters (virtual-threads module deleted) ‖ example and shrink test ‖ `HttpPluginContract` | #539, #540, #541, #547 (built), #549 and their folds |
| S9 Delete | Legacy packages, recovery layer, `http.context`, `AsyncHttpClient`, transitional SPI members, `tags`, the auth families of SD-60/SD-61, keep rules; final `apiDump`; the gate now measures new code against the S1 baseline | #542 |
| S10 Docs | Docs and `CLAUDE.md`/skills sweep finished (spec sections land with their slices, SD-2) | #548 |

Each slice is reviewed by `java-sdk-reviewing-prs` over its own diff when built; S4 is reviewed before S5 starts; the
pull request's own review reads the whole change. *Rejected:* several pull requests (the mandate is one; #552 section 4
records "do these inside the named issue"); one unsliced build (no reviewable foundation). *Evidence:*
`.claude/skills/java-sdk-planning-work/references/large-changes.md#review-each-slice-as-it-lands`; the event API moves
into S4 because the built-ins raise events as they are written.

**SD-2 — Every slice commit is green for what it touches.** Each commit passes `./gradlew :<module>:check` for every
module it touches (`apiCheck` with an intentional `apiDump`, ktlint, detekt, tests), and the root `:koverVerify`; a
`*.gradle.kts`, `gradle*` or `config/*` change runs every module. The spec requirements a slice's behaviour changes are
amended in that slice. The old suites stay runnable as a differential oracle until S9 deletes them. *Rejected:* one
`apiDump` and one spec pass at the end (commits would not build; reviewers of a slice would read code that disagrees
with the spec). *Evidence:* `.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#split-into-tested-commits`;
`CLAUDE.md` "The spec is in charge".

**SD-3 — The engine spike is the foundation slice, not a throwaway.** #526's three questions are answered by S4's own
tests and the S1 gate, against the margin (SD-6) and the fallback rule (SD-9) this document fixes; the numbers are posted
on #526, which closes by comment. If S4 exceeds the margin, the state-machine fallback is built inside S4 before S5
starts. **Needs maintainer confirmation** (approved design §14.0 says "throwaway"). *Rejected:* a throwaway spike on a
separate branch (builds the engine twice; its only output, the margin, is fixed here with M8's evidence). *Evidence:* M8;
#552's one-PR mandate.

**SD-4 — One owner per fact two parallel parts touch.**

| Shared fact | Owner | Others |
|---|---|---|
| `Call`, `Chain`, `RequestOptions`, `AttributeKey`, `Sender`, `HttpClient` | S4 | add no member; ask S4's owner |
| `CoreEvents` (every core event definition and payload) | S4 | raise only |
| `HttpHeaderName` additions (`IDEMPOTENCY_KEY`, `X_SHOULD_RETRY`, …) | S4 | — |
| `ContextPropagator` capture and restore (approved design gives it to both #528 and #533) | S4 (engine calls it; the SPI and MDC propagator in the same slice) | — |
| `sdk-core/api/sdk-core.api` | each slice for its own lines; a join re-runs `apiDump` and diffs the meeting lines | — |
| `docs/product-spec.md` | per section: §3/§7/§8 S4, §17 S5, §9–§11/§15 S6, §12–§13/§18 S8, §19/§20 and appendices S10 | — |
| `settings.gradle.kts`, root `build.gradle.kts` | S1, S5 (kit module), S8 (virtual-threads removal), in that order | — |

Each join runs `git diff --name-only <base>...<part>` for each part and greps each part's added lines for the other's
new names. *Evidence:* `.claude/skills/java-sdk-planning-work/references/large-changes.md#parts-settle-what-they-share`.

### 4.2 Allocation gate

**SD-5 — Baseline from `a204323`'s code, scenarios mapped once.** S1 adds `sdk-benchmarks` with benchmarks written
against `a204323`'s API, measures them, and commits `sdk-benchmarks/allocation-baseline.properties` with the revision,
the JMH version, each launcher's `java.vendor` and `java.version`, the command, and one value per scenario and JDK. S9
ports the benchmark sources to the new API under the same scenario ids; the baseline values never change in this pull
request. Scenario map (fake in-memory transport returning a pre-built `Response`):

| Id | Today (`a204323`) | New | Gated against |
|---|---|---|---|
| `bare` | `transport.execute(request)` | `transport.execute(request)` | reference only |
| `empty` | `HttpPipeline.of(transport).execute(request)` | `Sender.of(transport).send(request)` | `bare` + 1 B, same run |
| `redirectRetry` | builder + `DefaultRedirectStep` + `DefaultRetryStep` | `HttpPipeline.builder(t).build()` | baseline + margin |
| `standard` | `HttpPipeline.standard(t)` (adds instrumentation at NONE) | builder + `Logging` at NONE without tracer | baseline + margin |
| `apiKey` | `redirectRetry` + `KeyCredentialAuthStep` | + `Auth` with a header `ApiKeyAuthenticator` | baseline + margin |
| `logHeaders` | `redirectRetry` + `DefaultInstrumentationStep(HEADERS)` | + `Logging` at HEADERS | baseline + margin |
| `oneHook` | `HttpPipeline.of(t)` + one `HttpStep` at `PRE_RETRY` returning the request | `empty` + one ATTEMPT `onRequest` hook | baseline + margin |
| `timeout` | `HttpPipeline.of(t).execute(request, options(timeout = 30 s))` | `Sender.of(t).send(request, options(timeout = 30 s))` | baseline + margin |
| `async` | `HttpPipeline.of(t).toAsync(Runnable::run).execute(request).join()` | `Sender.of(t).sendAsync(request, EMPTY, Runnable::run).join()` | baseline + margin |
| `monitorIdle` | — | `redirectRetry` + `Monitor` with no subscriber | new `redirectRetry` + 1 B, same run |

*Rejected:* measuring out of tree and committing only numbers (not reproducible from the pull request's refs); a
separate pull request for the baseline (the mandate is one). *Evidence:* #525; approved design §10.2; the reddening and
reproducibility probes of SD-7.

**SD-6 — Gate criteria.** Per gated JDK: every mapped scenario ≤ its baseline + 160 B per call; `empty` ≤ `bare` + 1 B
and `monitorIdle` ≤ `redirectRetry` + 1 B in the same run; 1 B absorbs JMH's non-integer scores. Latency is reported, not
gated. The 160 B margin is the "handful of extra small objects" the maintainer accepted (approved design §15): four
continuation frames measured 152–168 B on JDK 11 (M8). **Needs maintainer confirmation** of the value. *Rejected:* an
object-count margin (JMH's GC profiler reports bytes); a percentage margin (scales with today's waste, not with the
engine's cost). *Evidence:* M7, M8.

**SD-7 — The gate is a task under `check`, in the one CI job.** `sdk-benchmarks` is unpublished: in
`apiValidation.ignoredProjects`, outside the root Kover aggregate, without `dexpace.published-module`; its JMH plugin is
in `gradle/libs.versions.toml`. Task `:sdk-benchmarks:verifyAllocations` depends on the JMH runs, parses
`build/results/jmh/results.json` (`secondaryMetrics["gc.alloc.rate.norm"].score`), prints every scenario's measured value,
baseline and limit, and fails listing every breach; root `check` depends on it, so `./gradlew build` runs it locally and
in CI. Local skip, documented in `CLAUDE.md` "Build & Run" beside `r8Run`'s: `-x :sdk-benchmarks:verifyAllocations`.
Acceptance in S1: the gate passes on the unmodified runtime, and fails on a planted per-call `ByteArray(512)` in
`HttpPipeline.execute`. *Rejected:* a separate job or a path-filtered step (`CLAUDE.md` "Repository rules"); a step
outside `check` (local builds would not reach it). *Evidence:* the gate-under-`check` prototype passed at baseline and
failed on a planted baseline value ("760.0009 B/op > 700.0 + 1.0", §B.6).

**SD-8 — Launchers and JMH.** JMH 1.37 (`me.champeau.jmh` 0.7.4), `jmh { failOnError.set(true) }`,
`jmhRuntimeOnly(libs.slf4j.nop)`, 3 × 1 s warm-up and 3 × 1 s measurement, one fork, `-prof gc`. Two runs, each on a
pinned toolchain launcher: JDK 21 (CI's JDK) and JDK 11 (already provisioned for `sdk-transport-jdkhttp`). JDK 8 is not
gated. The baseline file keys values by launcher major (`jdk21.redirectRetry=…`). The S1 values are recorded on a
HotSpot JDK of each major; if CI's run differs by more than 1 B, the values CI prints are committed in S1 with the
difference noted in the file's header. *Rejected:* JDK 21 only (escape analysis hides the engine's frames there: +0 B vs
+152 B on JDK 11, M8); JDK 8 with JMH 1.36 (a second JMH version in one build; a gate on 1.37 there would pass
vacuously, M6). *Evidence:* M6–M8.

**SD-9 — Fallback trigger for the engine.** If `verifyAllocations` fails on any synchronous scenario on either JDK after
S4 (and again after S6 and S9), the engine's hot path (`runCall` and the slot stages, §6.2) is rewritten as one
explicitly allocated state object per call, a `when`-dispatched loop over the plan's stage array, still one
implementation for every caller. kotlinx-coroutines and a sync-first engine are not fallbacks (approved design §15).
*Evidence:* M8.

### 4.3 Modules, packages and names

**SD-10 — Final packages.** No temporary package survives S9.

| Package | Public types |
|---|---|
| `org.dexpace.sdk.core.client` | `HttpClient` (transport SPI v2), `Sender`, `Call`, `TimedWait`, `TransportFailures` |
| `org.dexpace.sdk.core.http.request` | `RequestOptions` (v2), `AttributeKey` (plus today's request model) |
| `org.dexpace.sdk.core.http.response` | `PeekedResponse`; `buffered`, `peek` in the `ResponseExtensions` facade |
| `org.dexpace.sdk.core.http.response.exception` | `DeadlineExceededException` (plus today's) |
| `org.dexpace.sdk.core.http.pipeline` | `HttpPipeline`, `HttpPipelineBuilder`, `HttpPlugin`, `Position`, `Order`, `RequestHook`, `ResponseHook`, `FailureHook`, `Interceptor`, `Chain` |
| `org.dexpace.sdk.core.http.pipeline.events` | `EventDefinition`, `EventSink`, `CoreEvents`, the payload classes |
| `org.dexpace.sdk.core.http.pipeline.plugins` | `Redirect`, `RedirectContext`, `RedirectPredicate`, `Retry`, `RetryContext`, `RetryPredicate`, `RetryDelay`, `ServerOverrideRetryPredicate`, `Auth`, `Logging`, `HttpLogLevel`, `Idempotency`, `IdempotencyKeyGenerator`, `UserAgent`, `SetDate`, `ThrowOnHttpError`, `Monitor`, `EventHandler`, `Subscription` |
| `org.dexpace.sdk.core.auth` | `Authenticator`, `SecurityRequirement`, `ApiKeyAuthenticator`, `HttpBasicAuthenticator`, `HttpBearerAuthenticator`, `TokenCredential`, `TokenRequest` (plus surviving `BearerToken`, `AuthChallengeParser`, the `ChallengeHandler` family) |
| `org.dexpace.sdk.core.instrumentation` | `ContextPropagator`, `Restorer`, `CapturedContext` (plus surviving types) |

`http.pipeline.events` depends on no other runtime package, so `client → http.pipeline.events` and
`http.pipeline → client` form no package cycle. Deleted packages: `http.context`, `pipeline`, `pipeline.step`,
`pipeline.step.retry`, `http.pipeline.steps`, `instrumentation.metrics`. *Rejected:* runtime in the freed
`org.dexpace.sdk.core.pipeline` (moves `HttpPipeline`'s FQN for every user); `Call` in `http.pipeline` (the transport
SPI would depend on the plugin runtime). *Evidence:* #470 (the clash disappears by deletion).

**SD-11 — Name collisions during the build.** S3 moves the old `http.pipeline` and `http.pipeline.steps` to
`http.pipeline.legacy` and `http.pipeline.legacy.steps` in one mechanical commit; new code is written at its final
names from S4. `client.HttpClient` and `http.request.RequestOptions` evolve in place: S4 adds `execute(request, call)` as
a default method delegating to `execute(request)` and adds the new option fields beside `tags`; S9 makes
`execute(request, call)` the abstract member and removes `tags` and `execute(request, options)`. *Rejected:* staging new
code in a temporary package and renaming it at the end (approved design §14 wording; renames reviewed code);
replacing in place (no commit between S4 and S9 would compile). *Evidence:* the collision set is exactly
`HttpPipeline`, `HttpPipelineBuilder`, `HttpClient`, `RequestOptions` at `a204323`.

**SD-12 — Hook names.** `RequestHook`, `ResponseHook`, `FailureHook`, `Interceptor`; builder methods `onRequest`,
`onResponse`, `onFailure`, `intercept`. *Rejected:* `ResponseHandlerHook` (named only to dodge `ResponseHandler<T>`).

**SD-13 — `HttpPipeline`'s factories and accessors.** `HttpPipeline.of`, `HttpPipeline.standard`, `httpClient`,
`steps`, `execute` and `close` are removed. `HttpPipeline.builder(transport).build()` is the standard pipeline (Redirect
and Retry installed); `Sender.of(transport)` is the empty pipeline. *Rejected:* keeping `of` as "no plugins" (contradicts
the builder default); keeping `steps` (`describe()` replaces it; #281 is moot). *Evidence:* approved design §6.1,
`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md` "one public name".

### 4.4 Caller-facing types

**SD-14 — `Sender`.** A `fun interface` whose abstract member is `send(request, options)`; default methods
`send(request)`, `sendAsync(request, options, executor)` (runs `send` on the executor), `sendAsync(request, options)` and
`sendAsync(request)` (use `executor()`), three `sendAsync(request, handler, …)` overloads (apply the handler, close the
response, close on failure), and `executor(): Executor?` (default `null`). `sendAsync` without an executor throws
`IllegalStateException` at the call site, not through the future: it is a programming error decidable from the arguments
and configuration alone; ASYNC-2 gains this carve-out. *Rejected:* a nullable executor parameter (does not compile with
the override, §3 row 1); a failed future (hides the bug until the future is read). *Evidence:* §B.2; approved design
§6.1 "fails fast (`IllegalStateException`)".

**SD-15 — `HttpPipeline` implements `Sender` only.** It overrides `send(request, options)`,
`sendAsync(request, options, executor)` and `executor()` (the builder's executor or `null`). `asTransport()` returns an
`HttpClient` whose `execute(request, call)` runs this pipeline as a nested call of `call` (SD-45). *Evidence:* #447.

**SD-16 — `RequestOptions` v2.** Fields: `timeout` (whole call until the final response's headers, across redirects,
retries and waits), `attemptTimeout` (each retry attempt until its headers, auth replay included), `maxRetries`,
`security`, `operationName`, typed attributes. `tags` is removed (no reader in main code). `build()` rejects a zero or
negative `timeout` or `attemptTimeout` and a negative `maxRetries` with `IllegalArgumentException` (the reject rule
wins over RETRY-41's clamp). Merge: pipeline defaults (`defaults(…)`), then each derived pipeline's defaults in
derivation order, then the call's options; for each scalar field the last non-null wins; attributes merge per key, last
wins. Deciding input: defaults `timeout = 10 s, maxRetries = 5`, call `maxRetries = 0` → effective `timeout = 10 s,
maxRetries = 0` (a whole-object override would give `timeout = null`). `equals`/`hashCode` use `Objects.hash`. With
`EMPTY` options and no defaults the merge allocates nothing. *Evidence:* approved design §6.1; #467; HTTP-35; #347's
note.

**SD-17 — `AttributeKey<T>`.** `AttributeKey.of(name, type)`; identity equality (two keys with one name are distinct);
values checked with `type.cast` on read. *Rejected:* name equality (two plugins choosing one name would collide).

**SD-18 — Two fast paths, chosen at `build()`.** (1) No handlers, no slots, no event sink, no call span, and options
(merged) with no `timeout` and no `attemptTimeout`: `send` calls `transport.execute(request, Call.NONE)`. (2) No
handlers and no slots, but a timeout or a sink: `send` creates a real `Call`, checks the deadline before sending, raises
the call and attempt events, and calls `transport.execute(request, call)` directly, without an engine coroutine. Both
apply only when the call's trust root is the request's own origin (not under `asTransport()` or a paginator anchor,
SD-44/45), which makes the skipped secret check a no-op. `sendAsync` never uses `Call.NONE` (its future must be able to
abort the call). *Evidence:* approved design §10.2 rule 1; M8 (keeps `timeout` inside the margin).

**SD-19 — `Call`.** A final class with an internal constructor; members as compiled in §6.1. `id` is a process-unique
`Long` from one `AtomicLong`, never derived from trace or span ids; `Call.NONE` has id 0. `Call.NONE`: not cancelled,
`remaining()` `null`, `attempt` 1, `hop` 0, `onAbort` and `emit` no-ops, `isObserved` false, `sleep`/`await`/`awaitUntil`
behave as with no deadline, `fork` runs inline when awaited, `send` and `sideSender` throw `IllegalStateException`
("no pipeline: side requests need a call from HttpPipeline"). *Evidence:* CTX-4's uniqueness rule carried to CALL-2.

**SD-20 — `attempt` and `hop`.** `hop` = redirects followed so far in this call, from 0. `attempt` = transport sends
Retry has started in the current hop, from 1; it restarts at 1 on each hop (Retry sits inside Redirect, so the retry
budget is per hop, as today). An auth challenge replay does not advance `attempt`; its `AttemptStarted` carries
`replay = true`. Deciding input: 503 → retry → 302 → 200 is seen by ATTEMPT handlers as (hop 0, attempt 1), (hop 0,
attempt 2), (hop 1, attempt 1); a per-call count would give attempt 3 for the last. *Evidence:* REDIR-24's nesting;
approved design §9 ("includes auth replays").

**SD-21 — Deadlines.** Computed once per call from the pipeline clock's `monotonic()` and saturating (a `Duration` too
large for `toNanos()` means "no deadline"); `remaining()` = min(call deadline, attempt deadline) − now, `null` with
neither. The clock is read only when a timeout is set. Enforcement: transports bound time to headers by `remaining()`
(SD-29); before every transport send the engine throws `DeadlineExceededException` when `remaining() ≤ 0` (no request
reaches the wire); a suspended point is woken at the deadline by the sync driver's timed park, or in async mode by the
scheduler, and without a scheduler an awaited non-transport stage with a deadline is awaited blocking on the engine
thread; waits are bounded as SD-50 says; Retry gives up per SD-55. *Rejected:* an SDK-owned timer thread (SEAM-18: no
default pool). *Evidence:* approved design §7.4, CALL-4/5.

**SD-22 — Exception types.** New `DeadlineExceededException : IOException, Retryable` (`isRetryable = false`) in
`http.response.exception`; not an `InterruptedIOException`, so no code restores an interrupt flag for it. A sync caller
interrupted while its call is in flight gets `InterruptedIOException` with the flag restored (PIPE-59). A `sendAsync`
future the caller cancelled or completed reports what the caller did (`CancellationException`, or the caller's value or
exception); internally the engine unwinds with `InterruptedIOException("call cancelled")`. An attempt timeout with call
time left is a retryable `NetworkException`. Configuration errors detected per call (`sendAsync` without an executor, an
unsatisfiable `SecurityRequirement`, credentials over `http`, an event-loop executor, `Chain` misuse) throw
`IllegalStateException`; `build()` throws `IllegalStateException` whose message lists every problem, one per line,
sorted. *Rejected:* a public `CallCancelledException` (cancellation is read from `call.isCancelled`, not from types); a
structured build-exception type (no consumer). *Evidence:* the spec contradiction on timeouts (XCUT-2/4, TRANSPORT-4/20,
RETRY-4/24): an attempt-level timeout stays retryable, reaching the call deadline is terminal.

**SD-23 — Exceptions from user code.** A non-`IOException` thrown by a hook, interceptor, authenticator, predicate or
transport propagates unchanged: it skips `onFailure` hooks, is never retried, and every response the call holds is
closed. On the async path the future completes exceptionally with it; a `VirtualMachineError` is also rethrown on the
executor thread after the future is completed. An `IOException` reaches a position's `FailureHook`s when raised by that
position's own `onRequest` hooks, by anything downstream, or by its own `onResponse` hooks, and the hooks fold over it
(PLUG-16, §6.4, with its deciding input). Calling a pipeline's own `send` from inside one of its handlers is documented
misuse (side work uses `call.send` or `call.fork`). *Evidence:* approved design §7.6; #285 (Errors turned into
failed futures with nothing rethrown).

### 4.5 Engine

**SD-24 — Engine structure.** `build()` compiles a `CallPlan`: per position the interceptors and the three hook arrays
in resolved order, then one stage descriptor per configured slot, the secret check, and the transport. One internal
`suspend fun proceedFrom(stage, request): Response` executes stage `stage` and recurses into `stage + 1`; a slot loops
inside its own stage; absent slots have no stage, so a call allocates one continuation per configured stage. A position
with interceptors calls them as plain blocking calls; `Chain.proceed` drives the rest of the position (its hooks and
everything downstream) as a nested coroutine on the interceptor's thread through a `SyncDriver`, so an interceptor holds
its thread for the downstream duration. *Evidence:* approved design §7.1 layout, §7.2.

**SD-25 — Continuation discipline.** (1) Exactly two leaf suspension functions exist, in one internal file: `awaitStage`
(a transport or authenticator `CompletionStage`) and `delay`; no other code calls `suspendCoroutine*`. (2) A leaf
returns the value directly when it is available at suspension time. (3) A leaf resumes its continuation at most once:
completion, cancellation and the deadline race through one `AtomicInteger` CAS; the loser of a race won by cancellation
or the deadline closes a `Response` that arrives later. (4) A leaf never resumes on the thread that completed the stage
or ran the scheduled task: it hands the resumption to the driver held in the coroutine's context. (5) Resumption with
cancellation or deadline throws at the suspension point, so each stage's `try`/`finally` closes what it holds. *Evidence:*
PIPE-58; #235.

**SD-26 — Drivers and the dispatch rule.** `SyncDriver`: owned by the thread that started the coroutine, which runs it
until it suspends, then parks on a one-slot mailbox (`LockSupport`, no monitors) with a timed park when the call has a
deadline, runs each handed-off resumption itself, and on interrupt cancels the call, lets the engine unwind, restores the
flag and throws `InterruptedIOException`. `AsyncDriver`: hands each resumption to the call's executor with the call's
context restored for the segment; if the executor rejects a resumption, the call is aborted and the future completed
exceptionally with the `RejectedExecutionException`. Plugin code therefore runs only on the caller's thread (sync), the
executor's threads (async), or an interceptor's thread (nested), never on a transport's or the scheduler's thread.
*Evidence:* approved design §7.2; PIPE-58/59.

**SD-27 — Cancellation.** `Call.cancel` (internal; reached by future completion, a sync interrupt, a parent call, or the
deadline) runs, in order: set the flags; fire `onAbort` hooks; interrupt each thread currently inside a registered
blocking region of this call; resume each suspended leaf with cancellation. Blocking regions (transport `execute`,
blocking interceptors and authenticators, waits, the sync park) are entered and left under a per-call `ReentrantLock`; a
thread leaving a region clears its interrupt flag only if this call's cancel delivered that interrupt, so no stale
interrupt reaches the next task of a pooled thread (ASYNC-4). Any external completion of the returned future aborts the
call: `cancel(true)`, `cancel(false)`, `complete`, `completeExceptionally`, `obtrude*`, `orTimeout`. After the engine has
completed the future normally, cancelling it does nothing and never closes the delivered response (ASYNC-20).
*Rejected:* honouring `cancel(false)` as "do not interrupt" (kotlinx `await()` cancels with `cancel(false)`, so coroutine
cancellation would never abort a call). *Evidence:* approved design §7.4; the spec contradiction ASYNC-3 is resolved this
way.

**SD-28 — `Response.buffered` and `Response.peek`.** New in `ResponseExtensions` (Java: `ResponseExtensions.buffered(r,
n)`): `buffered(maxBytes)` reads the whole body into memory, closes the original, and returns an untracked replayable
copy; a body longer than `maxBytes` throws `IOException` (after closing the original), never a silent truncation.
`peek(maxBytes)` reads up to `maxBytes` and returns a `PeekedResponse` whose `response` body replays the prefix then the
live tail, and whose `preview()` returns a copy of the prefix. Error mapping keeps its own truncating
`bufferErrorBody` (HTTP-52). *Rejected:* building `buffered` on `bufferErrorBody` (truncation is right for error
diagnostics, wrong for a response kept across a re-send). *Evidence:* §3 row 4; the approved design §7.3 re-send rule
relies on `buffered`; Logging's opt-in read-ahead uses `peek` (SD-63).

### 4.6 Transports

**SD-29 — Transport SPI v2.** `HttpClient` is a `fun interface` whose abstract member is `execute(request, call)`;
`execute(request)` = `execute(request, Call.NONE)`; `executeAsync(request, call): CompletionStage<Response>?` returns
non-null only when the transport never blocks the caller on that path; `close()` defaults to a no-op. Both reference
transports call `TransportFailures.checkBeforeSend(call)` first and classify every native failure with
`TransportFailures.classify(error, call)`, which reads the call's flags first: cancelled → `InterruptedIOException`
(cause kept); call deadline passed → `DeadlineExceededException`; `SocketTimeoutException` or `HttpTimeoutException` →
retryable `NetworkException`; an `InterruptedIOException` on an interrupted thread → itself, flag kept; any other
`IOException` → `NetworkException`. `TransportFailures.interrupted(e, call)` handles `InterruptedException` (flag
restored, `InterruptedIOException`). Body reads are bounded only by the transport's own idle timeouts, so #221 (JDK body
reads unbounded) stays open with that decision recorded. *Evidence:* #458 (abstract member is the two-argument one),
#455 and `.claude/skills/java-sdk-designing-code/references/deciding-once.md#shared-transport-logic-in-core`; M4.

**SD-30 — OkHttp transport.** Implements `execute(request, call)` only (`executeAsync` stays `null`); the hand-written
async path (147 lines) and its tests are deleted. Per attempt: `okCall = client.newCall(…)`; `call.onAbort {
okCall.cancel() }`; when `remaining()` is non-null an `okio.AsyncTimeout` set to it, whose `timedOut()` marks the attempt
timed out and cancels `okCall`, is entered before `okCall.execute()` and exited when `execute()` returns headers, so body
reads keep OkHttp's read timeout. The managed builder keeps its native connect, read, write and call timeouts (user
settings; the call timeout spans the body by OkHttp's contract). Import aliases resolve `okhttp3.Call` and
`okhttp3.Authenticator`. *Rejected:* `okCall.timeout()` (cuts the body, M1); an SDK timer thread (SEAM-18). *Evidence:*
M1, M4, M5 (`AsyncTimeout` is the mechanism OkHttp's own call timeout uses; its watchdog thread is Okio's).

**SD-31 — Native redirects and retries off, including for BYO clients.** Both builders lose `followRedirects`. OkHttp
`create(client)` derives `client.newBuilder().followRedirects(false).followSslRedirects(false)
.retryOnConnectionFailure(false).build()` (shares the pool and dispatcher; `close()` still never closes a BYO client's
resources). JDK `create(client)` throws `IllegalArgumentException` when `client.followRedirects() != NEVER` (a JDK client
cannot be derived). OkHttp's 503 + `Retry-After: 0` re-send (#274) is not controlled by any client setting (M5) and is
left open, documented in the transport's KDoc. **Needs maintainer confirmation** (#159 recorded "for now we are keeping
every option"). *Rejected:* documenting and trusting BYO clients (a native redirect bypasses the Redirect slot and the
secret check, so a custom-header key reaches another host); deriving the JDK client (impossible). *Evidence:* M5;
`OkHttpTransport.kt:373`; anti-goal 1.

**SD-32 — JDK transport.** Implements both members. `execute`: request timeout = min(`remaining()`,
`responseTimeout`), rounded up to 1 ms, never zero or negative (TRANSPORT-6); `client.send`. `executeAsync`:
`client.sendAsync`, adapted through the bridge, which takes `call` and classifies through `TransportFailures`
(#401: no identity `mapError` default; #394: one catch chain). `call.onAbort` cancels the native future only when
`Runtime.version().feature() >= 16`; on JDK 11–15 the late response is closed on arrival (#243). The class KDoc's claim
that `cancel(true)` aborts the exchange "in JDK 11+" is corrected (#397). *Evidence:* M2, M3; #243.

**SD-33 — Which transport member the engine calls.** The engine awaits `executeAsync` whenever it returns non-null, in
sync and async mode alike (a sync caller parks); otherwise it calls `execute` inside a blocking region. `describe()`
reports "transport non-blocking" when the transport class's `executeAsync(Request, Call)` is declared by a class other
than `HttpClient` (`getMethod(…).declaringClass`, computed once at `build()`; `sdk-core.pro` keeps `HttpClient`'s member
names). *Rejected:* a new SPI flag (could disagree with what `executeAsync` returns).

**SD-34 — Transport conformance.** `HttpClientContract` (JUnit 5 abstract class, `mockwebserver3`) in
`sdk-plugin-testing`; both transports' test suites extend it. Its cases are listed in §10.3.

### 4.7 Plugin model

**SD-35 — Builder entries and when `install()` runs.** The builder records an ordered entry list: `install(plugin)`
appends a plugin entry or, for an id already present, replaces that entry in place; `remove(id)` deletes it; each
anonymous `onRequest`/`onResponse`/`onFailure`/`intercept` call appends a handler entry. `build()` runs plugin
`install()`s in `requires`-topological order (Kahn's algorithm, picking the ready plugin with the lowest entry
position). During a plugin's `install()`, `trustOrigin`, `executor`, `scheduler`, `clock`, `defaults`, `install`,
`remove` and `build` throw `IllegalStateException` naming the plugin and the method; `onRequest`, `onResponse`,
`onFailure`, `intercept`, `secretHeader`, `secretQueryParameter`, `propagate` and `eventSink` are allowed (they observe
or narrow). Plugins are never discovered through `ServiceLoader`. `newBuilder()` copies the entry list and settings, so a
derived `build()` re-runs every `install()` with the same plugin instances. *Rejected:* auto-install of `requires`
(approved design §7.1); letting plugins widen trust (anti-goal 1). *Evidence:* approved design §7.1; `docs/refs-comparison.md`
"What to Avoid" #16.

**SD-36 — Reserved ids and slot configuration.** Slot configuration is `@JvmSynthetic internal` on the builder,
unreachable from Java source and from other modules. `build()` fails when a plugin whose id starts with `dexpace.` is not
one of the SDK's built-in plugin classes (an identity check of its `Class` against the built-ins). *Evidence:* PLUG-15's
gap ("how built-in is recognised"); `CLAUDE.md` Conventions on `@JvmSynthetic internal`.

**SD-37 — `Order`.** `Order.NONE`, `Order.before(vararg ids)`, `Order.after(vararg ids)`, chained with
`andBefore(…)`/`andAfter(…)`. *Evidence:* §3 row 2; §B.1.

**SD-38 — Ordering.** Constraints relate only handlers of the same event at the same position. Each handler's tie-break
key is (entry position of the entry that registered it, sequence of the registration within that entry's `install()`);
anonymous handlers have their own entry. Resolution per (position, event): Kahn's algorithm, always taking the ready
handler with the smallest key. Deciding input 1: handlers A (`after C`), B, C, keys in that order → **B, C, A** (a
depth-first reading gives C, A, B). Deciding input 2: entries [P1 requires P2, P2], P1 registers h1 and P2 h2 at one
event, unconstrained → **h1, h2**, although `install()` runs P2 first (ordering by actual registration time gives h2,
h1). For hooks the resolved order is execution order; for interceptors it is nesting, first = outermost. A constraint
whose target is absent at that position and event is satisfied vacuously and listed by `describe()`, without a log
line (an absent optional plugin is normal configuration). A cycle fails `build()`. *Evidence:*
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

**SD-40 — Trusted origins.** An origin is (lower-cased scheme, lower-cased host, port with the scheme's default
filled in), compared as strings. A call's trusted set = {origin of its trust root} ∪ the `trustOrigin(…)` entries; the
trust root is the request passed to `send()`/`sendAsync()`, except under SD-44 and SD-45. `trustOrigin(origin: String)`
accepts an absolute `http` or `https` URL and keeps only its origin; anything else throws `IllegalArgumentException`. No
handler can add to the set. *Evidence:* approved design §7.5; §3 row 27.

**SD-41 — The secret registry and the secret check.** Secret headers: `Authorization`, `Proxy-Authorization`, `Cookie`,
every `Authenticator.secretHeaders` entry, every `secretHeader(…)`. Secret query parameters: every
`Authenticator.secretQueryParameters` entry and every `secretQueryParameter(…)`. The check runs on every attempt after
Auth and before Logging: for a request whose origin is not trusted it removes every secret header and every secret query
parameter, whoever added it, raises `SecretStripped` (names only, redacted target origin), and passes the request on; a
request to a trusted origin is never altered, whatever its scheme. Logs and event payloads redact every registered secret
(header values and query values). Body-borne secrets a third-party handler writes are out of scope and the KDoc of
`secretHeader` says so. *Rejected:* header-only registry (an API key placed in the query by a handler would reach an
untrusted origin, anti-goal 1). *Evidence:* #228; #460/#536 ask for query keys; §3 row 16.

**SD-42 — Redirect builds each hop from its own input.** The Redirect slot builds hop *n + 1* from the request it passed
downstream for hop *n* (the output of the CALL position), never from `response.request`; so nothing ATTEMPT handlers,
Auth or the secret check added reaches the next hop's input. ATTEMPT handlers and Auth run again for the new hop.
*Evidence:* #228's cause (`DefaultRedirectStep.kt:200`).

**SD-43 — Auth on untrusted and plaintext requests.** The Auth slot first checks trust: for an untrusted origin it calls
no authenticator and passes the request on (credential-free), so an allowed HTTPS→HTTP downgrade hop is forwarded, not
failed (closed #9). For a trusted origin with a non-empty selected alternative and a scheme other than `https` it throws
`IllegalStateException` naming the authenticator's scheme and the URL scheme, before any authenticator runs (AUTH-28).
Deciding input: a redirect from `https://a` (trusted) to `http://b` (untrusted) → forwarded credential-free; a call sent
to `http://a` → throws. *Evidence:* closed #9; AUTH-28/29.

**SD-44 — Paginators carry the first page's origin.** `Paginator` and `AsyncPaginator` send every page with an internal
`RequestOptions` trust anchor set to the initial request's origin, so a cross-origin `rel="next"` page is untrusted:
Auth skips it and the secret check strips the template's secret headers; its non-secret headers are kept (PAGE-23). A
`next` target whose scheme is not `http` or `https` ends the stream (PAGE-19). The anchor is `@JvmSynthetic internal`; a
third-party `Sender` ignores it. *Rejected:* ending the walk on every cross-origin link (a public API that pages across
hosts would stop working; redirects follow cross-origin credential-free, and pages follow the same rule). *Evidence:*
#268; the rule `credentials-stay-with-the-seed-origin`.

**SD-45 — Nested pipelines inherit trust.** A pipeline used through `asTransport()` runs as a nested call of the outer
`Call`: its trusted set = the outer call's trusted set ∪ its own `trustOrigin` entries (never the origin of the request
it receives); its deadline is the outer call's; cancelling the outer call cancels it. Called with `Call.NONE`, it trusts
the received request's origin, as a `send()` would. *Evidence:* §3 row 15.

**SD-46 — Redirect and the secret check split credential hygiene.** Redirect keeps REDIR-7 (strips `Authorization` on
every hop; Auth re-applies per hop) and REDIR-10 (same-origin keeps `Cookie`). REDIR-9's cross-origin stripping of
`Cookie` and `Proxy-Authorization` moves to the secret check, so a `trustOrigin` host keeps them (a behaviour change
listed under Breaking). *Evidence:* the spec contradiction XCUT-17 (seed origin vs trusted set) is resolved by judging
against the trusted set.

### 4.9 Context, waits, fork, side requests

**SD-47 — Context propagation.** `ContextPropagator.capture(): Restorer`; `Restorer.restore(): AutoCloseable`, whose
`close()` restores what was there before. A sync `send` captures nothing. `sendAsync` captures once on the calling
thread through every registered propagator; the async driver restores the snapshot around each engine segment (from a
resumption until the next suspension) on the executor thread, which covers every invocation of user code in that
segment, and closes the scopes in reverse order at the segment's end. `call.context.run(block)` restores the call's
context on any thread (body wrappers). *Rejected:* restoring around each individual invocation (same observable result,
one scope per hook). *Evidence:* approved design §7.4; OBS-24; ASYNC-9.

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
sleeps until the deadline and throws `DeadlineExceededException`. `call.await(future)`: `future.get(remaining)`; on
timeout throws `DeadlineExceededException` without cancelling the future; `ExecutionException` is unwrapped (an
`IOException`, `RuntimeException` or `Error` cause is rethrown, another cause wrapped in `IOException`); a future
cancelled by someone else rethrows its `CancellationException`. `call.awaitUntil(wait)`: calls `wait.tryWait(remaining)`
(passing `Duration.ofNanos(Long.MAX_VALUE)` with no deadline) until it returns true, and throws
`DeadlineExceededException` once the deadline passes. All three: interrupt → flag restored, `InterruptedIOException`;
cancelled call → `InterruptedIOException`; each is a blocking region (SD-27). *Evidence:* approved design §6.2.

**SD-51 — Fork.** `call.fork(task)` submits to the call's executor (per-call, else the builder's), with the call's
context, deadline and cancellation, registered as a blocking region of the call; the returned future's `get`/`join`
claim and run the task inline when it has not started (no starvation on bounded pools), and with no executor the task
runs only when awaited. A fork calling `chain.proceed` throws `IllegalStateException`. When the interceptor that
created it returns, an unfinished fork is cancelled and abandoned; a response its side request produces later is closed
on arrival. *Evidence:* approved design §7.4.

**SD-52 — Side requests.** The side pipeline is built on first use from the same transport, clock, executor, scheduler,
propagators and event sinks, with Redirect and Retry configured as the main pipeline's, Logging capped at HEADERS when
the main pipeline has Logging, the secret check, and no Auth and no handlers. Its trusted set = {the side request's own
origin} ∪ the main pipeline's `trustOrigin` entries. `call.send(request)` is bound (the side call's deadline is the
parent's `remaining()`; cancelling the parent cancels it; it is not a re-send). `call.sideSender` is unbound (its own
options). Side calls raise events with `side = true`. *Evidence:* approved design §7.4; §3 row 15.

**SD-53 — Event-loop executors are rejected.** `sendAsync` throws `IllegalStateException` when the executor's class
hierarchy contains `io.netty.util.concurrent.EventExecutorGroup`; the first task on an executor fails the call when the
running thread's class implements `reactor.core.scheduler.NonBlocking`. Both checks compare class names through a
`ClassValue` cache, so core references neither library. *Evidence:* CALL-16's gap; NFR-1.

### 4.10 Built-in plugins

**SD-54 — Retry options and defaults.** `Retry.builder()`: `maxRetries` 2, `baseDelay` 200 ms, multiplier 2.0, jitter
0.2 (symmetric), `maxDelay` 8 s (cap on computed backoff), `maxWait` 60 s (cap on any single wait, server hints
included), `fixedDelay` none, `retryAfterHeaders` [`Retry-After`, `retry-after-ms`, `x-ms-retry-after-ms`],
`retryIf` = `Retry.defaultRetryIf()`, `delay` none, `idempotencyHeader` `Idempotency-Key`, `attemptHeader` none (closed
#44's per-attempt header, ported). `ServerOverrideRetryPredicate` (closed #42) moves to `plugins`. `build()` rejects a
negative `maxRetries` and a zero or negative duration. `describe()` flags an installed `Idempotency` whose header differs
from Retry's `idempotencyHeader`. *Evidence:* RETRY-12; `HttpRetryOptions` defaults at `a204323`; `maxWait`'s 60 s
covers the common 429/503 hints while bounding a hidden wait.

**SD-55 — Retry behaviour.** Re-sendable iff (body is null and (method ∈ {GET, HEAD, OPTIONS, PUT, DELETE} or the
request carries the `idempotencyHeader`)) or (body is non-null and replayable). Deciding inputs: a body-less POST with
`Idempotency-Key` → retried; without it → one attempt; a PUT with a one-shot body → one attempt (the flat "idempotent or
replayable or header" reading would retry it). Default `retryIf`: the call's flags first (cancelled or deadline → never);
then a response's status by `RetryUtils.isRetryable(status)`; then an exception's `Retryable` capability found on it or
its cause chain; else `RetryUtils.isRetryable(throwable)`; an `InterruptedIOException` that is not a timeout on an
interrupted thread → never. Delay precedence: the `delay` option's non-null value, else the parsed hint, else
`fixedDelay`, else exponential backoff; every delay is clamped to 365 days before comparison. If the delay exceeds
`maxWait` or `remaining()`, Retry gives up and returns the last response (or rethrows the last failure) without waiting.
The retryable response is closed before the wait; the wait is `delay` (SD-25); the interrupt flag and the call's flags
are checked before each re-send, zero delay included. Failures of earlier attempts are attached as suppressed to the
final one, skipping the final one itself (#222); the trail is dropped on success. One internal `RetryAfter` parser:
first header in `retryAfterHeaders` that parses wins; one 365-day ceiling applied at its single exit (#412, #266);
HTTP-date accepts IMF-fixdate, RFC 850 and asctime (#314); `X-RateLimit-Reset` is parsed only when the caller lists it
(#322 left open). `RetryAfterParser` (public) is removed. *Evidence:* RETRY-5/7, XCUT-10, closed #17 (body-less POST
without a key is not retried); approved design §7.4 (give up past the deadline or `maxWait`, resolving RETRY-20's
contradiction); #249, #283, #284, #405.

**SD-56 — The Auth slot.** Effective requirement = `options.security` (merged per SD-16) else the Auth plugin's
`defaultSecurity`, else anonymous. Alternative selection: the first alternative, in the requirement's list order, all of
whose schemes have a registered authenticator; an empty alternative is anonymous and always selectable; none selectable →
`IllegalStateException` before sending (AUTH-4: never falls through). For the selected alternative the slot calls its
authenticators in the order they were registered with the Auth plugin (signers last), not in the requirement's key
order, using `authenticateAsync` when it returns non-null, else `authenticate` in a blocking region. On a 401 with at
least one `WWW-Authenticate` header, it asks the selected authenticators' `onChallenge` in registration order; the first
non-null replacement is replayed once, and only when its origin is trusted and its body is null or replayable;
otherwise the 401 is returned unclosed (AUTH-31). The replay passes the secret check and Logging but not the ATTEMPT
handlers. Raises `AuthChallenged` (replayed or blocked, and why). The HTTPS rule and trust rule of SD-43 come from the
deleted `AuthStep`, applied once in the slot for every authenticator. *Evidence:* §3 row 10; #220; #244 (challenge replay
to another origin).

**SD-57 — Built-in authenticators and the token credential.** `ApiKeyAuthenticator.header(scheme, name, key)` (its
header in `secretHeaders`), `.query(scheme, name, key)` (its parameter in `secretQueryParameters`), `.cookie(scheme,
name, key)` (appends to `Cookie`, already secret). `HttpBasicAuthenticator(scheme, user, password)`: up-front Basic,
UTF-8. `HttpBearerAuthenticator(scheme, credential, refreshAhead = 30 s)` over `TokenCredential.getToken(request,
sender)` / optional `getTokenAsync(request, sender)`, which take the sender per fetch (`call.sideSender`), never at
construction. The authenticator owns a cache keyed by `TokenRequest` (scopes), bounded to 64 keys (least recently used
evicted): wait-free reads; one in-flight fetch per key (single flight); a caller that finds a token inside
`refreshAhead` of expiry starts one detached refresh and uses the still-valid token; a caller with no valid token joins
the in-flight fetch with its own deadline (`call.await`); fetches never cache a failure. A detached fetch runs on the
call's executor when it has one, else inline on the first caller, bounded by min(fetch timeout, that caller's
`remaining()`); a waiter that gets another caller's `DeadlineExceededException` restarts the fetch if it has time left.
`authenticateAsync` is non-null and returns a completed stage when a valid token is cached. `onChallenge` evicts exactly
the rejected token and refetches when any `WWW-Authenticate` value offers Bearer (#239). Every credential type's
`toString` redacts (closed #47). *Evidence:* #463, #239, closed #32/#33; approved design §7.4 (shared fetches detached,
each waiter with its own deadline).

**SD-58 — `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer` are deleted** with
`InstrumentationContext.httpTracerFactory`; the core events replace their vocabulary. **Needs maintainer confirmation**
(#365 records "owner call"). *Rejected:* wiring them (a second event vocabulary beside `CoreEvents`). *Evidence:*
`git grep` over `sdk-*/src/main` for `.operationStarted(`, `.attemptStarted(` and the other callbacks prints nothing
at `a204323`.

**SD-59 — Redirect.** `Redirect.builder()`: `maxHops` 3 (0 disables), `allowedMethods`, `locationHeader`, `follow303`
false, `allowSchemeDowngrade` false, `shouldRedirect` (`RedirectPredicate` over `RedirectContext`). Today's rules
(REDIR-1…28) hold, plus: only `http`/`https` targets are followed (#245); the visited set and URL strings are allocated
only when the first redirect is followed; a method-preserving redirect with a one-shot body returns the 3xx open
(REDIR-6, checked before any re-send); raises `RedirectFollowed` (from, to, status, cross-origin by the trusted set,
names of headers Redirect removed). *Evidence:* #534; REDIR-29.

**SD-60 — The auth descriptor ladder is deleted** (`AuthDescriptor`, `AuthDescriptorResolver`, `AuthDescriptorTier`,
`AuthRequirement`, `AuthResolution`, `AuthResolutionException`, `AuthScheme`; no caller outside themselves), replaced by
`SecurityRequirement`. #292, #356 and #360 become moot. **Needs maintainer confirmation** (reverses closed #63).
*Evidence:* #460; `grep -lw` over `sdk-core/src/main` finds the ladder's names only in its own files.

**SD-61 — `BearerTokenProvider`, `KeyCredential`, `NamedKeyCredential` and the sealed `Credential` are deleted.**
Their consumers are the deleted steps and `sdk-example`; `TokenCredential` and the authenticators replace them;
`BearerToken` stays (no supertype). #361 and #294 become moot. *Evidence:* #460, #463.

**SD-62 — Logging options and tracing.** `Logging.builder()`: `level` (`HttpLogLevel.NONE | HEADERS |
BODY_AND_HEADERS`, default NONE), `allowedHeaderNames`, `allowedQueryParamNames` (`UrlRedactor.DEFAULT_ALLOWED`),
`redactedHeaderNamesLogged` true, `tracer` (none), `bodyPreviewMaxBytes` 8 KiB, `readAheadPreview` false. The tracer is a
Logging option: when set, the runtime opens one call span (name `operationName ?: "HTTP <method>"`) around the whole
call and Logging opens one child span per attempt with method, redacted URL, status, attempt and hop, ending it with the
error when one escapes (#262, #312). Logging absent, or at NONE without a tracer, adds no stage, no body wrapping and no
span. *Rejected:* a builder-level `tracer(…)` (spans without Logging would contradict "Logging absent: no work").
*Evidence:* approved design §8, §10.2 rule 4.

**SD-63 — Logging body observation.** Responses: an internal observer wraps the body source and records bytes as the
caller reads them (bounded preview, total count, truncation flag, read error), logging `http.response.body` when the
caller reaches the end or closes; no read-ahead by default. With `readAheadPreview` at BODY level and a known length ≤
`bodyPreviewMaxBytes` and a media type other than `text/event-stream`, Logging previews through `peek` before
returning. A response Retry or Redirect supersedes is logged before it is closed. Requests: a replayable body is
previewed by a separate bounded write and sent unwrapped (so `FileRequestBody` reaches the transport's fast path,
#453); a non-replayable body is teed through `LoggableRequestBody`, constructed directly (#341). `LoggableResponseBody` is
deleted (#343 moot); `LoggableRequestBody` becomes internal. No lock is held across a blocking read (#257). *Evidence:*
#448 (adopted except that the opt-in read-ahead stays, approved design §7.3), #453, #107, #108, #254.

**SD-64 — Log levels and secret redaction.** The effective level is the `Logging.LEVEL` attribute in scope (chain
attributes set by an upstream interceptor, else the call's options), else the plugin's `level`. A header in the secret
registry is never logged verbatim, even when allow-listed. *Evidence:* OBS-18; approved design §7.5.

**SD-65 — Idempotency.** CALL `onRequest`: for `methods` (POST, PUT, PATCH), sets `header` (`Idempotency-Key`) once per
call with `IdempotencyKeyGenerator.newKey()` (default random UUID), respecting an existing header; retries re-send the
same request, so the key is stable. *Evidence:* #538; the Kotlin function type of today's `keyStrategy` is replaced by a
`fun interface` (§B.1).

**SD-66 — UserAgent.** CALL `onRequest`, today's `ClientIdentityStep` behaviour (`Mode.APPEND` default, `REPLACE`), tokens
from `SdkInfo.defaultTokens()`. **SD-67 — SetDate.** ATTEMPT `onRequest`: sets `Date` from the pipeline clock with
`DateTimeRfc1123.format`, no fallback formatter (#379). **SD-68 — ThrowOnHttpError.** CALL `onResponse`:
`response.throwOnError()` (buffered ≤ 1 MiB, `HttpExceptionFactory`), so it sees only the final response.

### 4.11 Events, `Monitor`, metrics

**SD-69 — Metrics leave the core.** `instrumentation.metrics` (`Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`),
`HttpInstrumentationOptions.meter` and the metric code in `InstrumentationEmitter` are deleted; the docs give a
`Monitor` subscriber recipe for request count and duration. #366's metrics half becomes moot; OBS-31/32/33 are amended.
**Needs maintainer confirmation** (#552 records the metric interfaces' fate as open). *Rejected:* keeping the SPI (no
production caller after #537). *Evidence:* approved design §9.

**SD-70 — Core events.** `EventDefinition.of(name, payloadType)`, identity-keyed. `EventSink { observes(definition);
accept(definition, payload, callId) }`; the builder keeps a list of sinks; `call.isObserved(d)` is `false` after one
field check when the list is empty, else true when any sink observes `d` (asked per emission, since `Monitor`'s
subscriptions change at run time). Core and transports guard every emission with `isObserved`, so an unobserved event
allocates no payload. A throwing raw sink is caught and logged at WARN; the call continues (XCUT-20). Payload fields:

| Event | Raised by, when | Payload fields |
|---|---|---|
| `CallStarted` | runtime, before CALL handlers | `callId`, `operationName`, `method`, `url` (redacted), `side` |
| `CallFinished` | runtime, after the outcome | `callId`, `operationName`, `method`, `url`, `outcome` (`SUCCESS`, `FAILURE`, `CANCELLED`, `DEADLINE_EXCEEDED`), `status`, `errorType`, `durationNanos`, `attempts`, `hops`, `side` |
| `AttemptStarted` | runtime, before each transport send | `callId`, `attempt`, `hop`, `replay`, `url` |
| `AttemptFinished` | runtime, after headers or failure | `callId`, `attempt`, `hop`, `replay`, `status`, `headers` (secrets redacted), `errorType`, `timeToHeadersNanos` |
| `RetryScheduled` | Retry | `callId`, `reason`, `delay`, `retryAfterUsed`, `nextAttempt` |
| `RedirectFollowed` | Redirect | `callId`, `from`, `to`, `status`, `crossOrigin`, `removedHeaders` |
| `AuthChallenged` | Auth | `callId`, `scheme`, `replayed`, `reason` |
| `CredentialRefreshed` | bearer authenticator | `callId`, `scheme`, `ahead` |
| `SecretStripped` | secret check | `callId`, `headerNames`, `queryParameterNames`, `targetOrigin` |
| `DeadlineExceeded` / `CallCancelled` | runtime | `callId`, `phase`, `elapsedNanos` |

**SD-71 — `Monitor`.** `Monitor.create()`, `subscribe(definition, handler): Subscription` (`close()` throws nothing),
copy-on-write lists, synchronous delivery on the raising thread in subscription order with the call's context present;
a throwing subscriber is caught and logged at WARN; events raised on a thread while `Monitor` is delivering on it are
dropped (a `ThreadLocal` in `Monitor`, which is delivery state, not call state). Derived pipelines share the instance.
**SD-72 — No async delivery in this PR** (EVT-10 stays a MAY, additive later). **SD-73 — What the gate proves about
events:** an idle `Monitor` adds no allocation (`monitorIdle`); "one field check" is an implementation note, not a
claim the PR asserts. *Evidence:* approved design §9; the gate measures bytes, not instructions.

### 4.12 SPI stabilisation and the kit

**SD-74 — `-jvm-default=no-compatibility` root-wide**, in the root `KotlinCompile` block
(`jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)`), in S2, so every new interface is built and tested in its shipped
shape. A deliberate departure from the styleguide's `all-compatibility` advice for published libraries (kotlin-jvm 1.10):
no release or tag exists, and the compatibility mode keeps the shims #469 removes. *Evidence:* §B.4.

**SD-75 — SPI evolution rules.** User-implemented types (`HttpPlugin`, the hooks, `Interceptor`, `Authenticator`,
`TokenCredential`, `ContextPropagator`, `Restorer`, `HttpClient`, `Sender`, `EventSink`, `RetryPredicate`, `RetryDelay`,
`RedirectPredicate`, `IdempotencyKeyGenerator`, `EventHandler`, `TimedWait`) only gain default methods. SDK-implemented
types (`Call`, `Chain`, `Order`, `RequestOptions`, `AttributeKey`, `EventDefinition`, `RetryContext`,
`RedirectContext`, `PeekedResponse`, `CapturedContext`, the plugins) are final with internal constructors. Java-first:
`@Throws(IOException::class)`, `fun interface`s, `@JvmStatic`, `@JvmField` for constants, `@JvmOverloads` on defaulted
class members, no Kotlin function type in a published signature (today's `IdempotencyKeyStep.keyStrategy` and
`MdcSnapshot.withMdc` go), no value class. *Evidence:* approved design §10.3; §B.1 (a Java 8 class implements
`HttpPlugin` and `Authenticator` overriding only abstract members).

**SD-76 — Kit content.** `sdk-plugin-testing` holds `HttpPluginContract` (the plugin contract), `PluginHarness`
(scripted transport, fake clock, built on `sdk-core`'s test fixtures) and `HttpClientContract` (SD-34). It depends on
`sdk-core`, `sdk-core`'s test fixtures, JUnit 5 and `mockwebserver3`, and is in the root Kover aggregate with its own
self-tests. **SD-77 — The kit is not published in this PR**: it omits `dexpace.published-module`, is in
`apiValidation.ignoredProjects`, and #547 stays open for publication after #457. **SD-78 — Runtime coverage.** The
plugin contract runs on blocking, executor and virtual-thread paths in the kit (a `testOnJdk21` `Test` task with a JDK 21
launcher, wired into `check`, M11); the coroutine, Reactor and Netty paths run in those adapters' own test suites by
subclassing the contract. *Rejected:* one kit depending on kotlinx and Reactor (NFR-2's "core plus at most one
third-party library", the spec contradiction on the kit). *Evidence:* approved design §10.3; M11.

### 4.13 Consumers

**SD-79 — Adapter executors and SEAM-18.** The core has no default executor. The coroutines adapter defaults to the
sender's `executor()`, else `Dispatchers.IO.asExecutor()`; Reactor to the sender's, else `Schedulers.boundedElastic()`;
Netty requires one (the sender's or the argument). SEAM-18 is amended as §3 row 12 says.

**SD-80 — Coroutines adapter.** `suspend fun Sender.sendAwait(request, options = EMPTY, executor = …)`: cancelling the
coroutine cancels the future (which aborts the call); a response that arrives after cancellation is closed.
`fun Sender.events(request, options = EMPTY): Flow<ServerSentEvent>`: each collection sends its own request, reads on
the executor, closes the response on completion, error and cancellation. `execute`, `send`, `completableFutureOf` and
`asAsyncCoroutines` are removed (#234 moot). **SD-81 — Netty adapter.** `fun Sender.sendNetty(request, promiseExecutor,
options = EMPTY, executor = null): Future<Response>`: the promise lives on the event loop; the engine runs on
`executor ?: sender.executor()` (never the event loop, SD-53); cancellation in either direction aborts the call; a
response the promise cannot take is closed. **SD-82 — Reactor adapter.** `sendMono(request, options = EMPTY, executor =
null)`: one `sendAsync` per subscription, dispose aborts the call. `events(request, options = EMPTY, scheduler =
boundedElastic())`: `Flux.usingWhen` over a per-subscription call, `Flux.generate` reading one event per request on
`scheduler` (#324); the reader-based `toFlux()` rejects a second subscriber with `IllegalStateException`. Reactor
`Context` is not mapped to thread-locals (§3 row 20) — **needs maintainer confirmation**.

**SD-83 — SSE.** An internal push parser `ServerSentEventParser` (`feed(bytes, offset, length)`, `endOfInput()`,
`poll()`) keeps partial-line state (a CR/LF pair and a BOM split across chunks) and partial-event state; a `pendingCr`
flag fixes CR-only endings one event late (#258); a growable byte array replaces `ByteArrayBuilder` (#424).
`ServerSentEventReader.next()` polls and reads one chunk from its source only when no complete event is queued.
`SseStream`, `Flow` and `Flux` are built on the reader. *Evidence:* #549, SSE-39.

**SD-84 — Paginators on `Sender`.** `Paginator(sender, initialRequest, strategy, maxPages, options)`;
`AsyncPaginator(sender, initialRequest, strategy, maxPages, options, executor = null)`, whose walk uses
`executor ?: sender.executor()` and fails at start with `IllegalStateException` when both are null (#406: `null` cannot
mean "inline"; the paired `(consumer)`/`(consumer, executor)` methods collapse to one each). The consumer runs on that
executor. Folds: #414 (`PageWalker` init, `isDone` check), #420 item 1 (`closeStagedPageQuietly`), #237
(`collectAllAsync` cancellation reaches the walk), #268 (SD-44). **SD-85 — `sdk-async-virtualthreads` is deleted**; the
docs give `builder.executor(Executors.newVirtualThreadPerTaskExecutor())`. **SD-86 — `sdk-example`** installs Auth (API
key), Logging, Idempotency, shows a derived pipeline and per-call options, and uses `Status.CREATED` (#442).

**SD-87 — `sdk-shrink-test`.** `ShrinkSurvivalApp` gains a sample third-party plugin (a hook, an interceptor and an
`Authenticator`), `sendAsync` with an executor, a `Monitor` subscription and `describe()` on both transports, asserting
results before printing the sentinel. Keep rules: `sdk-core.pro` drops the `AsyncHttpClient` rule and keeps `HttpClient`'s
members (SD-33); a rule for the plugin SPI is added only if deleting it makes `r8Run` fail (#505: the guard must reach
what it claims). *Evidence:* M12.

**SD-88 — `OperationParams`.** `toRequestContext` is removed; `operationName` stays; generated code passes it as
`RequestOptions.operationName` (the codegen docs say so). *Evidence:* SEAM-28.

### 4.14 Spec, docs and bookkeeping

**SD-89 — Spec structure.** Section numbering §1–§20 is kept. New prefixes `PLUG` (plugins and ordering), `CALL` (the
call), `TRUST` (trusted origins and secrets), `EVT` (events); `PIPE` continues from PIPE-41 so the skills lint keeps
catching stale citations of retired `PIPE` ids (§9). Retired ids are never reused; a "Retired requirements" appendix maps
each to its successor. The 17 contradiction rows become amendments as SD-22, SD-27, SD-46, SD-55, SD-63 and SD-78
decide. #338's rows in rewritten sections are decided (RETRY-27/RETRY-20 by SD-55; RETRY-2/XCUT-6 by SD-55's
capability-first rule; PIPE-40/REDIR-6/22 in REDIR's favour by SD-59 and PIPE-52; §8.3 deleted). Appendix C's
hand-kept "664 requirements across 19 subsystems" line is replaced by the command that derives it.

**SD-90 — Docs.** Rewritten: `docs/pipelines.md`, `docs/architecture.md`, `docs/http.md` (context sections, transport
interface), `docs/http-body-logging-and-concurrency.md` (response logging, adapters), `README.md`, `docs/codegen/*`
(services hold a `Sender`). Historical documents (`docs/refs-comparison.md`, `docs/openai-java-deep-dive.md`,
`docs/implementation-plan.md`, `AUDIT.md`, `docs/superpowers/specs/2026-05-14-transport-layer-design.md`) are not
rewritten; each gains one line naming `a204323` as the revision its symbols describe.

**SD-91 — `CLAUDE.md` and skills: precondition.** Edits to `CLAUDE.md` (module table, Java-21 and detekt exceptions,
package list, architecture layers, "Build & Run"), `AGENTS.md` and `.claude/skills/*` (references to deleted paths,
modules and requirement ids) need the maintainer's own message or an issue filed before the build starts
(`java-sdk-curating-skills` "Upkeep"); they take scope `skills` and run the skills lint and its unit tests. Until then
S10 cannot finish and the build does not start.

**SD-92 — Closing.** One `Closes #N` line per issue the diff finishes (§1.2 and the issue ledger's "closes" column,
counted with `grep -c '^Closes #'`); partial issues are named with other verbs and never linked in the sidebar; #526 and
#459 close by comment after merge; moot issues of §1.3 are closed after merge with a comment naming the deleted symbol;
#524 and #552 bodies are updated in place.

**SD-93 — Title, body, Breaking.** Title `feat!: replace the step pipeline with plugins and one engine` (60 characters, 67 with ` (#553)` appended;
re-measured at opening with the number it will get, which must stay ≤ 72). The body's Breaking section is derived mechanically
from `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^-[^-]'`, grouped by class, each entry with what a caller
writes instead, plus every behaviour break of §8.3.

**SD-94 — Tracker re-search** right before S1, with the terms of §12 and `created:>=2026-12-16`; each new issue joins
this design with a decision or is named outside it with the reason.

**SD-95 — "Companion spec"** in the approved design §11 and #548 means `docs/product-spec.md` §15 (instrumentation) and
§18 (async adapters); no other file exists.

**SD-96 — Design files land first.** This document and its two ledgers reach `main` in a docs pull request before S1, so
the build pull request adds no file under `docs/superpowers/`.

**SD-97 — detekt reach.** The detekt skip on `sdk-transport-jdkhttp` stays (re-enabling it is separate work with 71
findings, M10); the PR's lines there are held to detekt's rules in review.

**SD-98 — `Configuration`-sourced defaults** (#467's comment) are not designed here; #467 stays open with that remainder.
