# design-r2 — security angle (system design only)

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (uncommitted, base `a204323`; the tree's
`sdk-*/src/main` is unchanged from `a204323` at HEAD `c7a7fdc`: `git diff a204323 HEAD --stat -- sdk-core/src/main`
prints nothing). Loaded: `CLAUDE.md`; `.claude/skills/java-sdk-reviewing-prs/references/robustness.md` (item 5,
`new-route-open-bugs`, `boundary-guard-read-whole`); `java-sdk-designing-code` SKILL.md, `design-rules.md`
(`credentials-stay-with-the-seed-origin`, `secrets-leave-only-through-a-redactor`, `redactor-masks-what-it-cannot-parse`),
`deciding-once.md` (`redirect-safety-at-the-choke-point`, `native-defaults-pinned`). Spec rows OBS-10…19, XCUT-15…19,
TRANSPORT-30, REDIR-12/13, AUTH-28. Issues #230, #313, #515, #256, #397, #109, #303, #231 via `gh api`.

## Probes run (throwaway, `probes/security-r2/`; jars of the `a204323` clone `probes/repo-base`)

- P1 `Diff.java` (JDK 8u514, 11.0.33, 21.0.13): `URL(base, "https://evil.example\\@api.example/…")` → host `api.example`,
  userinfo `evil.example\` on 8 and 11 (21 throws `MalformedURLException`); OkHttp `HttpUrl.get(toExternalForm())` →
  host `evil.example`; `URI` rejects. `%5C`, `https:evil.example/p` (via `URL(base,…)`) agree. Two `@`: `URL.host` "".
- P2 `LinkLeak.java` (JDK 11, HTTPS `mockwebserver3` A and B, `okhttp-tls`): `Paginator` + `KeyCredentialAuthStep` +
  BYO `OkHttpTransport`, `Link: <https://127.0.0.1:<B>\@localhost:<A>/p2>` → `URL` host/port = A's; **B got
  `X-Api-Key: secret-key`**. JDK transport: walk failed with `URISyntaxException` quoting the URL.
- P3 `TwoAt.java`, `Opaque.java`: two-`@` authority → `URI.userInfo`/`URL.userInfo` null, OkHttp password = secret;
  `URI.resolve("https:evil.example/p")` → `URL` host "", authority null, OkHttp host `evil.example`.
- P4 `MsgLeak.java` (11, 21): JDK transport → `URISyntaxException: … https://localhost:1/search?q=a b&api_key=planted`,
  `IllegalArgumentException: unsupported URI https://ıbm.example/x?api_key=planted` (and for two `@`); OkHttp quotes
  host or port only.
- P5 `TunnelLeak.java`, `TunnelLeakJdk.java`, `TunnelGuard.java` (11, 21): managed OkHttp with `ProxyOptions` creds via a
  `mockwebserver3` HTTPS proxy (`inTunnel()`), origin 407 inside TLS → **second in-tunnel request carried
  `Proxy-Authorization: Basic proxy-user:proxy-password`**; read `RetryAndFollowUpInterceptor.followUpRequest` (407 →
  `proxyAuthenticator` on any HTTP-proxy route). Guard `CONNECT || !route.requiresTunnel()` → CONNECT only, 407
  returned. JDK managed: no credential to the origin.
- P6 `JdkAuth.java`, `JdkAuth2.java`, `JdkManaged.java` (11, 21): BYO JDK authenticator answering everything → host's
  401 re-sent with `Authorization: Basic app-user:app-password`, SDK sees 200; PROXY-only authenticator → `NetworkException:
  No credentials provided`; on 21 any authenticator (managed builder with proxy creds included) → request's own
  `Authorization` not sent.
