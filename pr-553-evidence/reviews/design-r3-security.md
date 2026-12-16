# design-r3 — security angle

Documents: the system design, the issue ledger and the spec ledger under `docs/superpowers/specs/` (base `a204323`;
round started at `2a7fbdc`; edits made while other reviewers' commits `0619f84`…`12a3ed2` landed, swept into their
commits). Loaded: `CLAUDE.md`; `.claude/skills/java-sdk-reviewing-prs/references/robustness.md` (items 4–6,
`new-route-open-bugs`, `boundary-guard-read-whole`); `java-sdk-designing-code` SKILL.md, `design-rules.md`
(`credentials-stay-with-the-seed-origin`, `secrets-leave-only-through-a-redactor`, `redactor-masks-what-it-cannot-parse`),
`deciding-once.md` (`redirect-safety-at-the-choke-point`, `native-defaults-pinned`). Read: the r1→r2 diff of SD-40/41/44/45
and §4.9, SD-29…32, SD-52, SD-56, SD-59, SD-70, §1.4, §2.4 M13–M19, §6.6, §8.3, §10.3, §10.5, §10.6, A.4, §B.13–B.17;
spec-ledger rows TRUST-1…10, AUTH-20…45, REDIR-7…31, XCUT-1…24, TRANSPORT-1…37, OBS-10…19, EVT-6, PAGE-19/23/37; issue
ledger's pre-S1 list and rows #228 #219 #244 #268 #230 #313 #515 #333 #375 #484 #514 #532 #231 #256 #303.

## Probes (JDK 8u514, 11.0.33, 17.0.21 installed this round, 21.0.13; `a204323` jars; `probes/security-r3/`)

- P1 `OriginRule.java`: SD-40's rule implemented as written, 65 hostile spellings (backslash, `%40`, one/two `@`, IPv6 with
  and without zone id, upper-case scheme, explicit default port, `http://host:443`, trailing dots, empty port, `+443`,
  sub-delims, non-ASCII, whitespace, no authority) × 6 trust roots via `URL(root, s)`; for every spelling the rule calls
  same-origin, compare OkHttp `HttpUrl.get(toExternalForm())` and `toURI()` destinations. Violations: 0 on all four JDKs.
  `a204323`'s `CrossOriginRedirectMarker` comparison: 5 same-origin spellings OkHttp sends to `evil.example` (all `\`, none
  parse as `URI`; 0 on 21). Literal reading of SD-40's character list (no `@`): every userinfo URL, `https://user@api.example/`
  as a trust root included, has no origin.
- P2 `Diff`, `TwoAt`, `Opaque`, `Redact`, `MsgLeak` (round-2 programs) on 17.0.21: `URL` accepts `\` userinfo as 8/11 do.
- P3 `JdkAuth`, `JdkAuth2`, `JdkManaged` on 17.0.21: any authenticator drops the request's `Authorization` (as 21).
- P4 `CallerProxyAuth.java` (11/17/21, env property cleared and JDK default): caller-set `Proxy-Authorization` through an
  HTTPS-tunnelling proxy — OkHttp managed and BYO: on the in-tunnel request, not the `CONNECT`; JDK managed and BYO: on the
  `CONNECT` with `jdk.http.auth.tunneling.disabledSchemes` cleared, nowhere under the default `Basic`.
- P5 `JdkTunnel407.java` (11/17/21, both settings): origin's in-tunnel 407 → authenticator asked as `PROXY` with the
  proxy's host/port, re-send without `Proxy-Authorization`, 200 returned. `JdkTunnel407Post.java` (11/17/21): a one-shot
  13-byte POST reaches the origin twice.
- P6 `JdkConnect407.java` (11/17/21): managed JDK transport, proxy answers `CONNECT` 407 Basic → under JDK default,
  `NullPointerException: body(...) must not be null` at `ResponseAdapter.adapt(ResponseAdapter.kt:65)`; property
  cleared → works. Tracker: no issue (`search/issues` `ResponseAdapter`, `NullPointerException`, `407`, `CONNECT`,
  `disabledSchemes`, `tunneling`).
- P7 `NoAuthority.java` (8/11/21), `NoAuthorityWire.java` (11/21), `RedactValue.java` (8/21):
  `https:/u:S3CR3T@h/p` (also `https:u:`, `https:\\u:`, `https:///u:`) → `URL.authority` null/empty, OkHttp reads user
  `u`, password `S3CR3T`; `UrlRedactor.redact` returns it verbatim; on the wire OkHttp sends no `S3CR3T`; the JDK transport
  throws `IllegalArgumentException: unsupported URI http:/u:S3CR3T@…`. `redactUrlValue("//u:S3CR3T@h/x")` (#230's second
  path) verbatim.
