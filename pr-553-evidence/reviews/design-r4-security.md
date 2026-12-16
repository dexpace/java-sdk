# design-r4 — security angle

Documents: the design, issue ledger and spec ledger under `docs/superpowers/specs/` (round start `e2bddca`; other
reviewers' commits `8517a55`…`f0a57d1` swept my edits in while I worked). Loaded: `CLAUDE.md`; `robustness.md` (items
4–6, `new-route-open-bugs`, `boundary-guard-read-whole`); `later-rounds.md#mechanism-found-twice-gets-a-sweep`;
`sweep-every-site.md`; `java-sdk-designing-code` (SKILL.md, `credentials-stay-with-the-seed-origin`,
`secrets-leave-only-through-a-redactor`, `redactor-masks-what-it-cannot-parse`, `failures-surface-as-the-declared-type`,
`redirect-safety-at-the-choke-point`, `native-defaults-pinned`). Read: the r3→r4 diff's security hunks (e03fd41's
origin/redaction/proxy text, 2145495's `OriginTest` list, 64b9519's side-call message), SD-31, SD-32 (body reads),
SD-40, SD-41, SD-46, SD-70, SD-92/SD-94 (advisory process, added concurrently this round), §1.4, §6.3, §6.6, §8.3,
§10.3, §10.5, §10.6, M15–M19, B.15–B.17, A.4; spec rows TRANSPORT-30, OBS-11, OBS-16, TRUST-1; issue-ledger pre-S1
list, #230/#313/#515/#532 rows, closing block.

## Probes (`probes/security-r4/`; `a204323` jars, OkHttp 5.0.0; JVMs run with `env -u JAVA_TOOL_OPTIONS`)

- P1 `ProxyAuthRoutes.java` (11.0.33, 21.0.13; `disabledSchemes` default and cleared): caller-set
  `Proxy-Authorization: Bearer …` over direct http, direct https, plain HTTP proxy, HTTPS tunnel × {OkHttp managed,
  OkHttp BYO, OkHttp BYO + candidate network interceptor, JDK managed, JDK BYO}. OkHttp sends it to the origin on
  direct http, direct https and in-tunnel; JDK sends it to no origin (CONNECT and plain proxy only); the interceptor
  (strip unless `route.proxy.type()==HTTP && !requiresTunnel()`) gives OkHttp the JDK's result, plain proxy kept.
- P2 `JdkNullBody.java` (same JDKs/settings): every `CONNECT` 407 the JDK client does not answer returns `body()==null`
  with `Proxy-Authenticate` kept (bare `java.net.http`), and the transport throws `NullPointerException ...
  ResponseAdapter.kt:65` for managed with creds (default), managed without creds (both), BYO without authenticator
  (both); OkHttp: `NetworkException: Failed to authenticate with proxy`; plain-proxy 407: a response on both.
- P3 `Corpus.java` (8u514, 11.0.33, 17.0.21, 21.0.13): 981 spellings × 7 roots from RFC 3986 §3.2's grammar and every
  hostile class; oracles OkHttp `HttpUrl` and `URI`; SD-40/SD-41 and a model of SD-70 as fixed below. Rules as written
  now: 0 failing rows on all four JDKs. Plants: scan dropped → 21 `\` rows of (a) on 8/11/17, 0 on 21; + `equals
  (ignoreCase)` → +4; + `IDN.toASCII` → +1; ignoreCase, IDN or any-number-of-`@` with the scan kept → 0 (equivalent
  mutants); `URL.userInfo` → 25 (b), 21 (c); sentinel on empty `URL.host` → 25 (d); scheme-relative masked as written
  → 6 `///u:…` rows (c); `;` split on `&` only → hundreds. `a204323`'s real `UrlRedactor`: 794/808 `redact` rows leak.
- P4 `TwoAt.java`: `URL` reads `host=''` and `userInfo=null` for every two-`@` authority on 8, 11, 17, 21.

## Matrix

Columns: (A) credential reaches an origin not meant for it; (B) secret logged/emitted; (C) normative text matches;
(D) tested with a plant that can fail.

| Component | A | B | C | D |
|---|---|---|---|---|
| Origin/userinfo/redaction mechanism (assignment 1) | sweep in tree: **I1** added `UrlCorpusTest` | (c),(d) | TRUST-1, OBS-11/16 | §10.6 plants, measured P3 |
| SD-40 fold and `@` plants | closed | n/a | ok | **I2** equivalent mutants → combined/deleted |
| SD-41/SD-70 "empty host" sentinel | n/a | **I3** two-`@` host lost → narrowed | OBS-11 fixed | plant (d) 25 rows |
| OBS-16 value redaction | n/a | **I4** `///u:…` leak, query-bound mask → fixed | OBS-16 fixed | plant 6 rows |
| OkHttp caller-set `Proxy-Authorization` (assignment 2) | **I5** wider than recorded (direct too) → fixed | n/a | TRANSPORT-30 amended | §10.3 row + 2 plants |
| JDK `CONNECT` 407 NPE (assignment 2) | n/a | n/a | XCUT-4/TRANSPORT-20 types | **I6** wider → fixed, §10.3 row + plant |
| §10.5 suite / SD-46 Proxy-Authorization on the wire | **I7** row asserted what no transport does → fixed | n/a | SD-46 clause | `SecretStripped` |
| Advisory process (SD-92/94, ledger; new this round) | consistent after I5/I6 | n/a | **N1** NPE listing/closing lines | n/a |
| SD-40 rejected alternative | n/a | n/a | **N2** reason true only without the scan → narrowed | n/a |
| Moved since r3: SD-62/SD-69 span/metric attrs, side-call message (64b9519) | no secret route (`url.full` redacted, `server.*` from host) | ok | ok | n/a |

