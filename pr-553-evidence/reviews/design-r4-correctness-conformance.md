# design-r4 — correctness-conformance

Documents: the design, the issue ledger and the spec ledger (`docs/superpowers/specs/2026-12-16-*`), working tree over
`e2bddca` (later commits `ccf8eb4`…`eed0d9f` landed during the round; every edit below re-checked present after them).
Skills: `java-sdk-reviewing-prs` `references/correctness.md`, `references/conformance.md`; `java-sdk-verifying-changes`.

## Standards fetched (round 3's unreached cells)

Under `/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r4/std/`, from raw.githubusercontent.com:
`rfc3986.txt` (libwww-perl/URI master, 3,419 lines) and `rfc6454.txt` (scateu/communication-standard-collection master,
1,123 lines). Read whole: RFC 3986 §2.1–§2.4, §3.2–§3.3, §5.2 (incl. §5.4.1 examples), §6.2.3, Appendix D; RFC 6454
§3.2, §4, §5, §6, §8.4. Round 3's copies of RFC 9110 and the OTel conventions were reused for §4.2.4 and `url.full`.

## Probes

- `ui/UI.java` (JDK 8u514, 11.0.33, 17.0.21, 21.0.13): `new URL("https://a<c>b@ibm.example/p")` for every RFC 3986
  authority character. All accepted with host `ibm.example`, except `[` and `]` on JDK 21 (`MalformedURLException:
  Illegal character found in user-info`) and `@` (host empty, userInfo null). `https://ibm.example:/p` → port −1
  (default 443); `:0443` → 443; `https://bücher.example/p` → host `bücher.example`.
- `idn/BaseIdn.java` against `sdk-core-base.jar` (`a204323`), JDK 11.0.33: `KeyCredentialAuthStep(KeyCredential("secret-key"))`
  over a lambda client, `https://bücher.example/x` → the transport received `Authorization: secret-key`.
- `idn/O.java`: OkHttp 5.0.0 `HttpUrl.get("https://bücher.example/x").host()` → `xn--bcher-kva.example`;
  `java.net.IDN.toASCII` agrees.
- `box/Box.java` (JDK 21.0.13): with `-XX:-DoEscapeAnalysis -XX:-OptimizeStringConcat` a boxing call allocates 16 B/op
  (3 B/op with defaults), so NFR-18's "every optimisation that removes allocations turned off" was not shown wrong.
- Reads at `a204323`: `RetrySettings.retryableMethods` (configurable method set, `DEFAULT_RETRYABLE_METHODS =
  IDEMPOTENT_METHODS`); `HttpPipeline : HttpClient` with `execute(request, options)` → `send(request, options)`;
  `AuthStep` stamps any `https` request not carrying the cross-origin marker.

## Matrix

Columns: (a) consumer result on real input; (b) agrees with the design decision it cites; (c) agrees with the standard
text; (d) normative wording; (e) agrees with the other texts stating it.