- Environment note: the sandbox's `JAVA_TOOL_OPTIONS` clears `jdk.http.auth.tunneling.disabledSchemes`; round 2's JDK
  tunnel probes ran so. Re-run under the JDK default (`env -u JAVA_TOOL_OPTIONS`): M17's JDK result holds; P4/P6 differ
  by setting and the design now states both.

## Matrix

Columns: (A) credential reaches an origin the caller did not trust; (B) secret logged/emitted/exposed; (C) plugin
widens trust; (D) normative text (ledgers) closes the route as the design does; (E) tested with a plant.

| Component | A | B | C | D | E |
|---|---|---|---|---|---|
| SD-40 rule vs hostile inputs | closed (P1, 0 violations, 4 JDKs) | n/a | no | TRUST-1 ok | OriginTest + new hostile rows |
| SD-40 wording of the char list | **I1** `@` missing → fixed | n/a | n/a | TRUST-1 ok (RFC set has `@`) | OriginTest userinfo row |
| SD-40 consumers (one function) | **N1** only 2 of 7 named → fixed (all named; REDIR-15/proxy selectors noted as non-origin) | n/a | n/a | REDIR-8, AUTH-29/31 cite TRUST-1 | §10.5 suite |
| SD-40 rejected-alt "every RFC 3986 parser reads alike" | **N2** unmeasured universal, false for `%`-hosts → narrowed to P1's result | n/a | n/a | n/a | n/a |
| SD-41 userinfo function | closed for authorities; **I2** no-authority `https:/u:S@h` (OkHttp reads userinfo) → stated: nothing on wire (P7), so check leaves it | **I2** redactor verbatim, JDK message quotes it → sentinel (OBS-11 amended) | n/a | OBS-11 amended, OBS-15 named | UrlRedactorTest, §10.3 row, §10.6 plant |
| SD-44 paginator | closed | n/a | anchor internal | **I3** TRUST-9, PAGE-23, PAGE-37 omit "or that has none" → fixed | §10.5 rows |
| SD-52 side calls | closed | n/a | n/a | **N3** message "trustOrigin allows it" false for no-origin URL → fixed in SD-52 and TRUST-8 | SidePipelineTest |
| SD-45 nested, SD-43/56 Auth, SD-46 | closed (read whole) | n/a | n/a | AUTH-28…31, XCUT-16/17 ok | §10.5 |
| SD-31 OkHttp proxyAuthenticator guard | closed (P2: 17 as 11/21) | n/a | n/a | **I4** TRANSPORT-30 "407 reaches the SDK as a response" false for JDK (P5) → reworded, conformance per transport | §10.3 row + JDK half added |
| SD-31 JDK in-tunnel 407 (r2 unreached "why re-sent") | settled: no credential to origin (P5) | n/a | n/a | TRANSPORT-35 list gains the native re-send (POST twice, P5) | §10.3 JDK half |
| SD-31 JDK `authenticator()` on 17 (r2 unreached) | settled: 17 drops `Authorization` (P3) → **I5** "JDK 21" claims → "17 and 21" (SD-31, §1.4, M18, A.4, §10.3 note) | n/a | n/a | **I6** TRANSPORT-35 MUST NOT contradicted for non-derivable JDK clients; conformance JDK-false → reworded | §10.3 pin (11, 21; 17 noted) |
| Caller-set `Proxy-Authorization` in tunnel (r2 unreached Q2) | settled (P4): OkHttp sends to trusted origin; JDK never → **I7** decided: left open, §1.4 row, KDoc, filed, §10.3 pin | n/a | n/a | TRUST-4 consistent | §10.3 new row |
| JDK managed builder Basic tunnel 407 | n/a (no leak) | n/a | n/a | n/a | **I8** NPE (P6) → §1.4, SD-31, M18, filed; left open |
| SD-29 JDK message redaction | n/a | closed for query keys; no-authority userinfo closed by I2 | n/a | **N4** TRANSPORT-32 "native cause is kept" vs XCUT-19 (f) → fixed | §10.3 row extended |
| SD-70 redactor fold (#230/#313/wss) | n/a | **I9** #230's second path `//u:S@h/x` still verbatim under amended OBS-16 although #230 "Closes"; two-`@` host drop (OBS-14) → fixed | n/a | OBS-16 amended text; #230 ledger row | §10.5 #230 row, §10.6 plant |
| SD-70 event `headers` field | n/a | **I10** allow-listed `Location` copied verbatim (Logging redacts it, OBS-17) → fixed | sinks observe only | EVT-6, TRUST-5, XCUT-19 (c) fixed | EventsTest row + plant |
| M15/M17/M18/M19, §B.13–17 | — | — | — | — | **N5** JDK 17 and new probes recorded |
| Issue ledger security rows | #228 #219 #244 #268 #532 #514 #231 #256 #303 #333 #375 #484 read: consistent | #230, #515 proofs extended | — | pre-S1 list gains 3 filings | — |
| SD-99, SD-35/36, SD-102, MDC (SD-47–49) | unchanged since r2 where security-relevant (diff read) | — | closed | PLUG-15/17, TRUST-10 ok | — |

## Findings and fixes

- **issue I1 — §4.8 SD-40:** the explicit authority character list omitted `@`, so read literally every URL with
  userinfo had no origin (P1: `https://user@api.example/` as trust root → none), contradicting "more than one `@`" and
  `OriginTest`. Fix: `@` added to the list.
- **issue I2 — §4.8 SD-41 / SD-70:** an `http(s)` URL with no authority or an empty host (`https:/u:S3CR3T@h/p`) keeps
  what OkHttp reads as userinfo in `URL.path`; "as OkHttp reads it" was false; `UrlRedactor` returned it verbatim and the
  JDK transport's SD-29 message (through `UrlRedactor`) would still quote it (P7). Fix: SD-41 narrowed and states the
  wire result; `UrlRedactor` returns OBS-15's sentinel for such URLs (SD-70); OBS-11 amended (ledger, counts 173/165,
  OBS 9/20, §1.1 map, §4.2 row); M19, B.17, §8.3 row, A.4 row, §10.3 row, §10.6 plant, #515 row, pre-S1 filing.