## Findings and fixes

- **issue I1 — §10.5/§10.6/§6.6 (assignment 1).** The mechanism drew findings in rounds 1–3 and had no sweep in the tree.
  Added the URL corpus (`sdk-core`'s `UrlCorpusTest`): row sources, oracles, assertions (a)–(d), JDK tasks
  (`test` JDK 8 + `testOnJdk21`, filter text in §6.2 and #523's row updated), OkHttp as test-only dep, control = §10.6
  plants with measured counts (M15). Deleted `OriginTest`'s hostile-spelling list (added `2145495`) and retargeted
  `UrlRedactorTest` generated-set references (§1.3, SD-70, §10.5 #230/#313, §10.6, #515/#532 rows, `Closes #515` shape).
  Added text (required by the rule; consumer: a credential reaching a host the transport resolves elsewhere).
- **issue I2 — §10.6 plants (added `a406a72`, `e03fd41`).** "compare hosts with `equals(ignoreCase)`/`IDN.toASCII`" and
  "accept any number of `@`" cannot fail any test: the scan refuses non-ASCII first; `URL` reads an empty host for two
  `@` (P3, P4). Narrowed: fold plants drop the scan too; `@` plant deleted with the reason; SD-40 says no `@` count is
  written and the fold meets only ASCII.
- **issue I3 — SD-41, SD-70, OBS-11, §8.3, §10.6 (added `e03fd41`, round-3 fix).** "no authority or an empty host →
  sentinel" sentinels every two-`@` URL (empty `URL.host` on all JDKs), contradicting "keeps its host" (#230, OBS-14).
  Narrowed to "no authority (`URL.authority` null or empty)".
- **issue I4 — OBS-16, SD-70 (added `c52b9fe`, `e03fd41`).** The mask was bound to values with neither query nor
  fragment, and `///u:secret@h/x` kept userinfo OkHttp reads once resolved. Reworded: a scheme-relative value is read as
  the `https` URL it denotes (sentinel reaches `///…`); unknown-scheme authority masked whatever the query.
- **issue I5 — SD-31, §1.4 (left open in `e03fd41`).** Decided: fixed in this PR (§1.3; no maintainer decision blocks
  it). OkHttp's managed and derived clients end their network interceptors with one dropping `Proxy-Authorization` off
  every route but a plain HTTP proxy (P1). TRANSPORT-30 amended (RFC 9110 §11.7.2); §1.4 narrowed to the OkHttp
  `CONNECT` limitation; M17, B.15, §6.3, §8.3, §10.3 row, §10.6 plants, A.4, SD-92 (sentence deleted), SD-94, issue
  ledger (advisory fixed here). Rejected: stripping by scheme (direct `http` still leaks).
- **issue I6 — SD-31, §1.4 (left open in `e03fd41`; "SD-104 leaves it" added `ccf8eb4` this round).** Decided: fixed.
  Every reader of `HttpResponse.body()` takes null as empty; the proxy's 407 reaches the SDK as a response (OkHttp's
  outcome stays `NetworkException`, pinned). Collision: reversed the concurrent §1.4 text, since SD-104 rewrites that
  very read, so §1.3's rule applies. M18, B.16, §8.3, §10.3 row (setting-independent inputs), §10.6 plant, A.4, SD-94,
  issue ledger (**Closes**, closing line, "left open" list).
- **issue I7 — §10.5 `trustOrigin` keeps cookies row (added `a406a72`), suite rule.** Asserted B receives a caller-set
  `Proxy-Authorization` on the wire; the JDK transport never sends it to an origin (P1), nor OkHttp after I5. Fixed:
  the row reads `SecretStripped`; the suite rule names userinfo and `Proxy-Authorization` as wire-absent carriers;
  SD-46 gains one clause.
- **nit N1 — issue-ledger closing block.** "#<…> line" text and "left open" list updated with I6 (rewrapped one line).
- **nit N2 — SD-40 rejected alternative.** The fold's rejection reason holds only were the scan relaxed; narrowed.

Counts: 7 `issue:` found, 7 fixed; 2 `nit:` found, 2 fixed. Net lines (approx., by my edits): design +62, issue ledger
+2, spec ledger 0 (rows edited in place).

## Not fixed / decisions

- None left unfixed. No "needs maintainer confirmation" added: both transport fixes are defects in mechanisms the PR
  rewrites (§1.3); the remaining OkHttp limitation (a caller header never reaches its `CONNECT`) and the JDK's Basic
  tunnelling default are stated in §1.4.

## Unreached cells

None. Limit stated in the design: the JDK URI oracle runs on JDK 8 and 21 tasks only (11 and 17 measured by P3).
