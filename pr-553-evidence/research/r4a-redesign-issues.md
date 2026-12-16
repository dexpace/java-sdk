# r4a — Redesign issues #524, #525–#549, #552: records, build order, conflicts, risks, decisions

Base: `a204323` (origin/main). Design: `docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md`
(cited as "design §N"). Issue bodies from the scratchpad cache; #524 comments, issue states and
#338/#453/#457/#470 bodies via read-only `gh api`. Labels used below:
**[verified]** = checked by a command or a compiler probe (named); **[read]** = read in code or text,
not probed; **[rec]** = my recommendation.

---

## 0. Source checks before using the issues

- **#524's first comment vs the committed design.** `diff` of the comment body (saved from
  `gh api repos/dexpace/java-sdk/issues/524/comments`) against the committed file: only the header
  differs. Comment: `**Base:** local main at 941cb74 · **Status:** draft for maintainer approval`, plus a
  preamble line "(… not yet committed)". File: `**Written against:** 941cb74 · **Status:** approved by
  the maintainer (2026-12-14) · **Tracking:** #524`. Body text §1–§17 is byte-identical **[verified]**.
  No other comments exist on #524 (1 comment). The design file has one commit, `6564d6e` (#550).
- **Stale pointers.** #524's body ("The full text is in the first comment below (the file is not yet
  committed)") and every sub-issue footer ("full text in the first comment of #524") predate #550.
