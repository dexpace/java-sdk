# Requirement map: `docs/product-spec.md` vs the pipeline plugins redesign

Revision: `a204323` (= `origin/main`). Design: `docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md`
(added in `6564d6e`, written against `941cb74`). Issues read: #338, #524–#549, #552 (and #324, #448, #453, #460
for detail). Nothing in the repository was modified; one probe ran on an extracted copy (§6.3).

## 0. How to read this

Verdicts:

- **keep** — the redesign leaves the requirement's normative content intact (a wording touch such as "both stacks"
  is still `amend`).
- **amend** — the guarantee survives but its text names a deleted mechanism or changes meaning; a proposed text is
  given, derived from the design section cited.
- **delete** — the mechanism is removed by the design section cited; the successor (if any) is named.
- **contradiction** — the design's text and the requirement cannot both hold, and the design neither cites the
  requirement nor lists its section in design §11. These need an explicit amendment the design did not plan, and
  some need a decision (§2 lists them grouped by mechanism).

Design §11's list of sections to rewrite: §3.2–3.3 + SEAM-17/18, §4.5, §7, §8 (§8.2–8.3 deleted), §9.4–9.5,
§10.2, §11, new "plugins and ordering" and "events", and "the companion spec's instrumentation and async-adapter
sections" (ambiguous: read here as spec §15 and §18, the generous reading). Every other section is "unlisted".

## 1. Spec structure and ID inventory (at `a204323`)

### 1.1 Sections (`grep -n '^#' docs/product-spec.md`)

| § | Title (subsections) | Lines |
|---|---|---|
| — | Front matter (status, audience, prefix legend l.9, scope l.11, non-goals) | 1–14 |
| 1 | Product Overview | 15–24 |
| 2 | Architectural Principles | 25–54 |
| 3 | Pluggable Seams and Extension Model: 3.1 byte-stream provider · 3.2 sync transport · 3.3 async transport and canonical pivot · 3.4 serde · 3.5 operation-input projection · 3.6 discovery · 3.7 resource ownership · 3.8 shared construction | 55–104 |
| 4 | Core HTTP Domain Model: 4.1 construction · 4.2 request/method · 4.3 status · 4.4 headers/media/protocol/query · 4.5 request options · 4.6 conditional requests | 105–159 |
| 5 | I/O Contracts: 5.1–5.6 | 160–210 |
| 6 | Request and Response Body Lifecycle: 6.1 production/replay · 6.2 three re-send gates · 6.3 single-use/close · 6.4 lazy parsed response · 6.5 request-body logging · 6.6 response-body logging · 6.7 error-body buffering | 211–259 |
| 7 | Execution Context Model: 7.1 promotion chain · 7.2 call key · 7.3 context store · 7.4 backstop · 7.5 instrumentation bundle | 260–292 |
| 8 | Execution Pipelines: 8.1 stage-based pipeline · 8.2 recovery-chain primitives · 8.3 choosing between layers | 293–352 |
| 9 | Retry and Resilience: 9.1 two axes · 9.2 backoff/pacing · 9.3 cancellation/timeout/wait · 9.4 budgets and two-stack reconciliation · 9.5 async trampoline and knobs | 353–388 |
| 10 | Redirect Handling: 10.1 codes · 10.2 credential hygiene · 10.3 resolution/loops/lifecycle · 10.4 predicates/observability | 389–416 |
| 11 | Authentication: 11.1 descriptor/resolver · 11.2 credentials · 11.3 challenges/handlers · 11.4 AUTH pillar step | 417–444 |
| 12 | Pagination: 12.1–12.10 | 445–530 |
| 13 | Server-Sent Events: 13.1–13.7 | 531–602 |
| 14 | Serialization: 14.1–14.9 | 603–681 |
| 15 | Instrumentation and Observability: 15.1–15.10 | 682–764 |
| 16 | Configuration: 16.1–16.6 | 765–826 |
| 17 | Transport Adapter Conformance: 17.1–17.5 | 827–877 |
| 18 | Async Runtime Adapter Contract: 18.1–18.6 | 878–923 |
| 19 | Cross-Cutting Invariants: 19.1–19.8 | 924–979 |
| 20 | Non-Functional Requirements: 20.1–20.7 | 980–1023 |
| A | Glossary | 1024–1103 |
| B | Conformance Test Checklist (B.1 PAGE … B.9 NFR; no PIPE/RECOV/CTX/RETRY/REDIR/AUTH checklist exists) | 1104–1198 |
| C | Consolidated Normative Requirement Index (hand-maintained; l.1203 claims "664 requirements across 19 subsystems") | 1199–1868 |

### 1.2 Prefix counts

Occurrences, the command the brief named:
`grep -oE '\b[A-Z]+-[0-9]+\b' docs/product-spec.md | sed 's/-[0-9]*//' | sort | uniq -c` →
ASYNC 70 · AUTH 84 · BODY 79 · CFG 116 · CTX 46 · HTTP 117 · IO 85 · ISO 10 · NFR 56 · OBS 142 · PAGE 107 ·
PIPE 86 · RECOV 58 · REDIR 66 · RETRY 108 · RFC 2 · SEAM 71 · SERDE 157 · SHA 6 · SSE 127 · TRANSPORT 92 ·
UTF 22 · XCUT 80. (`ISO`, `RFC`, `SHA`, `UTF` are `ISO-8859`, `SHA-256`, `UTF-8` etc., not requirements.)

Distinct IDs: `grep -oE '\b[A-Z]+-[0-9]+\b' docs/product-spec.md | sort -u | sed 's/-[0-9]*//' | sort | uniq -c` →
ASYNC 22 · AUTH 38 · BODY 37 · CFG 38 · CTX 20 · HTTP 53 · IO 42 · NFR 17 · OBS 43 · PAGE 36 · PIPE 40 ·
RECOV 34 · REDIR 28 · RETRY 45 · SEAM 30 · SERDE 46 · SSE 41 · TRANSPORT 30 · XCUT 24 (+ 6 non-requirement tokens:
`sort -u | wc -l` → 670).

Index rows: `grep -cE '^\| [A-Z]+-[0-9]+ \|' docs/product-spec.md` → **664**, 19 subsystems
(`… | awk -F'|' '{print $4}' | sort | uniq -c`). Every prefix's IDs run 1..max with no gap (max = distinct count
above). 30 IDs are defined only in the Appendix C index, never in body prose (comm of body vs index IDs):
BODY-6, BODY-7, IO-6, IO-32..35, **RECOV-17..34**, SEAM-15, SEAM-20, SEAM-22, SEAM-23, SEAM-28.

Free for new requirements (verified `grep -cE "\b$p-[0-9]+\b" docs/product-spec.md` → 0): prefixes `PLUG`, `CALL`,
`EVT`, `TRUST` (also `EVENT`, `MON`, `SEC`, `SIDE`, `OPT`). Continuations start at PIPE-41, AUTH-39, BODY-38,
RETRY-46, REDIR-29, OBS-44, SSE-42, TRANSPORT-31, ASYNC-23, XCUT-25, NFR-18, HTTP-54.

### 1.3 Scope of the table below

All IDs of SEAM (30), CTX (20), PIPE (40), RECOV (34), RETRY (45), REDIR (28), AUTH (38), TRANSPORT (30),
ASYNC (22), XCUT (24); plus every ID elsewhere that names a deleted concept (found with keyword greps over the
Appendix C rows for stage/step/pipeline/async/recovery/context/options/retry/redirect/auth/instrumentation/metric/
tracer/MDC/virtual/adapter/executor/timeout/bridge, then read): HTTP (6), BODY (22), PAGE (12), SSE (9), SERDE (2),
OBS (19), CFG (9), NFR (9). IDs not listed (IO-*, most HTTP/SERDE/PAGE/SSE/CFG) are untouched: **keep**.

## 2. Contradictions (the design conflicts with a requirement it neither cites nor lists in §11)

17 table rows, 7 mechanisms. Each quotes both sides.

### C1. An idempotency header makes a body-less non-idempotent request retry-safe

- **Design §8 (Retry row):** "retry-safety by method or by replayable body, and a request carrying the configured
  idempotency header counts as idempotent". #535: "Retry-safe when the method is idempotent, or the body is
  replayable, or the request carries the configured idempotency header."
- **XCUT-10 (§19.3):** "(a) a request WITHOUT a body is retry-safe only if its method is in the configured
  idempotent-method set — a body-less non-idempotent request such as a bare POST MUST NOT be retried, EVEN when the
  failure is a transport error that never reached the server … (Ensuring a re-sent body-bearing request on a
  non-idempotent method is safe — e.g. via an idempotency key — is the caller's responsibility.)"
- **RETRY-5 (§9.1):** "re-sendable iff it has no body AND its method is idempotent, OR it has a body AND that body
  is replayable". **RETRY-7:** "exactly one attempt … even when there is no body to physically re-send (a bare
  non-idempotent POST)". **BODY-5 (§6.2):** "only idempotent methods are retried when there is no body".
  Glossary "Retry-safety" (l.1088) says the same.
- Code agrees with the spec today (`DefaultRetryStep.kt:49-58`: "a body-less non-idempotent request … is NOT"
  retried; "making the re-sent request idempotent … via an idempotency key) is the caller's responsibility").
- Rows: BODY-5, RETRY-5, RETRY-7, XCUT-10. Resolution: amend all four (and the glossary) to add "or the request
  carries the Retry plugin's configured idempotency header"; state that only the method axis changes (a
  non-replayable body is still never re-sent). Consumer-visible: with `Idempotency` installed, a body-less POST
  becomes retryable.

### C2. A call-deadline expiry is terminal; the spec says every timeout is retryable

- **Design §6.2 (`Call` waits):** "timeout -> DeadlineExceededException, never retried". **§7.4:** "Retry, the
  waits and the transports check `Call` flags before classifying an error: a cancelled or deadline-aborted call is
  terminal and never retried, even if it surfaced as a plain `IOException` or `SocketException`"; "If no time is
  left before a send, `DeadlineExceededException` is thrown before sending"; transports "bound time to headers by
  `call.remaining()`". #529: "Classify cancellation and deadline aborts by `Call` flags **before** mapping
  `IOException`s, so they are never surfaced as retryable network errors."
- **XCUT-2 (§19.1):** "A read/response/connect TIMEOUT (a deadline elapsing) MUST be classified as a RETRYABLE
  transport failure". **XCUT-4 (§19.2):** the taxonomy has "exactly two top-level branches … A transport error MUST
  report itself always-retryable" (a pre-send `DeadlineExceededException` is neither a protocol error nor a
  retryable transport error). **TRANSPORT-4:** "A read/response timeout MUST be classified as a RETRYABLE
  transport failure (the canonical `NetworkException`)". **TRANSPORT-20:** any no-response failure incl.
  "connect/read timeout MUST surface as the SDK's canonical retryable transport-failure exception".
  **RETRY-4:** "socket read timeout … MUST be classified retryable unconditionally". **RETRY-24:** a read-timeout
  subtype of interrupted-I/O "remains a retryable condition". Glossary "Transport error" (l.1094) likewise.
- Rows: RETRY-4, RETRY-24, TRANSPORT-4, TRANSPORT-20, XCUT-2, XCUT-4. Resolution: split "timeout" into
  (a) an attempt-level/native timeout with call time left → retryable `NetworkException` (unchanged), and (b) the
  call deadline reached (a `Call` flag) → terminal `DeadlineExceededException`, never retried; add (b) as a third
  taxonomy branch or as a non-retryable I/O-family type in XCUT-4. **Decision needed** (the design leaves the
  exception model, #449, out of scope, yet introduces this type): whether an `attemptTimeout` expiry is retryable
  (the design does not say).

### C3. A `Retry-After` beyond the deadline: clamp-and-wait vs return the response

- **Design §7.4:** "Retry never waits past the deadline or its `maxWait`; if `Retry-After` exceeds either, it
  returns the response instead of waiting."
- **RETRY-20 (§9.2, unlisted):** "where a total-timeout deadline applies the hint MUST still be clamped against it
  (the recovery stack routes the hint through the calculator's deadline clamp …)".
- Row: RETRY-20. Resolution: amend RETRY-20 to the design's rule; this also settles #338's "RETRY-27 vs RETRY-20"
  row (RETRY-27 is deleted with the recovery stack). Computed backoff that exceeds the remaining time also needs a
  stated outcome (stop and surface the last outcome is the RETRY-27 reading; the design only says "never waits").

### C4. `cancel(false)` interrupts

- **Design §7.4:** "Any external completion of the returned future aborts the call: `cancel(true)`,
  `cancel(false)`, `orTimeout`, `completeExceptionally`", where aborting "interrupts any thread running blocking
  plugin or transport code".
- **ASYNC-3 (§18.2):** "cancel-without-interrupt cancels the logical operation without interrupting the worker (a
  blocking call that ignores interrupts then runs to completion in the background)". Also SEAM-17's example caveat
  ("an executor-bridged blocking client can only interrupt on an interrupting cancel"), ASYNC-7 (each adapter
  chooses interrupt vs non-interrupt mode), CFG-20 (interruptible-task future: `cancel(false)` does not interrupt),
  PIPE-33 (deleted).
- Row: ASYNC-3 (SEAM-17, ASYNC-7, CFG-20 marked amend). **Decision needed**: the design's rule is simpler and
  matches its "any completion aborts" intent; if kept, ASYNC-3 becomes "every cancellation of the returned future
  aborts the call, including interrupting blocking code", and ASYNC-4's pooled-thread-poisoning guard must be
  re-stated for the engine (the design is silent on it).

### C5. Response-body logging reads as the caller reads, not drain-ahead

- **Design §7.3:** "Body observers (logging, metrics) record bytes as the caller reads them. A bounded read-ahead
  preview is opt-in at BODY level and only for bodies of known, bounded size; never for `text/event-stream` or
  unknown length." (#537, adopting #448.)
- **BODY-22 (§6.6, unlisted):** "The response-logging wrapper MUST drain the delegate at most once, lazily, on
  first access … buffering up to a configurable byte cap". **BODY-23:** fits-cap → "serve every read as a fresh
  non-consuming view — fully repeatable". **BODY-24:** over-cap → replay prefix then live tail, "a second read in
  this regime MUST fail".
- Rows: BODY-22, BODY-23, BODY-24 (BODY-26/28/29 and OBS-36/37 amended to match). Resolution: rewrite §6.6 around
  an observer (#448's `ObservedResponseBody`), keep the bounded opt-in read-ahead as a sub-mode. Consumer-visible:
  `source()` returns the same source every time regardless of log level (#448); at BODY level a preview is logged
  when the caller finishes reading, not before the response is returned.

### C6. Trusted origins vs the "seed origin" credential-hygiene invariant

- **Design §7.5:** "Trusted origins = the origin of the request passed to `send()` plus `trustOrigin(...)`
  entries"; secrets are removed only from requests "whose origin is not trusted".
- **XCUT-17 (§19.7, unlisted):** "(b) on a cross-origin redirect (judged against the original seed origin, not the
  previous hop) additionally strip origin-scoped credentials (Cookie, Proxy-Authorization) and ensure the caller's
  credential is not re-applied to the foreign host".
- A redirect to a `trustOrigin`'d host is cross-origin under XCUT-17 (credential must not be re-applied, Cookie
  stripped) but trusted under the design (secret check keeps secrets; the Auth slot's "trusted-origin rules" would
  stamp). Also: a CALL handler that rewrites the host makes even the first attempt untrusted, while XCUT-17's seed
  is the request entering the redirect loop.
- Row: XCUT-17 (REDIR-8/9, AUTH-29 in listed §10.2/§11 are `amend`). Resolution: restate (b) as "judged against
  the trusted-origin set (TRUST-1)". **Decision needed**: whether Redirect itself still strips Cookie /
  Proxy-Authorization on an untrusted hop (REDIR-9 today) or leaves it to the secret check — design §8's Redirect
  row lists only "codes, method/body changes, hop limit, loop detection".

### C7. The published plugin test kit vs "core plus at most one third-party library"

- **Design §10.3:** `sdk-plugin-testing` (published) runs ~20 contract tests "on blocking, executor,
  virtual-thread, coroutine and Reactor paths" — i.e. JUnit 5 plus kotlinx-coroutines plus Reactor (directly or
  through the adapter modules).
