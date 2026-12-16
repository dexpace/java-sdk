# design-r6 — security angle (design, ledgers, the plan's security steps)

Fresh reader. Round start `5290649`; the coordinator's commits `de25a2e`, `9e2627c`, `bcf1bd4` swept part of my edits in
while I worked (each re-checked present). Loaded: `CLAUDE.md`; `robustness.md` (items 4–6, `new-route-open-bugs`,
`boundary-guard-read-whole`); `java-sdk-designing-code` (SKILL.md, `credentials-stay-with-the-seed-origin`,
`secrets-leave-only-through-a-redactor`, `redactor-masks-what-it-cannot-parse`, `redirect-safety-at-the-choke-point`).
Read: the `344b327..5290649` design diff whole (60 hunks), its ledger hunks, round 5's security report; SD-18, SD-21,
SD-27, SD-31, SD-40, SD-41, SD-42, SD-43, SD-44, SD-45, SD-46, SD-52, SD-57, SD-59, SD-92, SD-94, §1.4, §6.8 Redirect
row, §6.10 tests, §8.3, §10.3 proxy rows, §10.5, §10.6, M15, M17, B.13, B.15; spec rows TRANSPORT-30, TRUST-1…10,
CALL-4/13/14, AUTH-42, REDIR-12/14/18/21/28, PAGE-19/23; plan §1.3, P3, S4 commits 1/13/14, S5 commit 4, S6 R1/J3,
S8 P1; issue ledger Proof rule, "Issues the design files before S1", §16 block.

## Probes (`probes/security-r6/`; `a204323` jars, OkHttp 5.0.0, `env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS`)

- `NetIcpt.java` (round 5's prototype, `-DtunnelOnly`, JDK 11.0.33 and 21.0.13): the interceptor as written
  (`chain.connection().route().requiresTunnel()`) keeps the header on direct `http`, direct `https` h1 and h2 and the
  plain proxy (h1), and strips it in the tunnel, h1 and h2 (ALPN inside the tunnel, protocol `h2` recorded), whether
  the caller set it or an earlier caller interceptor added it; the interceptor never sees the `CONNECT`.
- `H2cRoutes.java` (11.0.33, 21.0.13): HTTP/2 prior knowledge. Direct: `tunnel=false`, header reaches the origin. Through
  an HTTP proxy, an `http` URL: OkHttp sends `CONNECT origin.invalid:80`, `requiresTunnel()` is true, header stripped.
  Source: `Route.kt:74-78` (`requiresTunnel` true for an HTTP proxy with an SSL factory or `H2_PRIOR_KNOWLEDGE`),
  `RealRoutePlanner.kt:225-228` (tunnel only then), `RealConnection.kt:241-246` (coalescing only between DIRECT routes).
  So the route test distinguishes a tunnelled from a plain-proxy request for HTTP/1.1 and HTTP/2 on 5.0.0; OkHttp never
  speaks HTTP/2 to a plain proxy.
- `H2cTunnel407.java` (11.0.33, 21.0.13): an origin's 407 inside an h2c tunnel reaches `proxyAuthenticator`; one
  answering every 407 sent the proxy credentials to the origin (`GET /x HTTP/2 PA=Basic …`); SD-31's gate (`CONNECT` or
  `!requiresTunnel()`) returned the 407 unanswered.