- **Base drift.** The design was written against `941cb74`; `git log 941cb74..a204323` = 10 commits.
  Main code changed since in: `InstrumentationEmitter` extracted (#144; both instrumentation steps
  shrank ~270–300 lines each), `LeakDetector` added (#151; hooked into `ResponseBody` and `SseStream`),
  JDK transport body publishers rewritten (#141), `DefaultRedirectStep` (17 lines), `LoggableResponseBody`.
  `6564d6e..a204323` changes no `.kt`, `.kts` or `docs/` file **[verified]**, so #552's classification
  "against `6564d6e`" holds at `a204323`. Design counts such as "~1.9k async lines mirroring ~1.7k sync
  lines" are `941cb74` facts and may have drifted after #144 (not re-measured).
- **#524 sub-issues** (`gh api …/issues/524/sub_issues`): #525–#549 and #552 (26), all open.
  Related decision issues #471/#472/#473/#474 and #457 (support matrix) are open.

---

## 1. Per-issue records

Format: Deliverables (quoted) · Changes on main · Dependencies (explicit / implied) · Contradicts or
goes beyond the design · Open points → decision IDs in §5.

### #525 — P0 — JMH benchmarks and an allocations-per-call CI gate (design §10.2, §14.0)
- **Deliverables.** "New unpublished `sdk-benchmarks` module (excluded from `apiCheck` and the Kover
  aggregate, like `sdk-example`)"; benchmarks "against a fake in-memory transport: bare transport,
  `HttpPipeline.of`, the standard pipeline (redirect + retry), + key-credential auth, + instrumentation
  at NONE and HEADERS, and the async path via `toAsync`"; bytes/call via "`gc.alloc.rate.norm`,
  deterministic", latency "reported, not gated"; "A CI job that fails when bytes per call exceed the
  recorded baseline. After the engine spike, the baseline gains the small fixed margin".
  **Done when:** "Baseline numbers for today's pipeline are committed"; "The CI gate runs on PRs that
  touch `sdk-core` or the transports"; "How to update the baseline intentionally is documented."
- **Changes on main.** New module + `settings.gradle.kts` include; root `build.gradle.kts`
  (`apiValidation.ignoredProjects`, kept out of the `kover(project(...))` list — that is how
  `sdk-example` is excluded, lines 45–59 and 96–98 **[read]**); `gradle/libs.versions.toml` (JMH +
  its Gradle plugin, new network fetch from the plugin portal); `.github/workflows/ci.yml`; CLAUDE.md's
  "Unpublished and not listed below" sentence.
- **Deps.** Explicit: none. Implied: the margin comes from #526; the new-API scenarios need #534–#537
  (Redirect, Retry, Auth, Logging) and #528's `sendAsync`.
- **Beyond / against.** (a) "A CI job" + "runs on PRs that touch `sdk-core` or the transports":
  CLAUDE.md requires one workflow with one `build` job ("add a check to that job, as a task the build's
  `check` runs or as a step, rather than as a new job"); the design (§10.2 "CI gates on bytes…") has no
  path filter. (b) Design §10.2's second gate criterion — "the empty pipeline adds zero allocations over
  the bare transport" — is not in the issue's Done-when. (c) "the standard pipeline (redirect + retry)":
  today's `HttpPipeline.standard` is redirect + retry + `DefaultInstrumentationStep`
  (`appendStandardResilience`, `HttpPipelineBuilder.kt` ~l.160 **[read]**), so the label does not name
  a single today's configuration. (d) The CI `Build` step has `timeout-minutes: 10` **[read]**; a JMH
  run inside it competes with the whole build.
- **Open points.** Single-PR baseline (D1), scenario map (D2), CI wiring (D3), JVM (D4), margin (D5).

### #526 — P0 — Spike the stdlib-only suspend engine (design §7.2, §14.0, §15)
- **Deliverables.** Answer: (1) sync `send()` "within today's allocations plus a small fixed margin";
  (2) async call through the JDK transport with hook-only plugins and a scheduler "hold[s] **no**
  thread"; (3) hooks/interceptors "feel right to write in both Java and Kotlin". Decision rule (maintainer):
  over the margin → "the hot part of the engine is hand-written as an explicit state machine (still one
  implementation)"; kotlinx and sync-first "are **not** fallbacks". **Done when:** findings with numbers
  posted on #526; "concrete margin … proposed"; "The prototype is discarded, not merged."
- **Changes on main.** None (by definition).
- **Deps.** Explicit: #525. Implied: a JDK-transport `executeAsync` prototype (#529) and a scheduled
  backoff (#535 mechanics) to answer Q2.
- **Beyond / against.** Design §14.0 also says "Settle the support matrix (#457)" in step 0; neither
  P0 issue owns it (→ C18).
- **Open points.** Where the spike runs relative to the single PR (D6); margin (D5).

### #527 — P1 — Call, Chain, RequestOptions, AttributeKey and Sender (design §6.1, §6.2, §7.4)
- **Deliverables.** `Call` ("final, internal constructor": options, attempt, hop, `remaining()`,
  `isCancelled`, captured context, `onAbort`, the #533 services; "`Call.NONE` shared instance for the
  empty-pipeline fast path"); `Chain` (final; re-callable `proceed`, `with(key, value)` "visible further
  down only", `attribute(key)`); `RequestOptions` (`timeout` "whole call until final headers",
  `attemptTimeout`, `maxRetries` "name kept", `security`, `operationName`, typed attributes; "Field-by-field
  merge: client defaults, then derived pipeline, then call; defaults merged at `build()`"); `Sender`
  (`send` + default `sendAsync(request, options, executor)`, `Sender.of(transport)`); "`HttpPipeline`
  implements `Sender`, not `HttpClient`; `asTransport()` for nesting". **Done when:** types exist "with
  Java-friendly signatures and tests"; "No per-thread call state anywhere."
- **Changes on main.** `RequestOptions` exists (`http.request`; fields `timeout`, `tags: Map<String,Any>`,
  `maxRetries`) **[read]**; `tags` has no production reader outside the class **[verified: grep `\.tags\b`
  in `*/src/main`]**, so typed attributes can replace it. `HttpPipeline` today implements `HttpClient`
  and exposes `httpClient`, `steps`, `of`, `standard` **[read]**. Today's `timeout` maps to OkHttp's
  call timeout (covers the body) and to the JDK's header timeout, applied per attempt (`RequestOptions`
  KDoc l.36–46 **[read]**).
- **Deps.** Explicit: #526. Implied: `security: SecurityRequirement?` needs #536's type (cycle →
  C8); `Call.emit/isObserved` come from #543; services from #533. Nothing owns
  `DeadlineExceededException` (→ D28).
- **Beyond / against.** None in shape. "No per-thread call state anywhere" vs #544's per-thread
  re-entrancy flag (→ C6). Design §6.1 `HttpPipeline.sendAsync(…, executor: Executor? = null)` +
  `Sender.sendAsync(…, executor: Executor)` **does not compile** (→ C14, D12) **[verified]**.
- **Open points.** D11–D13, D17–D19, D28, D51.

### #528 — P1 — The suspend engine (sync and async drivers) (design §7.2, §7.4)
- **Deliverables.** Engine "using only `kotlin.coroutines` intrinsics; no kotlinx in `sdk-core`"; sync
  `send()` parks and resumes ("threadless executor per call"); `sendAsync` "fails fast without
  [an executor] (SEAM-18 kept)"; "plugin code never runs on transport or scheduler threads"; waits suspend
  with a scheduler, else block; context "captured once on `sendAsync` through `ContextPropagator`s;
  restored (save/restore previous)"; cancellation order "set flags → fire `onAbort` hooks → interrupt
  threads running blocking code → resume suspended points"; "Any external completion of the returned
  future aborts the call"; empty pipeline → transport directly with `Call.NONE`. **Done when:**
  "cancellation in every phase"; "A test proves an async call through the JDK transport with hook-only
  plugins holds no thread while waiting for headers or backing off"; "The allocation gate (#525) passes
  within the accepted margin."
- **Changes on main.** New code only (#552 §1).
- **Deps.** Explicit: #526, #527. Implied: the registration/slot model it drives (#530, #531 — but
  #530 is blocked by #528: co-design); the no-thread test needs #529 (JDK `executeAsync`) and #535
  (backoff); the gate needs #525; propagator SPI from #533 (→ C1).
- **Beyond / against.** Consistent with §7.2/§7.4. Design §10.2 rule 1 ("send calls the transport
  directly with a shared `Call.NONE`") is ambiguous for `sendAsync`, whose future cancel must abort the
  transport (needs a real `Call`) (→ D18).
- **Open points.** D9, D18, D28, D50; state-machine fallback (D6).

### #529 — P1 — Transport SPI v2 (design §6.2, §7.2, §7.4)
- **Deliverables.** `HttpClient.execute(request, call)`, default `execute(request)` via `Call.NONE`,
  optional `executeAsync(request, call): CompletionStage<Response>?` ("non-null only if it never blocks");
  OkHttp "`execute` only; registers `call.onAbort { okhttpCall.cancel() }`"; JDK "both methods"; "Both
  bound time to response headers by `call.remaining()`; throw `DeadlineExceededException` before
  sending when no time is left; body reads keep the transport's own idle timeouts"; "Classify cancellation
  and deadline aborts by `Call` flags **before** mapping `IOException`s"; "Implemented alongside the old
  SPI until the old runtime is deleted". **Done when:** both transports "with tests for abort, deadline
  and classification"; "Transport conformance tests cover the new rules."
- **Changes on main.** `client/HttpClient.kt` (today: SAM `execute(request)`, default
  `execute(request, options)`), `AsyncHttpClient.kt` + bridges deleted later (#542), both transports.
  Flipping the SAM breaks every `HttpClient { … }` literal: 162 sites at `a204323`
  **[verified: `grep -rnE 'HttpClient \{' --include=*.kt . | wc -l`; 124 in sdk-core]**. Fold-ins per
  #552: #394 (JDK sync catch chain), #401 (`bridgeAsyncResponse`). No conformance suite exists yet
  (#455 open); `sdk-core` testFixtures has `FakeHttpClient`, `FixedClock`, `ManualScheduler`,
  `RequestRecorder` **[read]**.
- **Deps.** Explicit: #527. Implied: deadline/cancel semantics from #528.
- **Beyond / against.** Consistent. Risk: OkHttp has no "time to headers" timeout (→ R-529a, D53).
- **Open points.** D11, D28, D53.

### #530 — P1 — Plugin model, positions, ordering, build() validation (design §6.2, §7.1, §7.6)
- **Deliverables.** `HttpPlugin` (`id` reverse-DNS, `version`, `requires`, `requiresSdk`,
  `install(builder)`; "Same id installed again replaces it in place; `remove(id)`"); registrations at
  `CALL`/`ATTEMPT` (`onRequest`, `onResponse`, `onFailure`, `intercept`) with `Order.before/after`;
  "Anonymous registrations allowed"; resolution "per (position, event): stable topological sort,
  registration order breaks ties"; "Interceptors wrap the position's event handlers"; unmatched
  constraints "ignored and listed by `describe()`"; `requires` "missing ids fail `build()`; no
  auto-install; a plugin's `install()` runs after those it requires"; "`build()` reports every problem at
  once"; `describe()`; derived pipelines "re-run every `install()` and re-validate"; misuse guards.
  **Done when:** "table-driven tests"; "All resolution work happens in `build()`; nothing per call."
- **Changes on main.** New code (replaces `Stage`/`StagedSteps` at #542). Settles #446.
- **Deps.** Explicit: #528. Implied: #528 needs #530's model (co-design).
- **Beyond / against.** Design §6.2 `Order` (companion `@JvmStatic before/after` + chainable instance
  `before/after`) **does not compile** — "platform declaration clash" (→ C15, D15) **[verified]**.
  Not specified anywhere: whether a plugin's `install()` may call `trustOrigin`, `executor`, `defaults`,
  `eventSink` (→ D24, security); `requiresSdk` comparison rule (→ D35); when `install()` runs (→ D52);
  how `describe()` knows "whether the transport is non-blocking" without an API for it (→ D32).
- **Open points.** D15, D16, D24, D32, D35, D52.

### #531 — P1 — Runtime-owned slots and response-ownership rules (design §5.1, §7.3)
- **Deliverables.** Fixed order "CALL handlers → Redirect → Retry → ATTEMPT handlers → Auth → secret
  check → Logging → transport"; "Only built-in plugins configure slots"; response rules ("previous
  response is closed" on re-proceed; abnormal exit closes "every response the call still holds open";
  "On a normal return, the caller owns what it receives"; "Exceptions never carry live bodies");
  non-replayable bodies rely on "the body's consume-once guard"; "requests are not wrapped, so the
  `FileRequestBody` fast path survives". **Done when:** slot order tested; ownership rules "including
  wrapped responses and late responses from cancelled work".
- **Changes on main.** New code. #552 maps #453 ("file fast path survives logging") here (→ C3).
- **Deps.** Explicit: #530.
- **Beyond / against.** Design §6.2 says "Response helpers stay on `Response`: `buffered(maxBytes)` …
  and `peek(maxBytes)`", and §7.3 relies on `response.buffered(max)`. Neither exists at `a204323`
  **[verified: no `buffered`/`peek` method on Response in `sdk-core.api`; only `BufferedSource.peek()`]**,
  and no issue owns them (→ C2, D29). `LeakDetector` (#151, after the design base) is available to
  test "every response closed".
- **Open points.** D29, D50.

### #532 — P1 — Trusted origins and the pre-send secret check (design §7.5)
- **Deliverables.** "Trusted origins = the origin of the request passed to `send()` plus
  `trustOrigin(...)`"; secrets = `Authorization`, `Proxy-Authorization`, `Cookie`, every
  `Authenticator.secretHeaders`, every `secretHeader(...)`; registry "also drives redaction"; check
  "after Auth, before Logging" strips secrets to untrusted origins, raises `SecretStripped`; plaintext
  "unchanged from today" (AUTH-28). **Done when:** tests — ATTEMPT handler stamping `X-Api-Key` +
  cross-origin redirect → stripped; CALL handler rewriting host → not trusted; failover host with
  `trustOrigin` → kept; localhost `http` with app-set header → untouched. Fixes #228 (critical).
- **Changes on main.** Replaces `CrossOriginRedirectMarker` (used by `AuthStep`, `AsyncAuthStep`,
  `DefaultRedirectStep` **[read]**). Today REDIR-9 strips `Cookie`/`Proxy-Authorization` on cross-origin
  hops inside Redirect; REDIR-8 compares to the seed origin.
- **Deps.** Explicit: #531. Implied: `Authenticator.secretHeaders` (#536); the redirect test needs
  #534 (blocked by #532 → cycle C8); `SecretStripped` (#543).
- **Beyond / against.** Unstated cases where "origin of the request passed to `send()`" may trust an
  origin the application did not choose: (a) a pipeline nested via `asTransport()` receives requests
  after the outer pipeline's redirect hops; (b) a paginator calling `send()` with a `Link: rel=next`
  URL — `LinkHeaderPaginationStrategy` follows absolute targets as-is (PAGE-19) **[read, not probed]**;
  (c) side pipeline — design lists "Redirect, Retry and Logging" only, not the secret check. Also
  `trustOrigin` callable from a plugin's `install()` (D24). All touch anti-goal 1 (→ D22–D26).
- **Open points.** D22, D23, D24, D26.

### #533 — P1 — Context propagation, waits, fork and side requests (design §7.4)
- **Deliverables.** "`ContextPropagator` SPI with MDC and the SDK trace context built in; replaces the
  four adapters' hand-written `MdcSnapshot` copies"; waits `sleep`, `await(future)`, `awaitUntil`
  (deadline-bounded, interrupt → flag + `InterruptedIOException`, timeout → `DeadlineExceededException`
  "never retried", pipeline clock, "never cancel a future they did not create"); `fork(Callable)` rules;
  side pipeline "same transport with Redirect, Retry and Logging capped at HEADERS; no Auth and no
  handlers", `call.send` / `call.sideSender`; "Reject event-loop executors (Reactor `parallel()`, Netty
  event loops) on first use". **Done when:** "Each service is covered on blocking, executor and
  virtual-thread paths."
- **Changes on main.** `MdcSnapshot` (public, `instrumentation`) references `org.slf4j.MDC` directly;
  its users are the Netty, Reactor and virtual-threads adapters and `DefaultAsyncInstrumentationStep`;
  the coroutines adapter uses kotlinx `MDCContext` instead **[verified: grep `MdcSnapshot`, `MDC`]** —
  so "four adapters' … `MdcSnapshot` copies" is imprecise (→ C17). No SDK-owned trace ThreadLocal
  exists in `sdk-core` main (grep `ThreadLocal` finds only `ThreadLocalRandom`) **[verified]**, so "the
  SDK trace context" has no current target (→ D30). #374 (kept open by #552) concerns `MdcSnapshot`.
- **Deps.** Explicit: #528, #531. Implied: side pipeline needs the Redirect/Retry/Logging slots (#534,
  #535, #537 — and #535 is blocked by #533 → cycle C8); propagator capture also listed in #528 (C1).
- **Beyond / against.** Event-loop rejection: core cannot reference Reactor/Netty types (§3); mechanism
  unspecified (→ D31). "virtual-thread paths" in tests need JDK 21 while `sdk-core` tests run on the
  toolchain-8 setup (→ R-533b).
- **Open points.** D26, D30, D31.

### #534 — P2 — Built-in Redirect plugin (design §8)
- **Deliverables.** Port `DefaultRedirectStep`'s rules ("followed codes, method and body changes, hop
  limit, loop detection, predicates"); "On by default"; "Allocate state only when a redirect actually
  happens (today a set and a URL string are allocated on every call)"; "Cross-origin handling comes from
  trusted origins and the secret check (#532); no marker header"; `RedirectFollowed`. **Done when:**
  "Today's redirect test cases pass against the plugin."
- **Changes on main.** Ports `DefaultRedirectStep`, `HttpRedirectOptions` (`HttpRedirectPredicate
  shouldRedirect`), `HttpRedirectCondition`. The per-call allocation claim holds:
  `DefaultRedirectStep.kt:116–117` allocate `LinkedHashSet<String>()` and `request.url.toString()` before
  the first send **[read]**.
- **Deps.** Explicit: #531, #532. Implied: #543 for the event.
- **Beyond / against.** "predicates" is a port of the existing `shouldRedirect` predicate — within
  "today's rules". Unstated: does Redirect keep REDIR-7 (strip `Authorization` on every hop) and REDIR-9
  (strip `Cookie`/`Proxy-Authorization` cross-origin), or does the secret check take REDIR-9 over —
  which, with `trustOrigin`, keeps cookies to trusted failover hosts (a behaviour change)? (→ D22).
  PIPE-40 vs REDIR-6/22 (#338) must be settled for the slot's close rules.
- **Open points.** D22.

### #535 — P2 — Built-in Retry plugin (design §7.4, §8)
- **Deliverables.** Math "copied from `pipeline.step.retry` (moved when the old runtime is deleted)";
  "On by default"; function-valued `retryIf`, `delay` replacing "`protected open` hooks"; `maxRetries`;
  `maxWait`; deadline-aware ("if `Retry-After` exceeds either, returns the response"); waits suspend with
  scheduler / block without; cancellation and deadline "never retried (checked through `Call` flags)";
  "Retry-safe when the method is idempotent, or the body is replayable, or the request carries the
  configured idempotency header"; `RetryScheduled`; "Replace `RetryStepTest` and
  `DefaultAsyncRetryStepTest` with table-driven tests". Settles #445; moots #222, #223.
- **Changes on main.** `DefaultRetryStep` (`protected open computeResponseDelay`,
  `computeExceptionDelay`, `retryAfterFromHeaders` **[read]**), `RetryPolicySupport`, `HttpRetryOptions`,
  `pipeline/step/retry/{BackoffCalculator,RetryAfterParser,RetrySettings,RetryRecovery}`. Tests:
  `RetryStepTest` 2,232 lines, `DefaultAsyncRetryStepTest` 753 **[verified: wc -l]**. Fold-ins #405,
  #412 (#552 §4 "before #535").
- **Deps.** Explicit: #531, #533. Implied: the idempotency header name (#538); events (#543).
- **Beyond / against.** The flat "or" differs from design §8 ("retry-safety by method or by replayable
  body, and a request carrying the configured idempotency header counts as idempotent") and from
  RETRY-5 ("re-sendable if and only if: it has no body AND its method is idempotent, OR it has a body
  AND that body is replayable"): read literally, #535 makes a PUT with a non-replayable body
  "retry-safe" by method (→ C7, D20). The idempotency-header rule changes RETRY-6/RETRY-7 (a bare POST
  today performs "exactly one attempt"); the spec must be amended. RETRY-27 vs RETRY-20 (#338) is the
  deadline-vs-`Retry-After` contradiction this slot resolves ("returns the response").
- **Open points.** D10, D19, D20, D21, D49.

### #536 — P2 — Built-in Auth plugin (design §6.2, §7.5, §8)
- **Deliverables.** `Authenticator` (`scheme`, `secretHeaders`, `authenticate(request, call, scopes)`,
  optional `authenticateAsync`, `onChallenge`); `SecurityRequirement` ("alternatives of required schemes,
  OpenAPI shape"; client default + `RequestOptions.security`); "Authenticators run in the order registered";
  "Single challenge replay, gated by body replayability"; AUTH-28 and trusted origins "enforced by the
  slot for every authenticator"; "Built-ins: API key (header, query or cookie), Basic, Bearer"; Bearer
  "token credential with single-flight, refresh-ahead caching; shared fetches run detached through
  `call.sideSender`, each waiter with its own deadline; it implements `authenticateAsync`";
  `AuthChallenged`, `CredentialRefreshed`. Settles most of #460; relates #463, #464.
- **Changes on main.** Replaces `AuthStep`, `AsyncAuthStep`, `BearerTokenAuthStep`,
  `AsyncBearerTokenAuthStep`, `KeyCredentialAuthStep`. Untouched by any issue: the `AuthDescriptor`
  ladder (`AuthDescriptor`, `AuthDescriptorResolver`, `AuthDescriptorTier`, `AuthRequirement`,
  `AuthResolution`, `AuthScheme` — referenced only inside `auth` **[verified: grep -lw]**), the
  `ChallengeHandler`/`Digest` family (#464 "deleting Digest is undecided"), `BearerTokenProvider`
  (public `fetch`/`fetchAsync`; #361 "may replace").
- **Deps.** Explicit: #531, #532, #533. Implied: #527 (`RequestOptions.security` — cycle C8), #543.
- **Beyond / against.** "API key (header, query or cookie)": today's `KeyCredential` is header-only
  (`headerName`, `prefix`; no query/cookie match in `KeyCredential.kt`/`KeyCredentialAuthStep.kt`
  **[verified: grep]**), and the design's secret registry is header-only (§7.5), so a query-placed key
  is neither stripped by the secret check nor named in the registry that drives redaction (→ C12, D34).
- **Open points.** D33, D34.

### #537 — P2 — Built-in Logging plugin (design §7.3, §8)
- **Deliverables.** "Innermost slot: logs plus one child span per attempt. The runtime opens one span
  for the whole call when a tracer is configured; `operationName` reaches tracing"; body observers
  "record bytes as the caller reads them"; preview "opt-in at BODY level, only for bodies of known,
  bounded size; never for `text/event-stream` or unknown length (fixes today's SSE stall)"; superseded
  previews logged before close; "Per-call level via a `Logging.LEVEL` attribute"; "Absent, or NONE
  without a tracer: no step, no body wrapping, no span"; "No metrics". Related #448, #468.
- **Changes on main.** Replaces `DefaultInstrumentationStep`, `DefaultAsyncInstrumentationStep`,
  `InstrumentationEmitter`, `HttpInstrumentationOptions` (holds `tracer` and `meter` today **[read]**),
  `BodyPreview`. Fold-ins #341, #343. #453's request-side point ("As soon as body logging wraps the body
  in `LoggableRequestBody` … the fast path is lost"; fix: preview replayable bodies without wrapping) is
  this slot's mechanism though #552 maps it to #531 (C3). #365 (`HttpTracer`/`HttpTracerFactory` never
  called) is an owner call this slot meets.
- **Deps.** Explicit: #531, #532. Implied: #527 (`AttributeKey`), #543 (operationName/events).
- **Beyond / against.** No builder API configures a tracer at the runtime level (design §6.1 lists
  none), yet "The runtime opens one span for the whole call when a tracer is configured" (→ D27). Spec
  §6.6 ("Response-body logging (drain-once, two regimes)") and OBS-36/OBS-37 change.
- **Open points.** D27, D38.

### #538 — P2 — Idempotency, UserAgent, SetDate, ThrowOnHttpError (design §8)
- **Deliverables.** Idempotency "CALL `onRequest`; stamps the key once per call …; respects an existing
  header; configurable header and methods"; UserAgent "today's `ClientIdentityStep` behaviour"; SetDate
  "ATTEMPT `onRequest`; fresh `Date` per attempt"; ThrowOnHttpError "CALL `onResponse`; typed exceptions
  carrying buffered bodies". Makes `IdempotencyKeyStep`/`ClientIdentityStep` usable (#472).
- **Changes on main.** Ports `IdempotencyKeyStep` (header default `Idempotency-Key`, methods
  POST/PUT/PATCH, `keyStrategy: () -> String`, `respectExisting` **[read]**), `ClientIdentityStep`
  (`Mode.Append/Replace`), `SetDateStep` (+#379), `ThrowOnHttpErrorStep`/`AsyncThrowOnHttpErrorStep`/
  `ThrowOnHttpErrorRecovery`.
- **Deps.** Explicit: #530. Implied: #531 (buffered bodies, abnormal-exit closing), clock (#527/#528),
  #535 consumes Idempotency's header.
- **Beyond / against.** "respects an existing header; configurable header and methods" goes beyond
  design §8's text but matches today's step — not a contradiction. `keyStrategy: () -> String` is a
  Kotlin function type, which §10.3 bans in SPI signatures → a named SAM is needed. `HttpException` is a
  `RuntimeException` (`HttpException.kt:69` **[read]**), thrown from an `onResponse` hook declared
  `@Throws(IOException)`; `FailureHandler` takes `IOException`, so CALL `onFailure` handlers never see it
  (→ C23, D50).
- **Open points.** D21, D50.

### #539 — P3 — Move paginators to Sender (design §6.1)
- **Deliverables.** "`Paginator` and `AsyncPaginator` take a `Sender` instead of an `HttpClient`";
  "Per-call options are threaded through; `AsyncPaginator` uses `sendAsync` with an explicit executor."
- **Changes on main.** `pagination/*`; fold-ins #406, #414. Spec §12.9 (async paging) changes.
- **Deps.** Explicit: #527, #528.
- **Beyond / against.** Non-goal guard: "pagination engine changes beyond taking a `Sender` (#461,
  #462)". Trust of cross-origin next links (§1 #532 (b); D23).
- **Open points.** D23.

### #540 — P3 — Async adapters over sendAsync; delete sdk-async-virtualthreads (design §10.1)
- **Deliverables.** Coroutines: "`suspend fun Sender.send(...)` awaits `sendAsync`, cancels on `Job`
  cancellation, closes a response that arrives after cancellation; `Sender.events(request):
  Flow<ServerSentEvent>`; executor defaults to the pipeline's, else `Dispatchers.IO.asExecutor()`".
  Reactor: `Mono<Response>`, pull-based `Flux<ServerSentEvent>` ("`Flux.generate`, one read per
  request"), dispose aborts, subscriber `Context` through propagators, default `boundedElastic()`;
  fixes #324. Netty: "`Future` adapter over `sendAsync` with bidirectional cancellation". Delete
  `sdk-async-virtualthreads`. Settles #459.
- **Changes on main.** All four adapter modules; today's public API: `Coroutines.execute/send/
  asAsyncCoroutines/completableFutureOf`, `ReactorAdapters.executeMono/sendMono/toFlux/
  readServerSentEventsAsFlux`, `NettyAdapters.executeNetty/sendNetty(…, EventExecutor)`,
  `VirtualThreadAdapters.asAsyncVirtualThreads` **[read: api dumps]**. Module deletion also edits
  `settings.gradle.kts`, the root Kover list, CLAUDE.md (module table, Java-21 and detekt-skip
  exceptions), README.
- **Deps.** Explicit: #528, #533. Implied: #549 (the Flow/Flux SSE adapters are "built on" the push
  parser per #549).
- **Beyond / against.** (a) **`suspend fun Sender.send(...)` is shadowed by the member
  `Sender.send(request, options)`** — Kotlin 2.4.0 warns "this extension is shadowed by a member"
  (fatal under `allWarningsAsErrors`) and a call inside a coroutine compiles to the blocking
  `invokeinterface Sender.send` **[verified: compiler probe]** (→ C13, D14). (b) "executor defaults to
  the pipeline's" — `Sender` exposes no executor (→ C16, D13). (c) Defaults to shared pools vs SEAM-18's
  surviving wording (→ C5). (d) Netty: today's adapter takes an `EventExecutor`; #533 rejects event-loop
  executors, so the engine executor must differ from the promise executor (§16 leaves the shape) (→ D48).
- **Open points.** D13, D14, D44, D48.

### #541 — P3 — Migrate sdk-example and sdk-shrink-test (design §14.3)
- **Deliverables.** `sdk-example` "on the plugin model (install Auth, Logging, Idempotency; show a
  derived pipeline and per-call options)"; `sdk-shrink-test` "so R8 keeps a sample third-party plugin and
  the plugin SPI working under shrinking; update consumer keep rules if needed".
- **Changes on main.** `sdk-example/src/main/kotlin/.../{ExampleApp,SimpleGetApp}.kt`,
  `sdk-shrink-test` (`ShrinkSurvivalApp.kt`, `src/r8/app-rules.pro`), maybe `META-INF/proguard/*.pro`.
  Fold-in #442.
- **Deps.** Explicit: #529, #534–#538. Implied: #546 (final bytecode shape of the SPI: default methods,
  no `$DefaultImpls`) so the shrink test guards the shape that ships.

### #542 — P4 — Delete the old runtime; new classes take their final names (design §12, §14.4)
- **Deliverables.** Delete list = design §12 minus the metric code (#545) and the virtual-threads
  module (#540); "Move the new runtime's classes to their final names and packages." **Done when:**
  "Build green with intentional `apiDump`; Kover ≥ 80%"; moot issues closed "with a link here: #218,
  #220, #222, #223, #235, #247. #228, #443 and #444 resolved." Settles #472.
- **Changes on main.** Old runtime ≈ 8,756 raw lines across `http/pipeline/**`, `pipeline/**`,
  `http/context/*`, `client/AsyncHttpClient.kt` (includes the steps that are ported, so not the design's
  "~4,400 … before additions") **[verified: wc -l at a204323]**; tests under those packages ≈ 14,764
  lines **[verified: find|wc]**.
- **Deps.** Explicit: #539, #540, #541, #529, #532.
- **Beyond / against.** The closing set is narrower than design §12's "Resolves or settles" list (#445,
  #446, #447, #459, #460, #467, #468, #469, #471, #472, #324) and #552 §2 (→ C21, D45).
- **Open points.** D7–D10, D45.

### #543 — P5 — Core events (design §9)
- **Deliverables.** `EventDefinition<T>` ("no sealed hierarchy"); `call.emit`, `call.isObserved`;
  `builder.eventSink(sink)`; the core definitions (CallStarted/Finished, AttemptStarted/Finished "around
  the transport, so auth replays are included", RetryScheduled, RedirectFollowed, AuthChallenged/
  CredentialRefreshed, SecretStripped, DeadlineExceeded/CallCancelled; optional OkHttp `EventListener`
  bridge); "Payloads never contain live bodies, raw secrets or unredacted URLs". **Done when:**
  "Unobserved events cost one field check (verified by the allocation gate)."
- **Deps.** Explicit: #528, #534, #535, #536, #532.
- **Beyond / against.** The Done-when's probe does not reach its claim: an allocation gate shows "no
  allocation", not "one field check" (C27). Sink multiplicity and per-definition interest unspecified
  (D25). Payload field lists left to the builder (§16).
- **Open points.** D25, D47.

### #544 — P5 — Monitor plugin (design §9)
- **Deliverables.** `dexpace.monitor`, opt-in, in `sdk-core`; `subscribe(definition, handler):
  Subscription` (`AutoCloseable`, copy-on-write); synchronous in-order delivery with call context;
  "optional async executor for heavy consumers (ordered per call only)"; throwing subscriber "caught and
  logged"; "Events raised on a thread while Monitor is delivering on that thread are dropped"; shared
  across derived pipelines.
- **Deps.** Explicit: #543. Implied: #533 (context restore during delivery).
- **Beyond / against.** Per-thread drop flag vs #527's "No per-thread call state anywhere" (C6).
  Async delivery is a §16 builder choice the issue lists as in scope ("optional") (→ D36).
- **Open points.** D25, D36.

### #545 — P5 — Move metrics out of the core into event subscribers (design §9)
- **Deliverables.** "Remove the counter and histogram code from the instrumentation steps"; "Document a
  subscriber recipe for metrics"; first-party metrics plugin "not required here". Related #468.
- **Changes on main.** In one PR the instrumentation steps are deleted outright (#542) and replaced
  by #537, so the issue's code target disappears; what remains is the fate of
  `instrumentation.metrics` (`Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`),
  `HttpInstrumentationOptions.meter`, #366's "metrics half", and OBS-31 ("The metrics SPI MUST expose a
  Meter …") / OBS-32 (#338) (→ C4, D37).
- **Deps.** Explicit: #544, #537.

### #546 — P6 — Stabilise the plugin SPI (design §10.3)
- **Deliverables.** "`-jvm-default` mode that emits real default methods without `$DefaultImpls`
  (verify the flag for Kotlin 2.4); removes today's 16 shims"; user-implemented types "only ever gain
  default methods"; SDK-implemented types final with internal constructors; "Java-first signature audit";
  "Document the binary-compatibility policy for the SPI; `apiDump`". Related #469.
- **Facts.** Kotlin 2.4.0's Gradle DSL has `JvmDefaultMode.NO_COMPATIBILITY` → compiler argument
  `-jvm-default=no-compatibility` **[verified: javap/strings on cached kotlin-gradle-plugin-api-2.4.0]**;
  the 2.4.0 compiler accepts it with `-jvm-target 1.8` and emits a real `default` method plus a static
  `of` on a `fun interface` **[verified: compiler probe]**. The 16 shims are all in `sdk-core.api`
  (other modules 0) **[verified: grep -c]**; two belong to types #542 deletes (`AsyncHttpClient`,
  `CallContext`), `HttpClient`'s changes shape, and the rest survive unless D33/D37/D38 delete them
  (`BearerTokenProvider`, `LongCounter`, `DoubleHistogram`, `HttpTracer`); `Serializer`, `Deserializer`,
  `IoProvider`, `Buffer`, `Tracer`, `OperationParams`, `ServerSentEventListener` … survive. No `jvm-default`/`freeCompilerArgs` setting exists in any build
  script today **[verified: grep]**.
- **Deps.** Explicit: #542. In one PR: apply first (D41).

### #547 — P6 — Publish sdk-plugin-testing (design §10.3)
- **Deliverables.** Published module; `HttpPluginContract` "JUnit 5 abstract class with about 20
  contract tests, run on blocking, executor, virtual-thread, coroutine and Reactor paths" (concurrency,
  cancellation during a wait, re-sends, context, derived-pipeline state, "no threads created", "every
  response closed", "no secret reaching an untrusted origin"); `PluginHarness` ("scripted transport and
  fake clock"). "Depends on … #457: the published kit makes its JDK and JUnit majors public API."
- **Deps.** Explicit: #546, #540. External: #457 (open; its body also asks for `api(...)` dependency
  scopes and a support-matrix doc). Implied: #532, #534, #535 (contract content), #543/#544 (none
  required).
- **Beyond / against.** The kit spans five runtimes in one Java-8 published module: coroutines and
  Reactor paths need those libraries on the kit's classpath; the virtual-thread path needs JDK 21 at
  runtime (→ D39, D40). `sdk-core`'s testFixtures (`FakeHttpClient`, `FixedClock`, `ManualScheduler`)
  overlap `PluginHarness`.

### #548 — Every phase — Rewrite the product spec and docs (design §11)
- **Deliverables.** Sections: §3.2–3.3 + SEAM-17/18 ("async needs a caller-supplied executor, never a
  shared default pool" survives), §4.5, §7, §8 (§8.2–8.3 deleted), §9.4–9.5 deleted, §10.2, §11, new
  sections (plugins and ordering; events), "Companion spec: instrumentation and async-adapter sections",
  `docs/pipelines.md`, `docs/architecture.md`, README package map.
- **Gaps [verified: spec headings at a204323].** Also changed by the redesign but not listed: §2 and
  SEAM-2 (enumerates an async transport seam), §6.2 (re-send gates), §6.5–6.6 (body logging regimes →
  #537), §9.1–9.3 (deadline, idempotency header, waits; RETRY-5/6/7/20/23/26/27), §10.1/10.3/10.4
  (REDIR-7/8/9/22, observability → events), §12.9 (async paging), §13.3/13.7 (push parser; Reactor
  backpressure #324), §15.5/15.8/15.9 (call span, metrics leave core — OBS-31/32, preview rules
  OBS-36/37), §16.4 (clock and async primitives), §17 (transport conformance: cancellation/timeout
  classification), §18 (async adapter contract incl. ASYNC-3/4/5, virtual threads, MDC §18.3), §19
  (XCUT-3, XCUT-6), Appendix B (checklist), Appendix C (index: CTX 20, PIPE 40, RECOV 34 IDs, plus
  touched RETRY 45/REDIR 28/AUTH 38/OBS 43/ASYNC 22/TRANSPORT 30/SEAM 30 rows **[verified:
  `grep -oE "^\| PREFIX-[0-9]+ " docs/product-spec.md | sort -u | wc -l`]**). #338's contradictions in
  touched sections (RETRY-27/20, RETRY-2/XCUT-6, PIPE-40/REDIR-6/22, OBS-32, §8.3) must be decided here.
  "Companion spec": no such file under `docs/` at `a204323` **[verified: ls docs; grep -i companion]**.
  Other files naming old symbols: CLAUDE.md, README, `docs/http.md`,
  `docs/http-body-logging-and-concurrency.md`, `docs/implementation-plan.md`, `docs/refs-comparison.md`,
  `docs/openai-java-deep-dive.md`, and six `.claude/skills` reference files **[verified: grep -l]**.
- **Open points.** D42, D43.

### #549 — P3 — Push-based SSE parser (design §12 hedge for #474)
- **Deliverables.** "fed bytes (`feed(chunk)` → events) instead of pulling"; "The existing blocking
  reader and the new `Flow` / `Flux` adapters are built on it"; a future non-blocking body source "without
  an API break". Fold-in #424 (`ByteArrayBuilder`). No "Blocked by".
- **Deps.** None explicit; #540 depends on it (implied).
- **Open points.** Public vs internal parser (D44).

### #552 — Tracking: refactoring existing code on main
- Section 1 lists 14 redesign issues that change code on main (#529, #534–#542, #545, #546, #548,
  #549); the rest add new code only. Section 2: 12 settled + 7 partly adopted earlier proposals and the
  redesign issue that does each. Section 3: 24 closed as moot, 10 trimmed, 2 kept open (#374, #442).
  Section 4: 10 fold-ins (#405, #412 before #535; #341, #343 → #537; #379 → #538; #394, #401 → #529;
  #406, #414 → #539; #424 → #549). Classified at `6564d6e` (= `a204323` for code).
- Implication for one PR: the PR closes or advances #524's 25 issues, the 12 settled + 7 partly
  adopted, the 10 fold-ins, and #442; #374 needs an explicit decision (D30).

---

## 2. Dependency graph and single-PR build order

### 2.1 Explicit "Blocked by" edges (as the issues state them; `A → B` = B is blocked by A)
```
525 → 526 → 527 → 528 → 530 → 531 → 532
                  527 → 529
          526 → 528        531 → 533 ← 528
531,532 → 534     531,533 → 535     531,532,533 → 536     531,532 → 537     530 → 538
527,528 → 539     528,533 → 540     529,534,535,536,537,538 → 541
539,540,541,529,532 → 542 → 546 → 547 ← 540
528,532,534,535,536 → 543 → 544 → 545 ← 537
548: none (every phase)   549: none
```

### 2.2 Implied edges (not stated; found by reading scopes)
| Needs | From | Why |
|---|---|---|
| #527 | #536 | `RequestOptions.security: SecurityRequirement?` |
| #527 | #533, #543 | `Call` carries the services and `emit`/`isObserved` |
| #528 | #530, #531 | the engine runs resolved registrations and slots |
| #528 (test) | #529, #535 | "no thread while waiting for headers or backing off" needs JDK `executeAsync` and Retry backoff |
| #528 (gate) | #525 | allocation gate |
| #528 ↔ #533 | — | both specify `ContextPropagator` capture/restore |
| #532 | #536 | `Authenticator.secretHeaders` feeds the registry |
| #532 (test) | #534 | "cross-origin redirect → stripped" |
| #533 | #534, #535, #537 | side pipeline = Redirect + Retry + Logging(HEADERS) |
| #535 | #538 | "the configured idempotency header" |
| #537 | #527 | `Logging.LEVEL` is an `AttributeKey` |
| #538 | #531 | buffered bodies, abnormal-exit closing |
| #540 | #549 | Flow/Flux SSE "built on" the push parser |
| #541 | #546 | shrink test should guard the shipped SPI bytecode |
| #547 | #457 (external), #532, #534, #535 | publication prerequisite; contract content |
| all built-ins | #543 | "raise X once events exist" |

### 2.3 Cycles (resolvable only inside one change)
- **{#527, #536}** type cycle — define `SecurityRequirement` (value type) with #527, the Auth slot with #536.
- **{#528, #530, #531}** engine ↔ model ↔ slots — one co-designed foundation slice.
- **{#532, #534}** — secret check first, Redirect second, the cross-origin test third.
- **{#533, #535}** (and #534, #537) — side-pipeline *mechanism* in #533; its composition from the
  real slots after #534/#535/#537.
- **#543 vs built-ins** — the issues order events after the built-ins ("once events exist"); in one PR
  define `EventDefinition`/`emit`/`isObserved`/`eventSink` first so each built-in emits as it is written.

### 2.4 Recommended single-PR build order (waves; ‖ = parallel)  **[rec]**
0. **Off-branch:** #526 spike on a throwaway branch; findings + proposed margin posted on #526 before
   the build (D6).
1. **Baseline slice:** #525 module + benchmarks written against `a204323`'s API + committed baseline
   + gate task; gate run on unmodified code (reproducibility probe) and with a planted allocation
   (reddening probe) (D1–D5).
2. **Build-wide shape:** #546's `-jvm-default=no-compatibility` (D41); final package decision applied (D7/D8).
3. **Foundation (one co-designed slice, reviewed before anything builds on it):** #527 (+
   `SecurityRequirement` value type, `DeadlineExceededException`) → #530 ‖ #528 → #531 (+
   `Response.buffered/peek`) → #532 → #533 mechanism; #543 core event API (definitions, `emit`,
   `isObserved`, sink). ‖ #529 (needs only #527's `Call`/`HttpClient` v2). ‖ #549 (independent).
4. **Built-ins (parallel):** #534 ‖ #535 (+#405, #412) ‖ #536 ‖ #537 (+#341, #343, #453 logging part)
   ‖ #538 (+#379); then wire the side pipeline (#533) and the #532/#528 cross-cutting tests.
5. **Events consumers:** #544 ‖ #545 (metrics fate + recipe).
6. **Consumers (parallel):** #539 (+#406, #414) ‖ #540 (after #549) ‖ #541 (+#442).
7. **Delete + finalize:** #542 (delete old, move any staged names); #547 (kit; publication per D39);
   #548 finalized (sections written per wave); one `apiDump`; Kover; final allocation gate on the new
   code; CLAUDE.md/README/skills per D43.

### 2.5 What changes because everything lands in one PR
- **"`main` never loses sync or async support between phases" (design §14) becomes vacuous**: only the
  final tree lands (squash merge). What survives of "build alongside": the old suites stay runnable as a
  differential oracle until #542, and each slice compiles and is reviewable (planning skill:
  `review-each-slice-as-it-lands`).
- **Final names immediately.** Non-colliding new types (`Call`, `Chain`, `Sender`, `Position`, `Order`,
  `HttpPlugin`, handlers, `Interceptor`, `Authenticator`, `SecurityRequirement`, `AttributeKey`,
  `ContextPropagator`, events, built-in plugins) can take final names *and* final packages from the
  first commit. True collisions at `a204323`: `HttpPipeline`, `HttpPipelineBuilder`
  (`http.pipeline`), `HttpClient` (`client`), `RequestOptions` (`http.request`), and `ResponseHandler`
  reuse. `HttpClient` and `RequestOptions` can evolve in place (add `execute(request, call)` as a
  default, add fields; flip the abstract method and drop `tags` at #542). `HttpPipeline`/
  `HttpPipelineBuilder` collide only if the final package is `http.pipeline` (D7/D8).
- **Copy vs move.** "Backoff and `Retry-After` math are copied (not moved)" (§14.1, #535) existed to keep
  old code compiling between PRs; in one PR move it once and apply #405/#412 to the single copy (D10).
- **Transports "alongside the old SPI"** (#529) is optional; keep the old `execute(request, options)`
  only while old consumers compile.
- **`apiDump`, Kover, spec** happen once on the final state; intermediate `apiDump`s are churn. Confirm
  `apiCheck` reddens on a deliberate change before trusting the final dump (CLAUDE.md "A regeneration
  that changes nothing…").
- **Intermediate states that must compile (if each slice is pushed/reviewed):** waves 1, 3, 4, 6 each
  compile with old + new side by side; the deletion wave (7) is the only one that breaks old tests, by
  deleting them.
- **The "today's" baseline** can only be measured before the branch modifies the runtime (D1).
- **Bookkeeping**: closing/moot comments and tracker state for 25 + 19 + 11 issues happen at PR time
  (D45); one breaking-change PR title (D46).

---

## 3. Conflicts (issue ↔ issue, issue ↔ design, issue/design ↔ repo rules or spec)

| # | Conflict | Sides (quoted) |
|---|---|---|
| C1 | Context capture owned twice | #528 "Context: captured once on `sendAsync` through `ContextPropagator`s" vs #533 "`ContextPropagator` SPI with MDC and the SDK trace context built in" |
| C2 | Response helpers assumed to exist | design §6.2 "Response helpers stay on `Response`: `buffered(maxBytes)` … `peek(maxBytes)`" vs `a204323`: neither exists **[verified]**; no issue owns them |
| C3 | #453 mapped to the wrong mechanism | #552 maps "#453 … the file fast path survives logging" to #531; #531's "requests are not wrapped" is about re-sends; the wrap #453 describes is `LoggableRequestBody` in logging (#537) |
| C4 | Metric removal has three owners | #545 "Remove the counter and histogram code from the instrumentation steps" vs #542 deletes those steps vs #537 "No metrics"; leftover `instrumentation.metrics` and OBS-31 unowned |
| C5 | SEAM-18 wording vs adapter defaults | #548/design §11 "async needs a caller-supplied executor, never a shared default pool" vs #540/design §10.1 defaults `Dispatchers.IO.asExecutor()` / `Schedulers.boundedElastic()` (shared pools) |
| C6 | Per-thread state | #527 "No per-thread call state anywhere" (design §7.4 "No per-thread 'current call' state exists anywhere") vs #544/design §9 per-thread "delivering on that thread" drop flag |
| C7 | Retry-safety rule | #535 "method is idempotent, or the body is replayable, or … idempotency header" vs design §8 "by method or by replayable body, and … idempotency header counts as idempotent" vs RETRY-5 "iff … no body AND idempotent, OR … body AND replayable"; RETRY-7 "a bare non-idempotent POST" gets one attempt |
| C8 | Blocked-by cycles | #527↔#536 (`security`), #532 test ↔ #534, #533 side pipeline ↔ #535, #528 test needs #529/#535 (§2.3) |
| C9 | Event order inverted | #543 blocked by #534–#536 vs those issues "Raise … once events exist" |
| C10 | Benchmark scenarios vs code | #525 "the standard pipeline (redirect + retry)" vs `HttpPipeline.standard` = redirect + retry + instrumentation; #525 "`HttpPipeline.of`" (empty) vs design "Redirect and Retry are installed by default" — design rule 1's empty pipeline needs `remove(...)` or `Sender.of` |
| C11 | CI shape | #525 "A CI job" + "runs on PRs that touch `sdk-core` or the transports" vs CLAUDE.md "one `build` job … add a check to that job" |
| C12 | API-key placement vs secret model | #536 "API key (header, query or cookie)" vs design §7.5 header-only secret registry and today's header-only `KeyCredential` |
| C13 | Coroutines extension name | #540/design §10.1 "`suspend fun Sender.send(...)`" vs #527 member `Sender.send(request, options)`: shadowed **[verified]** |
| C14 | `sendAsync` signatures | design §6.1 `HttpPipeline.sendAsync(…, executor: Executor? = null)` + `Sender.sendAsync(…, executor: Executor)` with `HttpPipeline : Sender` → "accidental override: … same JVM signature" **[verified]** |
| C15 | `Order` API | design §6.2 companion `@JvmStatic before/after` + instance `before/after` → "platform declaration clash" **[verified]** |
| C16 | Adapter executor default | #540 "executor defaults to the pipeline's" vs #527 `Sender` (no executor accessor) |
| C17 | Count of MDC copies | #533 "the four adapters' hand-written `MdcSnapshot` copies" vs main: Netty, Reactor, virtual-threads + `DefaultAsyncInstrumentationStep` use `MdcSnapshot`; coroutines uses `MDCContext` **[verified]** |
| C18 | Support matrix | design §14.0 "Settle the support matrix (#457)" in P0 and #524 "Prerequisite: #457" vs no P0 issue owning it; #457 open and wider (BOM, scopes) |
| C19 | `-jvm-default` timing | #546 blocked by #542 vs #541 (shrink-test the SPI) and #547 (publish the SPI) needing the final bytecode shape |
| C20 | Spec coverage | #548's section list vs the sections the redesign changes (§1 #548 gaps) |
| C21 | Closing set | #542 "#218 … #247 [moot]. #228, #443 and #444 resolved" vs design §12 (adds #445–#447, #459, #460, #467–#469, #471, #472, #324) vs #552 §2 table |
| C22 | Cross-origin credential stripping | #534 "Cross-origin handling comes from trusted origins and the secret check" vs REDIR-9 (strip `Cookie`/`Proxy-Authorization` cross-origin, regardless of trust) |
| C23 | Hook exception types | #538 ThrowOnHttpError throws `HttpException` (`RuntimeException`) from `ResponseHandlerHook` (`@Throws(IOException)`) vs `FailureHandler.onFailure(error: IOException, …)` |
| C24 | Tracer location | #537/design §8 "The runtime … opens one span for the whole call when a tracer is configured" vs design §6.1 builder (no tracer API) and today's `HttpInstrumentationOptions.tracer` |
| C25 | "Companion spec" | design §11/#548 "Companion spec: instrumentation and async-adapter sections" vs no such file in `docs/` |
| C26 | Spec IDs that must move | OBS-31 "The metrics SPI MUST expose a Meter" vs design "Metrics … leave the core"; SEAM-2 enumerates "synchronous transport, asynchronous transport" vs one seam |
| C27 | Probe vs claim | #543 "Unobserved events cost one field check (verified by the allocation gate)" — the gate measures bytes, not field checks |

---

## 4. Risks the issues name (and ones they imply)

- **#525.** (a) Baseline "for **today's** pipeline before anything changes" inside a branch that deletes
  today's pipeline: the baseline source exists only on the branch's early commits after squash (`refs/
  pull/N/head` keeps them). (b) `gc.alloc.rate.norm` depends on JVM vendor/version/JIT (escape analysis);
  CI runs Corretto 21 (`ci.yml` **[read]**); a baseline made on another JVM can fail or pass spuriously.
  (c) CI `Build` step `timeout-minutes: 10`. (d) A gate that "passes" because it never measures the new
  code (wrong scenario mapping) — needs a planted-allocation probe.
- **#526.** Named: continuation per `suspend` frame may exceed the margin → hand-written state machine;
  hook ergonomics in Java; no-thread claim. Implied: the decision rule changes the engine's structure,
  so building #527–#538 before the spike's answer risks rework.
- **#527.** `timeout` meaning change ("per attempt → whole call to headers", design §15) is silent for
  callers; `tags` removal; `HttpPipeline` no longer an `HttpClient` (#447).
- **#528.** Interrupting "threads running blocking code" can leave a stale interrupt on a pooled thread
  (ASYNC-4 requires ordered interrupt delivery); park/unpark handoff races; restoring context on every
  user-code invocation costs allocations on the async path; cancellation "in every phase" is a large
  matrix.
- **#529.** (R-529a) OkHttp has no time-to-headers timeout: its call timeout spans the body (today's KDoc says
  so), so "bound time to response headers by `call.remaining()`" while "body reads keep the transport's
  own idle timeouts" needs a watchdog that is disarmed at headers. (R-529b) Classifying by `Call` flags before
  `IOException` mapping touches #394's catch chain. (R-529c) 162 SAM literals to migrate.
- **#530.** Plugin-supplied code at `build()` (install, requires) runs per derived pipeline; validation
  must report all problems at once (aggregation), and `describe()` must be deterministic.
- **#531.** "late responses from cancelled work" — closing on arrival requires every async completion path
  to know whether the call is still live.
- **#532.** Security (#228, critical): trust leaks via `asTransport()`, paginator next links, side
  pipeline, plugin `trustOrigin` (D23–D26).
- **#533.** (a) MDC propagator in core loads `org.slf4j.MDC` (compile-only); #457 already reports that
  `ClientLogger` makes SLF4J a de-facto runtime dependency, so this adds no new failure mode but widens it.
  (R-533b) Virtual-thread coverage requires JDK 21 test execution. (c) Event-loop detection without Reactor/
  Netty types.
- **#535.** Named (design §15): test migration volume (`RetryStepTest` 2,232 + `DefaultAsyncRetryStepTest`
  753 lines). Behaviour change: idempotency-keyed POSTs become retryable (RETRY-6/7 amendment).
- **#536.** Single-flight refresh-ahead token cache with detached fetches and per-waiter deadlines is the
  most concurrency-heavy built-in; `authenticateAsync` must never block.
- **#537.** Removing read-ahead changes OBS-36/37 behaviour; superseded-response previews must be
  logged before close (ordering with #531).
- **#540.** Behaviour change (design §15): "OkHttp's 5-per-host async limit no longer applies"; adapter
  API rename is breaking; Reactor `Context` → ThreadLocal mapping needs a propagator bridge.
- **#541.** R8 + interface default/static methods: shrink test must exercise a third-party plugin through
  the SPI after `-jvm-default=no-compatibility`.
- **#542.** Kover aggregate ≥ 80% after deleting ~14.8k test lines and their code; `apiCheck` dump size.
- **#543/#544.** Re-entrancy drop flag can silently drop legitimate events raised on the delivering
  thread; "one field check" when unobserved.
- **#545.** "metrics require a subscriber" (design §15) — silent loss of metrics for existing users.
- **#546.** Binary break for Kotlin callers compiled against `$DefaultImpls` of surviving interfaces
  (pre-1.0, allowed).
- **#547.** Publishing fixes JDK/JUnit majors as public API before #457.
- **Design §15, general.** "Hooks adoption" (if most plugins need interceptors, non-blocking rarely
  applies); "Behaviour changes users will notice" list.

---

## 5. Decisions the single-PR design must make

Each: options → **[rec]** with the reason, grounded in design §2 goals (G1–G8) / anti-goals (A1–A5) / §3.

**Baseline, gate, spike**
- **D1. Where "today's" baseline comes from.** (a) Land #525 as a separate PR first (violates the
  one-PR brief); (b) first branch slice adds `sdk-benchmarks` against `a204323`'s API, records numbers +
  revision + JVM + command in a committed baseline file, later slices port the benchmark sources to the
  new API under the same scenario IDs; (c) measure out-of-tree, commit only numbers. **[rec] (b)**; record
  the benchmark commit SHA so the baseline is reproducible from the PR ref; run the gate on the
  unmodified runtime first (must pass against its own baseline) and with a planted per-call allocation
  (must fail). Satisfies G5 and CLAUDE.md "Break what a test claims to catch".
- **D2. Scenario equivalence map (today → new).** Must be a table, one row per scenario: bare transport →
  bare; `HttpPipeline.of` → pipeline with Redirect and Retry removed (and `Sender.of`); standard →
  **name both** today's `standard` (redirect + retry + instrumentation NONE) and redirect + retry only;
  `+ KeyCredentialAuthStep` → Auth + header API key; instrumentation NONE/HEADERS → Logging absent /
  NONE / HEADERS; async `toAsync(executor)` → `sendAsync(executor)` (optionally also native
  `AsyncHttpPipeline`). **[rec]** this map, plus design §10.2's "empty pipeline adds zero allocations over
  the bare transport" as an exact-zero row.
- **D3. CI wiring.** (a) Gate task under `check`; (b) a step in the existing `build` job; path-filtered or
  always. **[rec]** a dedicated Gradle task run as a separate step of the one `build` job, always on (no
  path filter, CLAUDE.md single-job rule), runnable locally; keep it out of `check` so `./gradlew build`
  stays fast; give the step its own timeout and measure the job stays under budget.
- **D4. JVM for the gate.** **[rec]** pin the benchmark launcher to the JVM CI uses (Corretto 21 via
  toolchain vendor+version) and record it in the baseline file; allocation is JVM-specific.
- **D5. Margin.** Options: absolute bytes/call per scenario, or object count. **[rec]** absolute bytes per
  scenario = baseline + the #526-proposed constant (design §15 "a handful of extra small objects"), exact
  zero for the empty pipeline; latency reported only.
- **D6. Spike placement.** (a) Throwaway branch before the PR, findings on #526; (b) first iteration of
  the PR's engine treated as the spike. **[rec] (a)**: #526 says "discarded, not merged", and its
  answer can switch the engine to a hand-written state machine (§15), which reshapes #528 before
  #530–#538 build on it.

**Names, packages, build sequence**
- **D7. Final packages (§16).** (a) Runtime in `org.dexpace.sdk.core.http.pipeline` (keeps
  `HttpPipeline`'s FQN; #470's proposal), built-ins in a sub-package; (b) reuse
  `org.dexpace.sdk.core.pipeline` after the recovery layer goes; (c) a new name. **[rec] (a)**: fewer
  import changes for users, ends the `pipeline` vs `http.pipeline` clash (#470) by deletion.
- **D8. Handling name collisions during the build.** (a) Stage new code in a temporary package, move at
  the end (#542 literally); (b) move the *old* `http.pipeline` package aside in one mechanical commit, build
  new code at final names; (c) replace in place (long non-compiling stretch). **[rec] (b)** for
  `HttpPipeline`/`HttpPipelineBuilder`, in-place evolution for `HttpClient` and `RequestOptions`: the
  reviewed new code never gets renamed; churn lands on code that is deleted anyway.
- **D9. Intermediate-state rule.** **[rec]** every pushed slice compiles and passes its tests (old suites
  as oracle until #542); `apiDump`, Kover, spec finalised once at the end.
- **D10. Retry math.** **[rec]** move (not copy) once, applying #405 and #412 to the single copy.
- **D11. `HttpClient` SAM.** (a) Design: abstract `execute(request, call)`, default `execute(request)`;
  (b) keep `execute(request)` abstract. **[rec] (a)** (design, #458): the transport must see `Call` (G4);
  accept migrating 162 SAM literals.
- **D12. `sendAsync` signatures (C14).** (a) `HttpPipeline` overloads `sendAsync(request)`,
  `sendAsync(request, options)` (builder executor or `IllegalStateException`) and overrides
  `sendAsync(request, options, executor: Executor)`; (b) make `Sender.sendAsync`'s executor nullable.
  **[rec] (a)**: compiles, keeps SEAM-18's fail-fast, Java-first overloads.
- **D13. How adapters find the pipeline's executor (C16).** (a) `Sender` gains a default method
  `executor(): Executor? = null`, `HttpPipeline` overrides; (b) adapters special-case `HttpPipeline`;
  (c) adapters ignore the pipeline's executor. **[rec] (a)**: additive default method (§10.3 rule),
  honours design §10.1.
- **D14. Coroutines function name (C13).** Options: `sendAwait`, `awaitSend`, `sendSuspending`.
  **[rec]** `sendAwait(request, options)` (no shadowing; sits beside `send`/`sendAsync`; mirrors `await()`);
  keep `events(request)`.
- **D15. `Order` API (C15).** (a) Static `Order.before/after` + instance `andBefore/andAfter`; (b) drop
  statics, chain from `Order.NONE`; (c) drop `@JvmStatic` (Java sees `Order.Companion`). **[rec] (a)**:
  compiles, Java-first (§10.3), reads `Order.before("a").andAfter("b")`.
- **D16. Hook interface names.** Design `ResponseHandlerHook` exists only to dodge `ResponseHandler<T>`.
  **[rec]** `RequestHook` / `ResponseHook` / `FailureHook` + `Interceptor` (symmetric, no collision); decide
  once (§16 lets the builder).
- **D17. `HttpPipeline.of` / `standard`.** **[rec]** delete both (pre-1.0): `builder(t).build()` now *is*
  the standard pipeline; `Sender.of(t)` is the bare one. Keeping `of` with "no plugins" semantics would
  contradict the builder default.
- **D18. `Call.NONE` scope.** **[rec]** used only by sync `send` on an empty pipeline and
  `HttpClient.execute(request)`; `sendAsync` always allocates a real `Call` (its future must abort the
  transport, §7.4). Members on `NONE`: `onAbort` no-op, `isCancelled=false`, `remaining()=null`, `emit`
  no-op, `send`/`sideSender` → `IllegalStateException` (no side pipeline), `fork` inline.
- **D19. `attempt` / `hop` / budgets** (one-result wording). **[rec]** `hop` = number of redirects
  followed so far (0-based); `attempt` = 1-based retry attempt within the current hop (Retry sits inside
  Redirect, so the budget is per hop as today); an auth replay does not advance `attempt`;
  `AttemptStarted` events fire per transport send with a replay flag; `attemptTimeout` covers one retry
  attempt including its auth replay; `call.remaining()` = min(call deadline, attempt deadline).
- **D20. Retry-safety rule (C7).** **[rec]** re-sendable iff (body is null or replayable) AND (body is
  non-null [today's RETRY-5 path] OR method ∈ {GET, HEAD, OPTIONS, PUT, DELETE} OR the request carries the
  idempotency header); amend RETRY-5/6/7 in the same PR. Keeps today's semantics except the deliberate
  idempotency-key extension; never claims a non-replayable body is re-sendable.
- **D21. Where Retry learns the idempotency header.** (a) Retry option `idempotencyHeader` (default
  `Idempotency-Key`); (b) read from an installed Idempotency plugin; (c) both. **[rec] (a)**, with the
  Idempotency plugin defaulting to the same constant and `describe()` flagging a mismatch: no cross-plugin
  coupling, and an app-set key also counts.
- **D22. Redirect vs secret check (C22).** **[rec]** Redirect keeps REDIR-7 (strip `Authorization` every
  hop; Auth re-applies) and REDIR-10; REDIR-9's cross-origin `Cookie`/`Proxy-Authorization` stripping
  moves to the secret check, so `trustOrigin` hosts keep cookies; amend REDIR-9 and resolve PIPE-40 vs
  REDIR-6/22 (#338) in favour of REDIR (the code follows it).
- **D23. Trust for nested and paginated sends.** (a) `asTransport()` inherits the outer `Call`'s trusted
  set instead of trusting the request it receives; (b) paginators refuse, or send unauthenticated,
  cross-origin `next` links. **[rec] (a)** in this PR (it is the new runtime's own mechanism, A1);
  for (b), probe first and file a separate issue if confirmed (pagination changes beyond `Sender` are a
  non-goal).
- **D24. What a plugin's `install()` may call.** **[rec]** `trustOrigin`, `executor`, `scheduler`,
  `clock`, `propagate`, `defaults` are application-only (throw `IllegalStateException` while a plugin's
  `install()` runs); `secretHeader` (only narrows) and handler registration allowed; `eventSink` per D25.
  Reason: A1 — a third-party plugin must not widen trust.
- **D25. Event sink shape.** **[rec]** `EventSink` with `observes(definition): Boolean` and
  `accept(definition, payload, call)`; the builder keeps a list (Monitor plus any other) composed at
  `build()` into one sink with a precomputed observed set, so `isObserved` stays one check (G5, G8).
- **D26. Side pipeline contents.** **[rec]** Redirect + Retry + Logging(HEADERS) + the secret check
  (a runtime step, not a slot); trusted origin = the side request's own origin.
- **D27. Tracer configuration (C24).** (a) Logging plugin option, runtime reads it; (b) builder
  `tracer(...)`. **[rec] (a)**: preserves "Logging absent … no span" (§10.2 rule 4) and today's location
  (`HttpInstrumentationOptions.tracer`); the runtime opens the call span only when Logging carries a tracer.
- **D28. `DeadlineExceededException` and cancellation exceptions.** **[rec]** new
  `DeadlineExceededException : IOException` (not a timeout subclass, so generic RETRY-2 walkers do not
  call it retryable) next to `NetworkException`; sync interrupt → `InterruptedIOException` (convention);
  async future cancel → `CancellationException`. #449 stays out of scope.
- **D29. `Response.buffered` / `peek` owner (C2).** **[rec]** #531 (its re-send rule needs `buffered`),
  reused by #537 (preview) and #538 (error bodies, replacing internal `bufferErrorBody`).
- **D30. Propagators.** **[rec]** built-in MDC propagator in core (reuses `MdcSnapshot`'s logic, fixing
  #374's duplication; `MdcSnapshot` becomes internal or is deleted since its users go); "SDK trace
  context" = the active `Span` from the configured tracer — ship only if a tracer API for "current span"
  exists, else drop "built in" for trace and document it.
- **D31. Event-loop executor rejection.** **[rec]** core check on first task: reject if the running thread
  implements an interface named `reactor.core.scheduler.NonBlocking` or the executor is an instance of a
  class named `io.netty.util.concurrent.EventExecutorGroup` (class-name checks keep §3's zero-dependency
  rule); adapters additionally never pass their event loop as the engine executor.
- **D32. `describe()` "transport is non-blocking".** **[rec]** reflection at `build()` on whether the
  transport class declares `executeAsync` (works with real default methods); no new SPI member.
- **D33. Auth families.** **[rec]** delete the `AuthDescriptor` ladder (#460 "instead of"; no consumers
  outside `auth`); leave `ChallengeHandler`/Digest untouched (#464 undecided); `BearerTokenProvider`
  becomes the fetch SPI behind the token credential or is replaced — decide with #463's scope-keyed
  `TokenCredential`.
- **D34. API-key placement (C12).** (a) Header + cookie only; (b) add query, extending the secret
  registry to query parameter names (stripped for untrusted origins, redacted in URLs). **[rec] (a)** in
  this PR, query on a follow-up with (b): A1 and §7.5's header-only registry; today is header-only.
- **D35. `requiresSdk`.** **[rec]** SemVer 2.0 precedence (pre-release lower than release), compared with
  `SdkInfo`'s runtime version; malformed → `build()` error.
- **D36. Monitor async delivery (§16).** **[rec]** omit in the first cut; additive later.
- **D37. Metrics in core (C4, C26).** (a) Delete `instrumentation.metrics` and
  `HttpInstrumentationOptions.meter`, amend OBS-31/32; (b) keep the SPI for a future plugin. **[rec] (a)**:
  nothing in core emits metrics after #537; a Micrometer/OTel plugin uses its own types; #366's metrics
  half closes as moot.
- **D38. `HttpTracer`/`HttpTracerFactory` (#365, owner call).** **[rec]** Logging uses `Tracer`/`Span`
  directly; delete the never-called pair — needs the maintainer's call (#365 says "owner call").
- **D39. #547 publication vs #457 (C18).** (a) Settle #457's support-matrix part (JDK + JUnit majors
  for the kit) in this PR; (b) build the kit unpublished (omit `dexpace.published-module`), keep #547 open
  for publishing; (c) publish anyway. **[rec]** ask the maintainer; default (b): CLAUDE.md lets a module
  omit the plugin, and #524 lists #457 as a prerequisite.
- **D40. Kit runtime coverage.** **[rec]** Java-8 target; coroutines/Reactor as `compileOnly` with JUnit
  `Assumptions` on class presence; virtual threads via reflection, skipped below JDK 21; reuse
  `LeakDetector` for "every response closed"; decide whether `sdk-core` testFixtures move into the kit.
- **D41. `-jvm-default=no-compatibility` scope and timing.** **[rec]** root-wide for every Kotlin
  module, applied in the first slices (C19), so every new interface is built and tested in its shipped
  shape; one final `apiDump`.

**Spec, docs, bookkeeping**
- **D42. Spec rewrite scope.** **[rec]** #548's list plus the gaps in §1 #548; requirement IDs of removed
  behaviour are marked withdrawn ("replaced by …") rather than deleted, so issue citations stay resolvable;
  Appendix B and C updated with the body; #338 items in touched sections decided; "companion spec" read
  as product-spec §15 and §18.
- **D43. Other files.** **[rec]** in scope: CLAUDE.md (module table, packages, architecture layers,
  Java-21/detekt exceptions; scope `skills`), README, `docs/pipelines.md`, `docs/architecture.md`,
  `docs/http.md`, `docs/http-body-logging-and-concurrency.md`, the six `.claude/skills` references naming
  deleted symbols (via `java-sdk-curating-skills`); historical surveys (`implementation-plan.md`,
  `refs-comparison.md`, `openai-java-deep-dive.md`) untouched.
- **D44. SSE parser visibility.** **[rec]** public minimal push parser in `http.sse` (`feed(bytes, off,
  len)`, `endOfStream()`), because the Reactor and coroutines modules use it; blocking reader built on it.
- **D45. Closing set.** **[rec]** PR body closes the union of #542's list, design §12's list and #552 §2's
  settled column; partly adopted issues (#448, #453, #455, #458, #463, #464, #470) and #460 ("mostly") get
  comments naming what remains; #374 per D30.
- **D46. PR title.** **[rec]** `feat!:` with the break explained in the body (RequestOptions.timeout
  meaning, default Redirect/Retry, `HttpPipeline` no longer `HttpClient`, adapter renames, module
  deletion), ≤72 chars including ` (#N)`.
- **D47. Event-first ordering (C9).** **[rec]** build #543's core API in the foundation slice.
- **D48. Netty adapter shape (§16).** **[rec]** `sendNetty(request, options, promiseExecutor: EventExecutor)`
  plus an overload taking an engine `Executor` (default: the pipeline's, per D13): the event loop only
  completes the promise and never runs the engine (D31); cancel in either direction aborts the call.
- **D49. Defaults (§16).** `maxWait`, hop limit, preview size, token refresh-ahead window — **[rec]**
  carry today's values where they exist (`HttpRetryOptions`, `HttpRedirectOptions`, 8 KiB preview per
  OBS-36), and set `maxWait` from today's max delay; record each in the spec.
- **D50. Unchecked exceptions from user code (C23).** **[rec]** propagate unchanged, close every held
  response, skip `onFailure` handlers (typed `IOException`), never retry; document in the SPI.
- **D51. `HttpPipeline` public surface.** **[rec]** remove `httpClient` and `steps` (replaced by
  `describe()`; the pipeline owns nothing).
- **D52. `install()` timing.** **[rec]** `install(plugin)` records; `build()` runs `install()`s in
  `requires`-topological order, registration order as tie-break; a plugin's `install()` may not call
  `install()` (no auto-install, design §7.1).
- **D53. OkHttp time-to-headers bound (R-529a).** Options: per-call watchdog on a scheduler the transport
  owns (closed by `close()`), or OkHttp's call timeout cleared after headers if feasible. **[rec]** probe
  OkHttp 5.0's `call.timeout()` first; otherwise a single SDK-managed daemon timer per transport,
  released in `close()` and never created for BYO-client-only paths without a deadline.

Count: 53 decisions (D1–D53), 27 conflicts (C1–C27).

---

## Appendix — probes run (scratchpad only; nothing in the repo modified)

1. `diff` #524 comment vs committed design → header-only difference.
2. Kotlin 2.4.0 compiler (`kotlin-compiler-embeddable` from the Gradle cache, `K2JVMCompiler`):
   - `suspend fun Sender.send(request, options)` beside member `send(request, options)` → warning
     "this extension is shadowed by a member"; caller bytecode `invokeinterface probe/Sender.send`.
   - `HttpPipeline : Sender` with `sendAsync(…, executor: Executor? = null)` → error "accidental override:
     The following declarations have the same JVM signature".
   - `Order` companion `@JvmStatic before(vararg)` + instance `before(vararg)` → error "platform
     declaration clash".
   - `fun interface Sender` with default `sendAsync` + companion `@JvmStatic of`, `-jvm-target 1.8
     -jvm-default=no-compatibility` → compiles; `javap` shows `public default … sendAsync` and
     `public static … of`, no `$DefaultImpls`.
3. `JvmDefaultMode` in `kotlin-gradle-plugin-api-2.4.0`: `DISABLE`, `ENABLE`, `NO_COMPATIBILITY`
   (`no-compatibility`).
4. Counts at `a204323`: `grep -c DefaultImpls */api/*.api` (sdk-core 16, others 0);
   `grep -rnE 'HttpClient \{' --include=*.kt . | wc -l` (162); spec index IDs per prefix; old-runtime
   main lines (8,756) and test lines (14,764) via `wc -l`.
