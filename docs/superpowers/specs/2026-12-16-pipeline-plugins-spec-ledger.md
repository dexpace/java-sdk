# Pipeline plugins — `docs/product-spec.md` ledger

**Date:** 2026-12-16 · **Checked against:** `a204323` (`origin/main`; `git diff --stat a204323 -- docs/product-spec.md`
prints nothing at the design's head) · **Status:** draft, approved with the system design it belongs to; the rows that
depend on a decision the design marks **needs maintainer confirmation** say so and are applied only once it is given ·
**Belongs to:** `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (the *design*), whose §9.1 defers
every requirement's verdict and text to this file.

This ledger decides, for every requirement of `docs/product-spec.md` the redesign reaches, whether it is kept, amended,
deleted or moved, and gives the final text of every amended and new requirement. The slice that changes a behaviour
applies the rows for it in the same commit (design SD-2, SD-4's spec ownership table); the texts below are applied
verbatim.

**Deleted identifiers are never reused.** A deleted ID keeps its row in the new Appendix D ("Retired requirements") with
its successor, so a test, issue or skill that cites it still resolves, and no new requirement takes a retired number.

## Selection

The verdict rows of §2 are the union of three selections, all at `a204323`:

1. Every requirement of the ten prefixes whose subsystems the redesign rewrites:
   `grep -E '^\| (SEAM|CTX|PIPE|RECOV|RETRY|REDIR|AUTH|TRANSPORT|ASYNC|XCUT)-[0-9]+ \|' docs/product-spec.md | wc -l`
   → 311.
2. Every other requirement defined in a section the design §9.1 rewrites whole (§2, §4.5, §6.2, §6.5–§6.6, §12.9,
   §13.3, §13.7, §15.4–§15.10, §16.3–§16.5, §20.1–§20.4) → 94:

   ```bash
   awk '/^## /{s=($2=="2.")} /^### /{s=($2 ~ /^(4\.5|6\.2|6\.5|6\.6|12\.9|13\.3|13\.7|15\.([4-9]|10)|16\.[345]|20\.[1-4])$/)}
        /^## Appendix/{exit} s' docs/product-spec.md |
     grep -oE '\*\*[A-Z]+-[0-9]+( / [A-Z]+-[0-9]+)*\*\*( / \*\*[A-Z]+-[0-9]+\*\*)* \(\*\*(MUST|SHOULD|MAY)|\*\*[A-Z]+-[0-9]+ \((MUST|SHOULD|MAY)' |
     grep -oE '[A-Z]+-[0-9]+' | grep -vE '^(SEAM|CTX|PIPE|RECOV|RETRY|REDIR|AUTH|TRANSPORT|ASYNC|XCUT)-' | sort -u | wc -l
   ```

3. 47 requirements elsewhere that name a mechanism the design deletes or changes, or that the design cites (each row's
   reason names which): HTTP-3/5/6/52, BODY-6/7/9/12/30/31/34/36, PAGE-3/6/10/13/19/23/36, SSE-2/3/12/14,
   SERDE-27/28, OBS-10/12/17/18/19, CFG-3/5/32/35/36, NFR-10/11/15, IO-1/20/21/22/23/24/37/38/40. They were found by
   reading the Appendix C rows a keyword search for the redesigned mechanisms returns, and every ID the design cites
   (`grep -oE '\b[A-Z]+-[0-9]+\b' docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md | sort -u`).

Each row of §2 is one ID; `grep -cE '^\| [A-Z]+-[0-9]+ \| (keep|amend|delete|move) \|'` over this file counts them (§5).

## How the ledger is applied

- **Body.** An `amend` or `move` row's text replaces that ID's statement, rationale and conformance note in the body;
  a `delete` row removes them; a `keep` row changes nothing. Where one bullet defines several IDs, each ID's segment is
  replaced or removed on its own, and a bullet left with no ID is removed. An ID stated in two places (RETRY-1 and
  RETRY-13 appear in §2 and §9) is amended where the row says. Texts use the bullet style of the section they land in:
  `**ID** (**LEVEL**): … *Rationale:* … *Conformance:* …` in §2–§11, `**ID (LEVEL).** … *Rationale: …* *Conformance:
  …*` in §12–§20.
- **Appendix C.** For every `amend`, `move` and new row, the index row becomes `| ID | LEVEL | <label> | <statement> |`,
  the statement being the body text before *Rationale*; `delete` rows leave the index; `keep` rows are unchanged
  (their index text was read for this ledger and names nothing the redesign removes). Labels are today's, except: PIPE
  "Pipeline runtime", PLUG "Plugins and ordering", CALL "The call", TRUST "Trusted origins and the secret check", EVT
  "Events and Monitor", REDIR "Redirect handling", RECOV "Built-in request plugins (carried over from the retired
  recovery chain)". The CTX label goes with its last row. New prefixes sit where their section falls: CALL after BODY,
  PLUG after PIPE, TRUST after REDIR, EVT after OBS. The line "This index lists 664 requirements across 19
  subsystems" becomes "`grep -cE '^\| [A-Z]+-[0-9]+ \|' docs/product-spec.md` counts its rows." (design SD-89).
- **Appendix D — Retired requirements** (new): one row per `delete` row of §2, `| ID | successor | reason |`, the
  successor and reason being this ledger's.
- **Appendix B.** A checklist item drops a deleted ID and names its successor when the successor exercises the same
  behaviour. New sections B.10 The call (CALL), B.11 Pipeline runtime and plugins (PIPE-41…61, PLUG), B.12 Trusted
  origins (TRUST), B.13 Events and Monitor (EVT) hold one item per new requirement, worded as its conformance note
  followed by the ID. The new OBS, BODY, SSE, PAGE, TRANSPORT, ASYNC and NFR rows join their prefix's checklist the
  same way; the new RETRY, REDIR and AUTH rows stay without one, as every row of those prefixes is at base.
- **Appendix A.** The glossary changes of §1.3 apply.

---

## 1. Section map

### 1.1 Today's sections and their fate

Section numbering §1–§20 is kept (design SD-89). "Rows" names the IDs the section gains or loses; a section not listed is
unchanged.

| § at `a204323` | Title at `a204323` | Fate | At the head |
|---|---|---|---|
| Front matter | Status, audience, how to read, scope | rewritten in part | prefix legend and scope sentence of §1.2 |
| 1 | Product Overview | prose rewritten | §1.2 |
| 2 | Architectural Principles | kept; rows amended | SEAM-2, SEAM-13, RETRY-13 amended; the "Security by default" and "Cancellation correctness" sentences of §1.2 |
| 3.2 | The synchronous transport seam | rewritten | "The transport seam": SEAM-11, SEAM-12, SEAM-16 |
| 3.3 | The asynchronous transport seam and the canonical pivot | rewritten | "The asynchronous front door and the canonical pivot": SEAM-17, SEAM-18, SEAM-30 |
| 3.5 | The operation-input projection seam | amended | SEAM-28 (index-only at base) joins the body |
| 3.7 | Resource ownership: bring-your-own vs SDK-managed | amended | SEAM-14, SEAM-24 amended; SEAM-25 deleted |
| 4.5 | Request options (operational overrides) | rewritten | HTTP-34, HTTP-35 |
| 6.1 | Request body production and replayability | amended | BODY-36 deleted |
| 6.2 | The three re-send gates | rewritten | BODY-4, BODY-5 |
| 6.5 | Request-body logging (tee-on-write) | amended | "Request-body logging": BODY-17 amended, BODY-41 new |
| 6.6 | Response-body logging (drain-once, two regimes) | rewritten | "Response-body logging (record as read) and bounded read-ahead": BODY-38, BODY-24, BODY-25, BODY-26, BODY-27, BODY-29, BODY-39, BODY-40; BODY-22, BODY-23, BODY-28 deleted |
| 6.7 | Bounded error-body buffering and preview | amended | BODY-31, BODY-34 reworded |
| 7 | Execution Context Model (7.1–7.5) | replaced | "The Call": 7.1 Identity and attempts (CALL-1, CALL-2, CALL-3, CALL-17), 7.2 Deadlines (CALL-4, CALL-5, CALL-18), 7.3 Cancellation (CALL-6, CALL-7), 7.4 Waits (CALL-8, CALL-9), 7.5 Context propagation (CALL-10, CALL-11), 7.6 Executors, forks and side requests (CALL-12…16); every CTX row deleted |
| 8 | Execution Pipelines (8.1–8.3) | replaced | "Pipeline Runtime and Plugins": 8.1 The pipeline runtime (PIPE-41…61 with PIPE-10, PIPE-14, PIPE-37 amended), 8.2 Plugins and ordering (PLUG-1…17, then RECOV-32 and RECOV-33 under the label "Built-in CALL plugins"); 8.3 deleted with the recovery chain |
| 9.1 | The two independent axes | rewritten | RETRY-47 new |
| 9.2 | Backoff and pacing | amended | rows of §2 |
| 9.3 | Cancellation, timeout, and the wait | rewritten | "Cancellation, deadlines, and the wait" |
| 9.4 | Budgets, classification, and the two-stack reconciliation | rewritten | "Budget, give-up, and the suppressed trail": RETRY-46 new |
| 9.5 | The async trampoline and configurable knobs | rewritten | "Options, events, and defaults": RETRY-48, RETRY-49, RETRY-50 new |
| 10.1 | Which codes are followed and how method/body change | amended | REDIR-5 amended, REDIR-31 new |
| 10.2 | Credential hygiene and cross-origin | rewritten | "Trusted origins and the secret check": REDIR-7, REDIR-8, REDIR-9, REDIR-10, REDIR-12, REDIR-13, REDIR-24, then TRUST-1…10; REDIR-11 deleted |
| 10.3 | Resolution, loops, hops, and lifecycle | amended | rows of §2 |
| 10.4 | Predicates, options, and observability | amended | REDIR-29, REDIR-30 new |
| 11.1 | The descriptor/resolver model | rewritten | "Security requirements and selection" |
| 11.2 | Credentials | rewritten | "Credentials and authenticators": AUTH-8…11, then AUTH-39, AUTH-41…45 |
| 11.3 | Challenge parsing and handlers | amended | AUTH-26 amended |
| 11.4 | The AUTH pillar step | rewritten | "The Auth slot": AUTH-27…37, AUTH-40; AUTH-38 deleted |
| 12.1, 12.7, 12.8 | Views…; Built-in strategies; Request rewriting | amended | PAGE-36; PAGE-19; PAGE-23, PAGE-37 new |
| 12.9 | Asynchronous paging | rewritten | rows of §2 |
| 13.1, 13.2 | Line and field parsing; Dispatch and end-of-stream | amended | SSE-2, SSE-12; SSE-14 |
| 13.3 | Reader statefulness and ownership | rewritten | SSE-16 amended, SSE-42 new |
| 13.7 | Toolkit boundaries and backpressure | rewritten | SSE-39 amended |
| 15.3 | Redaction policy | amended | OBS-17, OBS-18 |
| 15.4, 15.5 | Failure containment; Tracing | rewritten | OBS-20; OBS-24, OBS-25 |
| 15.6 | Trace context (W3C) | rewritten | "Trace identifiers (W3C)": OBS-26 amended, OBS-27 deleted |
| 15.7 | HTTP-tracer vocabulary | rewritten | "Tracer callback contract": OBS-30; OBS-28, OBS-29 deleted |
| 15.8 | Metrics | rewritten | OBS-31, OBS-32 amended; OBS-33 deleted |
| 15.9 | Log level, body preview, and event vocabulary | rewritten | "Log level, body preview, spans, and log events": OBS-34, OBS-36, OBS-37, OBS-39 amended; OBS-44…46 new |
| 15.10 | Resource leak detection | rewritten | OBS-41…43 amended; caveat prose of §1.2 |
| — | — | new | 15.11 "Events and Monitor": EVT-1…14 |
| 16.3 | Immutability and derivation | amended | CFG-13 deleted; CFG-14, CFG-37 amended |
| 16.4 | Clock and async primitives | amended | CFG-18 deleted; CFG-20 amended |
| 16.5 | Proxy model | amended | CFG-28 amended |
| 17 | Transport Adapter Conformance Contract | rewritten | intro of §1.2; 17.1 TRANSPORT-1 amended, TRANSPORT-35 new; 17.2 "Cancellation, deadlines, and timeout classification": TRANSPORT-3, -4, -5, -7, -9 amended, TRANSPORT-31, -32, -33, -36 new, TRANSPORT-8 deleted; 17.3 TRANSPORT-12; 17.4 TRANSPORT-17; 17.5 TRANSPORT-20, -21, -23 amended, TRANSPORT-34, -37 new |
| 18 | Asynchronous Runtime Adapter Contract | rewritten | "Asynchronous Front Door and Runtime Adapter Contract", intro of §1.2; 18.1 ASYNC-23 new; 18.4 ASYNC-14 deleted; 18.5 "Executors and lifecycle": ASYNC-15, -16 deleted, ASYNC-17 amended, ASYNC-24 new; 18.6 ASYNC-18 deleted, ASYNC-25, -26 new |
| 19.1–19.5, 19.7 | Cross-cutting sections | amended | rows of §2; the intro sentence of §1.2 |
| 20.3 | Enforced quality gates | amended | NFR-17 amended; NFR-18, NFR-20 new |
| 20.4 | Dead-code elimination survival | amended | NFR-8 amended |
| 20.6 | Concurrency-model agnosticism | amended | NFR-19 new |
| App. A | Glossary | amended | §1.3 |
| App. B | Conformance Test Checklist | amended | "How the ledger is applied" |
| App. C | Consolidated Normative Requirement Index | amended | "How the ledger is applied" |
| — | — | new | Appendix D "Retired requirements" |

### 1.2 Prose replacements

Each replacement below substitutes the named sentence or paragraph; prose not named is unchanged unless a row of §2
deletes what it cites.

- **Front matter, prefix legend** (the sentence starting "The prefix names the subsystem"): "The prefix names the
  subsystem the requirement originates in: `SEAM` (extension model), `HTTP` (wire model), `IO` (streaming), `BODY`
  (payload lifecycle), `CALL` (the call), `PIPE` (pipeline runtime), `PLUG` (plugins and ordering), `RECOV` (built-in
  request plugins carried over from the retired recovery chain), `RETRY` (resilience), `REDIR` (redirects), `TRUST`
  (trusted origins and the secret check), `AUTH` (authentication), `PAGE` (pagination), `SSE` (server-sent events),
  `SERDE` (serialization), `OBS` (instrumentation and observability), `EVT` (events and `Monitor`), `CFG`
  (configuration), `TRANSPORT` (transport adapter contract), `ASYNC` (asynchronous front door and runtime adapter
  contract), `XCUT` (cross-cutting invariants), and `NFR` (quality bar). Retired identifiers, every `CTX` row among
  them, are listed in Appendix D with their successors and are never reused."
- **Front matter, scope**: "…the immutable HTTP domain model, the byte-streaming and body-lifecycle contracts, the call
  (§7), the pipeline runtime and its plugins (§8), and the resilience concerns built as plugins on it: retry, redirect
  following with the trusted-origin rules, and authentication. It then covers …" (the rest of the sentence unchanged).
- **§1, first paragraph, second sentence**: "Its core supplies immutable wire models, a plugin pipeline that one engine
  runs for blocking and asynchronous callers alike, built-in resilience plugins, and a small set of narrow abstractions;
  it does not itself open sockets, encode JSON, or read bytes off a stream."
- **§1, fourth paragraph**: "…a byte-stream provider, a transport (a blocking operation with an optional non-blocking
  one), a wire codec, and an operation-input projection (**SEAM-2**) … The async-runtime concern is deliberately *not*
  a core interface: it is decoupled through the pipeline's asynchronous front door, whose canonical dependency-free
  future every ecosystem adapter bridges to and from (**SEAM-17**)."
- **§2, "Security by default" bullet**: "Credentials are transport-scoped and never stamped over plaintext
  (**AUTH-28**); a request to an origin the call does not trust carries none of the registered secrets (**TRUST-3**),
  and redirects strip credentials (**REDIR-7**, **REDIR-9**, **REDIR-8**); …" (the rest unchanged).
- **§2, "Cancellation correctness"**, second bullet: "Cancellation is terminal and non-retryable, and MUST be told apart
  from a retryable timeout out-of-band, by the call's flags, never by matching an error message (see §7, **CALL-6**,
  **RETRY-23**, **RETRY-24**)."
- **§3 intro**: "…rests on a fixed, small set of interface seams plus the asynchronous front door."
- **§7 intro**: "A call is one logical request, from `send` or `sendAsync` to its final response or failure, across
  redirects, retries, waits and authentication replays. Its state lives in exactly one call object that the runtime
  creates and hands to every hook, interceptor, authenticator and transport; no thread-bound or process-wide call state
  exists."
- **§8 intro**: "A pipeline is built once from a transport, plugins and handlers, and one engine runs every call
  through it, for blocking, executor-based and adapter callers alike. §8.1 fixes the runtime's shape, front doors and
  response ownership; §8.2 fixes how plugins compose and are ordered."
- **§9 intro**: "Retry is automatic, safety-gated re-execution of a failed exchange, run by the runtime's Retry slot
  and configured by the Retry plugin. One status classifier, one backoff calculator and one pacing-header parser serve
  every caller, blocking and asynchronous alike. A port should preserve the single-sourcing, the two-axis eligibility
  model, the deadline-aware give-up and the interruptible, non-pinning wait."
- **§10 intro**: "Redirect following is the runtime's Redirect slot, configured by the Redirect plugin; it is on by
  default for every caller (**PIPE-47**) and wraps Retry, the ATTEMPT handlers and Auth (**REDIR-24**). Which requests
  may carry secrets is the trusted-origin rule of §10.2, which also governs paginated, nested and side requests."
- **§10.2 intro** (new): "A call trusts the origin of the request it was given and the origins the application named;
  a request bound anywhere else carries none of the registered secrets, whoever added them."
- **§11 intro**: "Authentication has two halves: a security requirement that says which schemes a call needs (§11.1),
  and authenticators that put credentials on the wire and answer challenges, run by the runtime's Auth slot
  (§11.2–§11.4). A port must preserve the security invariants (never leak credentials over plaintext or to an untrusted
  origin, unpredictable Digest cnonce, secret redaction), the deterministic selection, and the challenge lifecycle."
- **§12.9 intro**: "The async engine drives the walk over `sendAsync` futures without blocking a thread per page."
- **§15 intro**: "an HTTP-shaped tracer vocabulary, a metrics SPI with an inert no-op default" becomes "typed call events
  with a subscribing `Monitor` (§15.11)", and its last sentence becomes "**That last guarantee is asymmetric:**
  log-emission, event-sink and subscriber failures are caught and logged, whereas tracer calls are NOT defensively
  wrapped — their safety rests on the contract that tracer callbacks never throw (OBS-30). A port MUST either honour
  that contract or add its own guards."
- **§15.10, detection caveats**: the sentence "In particular, a response whose call context was never closed stays
  pinned by the context store (CTX-11, CTX-19) and is reported only after that context is evicted past the store's
  cap." is deleted; "as the shared retry scheduler does (RETRY-45)" becomes "as any daemon thread that is never stopped
  does"; "(the logging wrapper, BODY-23)" becomes "(the logging observer, BODY-38)".
- **§15.11 intro** (new): "Events are the typed, extensible vocabulary in which the runtime, its plugins and
  transports report what a call did; `Monitor` is the built-in plugin through which an application subscribes to
  them. Core code raises an event only when a sink observes it, so an unobserved event costs nothing."
- **§17 intro**: "…classifies cancellation, deadline, timeout, and no-response failures into the SDK's canonical
  exception contract by the call's flags; propagates the call's cancellation into the native client; …" (the rest
  unchanged, "disables the native client's own redirect/retry" now covering BYO clients, TRANSPORT-35).
- **§18 intro**: "This defines the portable contract of the pipeline's asynchronous front door, `sendAsync`, and of the
  adapters that bridge it to a host runtime's primitives. The interchange point is one canonical completion future
  (**SEAM-17**) that carries exactly one success value or one failure; every ecosystem facade (coroutines, reactive
  Mono/Flux, event-loop futures) bridges to and from it, and virtual threads are an executor choice, not an adapter."
- **§19 intro, second paragraph**: "A load-bearing subtlety a porter will otherwise get wrong: a protocol error carries
  a baked retryability flag, AND the retry layer decides protocol errors through its predicate, whose default consults
  the same classifier but which a caller may replace. The predicate is what the retry layer actually consults; the two
  are distinct notions (XCUT-5 vs XCUT-7)."

### 1.3 Glossary changes (Appendix A)

Deleted: **Cross-origin redirect marker** (REDIR-11 is deleted).

Amended (the full replacement entry):

- **Canonical completion future.** The single dependency-free async value type that carries exactly one success value
  or one failure, returned by the pipeline's `sendAsync`, and the interop pivot every ecosystem adapter bridges to and
  from (JVM reference: `CompletableFuture`).
- **Cold publisher / per-subscription capture.** A reusable async object that issues its request, and captures the
  caller's context, on each subscription rather than once at assembly time.
- **Live tail.** On a read-ahead preview (`peek`, BODY-24), the still-open original body retained after the prefix
  was captured, carrying the un-buffered remainder and readable exactly once.
- **Origin tuple (RFC 6454).** The (scheme, host, effective-port) triple. Two URLs share an origin iff all three match
  after folding the ASCII letters of scheme and host to lower case, with the scheme's default port filled in; no other
  case mapping, IDNA conversion or trailing-dot removal applies (TRUST-1). Whether a request may carry secrets is judged
  against the call's trusted set, never against the previous hop.
- **Pooled-thread poisoning.** The failure mode where an interrupt aimed at a cancelled call reaches a worker after it
  has returned to its pool and picked up unrelated work; prevented by the handshake of ASYNC-4, which also never clears
  an interrupt the call did not deliver.
- **Retryability.** Whether a failure condition is transient — for a protocol error decided by the retry layer's
  predicate (by default the status classifier); for a transport error, transient while the call has time left. The
  call deadline passing is never transient.
- **Retry-safety.** Whether it is safe to replay a specific request, decided by the retry layer from method idempotency
  or the configured idempotency header (body-less) or body replayability (body-bearing); orthogonal to retryability.
- **Transport error.** A failure that produced no response (connect refused, DNS/TLS failure, read timeout, peer
  reset, an attempt deadline passing); belongs to the runtime's I/O-error family and is retryable at the error level.
  The call deadline passing is not a transport error (XCUT-4).
- **W3C Trace Context.** The interoperable trace-correlation format a span's identifiers follow: a 32-hex trace id and
  a 16-hex span id, with reserved all-zero invalid sentinels (OBS-26).

New:

- **Attempt, hop.** A hop is one redirect step of a call, counted from 0; an attempt is one transport send Retry
  started within the current hop, counted from 1 and restarting on each hop; an authentication replay is not an
  attempt (CALL-17).
- **Call.** The one per-call object the runtime creates for a `send` or `sendAsync` and hands to every hook,
  interceptor, authenticator and transport: identity, options, attempt and hop, deadlines, cancellation, captured
  context, waits, forks, side requests, events and abort hooks (CALL-1).
- **Call deadline, attempt deadline.** The instant the call's `timeout` ends (until the final response's headers) and
  the instant the current attempt's `attemptTimeout` ends (until that attempt's headers) (CALL-4).
- **Event.** A typed, identity-keyed definition with a payload type, raised through the call to the pipeline's event
  sinks only when one observes it (EVT-1, EVT-2).
- **Hook.** A non-blocking handler a plugin or the application registers at a position for one event: a request, a
  response or a failure (PLUG-3).
- **Interceptor.** A handler that wraps the rest of its position through `proceed`, may block, and holds its thread for
  the downstream duration (PLUG-3, PLUG-4).
- **Monitor.** The built-in plugin through which an application subscribes to events at run time (EVT-8).
- **Plugin.** A unit of pipeline behaviour with a reverse-DNS id that registers handlers, propagators, secrets and
  event sinks when the pipeline is built (PLUG-1); unrelated to a seam's provider registry (SEAM-5).
- **Position.** Where a handler runs: CALL, once per call outside Redirect and Retry, or ATTEMPT, on every attempt and
  hop inside them (PLUG-2).
- **Secret registry.** The header and query-parameter names whose values a request to an untrusted origin never
  carries and logs and events never print (TRUST-2).
- **Side pipeline.** The pipeline a handler's own requests run through: the main pipeline's transport, Redirect, Retry,
  Logging and secret check, with no Auth and no handlers (CALL-13).
- **Slot.** One of the four runtime-owned loops, Redirect, Retry, Auth and Logging, configured only by the SDK's own
  plugins (PIPE-46, PLUG-15).
- **Trusted origin, trusted set.** The origin of a call's trust root plus the origins the application named with
  `trustOrigin` (TRUST-1).

---

## 2. Verdicts on today's requirements

Columns: the ID; its verdict; the design decisions and sections behind it; for `amend` the full replacement text, for
`move` the new location and its text, for `delete` the reason and the successor that carries what survives (Appendix D
takes both), for `keep` why nothing changes. "Waits on SD-n" marks a row applied only once that decision is confirmed;
if it is refused, the row stays as at `a204323`.

### 2.1 §2 Architectural Principles and §3 Pluggable Seams

| ID | Verdict | Design | Text, reason or new location |
|---|---|---|---|
| HTTP-1 | keep | — | Immutable models are unchanged. |
| HTTP-2 | keep | SD-100 | Builder construction is unchanged; the shared contract only changes package. |
| HTTP-9 | keep | SD-55 | The idempotent set stays single-sourced (`IDEMPOTENT_METHODS`); the idempotency header is a separate retry-safety input (RETRY-5), not a member of the set. |
| SEAM-1 | keep | §1.1, §5.1 | The engine uses only the standard library's coroutine intrinsics; the core gains no runtime dependency. |
| SEAM-2 | amend | SD-14, SD-29, SD-103 | **SEAM-2** (**MUST**): Each external concern that has a core-owned contract MUST be exposed as exactly one narrow interface — the enumerated seams are byte-stream provider, transport (a blocking `execute(request, call)` with an optional non-blocking `executeAsync`), wire codec, and operation-input→request projection — and the core MUST NOT reference any concrete implementation of a seam by name. The asynchronous-runtime concern is not a seam: it is the pipeline's asynchronous front door (SEAM-17) plus out-of-core adapter modules, and plugins are the pipeline's extension model (§8.2), not seams. *Rationale:* one seam per concern keeps the dependency surface flat and each capability independently replaceable. *Conformance:* substitute a fake implementation of each seam and confirm the core operates unchanged. |
| SEAM-13 | amend | SD-27, SD-29 | **SEAM-13** (**SHOULD**): A transport SHOULD make the call's cancellation reach the network: a blocking `execute` SHOULD register its native abort through the call's abort hook (TRANSPORT-33) and honour thread interruption during blocking I/O, and a non-blocking `executeAsync` SHOULD treat the call's cancellation as a best-effort abort of the in-flight exchange that releases its sockets and descriptors. *Rationale:* cancellation must reach the network layer to free resources promptly. *Conformance:* cancel a call parked in a blocking send and assert it unwinds and the native abort fired; cancel a call awaiting `executeAsync` and assert the native exchange is aborted. |
| SEAM-29 | keep | SD-100 | The shared `Builder<T>` contract survives in the root package, a location the requirement does not name (#470's deletion of it is not adopted). |
| SEAM-3 | keep | — | Byte-stream provider untouched. |
| SEAM-4 | keep | — | Byte-stream provider untouched. |
| SEAM-5 | keep | SD-35 | Provider discovery untouched; plugins are never discovered through `ServiceLoader`. |
| SEAM-6 | keep | — | Provider install untouched. |
| SEAM-7 | keep | — | Provider caching untouched. |
| SEAM-8 | keep | — | Provider swap warning untouched. |
| SEAM-9 | keep | — | Provider registry concurrency untouched. |
| SEAM-10 | keep | — | Provider de-duplication untouched. |
| SEAM-11 | amend | SD-29, SD-45 | **SEAM-11** (**MUST**): The transport MUST be a single-operation contract: given one request and its call, produce one response, and MUST NOT pre-buffer the response body — the caller owns reading and closing it. Per-call options do not reach a transport; their effect arrives through the call (its remaining time and its cancellation). `execute(request)` MUST behave exactly as `execute(request, Call.NONE)`, and a transport that delegates to another MUST pass the call it received unchanged, never `Call.NONE`, so a nested pipeline inherits the outer call's trust, deadline and cancellation (TRUST-8). *Rationale:* keeping the seam to "send one, get one" is what lets pipelines, retry, auth, and logging be built above it. *Conformance:* a single-method lambda works as a transport; `execute(request)` and `execute(request, Call.NONE)` behave identically; a delegating transport hands its delegate the same call object. |
| SEAM-12 | amend | SD-29 | **SEAM-12** (**MUST**): A transport MUST be safe for concurrent calls through `execute` and `executeAsync` alike, with all per-request state confined to locals, the returned response graph, or the returned stage's completion graph. *Conformance:* fire many concurrent requests through one transport, through each member it implements, and assert no cross-talk. |
| SEAM-16 | amend | SD-29, SD-33 | **SEAM-16** (**MUST**): A transport's `executeAsync` MUST return null when the transport cannot run that call without blocking the caller (the runtime then calls `execute` in a blocking region, TRANSPORT-34); a non-null stage MUST complete either with a non-null response, which the caller owns closing, or exceptionally, never successfully with a null value. *Rationale:* a null success is a latent dereference at every call site. *Conformance:* an implementation whose stage completes with null is non-conformant; `executeAsync` of a transport that only blocks returns null. |
| SEAM-17 | amend | SD-14, SD-27, SD-79, SD-85 | **SEAM-17** (**SHOULD**): The asynchronous contract SHOULD be expressed in terms of one canonical, dependency-free async primitive (a future completing with a value or exceptionally), returned by the pipeline's `sendAsync` front door; ecosystem facades (coroutines, reactive streams, event-loop futures) SHOULD be separate adapter modules that build on `sendAsync` and translate success, failure and cancellation both ways, every completion of the future aborting the call (ASYNC-3). Virtual threads need no adapter: they are an executor the caller gives the pipeline. *Rationale:* a lowest-common-denominator pivot lets every async ecosystem interoperate through one point instead of the core depending on any one runtime. *Conformance:* each adapter translates success, exceptional completion, and cancellation of the pivot into its ecosystem's equivalents and back. *Reference implementation: the pivot is `java.util.concurrent.CompletableFuture`.* |
| SEAM-18 | amend | SD-14, SD-26, SD-53, SD-79; design §3 row 12 | **SEAM-18** (**MUST**): The core MUST have no default executor or scheduler and MUST NOT run blocking work on a shared fork/join-style or event-loop pool: `sendAsync` runs on the executor the call or the pipeline was given and fails fast without one (PIPE-42), and an event-loop executor is rejected (CALL-16). An adapter MAY default to its library's pool designated for blocking work (an elastic I/O pool, ASYNC-24), never to a fork/join or event-loop pool. A blocking caller whose call suspends MUST keep the guarantees of the blocking bridge it replaces: interruption aborts the call and surfaces an interrupted-I/O error with the flag restored (PIPE-59), the original failure is surfaced unwrapped, and per-call options reach the call unchanged. *Rationale:* a blocking call on a shared compute or event-loop pool starves it. *Conformance:* `sendAsync` with no executor anywhere throws before any send; each adapter's default executor is a blocking-designated pool; interrupting a blocking caller parked on a suspended call aborts it and leaves its flag set. |
| SEAM-30 | amend | SD-25, SD-27, SD-51, SD-80 | **SEAM-30** (**MUST**): On any path where a send produces a response no caller will receive — the `sendAsync` future was completed or cancelled first (the completion race), the call was cancelled or its deadline passed while a transport stage was in flight, a fork or its side request was abandoned, or an adapter's own primitive was cancelled — the producer MUST close that orphaned response so its connection or descriptor is not leaked. *Rationale:* the caller-closes rule cannot apply to a value no caller receives. *Conformance:* cancel the future before an in-flight send completes, then let it produce a response, and assert it is closed exactly once and never surfaces; repeat for an abandoned fork's side request and for a coroutine cancelled while awaiting. |
| SEAM-19 | keep | — | Serde seam untouched (#456 is a non-goal). |
| SEAM-20 | keep | — | Serde untouched. |
| SEAM-21 | keep | — | Serde untouched. |
| SEAM-22 | keep | — | Serde untouched. |
| SEAM-23 | keep | — | Serde untouched. |
| SEAM-26 | keep | — | Projection untouched. |
| SEAM-27 | keep | — | Projection untouched. |
| SEAM-28 | amend | SD-88 | Joins the §3.5 body (index-only at base). **SEAM-28** (**MAY**): The operation projection MAY carry a stable operation identifier for instrumentation and tracing; when present, generated code passes it as the call's `operationName` option (HTTP-34), where it names the call span and every call event, and it MUST NOT affect the assembled request's URL, headers, or body. *Conformance:* a projection with an operation id assembles an identical request with and without it; the call's events carry the id. |
| SEAM-14 | amend | SD-29, SD-104; PIPE-45 | **SEAM-14** (**MUST**): The transport seam MUST be closeable, and its close MUST be (1) idempotent, (2) ownership-aware — only resources the transport itself created are released, and a caller-supplied client or executor is NEVER touched — and (3) interrupt-safe. The SPI's close defaults to a no-op, so a lightweight transport needs none; a pipeline owns no resources and has no close (PIPE-45). *Rationale:* closing a caller's shared client would break the rest of their application. *Conformance:* build a transport over a BYO client, close the transport, assert the BYO object is still usable; build an SDK-managed transport, close it, assert the owned pool, executor or scheduler is released. |
| SEAM-15 | keep | — | Post-close behaviour stays undefined; one transport seam has the same latitude. |
| SEAM-24 | amend | SD-47, SD-48, SD-82 (waits on SD-82) | **SEAM-24** (**SHOULD**): Logging and diagnostic context SHOULD cross every thread hand-off of a call through the core's context propagators (CALL-10), not through copies an adapter keeps; an adapter SHOULD let the core capture on the thread that subscribes or calls, and SHOULD map cancellation in both directions per its ecosystem's idiom (ASYNC-6). A reactive subscriber's own context is not mapped to thread-locals (ASYNC-10). *Conformance:* set a diagnostic value, run an async request through each adapter, and assert a hook running on an executor thread sees it; cancel from each side and assert the other observes it. |
| SEAM-25 | delete | SD-79, SD-85 | Its only subject, the virtual-threads adapter's owned executor, is deleted with `sdk-async-virtualthreads`; no adapter owns an executor and the pipeline owns none. Successor: SEAM-14, PIPE-45. |

### 2.2 §4 Core HTTP Domain Model

| ID | Verdict | Design | Text, reason or new location |
|---|---|---|---|
| HTTP-3 | keep | SD-16, SD-101 | `RequestOptions` keeps a builder and a pre-filled `newBuilder()`; nested `X.Builder` names change no rule. |
| HTTP-5 | keep | SD-75 | The rule the new collection accessors follow (`SecurityRequirement.alternatives`, `TokenRequest.scopes`, payload fields). |
| HTTP-6 | keep | SD-16 | Operational knobs still live outside the wire model, in `RequestOptions`. |
| HTTP-34 | amend | SD-16, SD-17, SD-88 | **HTTP-34** (**MUST**): Request options MUST model per-call operational overrides that are NOT part of the wire form: `timeout` (the whole call until the final response's headers, across redirects, retries and waits, CALL-4), `attemptTimeout` (each attempt until its headers), `maxRetries`, `security` (the call's security requirement, AUTH-2), `operationName` (advisory: it labels the call span and events and never alters the request), and typed attributes keyed by identity-compared keys whose values are checked against the key's type on read. Every field MUST default to an absent "use the pipeline default" value, and a canonical EMPTY instance overrides nothing; options merge per field (PIPE-48). *Rationale:* operational knobs live outside the wire model (HTTP-6), and typed keys cannot collide between plugins. *Conformance:* EMPTY has every field absent and no attribute; two keys with one name are distinct; a value of the wrong type stored through a raw key fails on read; a built options is unaffected by later builder mutation. |
| HTTP-35 | amend | SD-16, SD-98 | **HTTP-35** (**MUST**): The options builder MUST reject a present `timeout` or `attemptTimeout` that is zero or negative, and a negative `maxRetries`, with an argument error; `maxRetries` 0 MUST be accepted and mean one attempt with no retries for this call. Builder methods that read a value from configuration (`timeoutFrom`, `attemptTimeoutFrom`, `maxRetriesFrom`) set their field only to a usable value — a duration that parses, is positive and fits the platform's nanosecond range, or an integer ≥ 0 — and otherwise leave it unchanged and never throw (CFG-5). *Rationale:* zero-timeout means "no timeout" in one transport and is an error in another; a negative retry count would be silently reinterpreted; a configuration typo must not fail a call. *Conformance:* zero or negative timeout and attempt timeout throw; −1 retries throws; 0 is accepted; `timeoutFrom` over `abc`, `-5s`, `0` and `200000d` leaves the field absent and throws nothing. |
| HTTP-52 | keep | SD-28, SD-68 | `ThrowOnHttpError` keeps the truncating 1 MiB error-body buffer, distinct from `buffered` (BODY-39). |

### 2.3 §5 I/O Contracts

| ID | Verdict | Design | Text, reason or new location |
|---|---|---|---|
| IO-1 | keep | SD-107 | The source of BODY-25's rule; unchanged. |
| IO-20 | keep | SD-106 | `BufferedSource.slice` stays (its deletion waits on #474). |
| IO-21 | keep | SD-106 | As IO-20. |
| IO-22 | keep | SD-106 | As IO-20. |
| IO-23 | keep | SD-106 | As IO-20. |
| IO-24 | keep | SD-106 | As IO-20. |
| IO-37 | keep | SD-83 | The single-threaded buffer the SSE cross-thread close respects (SSE-31, SD-83). |
| IO-38 | keep | SD-106 | As IO-20. |
| IO-40 | keep | SD-104 | The JDK body read timeout lives in the transport, which owns the socket, as this requires. |

### 2.4 §6 Request and Response Body Lifecycle

| ID | Verdict | Design | Text, reason or new location |
|---|---|---|---|
| BODY-6 | keep | SD-55; PIPE-54 | Now the only guard for an interceptor's second `proceed` with a consumed body. |
| BODY-7 | keep | PIPE-54 | As BODY-6. |
| BODY-9 | keep | §1.2 (#338) | Untouched; its #338 row stays open. |
| BODY-12 | keep | SD-63, SD-106 | Unchanged; BODY-41 now keeps a file body's type visible to the transport under logging. |
| BODY-36 | delete | SD-106 | Its only realisation, `FileRequestBody.toByteBuffer()`, called only by tests, is deleted; a MAY that nothing realises adds nothing a port needs. Successor: none. |
| BODY-4 | amend | SD-55, SD-56, SD-59; PIPE-54 | **BODY-4** (**MUST**): Retry, redirect, and authentication-challenge replay MUST all consult one predicate before re-sending a request: its body is absent or replayable. A consumed single-use body MUST NOT be re-sent on any of these paths, and the three decline differently: Retry stops and returns the last outcome, the Auth slot returns the original 401 unchanged and does NOT close it, and Redirect closes the 3xx and fails loudly (REDIR-6). Any other re-send — an interceptor calling `proceed` again — reaches the body's consume-once guard (BODY-6), whose error propagates unchanged; the runtime never wraps or buffers request bodies (PIPE-54). *Conformance:* drive a retryable 5xx, a preserved-method redirect, and a 401 challenge each with a non-replayable body and assert the documented decline; repeat with a replayable body and assert re-send; call `proceed` twice with a one-shot body and assert the guard's error. |
| BODY-5 | amend | SD-55; contradiction 1 | **BODY-5** (**MUST**): On the retry path specifically, a body-less request's re-send eligibility MUST gate on its method being idempotent or on its carrying the retry layer's configured idempotency header (default `Idempotency-Key`), never on replayability: a body-less POST without that header is not retried, one carrying it is. This gate is retry-specific; the redirect path re-sends body-less requests per redirect semantics and does not consult it. *Conformance:* against a retryable status, retry a body-less GET, a body-less POST with `Idempotency-Key` and one without; the first two re-send, the bare POST does not. |
| BODY-17 | amend | SD-63 | **BODY-17** (**MUST**): The request-logging wrapper, used only for a non-replayable body (BODY-41), MUST mirror the exact bytes the wrapped body's single write produces into an internal tap while forwarding those same bytes to the transport sink, consuming the upstream exactly once; the full payload MUST always reach the transport regardless of any tap cap. *Conformance:* log a one-shot body larger than the cap and assert the server received every byte once and the preview holds the first cap bytes. |
| BODY-18 | keep | SD-63 | Applies to the wrapper BODY-17 keeps. |
| BODY-19 | keep | SD-63 | As BODY-18. |
| BODY-20 | keep | SD-63 | As BODY-18. |
| BODY-21 | keep | SD-63 | As BODY-18. |
| BODY-37 | keep | SD-63 | As BODY-18. |
| BODY-22 | delete | SD-63; contradiction 5 | Response logging no longer drains ahead of the caller. Successor: BODY-38. |
| BODY-23 | delete | SD-63; contradiction 5 | No captured, repeatable logging view exists; a repeatable copy is `buffered`'s. Successor: BODY-38, BODY-39. |
| BODY-24 | amend | SD-28, SD-63; contradiction 5 | **BODY-24** (**MUST**): A preview that reads ahead — `peek` (BODY-40), and the Logging plugin's opt-in read-ahead built on it — MUST buffer at most its cap, leave the original body open, and hand the consumer a single-use body that first replays the captured prefix and then continues from the still-live tail, so the consumer receives the complete body; a second read of that body MUST fail. *Conformance:* peek a body longer than the cap, read the returned body to its end and compare with the original bytes; a second read throws. |
| BODY-25 | amend | SD-107 (#476) | **BODY-25** (**MUST**): Every SDK loop that reads a body to a cap or to its end — the logging observer, `buffered`, `peek`, error-body buffering (HTTP-52), the error-preview snapshot and the discarding response handler — MUST treat a read returning zero bytes for a positive requested count as a stream-contract violation and fail with an I/O error naming it, never as end-of-stream and never as progress; end-of-stream is signalled only by the explicit sentinel. *Conformance:* feed each loop a source that returns 0 forever; each fails promptly with the named error instead of spinning. |
| BODY-26 | amend | SD-63 | **BODY-26** (**MUST**): A read failure while a body is observed for logging MUST reach the caller unchanged and MUST NOT be hidden by a silent truncation: the observation records the bytes delivered before the failure and the failure itself, and the logged body event reports both. A read failure inside `peek` or `buffered` MUST close the original body and propagate. *Conformance:* fail the source mid-read under body logging and assert the caller sees the original exception and the log line carries the partial preview and the error type; fail it inside `peek` and assert the original closed exactly once. |
| BODY-27 | amend | SD-63 | **BODY-27** (**MUST**): A body that observes or replays another (the logging observer, the replaying body of BODY-24) MUST close the original at most once across all of its close paths, through one shared close-once guard, because some transport streams throw on a second close; if the original's close throws it MUST still be marked closed. *Conformance:* close the wrapper twice, and after a read to the end, with an original whose close throws; the original's close ran once. |
| BODY-28 | delete | SD-63 | No captured fits-cap regime exists; the observer logs a copy of its preview once, at end-of-stream or close, whichever comes first. Successor: BODY-38. |
| BODY-29 | amend | SD-28, SD-63 | **BODY-29** (**SHOULD**): A body that observes or replays another SHOULD report the original's declared content length; only a fully buffered copy (BODY-39) reports its buffered size. *Conformance:* the observer and the `peek` body report the original's length; `buffered` reports the byte count it holds. |
| BODY-30 | keep | SD-68 | Error mapping is `ThrowOnHttpError`'s, unchanged. |
| BODY-31 | amend | SD-68 | Body text unchanged; the index row is regenerated from it, dropping "a 3xx that no redirect step followed". **BODY-31** (**MUST**): error-to-exception mapping MUST apply only to 4xx/5xx; a non-error non-success response (e.g. 304, an unfollowed 3xx) MUST be returned with its body intact. |
| BODY-34 | amend | SD-63, SD-64 | **BODY-34** (**MUST**): Body logging on both sides MUST engage only when headers-plus-body is the call's effective level (OBS-46), and the in-memory capture on both sides MUST be bounded by one shared preview-size configuration; the consumer MUST still receive every byte of an over-preview body — only the logged preview and size fields are bounded. |

### 2.5 §7 Execution Context Model (every row deleted; §7 becomes "The Call")

| ID | Verdict | Design | Text, reason or new location |
|---|---|---|---|
| CTX-1 | delete | SD-19, SD-24 | The promotion chain is deleted with `http.context`; one call object carries the call's state. Successor: CALL-1. |
| CTX-2 | delete | SD-19 | Chain gone. Successor: CALL-1. |
| CTX-3 | delete | SD-19 | Chain gone; one call has one id. Successor: CALL-2. |
| CTX-4 | delete | SD-19 | The uniqueness rule carries to the call id. Successor: CALL-2. |
| CTX-5 | delete | SD-19 | No off-chain contexts. Successor: CALL-2. |
| CTX-6 | delete | SD-19 | No default-constructed contexts. Successor: CALL-2. |
| CTX-7 | delete | SD-19 | No context store; no per-thread or global call state exists. Successor: CALL-1. |
| CTX-8 | delete | SD-19 | No store. Successor: none. |
| CTX-9 | delete | SD-19 | No store. Successor: none. |
| CTX-10 | delete | SD-19 | No store. Successor: none. |
| CTX-11 | delete | SD-19 | No store to bound; the general bound on caller- and server-keyed maps survives. Successor: XCUT-14. |
| CTX-12 | delete | SD-19 | As CTX-11. Successor: XCUT-14. |
| CTX-13 | delete | SD-19 | As CTX-11. Successor: XCUT-14. |
| CTX-14 | delete | SD-48, SD-62, SD-102 | Trace identity reaches plugins through the call span made current on every engine segment and through the span's own ids. Successor: CALL-10, OBS-26. |
| CTX-15 | delete | SD-102 | The no-op instrumentation context is deleted; no-op tracing defaults remain. Successor: OBS-25, OBS-26. |
| CTX-16 | delete | SD-88 | The operation name is the call's `operationName` option. Successor: HTTP-34, SEAM-28. |
| CTX-17 | delete | SD-19 | No registration. Successor: none. |
| CTX-18 | delete | SD-19 | No store. Successor: none. |
| CTX-19 | delete | SD-19 | No store holds a call's graph; its citations are swept (design §7.3). Successor: none. |
| CTX-20 | delete | SD-58, SD-102 | The per-operation tracer factory is deleted. Successor: OBS-25. |

### 2.6 §8 Execution Pipelines (§8 becomes "Pipeline Runtime and Plugins")

| ID | Verdict | Design | Text, reason or new location |
|---|---|---|---|
| PIPE-1 | delete | SD-38 | Stages are gone; order is resolved per position and event. Successor: PLUG-5. |
| PIPE-2 | delete | SD-24; design §5.3 | The pillar chain becomes the fixed call shape; the reserved SERDE slot had no behaviour. Successor: PIPE-46. |
| PIPE-3 | delete | SD-38 | No user slots around pillars; positions and `Order` replace them. Successor: PLUG-2, PLUG-5. |
| PIPE-4 | delete | SD-24, SD-36 | Slots are runtime-owned, one of each kind. Successor: PIPE-46, PLUG-15. |
| PIPE-5 | delete | SD-35, SD-36 | Installing an id again replaces it in place; slot configuration is unreachable. Successor: PLUG-1, PLUG-15. |
| PIPE-6 | delete | SD-35 | As PIPE-5. Successor: PLUG-1. |
| PIPE-7 | delete | SD-38 | No append/prepend ordering. Successor: PLUG-5. |
| PIPE-8 | delete | SD-24 | No SEND stage; the transport is innermost in the fixed shape. Successor: PIPE-46. |
| PIPE-9 | delete | SD-18 | Successor: PIPE-55. |
| PIPE-10 | amend | SD-24; design §6.2.3 | **PIPE-10** (**MUST**): The built pipeline MUST be immutable after `build()`, and all per-call state MUST live in that call's call object and engine frames, so concurrent calls share no mutable pipeline state. *Conformance:* run 64 concurrent calls carrying distinct markers through one pipeline and assert every request and response carries its own call's marker. |
| PIPE-11 | delete | SD-35 | Successor: PLUG-11. |
| PIPE-12 | delete | SD-12, SD-24 | Hooks are one-directional; an interceptor wraps and may short-circuit. Successor: PLUG-3, PLUG-4. |
| PIPE-13 | delete | SD-24 | No cursor; `proceed` drives the rest of the position. Successor: PLUG-12. |
| PIPE-14 | amend | SD-42 | **PIPE-14** (**MUST**): A request returned by an `onRequest` hook, or passed to `proceed`, MUST be the request every later handler, slot and the transport see on that pass; it does not carry into the next redirect hop, which Redirect builds from its own input (TRUST-7). *Conformance:* a CALL hook adding a header and an ATTEMPT hook rewriting the path are both seen by the transport; after a redirect the ATTEMPT rewrite is applied once to the new hop. |
| PIPE-15 | delete | SD-24; #443 | `proceed` is re-callable; no fork primitive. Successor: PLUG-12. |
| PIPE-16 | delete | SD-24 | As PIPE-15. Successor: PLUG-12. |
| PIPE-17 | delete | SD-16 | Options are merged once and immutable for the call. Successor: PIPE-48. |
| PIPE-18 | delete | SD-37, SD-38 | No type-anchored inserts. Successor: PLUG-5. |
| PIPE-19 | delete | SD-35 | Replace is install by id. Successor: PLUG-1. |
| PIPE-20 | delete | SD-35 | Remove is by id. Successor: PLUG-1. |
| PIPE-21 | delete | SD-38 | A missing target is an unmatched constraint, not an error. Successor: PLUG-6. |
| PIPE-22 | delete | SD-38 | Order is resolved once in `build()`. Successor: PLUG-10. |
| PIPE-23 | delete | SD-35 | No bulk reload. Successor: none. |
| PIPE-24 | delete | SD-13 | The standard preset is the builder's default plugins. Successor: PIPE-47. |
| PIPE-25 | delete | SD-13, SD-39 | No step list; `describe()` reports the plan. Successor: PIPE-50, PLUG-10. |
| PIPE-26 | delete | SD-15; #447 | Reversed: a pipeline is a `Sender`, nested only through `asTransport()`. Successor: PIPE-44. |
| PIPE-27 | delete | SD-13 | The pipeline owns nothing and has no close. Successor: PIPE-45. |
| PIPE-28 | delete | SD-24 | One engine serves every caller. Successor: PIPE-41, PIPE-42. |
| PIPE-29 | delete | SD-29, SD-56 | No async steps; the SPI members that return a stage fail through it. Successor: TRANSPORT-21, AUTH-39, PIPE-57. |
| PIPE-30 | delete | SD-14, SD-26 | Successor: PIPE-57. |
| PIPE-31 | delete | SD-14 | Successor: PIPE-43. |
| PIPE-32 | delete | SD-59 | Every caller follows redirects. Successor: PIPE-46, PIPE-47. |
| PIPE-33 | delete | SD-14, SD-27 | No sync-to-async bridge; every completion of the future aborts the call. Successor: PIPE-42, PIPE-57. |
| PIPE-34 | delete | SD-26 | No async-to-sync bridge. Successor: PIPE-59. |
| PIPE-35 | delete | SD-15, SD-35 | Derivation and nesting are two named operations. Successor: PIPE-44, PIPE-49. |
| PIPE-36 | delete | SD-36 | Slots are internal. Successor: PLUG-15. |
| PIPE-37 | amend | SD-68 | **PIPE-37** (**MUST**): A plugin whose correctness depends on the single final response — status-to-typed-error mapping (`ThrowOnHttpError`) — MUST register a CALL `onResponse` hook, so it runs outside Redirect and Retry and sees only the final response; on a non-error status it MUST return the response untouched. *Conformance:* a 503 then a 200 under Retry with `ThrowOnHttpError` installed returns the 200; a 404 raises the typed exception whose buffered body stays readable after the response is closed. |
| PIPE-38 | delete | SD-35 | No append-all/prepend-all. Successor: none. |
| PIPE-39 | delete | SD-13 | Successor: PIPE-47. |
| PIPE-40 | delete | SD-59; design §6.5 | The ownership rules are restated for the runtime, and #338's PIPE-40/REDIR-6/REDIR-22 row is decided in REDIR's favour (contradiction 11). Successor: PIPE-51, PIPE-52, PIPE-53. |
| RECOV-1 | delete | design §7.1 | The recovery chain is deleted. Successor: none. |
| RECOV-2 | delete | SD-23 | A position's `FailureHook`s see every `IOException` raised after it was entered, a pre-transport one included; a non-`IOException` skips them by design. Successor: PLUG-16. |
| RECOV-3 | delete | design §7.1 | Successor: none. |
| RECOV-4 | delete | design §7.1 | Successor: none. |
| RECOV-5 | delete | design §7.1 | Successor: PLUG-16. |
| RECOV-6 | delete | design §7.1 | Successor: none. |
| RECOV-7 | delete | SD-23 | Successor: PLUG-16. |
| RECOV-8 | delete | SD-23 | Successor: PLUG-16. |
| RECOV-9 | delete | design §7.1 | Successor: none. |
| RECOV-10 | delete | SD-23 | Successor: PLUG-16. |
| RECOV-11 | delete | SD-22, SD-27 | Cancellation lives in the call's flags. Successor: XCUT-1, CALL-7. |
| RECOV-12 | delete | design §6.5 | Successor: PIPE-52. |
| RECOV-13 | delete | design §6.5 | Successor: PIPE-53. |
| RECOV-14 | delete | SD-35 | Successor: PLUG-11. |
| RECOV-15 | delete | SD-68 | Duplicate of BODY-31 once the mapping step is the `ThrowOnHttpError` plugin. Successor: BODY-31, PIPE-37. |
| RECOV-16 | delete | SD-68 | Duplicate of HTTP-52. Successor: HTTP-52, BODY-30. |
| RECOV-17 | delete | SD-55 | The configured status set goes; the predicate decides. Successor: XCUT-7, RETRY-47. |
| RECOV-18 | delete | SD-55 | Successor: RETRY-5, XCUT-10. |
| RECOV-19 | delete | SD-55 | Successor: RETRY-36. |
| RECOV-20 | delete | SD-16, SD-21, SD-55 | The total budget is the call's `timeout`. Successor: CALL-4, RETRY-41, RETRY-46. |
| RECOV-21 | delete | SD-55 | Successor: RETRY-9, RETRY-10, RETRY-11, RETRY-46. |
| RECOV-22 | delete | SD-55 | Successor: RETRY-20. |
| RECOV-23 | delete | SD-55 | Successor: RETRY-16, RETRY-17. |
| RECOV-24 | delete | SD-55 | Successor: RETRY-15, RETRY-19, RETRY-21. |
| RECOV-25 | delete | SD-55 | Successor: RETRY-15. |
| RECOV-26 | delete | SD-55 | Successor: RETRY-11, RETRY-18. |
| RECOV-27 | delete | SD-25, SD-50 | Successor: RETRY-23, RETRY-26, CALL-8. |
| RECOV-28 | delete | SD-35 | Successor: RETRY-42, PLUG-11. |
| RECOV-29 | delete | SD-55 | Successor: RETRY-22. |
| RECOV-30 | delete | SD-55 | One retry stack. Successor: RETRY-13. |
| RECOV-31 | delete | SD-54 | Successor: RETRY-38. |
| RECOV-32 | move | SD-65 | To §8.2 under "Built-in CALL plugins". **RECOV-32** (**MUST**): The Idempotency plugin MUST stamp its configured header (default `Idempotency-Key`) with a key from its generator (default a random UUID) once per call, at a CALL `onRequest` hook, and only on requests whose method is in its method set (default POST, PUT, PATCH); other methods pass untouched. When configured to respect an existing header (the default), a request that already carries it MUST be left unchanged and the generator MUST NOT be invoked; otherwise the generator's key overwrites it. Because Retry re-sends the request the CALL position produced, every attempt carries the same key. *Conformance:* a retried POST carries one key on both attempts; a GET carries none; a request that sets the header keeps its value and the generator is never called. |
| RECOV-33 | move | SD-66 | To §8.2 under "Built-in CALL plugins". **RECOV-33** (**MUST**): The UserAgent plugin MUST compose its tokens (default the SDK's identity tokens, CFG-36) into one space-separated value of its header at a CALL `onRequest` hook, reconciling by mode: in Append mode (the default) it appends its token line after the FIRST existing value, preserving the others, or sets it as the sole value when the header is absent; in Replace mode it overwrites every existing value. If its tokens are empty or join to a blank line, the plugin MUST change nothing and MUST NOT emit a blank or whitespace-only header; in Append mode an empty first existing value is treated as absent, so no leading space is emitted. *Conformance:* append after the first of two values; replace both; blank tokens change nothing. |
| RECOV-34 | delete | SD-16, SD-54 | Retry option validation is the plugin's. Successor: RETRY-49. |

### 2.7 §9 Retry and Resilience

| ID | Verdict | Design | Text, reason or new location |
|---|---|---|---|
| RETRY-1 | amend | SD-55 | The §9.1 bullet only; the joint §2 bullet "HTTP-9 / RETRY-1 / RETRY-6" is unchanged. **RETRY-1** (**MUST**): The retryable-status classifier MUST be single-sourced and treat exactly 408, 429, and all of 500–599 EXCEPT 501 and 505 as retryable. It is the one definition the response-carrying exception's flag (RETRY-3) and the Retry plugin's default predicate (RETRY-47) derive from; a caller who wants another set supplies its own predicate, never a second classifier. *Rationale:* 501/505 mean the server cannot fulfill the request regardless of retry. *Conformance:* table-drive every status 100–599 through the classifier, the exception flag and the default predicate and assert they agree. |
| RETRY-2 | amend | SD-55; contradiction 12 | **RETRY-2** (**MUST**): The retryable-throwable classifier MUST be defined in exactly one place and consulted after the retryability capability: a throwable that declares the capability — itself, or the first link of its cause chain that does — is retryable iff it says so (XCUT-6); otherwise it is retryable iff it is, or has anywhere in its cause chain, an I/O error or a timeout error, found by an iterative, identity-tracking walk that terminates on a cyclic chain. |
| RETRY-3 | keep | SD-68 | The exception flag still derives from the classifier. |
| RETRY-4 | amend | SD-21, SD-22; contradiction 2 | **RETRY-4** (**MUST**): a transport-level failure that produced no complete response (connection refused, TLS/DNS failure, socket read timeout, peer reset, an attempt deadline passing) MUST be classified retryable at the condition level while the call has time left and is not cancelled (safety is gated separately); the call deadline passing and the call's cancellation are terminal and never retried (CALL-6). |
| RETRY-5 | amend | SD-55; contradiction 1 | **RETRY-5** (**MUST**): A request is re-sendable iff it has no body and either its method is idempotent or it carries the Retry plugin's configured idempotency header (default `Idempotency-Key`), OR it has a body and that body is replayable; the header never makes a single-use body re-sendable. One predicate decides the body arm for Retry, Redirect's REDIR-6 check and the Auth replay (BODY-4). |
| RETRY-6 | keep | SD-55 | The set is `IDEMPOTENT_METHODS`, unchanged. |
| RETRY-7 | amend | SD-55; contradiction 1 | **RETRY-7** (**MUST**): When a request is not re-sendable, Retry MUST perform exactly one attempt and MUST NOT retry — even when the condition is retryable and even when there is no body to physically re-send (a body-less POST without the idempotency header). |
| RETRY-8 | keep | SD-55 | Both axes are still required. |
| RETRY-9 | keep | SD-55 | The backoff math moves once into the Retry slot. |
| RETRY-10 | keep | SD-54 | Jitter stays fixed at 0.2. |
| RETRY-11 | keep | SD-55 | Unchanged. |
| RETRY-12 | amend | SD-54 | **RETRY-12** (**SHOULD**): defaults SHOULD be base delay 200 ms, multiplier 2.0, maximum computed delay 8 s, jitter 0.2, a budget of 3 sends (2 retries), and a 60 s cap on any single wait, server hints included (`maxWait`, RETRY-46). |
| RETRY-13 | amend | SD-55 | Replaces the §2 bullet and the RETRY-13 segment of the §9.4 bullet. **RETRY-13** (**MUST**): Every retry path — a pipeline's Retry slot and its side pipeline's (CALL-13) — MUST compute backoff with one shared calculator and one set of constants, and read pacing headers through one parser; the 365-day ceiling is one constant, applied to the parser's result and to the chosen delay. *Rationale:* the explicit anti-drift guarantee. *Conformance:* the main and side pipelines' Retry, given equal options with jitter neutralised, produce identical delay sequences. |
| RETRY-14 | delete | SD-55 | One retry stack. Successor: none. |
| RETRY-15 | amend | SD-55 (#314, #322) | **RETRY-15** (**MUST**): The pacing-header parser MUST recognize `Retry-After` as delta-seconds (integer and fractional) or as an HTTP-date in any of RFC 9110's three forms (IMF-fixdate, the obsolete RFC 850 form and asctime), tolerant of an informational weekday and a single-digit day; `retry-after-ms` and `x-ms-retry-after-ms` as integer milliseconds; and `X-RateLimit-Reset` as Unix epoch seconds whose delta is positively jittered to [100%, 120%]. Which of these a call consults, and in what order, is the Retry plugin's header list (RETRY-21). |
| RETRY-16 | keep | SD-55 | Unchanged. |
| RETRY-17 | keep | SD-55 | Unchanged. |
| RETRY-18 | keep | SD-55 (#412) | Unchanged; RETRY-13 makes the ceiling one constant. |
| RETRY-19 | keep | SD-55 | Unchanged. |
| RETRY-20 | amend | SD-55; contradiction 3 | **RETRY-20** (**MUST**): A present pacing hint MUST override (replace, not augment) the exponential schedule for that single decision, and a literal `Retry-After` hint MUST NOT receive additional symmetric jitter. A hint is never clamped to a deadline and then waited: when it exceeds `maxWait` or is not shorter than the call deadline's remaining time, Retry gives up per RETRY-46. |
| RETRY-21 | amend | SD-55 (#405) | **RETRY-21** (**MUST**): pacing resolution MUST walk one ordered header list, the Retry plugin's `retryAfterHeaders` (default `Retry-After`, `retry-after-ms`, `x-ms-retry-after-ms`), parse each by its name's semantics, and use the first value that parses; `X-RateLimit-Reset` is consulted only when the list names it. |
| RETRY-22 | amend | SD-55 | Body text unchanged; the index row is regenerated from it, dropping the two stacks. **RETRY-22** (**MUST**): a failure while parsing a pacing header MUST NOT mask the real upstream failure — the loop falls back to exponential backoff and the original throwable remains the surfaced error. |
| RETRY-23 | amend | SD-27, SD-55 (#297) | **RETRY-23** (**MUST**): Cancellation and thread interruption MUST never be treated as a retryable failure: Retry checks the call's flags and the thread's interrupt flag before every re-send, a zero delay included, and an I/O failure on an interrupted thread is terminal whatever its type (RETRY-47). An interrupt during a blocking backoff wait MUST restore the interrupt flag, cancel any scheduled wake, abort the retry loop, and surface an interrupted-I/O error carrying each earlier attempt's failure as suppressed. |
| RETRY-24 | amend | SD-21, SD-55; contradiction 2 | **RETRY-24** (**MUST**): a timeout represented as a subtype of the interrupted-I/O error on a thread that is not interrupted (a client's interrupted-I/O "timeout") MUST NOT be mistaken for cancellation: while the call has time left it remains a retryable condition; once the call deadline has passed the call fails with the deadline error and is not retried (CALL-6). |
| RETRY-25 | amend | SD-23 | Body text unchanged; the index row is regenerated from it, dropping the stacks. **RETRY-25** (**MUST**): non-recoverable runtime errors (out-of-memory, stack overflow) MUST NOT be retried, classified retryable, or logged; they MUST be surfaced unchanged with no suppressed-trail attachment. |
| RETRY-26 | amend | SD-25, SD-50 | **RETRY-26** (**MUST**): The inter-attempt wait MUST be cancellable and MUST NOT pin an execution carrier for its duration: in asynchronous mode with a scheduler it suspends and holds no thread, and otherwise it blocks the engine thread interruptibly through the pipeline clock's sleep, never inside a monitor; cancelling the call ends it (CALL-9). A naive uninterruptible sleep that cannot be cancelled is non-conforming. *Reference implementation: the backoff is the engine's one delay primitive, a scheduled task when a scheduler is set, else the clock's sleep inside a blocking region of the call.* |
| RETRY-27 | delete | SD-21, SD-55 | The recovery stack's budget is the call's `timeout` and Retry's give-up. Successor: CALL-4, RETRY-46. |
| RETRY-28 | delete | SD-16 | The whole-call `timeout` is opt-in: absent unless set. Successor: CALL-4. |
| RETRY-29 | keep | SD-54 | `ServerOverrideRetryPredicate` survives as an opt-in predicate. |
| RETRY-30 | delete | SD-24, SD-25 | No async trampoline; one engine whose leaves return at once when complete (SD-25 (2)). Successor: none. |
| RETRY-31 | delete | SD-25 | Successor: CALL-9. |
| RETRY-32 | delete | SD-27 | The call, not the retry loop, stops on an external completion and closes a late response. Successor: PIPE-57, CALL-6, SEAM-30. |
| RETRY-33 | delete | SD-26 | Successor: PIPE-57. |
| RETRY-34 | amend | SD-55 (#222, #223) | **RETRY-34** (**MUST**): On terminal failure, every prior failed attempt's exception MUST be attached to the surfaced exception as suppressed, in attempt order, skipping the surfaced instance itself so a transport that reuses one exception instance cannot trip a self-suppression error; on eventual success the trail MUST be discarded. |
| RETRY-35 | amend | SD-55 | Body text unchanged; the index row is regenerated from it, dropping the two stacks. **RETRY-35** (**MUST**): A retryable response's body/connection MUST be released before the backoff wait so a socket is not pinned across the delay; the pacing delay is computed from the still-open response first, and if the retry decision or delay computation throws, the response MUST still be closed before propagating. |
| RETRY-36 | amend | SD-55, SD-68 | **RETRY-36** (**MUST**): every response a re-send produces MUST be judged again by the retry predicate, so a 503, 503, 200 sequence within the budget reaches the 200; when retries are exhausted or declined, the last response is returned to the caller unchanged and open — turning an error status into an exception is `ThrowOnHttpError`'s, at CALL (PIPE-37). |
| RETRY-37 | delete | SD-55 | The recovery stack's configured status set goes. Successor: XCUT-7, RETRY-47. |
| RETRY-38 | amend | SD-20, SD-54 (closed #44) | **RETRY-38** (**SHOULD**): an optional per-attempt request header MAY stamp the call's attempt number (CALL-17) on a fresh per-attempt copy, never mutating the captured template and preserving any idempotency key, allocating nothing when disabled. |
| RETRY-39 | amend | SD-55 | **RETRY-39** (**MUST**): Retry's delay resolution MUST follow the precedence: the `delay` function's non-null result → the parsed pacing hint (response path only) → the fixed delay → exponential backoff; the exception path skips the hint, and a hint wins over a fixed delay. |
| RETRY-40 | amend | SD-23 | Level SHOULD → MUST. **RETRY-40** (**MUST**): a non-I/O exception thrown by the retry predicate or the `delay` function MUST propagate unchanged — not wrapped, not replaced by a default delay — and MUST NOT be retried; the retryable response is closed first. |
| RETRY-41 | amend | SD-16, SD-54; contradiction 13 | **RETRY-41** (**MUST**): Retry MUST resolve a call's retry budget as the call's merged `maxRetries` option when present (PIPE-48), otherwise the plugin's configured `maxRetries`; both are validated non-negative where they are built (HTTP-35, RETRY-49), and zero means one attempt with no retries. |
| RETRY-42 | amend | SD-24, SD-35 | **RETRY-42** (**MUST**): all retry policy components MUST be immutable and stateless after construction and safe for concurrent invocation, with every piece of per-call state on the call or the engine's frames, never on the shared instance. |
| RETRY-43 | keep | SD-54 | `fixedDelay` is the opt-in. |
| RETRY-44 | amend | SD-42 | **RETRY-44** (**MUST**): each attempt MUST re-run everything downstream of Retry — the ATTEMPT handlers, Auth, the secret check, Logging and the transport — from the request Retry holds, with fresh per-attempt state; requests are immutable, so nothing an attempt's handlers added leaks into the next attempt's input. |
| RETRY-45 | amend | SD-21, SD-25 | **RETRY-45** (**MUST NOT**): the SDK MUST NOT shut down or close an executor or scheduler a caller gave a pipeline, and the core has no default scheduler: without one, waits block the engine thread (RETRY-26). |

### 2.8 §10 Redirect Handling

| ID | Verdict | Design | Text, reason or new location |
|---|---|---|---|
| REDIR-1 | keep | SD-59 | Unchanged. |
| REDIR-2 | keep | SD-59 | Unchanged. |
| REDIR-3 | keep | SD-59 | Unchanged. |
| REDIR-4 | keep | SD-59 | Unchanged. |
| REDIR-5 | amend | SD-59 (#246) | **REDIR-5** (**MUST**): 303 is NOT followed by default; when it is followed — opted in, or chosen by a redirect predicate — it MUST be re-issued as a GET with the body dropped and every `Content-*` request header (case-insensitively) removed, regardless of the original method, so a body is never re-sent on a 303. |
| REDIR-6 | keep | SD-59; contradiction 11 | Unchanged; it wins over PIPE-40 (deleted). |
| REDIR-7 | keep | SD-46 | Redirect still strips `Authorization` on every hop; Auth re-applies it per hop. |
| REDIR-8 | amend | SD-40, SD-46; contradiction 6 | **REDIR-8** (**MUST**): a redirect is cross-origin iff the resolved target's origin, compared by TRUST-1's rule, is not in the call's trusted set; the comparison MUST be against that set, never against the previous hop, so a same-origin sub-redirect on a foreign host stays untrusted and a hop back to a trusted origin is trusted again. |
| REDIR-9 | amend | SD-46; contradiction 6 | **REDIR-9** (**MUST**): on a hop to an untrusted origin the secret check (TRUST-3) MUST remove `Cookie` and `Proxy-Authorization` with every other registered secret before the request is sent; a hop to an origin in the trusted set, a `trustOrigin` host included, keeps them. |
| REDIR-10 | keep | SD-46 | Redirect itself keeps `Cookie` on every hop; the secret check removes it on an untrusted one. |
| REDIR-11 | delete | SD-40, SD-41 | The cross-origin marker is replaced by trusted origins and the secret check, which strips secrets whoever added them. Successor: TRUST-1, TRUST-3, AUTH-29. |
| REDIR-12 | keep | SD-41 | Unchanged; the secret check also removes userinfo on an untrusted hop. |
| REDIR-13 | keep | SD-41 | Unchanged. |
| REDIR-14 | amend | SD-42; contradiction 14 | **REDIR-14** (**MUST**): A relative Location MUST be resolved per RFC 3986 against the URL of the current hop's request as Redirect passed it downstream — before the ATTEMPT handlers rewrote it (TRUST-7) — and absolute values are used as-is after userinfo stripping. |
| REDIR-15 | keep | SD-43 | Unchanged; an allowed downgrade hop is untrusted, so it goes out credential-free (AUTH-29). |
| REDIR-16 | amend | SD-59 | **REDIR-16** (**MUST**): Redirect MUST detect loops by recording every visited absolute URI (seeded with the original request's URI when the first redirect is followed) and, when a redirect would revisit a seen URI, stop and return the CURRENT redirect response WITHOUT throwing, its body left open for the caller. |
| REDIR-17 | amend | SD-59 | Body text unchanged; the index row is regenerated from it, dropping "the step". **REDIR-17** (**MUST**): the number of followed redirects MUST be capped by max-hops (default 3); on reaching the cap the last response is returned as-is even if itself a 3xx, without throwing, and max-hops 0 MUST disable redirect following entirely. |
| REDIR-18 | amend | SD-59 (#245) | **REDIR-18** (**MUST**): A malformed or unresolvable Location (an invalid URI, illegal characters, a scheme other than http or https, REDIR-31) MUST NOT throw — Redirect logs it and returns the current redirect response unfollowed. |
| REDIR-19 | keep | SD-59 | Unchanged. |
| REDIR-20 | amend | SD-59 | **REDIR-20** (**MUST**): A configured redirect predicate MUST fully override the built-in decision and receive a read-only context: the hop's request as Redirect passed it downstream, the response, the resolved target, the number of redirects already followed, whether the target is cross-origin (REDIR-8), and the call; a predicate that throws propagates its exception after the 3xx is closed (REDIR-22). |
| REDIR-21 | amend | SD-59 | **REDIR-21** (**SHOULD**): on a status that is not a recognized redirect code Redirect SHOULD short-circuit without allocating anything (REDIR-29) and MUST NOT consult the predicate; a recognized 3xx always builds the context and consults the predicate, even with no usable Location (the target is then absent). |
| REDIR-22 | amend | SD-59 (#282) | **REDIR-22** (**MUST**): Redirect MUST manage response-body lifecycle deterministically: before issuing a follow-up the prior redirect response's body MUST be closed; if building the follow-up throws (non-replayable body, downgrade rejection) or the predicate throws, the current response MUST be closed before the error propagates; on any "return current" outcome (not-a-redirect, opted-out, malformed/missing Location, loop detected, max hops) the returned response is left OPEN for the caller. |
| REDIR-23 | keep | SD-59 | Unchanged. |
| REDIR-24 | amend | SD-24; design §5.3 | **REDIR-24** (**MUST**): Redirect MUST wrap Retry, which wraps the ATTEMPT handlers and Auth, so Auth runs on every hop and every attempt and re-applies credentials per hop after REDIR-7 removed them. |
| REDIR-25 | delete | SD-59 | Every caller, blocking or asynchronous, follows redirects. Successor: PIPE-46, PIPE-47. |
| REDIR-26 | keep | SD-75 | Unchanged. |
| REDIR-27 | keep | SD-59 | `locationHeader` option. |
| REDIR-28 | amend | SD-59, SD-70 | **REDIR-28** (**SHOULD**): each followed hop, loop detection, and scheme-downgrade event SHOULD be logged as a structured record with URLs passed through a redactor, redaction failures degrading to a placeholder rather than crashing logging, and each followed hop raises `RedirectFollowed` (REDIR-30); the malformed-Location record is the exception — it logs the raw Location string as received, which a port receiving credential-bearing malformed values should account for. |