- P7 `Redact.java` (8, 21): `UrlRedactor` leaks for two-`@` (#230), `;sig=` (#313), `redactUrlValue("wss://u:S@h/x")`;
  bare `?S`/`#S` kept (OBS-12/13).
- P8 tracker: `gh api -X GET search/issues` for `backslash`, `parser differential`, `proxyAuthenticator`, `tunnel`,
  `407`, `No credentials provided`, `Authenticator JDK`, `Authorization dropped` → none on these mechanisms (#256 is the
  checked `URISyntaxException`, without the secret aspect).
- P9 `git grep 'MDC\.put…'` at `a204323`: SDK writes only `trace.id`/`span.id`; fold allow-list default (OBS-10).

## Round-1 fixes re-verified in the current text

| Round-1 fix | Holds? |
|---|---|
| F1 SD-40 ASCII-only fold, no IDNA, no trailing-dot/IP canonicalisation; performance edit (no per-call strings: `URL.protocol`/`URL.host` char-by-char, ports as `int`s with defaults 80/443 filled) | holds; scheme/host/port treated correctly. But the comparison was incomplete (N1 below) |
| F2 SD-35 per-install scope | holds |
| F3 SD-41 decoded/case-folded query names, userinfo, judges Auth's output, raised only when removed | holds (another edit now routes the name comparison through `UrlRedactor`'s `lowercase()`: a strip superset, fail-safe); userinfo definition incomplete (N2) |
| F4 SD-44 paginator drops built-ins, anchor survives `newBuilder()` | holds |
| F5/F5b/F6 SD-52 inheritance, HEADERS cap, no body cross-origin | holds; still marked needs maintainer confirmation |
| F6b SD-70 default-deny headers, redacted URL fields, no messages | holds (now `Class.getName()`) |
| F7 SD-31 OkHttp BYO `authenticator` NONE | holds; the kept `proxyAuthenticator` was wrong (N3) |
| F8 SD-43/SD-56 untrusted 401 to no authenticator, replay over http throws | holds |
| F9 SD-45/SEAM-11 delegating transports pass `call` | holds |
| F10 SD-64 chain attribute only lowers | holds |
| F11/F12 SD-57/SD-75 `toString`, no credential in `Call`/options | holds (rules); tests were missing (N7) |
| F13–F18 nits | hold (header list matches every `needs maintainer confirmation` mark: SD-3, 6, 31, 52, 58, 60, 69, 82, 98) |

## Matrix

Columns: (A) can a credential reach an origin the caller did not trust; (B) can a secret be logged, emitted or exposed
unredacted; (C) can a plugin widen trust; (D) is the closure tested with a plant.

