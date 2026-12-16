# design-r5 — correctness-conformance

Documents: the design, both ledgers (`docs/superpowers/specs/2026-12-16-pipeline-plugins-*`), working tree over
`344b327`; commits landed during the round (`eb9c06e` … `3c6a727`), and every edit below was re-checked present after
them. Plan edited only where a design fix changed a fact it states. Skills: `java-sdk-reviewing-prs`
`references/correctness.md`, `references/conformance.md`; `java-sdk-verifying-changes`.

## Standards fetched

Under `/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r5/std/`, from raw.githubusercontent.com:
`rfc3986.txt` (libwww-perl/URI master) and `rfc9110.html` (httpwg/httpwg.github.io main, converted to text). Read:
RFC 3986 §3.3, §4.2, §5.2.2–§5.2.4, §5.4.1–§5.4.2, §6.2.2.3, Appendix D; RFC 9110 §4.2.3, §4.2.4, §10.2.2, §11.7.2.

## Probes (all against the `a204323` jars, `mockwebserver3` 5.0.0, OkHttp 5.0.0)

Under `…/probes/correctness-conformance-r5/redir/`:
- `Redir.java` (JDK 11.0.33, 21.0.13): `HttpPipelineBuilder(t).append(DefaultRedirectStep())`, base
  `/v1/items?page=1`, 302 then 200, recorded target per transport. `?page=2` → `/v1/?page=2` on both (RFC 3986 §5.4.1:
  `/v1/items?page=2`); `/v1/../v2/items` and absolute `B/v1/../v2/items` and `B/v1/%2e%2e/v2/items` and
  `//host/a/./b/../c` → as written on JDK, normalised on OkHttp; `../v2/items`, `./x/../y` → normalised on both;
  empty → 302 returned; userinfo `Location` → stripped, followed, no `Authorization`.
- `Res.java` (JDK 8u514, 11.0.33, 17.0.21, 21.0.13): `URL(base, ref)` and `URI.resolve` both give `/v1/?page=2` and keep
  `/v1/../v2`; `URI.resolve("")` → `/v1/`.