- **issue I3 — spec ledger TRUST-9, PAGE-23, PAGE-37:** "a page whose origin differs" without SD-44's "or that has none"
  (looser normative wording). Fixed in all three.
- **issue I4 — spec ledger TRANSPORT-30:** "a 407 an origin returns inside a tunnel … reaches the SDK as a response" and
  its conformance were false for the JDK transport (P5). Reworded to what holds on both (no in-tunnel request carries
  proxy credentials); SD-31 states the JDK mechanism; M17, B.15, §10.3 row's JDK half.
- **issue I5 — SD-31, §1.4, M18, A.4:** "on JDK 21" the client drops `Authorization`; 17.0.21 does too (P3). Fixed;
  §10.3 pin notes 17 is in no task.
- **issue I6 — spec ledger TRANSPORT-35:** a MUST NOT (native connection retries, answering a 401) the JDK transport
  violates by design, and a conformance false for JDK clients. Reworded: the MUST NOTs bind derivable clients; the
  documentation clause names the JDK behaviours and the in-tunnel 407 re-send.
- **issue I7 — caller-set `Proxy-Authorization` (round-2 Q2, unreached):** OkHttp sends it inside the tunnel to the
  origin; the JDK never sends it to the origin (P4). Decided: left open as caller-supplied (TRANSPORT-30 governs the
  proxy configuration), stated in SD-31, §1.4, `OkHttpTransport` KDoc, filed before S1 (SD-94, issue ledger), pinned by a
  new §10.3 row.