- **NFR-2 (§20.1, SHOULD):** "Each optional capability … SHOULD be a separately installable unit depending on the
  core plus at most one third-party library". A SHOULD deviation "must be deliberate and documented" (front
  matter l.7); the design does not document one.
- Row: NFR-2. **Decision needed**: split the kit (core kit on JUnit only; coroutine/Reactor paths in per-adapter
  kits), or record a documented carve-out for test kits.

## 3. Requirement-by-requirement map

Design sections are cited as "D§n". "→ X" names the proposed successor requirement from §4.

### 3.1 SEAM (§2–§3)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| SEAM-1 | 2 | Core embeds no transport/IO/codec; runtime deps = stdlib + compile-only logging facade | keep | D§3 keeps it; engine uses only `kotlin.coroutines` intrinsics, no kotlinx in core |
| SEAM-2 | 2 | Enumerated seams: byte-stream, sync transport, async transport, serde, projection; async runtime is not a seam | amend | "…byte-stream provider, **transport** (blocking `execute(request, call)` plus an optional non-blocking `executeAsync`), wire codec, operation-input projection. The async-runtime concern is handled by the pipeline's `sendAsync` front door (a `CompletableFuture`) plus adapter modules. Plugins are the extension model of §8, not seams." (D§6.2, D§11) |
| SEAM-3 | 3.1 | Byte-stream provider factories; wrap takes ownership | keep | untouched |
| SEAM-4 | 3.1 | Provider factories thread-safe | keep | untouched |
| SEAM-5 | 3.6 | Provider resolution precedence | keep | untouched |
| SEAM-6 | 3.6 | Idempotent install, reject different | keep | untouched |
| SEAM-7 | 3.6 | Cache resolution; failure re-evaluable | keep | untouched |
| SEAM-8 | 3.6 | Warn on replacing a handed-out provider | keep | untouched |
| SEAM-9 | 3.6 | Concurrency-safe resolution state | keep | untouched |
| SEAM-10 | 3.6 | De-dup providers across loaders | keep | untouched |
| SEAM-11 | 3.2 | Sync transport: one request → one response; no pre-buffer; MAY accept options, ignoring options = no-options call | amend | "The transport MUST be a single-operation contract: given one request and its `Call`, produce one response, without pre-buffering the body. `execute(request)` MUST behave as `execute(request, Call.NONE)`." Options no longer reach transports; their timeouts arrive as `call.remaining()` (D§6.2, D§7.4) |
| SEAM-12 | 3.2 | Transports (sync+async) concurrent-safe, state confined | amend | "sync and async" → "`execute` and `executeAsync`"; state confined to locals, the response graph, or the returned stage's completion graph |
| SEAM-13 | 2 | Blocking transports SHOULD honour interruption; async cancel = best-effort abort | amend | Add: a blocking transport SHOULD register its native abort with `call.onAbort` (OkHttp `call.cancel()`), and `executeAsync` aborts when the `Call` is cancelled (D§6.2, D§7.4, #529) |
| SEAM-14 | 3.7 | "Both transport seams" closeable: idempotent, ownership-aware, interrupt-safe | amend | "The transport seam is closeable …" (one seam, default no-op close, D§6.2); add "the pipeline owns no resources and has no close" (→ PIPE-45) |
| SEAM-15 | — | Post-close send behaviour undefined | keep | one seam, same latitude |
| SEAM-16 | 3.3 | Async transport future completes non-null or exceptionally; cancelling completed future doesn't close body | amend | "`executeAsync` returns `null` when the transport cannot run without blocking (the engine then calls `execute`); a non-null `CompletionStage` MUST complete with a non-null response or exceptionally." The no-close-on-late-cancel clause moves to `sendAsync` (ASYNC-20). D§6.2 |
| SEAM-17 | 3.3 | Canonical async pivot (`CompletableFuture`); facades (coroutines, reactive, event-loop, virtual threads) as adapter modules; per-adapter cancel caveats | amend | Pivot = `HttpPipeline.sendAsync`/`Sender.sendAsync`'s `CompletableFuture` (the caller's front door), not an async transport; adapters (coroutines, Reactor, Netty) build on it; virtual threads are an executor, not a module (D§10.1). Drop the "only interrupts on an interrupting cancel" example (see C4) |
| SEAM-18 | 3.3 | Bridges: blocking→async needs caller executor, no default, no shared fork/join pool; async→blocking unwraps and honours interrupt; options threaded | amend | D§11's survivor: "`sendAsync` uses the per-call or builder executor and fails fast without one; the core has no default pool." Must also keep: (i) a sync `send` parked on a suspended engine honours interruption (restore flag, abort the call, `InterruptedIOException`) and surfaces the original failure (→ PIPE-59; the design is silent); (ii) adapters MAY default to an ecosystem's blocking-designated elastic pool (`Dispatchers.IO`, `boundedElastic()`, D§10.1), never a fork/join or event-loop pool. See §5 on the design's paraphrase |
| SEAM-19 | 3.4 | Serde bundle with declared media type | keep | untouched (D§2 non-goal #456) |
| SEAM-20 | — | Serializer allocation profiles | keep | untouched |
| SEAM-21 | 3.4 | Explicit type token | keep | untouched |
| SEAM-22 | — | Generic type capture | keep | untouched |
| SEAM-23 | — | Serde failure hierarchy | keep | untouched |
| SEAM-24 | 3.7 | Adapters SHOULD propagate MDC across hops; bidirectional cancel | amend | "Context propagation is the core's job (CALL-10, `ContextPropagator`s); an adapter makes its runtime's context current on the calling thread before `sendAsync` (Reactor: subscriber `Context` mapped through propagators) and maps cancellation both ways." D§7.4, D§10.1 |
| SEAM-25 | 3.7 | Adapter owning an executor: idempotent ownership-aware close | delete | Only `sdk-async-virtualthreads` owns one (`VirtualThreads.kt:54`); module deleted (D§10.1); the pipeline owns no executor (D§6.1) |
| SEAM-26 | 3.5 | Operation-input projection | keep | untouched |
| SEAM-27 | 3.5 | Path encoding, base-URL composition | keep | untouched |
| SEAM-28 | — | Operation id attached to the request's context chain, never alters request | amend | "…carried as `RequestOptions.operationName`" — `OperationParams.toRequestContext` and the context chain are deleted (D§12) |
| SEAM-29 | 2, 3.8 | Builder contract, `<name> is required` | keep | untouched |
| SEAM-30 | 3.3 | Close a response the future will never hand out (completion race) | amend | Extend to: the `sendAsync` future, `executeAsync` stages, responses that abandoned forks' side requests produce later ("closed on arrival", D§7.4), and a response arriving after coroutine cancellation (D§10.1) |

### 3.2 HTTP (only IDs touching deleted concepts)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| HTTP-3 | 4.1 | `newBuilder()` derivation incl. request options | keep | `RequestOptions` stays builder-based (final class, internal constructor, D§10.3) |
| HTTP-6 | 4.2 | Operational knobs live outside the wire model (§4.5) | keep | unchanged |
| HTTP-9 | 4.2 | Idempotent set single-sourced | keep | the set stays single-sourced; the idempotency-header rule (C1) is a separate retry-safety input |
| HTTP-34 | 4.5 | `RequestOptions`: per-call timeout, max-retries, opaque string-keyed tags; EMPTY | amend | "…at minimum `timeout` (whole call until the final response headers, across retries, redirects and waits), `attemptTimeout` (each attempt until its headers), `maxRetries`, `security` (a `SecurityRequirement`), `operationName` (advisory; never alters the request), and typed attributes keyed by `AttributeKey<T>`; every field null/absent = use the default; canonical `EMPTY`." Tags (`Map<String, Any>` today, `RequestOptions.kt:52`) become typed attributes. D§6.1, D§15 (timeout changes meaning) |
| HTTP-35 | 4.5 | Reject ≤0 timeout, negative max-retries; 0 = disable | amend | Apply the positive-duration rule to `attemptTimeout` too; keep `maxRetries` 0 = disable (name kept, D§6.1) |
| HTTP-52 | 6.7 | Error → exception buffers ≤1 MiB | keep | `ThrowOnHttpError` keeps it (D§8: "typed exceptions with buffered bodies") |

### 3.3 BODY

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| BODY-4 | 6.2 | Retry, redirect, auth replay all gate on replayability; each declines differently | amend | Keep the three slot declines; add "any other re-send (an interceptor calling `proceed` again) relies on the body's consume-once guard (BODY-6), which fails with a clear message; requests are not wrapped" (D§7.3) |
| BODY-5 | 6.2 | Retry: body-less re-send only for idempotent methods | contradiction | C1 |
| BODY-6 | — | Single-use body fails loudly on second write | keep | now the only guard for interceptor re-sends (D§7.3) |
| BODY-7 | — | Consume-once guard race-safe | keep | as above |
| BODY-12 | 6.1 | File body recognizable by type for zero-copy dispatch | amend | Add "body logging MUST NOT hide a file body's type from the transport" (D§7.3 "the `FileRequestBody` fast path survives"; #453 via #531). #453 also says no transport achieves "zero-copy" today |
| BODY-17 | 6.5 | Request logging tees the single write | amend | "Only a non-replayable body is wrapped; a replayable body is previewed by a separate write and sent unwrapped" (#453 adopted through #531) |
| BODY-18 | 6.5 | Tap cleared per write | keep | applies to the remaining wrapper |
| BODY-19 | 6.5 | Tap bounded by cap | keep | |
| BODY-20 | 6.5 | Partial snapshot on failed write | keep | |
| BODY-21 | 6.5 | Wrapper exposes delegate replayability | keep | |
| BODY-22 | 6.6 | Response logging drains at most once, lazily, up to cap | contradiction | C5 |
| BODY-23 | 6.6 | Fits-cap: capture, close delegate, every read a fresh repeatable view | contradiction | C5 |
| BODY-24 | 6.6 | Over-cap: replay prefix then live tail; second read fails | contradiction | C5 (survives only inside the opt-in read-ahead mode) |
| BODY-25 | 6.6 | Zero-byte read for positive count is a contract violation | keep | applies to the observer too |
| BODY-26 | 6.6 | Drain failure: keep partial bytes, cache and re-throw error | amend | "A read failure reaches the caller unchanged; the observation records the bytes seen and the error" (#448 `BodyObservation`) |
| BODY-27 | 6.6 | Close delegate at most once | keep | |
| BODY-28 | 6.6 | Fits-cap close failure not a drain error; captured buffer survives close | amend | Scope to the opt-in read-ahead mode (D§7.3) |
| BODY-29 | 6.6 | Content length = captured size only when fully captured | amend | Observer reports the delegate's length; read-ahead mode keeps today's rule |
| BODY-30 | 6.7 | Error body buffered ≤1 MiB, inside close scope | keep | D§7.3 "Exceptions never carry live bodies (error mapping buffers…)" |
| BODY-31 | 6.7 | Mapping only for 4xx/5xx | keep | `ThrowOnHttpError` |
| BODY-34 | 6.7 | Body logging only at BODY level, bounded by one preview config | keep | D§7.3 |
| BODY-37 | 6.5 | Tee exposes no raw buffer | keep | |

### 3.4 CTX (§7 — design §11: "execution context → `Call`"; D§12 deletes `http.context` with `ContextStore`)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| CTX-1 | 7.1 | Three-flavour one-way promotion chain | delete | → CALL-1 (one `Call` per call) |
| CTX-2 | 7.1 | Promotion additive, non-mutating | delete | chain gone |
| CTX-3 | 7.1 | One call key across the chain | delete | chain gone |
| CTX-4 | 7.2 | Call key unique per call, not derived from trace ids | amend | → CALL-2: every call has a process-unique call id (CallStarted/CallFinished carry "Call id", D§9) not derived from trace/span ids; the uniqueness rationale carries over |
| CTX-5 | 7.2 | Off-chain contexts get fresh keys | delete | |
| CTX-6 | 7.2 | Default construction mints distinct keys | delete | |
| CTX-7 | 7.3 | Contexts immutable; store thread-safe | delete | no store; "no per-thread 'current call' state exists anywhere" (D§7.4) |
| CTX-8 | 7.3 | Store overwrite + reject-on-duplicate | delete | |
| CTX-9 | 7.3 | Evict by reference identity | delete | |
| CTX-10 | 7.3 | Only furthest link evicts | delete | |
| CTX-11 | 7.4 | Store bounded as leak backstop | delete | also amend §15.10 caveat (l.761) and XCUT-14's example list |
| CTX-12 | 7.4 | Drain loop to cap | delete | general rule survives in XCUT-14 |
| CTX-13 | 7.4 | Arbitrary victim | delete | |
| CTX-14 | 7.5 | Each context carries a W3C trace/instrumentation bundle | amend | Trace identity is carried by the built-in trace `ContextPropagator` and the runtime's call span (D§7.4, D§8). **Gap:** the design does not say how a plugin reads the current span/trace ids from a `Call`; the amended text must name it (fields themselves are OBS-26) |
| CTX-15 | 7.5 | No-op bundle default with invalid sentinels | delete | covered by OBS-25/OBS-26 |
| CTX-16 | 7.5 | Optional operation name, advisory only, carried forward | amend | → `RequestOptions.operationName` (HTTP-34): advisory, reaches tracing and every event payload (D§9), never alters the request |
| CTX-17 | 7.2 | Register at promotion, not head construction | delete | |
| CTX-18 | 7.3 | Unknown-key lookup returns absent | delete | |
| CTX-19 | 7.4 | Store holds graph strongly; no weak refs | delete | also cited by `LeakDetector.kt:70` and `docs/architecture.md:807` |
| CTX-20 | 7.5 | Per-operation tracer factory defaults to no-op | delete | covered by OBS-25 |

### 3.5 PIPE (§8.1 — design §11: "pipelines → plugins, positions, slots, ordering"; D§12 deletes `Stage`, `StagedSteps`, `HttpStep`, `AsyncHttpStep`, `PipelineNext`, `AsyncPipelineNext`, call-state classes, `AsyncHttpPipeline`, pillar bases, bridges)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| PIPE-1 | 8.1 | Fixed total order by stage, insertion order within a stage | delete | → PLUG-5 (per-(position, event) topological order) |
| PIPE-2 | 8.1 | Pillar precedence REDIRECT→RETRY→AUTH→LOGGING→SERDE, pre-redirect slot outside both loops, SEND innermost | amend | → PIPE-46: "CALL handlers → Redirect → Retry → ATTEMPT handlers → Auth → secret check → Logging → transport". SERDE slot dropped (it was "reserved … no shipped behavior") |
| PIPE-3 | 8.1 | Pre/post user slots around pillars, sparse order keys | delete | positions + `Order` replace stages (D§5.1, D§6.2) |
| PIPE-4 | 8.1 | A pillar admits at most one step | amend | → PIPE-46: slots are runtime-owned; "nobody can replace their loops, duplicate them, or reorder them" (D§5.1) |
| PIPE-5 | 8.1 | Distinct second pillar step fails fast | delete | Replaced by "same id again replaces it in place" (D§6.1, → PLUG-1); slot configuration is unreachable from third-party code (→ PLUG-15) |
| PIPE-6 | 8.1 | Re-installing the same step is idempotent (identity) | delete | → PLUG-1 (same id replaces) |
| PIPE-7 | 8.1 | Non-pillar stages ordered append/prepend | delete | → PLUG-5 |
| PIPE-8 | 8.1 | SEND stage reserved for transport | delete | no stages |
| PIPE-9 | 8.1 | Empty pipeline dispatches directly, no per-call cursor allocation | amend | → PIPE-55: "No handlers, no slots, no timeouts: `send` calls the transport directly with the shared `Call.NONE`; the empty pipeline adds zero allocations over the bare transport" (D§10.2 rules 1, 3; gate D§10.2) |
| PIPE-10 | 8.1 | Built runtime immutable; per-call cursor per send | amend | "The built pipeline is immutable; all per-call state lives on that call's `Call` and engine frames" (D§6.2, D§7.4) |
| PIPE-11 | 8.1 | Steps concurrent-safe; per-request state never on the step | amend | → PLUG-11: plugin state lives in the plugin instance, shared across concurrent calls and derived pipelines; use `java.util.concurrent`, never `synchronized` (D§7.1, D§7.4) |
| PIPE-12 | 8.1 | Steps bidirectional, may short-circuit | amend | → PLUG-3/PLUG-4: an interceptor may return without calling `proceed`; hooks are one-directional (`onRequest` returns a request, `onResponse` a response) |
| PIPE-13 | 8.1 | Monotonic cursor; exhausted → transport with options | delete | → PLUG-12 (`Chain.proceed`). Cited as an example by `docs/codegen/README.md:11` and `docs/codegen/service-method-tiers.md:59,332` |
| PIPE-14 | 8.1 | Substituted request sticks downstream | amend | "A request returned by an `onRequest` handler or passed to `proceed` is the request every later handler, slot and the transport see" |
| PIPE-15 | 8.1 | Re-drive must fork a fresh cursor | delete | → PLUG-12: `proceed` is re-callable (D§6.2, settles #443) |
| PIPE-16 | 8.1 | Fork resumes at parent's position | delete | as above |
| PIPE-17 | 8.1 | Caller options unchanged for the whole call, across forks | amend | → PIPE-48: options merge per field at build/call; caller-owned and immutable through the chain; handlers cannot weaken them, only add chain attributes (D§6.1) |
| PIPE-18 | 8.1 | insertAfter/Before relative to first anchor, same stage | delete | → `Order.before/after` (PLUG-5) |
| PIPE-19 | 8.1 | replace relative to anchor | delete | → `install` same id (PLUG-1) |
| PIPE-20 | 8.1 | remove deletes every instance of a type | delete | → `remove(pluginId)` (PLUG-1) |
| PIPE-21 | 8.1 | Missing anchor fails | delete | → unmatched constraints listed by `describe()` (PLUG-6) |
| PIPE-22 | 8.1 | Re-bucketing deterministic | delete | → PLUG-10 |
| PIPE-23 | 8.1 | Bulk reload all-or-nothing | delete | |
| PIPE-24 | 8.1 | Standard preset only into empty slots | delete | → PIPE-47 (Redirect, Retry on by default) |
| PIPE-25 | 8.1 | `build()` flattens to immutable runtime with read-only step view | delete | → PIPE-50 (`describe()`), PLUG-10 |
| PIPE-26 | 8.1 | Pipeline implements the transport SPI | delete | Reversed: → PIPE-44 (`HttpPipeline` implements `Sender`, `asTransport()` for nesting; D§6.1, #447) |
| PIPE-27 | 8.1 | Closing the pipeline never closes the transport | amend | → PIPE-45: "The pipeline owns nothing (transport, executor, scheduler) and has no `close()`" (D§6.1) |
| PIPE-28 | 8.1 | Async runtime reuses stage identities | delete | one engine (D§7.2) |
| PIPE-29 | 8.1 | Async step never throws synchronously | delete | The principle survives for `authenticateAsync`/`executeAsync` (AUTH-39, TRANSPORT-21). **Cited in backticks by skills** (`departures.md:106`, `java-sdk-designing-code/SKILL.md:22`) — see §6.3 |
| PIPE-30 | 8.1 | Async runtime normalizes sync throws into failed futures | delete | → PIPE-57 (every failure through the returned future) |
| PIPE-31 | 8.1 | Async terminal handler: apply then close; unwrap; close on failure | amend | → PIPE-43 (`sendAsync(request, handler, …)`, D§6.1) |
| PIPE-32 | 8.1 | Async standard pipeline follows no redirects | delete | Redirect is one slot for every caller (D§1 lists the gap as a defect; #218 moot, D§12) |
| PIPE-33 | 8.1 | Sync→async bridge: caller executor; cancel-with/without interrupt | delete | Bridges deleted (D§12). Executor rule → PIPE-42; cancel modes → C4. Cited by `java-sdk-designing-code/references/design-rules.md:279` |
| PIPE-34 | 8.1 | Async→sync bridge blocks, honours interrupt | delete | → PIPE-59 (sync `send` parked on a suspended engine) |
| PIPE-35 | 8.1 | Seed from a pipeline: FLATTEN vs NEST, explicit | amend | "`newBuilder()` derives (shares transport and plugin instances, re-runs every `install`, D§6.1, D§7.1); `asTransport()` nests (the outer plugins run once outside the inner loops)" → PIPE-44, PIPE-49 |
| PIPE-36 | 8.1 | Pillar families lock their stage | delete | slots are internal |
| PIPE-37 | 8.1 | Status→typed-error step outermost, outside both loops; non-error untouched | amend | "`ThrowOnHttpError` is a CALL `onResponse` handler, so it sees only the final response; non-error statuses pass untouched" (D§8) |
| PIPE-38 | 8.1 | appendAll/prependAll asymmetry | delete | |
| PIPE-39 | 8.1 | Convenience step-less and standard pipelines (sync: redirect+retry+instr; async: retry+instr) | amend | → PIPE-47: `HttpPipeline.builder(transport)` installs Redirect and Retry; Logging opt-in; no separate async preset (D§6.1, D§15) |
| PIPE-40 | 8.1 | Re-driving step closes superseded responses; abandon paths return in-flight response unclosed | amend | → PIPE-51..53 (D§7.3). Resolves #338's "PIPE-40 vs REDIR-6/REDIR-22" row in REDIR's favour: an exception escaping `send` closes every held response |

### 3.6 RECOV (§8.2 and Appendix C only — D§11: "§8.2–8.3 recovery chain deleted"; D§12: "its backoff and `Retry-After` math moves under the Retry plugin")

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| RECOV-1 | 8.2 | Closed two-variant outcome | delete | |
| RECOV-2 | 8.2 | Every throwable becomes a Failure; nothing bypasses recovery hooks | delete | Deliberately not carried over: `onFailure` sees `IOException`s only (D§6.2 `FailureHandler`) — see PLUG-16 gap |
| RECOV-3 | 8.2 | Request chain left fold | delete | |
| RECOV-4 | 8.2 | Response steps only on Success | delete | |
| RECOV-5 | 8.2 | Recovery steps on every outcome | delete | |
| RECOV-6 | 8.2 | Fold order response then recovery | delete | |
| RECOV-7 | 8.2 | Response-step throw becomes Failure | delete | |
| RECOV-8 | 8.2 | Recovery-step throw becomes Failure; apply never throws | delete | |
| RECOV-9 | 8.2 | Recovery steps SHOULD return Failure | delete | |
| RECOV-10 | 8.2 | Unwrap final outcome unchanged | delete | |
| RECOV-11 | 8.2 | Re-assert cancellation when wrapping | delete | XCUT-1 / CALL-7 carry cancellation |
| RECOV-12 | 8.2 | Close in-hand response when a step throws | delete | → PIPE-52 (abnormal exit closes held responses) |
| RECOV-13 | 8.2 | Transforming step owns the discarded response | delete | → PIPE-53 (an interceptor that discards a response closes it) |
| RECOV-14 | 8.2 | Step lists immutable; steps concurrent-safe | delete | → PLUG-11 |
| RECOV-15 | 8.2 | Status→typed exception only for 400..599 | amend | → `ThrowOnHttpError` (CALL `onResponse`, D§8): 400..599 map to typed exceptions; others untouched |
| RECOV-16 | 8.2 | Buffer error body ≤1 MiB before mapping | delete | duplicate of BODY-30 / HTTP-52 |
| RECOV-17 | C | Classify off retryability capability; configured status set authoritative | delete | duplicate of RETRY-37 / XCUT-6 / XCUT-7 |
| RECOV-18 | C | Re-sendability gate (method / replayable body) | delete | duplicate of RETRY-5 / XCUT-10 (both in C1) |
| RECOV-19 | C | Re-sent error response re-classified | delete | duplicate of RETRY-36 |
| RECOV-20 | C | Max-attempts and total-timeout budget; zero = unbounded | delete | → CALL-4 (`timeout`), RETRY-41 (`maxRetries`). Cited as a sample by `skills_lint.py:93` and its test (format example only) |
| RECOV-21 | C | Backoff formula + jitter + deadline clamp | delete | duplicate of RETRY-9/10/11 |
| RECOV-22 | C | Pacing hint replaces schedule, clamped by budget | delete | duplicate of RETRY-20 (C3) |
| RECOV-23 | C | Pacing parser total; past date → 0 | delete | duplicate of RETRY-16/17 |
| RECOV-24 | C | Pacing header forms and precedence | delete | duplicate of RETRY-15/19/21 |
| RECOV-25 | C | X-RateLimit-Reset positive jitter | delete | duplicate of RETRY-15 |
| RECOV-26 | C | Overflow-safe duration math, 365-day clamp | delete | duplicate of RETRY-11/18 |
| RECOV-27 | C | Cancellable wait, abort on interrupt | delete | duplicate of RETRY-23/26 |
| RECOV-28 | C | Engine stateless across calls | delete | duplicate of RETRY-42 |
| RECOV-29 | C | Malformed pacing header never masks failure | delete | duplicate of RETRY-22 |
| RECOV-30 | C | Two stacks share one calculator | delete | one stack (RETRY-13 amended) |
| RECOV-31 | C | Per-attempt ordinal header | delete | duplicate of RETRY-38 |
| RECOV-32 | C | Idempotency-key step: methods, respect existing header, strategy once | amend | → `Idempotency` plugin, CALL `onRequest`: stamps the key once per call so every retry re-sends it; respects an existing header; configurable header and methods (D§8, #538) |
| RECOV-33 | C | Client-identity step Append/Replace reconciliation | amend | → `UserAgent` plugin, CALL `onRequest` ("today's `ClientIdentityStep`", D§8) |
| RECOV-34 | C | Retry config validation (reject invalid) | amend | → Retry plugin options. **Decision needed:** RECOV-34 rejects a bad value, RETRY-41 clamps a negative configured count to the default; the one Retry plugin must pick one |

### 3.7 RETRY (§2, §9 — D§11 lists only §9.4–9.5; §9.1–9.3 are unlisted)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| RETRY-1 | 9.1 | Retryable statuses 408, 429, 5xx except 501/505, single-sourced | amend | wording: "the stage stack's default predicate" → "the Retry plugin's default `retryIf`"; drop the recovery-stack clause |
| RETRY-2 | 9.1 | Retryable throwable = IO/timeout anywhere in cause chain, cycle-safe | keep | #338's "RETRY-2 vs XCUT-6" conflict survives the redesign (one plugin must still pick); Call flags are consulted first (C2) |
| RETRY-3 | 9.1 | Response-carrying exception derives flag from classifier | keep | |
| RETRY-4 | 9.1 | No-response failure (incl. read timeout) retryable unconditionally | contradiction | C2 |
| RETRY-5 | 9.1 | Re-sendable iff (no body ∧ idempotent) ∨ (body ∧ replayable); both stacks | contradiction | C1 |
| RETRY-6 | 9.1 | Idempotent set single-sourced | keep | |
| RETRY-7 | 9.1 | Not re-sendable → exactly one attempt, even a bare POST | contradiction | C1 |
| RETRY-8 | 9.1 | Needs retryable condition ∧ re-sendable request | keep | |
| RETRY-9 | 9.2 | Exponential formula with cap | keep | math copied then moved (D§12, #535) |
| RETRY-10 | 9.2 | Symmetric jitter | keep | |
| RETRY-11 | 9.2 | Overflow-safe; reject attempt < 1 | keep | |
| RETRY-12 | 9.2 | Defaults 200 ms, ×2, 8 s, 0.2, 3 sends | keep | D§16 leaves "the calibration of `maxWait` and other defaults" to the builder |
| RETRY-13 | 2, 9.4 | Both stacks use one calculator and constants | amend | "Every retry path (the Retry slot, and the side pipeline's Retry, D§7.4) uses one calculator and one set of constants" |
| RETRY-14 | 9.4 | Attempt budgets of the two stacks equal | delete | one stack |
| RETRY-15 | 9.2 | Pacing header forms | keep | |
| RETRY-16 | 9.2 | Parser total; malformed → no hint | keep | |
| RETRY-17 | 9.2 | Past date → zero delay | keep | |
| RETRY-18 | 9.2 | 365-day clamp | keep | |
| RETRY-19 | 9.2 | Strict decimal grammar | keep | |
| RETRY-20 | 9.2 | Hint replaces schedule, no extra jitter, clamped against deadline | contradiction | C3 |
| RETRY-21 | 9.2 | Precedence: recovery stack fixed; stage stack caller-configurable header list | amend | One rule. **Decision needed**: the fixed precedence or the configurable list (the design copies "the backoff and `Retry-After` math", #535) |
| RETRY-22 | 9.2 | Pacing parse failure never masks the real failure | keep | |
| RETRY-23 | 9.3 | Interrupt never retryable; backoff wait restores flag, aborts | amend | Cancellation is read from `Call` flags (D§7.4); the wait is `call.sleep` or a scheduled suspension, cancelled on abort |
| RETRY-24 | 9.3 | Read-timeout subtype of interrupted-I/O stays retryable | contradiction | C2 |
| RETRY-25 | 9.3 | OOM/SOE never retried | keep | |
| RETRY-26 | 9.3 | Wait cancellable, no carrier pinning; per-stack mechanisms | amend | "With a scheduler the wait suspends and holds no thread; without one it blocks the engine thread interruptibly" (D§7.2); rewrite the per-stack reference note |
| RETRY-27 | 9.4 | Recovery stack total-timeout budget | delete | → CALL-4/RETRY-46 (whole-call `timeout`, `maxWait`). #338 row resolved by deletion (but see C3) |
| RETRY-28 | 9.4 | Stage stack has no budget; a unified stack makes it opt-in | amend | "The whole-call `timeout` is opt-in: absent unless the caller or pipeline defaults set it" (D§6.1) |
| RETRY-29 | 9.5 | Server-driven override MAY flip classification | keep | design silent; survives as a Retry option |
| RETRY-30 | 9.5 | Async trampoline | delete | one engine (D§7.2) |
| RETRY-31 | 9.5 | Async backoff scheduled non-blockingly | delete | → CALL-9 (suspends only when a scheduler is configured; otherwise blocks an executor thread — a weaker async guarantee than today's) |
| RETRY-32 | 9.5 | Caller completed/cancelled → no more attempts; late response closed | amend | Moves to the call: → PIPE-57 + PIPE-52 (D§7.3, D§7.4) |
| RETRY-33 | 9.5 | Every terminal path completes the future | amend | → PIPE-57 (generalised to `sendAsync`) |
| RETRY-34 | 9.4 | Prior attempts' exceptions suppressed, skip self; trail dropped on success | amend | wording: drop "only the async stack currently implements the skip-self guard"; one engine |
| RETRY-35 | 9.4 | Release a retryable response before the backoff wait | amend | Keep "close before waiting". D§7.3's rule ("when … a slot calls `proceed` again, the response from its previous `proceed` is closed") is a floor that alone would hold the connection across the wait; the amendment must keep Retry's earlier close |
| RETRY-36 | 9.4 | Recovery stack re-maps re-sent error responses so the loop continues | amend | "Each re-sent response is re-evaluated against the retry policy; when retries are exhausted the last response is returned (mapping to exceptions is `ThrowOnHttpError`'s job at CALL)" |
| RETRY-37 | 9.4 | Configured status set authoritative (recovery stack) | amend | Moves to the Retry plugin's default `retryIf` (D§8 "function-valued options (`retryIf`, `delay`)"); keep XCUT-7's set as the default |
| RETRY-38 | 9.5 | Optional per-attempt ordinal header | keep | design silent |
| RETRY-39 | 9.5 | Delay precedence: override → pacing → fixed → exponential | amend | "override" → the `delay` function option (D§8) |
| RETRY-40 | 9.5 | Throwing delay override non-fatal; throwing predicate aborts | amend | same rule for function-valued `delay` / `retryIf` |
| RETRY-41 | 9.5 | Present override wins; negative configured clamped; 0 = none | amend | `maxRetries` merges per field (PIPE-48); clamp-vs-reject decision with RECOV-34 |
| RETRY-42 | 9.5 | Policy immutable/stateless; per-call state on the stack | keep | PLUG-11 |
| RETRY-43 | 9.5 | Fixed delay MAY disable backoff | keep | |
| RETRY-44 | 9.5 | Fresh downstream per attempt; no shared in-flight mutation | amend | "Each attempt re-runs everything downstream through `proceed` (PLUG-12); requests are immutable" |
| RETRY-45 | 9.5 | Never shut down caller scheduler; recovery stack's process-wide default scheduler never shut down | amend | "The SDK never shuts down a `scheduler(…)` or `executor(…)` it was given; there is no default scheduler (without one, waits block)" (D§6.1, D§7.2). The default scheduler lives in `RetryRecovery.kt:423` (deleted); OBS-43 cites it |

### 3.8 REDIR (§10 — D§11 lists §10.2; D§8: Redirect keeps "today's rules")

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| REDIR-1 | 10.1 | Only 301/302/303/307/308 | keep | |
| REDIR-2 | 10.1 | 300/304/305 never followed | keep | |
| REDIR-3 | 10.1 | 301/302 only for allowed methods, preserve method/body | keep | |
| REDIR-4 | 10.1 | 307/308 preserve | keep | |
| REDIR-5 | 10.1 | 303 opt-in → GET, drop body and Content-* | keep | |
| REDIR-6 | 10.1 | Method-preserving redirect needs replayable body or fails | keep | |
| REDIR-7 | 10.2 | Strip Authorization on every re-issue | keep | design silent; Auth re-stamps per hop at ATTEMPT. **Decision** shared with C6: keep Redirect's own stripping |
| REDIR-8 | 10.2 | Cross-origin vs seed origin (scheme, host, port) | amend | "A hop is untrusted iff its origin is not in the trusted-origin set (TRUST-1: the origin of the request passed to `send()` plus `trustOrigin` entries)" |
| REDIR-9 | 10.2 | Cross-origin also strips Cookie, Proxy-Authorization | amend | Done by the secret check for untrusted hops (TRUST-3; Cookie and Proxy-Authorization are secrets, D§7.5); a `trustOrigin` host keeps them (see C6) |
| REDIR-10 | 10.2 | Same-origin keeps Cookie | keep | |
| REDIR-11 | 10.2 | Out-of-band cross-origin marker for auth | delete | Replaced by trusted origins + secret check (D§7.5 "This replaces `CrossOriginRedirectMarker`"). Cited by `deciding-once.md:98` |
| REDIR-12 | 10.2 | Drop Location userinfo | keep | |
| REDIR-13 | 10.2 | Preserve wire-exact path/query/fragment | keep | |
| REDIR-14 | 10.3 | Relative Location vs current hop | keep | |
| REDIR-15 | 10.3 | HTTPS→HTTP rejected by default | keep | |
| REDIR-16 | 10.3 | Loop detection, return current response open | keep | seeding the visited set lazily satisfies REDIR-29 |
| REDIR-17 | 10.3 | Max hops 3; 0 disables | keep | |
| REDIR-18 | 10.3 | Malformed Location never throws | keep | |
| REDIR-19 | 10.3 | Missing Location returned unfollowed | keep | |
| REDIR-20 | 10.4 | Predicate gets read-only snapshot | keep | #534 ports "predicates" |
| REDIR-21 | 10.4 | Non-redirect fast path allocates nothing | keep | strengthened by REDIR-29 |
| REDIR-22 | 10.3 | Close prior response before follow-up; close on throw; return-current left open | keep | agrees with D§7.3 |
| REDIR-23 | 10.3 | Iterative loop | keep | |
| REDIR-24 | 10.2 | Redirect wraps auth per hop, "which is what necessitates REDIR-7 plus REDIR-11" | amend | "Redirect wraps Retry, which wraps the ATTEMPT position and Auth, so Auth runs per hop and attempt" (D§5.1); drop the REDIR-11 clause |
| REDIR-25 | 10 | Async pipeline follows no redirects | delete | one engine, Redirect on by default for every caller (D§6.1, D§7.2); the requirement itself allowed change "if explicitly documented" |
| REDIR-26 | 10.4 | Allowed-method set copied | keep | |
| REDIR-27 | 10.4 | Location header name configurable | keep | |
| REDIR-28 | 10.4 | Structured records per hop with redacted URLs | amend | Add: raises `RedirectFollowed` (from, to, status, cross-origin flag, stripped header names, D§9) |

### 3.9 AUTH (§2, §11 — D§11: "authentication → `Authenticator`, `SecurityRequirement`"; #460 adopted mostly; #464 leaves Digest undecided)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| AUTH-1 | 11.1 | Scheme set exactly {OAUTH2, API_KEY, BASIC, DIGEST, NO_AUTH} | amend | "A scheme is named (the OpenAPI `securitySchemes` name, `Authenticator.scheme`)"; the enum goes (#460: the descriptor model "has no caller") |
| AUTH-2 | 11.1 | A requirement binds exactly one scheme with scopes | amend | "A `SecurityRequirement` is a list of alternatives (OR); each alternative maps scheme names to scopes, all required (AND)" (D§8, #460) |
| AUTH-3 | 11.1 | Descriptor non-empty, "allows anonymous" iff NO_AUTH present | amend | "An empty alternative means anonymous" (#460 `ANONYMOUS`) |
| AUTH-4 | 11.1 | Tier per-call > operation > client; no fall-through | amend | "`RequestOptions.security` per call, else the pipeline default (derived-pipeline defaults in between, PIPE-48); a present but unsatisfiable requirement fails, never falls through" (the no-fall-through rule is not in the design; keep it) |
| AUTH-5 | 11.1 | First satisfiable requirement in order | amend | "The first alternative all of whose schemes have a registered `Authenticator`; its scopes reach `authenticate`" (D§6.2 "scopes: from the selected alternative") |
| AUTH-6 | 11.1 | Errors: all tiers absent; none satisfiable | amend | restate for `SecurityRequirement` |
| AUTH-7 | 11.1 | Resolver stateless, pure | keep | |
| AUTH-8 | 11.2 | Credentials redact secrets; equality rules | keep | |
| AUTH-9 | 11.2 | Reject blank secrets | keep | |
| AUTH-10 | 11.2 | Expiry with additive grace margin | keep | |
| AUTH-11 | 11.2 | Fetch errors propagate, not cached; async callers see them via the future | amend | "…via `authenticateAsync`'s stage"; detached shared fetches (CALL-15) never cache a failure |
| AUTH-12 | 11.3 | RFC 7235 challenge parser | keep | |
| AUTH-13 | 11.3 | Parser lenient, never throws | keep | |
| AUTH-14 | 11.3 | Basic stamping, accepts a Basic challenge | amend | Basic authenticator sends credentials up front (#460 `HttpBasicAuthenticator`; #464 "up-front Basic only") |
| AUTH-15 | 11.3 | Digest algorithms/qop | keep | pending #464 (deleting Digest is undecided) |
| AUTH-16 | 11.3 | Digest satisfiability, preference | keep | pending #464 |
| AUTH-17 | 11.3 | Digest hashes | keep | pending #464 |
| AUTH-18 | 11.3 | Nonce count | keep | pending #464 |
| AUTH-19 | 11.3 | Bounded nonce store | keep | pending #464 |
| AUTH-20 | 11.3 | CSPRNG cnonce | keep | pending #464 |
| AUTH-21 | 11.3 | Digest charset | keep | pending #464 |
| AUTH-22 | 11.3 | Digest quoting | keep | pending #464 |
| AUTH-23 | 11.3 | Composite handler first-match | keep | pending #464 (`ChallengeHandler` family) |
| AUTH-24 | 11.3 | Handlers concurrent-safe | keep | pending #464 |
| AUTH-25 | 11.3 | Authorization vs Proxy-Authorization | keep | pending #464 |
| AUTH-26 | 11.3 | Static key into configured header (+prefix) | amend | "API key authenticator places the key in a header, query parameter or cookie (#460, #536); a header key is in `secretHeaders`, so the secret check strips it on untrusted origins" (fixes #228) |
| AUTH-27 | 11.4 | Exactly one auth step, inside redirect and retry | amend | "The Auth slot (one per pipeline) holds the registered `Authenticator`s and runs at ATTEMPT inside Redirect and Retry, per hop and attempt" (D§5.1, D§8) |
| AUTH-28 | 2, 11.4 | Reject non-HTTPS before token fetch or stamping, error names the step and scheme | amend | wording: "the Auth slot, for every `Authenticator`, before calling `authenticate`/`authenticateAsync`, … names the authenticator's scheme and the URL scheme" (D§7.5: "now enforced for every authenticator by the slot") |
| AUTH-29 | 11.4 | Marked cross-origin re-issue: no stamping, strip marker, skip HTTPS guard | amend | "On a request to an untrusted origin (TRUST-1) the slot calls no authenticator and therefore skips the HTTPS guard; the trust check comes first, so an allowed downgrade hop goes out credential-free" (the order is not stated in the design) |
| AUTH-30 | 11.4 | 401 + WWW-Authenticate → hook → single replay via fresh chain | amend | "`Authenticator.onChallenge` returns a replacement; the slot re-`proceed`s once" (D§6.2, D§8) |
| AUTH-31 | 11.4 | Replay gated on replayability; original 401 not closed | amend | drop the "async path does not apply the gate" note — one engine (D§8; #220 moot) |
| AUTH-32 | 11.4 | Hook throws → close 401 | amend | drop the async-hook clauses (`onChallenge` is blocking-only in D§6.2); D§7.3 abnormal-exit rule also closes it |
| AUTH-33 | 11.4 | 401 without WWW-Authenticate unchanged | keep | |
| AUTH-34 | 11.4 | Bearer: cache to refresh margin, single-flight, wait-free hot read | amend | "…refresh ahead: a caller finding the token near expiry starts one detached refresh and keeps using the still-valid token" for every caller (D§7.4) |
| AUTH-35 | 11.4 | Reject null/expired token; don't cache errors | keep | |
| AUTH-36 | 11.4 | 401 Bearer challenge evicts the exact token, single retry | keep | via `onChallenge` |
| AUTH-37 | 11.4 | Async bearer three-zone policy | amend | applies to every caller; background refresh runs detached through `call.sideSender` with its own timeout (D§7.4, #536) |
| AUTH-38 | 11.4 | Async HTTPS-guard and hook errors via the future | amend | → PIPE-57 (every `sendAsync` failure goes through the future) |

### 3.10 PAGE (§12 — unlisted; D§6.1 "Paginators take a `Sender`", non-goals #461/#462)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| PAGE-3 | 12.2 | A page owns exactly one response | keep | |
| PAGE-6 | 12.1 | Page-lazy: zero exchanges until first probe | keep | |
| PAGE-25 | 12.9 | Async walk in completion graph; cancel aborts in-flight transport future | amend | "…cancelling the walk aborts the in-flight `sendAsync` future, which aborts the call (CALL-7)" |
| PAGE-26 | 12.9 | Page-granular cancellation | keep | |
| PAGE-27 | 12.9 | Each page response closed exactly once | keep | |
| PAGE-28 | 12.9 | Failures (incl. a transport that eagerly throws) complete the walk exceptionally | amend | "transport" → "`Sender`" (a custom `Sender.sendAsync` may still throw eagerly) |
| PAGE-29 | 12.9 | Consumer serial; default inline on completion thread; executor mode | amend | `sendAsync` always runs on an executor (PIPE-42), so the "completion thread" is that executor's (D§7.2: plugin code never runs on transport threads); `AsyncPaginator` takes an explicit executor (#539) |
| PAGE-30 | 12.9 | Rejecting executor fails the walk | keep | |
| PAGE-31 | 12.9 | Trampoline, no recursion | keep | |
| PAGE-32 | 12.9 | Close on drain even if consumer throws | keep | |
| PAGE-33 | 12.9 | Cancel race: a response settled-away is the transport's to release | amend | "…is closed by the call (PIPE-52)" — D§7.3 makes the runtime responsible |
| PAGE-36 | 12.1 | Per-call overrides (timeout, retry budget, tags) on every page | amend | `RequestOptions` fields per HTTP-34; each page is its own call, so `timeout` bounds each page's call, not the walk |

### 3.11 SSE (§13 — unlisted; D§12 hedge: push-based parser, #549)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| SSE-2 | 13.1 | LF/CR/CRLF terminators | keep | plus SSE-42 for a CRLF split across chunks |
| SSE-12 | 13.1 | Leading BOM consumed once "using non-consuming lookahead" | amend | mechanism-neutral: "consumed once even when split across fed chunks" |
| SSE-14 | 13.2 | EOF dispatches pending fields | amend | "…when the feeder signals end of input" (a push parser cannot see EOF itself). #338's SSE-14 row is untouched by the redesign |
| SSE-16 | 13.3 | Only the BOM flag persists across calls | amend | partial-line and partial-event state also persist across `feed` calls; last-event-id still not persisted (#338 SSE-16 row untouched) |
| SSE-17 | 13.3 | Reader never closes the source | keep | |
| SSE-19 | 13.3 | No line-size cap (MAY) | keep | push parser buffers partial lines across chunks: same exposure |
| SSE-39 | 13.7 | Pull-based, no read-ahead; reactive adapter polls ≤ demand | amend | "The parser is fed bytes; the blocking reader and `Flux.generate`/`Flow` adapters read more bytes only when no complete event is queued, at most one read per unit of demand" (D§10.1 "pull-based `Flux.generate`"; a chunk may yield several events) |
| SSE-40 | 13.7 | Lazy single-pass views | keep | |
| SSE-41 | 13.7 | Reactive adapter MAY let fatal errors escape | keep | |

### 3.12 SERDE

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| SERDE-27 | 14.7 | Decoding handler streams and closes | keep | used by `sendAsync(request, handler)` (D§6.1) |
| SERDE-28 | 14.7 | Status-aware handler | keep | |

### 3.13 OBS (§15 — read as listed: "the companion spec's instrumentation … sections follow")

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| OBS-10 | 15.2 | MDC allow-list `{trace.id, span.id}` | keep | |
| OBS-17 | 15.3 | URL-valued header redaction shared by sync and async logging | amend | one Logging slot; drop "sync and async paths" |
| OBS-18 | 15.3 | Header logging allow-list, default-deny | amend | Add: "a header in the secret registry (TRUST-2) is never logged verbatim, even if allow-listed" (D§7.5 "The secret registry also drives redaction in logs and event payloads") |
| OBS-20 | 15.4 | Log emission never fails the request; tracer/metrics not wrapped | amend | Drop metrics (D§9); add Monitor subscriber containment (EVT-9). **Gap:** a raw `EventSink` that throws is unspecified; XCUT-20 already says "event emission … MUST NEVER throw into the caller's request path" |
| OBS-23 | 15.5 | Span activation pushes trace.id/span.id into MDC | keep | |
| OBS-24 | 15.5 | MDC bridge across async boundaries via immutable snapshot, restore prior | amend | "…implemented by the built-in MDC `ContextPropagator`; captured once per `sendAsync`, restored around every user-code invocation" (D§7.4, #533) |
| OBS-25 | 15.5 | Allocation-free no-op tracing defaults | keep | |
| OBS-28 | 15.7 | HTTP-tracer vocabulary (operation/attempt/transport milestones) | amend | Overlaps the core events (D§9). **Decide** whether `HttpTracer` survives or maps onto `EVT-4`. At `a204323` no main code calls any `HttpTracer` callback (`git grep` over `sdk-*/src/main` for `.operationStarted(`, `.attemptStarted(` and the other callbacks → no output) |
| OBS-29 | 15.7 | Tracer lifecycle ordering | amend | as OBS-28; CallStarted/CallFinished ordering moves to EVT-4 |
| OBS-30 | 15.7 | Tracer and metric callbacks thread-safe, never throw | amend | drop metrics (or keep only if the `Meter` SPI stays in core, #366/#545) |
| OBS-31 | 15.8 | Meter SPI with no-op default in core | amend | D§9: "Metrics … leave the core: they become Monitor subscribers". **Decide** whether the `Meter` interfaces stay (#366 says it depends on #545) |
| OBS-32 | 15.8 | Default instrumentation SHOULD emit `http.client.request.count`/`.duration` | amend | Move to the metrics subscriber recipe / first-party metrics plugin (D§9, #545). #338's OBS-32 unit row (ms vs OTel seconds) moves with it, unresolved |
| OBS-33 | 15.8 | Counter/histogram input rules | amend | only if the `Meter` SPI stays |
| OBS-34 | 15.9 | Levels none/headers/body; spans and metrics run regardless of level | amend | "Spans: the runtime opens one per call when a tracer is configured and the Logging slot a child per attempt; Logging absent or NONE without a tracer does no work; metrics are not recorded by the core" (D§8, D§10.2 rule 4, D§15) |
| OBS-36 | 15.9 | Bounded preview; over-cap body streams in full via prefix replay + live tail | amend | → C5: preview = bytes the caller read; prefix replay only in opt-in read-ahead |
| OBS-37 | 15.9 | Async path SHOULD skip capture for unknown length | amend | "Read-ahead never applies to unknown-length or `text/event-stream` bodies, on any path" (D§7.3; fixes the sync SSE stall, #537) |
| OBS-39 | 15.9 | Stable event names `http.request`/`http.response` and keys | keep | if #448's separate `http.response.body` event is adopted, add it |
| OBS-42 | 15.10 | Leak reports; logging wrapper deregisters bodies | amend | "logging wrapper" → the body observer (C5) |
| OBS-43 | 15.10 | One reaper per loaded core, "as with the shared retry scheduler (RETRY-45)" | amend | the shared retry scheduler is deleted with the recovery layer (`RetryRecovery.kt:423`); drop the analogy. §15.10's caveat prose (l.761) also cites CTX-11/CTX-19 and "the shared retry scheduler" |

### 3.14 CFG

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| CFG-14 | 16.3 | Well-known keys incl. retry-attempt cap | keep | |
| CFG-15 | 16.4 | Injectable clock | keep | `builder.clock(clock)`; "the clock is read only when a timeout is set" (D§10.2 rule 6) |
| CFG-17 | 16.4 | Interruptible sleep | keep | |
| CFG-18 | 16.4 | Scheduled non-blocking delay | keep | used by waits with a scheduler |
| CFG-19 | 16.4 | Unwrap async wrapper exceptions | keep | |
| CFG-20 | 16.4 | Interruptible-task future: `cancel(false)` does not interrupt | amend | Its only callers are the deleted bridges (`AsyncHttpClient.kt:136`, `AsyncPipelineBridges.kt:62`); keep only if the engine reuses it, and reconcile with C4 |
| CFG-21 | 16.4 | Close an orphaned closeable result | keep | |
| CFG-35 | 16.6 | Shared retryability classifier | keep | Call flags are checked before it (C2) |
| CFG-36 | 16.6 | SDK version, `unknown` fallback | keep | `requiresSdk` now depends on it — see PLUG-8 gap |

### 3.15 TRANSPORT (§17 — unlisted; #529, #455)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| TRANSPORT-1 | 17.1 | Native redirects off | keep | |
| TRANSPORT-2 | 17.1 | Native retry off | keep | |
| TRANSPORT-3 | 17.2 | Sync cancel → terminal interrupt type; out-of-band discrimination | amend | "out-of-band" = the `Call`'s cancellation flag, checked before mapping any `IOException` (#529) |
| TRANSPORT-4 | 17.2 | Read/response timeout → retryable `NetworkException` | contradiction | C2 |
| TRANSPORT-5 | 17.2 | Per-call timeout override applies to that call only | amend | "Transports bound time to response headers by `call.remaining()`; body reads keep the transport's own idle timeouts" (D§7.4). Note: today OkHttp applies the option as `call.timeout()` (`OkHttpTransport.kt:274-285`), which OkHttp documents as spanning the body read too; the JDK applies a request timeout (to headers). So D§15's "`attemptTimeout` takes the old meaning" holds for the JDK transport only (from OkHttp's documented semantics; not probed) |
| TRANSPORT-6 | 17.2 | No truncation to zero | keep | also "never a negative transport timeout" (D§7.4) |
| TRANSPORT-7 | 17.2 | Cancelling the async future aborts the native exchange | amend | "Cancelling the `Call` aborts the native exchange: blocking transports via `call.onAbort`, `executeAsync` by cancelling its stage" |
| TRANSPORT-8 | 17.2 | Native-internal cancel on a live SDK future → terminal type | amend | OkHttp has no SDK async path after D§7.2 (`execute` only); restate for `execute`: classify by `Call` flags |
| TRANSPORT-9 | 17.2 | Late native response after settled future → close | amend | applies to the JDK `executeAsync` only |
| TRANSPORT-10 | 17.3 | Caller Content-Type authoritative | keep | |
| TRANSPORT-11 | 17.3 | Drop native-computed headers | keep | |
| TRANSPORT-12 | 17.3 | Drop natively-rejected header, "on both sync and async paths" | amend | wording: `execute` and `executeAsync` |
| TRANSPORT-13 | 17.3 | Drop-logging policy | keep | |
| TRANSPORT-14 | 17.3 | Lenient inbound headers | keep | |
| TRANSPORT-15 | 17.4 | Ownership-aware close | keep | |
| TRANSPORT-16 | 17.4 | Idempotent, non-blocking close | keep | |
| TRANSPORT-17 | 17.4 | Single-use body written at most once | keep | |
| TRANSPORT-18 | 17.4 | Re-subscribable producers, 64 KiB copy | keep | |
| TRANSPORT-19 | 17.4 | Abandoned subscription unblocks producer | keep | |
| TRANSPORT-20 | 17.5 | No-response failures (incl. timeouts) → retryable type | contradiction | C2 |
| TRANSPORT-21 | 17.5 | Async pre-dispatch failure via the future | amend | `executeAsync` stage; same rule for `sendAsync` (PIPE-57) |
| TRANSPORT-22 | 17.5 | Adaptation throw closes native response | keep | |
| TRANSPORT-23 | 17.5 | Async future never null-success | amend | "`executeAsync` returns `null` only to mean 'not supported'; a returned stage never completes with null" (D§6.2) |
| TRANSPORT-24 | 17.5 | Total status mapping | keep | |
| TRANSPORT-25 | 17.5 | Lazy body, close cascades | keep | |
| TRANSPORT-26 | 17.5 | Body-less POST gets empty body | keep | |
| TRANSPORT-27 | 17.5 | Bad Content-Type/Length tolerated | keep | |
| TRANSPORT-28 | 17.5 | File body streamed, replayable | keep | |
| TRANSPORT-29 | 17.5 | Concurrent-safe, immutable | keep | |
| TRANSPORT-30 | 17.5 | Proxy-feature limits discoverable | keep | |

### 3.16 ASYNC (§18 — read as listed)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| ASYNC-1 | 18.1 | Future completes non-null or exceptionally | keep | applies to `sendAsync` and `executeAsync` |
| ASYNC-2 | 18.1 | Construction failures via the future, never thrown | amend | D§6.1: `sendAsync` without an executor "fails fast (`IllegalStateException`)". **Decide**: thrown (a caller-bug carve-out, as PIPE-29 allowed) or a failed future (as ASYNC-2 demands) |
| ASYNC-3 | 18.2 | cancel-with-interrupt vs cancel-without-interrupt | contradiction | C4 |
| ASYNC-4 | 18.2 | Interrupt ordering prevents pooled-thread poisoning | amend | Applies to the engine, which "interrupts any thread running blocking plugin or transport code" on abort (D§7.4); the design is silent on the handshake |
| ASYNC-5 | 18.2 | Close an orphaned value exactly once | keep | |
| ASYNC-6 | 18.2 | Bidirectional cancellation per adapter | keep | D§10.1 |
| ASYNC-7 | 18.2 | Each adapter picks interrupt or non-interrupt mode, documents it | amend | moot if C4 is resolved as the design says (every completion aborts) |
| ASYNC-8 | 18.3 | Adapters SHOULD propagate MDC | amend | → CALL-10 (core `ContextPropagator`s); adapters only make their runtime's context current (D§10.1) |
| ASYNC-9 | 18.3 | Save prior, install, restore incl. on throw | keep | D§7.4 "saving and restoring the previous state" |
| ASYNC-10 | 18.3 | Capture per subscription / per submission | amend | `sendAsync` captures at the call; Reactor captures per subscription (D§10.1 subscriber `Context`) |
| ASYNC-11 | 18.3 | Safe with no logging backend | keep | applies to the MDC propagator |
| ASYNC-12 | 18.3 | Lightweight-thread adapter transfers context at thread creation | delete | `sdk-async-virtualthreads` deleted (D§10.1); the engine restores context on any executor's threads |
| ASYNC-13 | 18.4 | Unwrap wrapper exceptions | keep | |
| ASYNC-14 | 18.4 | Async→sync blocking bridge honours interrupt, unwraps | delete | bridge deleted (D§12) → PIPE-59 |
| ASYNC-15 | 18.5 | Owned-executor close | delete | no adapter owns an executor after D§10.1 |
| ASYNC-16 | 18.5 | Graceful owned-executor shutdown | delete | as ASYNC-15 |
| ASYNC-17 | 18.5 | Async transport SPI no-op default close | amend | one `HttpClient` with a default no-op `close()` (D§6.2) |
| ASYNC-18 | 18.6 | Scheduled delay primitive | keep | |
| ASYNC-19 | 18.6 | Options threaded through every bridge/facade | amend | "every adapter overload passes `RequestOptions` to `sendAsync`" |
| ASYNC-20 | 18.6 | Cancelling after delivery never closes the response | keep | D§7.3 normal return |
| ASYNC-21 | 18.6 | Reactive SSE: ≤1 poll per demand, never closes caller-owned source, single subscriber | amend | Add the request-based forms (D§10.1 `Sender.events(request)`, `Flux<ServerSentEvent>`): they own the response and MUST close it on completion, error and cancellation, and abort the call on dispose; single-subscriber guard (#324) |
| ASYNC-22 | 18.6 | Async transports concurrent-safe | amend | wording: `executeAsync` |

### 3.17 XCUT (§19 — unlisted)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| XCUT-1 | 19.1 | Cancellation terminal, non-retryable, flag preserved | amend | cancellation state lives on the `Call` (set by `sendAsync` future completion or the sync caller's interrupt) (D§7.4) |
| XCUT-2 | 19.1 | Every timeout ("a deadline elapsing") retryable | contradiction | C2 |
| XCUT-3 | 19.1 | Inter-attempt waits promptly cancellable | amend | reference mechanism → `call.sleep` / scheduled suspension (D§6.2, D§7.2) |
| XCUT-4 | 19.2 | Exactly two error branches; transport errors always retryable | contradiction | C2 (`DeadlineExceededException`) |
| XCUT-5 | 19.2 | Baked protocol-error flag | keep | |
| XCUT-6 | 19.2 | Capability-based classification | keep | #338 vs RETRY-2 unresolved |
| XCUT-7 | 19.2 | Configured retryable-status set authoritative | keep | default of the Retry plugin's `retryIf` |
| XCUT-8 | 19.2 | Mapping factory rejects non-error status | keep | |
| XCUT-9 | 19.2 | Cycle-safe cause walks | keep | |
| XCUT-10 | 19.3 | Retry-safety: bare POST never retried | contradiction | C1 |
| XCUT-11 | 19.4 | Shared components ("pipeline steps, auth handlers…") concurrent-safe; per-call state local | amend | "plugins, handlers, interceptors, authenticators"; per-call state on the `Call` (PLUG-11) |
| XCUT-12 | 19.4 | Token cache wait-free reads, single-flight; holding the lock across the fetch "acceptable and intended" | amend | D§7.4: shared fetches run detached; "each waiter waits with its own deadline" — a lock held across the fetch would ignore those deadlines; replace the clause |
| XCUT-13 | 19.4 | Idempotent, non-blocking close | keep | |
| XCUT-14 | 19.5 | Bounded caller/server-keyed maps "(context registries, per-nonce counters…)" | amend | drop "context registries" |
| XCUT-15 | 19.6 | Immutable models | keep | |
| XCUT-16 | 19.7 | No credential over non-HTTPS; marker-suppressed re-issue may proceed | amend | "an untrusted-origin hop, which carries no credential, may proceed over any scheme" (TRUST-1, AUTH-29) |
| XCUT-17 | 19.7 | Redirect hygiene judged against the seed origin | contradiction | C6 |
| XCUT-18 | 19.7 | Header validation | keep | |
| XCUT-19 | 19.7 | Logging redacts secrets by default | amend | add the secret registry (TRUST-2) to (c) |
| XCUT-20 | 19.7 | Observability never throws into the request | amend | name events/Monitor explicitly (EVT-9) and decide the raw `EventSink` case (OBS-20 gap). Pre-existing tension: OBS-20 says "a throwing tracer or meter WILL propagate" |
| XCUT-21 | 19.7 | CSPRNG for nonces | keep | |
| XCUT-22 | 19.4 | SDK closes only what it created | keep | the pipeline creates nothing (PIPE-45) |
| XCUT-23 | 19.4 | Single-implementation SPI resolution | keep | |
| XCUT-24 | 19.8 | Previews byte-capped, non-consuming | keep | |

### 3.18 NFR (§20)

| ID | § | Current meaning | Verdict | Proposed amendment / reason |
|---|---|---|---|---|
| NFR-1 | 20.1 | Core: stdlib + compile-only logging | keep | D§3 |
| NFR-2 | 20.1 | Each optional unit: core + ≤1 third-party library | contradiction | C7 |
| NFR-4 | 20.2 | API snapshot gate | keep | each phase `apiDump`s intentionally (D§14) |
| NFR-8 | 20.4 | Shipped keep rules cover runtime-wired SPI seams | amend | add the plugin SPI if anything reaches it reflectively; #541 adds a sample third-party plugin to `sdk-shrink-test` |
| NFR-9 | 20.4 | Shrink guard in the build | keep | |
| NFR-10 | 20.5 | Runtime floor; newer-runtime units isolated | keep | the Java 21 unit disappears (D§10.1) |
| NFR-11 | 20.6 | Concurrency-model agnostic core, no framework types | keep | core exposes JDK types only (`CompletableFuture`, `Executor`, `ScheduledExecutorService`) |
| NFR-15 | 20.7 | Embedded version metadata | keep | now load-bearing for `requiresSdk` (PLUG-8) |
| NFR-17 | 20.3 | Gates automatic and blocking | amend | add the allocation gate (→ NFR-18). Repository rule: CLAUDE.md keeps CI to one `build` job, while #525 says "A CI job that fails…" — add it to that job |

## 4. New requirements the spec needs

Placement proposal (keeps §9–§20 numbering, so the 20 `§` cross-references in the spec and the
`product-spec §N` citations the skills lint checks stay valid): §3.2–3.3 transport seam and front doors; §4.5
options; **§7 "The Call"** (CALL); **§8 "Pipeline runtime and plugins"** (8.1 shape and slots = PIPE-41+, 8.2
plugins and ordering = PLUG, 8.3 response ownership = PIPE-51+); **§10.2 "Trusted origins and the secret check"**
(TRUST); §11 authenticators (AUTH-39+); **§15.11 "Events and Monitor"** (EVT). Retired IDs are never reused; an
appendix listing each retired ID with its successor keeps tests and issues that cite them (#338 cites PIPE-40)
resolvable. Text below is one normative sentence each, from the cited design section.

### 4.1 Pipeline runtime and front doors (PIPE-41..60)

| ID | Level | Proposed text | Source |
|---|---|---|---|
| PIPE-41 | MUST | `send(request, options)` runs the call on the caller's thread and returns the final response, which the caller owns. | D§6.1, D§7.2 |
| PIPE-42 | MUST | `sendAsync` runs on the per-call executor, else the builder's `executor(...)`; with neither it fails fast with `IllegalStateException`; the core has no default pool. | D§6.1 (SEAM-18 successor; ASYNC-2 decision) |
| PIPE-43 | MUST | `sendAsync(request, handler, …)` applies the handler and closes the response; on failure it completes exceptionally with the original cause and closes any response it holds. | D§6.1 (PIPE-31 successor) |
| PIPE-44 | MUST | `HttpPipeline` implements `Sender`, not the transport SPI; a pipeline is nested as another's transport only through `asTransport()`. | D§6.1, #447 |
| PIPE-45 | MUST | The pipeline owns no resources (transport, executor, scheduler), has no `close()`, and never shuts down an executor or scheduler it was given. | D§6.1 |
| PIPE-46 | MUST | Every call runs CALL handlers → Redirect → Retry → ATTEMPT handlers → Auth → secret check → Logging → transport; the four slots are runtime-owned and cannot be replaced, duplicated or reordered. | D§5.1, #531 |
| PIPE-47 | MUST | `HttpPipeline.builder(transport)` installs Redirect and Retry; `remove(id)` disables them; every other plugin is opt-in. | D§6.1, D§15 |
| PIPE-48 | MUST | Options merge per field (client defaults, then derived-pipeline defaults, then the call's options) and stay immutable through the call; handlers may add chain attributes but cannot weaken options. | D§6.1 |
| PIPE-49 | MUST | `newBuilder()` derives a pipeline that shares the transport and plugin instances, re-runs every `install()` and re-validates. | D§6.1, D§7.1 |
| PIPE-50 | MUST | `describe()` reports the resolved order with reasons, unmatched constraints, the plugins that make calls hold threads, and whether the transport is non-blocking. | D§6.1, D§7.2 |
| PIPE-51 | MUST | When a caller of `proceed` calls it again, the response its previous `proceed` returned is closed. | D§7.3 |
| PIPE-52 | MUST | When an exception or cancellation escapes `send`/`sendAsync`, every response the call received and still holds is closed; exceptions never carry live bodies. | D§7.3 |
| PIPE-53 | MUST | On normal return the caller owns the response; an interceptor that discards a response it received and returns another closes the discarded one. | D§7.3 |
| PIPE-54 | MUST | The runtime never wraps request bodies; re-sending a consumed single-use body fails through the body's consume-once guard (BODY-6). | D§7.3 |
| PIPE-55 | MUST | With no handlers, slots or timeouts, `send` calls the transport directly with the shared `Call.NONE` and allocates nothing beyond the bare transport call. | D§10.2 rules 1, 3 (PIPE-9 successor) |
| PIPE-56 | MUST | Unconfigured features cost nothing: sync `send` never captures or restores context; Redirect and Retry allocate state only when they act; the clock is read only when a timeout is set; composition happens in `build()`. | D§10.2 rules 2, 5, 6, 8 |
| PIPE-57 | MUST | The future `sendAsync` returns completes on every terminal path (non-null response or exceptionally), and any external completion of it (`cancel(true)`, `cancel(false)`, `orTimeout`, `completeExceptionally`) aborts the call. | D§7.4 (RETRY-32/33, PIPE-30, AUTH-38 successor; see C4) |
| PIPE-58 | MUST | The engine never runs plugin code on a transport's or the scheduler's threads; continuations resumed there are dispatched to the call's executor. | D§7.2 |
| PIPE-59 | MUST | A sync `send` whose engine suspends parks the caller and resumes the engine on that thread; interrupting the parked caller aborts the call, restores the flag and throws `InterruptedIOException`. | D§7.2 ("blocking callers behave as today"); the interrupt clause is **not in the design** (PIPE-34/SEAM-18 carry-over) |
| PIPE-60 | MUST | Using a `Chain` after its call completed, or calling `proceed` from a thread other than the one running the interceptor, throws `IllegalStateException`. | D§7.6 |

### 4.2 Plugins and ordering (PLUG-1..16)

| ID | Level | Proposed text | Source |
|---|---|---|---|
| PLUG-1 | MUST | A plugin has a string id (reverse-DNS; built-ins `dexpace.*` with an `ID` constant), optional `version`, `requires`, `requiresSdk`, and `install(builder)`; installing an id already present replaces it in place; `remove(id)` removes it. | D§6.1, D§6.2, D§8 |
| PLUG-2 | MUST | Handlers attach at CALL (once per logical call, outside redirects and retries) or ATTEMPT (every attempt and hop, inside Retry and Redirect, before Auth). | D§5.1 |
| PLUG-3 | MUST | `onRequest`, `onResponse` and `onFailure` hooks run inline on the engine's current thread and must not block; `intercept` wraps the downstream and may block, holding its thread for the downstream duration. | D§5.2, D§7.2 |
| PLUG-4 | MUST | Inside a position, interceptors (outermost first) wrap that position's event handlers; an interceptor that calls `proceed` again re-runs them. | D§7.1 |
| PLUG-5 | MUST | `Order.before/after(ids)` relates only handlers of the same event at the same position; resolution is a stable topological sort with registration order breaking ties (hooks: before = earlier; interceptors: before = further out); anonymous handlers run in registration order and cannot be referenced. | D§6.1, D§7.1 |
| PLUG-6 | MUST | A constraint whose target is absent at that position and event is ignored and listed by `describe()` as unmatched. | D§7.1 |
| PLUG-7 | MUST | Every id in `requires` must be installed or `build()` fails; nothing is auto-installed; a plugin's `install()` runs after the `install()` of everything it requires. | D§7.1 |
| PLUG-8 | MUST | `build()` fails when the running SDK is older than a plugin's `requiresSdk`. **Gap:** behaviour when the running version is unknown — `SdkInfo.sdkVersion` falls back to `"unknown"` when the manifest's `Implementation-Version` is absent (`SdkInfo.kt:36-40`: classes on disk, shaded or R8-processed jars) — and pre-release ordering (`version=0.0.1-alpha.1`) must be specified. | D§7.1 |
| PLUG-9 | MUST | `build()` reports every problem at once: missing requirements, ordering or `requires` cycles, SDK too old, constraints that can never hold. | D§7.1 |
| PLUG-10 | MUST | Sorting, validation and default merging happen in `build()`; nothing is resolved per call. | D§10.2 rule 8, #530 |
| PLUG-11 | MUST | Plugin state lives in the plugin instance (never in `install()`), is shared by concurrent calls and derived pipelines, and uses `java.util.concurrent`, never `synchronized`. | D§7.1, D§7.4 |
| PLUG-12 | MUST | `Chain.proceed` is re-callable and re-runs everything downstream; `Chain.with(key, value)` is visible further down only; `Chain.attribute` falls back to the call's option attributes. | D§6.2 (PIPE-15/16 successor) |
| PLUG-13 | MUST | `Chain`, `Call`, `Order` and `RequestOptions` are final with internal constructors; user-implemented SPI types (`HttpPlugin`, handler interfaces, `Interceptor`, `Authenticator`, `ContextPropagator`, `HttpClient`, `Sender`, `EventSink`) gain members only as JVM default methods. | D§10.3 |
| PLUG-14 | SHOULD | The SPI is Java-first: `@Throws(IOException::class)`, `Callable` or named single-method interfaces, no Kotlin function types, no varargs of lambdas, `@JvmStatic`/`@JvmField`. | D§10.3 |
| PLUG-15 | MUST | Only built-in plugins configure slots; third-party plugin code cannot reach slot configuration. **Gap:** how "built-in" is recognised when a third-party plugin uses a `dexpace.*` id (same id replaces in place). | D§5.1 |
| PLUG-16 | MUST | `onFailure` receives `IOException`s and may substitute another. **Gap:** a non-`IOException` from a handler, and the typed HTTP errors `ThrowOnHttpError` raises (runtime exceptions, XCUT-4), bypass `onFailure`; RECOV-2's uniform-failure guarantee is dropped and the spec should say so. | D§6.2 |

### 4.3 The Call: identity, time, cancellation, context, concurrency (CALL-1..17)

| ID | Level | Proposed text | Source |
|---|---|---|---|
| CALL-1 | MUST | Every call carries exactly one `Call` (options, attempt, hop, remaining time, cancellation, captured context, waits, forks, side requests, events, abort hooks); no per-thread or global "current call" state exists. | D§6.2, D§7.4 |
| CALL-2 | MUST | Each call has a process-unique id that is not derived from trace or span ids. | D§9 ("Call id"); CTX-4 successor |
| CALL-3 | MUST | `Call.NONE` is a shared instance for the empty-pipeline path, and `execute(request)` equals `execute(request, Call.NONE)`. | D§6.2, D§10.2 |
| CALL-4 | MUST | `timeout` bounds the call until the final response headers across retries, redirects and waits; `attemptTimeout` bounds each attempt until its headers; body reads are bounded only by the transport's idle timeouts. | D§6.1, D§7.4 |
| CALL-5 | MUST | When no time is left before a send, the call fails with `DeadlineExceededException` without sending; no transport ever receives a zero or negative timeout. | D§7.4 |
| CALL-6 | MUST | A cancelled or deadline-aborted call is terminal and never retried, even if the failure surfaced as a plain `IOException`; Retry, waits and transports read the `Call` flags before classifying an error. | D§7.4 (C2) |
| CALL-7 | MUST | Cancelling a call sets its flags, then fires `onAbort` hooks, then interrupts threads running its blocking plugin or transport code, then resumes its suspended points with cancellation. | D§7.4 (ASYNC-4's no-poisoning guard must also hold — design silent) |
| CALL-8 | MUST | `call.sleep`, `call.await(future)` and `call.awaitUntil(wait)` are bounded by the deadline and use the pipeline clock; an interrupt restores the flag and throws `InterruptedIOException`; expiry throws `DeadlineExceededException`; they never cancel a future they did not create. | D§6.2, D§7.4 |
| CALL-9 | MUST | Backoff and waits inside slots suspend without holding a thread when a scheduler is configured, and otherwise block the engine thread interruptibly. | D§7.2 (RETRY-26/31 successor) |
| CALL-10 | MUST | A sync `send` captures no context; `sendAsync` captures once on the calling thread through the registered `ContextPropagator`s (MDC and the SDK trace context built in), and the engine restores that snapshot around every invocation of user code, saving and restoring the previous state. | D§7.4 (OBS-24, ASYNC-8/9, SEAM-24 successor) |
| CALL-11 | MUST | `call.context.run { }` restores the call's context on whichever thread reads a body. | D§7.4 |
| CALL-12 | MUST | `call.fork` runs on the executor with the call's context, deadline and cancellation, may not call `proceed`, is cancelled and abandoned when the registering interceptor returns (late responses closed on arrival), runs inline on a waiter if not yet started, and runs inline when awaited if there is no executor. | D§7.4 |
| CALL-13 | MUST | Side requests use a side pipeline: the same transport with Redirect, Retry and Logging capped at HEADERS, no Auth and no handlers of any kind. **Gap:** whether the secret check runs there. | D§7.4 |
| CALL-14 | MUST | `call.send(request)` is bound to the call (its deadline and cancellation) and is not a re-send; `call.sideSender` is unbound, for work shared across calls. | D§7.4 |
| CALL-15 | MUST | A shared token fetch runs detached with its own timeout, is cancelled only when no caller waits, and each waiter waits with its own deadline; token caches refresh ahead. | D§7.4 (XCUT-12, AUTH-34/37) |
| CALL-16 | MUST | An executor that is an event loop (Reactor `parallel()`, Netty event loops) is rejected on first use. **Gap:** the detection rule is unspecified. | D§7.4 |
| CALL-17 | MUST | Calling a pipeline's `send` from inside one of its own handlers is misuse that fails loudly; side work uses `call.send` or `call.fork`. **Gap:** `attempt`/`hop` base, whether `attempt` resets per hop, and whether an auth replay counts as an attempt (`AttemptStarted` "includes auth replays", D§9) are undefined. | D§7.6, D§6.2 |

### 4.4 Trusted origins and the secret check (TRUST-1..6)

| ID | Level | Proposed text | Source |
|---|---|---|---|
| TRUST-1 | MUST | The trusted origins of a call are the RFC 6454 origin of the request passed to `send()` plus every `trustOrigin(...)` entry; no handler can make an origin trusted by rewriting the URL. | D§7.5 |
| TRUST-2 | MUST | The secret registry is `Authorization`, `Proxy-Authorization`, `Cookie`, every `Authenticator.secretHeaders` entry and every `secretHeader(...)`. | D§7.5 |
| TRUST-3 | MUST | After Auth and before Logging on every attempt, the secret check removes every registered secret header from a request to an untrusted origin, whoever added it, and raises `SecretStripped` (header names, target origin). | D§7.5, D§9 |
| TRUST-4 | MUST | The secret check never alters a request to a trusted origin, whatever its scheme. | D§7.5, D§17 (see §6.1 on D§5.1's "or plaintext URLs") |
| TRUST-5 | MUST | Logs and event payloads never contain a registered secret's value. | D§7.5, D§9 |
| TRUST-6 | MUST | (Scope.) The check covers header-borne secrets only; a query-parameter API key (D§8 Auth: "header, query or cookie") is protected by Auth not authenticating untrusted origins, and a query secret a third-party handler adds is not stripped. **Gap** against anti-goal 1 (D§2): state it or extend the check. | D§2, D§7.5 |

### 4.5 Authenticators (AUTH-39..43)

| ID | Level | Proposed text | Source |
|---|---|---|---|
| AUTH-39 | MUST | An `Authenticator` names its scheme (the OpenAPI `securitySchemes` name), declares `secretHeaders` (default `Authorization`), implements `authenticate(request, call, scopes)`, and MAY implement `authenticateAsync` (non-null only if it never blocks, failures through the stage) and `onChallenge`. | D§6.2 |
| AUTH-40 | MUST | `SecurityRequirement` is a list of alternatives, each a map of scheme names to scopes that are all required; an empty alternative is anonymous; the pipeline default applies unless `RequestOptions.security` overrides it. | D§8, #460 |
| AUTH-41 | MUST | Authenticators run in the order registered with the Auth plugin, not requirement order; signers (HMAC, SigV4, DPoP) are registered last so they see the final headers; no position follows Auth. | D§5.1, D§6.2 |
| AUTH-42 | MUST | The Auth slot enforces AUTH-28 and the trusted-origin rule for every authenticator before calling it. | D§7.5 |
| AUTH-43 | SHOULD | Built-in authenticators: API key (header, query or cookie), Basic (up front), Bearer over a token credential with single-flight, refresh-ahead caching and an `authenticateAsync` path. | D§8, #536 |

### 4.6 Built-in plugin behaviour (RETRY-46..48, REDIR-29..30, OBS-44..46, BODY-38..40, SSE-42)

| ID | Level | Proposed text | Source |
|---|---|---|---|
| RETRY-46 | MUST | Retry never waits past the call deadline or its `maxWait`; when `Retry-After` exceeds either, it returns the response instead of waiting. | D§7.4 (C3) |
| RETRY-47 | MUST | Retry is customised with function-valued `retryIf` and `delay` options, not subclass hooks. | D§8 |
| RETRY-48 | MUST | Retry raises `RetryScheduled` (reason, delay, whether `Retry-After` was used, next attempt). | D§9 |
| REDIR-29 | MUST | Redirect allocates per-call state only when a redirect happens. | D§8, D§10.2 rule 5 |
| REDIR-30 | MUST | Redirect raises `RedirectFollowed` (from, to, status, cross-origin flag, stripped header names). | D§9 |
| OBS-44 | MUST | Logging is innermost (after the secret check) and logs one child span per attempt; the runtime opens the call span when a tracer is configured. | D§5.1, D§8 |
| OBS-45 | MUST | Logging absent, or at NONE without a tracer, adds no step, no body wrapping and no span. | D§8, D§10.2 rule 4 |
| OBS-46 | MUST | The per-call log level is the `Logging.LEVEL` attribute. | D§8 |
| BODY-38 | MUST | Response-body observers record bytes as the caller reads them; a bounded read-ahead preview is opt-in at BODY level for bodies of known, bounded length, never for `text/event-stream` or unknown length; superseded responses are previewed before they are closed. | D§7.3 (C5) |
| BODY-39 | MUST | `Response.buffered(maxBytes)` returns a bounded, replayable, untracked copy and closes the original. **Note:** D§6.2 says these helpers "stay on `Response`", but neither `buffered` nor `peek(maxBytes)` exists at `a204323` (or `941cb74`); only the internal `bufferErrorBody` (`ResponseExtensions.kt:64`) does. | D§6.2, D§7.3 |
| BODY-40 | MUST | `Response.peek(maxBytes)` returns a preview plus a response whose body still reads in full. | D§6.2 |
| SSE-42 | MUST | The parser accepts byte chunks and keeps partial-line state (including a CR/LF pair and a BOM split across chunks) and partial-event state between them; the end of input is signalled explicitly. | D§12, #549 |

### 4.7 Events and Monitor (EVT-1..13)

| ID | Level | Proposed text | Source |
|---|---|---|---|
| EVT-1 | MUST | Events are typed keys `EventDefinition<T>`; adding one never breaks a subscriber; there is no sealed hierarchy. | D§9 |
| EVT-2 | MUST | `call.emit` and `call.isObserved`: with no sink, raising an event costs one field check, with no payload allocation or dispatch; core and transports guard every emission with `isObserved`. | D§9, D§10.2 rule 7 |
| EVT-3 | MUST | `builder.eventSink(sink)` receives every raised event. | D§9 |
| EVT-4 | MUST | Core definitions and raisers: `CallStarted`/`CallFinished`, `AttemptStarted`/`AttemptFinished` (around the transport, auth replays included), `RetryScheduled`, `RedirectFollowed`, `AuthChallenged`/`CredentialRefreshed`, `SecretStripped`, `DeadlineExceeded`/`CallCancelled`. | D§9 |
| EVT-5 | MAY | A transport MAY raise connection events (OkHttp through its `EventListener`). | D§9 |
| EVT-6 | MUST | Payloads never contain live bodies, raw secrets or unredacted URLs. | D§9 |
| EVT-7 | MUST | Third-party plugins define and raise their own events the same way. | D§9 |
| EVT-8 | MUST | `Monitor` (`dexpace.monitor`, opt-in, in sdk-core) offers `subscribe(definition, handler)` returning an `AutoCloseable` subscription; subscribing and unsubscribing are allowed at any time. | D§9 |
| EVT-9 | MUST | `Monitor` delivers synchronously on the raising thread, in subscription order, with the call's context present, and per call in occurrence order; a throwing subscriber is caught and logged and the call continues. | D§9 |
| EVT-10 | MAY | `Monitor` MAY deliver on an `asyncExecutor`, ordered per call only. | D§9, D§16 |
| EVT-11 | MUST | An event raised on a thread while `Monitor` is delivering on that thread is dropped; the guard lives in the plugin. | D§9 |
| EVT-12 | MUST | Derived pipelines share the `Monitor` instance; events carry `operationName`. | D§9 |
| EVT-13 | MUST | The core records no metrics; counters and histograms are event subscribers. | D§9 (OBS-32/34 successor) |

### 4.8 Transports, adapters, quality bar

| ID | Level | Proposed text | Source |
|---|---|---|---|
| TRANSPORT-31 | MUST | Transports bound time to response headers by `call.remaining()` and leave body reads to their own idle timeouts. | D§7.4, #529 |
| TRANSPORT-32 | MUST | Transports classify cancellation and deadline aborts by the `Call` flags before mapping any `IOException`. | D§7.4, #529 (C2) |
| TRANSPORT-33 | SHOULD | A blocking transport registers its native abort through `call.onAbort` so a cancel unblocks a socket read. | D§6.2, #529 |
| TRANSPORT-34 | MUST | `executeAsync` returns non-null only when the transport never blocks on that path. | D§6.2, D§7.2 |
| ASYNC-23 | MUST | An adapter makes its runtime's context current on the calling thread, calls `sendAsync`, and maps its runtime's cancellation to cancelling the returned future. | D§10.1 |
| ASYNC-24 | MUST | The coroutines and Reactor adapters use the pipeline's executor, else `Dispatchers.IO.asExecutor()` / `Schedulers.boundedElastic()`, overridable per call. | D§10.1 |
| ASYNC-25 | MUST | The coroutine `send` closes a response that arrives after its `Job` was cancelled. | D§10.1 |
| NFR-18 | MUST | A blocking allocation gate (JMH GC profiler, fake transport) fails the build when any configuration allocates more per call than today's equivalent plus the accepted margin, or the empty pipeline allocates more than the bare transport. | D§10.2, D§15 |
| NFR-19 | MUST | A test proves an async call through the JDK transport with hooks only holds no thread while waiting for headers or backing off. | D§10.2 |
| NFR-20 | SHOULD | A published plugin test kit runs the plugin contract on blocking, executor, virtual-thread, coroutine and Reactor paths (see C7). | D§10.3 |

Count of proposed IDs: `grep -cE '^\| (PIPE|PLUG|CALL|TRUST|AUTH|RETRY|REDIR|OBS|BODY|SSE|EVT|TRANSPORT|ASYNC|NFR)-[0-9]+ \| (MUST|SHOULD|MAY) \|'`
on this file → see §8.

## 5. Requirement IDs the design names, checked against their text

`grep -noE '\b(SEAM|…|NFR)-[0-9]+\b' docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md` → SEAM-18
(l.137, 543, 644), AUTH-28 (l.416), SEAM-17 (l.542). Nothing else; RETRY-34 is not named by the design. Issues:
#528 (SEAM-18), #532 and #536 (AUTH-28), #548 (SEAM-17, SEAM-18).

| ID | What the design assumes | What the spec says | Verdict |
|---|---|---|---|
| SEAM-18 | l.137 "There is no default pool (keeps SEAM-18)"; l.543 "SEAM-18's rule survives as 'async needs a caller-supplied executor, never a shared default pool'" | SEAM-18 governs "the provided sync↔async bridges" (deleted, D§12); it requires a caller executor for blocking→async and forbids "a shared global **fork/join-style** pool … because a blocking call would starve it" — not every shared default pool. It also requires the async→blocking direction to unwrap wrapper exceptions and honour interruption, and options to be threaded through. | Partly. The core rule matches. The paraphrase is broader than the text and contradicts the design's own D§10.1 adapter defaults (`Dispatchers.IO`, `boundedElastic()` are shared default pools, though blocking-designated ones that the original text allows). The other three clauses are dropped by the paraphrase; the interrupt clause needs a home (PIPE-59) |
| SEAM-17 | l.542: one of the §3.2–3.3 requirements rewritten as "one transport seam with optional async; front doors instead of bridges" | Canonical dependency-free future as the interop pivot; facades (coroutines, reactive, event-loop futures, **virtual threads**) as adapter modules; per-adapter cancellation caveats, e.g. "an executor-bridged blocking client can only interrupt on an interrupting cancel" | Yes, with two follow-ons: virtual threads stop being a module (D§10.1), and the example caveat contradicts D§7.4 (C4) |
| AUTH-28 | l.416 "Auth refuses to apply credentials over `http` and throws (AUTH-28), now enforced for every authenticator by the slot rather than by inheritance" | "On any request path where a credential will be attached, the auth step MUST reject a non-HTTPS request URL … BEFORE performing any token fetch or header stamping, failing with an error that names the concrete step and the offending scheme." | Yes. Only "names the concrete step" needs rewording (no steps), and "before any token fetch" means the slot checks before `authenticate`/`authenticateAsync`, which may start a (detached) fetch |
| RETRY-34 | not named | Suppressed trail of prior attempts, skip-self; note "only the async stack currently implements the skip-self guard … a port MUST apply the guard to both" | The redesign has one engine, so the note becomes moot; the Retry plugin must implement skip-self (the sync `DefaultRetryStep` does not today, per the note) |

## 6. Other findings

### 6.1 Inconsistencies inside the design that the spec rewrite must resolve

1. **Plaintext in the secret check.** D§5.1: "The **secret check** … strips secrets bound for untrusted origins **or
   plaintext URLs**". D§7.5: "The secret check does not touch headers the application set itself on a trusted
   origin, so localhost, sidecar and service-mesh setups keep working"; D§17: "plaintext handling unchanged from
   today (Auth throws, the secret check only handles untrusted origins)". TRUST-4 follows D§7.5/§17; D§5.1 needs
   correcting.
2. **SEAM-18 paraphrase vs adapter defaults** (§5 above).
3. **"Response helpers stay on `Response`"** (D§6.2): `buffered(maxBytes)` and `peek(maxBytes)` do not exist at
   `a204323` or `941cb74` (`git grep -nE 'fun [A-Za-z.<>]*\b(buffered|peek)\(' <rev> -- sdk-core/src/main` → only
   `BufferedSource.peek()` and a private parser `peek()`); they are new public API (BODY-39/40). D§7.3 relies on
   `buffered` for keeping a response across a re-send.
4. **D§11's section list is incomplete.** Sections the design changes but does not list: §1–§2 prose, §3.5
   (SEAM-28), §3.7 (SEAM-14/24/25), §6.2 (BODY-4/5), §6.5–6.6 (BODY-12/17/22–29), §9.1–9.3 (RETRY-1..26), §10.1,
   §10.3–10.4 (REDIR-24/25/28), §12 (PAGE), §13 (SSE), §16.4 (CFG-20), §17 (TRANSPORT), §19 (XCUT), §20 (NFR-2/8/17),
   Appendices A–C. All 17 contradiction rows sit in these.
5. **`RequestOptions.timeout` "old meaning"** (D§15): the spec never said what the per-call timeout bounds, and the
   two transports differ today (TRANSPORT-5 row). The migration note should say so.

### 6.2 #338's recorded contradictions after the redesign

| #338 row | After the redesign |
|---|---|
| RETRY-27 vs RETRY-20 | RETRY-27 deleted; RETRY-20 still conflicts with D§7.4 (C3) — amend RETRY-20 |
| RETRY-2 vs XCUT-6 | Both survive; unresolved; the one Retry plugin must pick |
| PIPE-40 vs REDIR-6/REDIR-22 | PIPE-40 deleted; D§7.3 abnormal-exit rule agrees with REDIR — resolved |
| OBS-32 (ms vs OTel seconds) | Moves out of core with metrics; unresolved for the subscriber recipe |
| BODY-9 | Untouched |
| §8.3 "MUST NOT collapse the two layers" | Deleted — resolved |
| SSE-14 / SSE-16 | Rewritten for the push parser (SSE-14/16 rows) but the WHATWG divergence is untouched |
| PAGE-10 | Untouched (#462 out of scope) |
| CFG-32 | Untouched |
| §5 IO-* | Untouched (#474 out of scope) |
| `docs/io.md`, `refs-comparison.md:88` | Untouched |

### 6.3 Retiring IDs breaks citations elsewhere (probe)

`git grep -nE '\b(PIPE|RECOV|CTX)-[0-9]+\b|\b(SEAM-25|REDIR-11|REDIR-25|RETRY-(13|14|27|28|30|31|32|33)|ASYNC-(12|14|15|16))\b' -- ':!docs/product-spec.md'`
at `a204323` → `.claude/skills/java-sdk-checking-style/references/departures.md:106` (`PIPE-29`),
`.claude/skills/java-sdk-designing-code/SKILL.md:22` (`PIPE-29`), `…/designing-code/references/design-rules.md:279`
(PIPE-33), `…/designing-code/references/deciding-once.md:98` (REDIR-11), `…/curating-skills/scripts/skills_lint.py:93`
and `test_skills_lint.py:711` (RECOV-20, as a format sample), `docs/architecture.md:807` (CTX-19),
`docs/codegen/README.md:11` and `docs/codegen/service-method-tiers.md:59,332` (PIPE-13),
`sdk-core/.../instrumentation/LeakDetector.kt:70` (CTX-19).

Probe of the skills lint (`skills_lint.py` checks backticked IDs whose prefix the spec still defines, l.326,
l.543–545): on a `git archive a204323` copy with `git init`, baseline `python3 -I …/skills_lint.py` → 28 findings
(all the absent `styleguide/` submodule). Renaming `PIPE-29`, `PIPE-33`, `REDIR-11` in the copy's spec → **30
findings**, the two new ones `departures.md:106` and `SKILL.md:22: requirement PIPE-29 is not defined`. Renaming
every `PIPE-n` (prefix gone) → **28, no new finding**: the lint goes silent on stale `PIPE-29` citations once the
prefix disappears. So: if new requirements continue the PIPE prefix (PIPE-41+), the lint catches the stale skill
citations; if PIPE is retired entirely, nothing does, and the two skill citations must be swept by hand. The
unbackticked ones (PIPE-33, REDIR-11, PIPE-13, CTX-19) are never checked either way.

### 6.4 Prose, glossary, checklist and index sites in the spec (no IDs of their own)

- Front matter l.9 (prefix legend: CTX, PIPE "stage pipeline", RECOV; add PLUG, CALL, TRUST, EVT), l.11 ("both
  execution-pipeline layers"). §1 l.17 ("a staged request/response pipeline, recovery-aware resilience
  primitives"), l.23 (seam list). §2 l.42 (RETRY-13 "Both retry stacks"). §3 intro l.57 ("plus the async pivot").
  §3.3 heading. §7 intro l.262. §8 intro l.295, §8.3 l.347–351. §9 intro l.355 ("two cooperating stacks … async
  trampoline"), §9.4/§9.5 headings. §10 intro l.391 ("coordinating with the auth pillar via an internal cross-origin
  marker. The async pipeline follows no redirects"). §11 intro l.419, §11.4 heading "The AUTH pillar step". §12
  intro l.447, §12.9 intro l.510. §15 intro l.684 (metrics SPI), §15.10 caveats l.761 (CTX-11, CTX-19, shared retry
  scheduler). §16 intro l.767. §17 intro l.829. §18 intro l.880 (lists virtual threads; cites "§7 / SEAM-17" — §7
  is the execution-context section, a pre-existing wrong cross-reference). §19 intro l.926–928 ("the retry step").
- Glossary: l.1036 canonical completion future; l.1038 cold publisher capture; **l.1042 cross-origin redirect
  marker (delete)**; l.1052 drain-to-cap map (context registries); l.1058 live tail; l.1072 pooled-thread
  poisoning; l.1076 provider/seam; l.1086 retryability; **l.1088 retry-safety (C1)**; **l.1094 transport error
  (C2)**; l.1100 W3C trace context ("the instrumentation context"). New terms: plugin (clashes with SEAM-5's
  "plugin registry"), position, slot, handler, interceptor, `Call`, trusted origin, secret registry, side pipeline,
  event, Monitor.
- Appendix B: l.1150–1151 (OBS-31/32/34), l.1166 (TRANSPORT-4), l.1169 (TRANSPORT-21), l.1171–1178 (B.7 ASYNC),
  l.1182–1183 (XCUT-2/3/4), l.1187 (XCUT-16/17). B has no checklist for PIPE/RECOV/CTX/RETRY/REDIR/AUTH today;
  the new PLUG/CALL/TRUST/EVT sections need one.
- Appendix C: one row per changed ID; l.1203's hand-kept "664 requirements across 19 subsystems" goes stale with
  every phase — derive it (`grep -cE '^\| [A-Z]+-[0-9]+ \|'`) or drop it (CLAUDE.md "Derive counts").

## 7. Other documents: sections describing deleted mechanisms (line numbers at `a204323`)

### `docs/pipelines.md` (662 lines) — rewrite whole (D§11, D§14 phase 6)
Every heading describes deleted code: l.1 title + orientation note l.6–10 · 34 Overview · 52 Key source files ·
71 Architecture · 73 Pipeline Types · 100 Step System · 131 Context Flow · 155 RequestRecoveryChain · 189 Common
request steps · 202 ResponseRecoveryChain · 241 Close ownership · 264 ResponseOutcome · 282 Common response steps ·
291 Common recovery steps · 302 RecoveryChain · 317 Execution flow · 371 Retry (backoff / `Retry-After` math
survives) · 410 RetrySettings · 441 Async Dispatch · 466 Design Decisions · 468 Functional Interfaces · 490
Immutable Pipeline State · 505 Step Ordering and Dependencies · 524 Why ordered stages · 583 Usage Examples (585,
604, 618) · 647 File Index.

### `docs/architecture.md` (854 lines) — rewrite named in D§11
| Heading (line) | What is stale |
|---|---|
| Module Structure (69) | l.82 `http/context`, l.83 stage pipeline, l.88 `AsyncHttpClient`, l.99 `sdk-async-virtualthreads`, l.104/111 transports implement `AsyncHttpClient`, l.128 Java 21 module |
| Authentication (211) | l.229 auth steps |
| Context System (231–252) | whole section (CallContext … ContextStore) → `Call` |
| Pipeline Architecture (253), Stage-based runtime (261), Recovery-aware primitives (287) | whole section → plugins, positions, slots |
| Client Interface (322–351) | `HttpClient` + `AsyncHttpClient`; transports implement both |
| Pagination (352) | table: `Paginator` over `HttpClient`, `AsyncPaginator` over `AsyncHttpClient` → `Sender` |
| Instrumentation (415), Log correlation (435) | metrics in core; MDC propagation "must propagate explicitly" → propagators |
| Data Flow (449): Request Lifecycle (451), Response Lifecycle (482) | diagrams built on DispatchContext, RequestRecoveryChain, ResponseRecoveryChain, ExchangeContext, drain-once logging |
| Zero Dependencies (510) | l.520 `AsyncHttpClient` |
| Cross-Compile Toolchain Discipline (541) | l.544 virtual-threads module |
| Virtual Thread Safety (636) | still true; add `executor(newVirtualThreadPerTaskExecutor())` recipe |
| Cancellation (663–697) | thread-interrupt-only model; add `Call` cancellation, future completion aborts, deadlines |
| Lifecycle (698) | l.700 two transport SPIs; pipeline owns nothing |
| Leak Detection (748) | l.806–807 ContextStore / CTX-19 caveat |
| File Inventory (820) | l.831–839 `http.context`, `http.pipeline`, `pipeline`, `pipeline.step.retry`, `client` rows |

### `docs/http.md` (1033 lines)
| Heading (line) | What is stale |
|---|---|
| Table of Contents (7) | l.29–33 context-system entries |
| Overview (46) | l.65 `http.context` row; l.67 "transport SPIs `HttpClient` / `AsyncHttpClient`" |
| HttpExceptionFactory (374) | l.389–395 `ThrowOnHttpErrorRecovery` in `ResponseRecoveryChain` → `ThrowOnHttpError` plugin |
| Context System (572) with Context Hierarchy (577), CallContext (592), DispatchContext (617), RequestContext (636), ExchangeContext (651), ContextStore (667), Context Flow (696) | delete → `Call` (link to the new pipelines doc) |
| HttpClient Interface (709–748) | `AsyncHttpClient`; OkHttp "async (`Call.enqueue`)"; "Both implement `HttpClient` and `AsyncHttpClient`" → `execute(request, call)` + optional `executeAsync` |
| Operation Input Projection (749) | l.768 `toRequestContext`; l.792–796 operationName on `RequestContext` → `RequestOptions.operationName` |
| Usage Examples: Context lifecycle (978) | delete |
| File Index (1001) | l.1025–1031 context files |

### `docs/http-body-logging-and-concurrency.md` (539 lines)
| Heading (line) | What is stale |
|---|---|
| Table of Contents (6) | l.16 "Drain-Once Strategy" anchor |
| Overview / Key source files (30, 43) | l.50 "Drain-once wrapper … repeatable reads" |
| Body Logging System: Architecture (123, 125) | l.133 drain-once |
| LoggableRequestBody — Tee-Write Strategy (140) | file fast path under logging (#453, BODY-12/17) |
| LoggableResponseBody — Bounded-Capture Strategy (180–243) | rewrite for record-as-read (C5) |
| Logged body size vs. the body the consumer receives (244–282) | l.247–279 `DefaultInstrumentationStep` / `DefaultAsyncInstrumentationStep`, async-only unknown-length skip |
| Reading a Snapshot (283) | snapshot semantics change |
| Double-Checked Locking with Volatile (357) | the drain guard it describes goes |
| Per-Concurrency-Model Guidance (389): Virtual threads (400), Kotlin coroutines (411, l.422 MDC), Reactive streams (425, l.439–440) | adapters and MDC now via propagators |
| Why Not Coroutine Mutex (442) | l.453–454 lists `sdk-async-virtualthreads` |
| Usage Examples: response body logging (494), bounded preview (506), coroutine context (518), reactive context (529) | as above |

### `README.md` (524 lines)
| Heading (line) | What is stale |
|---|---|
| Contents (22) | l.31 "Pipeline stages" link |
| Quick start (38) | l.48 `HttpPipeline.of`, l.56–59 `HttpPipeline.standard` |
| Installation (77) | l.130 `sdk-async-virtualthreads` |
| Design principles (132) | l.135 stages, `insertAfter<T>`/`replace<T>`/`remove<T>`, pillars; l.136 resilience; l.138 two transport seams |
| Modules (140) | l.144 "sync + async pipelines, built-in steps"; l.146 coroutines; l.149 virtual threads; l.150–151 transports implement `AsyncHttpClient` |
| Documentation (158) | l.163 "context system"; l.166 "stages, step composition, async pipeline" |
| Choosing a transport (171, 175) | l.173 `AsyncHttpClient`; l.185 "SDK has DefaultRedirectStep"; l.189 OkHttp async via `enqueue` |
| The full synchronous pipeline (209) | steps appended to `HttpPipelineBuilder` → `install` plugins |
| Asynchronous: `AsyncHttpClient` + `AsyncHttpPipeline` (235) | rewrite → `sendAsync` with an executor; l.251 `toAsync` |
| Kotlin coroutines (254), Reactor (262), Netty (280) | rewrite over `sendAsync` |
| Virtual threads (289) | delete → executor recipe |
| Body logging (299) | record-as-read |
| Stamp a static bearer token (318) | `KeyCredentialAuthStep` → Auth plugin |
| Throw typed exceptions on 4xx / 5xx (326) | `appendStandardResilience`/`throwOnHttpError` → `ThrowOnHttpError` plugin |
| Override the timeout for a single request (341) | `timeout` now whole-call to headers; `attemptTimeout` |
| Page through a cursor-based resource (354) | l.359–371 `Paginator(httpClient = pipeline)`, "The `HttpPipeline` implements `HttpClient`" → `Sender` |
| Find response bodies that are never closed (387) | l.421–422 `ContextStore` caveat |
| Pipeline stages (426) | delete → slot order and positions |
| Package map (442) | l.446 `client`, l.451 `http.context`, l.452 `http.pipeline`, l.453 steps, l.456 pagination, l.457 `operation`, l.458 `pipeline`, l.461 instrumentation, l.464 util |
| Quality gates (495) | l.501 detekt skip list names `sdk-async-virtualthreads` (and CLAUDE.md "Build & Run" says the same) |

## 8. Counts (derived from this file)

Verdict rows in §3 (399 rows, no ID twice):
`awk '/^## 3\./{s=1} /^## 4\./{s=0} s && /^\| [A-Z]+-[0-9]+ \|/' r3-spec-map.md | awk -F'|' '{gsub(/ /,"",$5); print $5}' | sort | uniq -c`
→ **keep 167 · amend 131 · delete 84 · contradiction 17**.

Per prefix (same pipeline, split by prefix): SEAM 18/11/1/0 · HTTP 4/2/0/0 · BODY 12/6/0/4 · CTX 0/3/17/0 ·
PIPE 0/14/26/0 · RECOV 0/4/30/0 · RETRY 19/17/4/5 · REDIR 22/4/2/0 · AUTH 20/18/0/0 · PAGE 7/5/0/0 · SSE 5/4/0/0 ·
SERDE 2/0/0/0 · OBS 4/15/0/0 · CFG 8/1/0/0 · TRANSPORT 20/8/0/2 · ASYNC 8/9/4/1 · XCUT 12/8/0/4 · NFR 6/2/0/1
(keep/amend/delete/contradiction). The fully-covered prefixes (SEAM, CTX, PIPE, RECOV, RETRY, REDIR, AUTH,
TRANSPORT, ASYNC, XCUT) each sum to their distinct-ID count in §1.2.

Proposed new requirements in §4:
`awk '/^## 4\./{s=1} /^## 5\./{s=0} s && /^\| [A-Z]+-[0-9]+ \| (MUST|SHOULD|MAY) \|/' r3-spec-map.md | wc -l` → **99**
(PIPE 20, CALL 17, PLUG 16, EVT 13, TRUST 6, AUTH 5, TRANSPORT 4, ASYNC 3, BODY 3, NFR 3, OBS 3, RETRY 3, REDIR 2,
SSE 1). Gaps flagged inside them: PLUG-8 (unknown SDK version, pre-release ordering), PLUG-15 (what makes a plugin
"built-in"), PLUG-16 (non-`IOException` failures bypass `onFailure`), CALL-7 (pooled-thread poisoning), CALL-13
(secret check on the side pipeline), CALL-16 (event-loop detection), CALL-17 (`attempt`/`hop` semantics), TRUST-6
(query-borne secrets), PIPE-59 (interrupting a parked sync caller), CTX-14 (plugin access to trace identity),
OBS-20 (a throwing raw `EventSink`).