| Row | (a) | (b) | (c) | (d) | (e) |
|---|---|---|---|---|---|
| SD-40 authority set `-._~%!$&'()*+,;=:[]@` + letters/digits | ok | ok | grammar union of §3.2.1–§3.2.3 ok; "letters" is ASCII `ALPHA` → F4 | F4 | §6.6 U+00E9 row needs ASCII → F4 |
| TRUST-1 origin, no-origin rule, default ports | ok | SD-40 ok | RFC 6454 §4 (steps 1, 2, 5, 6), §5 ok; RFC 3986 §3.2.2/§3.2.3/§6.2.3 ok | ok | §8.3 row → F8 |
| §6.6 `OriginTest` "authority characters accepted in a userinfo" | `[`/`]` throw on JDK 21, `@` is the two-`@` row | — | §3.2.1 userinfo excludes `[ ] @` → F5 | F5 | — |
| SD-41 evidence "RFC 3986 §3.2.1" | — | — | §3.2.1 deprecates only `user:password` → F6 | F6 | — |
| SD-42 / REDIR-14 relative `Location` | ok (`/x` + `y` → `/y`, worked by §5.2.3) | ok | §5.2 ok; absolute "as-is" skips §5.2.2's remove_dot_segments (base text) → Q1 | ok | ok |
| PAGE-19 query-only reference | ok | SD-44 ok | §5.2.2 `R.path == ""`, §5.4.1 `"?y"`, Appendix D's RFC 2396 note ok | ok | ok |
| OBS-11/OBS-16 "userinfo before the last `@`" | ok | SD-41/70 ok | single-`@` grammar unaffected; defensive reading ok | ok | ok |
| Glossary "Origin tuple (RFC 6454)" | "iff" ignores URLs with no origin → F7 | ok | RFC 6454 §5 GUID ≠ triple → F7 | F7 | TRUST-1 → F7 |
| RFC 6454 IDNA assumption (§4 note, §8.4) vs "no IDNA" | IRI trust root never trusted → F8 | SD-40 ok | departure documented in TRUST-1 | ok | §8.3 row wrong → F8 |
| Origin serialisation (RFC 6454 §6) | `SecretStripped.targetOrigin` format unstated → S1 | — | no claim made | — | — |
| OBS-44 `url.full` vs OTel note [4] | `***:***@` where the convention SHOULDs `REDACTED:REDACTED@` → F9 | SD-62 ok | SHOULD departure undocumented → F9 | ok | OBS-11 ok |
| REDIR-12 (keep) vs RFC 9110 §4.2.4 recipient SHOULD | strip-and-follow, no leak | ok | treat-as-error SHOULD not met; base behaviour → Q2 | ok | ok |
| `keep` rows (171 after this round), each read against the design | HTTP-9 → F1; RETRY-6 → F2; REDIR label → F10; the other 168 state behaviour the design keeps | ok | — | ok | ok |
| `delete` rows (117), each: behaviour gone or carried by its successor | PIPE-30's VM-error rule survives in SD-23 with no requirement → F3; PIPE-26's options-through-nesting gone but unlisted in §8.3 → F11; the other 115 gone or carried | ok | — | ok | ASYNC-2 vs SD-23 → F3 |
| Spec ledger hunks `2a7fbdc..e2bddca` (RETRY-12/15/30, REDIR-14, OBS-11/16/23/32/44, XCUT-6/12/19, TRANSPORT-20/21/30/35, CALL-7/11/12/18, ASYNC-3/4, PIPE-57/58, AUTH-37, PAGE-23/37, NFR-18, contradictions 22/26) | ok but OBS-44 → F9 | ok | RFC 9110 §5.6.7, OTel metrics/spans required attributes and `error.type` re-read: ok | ok | ok |
| Design hunks `2a7fbdc..e2bddca` (SD-26/27/30/32/40/41/42/55/62/69/70, M15–M22, §6.6, §8.3, §10.3–§10.8, §B) | ok | ok | RFC 3986/6454/9110 claims above | ok | ok |
| Issue ledger hunks | ok (the missing `Closes` line for M19 was resolved concurrently as an advisory) | ok | — | ok | ok |
| Round 3 unreached: RFC 3986 / RFC 6454 text | now read (above) | — | — | — | — |

## Findings (all fixed)

- **F1 issue — spec ledger HTTP-9 (`keep`, added `0b54a2c`).** HTTP-9 (and the joint §2 bullet "HTTP-9 / RETRY-1 /
  RETRY-6", which RETRY-1's row declared unchanged) makes the idempotent set the source of "the configurable retry
  allow-list"; SD-54 deletes `RetrySettings.retryableMethods` (read at `a204323`) and the Retry builder has no method set,
  so a `keep` left a requirement naming a removed mechanism, against the ledger's own "keep rows name nothing the
  redesign removes". Fix (reworded/added row text): HTTP-9 amended (the set feeds Retry's re-send gate; no option
  changes it); the joint bullet's phrase replaced by HTTP-9's row; RETRY-1's row points there; §1.1 gains the §4.2 row
  and §2's row names the bullet.
- **F2 issue — spec ledger RETRY-6 (`keep`, `0b54a2c`).** RETRY-6 says "POST/PATCH … are re-sendable only via the
  replayable-body path", contradicting amended RETRY-5/BODY-5/XCUT-10 (a body-less POST with `Idempotency-Key` is
  retried, SD-55); contradiction 1 omitted it. Fix: RETRY-6 amended for the header arm (set unchanged); contradiction 1
  lists it ("all five"); contradiction 26 says "RETRY-6's set … kept"; design A.3 gains the RETRY-6 row, and the two
  maintained "17" counts of A.3's rows (`e70d378`, `2a7fbdc`) are deleted rather than bumped.