| Component | A | B | C | D |
|---|---|---|---|---|
| SD-40 origin comparison | **N1** `\` authority / empty host split by parsers (miss of r1 cell SD-40×A) → fixed | n/a | no | `OriginTest` rows; §10.5 `\` row + target; §10.6 plant |
| SD-40 `trustOrigin` parsing | closed (+ `\` authority rejected) | n/a | closed (SD-35) | `OriginTest` |
| SD-41 userinfo | **N2** two-`@` userinfo missed by `URL/URI.userInfo` (miss of r1 cells SD-41×A/B, "userinfo in Location") → fixed | same mechanism in redactor (N6) | n/a | `SecretCheckTest` two-`@`; §10.6 plant |
| SD-41 placement, header case/duplicates | closed | closed | n/a | r1 rows hold |
| SD-42/46, downgrade, port/scheme | closed | n/a | n/a | hold |
| SD-18 fast paths | closed after N1 (stand down for a no-origin trust root) | n/a | n/a | §10.5 paginator-over-empty row |
| SD-31 OkHttp BYO/managed `proxyAuthenticator` | **N3** origin's in-tunnel 407 gets proxy creds (miss of r1 cell SD-31×A) → fixed | n/a | n/a | §10.3 in-tunnel 407 row; §10.6 plant |
| SD-31 JDK `authenticator()` | **N4** probed (r1 unreached): leaks to any challenging host; PROXY-only → 401 becomes retryable `NetworkException`; JDK 21 drops `Authorization` → decided/pinned, left open (§1.4) | n/a | n/a | §10.3 M18 pin row (JDK 11 + `testOnJdk21`) |
| SD-29 transport/engine messages | n/a | **N5** JDK native messages quote the URL with Auth's query key (r1 unreached) → fixed | n/a | §10.3 `?q=a b` row; §10.6 plant; §10.5 outcome rule |
| `UrlRedactor` (OBS-11…16) | n/a | **N6** #230/#313/`wss` userinfo reach new event/span routes (r1 unreached) → folded | n/a | `UrlRedactorTest` (#515 generated); Events/Logging two-`@` rows; §10.6 plants |
| SD-44 paginators | closed after N1/N2 (same function) | n/a | anchor internal | §10.5 rows |
| SD-45 nested | closed | n/a | n/a | holds |
| SD-52 side requests | closed (uses SD-40's function) | capped HEADERS | closed | holds |
| SD-35/36 install scope, reserved ids | n/a | n/a | closed | holds |
| SD-99 internal tier | n/a | n/a | closed: no trust config in the tier (suggestion applied) | n/a (no route exists) |
| SD-56/57 auth, toString | closed | rule; **N7** no test → added (`AuthTest` row) | n/a | added |
| `Call`/options/attributes | n/a | **N7** "no credential stored" untested (r1 unreached) → `AuthTest` hooks row | handlers cannot change options | added |
| SD-75 context/payload `toString` | n/a | **N7** untested (r1 unreached) → `RedactedToStringTest` (list checked against tree) | n/a | added |
| SD-62/64 Logging, spans | n/a | closed after N5/N6 | chain only lowers | `LoggingTest` two-`@` row |
| SD-70/71 events, `Monitor` | n/a | closed after N6 | sinks observe only | `EventsTest` two-`@` row |
| SD-102 `sdk-instrumentation-otel` | n/a | exported span attributes and recorded exceptions: closed after N5/N6; test added | n/a | `OpenTelemetryTracingTest` row |
| MDC propagation (SD-47–49) | n/a | closed: SDK adds only trace/span ids (P9), fold allow-listed (OBS-10), save/restore per segment; **N7** test row added | n/a | `PropagationTest` `session=planted` row |
| SD-98 `Configuration`/`ProxyOptions.fromEnvironment` | n/a | #231 (proxy creds logged) open, decided in §1.3 | n/a | n/a (left open by §1.3) |
| SD-100/101 `ProxyOptions`, `BearerToken`, `AuthorizationHeader` | n/a | closed (masking `toString` kept, read) | n/a | holds |
| SD-103/104/106/107 | n/a | no credential route | n/a | n/a |
| SD-105 `OutboundHeaderPolicy` | `Host` dropped (TRANSPORT-11) | drop log names only (read) | n/a | §10.3 `Host` row |
| #303 `Request`/`Headers` `toString` | n/a | open, §1.4 | n/a | n/a |

## Findings and fixes (location by section heading)

- **issue N1 — §4.8 SD-40: origin read from a parse the transport does not share** (miss of round-1 cell "SD-40 origin
  comparison × A"). `URL(base, ref)` (used by `LinkHeaderPaginationStrategy`) reads `https://evil.example\@api.example/`
  as host `api.example` on JDK 8/11 while OkHttp connects to `evil.example` (P1, P2: B received the key at `a204323`);
  `URI.resolve("https:evil.example/p")` gives an empty host that equals a host-less trust root (P3). Fix: no origin for
  a URL with no authority, an empty host, an authority char outside RFC 3986 §3.2 or more than one `@`; allocation-free
  scan of `URL.authority`; `trustOrigin` rejects such authorities; one function for SD-44 and SD-52; SD-18's fast-path
  claim narrowed; rejected alternatives (`URL.host` alone, `toURI()` per send, OkHttp as parser); evidence M15/§B.13;
  §3 row 27, §6.6, §8.3, §10.5 target + named row, §10.6 plant, A.4; filed before S1.
- **issue N2 — §4.8 SD-41: userinfo read from `URL.userInfo`/`URI.userInfo`**, null for a two-`@` authority (P3), so the
  check, REDIR-12's strip, the paginator drop and `UrlRedactor` (#230) keep the password. Fix: userinfo = authority up to
  its last `@`, one function shared by all four; `SecretCheckTest` row; plant.
- **issue N3 — §4.6 SD-31: OkHttp `proxyAuthenticator` "407 only" is false** (miss of round-1 cell SD-31×A). OkHttp
  hands an origin's in-tunnel 407 to it; the managed lambda sent the proxy password to the origin (P5), violating
  TRANSPORT-30. Fix: managed lambda and the derived BYO client's wrapper answer only `CONNECT` or non-tunnel routes;
  TRANSPORT-30 amended; §3 row 13, §6.3, §8.3, §10.3 row, §10.6 plant, A.4, M17/§B.15; filed before S1.