- `Pg.java` (JDK 11.0.33): `LinkHeaderPaginationStrategy.parse` + each transport: `<?page=2>` → `/v1/items?page=2`
  (paginator's own special case, PAGE-19 met); `</v1/../v2/items>` → as written on JDK, `/v2/items` on OkHttp.
- `P407.java` (JDK 11.0.33, 21.0.13): bare `java.net.http` CONNECT 407 → status 407, `body()` null,
  `Proxy-Authenticate` kept; `a204323` `JdkHttpTransport` → `NullPointerException: body(...) must not be null`; OkHttp
  BYO → `NetworkException: Failed to authenticate with proxy`; plain-proxy 407 → response on JDK; caller-set
  `Proxy-Authorization: Bearer planted`, direct: OkHttp origin received it, JDK origin did not.
- `UI2.java` (JDK 11.0.33): `http://u:planted@localhost/p` → neither transport sends userinfo or `Authorization`
  (§10.5's "no transport sends it").
- Tracker (`gh api search/issues`, `is:issue`): `query-only`, `RFC 2396`, `URI.resolve`, `dot segment`,
  `remove_dot_segments`, `REDIR-14`, `REDIR-12`, `resolveLocation`, `targetOrigin` → nothing on Redirect's resolution
  (#267 is path parameters, #332 a test gap, #20 closed). #338 has no REDIR-12/14 row.

## Matrix

Columns: (a) consumer result on real input; (b) the requirement text states what the design does; (c) agrees with the
standard; (d) agrees with the other texts stating it.

| Row | (a) | (b) | (c) | (d) |
|---|---|---|---|---|
| REDIR-14 relative `Location` (Q1 sweep) | query-only → another resource at `a204323`, kept by the design → **F1** | MUST "per RFC 3986" failed by `URI.resolve` and `URL(base, ref)` → F1 | RFC 3986 §5.2.2, §5.4.1 → F1 | §10.5 corpus said Redirect resolves by `URL(root, …)` (reconciled concurrently to SD-59's function) |
| REDIR-14 absolute `Location` with dot segments (Q1) | JDK sends `/v1/../v2`, OkHttp `/v2`: one resource by RFC 9110 §4.2.3 → stays as is, reason recorded (F1) | "used as-is" kept | RFC 9110 §10.2.2 resolves only relative refs; RFC 3986 §5.2.2 would remove → decided, documented | ok |
| REDIR-12 userinfo (Q2) | stripped, followed credential-free when untrusted (probed) | keep row | RFC 9110 §4.2.4 SHOULD (treat as error) departed, undocumented → **F4** | ok after fix |
| `SecretStripped.targetOrigin` format (round-4 S1) | diagnostic; §10.5 asserts no planted secret in any event payload; no wrong result → S1 kept, no text | — | — | — |
| SD-25 (6)/(7) vs CALL-9 | ok | CALL-9 named only the winner clearing the timer; corrected protocol has the arming leaf clear one armed after the race → **F3** | — | §10.9 row ok |
| SD-27 hooks live until next attempt vs CALL-7 | ok (a cancel during backoff fires a finished attempt's hook; reference hooks no-op there) | ok | — | ok |
| SD-26 scheduler rejection vs PIPE-58 | ok (cancel resumes through the driver) | ok (exception narrowed to executor rejection) | — | §6.2.2 ok |
| ASYNC-2 / PIPE-57 VM error | ok | ok | — | SD-23 ok |
| SD-33 vs PIPE-59 | interrupted sync caller + CALL `FailureHook` mapping `IOException` → hook's exception (call never cancelled) → **F2** | PIPE-59 "whatever a failure hook returns" not met by "fails the attempt" → F2 | — | SD-27 "seen by … a transport" ok after fix |
| SD-33 pre-interrupted caller | request sent, response discarded, `InterruptedIOException`; JDK sends then throws too → S2 | no requirement | — | — |
| TRANSPORT-30 caller-set `Proxy-Authorization` | OkHttp leak at `a204323` probed; fix matches JDK | ok | RFC 9110 §11.7.2 ("applies only to the next inbound proxy") ok | §1.4, §8.3, §10.5, SD-46 ok (§8.3 wording fixed concurrently) |
| JDK null-body 407 (SD-31) | `body()` null probed; 407 as a response ok; OkHttp `NetworkException` divergence stated and pinned | ok | ok | M18, §8.3, §10.3 ok |
| HTTP-9 / RETRY-6 | ok | ok (`IDEMPOTENT_METHODS` internal at `a204323`; Retry the only reader; Idempotency has its own set) | — | joint §2 bullet, RETRY-1, contradiction 1/26 ok |
| Ledger counts after round 4 | — | `grep -oE … | uniq -c` → 457: 171 keep, 167 amend, 117 delete, 2 move; HTTP 6/3, RETRY 11/27/7, REDIR 14/12/2 | — | ok, unchanged by my edits |
| OBS-11/OBS-16/OBS-44, RETRY-50/REDIR-29, CALL-13, CALL-18 hunks | ok | ok | — | ok |

## Findings

- **F1 issue — SD-59, REDIR-14 row, §6.8 `RedirectTest`.** Text: REDIR-14's amendment (`e03fd41`), the test row
  (`a406a72`). Redirect at `a204323` resolves `Location` by `URI.resolve`, which follows RFC 2396: `Location: ?page=2`
  on `/v1/items?page=1` reached the server as `/v1/?page=2` through both transports (JDK 11.0.33, 21.0.13), another
  resource, where REDIR-14 MUST resolve per RFC 3986 (§5.4.1: `/v1/items?page=2`); an absolute-path reference keeps its
  dot segments (JDK sends them, OkHttp removes them). The design rewrites Redirect, named no resolver and no such test
  input, and its corpus said Redirect resolves by `URL(root, …)`, which gives the same wrong path on JDK 8–21. Consumer:
  any caller whose server redirects with a query-only `Location`. Fix (added): SD-59 states one internal resolver shared
  with the paginator (`URL(base, ref)` but RFC 3986 §5.2.2/§5.2.4 for the two RFC 2396 cases), the probe, and Q1's
  decision (absolute `Location` used as written: RFC 9110 §10.2.2, §4.2.3); REDIR-14 gains the query-only and
  dot-segment sentence and a conformance clause; `RedirectTest` gains the inputs; §8.3 row; A.4 row; §10.6 plant; filed
  before S1 (SD-94, the issue ledger's list and closing block, the plan's §1.4 row and R1's plant list).
- **F2 issue — SD-33 (`8517a55`).** "fails the attempt with `InterruptedIOException`" never cancels the call, so a CALL
  `FailureHook` mapping every `IOException` replaces the interrupt for a sync caller interrupted while OkHttp (or any
  blocking transport) waits — PIPE-59 MUST "whatever a failure hook returns"; SD-22 protects only a cancelled call; no
  test row held that path. Fix (reworded, +2 lines): the check also covers `execute` throwing `InterruptedIOException`
  on an interrupted thread and cancels the call as that thread's interrupt (SD-27: delivers it nothing, flag kept);
  `EngineTest`'s SD-33 row adds the mapping `FailureHook`; §10.6 adds the plant "fail the attempt without cancelling";
  the plan's S4 commit 8 says three plants.
- **F3 nit — CALL-9 (`1470cb9`).** "reach its call only through state the winner of the completion race clears" did not
  state SD-25 (7)'s corrected rule (a timer armed after the race was decided is cleared by the leaf that armed it).
  Reworded, 0 lines.
- **F4 issue — REDIR-12 (keep row, `0b54a2c`).** Strip-and-follow departs from RFC 9110 §4.2.4's SHOULD, undocumented
  (conformance step 3). Decided: kept (the hop is judged by SD-40's origin and sent credential-free when untrusted, so it
  gets what the `Location` without userinfo gets); stated in SD-59, REDIR-12's row and the `Redirect` KDoc, A.4 row.
- **S1 suggestion (round 4's, settled).** `SecretStripped.targetOrigin` format: no consumer gets a wrong result; no text.
- **S2 suggestion.** A sync caller interrupted before `send` has its request sent and the response discarded (SD-33; the
  JDK client also sends then throws); checking the flag before send would avoid the send. No requirement asks; not added.

Net lines: design +17 (SD-59 +11, SD-33 +2, `EngineTest` +1, §8.3 +1, A.4 +1, §10.6 +1); spec ledger 0; issue ledger
+3; plan +1 (and two in-line edits).

## Collisions

Another reviewer concurrently rewrote §10.5's corpus sentence ("as the paginator resolves a link (Redirect's
`URI.resolve` …)") and then reconciled it to "the one function Redirect and the paginator resolve a link with (SD-59)",
matching F1. The §8.3 `Proxy-Authorization` row I meant to fix was already fixed by another reviewer.

## Unreached

- The SD-25–SD-27 interleavings themselves (concurrency angle's model); I checked only that the requirement texts state
  the corrected protocol.
- OkHttp's new `Proxy-Authorization` network interceptor not re-probed by me (M17's probe, other angles); I probed only
  the `a204323` defect it fixes.
- `Redir.java` not run on JDK 8 or 17 (JDK transport needs 11; `URL`/`URI` resolution itself was run on all four).

## Decisions marked "needs maintainer confirmation"

None added.

## Skill feedback

`conformance.md` step 4 (read the cited section whole, probe each spelling) found F1 through REDIR-14's "per RFC 3986";
`wire-rule-through-every-library` (`.` and `..` segments) found the transport split. Neither skill says to sweep a
rewritten mechanism's library calls (`URI.resolve`) for RFC-version differences (RFC 2396 vs 3986); not filed (no
GitHub writes).
