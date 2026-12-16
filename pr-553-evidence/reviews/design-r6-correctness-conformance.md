# design-r6 — correctness-conformance (design and ledgers)

Documents: the design, both ledgers and (for facts my fixes change) the plan, over `5290649`; commits landed during
the round (`de25a2e` … `ebe17d1`), the last of which carries most of my edits; the rest are in the working tree.
Skills loaded: `java-sdk-reviewing-prs` `references/correctness.md`, `references/conformance.md`;
`java-sdk-verifying-changes`.

## Standards read

RFC 3986 §3, §4.2 (a `//` reference is a relative, network-path reference), §5.2.2, §5.2.4, §5.4.1–§5.4.2; RFC 9110
§4.2.1, §4.2.3, §4.2.4, §10.2.2, §11.7.2 (copies under `probes/correctness-conformance-r5/std/`, fetched from
raw.githubusercontent.com in round 5).

## Probes (under `/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r6/`)

- `res/Res3986.java` (JDK 8u514, 11.0.33, 17.0.21, 21.0.13): every RFC 3986 §5.4 example against `URL(base, ref)` and
  `URI.resolve`. Both miss `?y`, `?`, `/./g`, `/../g`, `../../../g`, `../../../../g` and `//g/./x/../y` on all four.
- `res/Fix3986.java` / `Two3986.java`: a prototype of "`URL(base, ref)`; a reference with no authority and an empty path
  keeps the base's path, any other has `remove_dot_segments` applied to its resolved path" meets all 48 cases (§5.4's
  relative examples plus six) on all four JDKs; the design's round-5 rule (query-only + absolute-path dots only) misses
  4 (`../../../g`, `../../../../g`, `//g/./x/../y`, `../../x`).
- `res/Redir2.java` (`a204323` jars, JDK 11.0.33 and 21.0.13, `DefaultRedirectStep` over each transport):
  `../../../x` → JDK `/../../x`, OkHttp `/x`; `/./v2/items` → JDK `/./v2/items`; `//localhost:P/a/./b/../c` → JDK
  `/a/./b/../c`, OkHttp `/a/c`.
- `res/Redir3.java`, `Redir4.java`: `a204323` Redirect returns `/a b`, `/a|b`, `/a^b`, `?q=a b` and `http://B\@A/p2`
  unfollowed (302) on both transports; `http://a@b@A/p2` followed by OkHttp to A, `IllegalArgumentException:
  unsupported URI` on the JDK transport. `res/Mal.java`, `Pred.java`: `URL(base, ref)` accepts `::not a url::`, `not a
  url`, `/a b`, `/a|b`, `/a{b}`; `java.net.URI` rejects each; `https://u:p@h/x`, `[::1]`, `%2F`, two `@` accepted.
- `res/Pg3.java` (`a204323` `LinkHeaderPaginationStrategy`, JDK 11.0.33): PAGE-19's own `<not a url>` → OkHttp sent
  `/v1/not%20a%20url`, JDK transport `URISyntaxException` (PAGE-19 MUST: stream ends, no exception);
  `<../../../x>` → JDK `/../../x`, OkHttp `/x`.
