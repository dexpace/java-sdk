# design-r8 — correctness-conformance (design and ledgers)

Documents: the design, both ledgers and, for the facts my fixes change, the plan, read over `d32af9c..4ade8be` (round 7)
and the tree as it stood during this round. Other reviewers committed `f49a0a1`…`d31ad72` meanwhile; `864b6ae`,
`0628735` and `d31ad72` swept most of my edits into their commits, the rest is in the working tree. Skills loaded:
`java-sdk-reviewing-prs` `references/correctness.md`, `references/conformance.md`; `java-sdk-verifying-changes`.

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r8/`)

All against the `a204323` jars (`probes/repo-base`), OkHttp 5.0.0, `mockwebserver3` 5.0.0.

- `src/Hosts8.java` → `out/hosts8-21.txt`, `hosts8-11.txt`, `hosts8-rest-11.txt`, `hosts8-ports-11.txt`,
  `hosts8-ports2-11.txt` (JDK 21.0.13 and 11.0.33). Per host: a direct send (D), `DefaultRedirectStep` following a 302
  to it (R), `LinkHeaderPaginationStrategy`'s next link sent (P), each through OkHttp (every name resolved to loopback,
  and separately through `mockwebserver3` as an HTTP proxy) and the JDK transport (system resolver, and through the
  proxy). `my_host`, `ex%61mple.com`, `bücher.example`, `a.1b`: OkHttp sends all three paths (`Host: my_host:<port>`,
  `example.com`, `xn--bcher-kva.example`, `a.1b`; absolute-form request line through the proxy); the JDK transport
  throws `IllegalArgumentException: unsupported URI` in all three, through the proxy too. `[fe80::1%25lo]` and a
  64-character label: OkHttp `IllegalArgumentException: Invalid URL host`; JDK `NetworkException`. Port 65536: both
  `IllegalArgumentException`. Port 0: OkHttp `IllegalArgumentException`, JDK `NetworkException: Connection refused`.
  `localhost` control: both send. (The JDK client through the `mockwebserver3` proxy with a zone id or long label crashes
  the server's request-line parse; those cells were run without the proxy.)
- `src2/Facts8.java` → `out/facts8.txt` (JDK 8u514, 21.0.13): `URL.host` is empty for `https:///h/p`, `https://`,
  `https:////h/p`, `http://:80/p`; `java.net.URI` reads host `null` for `my_host`, `ex%61mple.com`, non-ASCII,
  `a.1b`; `HttpUrl.parse` null for zone id, 64-char label, ports 0 and 65536, and `h` for `https:///h/p`.
- `src2/Direct8.java` → `out/direct8.txt` (JDK 11.0.33, 21.0.13): the §10.3 row's `.invalid` inputs split exactly as the
  row states (JDK: the three hosts and the port `IllegalArgumentException`; OkHttp: zone id, label, port), each in
  ≤ 40 ms, no real host contacted.
- `src2/Target8.java` → `out/target8.txt`: `RecordedRequest.target` keeps `/v1/../v2`, `url` gives `/v2` (round 7's
  §10.3 REDIR-14 claim holds).