- **issue I8 — JDK managed builder, tunnelling proxy's Basic 407:** `NullPointerException` from `ResponseAdapter.adapt`
  under the JDK default (P6), unfiled. Not on a route the design changes: stated in SD-31 and §1.4, M18, B.16, A.4,
  filed before S1 (left open, Referenced). A maintainer may prefer folding it into SD-32 (adapt a null body as empty).
- **issue I9 — SD-70 / OBS-16 / #230:** #230 closes, but its named second path `redactUrlValue("//u:secret@h/x")` stayed
  verbatim under amended OBS-16 (absolute unknown schemes only), and its two-`@` host drop (OBS-14) was unaddressed
  (P7). Fixed: OBS-16 covers scheme-relative values; SD-70 writes the host after the last `@`; #230 row, §10.5 row,
  §10.6 plant, M19, §8.3.
- **issue I10 — SD-70 / EVT-6 / TRUST-5 / XCUT-19 (c):** event `headers` held allow-listed values verbatim, `Location`
  (default allow-list) included, while Logging redacts it through `redactUrlValue` (OBS-17): an OAuth code in a 3xx
  `Location` reaches every sink. Fixed in SD-70, EVT-6, TRUST-5, XCUT-19 (c); `EventsTest` row; §10.6 plant; A.4.
- **nit N1 — SD-40:** "SD-44's paginator and SD-52's side-call check call this one function" named 2 of 7 consumers.
  Now lists all and why REDIR-15 and the proxy selectors are not origin comparisons.
- **nit N2 — SD-40 rejected alternative:** "every RFC 3986 parser reads a conforming authority alike" was an unmeasured
  universal (OkHttp decodes `%`-hosts; `URI` does not). Narrowed to P1's measured result; M15 and B.13 record P1.
- **nit N3 — SD-52 / TRUST-8:** the side-call error "saying `trustOrigin` allows it" is false for a URL with no origin.
- **nit N4 — TRANSPORT-32:** "the native cause is kept" contradicted XCUT-19 (f)/SD-29 for a cause quoting the URL.
- **nit N5 — M15, M17, M18, SD-40, §8.3, A.4, B.13/15/16:** JDK 17 absent; added from P1–P6.

Counts: 10 `issue:` found, 10 fixed (I8 fixed as stated-and-filed, left open by decision); 5 `nit:` found, 5 fixed.

## Not fixed / decisions

- I7 and I8 are left open by decision (pre-existing, not on a route this design changes), stated where the reader
  reaches them and filed before S1. No "needs maintainer confirmation" mark added; I8's fold is offered to the
  maintainer in this report only.
- Round-2 question Q1 (OBS-12/13 bare `?token`/`#token` verbatim) remains a spec question, unchanged.
- No GitHub writes; the pre-S1 filings are listed in SD-94 and the issue ledger.

## Collisions

None observed: every edit re-read its anchor first; other reviewers' commits landed between edits (HEAD moved to
`12a3ed2`) and swept my changes in; `grep` confirmed each edit present afterwards. One long line in SD-70 (another
reviewer's, `allowedQueryParamNames` sentence) rewrapped while editing that paragraph.

## Unreached cells

None. The one adjacent cell this round opened, whether `java.net.http`'s in-tunnel 407 re-send breaks TRANSPORT-17 for
a large one-shot body, was probed (`JdkTunnel407Big.java`, 11.0.33 and 21.0.13): a 2 MiB one-shot `InputStream` was
read once (512 reads) and reached the origin twice whole from the transport's copy, so the once-only write holds; the
duplicate POST is the native re-send now named in SD-31 and TRANSPORT-35.
