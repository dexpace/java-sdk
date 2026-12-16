# design-r5 — security angle

Documents: the design, both ledgers (`docs/superpowers/specs/2026-12-16-pipeline-plugins-*.md`), and two small plan edits
where my fixes changed a fact the plan states. Round start `344b327`; the coordinator's commits (`eb9c06e` … `9574af7`)
swept my edits in while I worked. Loaded: `CLAUDE.md`; `robustness.md` (items 4–6, `new-route-open-bugs`,
`boundary-guard-read-whole`); `java-sdk-designing-code` (SKILL.md, `credentials-stay-with-the-seed-origin`,
`secrets-leave-only-through-a-redactor`, `redactor-masks-what-it-cannot-parse`, `failures-surface-as-the-declared-type`).
Read: the `e2bddca..344b327` design diff's security hunks; SD-31, SD-32, SD-40, SD-41, SD-44, SD-46, SD-59 (changed
concurrently this round), SD-70, SD-92, SD-94, SD-96, §1.3, §1.4, §6.3, §6.6, §8.3, §10.3, §10.5, §10.6, M13, M15,
M17–M19, B.13, B.15–B.17, A.4; spec rows OBS-11…17, TRUST-1…4, TRUST-9, TRANSPORT-30, REDIR-12, PAGE-23; issue-ledger
Proof rule, advisory list, #228/#230/#313/#514/#515 rows, closing block; plan §1.3, S4/S5 rows.

## Probes (`probes/security-r5/`; `a204323` jars, OkHttp 5.0.0; JVMs with `env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS`)

