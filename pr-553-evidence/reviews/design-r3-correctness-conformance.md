# design-r3 — correctness-conformance

Documents: the system design, the issue ledger and the spec ledger (`docs/superpowers/specs/2026-12-16-*`), working tree
over `2a7fbdc`. Base `a204323`. Skills loaded: `java-sdk-reviewing-prs` `references/correctness.md`,
`references/conformance.md`, `references/claims-and-process.md` (normative-sentence rule); `java-sdk-verifying-changes`
(SKILL.md).

## Standards text fetched (round 2 cited from memory)

All under `/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r3/std/`:
- RFC 9110 from `raw.githubusercontent.com/httpwg/httpwg.github.io/main/specs/rfc9110.html` (converted to
  `rfc9110.txt`). Read whole: §4.2.4 (userinfo deprecated; quotes RFC 3986 §3.2.1), §4.3.1 (origin = scheme, host,
  port, lowercased, default port), §5.6.7 (three HTTP-date forms, "MUST accept all three", rfc850 two-digit year MUST),
  §9.2.1 (GET/HEAD/OPTIONS/TRACE safe), §9.2.2 (safe ⇒ idempotent; "can be repeated automatically"; "SHOULD NOT
  automatically retry a request with a non-idempotent method unless…"; "SHOULD NOT automatically retry a failed automatic
  retry"), §10.2.2 (relative Location resolved against the target URI), §10.2.3 (Retry-After = HTTP-date /
  delay-seconds), §11.1 (auth-scheme case-insensitive), §11.6.1 (401 MUST carry a challenge; field may repeat), §15.4.4
  (303 → "a GET or HEAD request").
- WHATWG HTML `source` (raw.githubusercontent.com/whatwg/html/main/source), "Parsing an event stream": CR / LF / CRLF
  terminators, a CR "not followed by" LF ends a line, UTF-8 decode strips one BOM, "Once the end of the file is reached,
  any pending data must be discarded", last-event-ID buffer persists.
- OpenTelemetry semantic conventions `docs/http/http-metrics.md` and `http-spans.md` (raw.githubusercontent.com,
  open-telemetry/semantic-conventions main): `http.client.request.duration` unit `s`, Required `http.request.method`,
  `server.address`, `server.port`; `error.type` conditionally required, set to the status code when it "indicates an
  error"; client span kind MUST be CLIENT; 4xx SHOULD and 5xx set status Error on a client span.
- RFC 7616 / 7617 also fetched (httpwg mirror); no amended text depends on them.
- RFC 3986 and RFC 6454: not reachable (`www.rfc-editor.org`, `www.ietf.org`, `tools.ietf.org`,
  `datatracker.ietf.org` refused by the proxy; not on the httpwg mirror). See unreached cells.

Verified against that text: every RFC 9110 / WHATWG section number and quoted rule in the three documents (SD-55's
§9.2.1–§9.2.2 TRACE and non-idempotent claims; SD-59's §15.4.4; RETRY-15's three forms; AUTH-36's case-insensitive
scheme and repeated header; SSE-2/12/14/16 and SSE-42 against WHATWG; TRUST-1's origin against §4.3.1). All correct,
except the gaps fixed below (G3 two-digit year, G9 second SHOULD NOT, G10 §10.2.2 base).

## Probes

- `yy/YY2.java`: `DateTimeFormatter.ofPattern("dd-MMM-yy HH:mm:ss zzz")` parses `06-Nov-94 08:49:37 GMT` as
  `2094-11-06T08:49:37Z` on JDK 11.0.33 and 21.0.13 (`YY.java` with the weekday: `DateTimeParseException … derived from
  2094-11-06`).
- `yy/Base314.java` against `sdk-core-base.jar` (`a204323`): `DateTimeRfc1123.parse` → IMF-fixdate `1994-11-06T08:49:37Z`,
  RFC 850 and asctime `DateTimeParseException`.
- `yy/Base284.java` against `sdk-core-base.jar`: `DefaultRetryStep`, transport throwing `IOException` each send, a
  `shouldRetryException` that throws on its second call → `sends=2 surfaced=java.lang.IllegalStateException: shouldRetry
  predicate threw`, cause the predicate's `RuntimeException`, no suppressed on either (both attempts' failures dropped).
- Reads at `a204323`: `RetryRecovery.kt` classifies on `Retryable` for any throwable (lines 39–47, 384–386);
  `HttpRetryOptions.defaultShouldRetryException` → `RetryUtils.isRetryable(t)` (type walk only, no `Retryable`);
  `KeyCredentialAuthStep` prepends `KeyCredential.prefix`; `InstrumentationContext.isValid` KDoc "real (non-sentinel)
  identifiers".

## Matrix