- **F3 issue — spec ledger PIPE-30 (`delete`, `0b54a2c`) / PIPE-57 (`1470cb9`) / ASYNC-2.** PIPE-30's "fatal errors MUST
  NOT be swallowed" was deleted into PIPE-57, which routes every failure through the future, while SD-23 keeps "a
  `VirtualMachineError` is also rethrown on the executor thread" and `EngineTest` asserts it (closes #285): a surviving
  behaviour without a requirement. On a direct executor that rethrow also leaves `sendAsync` synchronously, which
  amended ASYNC-2 ("never thrown synchronously", two exceptions only) forbids. Fix (one sentence each): PIPE-57 states
  the rethrow with a conformance case; ASYNC-2 names it as the one other exception; contradiction 9 notes it.
- **F4 nit — design SD-40 (`0b54a2c`).** "letters" → "ASCII letters" (RFC 3986's `ALPHA`; §6.6's U+00E9 row requires it).
- **F5 nit — design §6.6 `OriginTest` (`b8cee26`).** "each of RFC 3986's authority characters accepted in a userinfo":
  RFC 3986 §3.2.1 excludes `[`, `]`, `@` from userinfo, JDK 21's `URL` throws on `[`/`]` there (probed), and `@` makes the
  two-`@` row. Narrowed to "userinfo characters (§3.2.1)"; the outside examples now say "outside its authority characters".
- **F6 nit — design SD-41 evidence (`a406a72`).** "RFC 3986 §3.2.1 (userinfo is a credential, deprecated in URIs)":
  §3.2.1 deprecates only the `user:password` form. Narrowed to that.
- **F7 nit — spec ledger glossary "Origin tuple" (`0b54a2c`).** "Two URLs share an origin iff all three match" is false
  for URLs with no origin (TRUST-1; RFC 6454 §5). Reworded: "iff each has one (TRUST-1) and all three match".
- **F8 issue — design §8.3 non-ASCII host row (`a406a72`).** It said such a host gets "a distinct origin"; under SD-40
  it has none, so a call sent to `https://bücher.example/…` — stamped by Auth at `a204323` (probed) and sent by OkHttp
  to `xn--bcher-kva.example` (probed) — is untrusted even as its own trust root and loses its credentials: an unstated
  behaviour break. Row reworded with the A-label remedy; no decision changed.
- **F9 issue — spec ledger OBS-44 (`e03fd41`).** OTel's `url.full` note says credentials SHOULD read
  `REDACTED:REDACTED@`; OBS-11/OBS-12 mandate `***`, an undocumented SHOULD departure (conformance step 3). Added the
  parenthetical stating it.
- **F10 nit — spec ledger "How the ledger is applied", Appendix C (`0b54a2c`).** "`keep` rows are unchanged" kept the 14
  kept REDIR rows' label "…in the synchronous stage-based pipeline" while amended REDIR rows take "Redirect handling".
  Reworded: keep rows keep their text; every row's label follows the exceptions.
- **F11 issue — design §8.3 (PIPE-26 deleted, `0b54a2c`).** At `a204323` per-call options reached a nested pipeline's
  `send` (`HttpPipeline.execute(request, options)`, read); under amended SEAM-11 they do not, so a nested pipeline keeps
  its own `maxRetries`, `security`, `operationName`. Not listed as a break. Added one §8.3 row.

Net lines: spec ledger +1, design +3, issue ledger 0.

## Not fixed

- **Q1 question.** REDIR-14's "absolute values are used as-is" (base text, kept by the amendment) skips RFC 3986
  §5.2.2's `remove_dot_segments` for an absolute reference; OkHttp normalises `..` itself, so the wire may differ by
  transport. Pre-existing; a filing candidate (no GitHub writes here).
- **Q2 question.** RFC 9110 §4.2.4: a recipient SHOULD treat userinfo in an untrusted `http(s)` reference as an error;
  REDIR-12 (kept) strips it and follows. No credential leaks; pre-existing; a filing candidate.
- **S1 suggestion.** `SecretStripped.targetOrigin`'s serialisation (RFC 6454 §6.2, `null` for a URL with no origin) is
  unstated; no text added.

## Unreached

- The thread protocol of SD-27/CALL-7/ASYNC-3/ASYNC-4 hunks and the proxy/JDK probes M17/M18/§B.19: read for consumer
  results and requirement agreement only, not re-probed (concurrency and contract angles' cells).

## Decisions marked "needs maintainer confirmation"

None added.

## Skill feedback

`conformance.md` step 3 (SHOULD departures) found F9 and step 4 (read cited sections whole) found F5/F6. Neither skill
says how to review a ledger's `keep`/`delete` verdicts semantically (F1, F2, F3, F11 came from reading each row's base
text against the design); not filed (no GitHub writes).