- `Corpus6.java` (8u514, 11.0.33, 17.0.21, 21.0.13): round 5's corpus plus each absolute spelling's network-path form and
  21 relative forms (`?page=2`, `/v1/../v2`, `/..//evil.example/p`, `..//…`, `\` forms, `//`, `///…`, `////…`), resolved
  four ways: `URL(root, s)`, `URI.resolve`, and SD-59's function as written in both readings of "absolute used as
  written" (`URL(ref)`, or `URL(base, ref)`), each with the query-only and absolute-path dot-segment rules. 2,410 rows;
  1,896 resolved by SD-59's function on 8/11/17, 1,593 on 21. Rules as written: (a), (b), (c), (d) all 0 on every route
  and JDK, `multiAtHost=0`. Plants reach the SD-59 routes (JDK 8: authority scan dropped, 28 failing classes on each
  SD-59 route; `URL.userInfo` 38; redactor `URL.userInfo` 36; empty-host sentinel 42; no-authority verbatim 20/10).
- `ResolveShow.java`, `EmptyAuth.java` (8u514, 21.0.13): `URL(base, "//")` → `https:/v1/items` (authority `''`, OkHttp
  host `v1`); `URL(base, "///evil.example/p")` → `https:/evil.example/p` (OkHttp host `evil.example`); `URI.resolve`
  refuses `//` and reads `///evil.example/p` as `https://api.example/evil.example/p`.
- `RedirEmpty.java` (`a204323` `DefaultRedirectStep` over both transports, 11.0.33 and 21.0.13): `Location: //` → 302
  returned, no second request; `///evil.invalid/p` and `//?x` followed to the same server.
- `HopEmpty.java` (11.0.33, 21.0.13): the hop `URL(base, ref)` builds, sent through each `a204323` transport:
  `///localhost:<port>/p` on `http://other.invalid/…` → OkHttp reached that port; JDK transport
  `IllegalArgumentException: unsupported URI`; `//` → OkHttp `NetworkException: v1: Name or service not known`, JDK
  `IllegalArgumentException`.
- `gh api`: repository public; PR #553 open draft, head `5290649`; 0 releases; no tags; private vulnerability
  reporting `{"enabled":false}`; no issue or advisory filed since 2026-12-14 (#553 newest).
- `new-route-open-bugs` search (`search/issues`, open): `LinkHeaderPaginationStrategy` → #319, #404, #409, #268, #514,
  #462, #477; `DefaultRedirectStep` → #282, #246, #245, #228, #534, #495, #506, #219, #218, #552. Rewritten onto the
  new route (Redirect resolving as the paginator does): M15's `\` split (SD-40 scan + REDIR-12, §10.5 row, held by the
  corpus), #245's non-`http(s)` targets (checked after resolution, unchanged), and the empty-authority result (I2).

## Matrix

Columns: (A) a credential reaches an origin not meant for it; (B) a secret logged or emitted; (C) normative text
consistent across design, ledgers and plan; (D) tested by a plant that can fail.

| Component | A | B | C | D |
|---|---|---|---|---|
| OkHttp `Proxy-Authorization` interceptor route test (SD-31; assignment 1) | probed h1/h2 direct, plain proxy, h1/h2 tunnel, h2c direct and tunnelled: distinguishes; coalescing DIRECT-only | n/a | **N1** gloss and TRANSPORT-30 tied a tunnel to HTTPS → fixed | §10.6 plants fail §10.3 rows; a scheme-keyed gate survives (no h2c row): S1 |
| OkHttp `proxyAuthenticator` gate (SD-31) | h2c tunnel: ungated leaks, gate refuses | n/a | consistent after N1 | round 5's I2 cell holds |
| SD-59 shared resolver vs transports (assignment 2) | (a) 0 rows, 4 routes, 4 JDKs; no-origin results credential-free | (c), (d) 0 | **I2** empty-host result followed/thrown → fixed; **I1** plan orders the corpus before the function → fixed | corpus plants reach SD-59 routes; new RedirectTest and paginator inputs |
| Bound-call registration vs trust (SD-27, SD-45, SD-52, SD-57; assignment 3) | registration carries cancellation only; trust from `call` or the starter's `sideSender` (AUTH-42); no widening | n/a | SD-27/45/52/57, TRUST-8, CALL-14, AUTH-42 agree | "Nested trust", "Side calls inherit the parent's trust" plants |
| Advisory statements (assignment 4) | n/a | nothing added beyond `5290649`'s public text (round diff scanned) | five leaks named alike in SD-94, plan §1.3, ledger §16; channel statements: another angle's (O1) | n/a |
| Round 5's fixes I1–I4, N1–N6 | each located, holds | holds | holds | holds |
| Round 5's unreached cells | none | none | none | none |

Guard read whole (`boundary-guard-read-whole`): the trusted-origin guard's last design changes are `c1f2bce` (SD-59's
resolver) and `1c4d19f` (SD-31's tunnel rule); SD-40, SD-41, SD-43, SD-44, SD-45, SD-46, SD-52, SD-59 and SD-31 read
whole after them. The trusted set is per call and fixed at its start, so there is no order of askers to tabulate; §10.5's
matrix is the route table, and I2 is the one route it lacked.

## Findings and fixes

- **issue I1 — plan §3 S4 commit 1 and S6 R1 (`c7a32e1` put SD-59's function in §10.5's corpus; `c1f2bce` has R1 write
  it).** `UrlCorpusTest` lands in S4 commits 1 and 13 resolving "by the one function Redirect and the paginator resolve
  a link with", which S6's R1 writes, so S4 cannot build it as stated, and a builder who substitutes `URL(root, s)`
  leaves the corpus never reaching the resolver. Narrowed: S4 commit 1's cell resolves by `URL(root, spelling)` until
  R1 moves it onto SD-59's function; R1's tests cell names that move. Plan +0 lines (two cells).
- **issue I2 — SD-59 (`c1f2bce`, round 5's shared resolver).** `URL(base, ref)` reads `//` and `///h/p` as an empty
  authority with the base's or the reference's path; OkHttp sends that URL to a host taken from the path (`v1`,
  `localhost:<port>`), the JDK transport throws `IllegalArgumentException`. `a204323`'s Redirect returned the 302 for
  `//` and followed `///h/p` same-origin. REDIR-18 requires a malformed or unresolvable Location not to throw, and RFC
  9110 §4.2.1 has a recipient reject an `http` URI with an empty host. Credential-free (no origin), so no leak. Added:
  in SD-59, a target whose `URL.host` is empty once its userinfo is removed (REDIR-12; SD-44) is unresolvable — Redirect
  returns the 3xx, the paginator ends the stream — with the probe; `//` and `///h/p` in `RedirectTest`'s inputs; a
  `<//>` link in §6.10's paginator tests; one §8.3 row. Placed in the callers after their userinfo strip, not in the
  function, so the corpus keeps its no-authority rows and the two-`@` and `\` hops still reach A (§10.5).
  Spec rows unchanged: REDIR-18 ("an invalid URI") and PAGE-19 ("a valid URL") already require it.
- **nit N1 — SD-31's gloss `(Route.requiresTunnel() false: \`http\` through the proxy)` (`b8cee26`) and TRANSPORT-30's
  "no request inside an HTTPS tunnel may carry them" (`64b9519`).** OkHttp 5.0.0 tunnels an `http` request too under
  `H2_PRIOR_KNOWLEDGE`, and the leak occurs there (H2cTunnel407). Reworded: "the proxy forwards the request itself";
  "inside a tunnel". Reflowed the SD-31 paragraph, whose lines had reached 135 and 168 characters across concurrent
  edits. Design −1 line, spec ledger 0.

Counts: 2 `issue:` found, 2 fixed; 1 `nit:` found, 1 fixed. Net lines: design about +7 (SD-59 +6, §8.3 +1, SD-31 −1,
§6.10 0 after reflow), spec ledger 0, plan 0, issue ledger 0.

## Suggestions and observations (no text added)

- **S1.** No §10.3 row drives an h2c-prior-knowledge BYO client through a proxy, so a plant keying the interceptor or
  the gate to the URL scheme instead of `requiresTunnel()` survives; SD-31 names `requiresTunnel()`, and the managed
  builder never uses h2c.
- **S2.** M15 records the corpus prototype through `URL(root, s)` and `URI.resolve`; §10.5's test resolves through
  SD-59's function. Measured here through that function as written: 0 failing rows (above).
- **O1, for the angle owning SD-94's channel (not edited).** Plan §1.3's advisory alternative says no leak description
  enters "a commit, the pull request or a public issue before the advisory is published, and each is published no
  later than P5's merge", but P5's own docs commit and pull request carry the design's leak descriptions before that
  merge, and #553 already publishes them; under the alternative the rule holds only if each advisory is published
  before P5's pull request opens.
- Behaviour, not security: `URL(base, "//?x")` and `https:///h/p` also give empty hosts; I2's rule covers them.

## Skills

`new-route-open-bugs` found I2 directly. `boundary-guard-read-whole`'s "table of every order of askers" does not fit a
per-call trusted set with no shared state; unclear for this kind of guard (not filed: this review writes nothing to
GitHub).

## Unreached cells

None. Not fixed: none. Needs maintainer confirmation: none added.