Rows: each group of amended/new texts, the issue ledger's `fixed` rows, a sample of `delete` rows, and the design hunks
read. Columns: (a) consumer result on real input; (b) agrees with the cited design decision; (c) agrees with the
standard it cites (fetched text); (d) normative wording (one reading, BCP 14 keywords, spec style); (e) agrees with
the other ledger texts.

| Row | (a) | (b) | (c) | (d) | (e) |
|---|---|---|---|---|---|
| SEAM-2/11–18/24/28/30 | ok | ok | — | SEAM-17 "every completion" → G11 | ok after G11 |
| HTTP-34/35 | ok | SD-16/98 (`timeoutFrom` values) ok | — | ok | ok |
| BODY-4/5/17/24–29/31/34, BODY-38–41 | ok | SD-28/63/107 ok | — | ok | ok |
| CALL-1…18 | ok | SD-19–27, 50–53, 57 ok | — | ok | CALL-15 vs XCUT-12 → G13 |
| PIPE-10/14/37, PIPE-41…61 | PIPE-14 wrong for CALL hooks → G12 | ok | — | ok | PIPE-58 vs EVT-5 → G14 |
| PLUG-1…17 | ok (PLUG-5/7 Kahn examples worked by hand) | SD-35–39 ok | SemVer 2.0 §11 ok | ok | PLUG-16 vs XCUT-6 → G5 |
| RECOV-32/33 (move) | ok | SD-65/66 | — | ok | ok |
| RETRY-1…13 amends | RETRY-12 "cap" reads as clamp → G8 | SD-54 | — | G8 | RETRY-46 ok after G8 |
| RETRY-15/20/21/22 | RETRY-15 two-digit year → G3 | SD-55 | §5.6.7 MUST missing → G3; "delta-seconds" vs RFC "delay-seconds" → G3 | ok | ok |
| RETRY-23…45, RETRY-46…50 | ok | SD-21/25/55 ok | §9.2.2 second SHOULD NOT undocumented → G9 | ok | ok |
| RETRY-30 (delete) | behaviour survives untested-by-spec → G6 | design keeps it (`EngineTest` 10,000) | — | — | — |
| REDIR-5/8/9/14/16–28, REDIR-29–31 | ok | SD-42/46/59 ok | §15.4.4 ok; §10.2.2 base departure undocumented → G10 | ok | ok |
| TRUST-1…10 | ok | SD-40–46 ok | RFC 9110 §4.3.1 ok; RFC 3986 §3.2 character list ok (from memory) | ok | ok |
| AUTH-1…11, 26–37, 39–45 | AUTH-37 "never blocking" false with no executor → G4 | SD-56/57 | §11.1/§11.6.1 ok | ok | ok after G4 |
| PAGE-19/23/25/28/29/33/36/37 | ok | SD-44/84 ok | RFC 3986 §5.2 `?`-only reference (from memory) ok | ok | ok |
| SSE-2/12/14/16/39, SSE-42 | ok | SD-83 ok | WHATWG terminators, BOM ok; EOF dispatch is #338's recorded divergence | ok | ok |
| OBS-12/16/17/18/20/23–26/30–39/41–46 | OBS-44 drops #262's error rule → G1; OBS-32 attributes → G2 | OBS-44 vs SD-62 → G1 | OTel metric and span conventions → G1, G2; W3C ids ok | ok | OBS-23 vs OBS-26 → G7 |
| EVT-1…14 | ok | SD-70–73 ok | — | ok | EVT-5 vs PIPE-58 → G14 |
| CFG-14/20/21/28/37 | ok | SD-14/27/98 ok | — | ok | ok |
| TRANSPORT-1/3–5/7/9/12/17/20/21/23/30–37 | ok | SD-29–32/104 ok | — | TRANSPORT-20/21 conformance assumes a stage → G15 | ok after G15 |
| ASYNC-1–4/6/8–11/17/19/21–26 | ok | SD-27/47/48/80–82 ok | — | ok | ok |
| XCUT-1–7/10–12/14/16/17/19/20 | XCUT-6 vs SD-23 → G5 | ok | — | XCUT-12 "no caller MAY" → G13 | ok after G5/G13 |
| NFR-8/17/18/19/20 | ok | SD-6/7/33/87 ok | — | ok | ok |
| Glossary §1.3, prose §1.2 | ok | ok | Origin tuple vs RFC 9110 §4.3.1 ok | ok | ok |
| Contradictions §4.1 rows 1–26 | row 26 incomplete → G9 | ok | §9.2.2 → G9 | ok | ok |
| `delete` sample (BODY-36, CTX-11…13, PIPE-9, PIPE-11, PIPE-23, PIPE-38, RECOV-1/3/4/6/9/12/13, RETRY-14, RETRY-28, RETRY-30, RETRY-32, OBS-27, ASYNC-16, TRANSPORT-8) | RETRY-30 → G6; the rest gone or carried by the named successor | ok | — | ok | ok |
| Issue ledger, all 36 `fixed` rows | #249 → G5; #284 → G16; #314 → G3; #254 wording → G17; the other 32 name a real mechanism | ok | — | ok | ok |
| Design hunks c7a7fdc..2a7fbdc read for consumer results: SD-21, SD-25 (6)–(8), SD-26 rejection unwind, SD-27, SD-29 messages, SD-30, SD-31, SD-32, SD-40, SD-42, SD-55, SD-57, SD-59, SD-62, SD-63, SD-64, SD-69, SD-70, SD-80–SD-83, SD-87, SD-98, SD-102, SD-104, §8.2/§8.3 | ok except as above; §8.3 missing the `Retryable` runtime-exception break → G5; §8.2 KeyCredential prefix → G18 | — | — | — | — |
| Round-2 unreached: RFC 9110 / WHATWG text | now fetched and read (above) | — | — | — | — |

