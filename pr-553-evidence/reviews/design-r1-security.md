# design-r1 — security angle (system design only)

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (uncommitted, base `a204323`).
Loaded: `CLAUDE.md`; `.claude/skills/java-sdk-reviewing-prs/references/robustness.md` (item 5, `new-route-open-bugs`,
`boundary-guard-read-whole`); `java-sdk-designing-code` SKILL.md and `design-rules.md`
(`credentials-stay-with-the-seed-origin`, `secrets-leave-only-through-a-redactor`, `redactor-masks-what-it-cannot-parse`),
`deciding-once.md` (`redirect-safety-at-the-choke-point`, `native-defaults-pinned`). Approved design anti-goal 1, §5.1,
§7.4, §7.5, §17. Issues #228, #268, #159, #244, #9, #514, #303 (read via `gh api`). Spec rows REDIR-1…28, AUTH-26…38,
XCUT-15…21, OBS-10…19, PAGE-19/23, TRANSPORT-1…11/30.

## Probes run (all at `a204323`, throwaway dirs under the scratchpad `probes/security-r1/`)

- P1 `HostProbe.kt` (sdk-core jar at `a204323` + okhttp-jvm 5.0.0): `DefaultRedirectStep` + `KeyCredentialAuthStep(
  KeyCredential("secret", X-Api-Key))`, lambda transport, 302 `Location: https://ıbm.example/next` (inbound header via
  `addUnsafeNonAscii`) → `request 2: host=U+0131bm.example X-Api-Key=secret`. OkHttp `toHttpUrl().host` of that host →
  `xn--bm-gpa.example`; `İbm` → `xn--ibm-8dc.example`; `IDN.toASCII("straße.example")` → `strasse.example` vs OkHttp
  `xn--strae-oqa.example`; `URI.host` → null for all non-ASCII hosts (JDK transport cannot send them).
- P2 `Fold.kt` over U+0080…U+10FFFF on JDK 8u514, 11.0.33, 21.0.13: `Char.equals(ascii, ignoreCase = true)` matches
  exactly U+0130, U+0131, U+017F, U+212A; `lowercase()` maps only U+212A to ASCII.
- P3 `Ok.kt`: OkHttp host for U+017F → `sey.example`, U+212A → `key.example`, U+0131/U+0130 → punycode (other domains).
- P4 read `RetryAndFollowUpInterceptor.followUpRequest` (okhttp-jvm-5.0.0-sources): line 224
  `HTTP_UNAUTHORIZED -> return client.authenticator.authenticate(route, userResponse)`, not gated by `followRedirects`.
- P5 read transports: both drop `Host` (`RestrictedHeaders`, TRANSPORT-11); inbound headers keep non-ASCII
  (`addUnsafeNonAscii`); OkHttp builds the URL with `Request.Builder.url(request.url.toExternalForm())`.
- P6 `gh api -X GET search/issues` for `IDN`, `punycode`, `dotless`, `hostsEqual`, `isCrossOrigin`, `Unicode host` →
  nothing relevant: the P1 leak is unfiled.

## Matrix

Rows: the design's components. Columns: (A) can a credential reach an origin the caller did not trust; (B) can a secret
be logged or emitted unredacted; (C) can a plugin widen trust; (D) is the closure tested with a plant. Cell = verdict
(finding id where one was found) → closing SD and test after the fixes.