- **issue N4 — §4.6 SD-31: JDK `authenticator()` "accepted and documented" rested on unprobed facts** (round-1 unreached).
  P6: answers any host's 401 beneath the check; a PROXY-only one turns a Basic 401 into a retryable `NetworkException`;
  JDK 21 drops `Authorization` with any authenticator, the managed proxy-credential builder included. Fix: KDoc requirement
  made actionable ("answer only `PROXY`") with both consequences; rejected-alternative reasons updated; §10.3 pin row;
  §1.4 row (pre-existing, left open, filed with M18 before S1); M18/§B.16.
- **issue N5 — §4.6 SD-29: native exception messages quote the request URL** (round-1 unreached). P4: the JDK transport's
  `URISyntaxException` and "unsupported URI" carry Auth's query key to the caller, Logging's cause and the span. Fix: the
  JDK transport fails such URLs with its own `IllegalArgumentException` (reason, index, redacted URL, no cause); OkHttp's
  messages kept (host/port only, P4); #256 row in §1.3; §6.3, §8.3, §10.3 row, §10.6 plant; §10.5 outcome rule now
  asserts no planted secret in any exception/log/event/span; `OpenTelemetryTracingTest` row (SD-102); M16/§B.14.
- **issue N6 — §4.11 SD-70: the new event and span routes inherit `UrlRedactor`'s open bypasses** (round-1 unreached;
  `new-route-open-bugs`). P7: #230, #313, `wss` userinfo. Fix: folded (#230 and #313 close, #515's generated test is
  the proof); §1.3 lists; §10.5 issue rows; `EventsTest`/`LoggingTest` two-`@` rows; §10.6 plants; M19/§B.17.
- **issue N7 — §6.8, §6.7, SD-75: stated rules with no test** (round-1 unreached D cells): no credential in
  `Call`/options (`AuthTest` hook row), context/payload `toString` (`RedactedToStringTest`, list checked against the
  tree), MDC fold on executor threads (`PropagationTest` `session=planted` row).
- **suggestion S1 — SD-99:** nothing setting trust or the registry may enter the Java-reachable tier → one sentence added.
- **question Q1 — OBS-12/13:** a bare `?token` / `#token` is kept verbatim by the spec; some APIs pass a key that way.
  Not changed (a spec decision for the maintainer).
- **question Q2 — TRUST-4:** a caller-set `Proxy-Authorization` on a trusted HTTPS origin through an HTTP proxy is sent
  inside the tunnel to the origin (OkHttp does not move it to `CONNECT`); kept as caller-supplied, not probed.

Counts: 7 `issue:` found, 7 fixed; 0 `nit:`; 1 suggestion applied; 2 questions.

## Collisions with concurrent edits

- Another edit added §B.12 while I wrote M15–M19: my probes were renumbered §B.13–§B.17 (M rows updated); the other
  reviewer's reproductions moved to §B.19 meanwhile; references re-checked consistent.
- SD-41's query-name comparison was rewritten by another edit (shared `lowercase()` with the redactor); my userinfo
  definition was added after it without changing it.
- Several fixes were applied by short read-replace-write Python scripts on exact unique strings (asserting one match),
  run immediately; two prose paragraphs (SD-99, §6.9's `EventsTest`) were rewrapped to 120 columns that way.

## Not fixed / left to the maintainer

- N4's JDK behaviours (unanswered Basic 401 → `NetworkException`; JDK 21 drops `Authorization` with any authenticator,
  the managed proxy-credential builder included) are left open in §1.4: the fix (proxy credentials without a
  `java.net.Authenticator`) is its own design, not probed here. To be filed with M18's probe before S1.
- The `\` leak (M15) and the in-tunnel 407 leak (M17) are unfiled at `a204323`; the design files them before S1. No
  GitHub writes in this round.
- SD-31 remains **needs maintainer confirmation**; N3/N4 ride on it. No new confirmation mark added.
- Long lines (>120) left in other reviewers' text: SD-70's URL-field line, §6.10, SD-62's `serverSentEventsFlow` line.

## Unreached cells

- JDK 17 (not installed): whether its `URL` accepts the `\` userinfo and whether its client drops `Authorization` with an
  authenticator — the design states 8/11/21 only.
- Q2 (caller-set `Proxy-Authorization` inside a tunnel): not probed.
- The JDK managed `ProxyAuthenticator` against a real tunnelled origin 407 re-sent without credentials (P5): observed,
  no design change needed; why the JDK re-sent once was not traced.