- `Corpus5.java` (8u514, 11.0.33, 17.0.21, 21.0.13): round 4's prototype re-derived from the current text. Divergences
  found in the prototype and removed: it read `ws`/`wss` header values as `http`/`https` URLs (the design does not;
  OkHttp's `HttpUrl.parse` refuses `ws`/`wss`, so the design's rule passes without it); its `equals(ignoreCase = true)`
  plant used `String.toLowerCase`, which maps U+0130 to `i̇`, so no U+0130 row failed (now `String.equalsIgnoreCase`'s
  per-char rule); it counted `@`, which SD-40 no longer writes; it lacked hostile characters in the port position
  (§10.5 says "in each position"). Result as written: 1,149 rows, 0 failing on all four JDKs; `multiAtHost=0` (no
  two-`@` authority with a non-empty `URL.host`, both resolutions); a second resolution by `URI.resolve` (493 rows it
  accepts, absolute spellings as written): 0 failing. Plants on the `URL(root, spelling)` route, all four JDKs: scan
  dropped 21 `\` rows (a) on 8/11/17, 0 on 21; + `equals(ignoreCase)` 8 more (4 U+0130, 4 U+0131; M15 said 4); + IDN 1
  (`ß`); `URL.userInfo` 25 (b), redactor 21 (c); empty-host sentinel 25 (d); no-authority verbatim 6 (c) + 24 values;
  value as written 6; absolute-only 258 (250 on 21); `;` hundreds. Either fold with the scan kept: 0.
- `NetIcpt.java` (11.0.33, 21.0.13): raw `OkHttpClient`s ending with the `Proxy-Authorization` interceptor, a recorder
  before and after it, routes direct http / https h1 / https h2, plain proxy, plain proxy 407, tunnel h1 / h2, header
  caller-set or added by an earlier caller interceptor. The interceptor sees the request OkHttp writes on every route and
  never the `CONNECT`. Round 4's rule: direct and tunnel stripped, plain proxy kept. `-DtunnelOnly`: direct (h1, h2) and
  plain proxy kept, tunnel (h1, h2) stripped.
- `GatePlant.java` (11.0.33, 21.0.13): `proxyAuthenticator` gated vs "answer every 407", interceptor on/off, origin 407
  once/always: with the interceptor the plant re-sends in the tunnel without credentials (2 in-tunnel requests, 0 with
  credentials); without it, 1 of 2 carries them.
- `NullBodyAsync.java` (11.0.33, 21.0.13, both `disabledSchemes` settings): over `sendAsync` (the design's `execute`
  path) a `CONNECT` 407 the client does not answer has `body()==null`, `Proxy-Authenticate` kept.
- `JdkDirectPA.java` (11.0.33, 21.0.13): a direct `java.net.http` request carrying `Proxy-Authorization` reaches the
  origin without it, `jdk.httpclient.allowRestrictedHeaders=proxy-authorization` too.
- Grep at `a204323`: `git grep -n -E '\.body\(\)|jdkResponse|HttpResponse<' a204323 -- '*.kt' '*.java'` → one reader of a
  JDK body, `ResponseAdapter.kt:65`; the design names it plus the two it adds (SD-32's abort hook, the late close).

## Matrix

Columns: (A) credential reaches an origin not meant for it; (B) secret logged/emitted; (C) normative text matches;
(D) tested with a plant that can fail.

| Component | A | B | C | D |
|---|---|---|---|---|
| Origin/userinfo/redaction rules vs corpus (assignment 1) | 0 rows, 4 JDKs, 2 resolutions | (c),(d) 0 rows | SD-40/41/70, OBS-11/16, TRUST-1 agree | **N1** M15 counts wrong → fixed |
| §10.5 corpus resolution vs Redirect | rules hold on both routes | n/a | **N2** "as … Redirect" false at base, then SD-59 changed concurrently → now names SD-59's function | URI route measured |
| No-origin targets (`\`, two `@`) per re-aiming path | B gets nothing on every path | n/a | **I1** target, `\` row, §8.3 row contradicted REDIR-12/SD-44 → fixed | `\` plant still kills (B gets key) |
| OkHttp `Proxy-Authorization` interceptor (assignment 2a) | **I4** (coordinator) direct-route drop contradicted TRUST-4 → tunnel-only | n/a | TRANSPORT-30, SD-31, SD-46, §1.4, §6.3, §8.3, §10.3, §10.5, A.4, SD-94, ledger, plan amended | plant row re-aimed, probed |
| OkHttp proxy-auth gate plant | n/a | n/a | **N6** rejected-alt reason stale | **I2** kill reason masked by interceptor → fixed, M17/B.15 |
| JDK null body (assignment 2b) | n/a | n/a | every reader named (grep) | adapter plant only: **S1** |
| Advisory routing (assignment 3) | n/a | n/a | **I3** SD-31 "closes with this PR"; **N4** ledger "never" → fixed | n/a |
| Successor tests #230/#313 | n/a | covered | **N5** same-input rule unmet in design → fixed | corpus + `UrlRedactorTest` |
| §8.3 caller-set `Proxy-Authorization` row | consumers named | n/a | **N3** misstated JDK; rewritten under I4 | §10.3 row |

## Findings and fixes

- **issue I1 — §10.5 targets, `\` row; §8.3 row "A URL whose authority…" (added `b8cee26`).** `https://B\@A/` and the
  two-`@` target were "untrusted … reaches A carrying nothing registered", and the `\` paginator row "neither server
  receives `X-Api-Key`"; but Redirect (REDIR-12) and the paginator (SD-44, PAGE-23) remove the userinfo first, so the hop
  reaches the check as `https://A/…`, trusted, and Auth stamps it (SD-59's own text: "gets what the same `Location`
  without userinfo gets"). Safe (every parser then reads A); a test written to the rows fails at the head. Narrowed:
  B receives nothing on any path; the check strips where it meets the URL as written; Redirect/paginator hops reach A as
  A's own URL. Reworded in place.
- **issue I2 — §10.6 "OkHttp proxy credentials answer only the proxy" (`b8cee26`).** Kill stated as "a second in-tunnel
  request carries the proxy credentials"; with SD-31's interceptor it carries none (GatePlant), so an assertion on
  credentials alone lets the plant live; the row's "no second in-tunnel request" kills it. Fixed the cell; one clause each
  in M17 and B.15 (added text: the evidence the cell cites).
