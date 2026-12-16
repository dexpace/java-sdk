# design-r7 — correctness-conformance (design and ledgers)

Documents: the design, both ledgers and, for facts my fixes change, the plan, read over `5290649..d32af9c` and the
working tree as it stood during the round (other reviewers committed `d3075f5`…`1b07969` meanwhile; my edits are
uncommitted in the working tree). Skills loaded: `java-sdk-reviewing-prs` `references/correctness.md`,
`references/conformance.md`, `references/later-rounds.md`; `java-sdk-verifying-changes`.

## Standards read

RFC 3986 §5.1–§5.4 whole (`raw.githubusercontent.com/libwww-perl/URI/master/rfc3986.txt`, 3,419 lines, byte-identical
to round 5's copy), §4.2, §3.2.2–§3.2.3; RFC 9110 §4.2.1 (empty host: "A recipient … MUST reject it as invalid"),
§10.2.2 (Location; a relative reference resolved, recovery from invalid values allowed, not defined). Copies under
`/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r7/std/` and round 5's `std/`.

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r7/res/`)

- `RuleAsWritten.java` (SD-59's rule phrase by phrase, at `d32af9c`), JDK 8u514, 11.0.33, 17.0.21, 21.0.13: all 42 of
  RFC 3986 §5.4.1 and §5.4.2's examples on base `http://a/b/c/d;p?q`: 40 equal the RFC; `g:h` refused by scheme
  (REDIR-31); `http:g`, used as written (strict parser), refused for its empty host (RFC 9110 §4.2.1). `UrlAlone.java`:
  `URL(base, ref)` alone misses exactly `?y`, `/./g`, `/../g`, `../../../g`, `../../../../g` on all four JDKs (SD-59's
  list holds).
- `Targets.java`, `OkHosts.java`, `UriHosts*.java`, `Brackets.java`: `java.net.URI` accepts, on all four JDKs, text RFC
  3986's grammar refuses (`?page[number]=2`, `#x[1]`, a non-ASCII path, query or userinfo) and reads no host from
  valid RFC 3986 reg-names (`my_host`, `ex%61mple.com`, `a!b`, `h~x`, `a.1b`) or non-ASCII ones; reads ports 0, 65536.
- `JdkWire.java` (raw `ServerSocket`, JDK 11.0.33 and 21.0.13): the JDK client sends `/caf%C3%A9?q=%C3%A9` and
  `/p?a[b]`; `HttpRequest.newBuilder` throws `IllegalArgumentException: unsupported URI` for `my_host`, `bücher.example`,
  `ex%61mple.com`; port 99999 fails the future with `IllegalArgumentException: port out of range`.
- `Redir7.java` (`a204323` jars, `DefaultRedirectStep` over each transport, OkHttp with loopback DNS), JDK 11.0.33 and
  21.0.13: `Location` to `my_host`, `ıbm.example`, `ex%61mple.com` → OkHttp followed, JDK transport
  `IllegalArgumentException: unsupported URI …`; port 65536 → `IllegalArgumentException` on both; port 0 → OkHttp
  `IllegalArgumentException`, JDK `NetworkException`. `Pg7.java` (`a204323` `LinkHeaderPaginationStrategy`): next link to
  `my_host` → OkHttp sent, JDK `IllegalArgumentException`; port 65536 → both `IllegalArgumentException`.
- `RuleX.java` (the rule after F1), four JDKs: the 42 examples unchanged; two-`@` and `é@` links followed to A;
  `my_host`, `ıbm.example`, `ex%61mple.com`, ports 0/65536, `//`, `///h/p`, `\`, `::not a url::`, `[v1.x]` refused;
  `?a[b]`, `/café`, `[::1]`, a trailing dot, an empty port followed; a zone id followed (OkHttp would refuse it).
  `Conf.java`: REDIR-14's and PAGE-19's conformance inputs give the stated results. `UriRes.java`: `URI.resolve` throws
  for `//` and gives `/h/p` for `///h/p` (SD-59's `a204323` claims hold).
- `LateCallerIntr.java` (SD-27's handshake, ordered, JDK 8u514 and 21.0.13): a parent's cancel delivers its interrupt to
  a thread inside a region, the caller's own interrupt follows, the region's exit clears the flag → `false` on both.
  Round 6's `CallModel`/`NestedCallModel` exempt the same case (`Interrupter`: `inside && (tReadClear | tDelivered)`).

## Matrix

Columns: (a) consumer result on real input; (b) requirement text says what the design does; (c) agrees with the cited
standard; (d) agrees with every other text stating it.

| Row | (a) | (b) | (c) | (d) |
|---|---|---|---|---|
| SD-59 resolution, RFC 3986 §5.4.1/§5.4.2 (42 examples) | 40 equal; `g:h`, `http:g` refused (RuleAsWritten) | REDIR-14, PAGE-19 ok | §5.2.2–§5.2.4, §5.3 ok; `http:g` strict | SD-59's "misses" list probed exact |
| REDIR-14 wording "relative, absolute or network path" | ok | reads as an absolute URI's path against "absolute values used as-is" → **N1** | §4.2's terms | SD-59, A.4 → fixed with N1 |
| Refusal: text `java.net.URI` rejects | ok | ok | refused set ⊂ RFC 3986-invalid but IPvFuture (no transport sends it) | ok |
| Refusal vs PAGE-19's "a character RFC 3986's grammar refuses" | `?page[number]=2` would end a walk; `é@` link sent by §10.5 → **F2** | PAGE-19 contradicts SD-59 → F2 | RFC refuses `[]`, non-ASCII; `java.net.URI` takes them | §10.5 lambda row, plan P1 → fixed with F2 |
| Empty host (`//`, `///h/p`, `////h/p`) | refused | REDIR-18, PAGE-19 ok | RFC 9110 §4.2.1 read | §8.3, §6.8, §6.10, §10.6 ok |
| Q1: a host `java.net.URI` reads none of, a port outside 1–65535 | `IllegalArgumentException` from `send`/the walk (JDK; both for ports) → **F1** | REDIR-18 MUST NOT throw, PAGE-19 "not an error" → F1 | — | §8.3, §6.8, §6.10, §10.5 M13 row, §10.6, A.4, issue ledger, plan → fixed with F1 |
| PIPE-59 deadline case | interrupt, then call deadline ending OkHttp `execute` → DEE, flag kept (TRANSPORT-32 order; SD-33 checks only a response or `InterruptedIOException`) | ok | — | §6.2.2, §10.9 ok |
| PIPE-59 vs ASYNC-4's limits | caller interrupt after another cancel read the flag in a region → flag clear (probed) → **F3** | PIPE-59 named one limit → F3 | — | §10.9 row → fixed with F3; models exempt both |
| CALL-4 / RETRY-46 (bound call between attempts) | ok | ok | — | SD-21 ok |
| CALL-6 / CALL-7 / CALL-14 / TRUST-8 after the cascade fix | bound call aborted by the shared call deadline → deadline error (CALL-4 + CALL-6) | ok | — | SD-27, §10.9 row ok |
| SD-6 interceptor and nested excess | 256−48−160 = 48; 536−96−160 = 280; 440−320 = 120; 32+24+16 = 72; 312−256 = 56 | ok | — | header list, §3 row 19, SD-6, §6.2.3 ×2, risk row, decisions row 5, plan row; SD-5 has no interceptor or nested scenario |
| SD-93 title | 60 chars, 67 with ` (#553)` (`len()`) | ok | — | ok |
| Round 6 unreached cells | none listed | — | — | — |

## Findings

- **F1 issue — SD-59 (empty-host clause, `9947a22`/`ebe17d1`), REDIR-18, PAGE-19; decides round 6's Q1.** The design
  follows a `Location` or next link whose host `java.net.URI` reads none of (`_`, percent-encoded, non-ASCII: M13's
  lookalikes) or whose port is outside 1–65535; at `a204323` and in the design such a hop ends the call with
  `IllegalArgumentException` (JDK transport for the hosts, both transports for port 65536; Redir7, Pg7). Decided under
  §1.3's rule for defects in rewritten mechanisms: Redirect, the paginator's resolution (SD-59) and the JDK adaptation
  (SD-29) are all rewritten, so "as on `main`" is no defence; REDIR-18 ("MUST NOT throw") and PAGE-19 ("not an error")
  give the result. Consumer: any caller whose server answers with such a link — an unchecked exception from a server's
  value. Fix (narrowed and added): the empty-`URL.host` clause becomes "once its userinfo is removed, `java.net.URI`
  reads no host or a port outside 1–65535" (one outcome on every transport; OkHttp callers stop following `_` or
  non-ASCII hosts, stated in §8.3); residual stated (zone id, label over 63 characters through OkHttp). Cascade:
  PAGE-19 text and conformance (`<http://my_host/p2>`), REDIR-18, §8.3 new row, §6.8 `RedirectTest` inputs, §6.10
  paginator input, §10.5 M13 row (the 302 returned unfollowed; the hook path keeps §10.6's lookalike kill), §10.6 row
  renamed with fifth and sixth plants, A.4 row, issue-ledger bullet of the filed SD-59 issue, plan §1.4 row and R1/P1
  plant references. Collision: the security reviewer was rewriting the same sentence (`URL(base, ref)` refusal,
  `////h/p`, redacted logging); kept theirs, replaced only the empty-host clause, reflowed the paragraph.
- **F2 issue — PAGE-19 (`ebe17d1`).** Its parenthetical "a character RFC 3986's grammar refuses" contradicts SD-59's
  mechanism and §10.5's `é@` row, and read literally ends a walk on `?page[number]=2`, which `java.net.URI` and both
  transports take (`/p?a[b]` on the JDK wire). Fix (narrowed): PAGE-19 defines a valid URL by SD-59's test; REDIR-18
  refers to it; SD-59 states the latitude (`[]` in a query, a non-ASCII path, followed; a non-ASCII userinfo removed).
- **F3 issue — PIPE-59 (`ebe17d1`), §10.9 row.** Round 6 exempted only the consumed-flag window; a caller's interrupt
  sent after another cancel read its thread's flag inside a region is cleared with that cancel's (ASYNC-4's other
  limit; LateCallerIntr; the models exempt it), so PIPE-59's MUST was unmeetable there. Fix (reworded): PIPE-59 and the
  §10.9 row name both limits.
- **N1 nit — REDIR-14 (`ebe17d1`), SD-59, A.4.** "a relative, absolute or network path" → RFC 3986 §4.2's
  "relative-path, absolute-path or network-path reference", so it cannot read as an absolute URI's path.

Net lines (mine, approximate): design +13 (SD-59 +11, §6.10 +1, §8.3 +1 row; table rows in place); spec ledger 0;
issue ledger +1; plan 0.

## Not fixed

None. S1 suggestion: the plan's P1 names the `é@` link as the kill for "No origin for an authority outside RFC 3986",
which design §10.6 lists under the paginator row's second plant; both kill, no text needed.

## Unreached

None for this angle. Named environment limits not needed here (`r8Run`, `python3.14`).

## Decisions marked "needs maintainer confirmation"

None added. F1 changes OkHttp's behaviour for redirects to `_`/non-ASCII/percent-encoded hosts (followed at `a204323`,
returned unfollowed now); stated in §8.3 as a behaviour change, not a reversal of an approved choice.

## Skill feedback

`conformance.md` step 4 ("each spelling it allows and each it forbids") found F2 by probing what RFC 3986 forbids and
`java.net.URI` allows; `correctness.md#better-than-main` decided Q1. `wire-rule-through-every-library` asks for a raw
listener per transport; I used one for the JDK client and OkHttp's `HttpUrl` for OkHttp. Neither skill says to sweep a
refusal rule against the transports' own refusals (the mechanism behind F1); not filed (no GitHub writes this round).