## Findings (all fixed)

- **G1 issue (spec ledger OBS-44).** The new requirement said attempt spans end "with the error when one escapes" and
  named only method, URL and status, so a 503 attempt span ended as a success — #262's defect, which SD-62 (round 2's
  G5) fixed — and it lacked `server.address`/`server.port`, which the OTel client-span convention requires. A port
  following the verbatim text reintroduces #262. Fix: OBS-44 names the convention's attributes, ends the span as an
  error with `error.type` on an escaped exception or a status ≥ 400, states the client/internal kind convention the
  `Tracer` documentation carries, and its conformance checks the 503 span.
- **G2 issue (spec ledger OBS-32; design SD-69).** "tagged with the method and either the status code (success) or the
  error type (failure)" omits the convention's Required `server.address`/`server.port` and gives a 503 no `error.type`
  (the convention sets it to the status code). Fix: OBS-32 lists the required attributes (from `CallFinished`'s
  redacted URL) and the ≥ 400 rule; conformance over a 200, a 503 and a refused connection; SD-69's recipe sentence
  says the same.
- **G3 issue (spec ledger RETRY-15; design SD-55, §6.8 Retry row, §10.5 #314 row; issue ledger #314).** RETRY-15 adds
  RFC 850 dates but not RFC 9110 §5.6.7's MUST for their two-digit year; `DateTimeFormatter`'s `yy` reads `94` as 2094
  (probed), so the RFC's own example gives a delay Retry gives up on, where 1994 is past and re-sends at once. Fix: the
  rule in RETRY-15 and SD-55 (with the probe), a `RetryAfterTest` row, #314's proof with its `a204323` result (probed).
  Also "delta-seconds" → RFC 9110's "delay-seconds", and the section number named.
- **G4 issue (spec ledger AUTH-37).** "every caller … never blocking on a valid token" is false where SD-57 runs a
  refresh ahead of expiry inline on a caller with no executor. Fix: AUTH-37 states the executor case and the inline
  fallback exactly as SD-57 does.
- **G5 issue (spec ledger XCUT-6; issue ledger #249 row and closing line; design §8.3).** XCUT-6 required any custom
  error type declaring `Retryable` to take part in retry, while PLUG-16 and SD-23 propagate every non-`IOException`
  after one attempt (and `RetryContext.error` is an `IOException?`): two verbatim MUSTs that cannot both hold. The #249
  row's proof ("a `RuntimeException : Retryable` … is retried") cannot pass under SD-23. And `RetryRecovery` at
  `a204323` retries such exceptions (read), a behaviour break §8.3 did not list. Decision: keep SD-23 (no new
  mechanism; a transport failure is an `IOException` by TRANSPORT-20, and `ThrowOnHttpError` belongs at CALL by
  PIPE-37). Fix: XCUT-6 scoped to I/O error types with the non-I/O rule and conformance; #249's proof now an
  `IOException : Retryable(false)` (retried by the stage stack at `a204323`, per `RetryUtils.isRetryable`), its declined
  scenarios named and its `Closes` line annotated; a §8.3 row.
- **G6 issue (spec ledger RETRY-30; counts).** RETRY-30 was deleted with "Successor: none", yet the design keeps the
  property it guarded and tests it (`EngineTest`: `maxRetries(10_000)`, zero delay, inline stage, every driver, no
  `StackOverflowError`): a surviving behaviour lost its requirement. Fix: RETRY-30 amended mechanism-neutrally; §1.1
  row 9.5; §5 totals (164 amend, 117 delete), RETRY per-prefix row, Appendix C arithmetic (665 rows); design §9.1's
  counts. Re-derived with §5's own command after the edit.
- **G7 nit (spec ledger OBS-23; design SD-102).** OBS-23 skipped the MDC push only for an all-zero trace id while OBS-26
  treats an all-zero span id as no trace too. Fix: both ids, in OBS-23 and SD-102 (which matches `isValid`'s "real
  (non-sentinel) identifiers" at `a204323`).
- **G8 nit (spec ledger RETRY-12; design SD-54 left as is).** "a 60 s cap on any single wait" reads as a clamp (RETRY-9
  uses "cap" for clamping), contradicting RETRY-20/RETRY-46's give-up. Fix: RETRY-12 says a longer delay is not shortened
  but gives up.
- **G9 issue (design SD-55, the A.4 row, spec ledger contradiction 26, issue ledger's filing list).** RFC 9110 §9.2.2
  also says "A client SHOULD NOT automatically retry a failed automatic retry"; RETRY-12's 3-send default does, and the
  documents, which cite §9.2.2, named only the other two departures (conformance.md step 3: an undocumented SHOULD
  departure is an `issue:`). Fix: documented as deliberate (server-paced 429/503 are follow-ups §10.2.3 asks for;
  `maxRetries(1)` is the remedy), added to the filed contradiction.
- **G10 nit (spec ledger REDIR-14; design SD-42).** Resolving against Redirect's input departs from RFC 9110 §10.2.2's
  target URI where an ATTEMPT handler rewrote the URL; undocumented. Fix: REDIR-14 and SD-42's evidence state it.
- **G11 nit (SEAM-17, PIPE-33 and ASYNC-7 reasons, design §6.12 and §9.3 rows).** "every completion of the future
  aborts the call" contradicts ASYNC-3/ASYNC-20 (the engine's own completion aborts nothing). Fix: "every external
  completion", five places.
- **G12 nit (spec ledger PIPE-14).** "it does not carry into the next redirect hop" applied to every `onRequest` hook,
  while a CALL hook's request is Redirect's input (TRUST-7). Fix: ATTEMPT handlers' requests do not carry, CALL's do.
- **G13 nit (spec ledger XCUT-12).** "no caller MAY wait" is not a BCP 14 form, and "never ends the fetch for the
  others" is false for a fetch run inline (CALL-15). Fix: "SHOULD", and the inline restart stated.
- **G14 issue (spec ledger EVT-5).** "never on the cancelling, timer or scheduler thread" contradicts PIPE-58's
  rejection unwind on the rejecting thread (and SD-70's table, which states the exception). Fix: EVT-5 names it.
- **G15 nit (spec ledger TRANSPORT-20, TRANSPORT-21).** Conformance asserted `executeAsync`'s stage on every transport,
  while OkHttp's returns null (SD-30, SEAM-16). Fix: "where it returns one".
- **G16 issue (issue ledger #284; design SD-55).** #284 asks that a throwing predicate or delay keep the in-flight
  failure and the trail; the row's proof covered only the close, and SD-55 did not say the trail reaches the predicate's
  exception (RETRY-34 requires it). Fix: SD-55 and the proof state it; `a204323` result probed (`Base284`).
- **G17 nit (issue ledger #254).** "the defect stays in `LoggableRequestBody`" read as unfixed under a `fixed` verdict.
  Fix: "lives in … and fixes" with SD-63's mechanism.
- **G18 nit (design §8.2 KeyCredential row).** Amended AUTH-26 drops base's `prefix`; the migration row did not say
  where it goes. Fix: the prefix goes into the verbatim key, with the example.

Reconciled with concurrent edits: #324's `events(…)` → `serverSentEvents(…)` had been fixed by another reviewer before
my edit; I left it. Every fix was re-grepped after the round's concurrent edits and is present (38 anchors checked).

## Not fixed

- Filing the RETRY-5 / RETRY-12 / RFC 9110 §9.2.2 contradiction is a GitHub write; SD-94 schedules it before S1.
- Lines 28–31 of the spec ledger (a command inside an indented code block) exceed 120 characters; not mine and a
  command cannot be rewrapped without changing it.

## Unreached cells

- RFC 3986 (§3.2 authority characters, §3.2.1, §5.2 query-only reference) and RFC 6454 (origin): text not fetchable
  (IETF hosts refused by the proxy; not on the httpwg mirror). TRUST-1/PAGE-19/REDIR-14 were checked against RFC 9110's
  §4.2.4/§4.3.1/§10.2.2, which quote or restate the relevant parts, and against the RFC 3986 grammar from memory; not
  re-read from the text.
- Allocation-gate numbers, module table, API dumps (other angles), as in round 2.

## Decisions marked "needs maintainer confirmation"

None added. G5 keeps SD-23 (the design's decision) and makes the spec texts agree with it.

## Skill feedback

`conformance.md` step 4 (read the cited section whole) found G3 and G9, and
`otel-names-follow-the-convention` found G1 and G2. Neither skill says how to review a spec ledger whose texts are
applied verbatim (a design document, no head to run), as rounds 1 and 2 also noted; nothing filed (no GitHub writes).