- **issue I3 — SD-31 (`eed0d9f`).** "…filed with M17's probe before S1 and closes with this PR" for an advisory: no
  keyword closes one and route A resolves nothing here (SD-92). Replaced by "(SD-94)".
- **issue I4 — SD-31, TRANSPORT-30 (round 4's I5, `eed0d9f`; raised by the coordinator).** Decided: OkHttp removes
  `Proxy-Authorization` only from a request whose route tunnels. On a direct route the header reaches only the origin
  the request addresses, which the secret check has left it on only when trusted, and TRUST-4 leaves a trusted request
  unaltered; a gateway in front of the origin may authenticate the caller by it. Inside a tunnel it addresses the
  tunnelling proxy (RFC 9110 §11.7.2), which never reads it (OkHttp builds `CONNECT` from the route), so it would reach
  the origin instead. Consumer who still loses it: one addressing it to a gateway in front of an origin reached through
  an HTTP proxy's tunnel (OkHttp, no replacement); through the JDK transport it reaches no origin on any route, as at
  `a204323` (`allowRestrictedHeaders` does not help). Updated SD-31 (rule, rejected alternatives: round 4's rule, the
  https-only rule), M17, B.15, §1.4, §6.3, §8.3, §10.3, §10.5 suite rule and `trustOrigin` row, §10.6 plant, SD-46,
  SD-94, A.4, TRANSPORT-30 (MUST NOT in a tunnel; SHOULD send on a direct route, documenting a native client that
  removes it), issue-ledger advisory bullet, plan lines 84, 756 (rule and plant name). Not marked for maintainer
  confirmation: the approved design decides nothing here (`grep -n -i 'proxy-authorization' …2026-12-14…` → only the
  secret list).
- **nit N1 — M15 (`31b3349`).** "981 spellings", "4 more (U+0130, U+0131)": rows not spellings, and the U+0130 rows never
  failed under the prototype's fold. Now 1,149 rows, 8 more (four each), both resolutions stated.
- **nit N2 — §10.5 corpus (`1fc7282`).** "as the paginator and Redirect resolve a link": `DefaultRedirectStep` uses
  `URI.resolve` at `a204323`; meanwhile SD-59 gained one shared resolution function. Now "by the one function Redirect
  and the paginator resolve a link with (SD-59)"; M15 records both resolutions measured.
- **nit N3 — §8.3 caller-set `Proxy-Authorization` row (`8517a55`).** "as the JDK transport sends it" (the JDK also sends
  it on `CONNECT`); rewritten under I4 with the consumers who lose it.
- **nit N4 — issue ledger Proof rule (`0cabe0e`).** "never the `a204323` result of an advisory's input" vs SD-92 and the
  plan's "before it is published"; aligned.
- **nit N5 — §10.5 #230/#313 successors (`e32a1fe`).** The corpus rows do not carry the issues' own inputs, which §10.5's
  rule requires; the cells now name `UrlRedactorTest` with them, as the issue ledger already does.
- **nit N6 — SD-31 rejected "answer every 407" (`b8cee26`).** Reason true only without the interceptor; narrowed.

Counts: 4 `issue:` found, 4 fixed; 6 `nit:` found, 6 fixed. Net lines (approx.): design +10, issue ledger 0, spec
ledger 0 (rows rewritten in place), plan 0.

## Suggestions and observations (no text added)

- **S1.** The null-body plant covers the response adapter only; SD-32's abort hook and late close read a null body only
  after a 407 delivered and then aborted, where a missed check is a WARN-logged NPE (hooks are caught, line 803).
- Plan line 756's "removes `Proxy-Authorization` off a plain-proxy route" read as the opposite of SD-31; rewritten under I4.
- `ws`/`wss` values without `//` (`wss:u:S@h/p`) keep their text under OBS-16; no oracle reads userinfo there.

## Unreached cells

None. Not fixed: none. Needs maintainer confirmation: none added.
