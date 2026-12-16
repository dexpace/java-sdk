# design-r7 — contract-api

Documents: the design, both ledgers and the plan's API steps, at `d32af9c` plus the working tree (other reviewers
editing concurrently; every edit re-read first; some of my edits were committed by the running review in `1ad9c85` and `d3075f5`).
Round 6's diff `5290649..d32af9c` read in full for all four documents (`probes/contract-api-r7/{design,ledgers,plan}.diff`),
with §8 whole, SD-23, SD-29, SD-30, SD-33, SD-59, SD-93, §6.2.2, §6.10, §10.3 and the plan's §1.1, §1.4, §2.3, §5 and
S4/S5/S6/S8 rows as the text living with the contract-relevant hunks. Skills loaded: `java-sdk-reviewing-prs`
contract / developer-experience / consistency, `java-sdk-changing-the-public-api` (+ api-lessons), `java-sdk-checking-style`.

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r7/`)

- `blocks.py` over `design-529.md` → `design-d32.md` → `design-now.md` and the plan: all 15 design and 9 plan code blocks
  unchanged in round 6; the API signature blocks equal round 4's probe snapshot. `proj/` (round 4's project, copied
  without build outputs) rebuilt: `./gradlew --offline :javause:compileJava :kuse:compileKotlin apiCheck` → exit 0
  (`proj-build.log`; Kotlin 2.4.0, explicit API strict, `allWarningsAsErrors`, `NO_COMPATIBILITY`, JVM 1.8, Java sources
  on a JDK 8 toolchain, class major 52; only `-Xlint` try warnings).
- `tokens7.py`: every identifier in a backtick span on an added line of round 6's diff is declared at `a204323`, in a §6
  block or the probe sources, or is a test, internal, JDK, OkHttp, Lincheck or command name: no new public name.
- `repo/` (`--shared` clone at `a204323`), scratch tests `EmptyHostProbeTest` in `sdk-transport-okhttp` (JDK 8u514) and
  `sdk-transport-jdkhttp` (JDK 11), a `Paginator` with `LinkHeaderPaginationStrategy` and an `HttpPipelineBuilder` with
  `DefaultRedirectStep` against two `MockWebServer`s, recording `RecordedRequest.target`:
  - paginator `<///localhost:B/p>`: OkHttp fetched page 2 from B; JDK `IllegalArgumentException: unsupported URI
    http:/localhost:B/p`. `<///h/p>`: OkHttp `NetworkException: h: Name or service not known`; JDK IAE. `<//>`: OkHttp
    `NetworkException: v1: …`; JDK IAE. `<not a url>`: OkHttp sent `/v1/not%20a%20url`; JDK `URISyntaxException`.
  - Redirect `Location: ///h/p` and `///localhost:B/p`: followed to A's `/h/p` / `/localhost:B/p` on both; `//`: 302
    returned on both.
  - dot segments, Redirect and paginator: JDK sent `/v1/../v2`, `/../../x`, `/a/./b/../c` as written; OkHttp `/v2`, `/x`,
    `/a/c`. With `RecordedRequest.url` instead of `.target`, the JDK rows read `/v2` and `/x`: `url` re-normalises.
  - a request URL `java.net.URI` rejects (`/v1/items|b?page=1`) through OkHttp, answered `302 Location: /x`: 302
    returned (base's `base.toURI()` throws), where `/v1/items?page=1` followed.
- `TimeoutInterruptProbeTest` (OkHttp 5.0.0, the module's test task on JDK 8u514 and, launcher swapped, 21.0.13):
  - pooled connection, `readTimeout` 400 ms, caller interrupted at 100 ms into a 1.5 s header hold: retryable
    `NetworkException` caused by `SocketTimeoutException`, flag set, at 404 ms.
  - flag set before `execute()` on a new connection: `java.lang.InterruptedException` thrown out of
    `OkHttpTransport.execute` from `okhttp3.internal.connection.FastFallbackExchangeFinder.awaitTcpConnect`, flag
    cleared, at 0–3 ms. (A first run hit the same throw with the interrupt arriving mid-connect.)
- `H2InterruptProbeTest` (JDK 8u514): interrupt 300 ms into a 1.5 s header hold: HTTP/1.1 → 200 at 1,504 ms, flag set;
  `H2_PRIOR_KNOWLEDGE` → `InterruptedIOException` at 301 ms, flag set.
- `jcatch/`: a Java 8 caller wrapping `HttpTransport.execute` (the §6 block, built in `proj/`) in
  `catch (InterruptedException e)` → javac 1.8.0_514: "exception InterruptedException is never thrown in body of
  corresponding try statement".
- `gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1' --jq '.[0].number'` → 553; SD-93's title with ` (#554)`
  → 67 characters (`perl -CS`); `pulls/553` → draft, head `claude/festive-volta-g6jd3q`. Tracker search
  (`search/issues`, `repo:dexpace/java-sdk is:issue`) for `InterruptedException`, `FastFallback`, `interrupt OkHttp`,
  `interrupt connect`: no issue records the raw `InterruptedException`.

## Matrix

C compiles / Java 8 caller; B §8.2 (signatures); H §8.3 (behaviour); P plan API steps (`!`, plants, Breaking assembly);
N names and consistency across the four documents.

| Row | C | B | H | P | N |
|---|---|---|---|---|---|
| §6 signature blocks | none changed in round 6; probe project rebuilt, exit 0 | — | — | — | — |
| API names in round-6 prose | `tokens7.py`: none new | none needed | — | — | ok |
| SD-59 dot segments (REDIR-14, PAGE-19) | — | none (internal function) | row present; Before probed by request target on both transports and both callers | R1, J3, P1 plants and rows agree | §10.3's REDIR-14 row FIXED N4 |
| SD-59 URI-rejected targets | — | none | Redirect: base returned them unfollowed already (probed `//`), no row; paginator `<not a url>` row's Before probed | P1 `!`, its plant | ok |
| SD-59 empty-host targets | — | none | FIXED I1 (paginator half missing) | P1 carries it with `!` | FIXED N1 (issue scope, A.4) |
| `\` and two-`@` links (SD-40, SD-44, SD-59) | — | none | row 3773's After holds; Redirect unchanged from base | — | §10.5 rows agree |
| Deadline cascade (SD-21, SD-27, CALL-6) | — | none | only new API reaches it (nested pipelines under `asTransport()`, side calls, inline fetches); the nested-pipeline and call-deadline rows cover the outer call | S4 commit 14's binding and its plant | TRUST-8, CALL-4 rows agree |
| Interrupt check narrowed to a pipeline's caller (SD-33, SD-30) | `jcatch` | none | row holds; narrowed to HTTP/1.1 (N3); FIXED I2 (connect `InterruptedException`), I3 (`SocketTimeoutException`) | S5 commit 2's `!` text and plants FIXED with I2/I3 | SD-33, §6.2.2, PIPE-59, TRANSPORT-32 agree after fixes |
| Every region's check (interceptor, backoff) | — | none | base backoff already threw `InterruptedIOException`; interceptors are new API: no row | S4 commit 8, J3 plants | ok |
| Interceptor and nested-pipeline allocation excess (SD-6, M24) | — | none | not a behaviour: no row | §1.1's SD-6 row and S4 Entry agree; SD-6's arithmetic re-derived (256 − 208 = 48, 536 − 256 = 280, 536 − 416 = 120, 32 + 24 + 16 = 72) | §A row 5, issue ledger #525 agree |
| SD-93 title and Breaking | title 67 with ` (#554)` | — | reads §8.3 | §2.3 and §5 step 2 agree | FIXED N2 (wrap) |
| Plan §1.4 / ledger issue list (SD-59 issue) | — | — | — | Closes by R1 and P1 | FIXED N1 |
| Round 6's suggestions S3, S4 and carried items | — | — | S3 done by round 6 itself | S4 stands as a suggestion | — |
| `:sdk-shrink-test:r8Run` | unreached: environment limit (Google's Maven host refused), not counted | | | | |

## Findings

- **I1 issue** (§8.3, the empty-host row). It read "A `Location` resolving to an empty host (`///h/p`) | followed to the
  same origin as `/h/p` | the 3xx returned unfollowed". SD-59 and PAGE-19 also end the paginator's stream on an
  empty-host link, where `a204323`'s paginator sent `<///localhost:B/p>` to B and `<///h/p>`, `<//>` to hosts `h` and
  `v1` through OkHttp, and threw `IllegalArgumentException` through the JDK transport (probed). The Breaking section,
  derived from §8.3 (SD-93), would omit that break. Row added by `f6f8aa0`. Fix: widened in place (0 lines): "A
  `Location` or `rel="next"` link resolving to an empty host (`///h/p`; `//` as a next link) | Redirect followed it …;
  the paginator sent it through OkHttp to the host its path names (`h`; `v1` for `//` on `/v1/items`), and failed with
  `IllegalArgumentException` through the JDK transport | the 3xx returned unfollowed (REDIR-18); the stream ends
  (PAGE-19) (SD-59)".
- **I2 issue** (SD-30; §8.3; §10.3; §10.6; plan S5 commit 2). SD-30 said OkHttp ignores the interrupt in `execute()`, and
  `TransportFailures.classify` takes an `IOException`. OkHttp 5's fast-fallback connect reads it: a thread interrupted
  before or during connect gets a raw `InterruptedException` out of `execute()`, its flag cleared (probed, JDK 8u514
  and 21.0.13). At the head that throwable propagates unchanged (SD-23), so the sync caller gets it with the flag lost,
  against PIPE-59 and TRANSPORT-32 ("an interrupt caught while waiting MUST restore the flag"), and a Java caller cannot
  even name it in a `catch` around `@Throws(IOException) execute` (javac probe). Text by `b8cee26`. Fix: added (+5 lines
  in SD-30 with N3): the connect exception, its probe and the rule that the transport catches it and throws
  `TransportFailures.interrupted(e, call)`; a §10.3 row (a thread interrupted before `execute`, no pooled connection →
  `InterruptedIOException`, the flag set) with its §10.6 plant ("catch only `IOException` around `okCall.execute()`");
  the plant named in S5 commit 2; §8.3's interrupted-thread row widened (I3); §6.2.2 and SD-33 name OkHttp's connect;
  A.4's interrupt row names it (0 lines). Not filed as a sixth "filed before S1" issue: TRANSPORT-32 already requires
  it and #529's classification scope covers it; the §8.3 row carries the break.
- **I3 issue** (§8.3's #297 row; plan S5 commit 2). The plan's `!` for S5 commit 2 (round 6's text, `de25a2e`) cites
  §8.3 for a `SocketTimeoutException` on an interrupted thread now surfacing as `InterruptedIOException`; §8.3's row
  covered only failures "not an `InterruptedIOException`", which excludes `SocketTimeoutException`. Base: retryable
  `NetworkException`, flag set (probed); head (SD-29): the `SocketTimeoutException` itself, never retried. Row by
  `a406a72`. Fix: widened in place (0 lines) with I2's case: "one that is not an `InterruptedIOException`
  (`ClosedByInterruptException`), OkHttp's `SocketTimeoutException`, and the `InterruptedException` OkHttp's connect
  throws | retryable `IOException` (#297) for the first two; the third escaped `execute`'s `@Throws(IOException)` as
  itself, the flag cleared | `InterruptedIOException` (the `SocketTimeoutException` itself), the flag set, never
  retried (SD-29, SD-30)"; S5 commit 2's text names the third.
- **N1 nit** (issue ledger "Issues the design files before S1", the SD-59 bullet; plan §1.4's row; design A.4's SD-59
  row). Each listed the query-only, dot-segment and `<not a url>` sites of SD-59's mechanism but not the empty-host one
  it also fixes (CLAUDE.md: one mechanism per issue, every site in it). Text by `ebe17d1`. Fix: added the site (ledger
  +2 lines; plan and A.4 in place).
- **N2 nit** (SD-93). A reflow left a 195-character prose line. By `9e2627c`. Fix: rewrapped (+1 line).
- **N3 nit** (SD-30, SD-33, §6.2.2, §8.3's pipeline-interrupt row). "OkHttp ignores the interrupt while `execute()` waits
  for headers" holds over HTTP/1.1 only: over HTTP/2 the stream's wait throws `InterruptedIOException` at once, flag
  set (probed). No consumer result changes (both end in `InterruptedIOException`), so narrowed: "over HTTP/1.1" in each,
  the HTTP/2 probe in SD-30. Text by `b8cee26` and `8517a55`.
- **N4 nit** (§10.3's REDIR-14 contract row; cross-angle, testing). "The server records `/v2` … at `a204323` it recorded
  `/v1/../v2` … on the JDK transport": `RecordedRequest.url` re-normalises dot segments, so a test reading it passes on
  `a204323`'s JDK transport (probed). By `9e2627c`. Fix: narrowed in place: "as the request target
  (`RecordedRequest.target`; its `url` removes dot segments itself)".

## Suggestions (not applied)

- S1: a request URL `java.net.URI` rejects (`/v1/items|b`) through OkHttp: `a204323`'s Redirect returned every 3xx
  unfollowed (probed), the head follows a `Location` whose resolved text `URI` accepts. A behaviour change no consumer
  relies on; no §8.3 row.
- S2: PIPE-59's round-6 clause (an interrupted caller whose call deadline ends an uninterruptible `execute` first gets
  `DeadlineExceededException`): at `a204323` OkHttp's call timeout on an interrupted thread surfaced as
  `InterruptedIOException`. A race, flag kept; no row.
- S3 (testing): no §10.6 plant removes only SD-59's empty-host clause; the plant "accept every target `URL(base, ref)`
  takes" removes both clauses at once.
- Carried: the plan's S2 exit list omits SD-101's `ProxyOptions` and `ClientLogger` constructors; internal constructors
  are public in bytecode; §8.2 sends Java `readServerSentEvents` callers to `readServerSentEventsAsIterable`, which #422
  proposes deleting.

## Net line change (mine)

Design +9 (SD-93 +1, SD-30 +5, §6.2.2 +1, §10.3 +1, §10.6 +1; SD-33, §8.3 and A.4 rewritten in place); issue ledger
+2; spec ledger 0; plan 0 (cells edited in place).

## Unreached

- `:sdk-shrink-test:r8Run`: environment limit (Google's Maven host refused), not counted.

## Skills

`contract.md` item 3 ("the checked exceptions a Java caller must catch") framed I2, and item 4 (`refusal-regression`: run
each newly refused input on `$main`) found I1 and S1. Gaps, not filed (no GitHub writes this round): no rule says to
probe a transport's interrupt behaviour per phase and protocol (connect, HTTP/1.1 and HTTP/2 header waits), which I2
and N3 needed (`skills:` `enhancement`); no testing rule warns that `mockwebserver3`'s `RecordedRequest.url` normalises
the path, so a path assertion must read `target` (N4; `skills:` `enhancement`). Round 6's gap (probe a claimed
behaviour break through the member it names) and round 5's two still stand.