- `src2/H2Intr8.java` → `out/h2intr8.txt` (JDK 8u514, 21.0.13): an interrupt at 300 ms ends an OkHttp h2c `execute`
  awaiting a 1.5 s header hold with `InterruptedIOException`, flag set (at 702 ms in this setup, where every request
  reached its wait about 400 ms late: the HTTP/1.1 control returned the 200 at 1,904 ms); HTTP/1.1 returns the 200,
  flag set (SD-30's round-7 claim holds in kind).

## Decision (assignment 1)

What a consumer should get, by requirement: REDIR-14 ("absolute values are used as-is") and PAGE-19 ("absolute targets
used as-is") make `http://my_host:8080/x` a link to follow; RFC 3986 §3.2.2's `reg-name` takes `_` and percent-encoded
octets, so it is neither "invalid URI" nor "illegal characters" (REDIR-18). OkHttp sends it at `a204323`. The JDK client
cannot address it at all (direct or through a proxy), and REDIR-18 forbids throwing for a Location the client cannot
use, as it does for an unsupported scheme. So the result is transport-dependent: followed through OkHttp, returned
unfollowed (walk ended) through the JDK transport. Round 7's rule (refuse whatever `java.net.URI` reads no host from, on
every transport) gives OkHttp callers the wrong result and still lets OkHttp's own refusals (zone id, long label) throw.
SD-40 is unaffected: `URL.host` equals OkHttp's host for `_`, and percent-encoded or non-ASCII spellings can only lose a
credential. Only the transport knows what it can send, and Redirect must decide before it closes the 3xx (REDIR-22), so
the check is a transport query: `HttpTransport.canSend(url)`, default `true`.

## Matrix

Columns: (a) consumer result on real input, per transport; (b) the requirement text gives it; (c) agrees with the cited
standard; (d) every other statement of it agrees.

| Row | (a) | (b) | (c) | (d) |
|---|---|---|---|---|
| SD-59 refusal: `_`, `%`, non-ASCII, `a.1b` hosts | was refused on both (F1); now OkHttp follows, JDK refuses non-throwing (probed) | REDIR-14, PAGE-19 "used as-is"; REDIR-18 no throw | RFC 3986 §3.2.2 reg-name | §8.3, §6.8, §6.10, §10.5 M13, §10.6, A.4, §3 row 37, ledgers, plan → fixed |
| SD-59: zone id, 64-char label (OkHttp refuses) | was IAE thrown through OkHttp (F1); now refused non-throwing | REDIR-18 | — | §8.3 row, issue ledger → fixed |
| SD-59: empty host, ports 0/65536 | refused on both, core rule (`URL.host` empty; port range) | REDIR-18, PAGE-19 | RFC 9110 §4.2.1 | §10.6 plants 4, 5 |
| SD-59: `java.net.URI`-rejected text, `\`, two `@` | unchanged | REDIR-18 | RFC 3986 grammar | M15 rows unchanged |
| TRANSPORT-38 (new) | `canSend` false exactly where `execute` throws IAE (Direct8) | new row, conformance probed | — | §6.3, SD-29, §10.3, §10.6, plan S5 → added |
| SD-40 `_` origin | `URL.host` = OkHttp host; JDK never connects | TRUST rows | RFC 3986 | URL corpus (a) holds |
| URL corpus | `_` rows run through the one function (no longer refused by it) | — | — | §10.5 unchanged |
| PAGE-19 via non-pipeline `Sender` | not asked; its `send` reports the transport's refusal | PAGE-19 scoped to it | — | SD-59 states the limit |
| Round 7: PIPE-59 two limits | text matches ASYNC-4's limits | ok | — | §10.9 row ok |
| Round 7: REDIR-14 wording | "relative-path, absolute-path or network-path reference" | ok | RFC 3986 §4.2 | ok |
| Round 7: §10.3 REDIR-14 row's `target`/`url` | probed (Target8) | ok | — | ok |
| Round 7: SD-30 h2c interrupt | probed (H2Intr8), holds in kind | PIPE-59 | — | ok |
| Round 7: §6.7 bound call ends with the deadline error | CALL-4 + CALL-6 read | ok | — | SD-21, SD-27 ok |
| Plan §3.4 table vs ledger by ID | 406 = 168 + 117 + 2 + 119, no gap or duplicate (script) | — | — | fixed N1 |
| Round 7's unreached cells | none listed | — | — | — |

## Findings

- **F1 issue — SD-59 (host clause added `7d8b20d`), REDIR-18, PAGE-19, §8.3, tests, plan.** The rule refused on every
  transport a target `java.net.URI` reads no host from: OkHttp callers redirected or linked to an `_` host (container
  service names), a percent-encoded, non-ASCII or digit-led-label host got the 3xx unfollowed / the walk ended, where
  `a204323` follows and REDIR-14/PAGE-19 say "used as-is"; and a link OkHttp cannot address (zone id, label over 63)
  still threw `IllegalArgumentException` (REDIR-18). Fix (new mechanism, as no other gives both consumers their result):
  `HttpTransport.canSend(url)` (default `true`; OkHttp: `toHttpUrlOrNull()`; JDK: its adaptation plus port ≤ 65535;
  delegating transports and `asTransport()` forward); Redirect asks the pipeline's transport, the paginator its
  `Sender`'s when that is an `HttpPipeline`; core keeps `java.net.URI` rejection, empty `URL.host`, port 1–65535 and
  scheme. Text: SD-59 (rule, `a204323` facts, consequence, *Rejected*, evidence), SD-29, §3 row 37, §6.3 (code, table,
  behaviour, `HttpTransportSpiTest`), §6.8 `RedirectTest`, §6.10, §8.1, §8.3 row, §9.1, §10.3 new row (`.invalid` hosts),
  §10.5 M13 row (followed again, credential-free), §10.6 row rewritten (eight plants) and a new `canSend` plant row,
  A.4; spec ledger REDIR-18, PAGE-19 (conformance now transport-scoped), new TRANSPORT-38, §1.1 map, §5 counts (119 new,
  666 rows); issue ledger bullet lists every site; plan §1.4 row, §3.4 S5 row, S4 commits 6 and 8, S5 commits 2 and 3,
  R1 and P1 plant references, the count paragraph.
- **N1 nit — plan §3.4 (concurrent).** Another reviewer's SSE-31 `amend` row left §3.4's S8 row without SSE-31 and the
  paragraph at 167 `amend`; reconciled (S8 row, 168), and the rule's revision bumped from `cd1633c` to `d31ad72`, the
  ledger rows' last change. Verified by an ID-by-ID script (above).
- **N2 nit — plan, `HttpTransportSpiTest` had no commit** (design §6.3 names it); placed in S4 commit 6 (defaults) and
  commit 8 (`asTransport()`'s `canSend`).

Suggestion (no text): the paginator ending a walk on a link its transport refuses is silent (PAGE-19 asks no log);
a WARN record, as Redirect writes, would let a JDK caller see why the walk stopped.

Net lines (approximate, mine): design +17 (SD-59 +6, SD-29 +4, §6.3 +4, §6.10 +1, §3 +1 row, §10.3 +1 row, §10.6 +1 row);
spec ledger +1 row; issue ledger +1; plan 0 (in place).

## Not fixed

None.

## Unreached

None. Not needed here: `r8Run` (environment limit).

## Needs maintainer confirmation

None added. The SPI gains a defaulted member (an addition to approved design §6.2, recorded as §3 row 37, binary- and
source-compatible); the maintainer may still want to see it, as it widens the "stable, published SPI".

## Skill feedback

`correctness.md#better-than-main` decided it (head refused what `main` follows; the spec sided with `main` on OkHttp).
`conformance.md#wire-rule-through-every-library` asks for a raw listener; `mockwebserver3` as a proxy did show OkHttp's
absolute-form target but crashed on the JDK client's zone-id request line, which a raw listener would have printed. Gap,
again (round 7 noted it): neither skill says to hold a refusal rule against each transport's own refusals, the mechanism
behind this finding. Not filed: this round writes nothing to GitHub.