| Component | A: reach untrusted origin | B: logged / emitted | C: plugin widens trust | D: tested + plant |
|---|---|---|---|---|
| SD-40 origin comparison | F1 (lookalike hosts trusted if folded with `equals(ignoreCase)` or IDNA; live today, P1) → fixed: ASCII-only folding | n/a (origin strings hold no secret) | no (comparison only) | `OriginTest` M13 rows; §10.5 lookalike row; §10.6 plant `equals(ignoreCase = true)` / `IDN.toASCII` |
| SD-40 `trustOrigin` parsing | closed (absolute http(s) only); nit F13 wildcard `*` host accepted silently → fixed | n/a | closed by SD-35 scope (F2) | `OriginTest` `*` row |
| SD-41 secret check: what it inspects | F3: query names matched exactly (case/encoding variants escape), userinfo not stripped, origin judged unstated (authenticator re-aiming) → fixed | `SecretStripped` names only; nit F14 raised when nothing removed → fixed | n/a | `SecretCheckTest`; §10.5 carriers incl. variants; §10.6 exact-match and judge-Auth's-input plants |
| SD-41 placement (after Auth, before Logging; replay included) | closed: no handler position after Auth; the replay passes it (SD-56) | closed: Logging sees the stripped request | n/a | §10.5 rows; §10.6 "invert the trusted test" |
| Header-name case, duplicates | closed by `HttpHeaderName` equality and `Headers.Builder.remove` (all values; read at `a204323`) | closed | n/a | `SecretCheckTest` repeated-header and case rows (added) |
| SD-42 Redirect hop from own input | closed (#228) | n/a | n/a | §10.5 hop row; §10.6 plant |
| Redirect: https→http downgrade | closed: REDIR-15 default rejects; opt-in hop untrusted by scheme → credential-free | n/a | n/a | §10.5 plaintext row |
| Redirect: userinfo in `Location` | closed by REDIR-12 (kept); now also stripped by SD-41 on untrusted | URLs redacted OBS-11 | n/a | §10.5 userinfo carrier |
| Redirect: port/scheme differences | closed (SD-40 tuple; default ports filled) | n/a | n/a | §10.5 targets; `OriginTest` |
| Redirect: cross-origin 307/308 with body | main pipeline: caller-allowed (REDIR-3/4), out of scope, now stated in §1.4; side pipeline: F6 `client_secret` form re-sent cross-origin under a widened `allowedMethods` → fixed SD-52 (3) | n/a | n/a | `SidePipelineTest` 307 row |
| Transport-native redirects (SD-31) | closed for managed and BYO (derive / reject) | n/a | n/a | §10.3 302 row; §10.5 native-bypass row |
| BYO client native 401 answering (SD-31) | F7: OkHttp BYO `authenticator` answers an untrusted host's 401 with credentials (P4) → fixed (derived `Authenticator.NONE`); JDK `authenticator()` kept, documented; BYO interceptors stated out of scope | n/a | n/a | §10.3 BYO-authenticator row + plant |
| `Host` header steering (virtual hosting) | closed by TRANSPORT-11 (both transports drop `Host`, P5); not in the kit → nit F15 fixed (contract row) | n/a | n/a | §10.3 `Host` row |
| SD-43 Auth on untrusted / plaintext | closed; F8 part: `onChallenge` on an untrusted 401 not explicitly excluded → fixed (another edit landed the same, reconciled) | AUTH-28 message names schemes only | n/a | §10.5 #9, #244 rows |
| SD-56 challenge replay | F8: replay over `http` to a trusted origin not covered by AUTH-28 → fixed (throws, 401 closed) | n/a | n/a | §10.5 challenge row |
| Signing authenticators | closed: run last, no position after Auth; untrusted → not run; the check judges Auth's output origin (F3) | signer headers redacted if declared; query values redacted by allow-list default | n/a | §10.5 authenticator-rewrites-URL cells |
| SD-44 paginators (#268) | F4: anchor honoured only by `HttpPipeline`; a lambda or forwarding `Sender` copies the template's `Authorization` to B → fixed (paginator drops built-ins itself; anchor survives `newBuilder()`; `Sender` KDoc) | n/a | anchor internal, unreachable | §6.10 lambda/forwarding rows; §10.5 lambda row; §10.6 plant |
| SD-45 nested `asTransport()` | F9: a delegating transport passing `Call.NONE` makes the nested pipeline trust the outer redirect target → stated as SEAM-11 contract (runtime cannot distinguish); not closable in code | n/a | n/a | §10.5 delegating-transport path (passes `call`) |
| SD-52 side requests | F5: side request trusted as its own root → any handler copying the call's request or `response.request` sends credentials anywhere → fixed (inherits parent's set; first hop with a secret to untrusted throws) — needs maintainer confirmation | F5b: side Logging cap bypassed by options' `Logging.LEVEL` → fixed | F5 (side request widened trust) → fixed | `SidePipelineTest` rows; §10.6 plants |
| Token endpoints (Basic / body secrets) | Basic header: governed by SD-52 (1); body secret: out of scope (§1.4) | HEADERS cap (SD-52 (2)) | n/a | `SidePipelineTest` deciding input |
| SD-35 install scope | n/a | n/a | F2: guard "during install()" unspecified; a kept builder reference calls `trustOrigin` later or from another thread → fixed (per-install scope object) | `InstallScopeTest`; §10.5 plugin-widening row; §10.6 flag plant |
| SD-36 reserved ids / slot config | n/a | n/a | closed (internal + class identity) | `InstallScopeTest` reserved id |
| SD-57 authenticators | n/a | F11: authenticator `toString` / `describe()` not covered by "credential type" → fixed | n/a | `AuthTest` toString row |
| `Call`, `RequestOptions`, attributes (§6.1) | n/a | nit F12: unstated that no SDK code stores a credential there → fixed (SD-57) | handlers cannot change options; `Chain.with` scoped | unreached: no test asserts absence (a code-review fact) |
| SD-64 Logging levels | n/a | F10: a third-party interceptor's chain attribute raises the level to bodies (XCUT-19 (e)) → fixed (chain may only lower); query secrets in allow-list → nit fixed | n/a | `LoggingTest` deciding inputs; §10.6 plant |
| SD-70 / SD-71 events, `Monitor`, raw sinks | n/a | F6b: `AttemptFinished.headers` deny-listed (registry only) → `Set-Cookie`/token headers verbatim to every subscriber, against XCUT-19 (c); URL fields other than `CallStarted.url` unmarked; `reason` unspecified → fixed (default-deny, all URLs redacted, no messages) | sinks observe only | `EventsTest` rows; §10.6 plant |
| `describe()` (SD-39) | n/a | closed: names only; authenticators via redacting `toString` (F11) | n/a | `DescribeTest` golden text (exists) + `AuthTest` row |
| Exception messages (SD-22, SD-29, SD-43) | n/a | nit F16: messages the engine/`TransportFailures` write unconstrained → fixed (no URL or redacted) | n/a | unreached: no test named for message content beyond SD-43's; recorded as a gap below |
| SDK-implemented contexts / payload `toString` (SD-75) | n/a | F11b: `RetryContext`/`RedirectContext` hold `response.request` (stamped); `Request.toString` prints headers (#303) → fixed (not data classes, no header/query values) | n/a | unreached: no named test; recorded below |
| Fast paths (SD-18) | closed: only when trust root = request origin; side calls added | n/a | n/a | §10.5 paginator-over-empty-pipeline row |
| Plaintext §5.1 vs §7.5 (§3 row 8) | closed by SD-43 (§7.5 wins); consistent across §3, §5.3, §6.6 | n/a | n/a | §10.5 plaintext row |
| MDC / context propagation | no credential carried by the SDK | MDC folding allow-listed (OBS-10, unchanged) | n/a | unreached: not a credential route; no new test |
| SSE `Flow`/`Flux`, adapters | pass the request and options to `Sender`; no re-aiming | n/a | n/a | n/a |
| #303 (`Request`/`Response`/`Headers` `toString`) | n/a | pre-existing, classes not rewritten → stated in §1.4 | n/a | n/a (stays open) |

## Findings and fixes

Location by section heading of the document.

- **issue F1 — §4.8 SD-40: origin comparison under-specified; lookalike hosts trusted.** "lower-cased host … compared as
  strings" admits `equals(ignoreCase = true)` (today's `CrossOriginRedirectMarker.hostsEqual`) and IDNA. P1/P2/P3: the
  former matches `ıbm`/`İbm` to `ibm` while OkHttp sends them to other registered domains; P1 shows today's pipeline
  stamping the key on that hop; IDNA (`IDN.toASCII`) maps `straße` to `strasse` where OkHttp connects to
  `xn--strae-oqa`. Fix: SD-40 pins ASCII-only folding, no IDNA, no trailing-dot or IP canonicalisation (fail-safe
  direction argued), deciding input, rejected alternatives, `*` host rejected; M13 row (§2.4), §B.8, `OriginTest` rows,
  §10.5 lookalike target and row, §10.6 plants, §8.3 behaviour row, §3 row 27, A.4 row; states the leak is unfiled at
  `a204323` and is filed with M13's probe before S1.
- **issue F2 — §4.7 SD-35: install guard mechanism.** "During a plugin's `install()` … throw" leaves a kept builder
  reference (called after `install()` returns, or from a plugin thread) able to `trustOrigin` on the application's
  builder. Fix: per-install scope object (application-only methods always throw; everything throws after return);
  deciding input; rejected flag/thread-local; §3 row 26, `InstallScopeTest`, §10.5 row, §10.6 plant, A.1 row 24.
- **issue F3 — §4.8 SD-41: what the check inspects.** Exact query-name matching lets `API_KEY`/`api%5Fkey` escape; URL
  userinfo not stripped; the origin judged (Auth's input or output) unstated; `SecretStripped` raised unconditionally.
  Fix: decoded, ASCII-case-insensitive, every occurrence, rest of query byte-exact; userinfo stripped; judges its own
  input (Auth's output); raised only when something removed; caller-set custom headers secret only when registered;
  `SecretCheck.BUILT_IN_HEADERS` constant; deciding input; `SecretCheckTest`; §8.3 row updated.
- **issue F4 — §4.8 SD-44: paginator anchor reaches only `HttpPipeline`.** "a third-party `Sender` ignores it" leaves
  #268 open for lambda/forwarding Senders (template `Authorization` copied to B), against
  `credentials-stay-with-the-seed-origin`. Fix: the paginator drops the built-in secret headers and userinfo on a
  cross-origin page itself; anchor survives `newBuilder()`/merge; `Sender` KDoc for forwarders; tests in §6.10, §10.5;
  §10.6 plant; §8.3 row.
- **issue F5 — §4.9 SD-52: side requests trusted as their own root.** Any handler copying the call's request or
  `response.request` (which carries Auth's stamp) into `call.send`/`sideSender` sends credentials to any host;
  contradicts TRUST-10 and approved §7.5's intent. Fix: side calls inherit the parent's trusted set; first hop carrying
  a secret to an untrusted origin throws an actionable `IllegalStateException`; marked **needs maintainer
  confirmation** (token endpoints on other hosts with header client auth need `trustOrigin`); header list, §3 row 15,
  SD-18, SD-40, §5.3, §6.6, §6.7, SD-57 KDoc note, tests, §10.6 plants, A.1/A.4 rows.
- **issue F5b — SD-52/SD-64: side Logging cap bypass.** Cap applied to the plugin level only; options' `Logging.LEVEL`
  (parent's or the side call's) would log a token request's `client_secret` and the token response. Fix: cap applies to
  the effective level; test row.
- **issue F6 — SD-52: side Redirect re-sends a `client_secret` body cross-origin** when the main `allowedMethods` is
  widened. Fix: rule (3); test row; §1.4 row states the main-pipeline counterpart (caller-allowed) as out of scope.
- **issue F6b — §4.11 SD-70: event payload redaction.** `AttemptFinished.headers` deny-listed by the registry only, so
  `Set-Cookie` and server-issued token headers reach every `Monitor` subscriber and raw sink verbatim (XCUT-19 (c)
  default-deny); `CallFinished.url`, `AttemptStarted.url`, `RedirectFollowed.from/to` not marked redacted; `reason`
  could carry a message with a URL. Fix: one policy paragraph; table cells; `EventsTest` rows; §10.6 plant; A.4 row.
- **issue F7 — §4.6 SD-31: BYO OkHttp origin `authenticator`.** OkHttp asks `client.authenticator` on every 401 (P4), so
  a BYO authenticator answers an untrusted redirect target's 401 with the caller's credentials, beneath the secret check.
  Fix: derived `authenticator(Authenticator.NONE)`, `proxyAuthenticator` kept; JDK `authenticator()` kept and documented
  (cannot split 401/407); BYO interceptors stated in §1.4; SD-31 title, header list, §3 row 13, §6.3 behaviour and table,
  §8.3 row, §10.3 contract row, §10.5 row, §10.6 plant, TRANSPORT-35 text.
- **issue F8 — §4.8 SD-43 / §4.10 SD-56: challenge paths.** `onChallenge` on an untrusted host's 401 not explicitly
  excluded (another edit landed the same exclusion in SD-56 concurrently; SD-43 now states it too, consistent); a
  replacement over `http` to a trusted origin had no AUTH-28 check. Fix: SD-43 wording; SD-56 throws after closing the
  401; §10.5 row.
- **issue F9 — §4.8 SD-45: delegating transports.** A wrapper calling `delegate.execute(request)` hands a nested pipeline
  `Call.NONE`, which then trusts the outer redirect's untrusted target. Not closable in code (indistinguishable from a
  direct `asTransport().execute`), so stated as a transport contract: SEAM-11 amended, `HttpClient` KDoc, SD-29; §10.5
  path through a delegating transport that passes `call`.
- **issue F10 — §4.10 SD-64: chain attribute raises logging.** A third-party upstream interceptor's
  `Chain.with(Logging.LEVEL, BODY_AND_HEADERS)` overrides the application's level and logs bodies (passwords, tokens),
  against XCUT-19 (e). Fix: chain attribute may only lower; deciding input; rejected alternative; `LoggingTest`; §8.3 row;
  §10.6 plant.
- **issue F11 — SD-57 / SD-75: `toString` of credential holders.** "Every credential type's `toString` redacts" left
  authenticators (holding keys/passwords) and `describe()`'s printing of them unstated; `RetryContext`/`RedirectContext`
  hold `response.request` whose `Request.toString` prints `Authorization` (#303). Fix: authenticators' `toString`
  scheme/placement only; SDK-implemented types and payloads not data classes, `toString` prints no header/query value;
  `AuthTest` row; §1.4 row for #303.
- **nit F12 — SD-57:** no statement that the SDK stores no credential in `Call`/options/attributes → added.
- **nit F13 — SD-40:** `trustOrigin` with a `*` host silently never matched → rejected with `IllegalArgumentException`.
- **nit F14 — SD-41:** `SecretStripped` raised even when nothing removed → only when something removed.
- **nit F15 — §10.3:** `Host`-header steering closed by TRANSPORT-11 but the kit never checks it for third-party
  transports → contract row added.
- **nit F16 — SD-29:** messages written by `TransportFailures`/the engine could carry a full URL → "no URL, or redacted".
- **nit F17 — SD-64:** said only headers in the registry are never logged verbatim; SD-41 covers query values too →
  aligned.
- **nit F18 — header paragraph:** "Seven are so marked" is a maintained count (CLAUDE.md "Derive counts") and became
  wrong with SD-52 → count removed, list updated (SD-31 description, SD-52 added); the paragraph was rewrapped.

Counts: 13 `issue:` (F1–F11 with F5b, F6b) and 7 `nit:` (F12–F18), all fixed in the document.

## Collisions with concurrent edits

- SD-56 had already gained "(an untrusted one reaches no authenticator, SD-43; AUTH-30 amended)"; my SD-43 edit states
  the same rule from the other side; consistent, nothing reverted.
- §10.5 had been rewritten into #514's cross product by another edit; I extended its axes (variant query names,
  userinfo, authenticator re-aim, delegating transport, lookalike targets) and rows instead of restructuring.
- `OriginTest` had been added by another edit; I extended it (lookalikes, `*` host) and added `SecretCheckTest` beside it.
- §B.9/§B.10 were added by others after my §B.8; numbering consistent (M13 → §B.8).
- One edit (A.1 rows 24 and 26) was applied by a short whole-file read-replace-write script rather than the Edit tool;
  the file was re-checked afterwards and the surrounding concurrent changes were present.

## Not fixed / left to the maintainer

- SD-52 (side calls inherit the parent's trusted set) is marked **needs maintainer confirmation**; the recommended answer
  and the alternative (own-origin trust plus documentation) are in SD-52.
- SD-31's addition (OkHttp BYO `authenticator` off) rides on SD-31's existing confirmation.
- The lookalike-host leak (P1) is live at `a204323` and unfiled; the design says it is filed with M13's probe before S1.
  I did not file it (no GitHub writes in this round).

## Unreached cells

- `Call`/options "no credential stored" (column D): an absence property, held by review, not by a test.
- Exception-message content beyond SD-43's message (column D): no named test asserts the engine's and
  `TransportFailures`' messages carry no unredacted URL.
- SDK-implemented context and payload `toString` (column D): no named test; SD-75 states the rule only.
- MDC/context propagation (column D): not a credential route; not tested for secrets.
- JDK BYO `authenticator()` behaviour against an untrusted host's 401: not probed (the JDK's `java.net.Authenticator`
  path); the design documents it rather than claiming a behaviour.
- `UrlRedactor` correctness itself (OBS-11…16, #313, #515): outside this PR's mechanisms; relied on, not re-probed.