- `res/NonAscii.java`: `https://é@A/p2` → `URI` accepts with host A, `URL.host` A (SD-40: no origin); used to keep the
  "compare its origin by `URL.host`" plant killable once the `\` link is refused.
- `pa/PaIcpt.java` (OkHttp 5.0.0 + `mockwebserver3`, JDK 11.0.33 and 21.0.13, HTTP/1.1 and HTTP/2): a last network
  interceptor removing `Proxy-Authorization` when `route().requiresTunnel()`: direct `http`/`https` origin receives it,
  plain proxy receives it, `CONNECT` and in-tunnel request do not (round 5's unreached cell, now reached).
- `pa/JdkPA.java`: direct `java.net.http` request with a caller `Proxy-Authorization`, with and without
  `jdk.httpclient.allowRestrictedHeaders=proxy-authorization`: the origin receives none (JDK 11.0.33, 21.0.13).
- `model/`: the concurrency angle's r6 `CallModel` and `NestedCallModel`, `FIXED` variant, JDK 21.0.13: 729,213 and
  79,135 states, no row failing; `CallModel`'s CALLER_FLAG row exempts ASYNC-4's consumed-flag window
  (`callerIntrInLimit`), which PIPE-59's text did not.
- Ledger counts rerun with section 15's commands: 345 rows; 35 fixed, 14 partly done; 123 Closes, 6 Comment;
  `grep -c '^Closes #[0-9]'` → 123.

## Matrix

Columns: (a) consumer result on real input; (b) requirement text says what the design does; (c) agrees with the cited
standard; (d) agrees with every other text stating it.

| Row | (a) | (b) | (c) | (d) |
|---|---|---|---|---|
| SD-59 shared resolver, relative refs | above-root `..` and network-path dots kept on JDK → **F1** | REDIR-14 named absolute-path dots only → F1 | RFC 3986 §5.2.2/§5.2.4/§5.4 → F1 | RedirectTest, §10.3 row, §8.3, plants, decisions, filed issue → fixed with F1 |
| SD-59 targets `URL` takes and RFC 3986 refuses | `/a b`, `::not a url::` followed (OkHttp) / IAE (JDK) where `a204323` returns the 3xx; `<not a url>` next link sent/fails → **F2** | REDIR-18, PAGE-19 MUSTs → F2 | RFC 3986 grammar | §8.3, §10.5 (targets, rule, M15, lambda row), §10.6 plants, plan R1/P1 → fixed with F2 |
| Every caller of link resolution on the function | Redirect, paginator, `UrlCorpusTest` (via the plan's interim `URL(root, …)`) | ok | — | grep `URI.resolve`, `URL(base`, `resolve(`: remaining hits describe `a204323` or probes |
| REDIR-12 decision (strip and follow) | valid userinfo followed credential-free | ok | RFC 9110 §4.2.4 departure stated | ok |
| REDIR-14 decision (absolute used as written) | ok | ok | RFC 9110 §10.2.2/§4.2.3 | "absolute" now says "one with a scheme; `//host` is relative" |
| SD-33 check at every region's end vs CALL-6 | ok (no cancel of an aborted call) | CALL-6 ok | — | ok |
| PIPE-59 deadline-vs-interrupt precedence | interrupt then call deadline ending OkHttp `execute` → DEE (SD-29 order) | PIPE-59 said the interrupt is seen when "a deadline ends it" → **F3** | — | §6.2.2, §10.9 row → fixed |
| ASYNC-4 limit vs PIPE-59 | consumed-flag window + another cancel → flag clear | PIPE-59 MUST "flag restored" unqualified → **F4** | — | model exempts it; §10.9 row → fixed |
| Nested cascade (CALL-7, SD-27, SD-45, TRUST-8) | ok (model, 79,135 states) | TRUST-8 "its deadline" singular → **N3** | — | ok |
| Child Retry at parent's attempt deadline (SD-21, SD-55, RETRY-46, CALL-4) | ok | CALL-4 "as an attempt deadline does" readable as off during backoff → **N2**; SD-21 "judged against the call deadline alone" → **N1** | — | ok after fixes |
| TRANSPORT-30 vs RFC 9110 §11.7.2 | probed (both transports, both settings) | ok | "next inbound proxy": tunnel's proxy cannot read it | §1.4, SD-31, §8.3, §10.3, §10.5 ok |
| #249 decline | runtime `Retryable` and nested `HttpException` (a `RuntimeException`) propagate after one attempt | XCUT-6, RETRY-2 ok | — | §1.3, SD-92 item 2, closing block, counts (rerun) ok |
| #515 path check (d) | ok for `redact`; M15 measured a path-dropping redactor caught | OBS-14 ok | — | **S1** (redactUrlValue's scheme-relative/`wss` outputs) |
| Round 5 unreached: OkHttp tunnel interceptor | probed, matches M17/TRANSPORT-30 | ok | ok | ok |
| Round 5 unreached: SD-25–27 interleavings | model rerun, none failing | ok | — | ok |
| Round 5 unreached: Redir on JDK 8/17 | resolution run on 8/11/17/21; JDK transport needs 11 and no task runs 17 (§10.3) | — | — | not applicable |

## Findings

- **F1 issue — SD-59 resolver rule (added `c7a32e1`), REDIR-14 amendment.** The rule named only query-only and
  absolute-path dot segments. `URL(base, ref)` also keeps a `..` above the root and a network-path reference's dots
  (`//<host>/a/./b/../c`, a relative reference by RFC 3986 §4.2), which the JDK transport sends as written
  (`/../../x`, `/a/./b/../c`). Consumer: a server whose `Location` or next link climbs above the root or is
  scheme-relative, through the JDK transport. Fix (reworded/added): SD-59 states the complete rule (empty path keeps the
  base's; every other path has `remove_dot_segments` applied), the probe, and that `//host` is relative; REDIR-14's
  sentence and conformance (`../../../x` → `/x`); RedirectTest inputs; §10.3 REDIR-14 row gains `../../x`; §8.3 row;
  §10.6 third plant; decisions row; the filed issue widened to every site (Redirect and paginator; issue ledger bullet,
  closing line, design §1 list, plan §1.4 row and R1/P1 plant lists).
- **F2 issue — SD-59 (resolver named `c7a32e1`; concurrent empty-host sentence `f6f8aa0`).** A `URL`-based resolver
  takes what REDIR-18 calls malformed: `::not a url::` (`a204323`'s own `RedirectStepTest` malformed case), `/a b`,
  `/a|b`, `https://B\@A/` — `a204323` returns each unfollowed; the design followed them (OkHttp) or threw
  `IllegalArgumentException` (JDK). The paginator failed PAGE-19's own `<not a url>` conformance at `a204323` and in the
  design. Fix (added, merged into the concurrent empty-host sentence): a target is unresolvable when `java.net.URI`
  rejects its text as resolved (userinfo still in it) or its `URL.host` is empty once userinfo is removed; two-`@`
  still stripped and followed. Cascade: §8.3 `\` row rewritten and a `<not a url>` row added; §10.5 targets, cell rule
  ("not sent"), M15 row (walk ends), lambda-`Sender` row (`é@` link replaces the `\` one, which now never sends);
  §10.6 new plant and two kill cells moved; §6.10 `<not a url>` row; PAGE-19 (cites SD-59, "valid URL" defined);
  plan R1/P1 plant lists. Collision: reconciled with the other reviewer's empty-host sentence (kept, extended).
- **F3 issue — PIPE-59 (`c52b9fe`).** "seen only when that call returns or a deadline ends it" promised the
  interrupted-I/O error when the call deadline ends an uninterruptible `execute`, where SD-29/TRANSPORT-32's order and
  CALL-5 give `DeadlineExceededException` (flag kept). Fix (narrowed): PIPE-59 states that case; §6.2.2 and §10.9's row
  say the same.
- **F4 issue — PIPE-59 vs ASYNC-4's limit (`c52b9fe`, limit `d59599e`).** PIPE-59's unqualified "flag restored" is
  unmeetable in the consumed-flag window the model exempts. Fix (narrowed): PIPE-59 and §10.9's row name ASYNC-4's limit.
- **N1 nit — SD-21 (`a406a72`).** "judged against the call deadline alone" contradicted the bound-call sentence after
  it. Reworded: "not its own attempt deadline".
- **N2 nit — CALL-4 (`2a7fbdc`).** "bounds it as an attempt deadline does" read as off during the child's backoff
  (the defect §B.20 found). Added "between its own attempts too (RETRY-46)".
- **N3 nit — TRUST-8 (`1470cb9`).** "its deadline is the outer call's" → "its deadlines are the outer call's (CALL-4)".
- **S1 suggestion — §10.5 (d).** #515 asks the keep check of `redactUrlValue` always; (d) as written reads OkHttp's
  parse, which takes neither a scheme-relative nor a `wss` value; a builder would resolve them as (c) does. No text.
- **Q1 question.** A `Location` whose host `java.net.URI` reads none of (a percent-encoded reg-name, valid RFC 3986, or
  a non-ASCII one) is followed, and the JDK transport fails the hop with `IllegalArgumentException` (SD-29, M16), as at
  `a204323`. Refusing it in Redirect would refuse a valid URI and reverse §10.5's M13 cells; whether the JDK transport's
  failure for an unsendable host should be a `NetworkException` is SD-29's decision. Not changed.

Net lines (mine): design about +13 (SD-59 +10, §8.3 +1 row, §10.6 +1 row, §10.5 rule +1); spec ledger 0 (in place);
issue ledger +2; plan 0.

## Unreached

None for this angle, beyond the named environment limit (`r8Run`, not used here). The interrupt-then-call-deadline case
on an OkHttp-shaped region is not a scenario of the model; it is decided by SD-29's deterministic classification order,
read and cited.

## Decisions marked "needs maintainer confirmation"

None added.

## Skill feedback

`conformance.md` step 4 (read the cited section whole, probe each spelling) found F1 by running RFC 3986 §5.4's whole
example table, which round 5's sampled inputs missed; `correctness.md#better-than-main` found F2 (`a204323` returned
what the head followed). Neither skill says to run a cited standard's own example table when one exists; not filed
(no GitHub writes this round).
