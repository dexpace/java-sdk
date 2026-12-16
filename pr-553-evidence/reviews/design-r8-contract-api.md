# design-r8 — contract-api

Documents: the design, both ledgers and the plan's API steps, at `4ade8be` plus the working tree (other reviewers
editing concurrently; my edits were committed by the running review in `f49a0a1`). Round 7's diff `d32af9c..4ade8be`
read in full for all four documents (`probes/contract-api-r8/{design,ledgers,plan}.diff`), with §8 whole, SD-26, SD-27,
SD-29, SD-30, SD-33, SD-59 whole, §6.2.2, §6.3, §6.14 and the plan's S4 commits 8/9/14, S5 commit 2, R1, P1 as the
text living with the contract-relevant hunks. Skills loaded: `java-sdk-reviewing-prs` contract, developer-experience,
consistency; `java-sdk-changing-the-public-api` (+ api-lessons); `java-sdk-checking-style`.

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r8/`)

- `blocks.py` (round 4's) over `design-d32.md` → `design-4ad.md` → `design-now.md`, the plan and both ledgers at the
  same revisions: no code block changed in round 7 or since. `git diff 4ade8be -- docs/superpowers | grep '^+' | grep
  -c '```'` → 0 at the end of this round.
- `proj/` (round 7's project, copied without build outputs) with two added callers of SD-30's new rule:
  `kuse/.../KUseR8.kt` (a Kotlin transport catching `InterruptedException` around a native call declaring only
  `IOException` and throwing `TransportFailures.interrupted(e, call)`) and `javause/.../JavaUseR8.java` (a Java 8
  third-party transport of the same shape, and the JDK `get()` shape). `./gradlew --offline :javause:compileJava
  :kuse:compileKotlin apiCheck` → `EXIT=0` (`proj-build.log`); `javap -v` → major 52 for `JavaUseR8`,
  `KotlinOkLikeTransport` and `TransportFailures`. Planting `catch (InterruptedException e)` in the Java transport →
  javac "exception java.lang.InterruptedException is never thrown in body of corresponding try statement" (a Java
  transport over OkHttp reaches it only by `catch (Exception e)` and `instanceof`; `OkHttpTransport` is Kotlin, so SD-30's
  rule is buildable as written).
- `tokens8.py` (round 7's `tokens7.py` over round 7's diff): every identifier in a backtick span on an added line is
  declared at `a204323`, in a §6 block or the probe sources, or is a test, internal, JDK, OkHttp or command name: no new
  public name.
- `base/R8Probe.java`, `a204323` jars (`probes/repo-base`), `DefaultRedirectStep` over each transport and
  `LinkHeaderPaginationStrategy.parse` then the transport, `mockwebserver3`, `RecordedRequest.target`; JDK 11.0.33 and
  21.0.13 alike but for the JDK's exception message (`out-11.txt`, `out-21.txt`):
  - `Location: ////h/p` → followed to the base's origin, target `//h/p`, both transports; `<////h/p>` → `next.url`
    `http://localhost:P////h/p`, sent there, target `////h/p`, both transports.
  - `Location: //?page=2` on `/v1/items?page=1` → followed to `/v1/?page=2`, both; `<//?page=2>` → OkHttp
    `NetworkException: v1`, JDK `IllegalArgumentException: unsupported URI http:/v1/items?page=2`.
  - `///h/p`, `//`: as §8.3 and SD-59 already state (Redirect `/h/p`; `//` returned 302; paginator OkHttp host `h`/`v1`,
    JDK `IllegalArgumentException`).
  - `http://localhost:0/p2`, Redirect and paginator → OkHttp `IllegalArgumentException: Invalid URL port: "0"`; JDK
    `NetworkException` (connection refused). (The correctness angle's `Redir7` reported the same in round 7.)
- `a204323`'s `UrlRedactor.redactUrlValue` read: a value `URL` refuses keeps its text before `?`/`#` and redacts the rest,
  so `/a b?api_key=SECRET` → `/a b?***` (REDIR-28's amended text holds for those inputs).
- `curl https://dl.google.com/...` → proxy 403 (`r8Run`'s environment limit still holds).

## Matrix

C compiles / Java 8 caller; B §8.2 (signatures); H §8.3 (behaviour); P plan API steps (`!`, plants, Breaking assembly);
N names and consistency across the four documents.

| Row | C | B | H | P | N |
|---|---|---|---|---|---|
| §6 signature blocks | none changed in round 7 (`blocks.py`); probe rebuilt, exit 0 | — | — | — | — |
| API names in round-7 prose | `tokens8.py`: none new | none needed | — | — | ok |
| OkHttp connect `InterruptedException` → `TransportFailures.interrupted` (SD-30) | Kotlin and Java 8 callers compile; Java needs `instanceof` (javac probe) | none (no `@Throws` moves; `interrupted` already in §6.3) | row holds (round 7 I2/I3) | S5 commit 2 `!` text and plant agree | SD-29, SD-30, §6.2.2, §10.3, §10.6, A.4 agree |
| HTTP/1.1-only header wait (SD-30, SD-33) | — | none | row holds; HTTP/2 at `a204323` already threw `InterruptedIOException`, no break | — | SD-30, SD-33, §6.2.2, §8.3 agree; A.4's gap row says "OkHttp's `execute()`" unqualified (suggestion S1) |
| Empty-authority refusal (`////h/p`, SD-59) | — | none | FIXED I1 | R1/P1 plants unaffected | issue ledger, plan §1.4 and A.4 state the class ("a link to an empty host … followed"), true for `////h/p` |
| Host refusal (`my_host`, `ıbm.example`, `ex%61mple.com`) | — | none | row present; Before probed (round 7 `Redir7`/`Pg7`) | R1/P1 fifth plant | REDIR-18, PAGE-19, A.4, issue ledger agree |
| Port refusal (outside 1–65535) | — | none | FIXED N1 (port 0's Before) | sixth plant | FIXED N2 (SD-59's rationale) |
| Redacted malformed-`Location` record (REDIR-28) | — | none (`redactUrlValue` already public) | row holds (security r7's `RedirLog`; `redactUrlValue` read) | R1 plant | REDIR-28, contradiction 27, SD-91's skill edit agree (`design-rules.md` line 344 names the carve-out) |
| Bound-call interrupt rule (SD-26, SD-27, PIPE-59) | — | none (internal) | new API only; the nested-pipeline row (SD-45) covers the outer call; a caller's own interrupt still ends a nested pipeline with `InterruptedIOException` | S4 commits 9/14 rows | PIPE-59, §10.9, §6.2 rows agree |
| `HttpTransport` capability member (assignment's conditional) | not added this round: `git diff 4ade8be` adds no code block and no `HttpTransport` member (checked at the end of the round) | — | — | — | — |
| Other angles' concurrent edits (SD-45's nested `onAbort` hook, SD-59's raw record as a leak issue) | — | none | new API / bookkeeping, no §8.3 row needed | — | ok |
| `:sdk-shrink-test:r8Run` | unreached: environment limit (Google's Maven host refused, 403), not counted | | | | |

## Findings

- **I1 issue** (§8.3, the empty-host row). Round 7 (`0e77840`) made SD-59 refuse `////h/p` (an empty authority), but
  the row's Before said Redirect followed the target "to the same origin as `/h/p`" and the paginator sent it "through
  OkHttp to the host its path names … and failed with `IllegalArgumentException` through the JDK transport". At
  `a204323`, `////h/p` worked on both transports: Redirect followed it to the base's origin (`//h/p`) and the paginator
  sent `////h/p` to the base's origin (probed above). The Breaking section, derived from §8.3 (SD-93), would misstate
  the one empty-host input that worked everywhere (`refusal-regression`). Row text by `1ad9c85`. Fix (in place, 0
  lines): examples `///h/p`, `////h/p`; Before "Redirect followed it to its base's origin, path `/h/p` or `//h/p`; the
  paginator sent `////h/p` there as written, and the others through OkHttp to the host their path names …, failing
  with `IllegalArgumentException` through the JDK transport". `//?page=2` falls under the same class and wording.
- **N1 nit** (§8.3, the host/port row). "A port outside 1–65535" includes 0, but the Before named only port 65536; port 0
  at `a204323` gave OkHttp's `IllegalArgumentException` and the JDK transport's `NetworkException` (connection refused),
  the reverse of the row's default reading. Row by `7d8b20d`. Fix (in place, 0 lines): "; for port 0,
  `IllegalArgumentException` through OkHttp and a `NetworkException` (connection refused) through the JDK transport".
- **N2 nit** (SD-59). "the rest would end the call with `IllegalArgumentException`, … neither transport such a port" is
  false for port 0 through the JDK client, which dials it and fails with a refused connection. Text by `7d8b20d`. Fix
  (narrowed, +1 line): "the rest would end the call with an exception, … neither transport reaching such a port", and
  the `a204323` sentence gains "and one to port 0 with OkHttp's and a refused connection through the JDK transport".

## Suggestions (not applied)

- S1: A.4's gap row "A sync caller's interrupt reaching nothing inside OkHttp's `execute()`" is unqualified where SD-30,
  SD-33, §6.2.2 and §8.3 now say "over HTTP/1.1"; it names its sections, where the precise claim lives.
- S2 (testing): the §10.3 row "a thread interrupted before `execute`" reaches OkHttp's connect only while
  `TransportFailures.checkBeforeSend` does not read the thread's flag, which TRANSPORT-32 does not say; a builder making
  it read the flag would see the row's §10.6 plant survive, so the plant list catches it.
- S3 (testing): `RedirectTest` lists `http://<host>:65536/` but no port-0 target; the sixth plant ("drop the port
  clause") is held by 65536 alone.
- Carried from round 7: the plan's S2 exit list omits SD-101's `ProxyOptions` and `ClientLogger` constructors;
  internal constructors are public in bytecode; §8.2 sends Java `readServerSentEvents` callers to
  `readServerSentEventsAsIterable`, which #422 proposes deleting.

## Could not fix

Nothing.

## Net line change (mine)

Design +1 (SD-59 +1; two §8.3 rows rewritten in place); issue ledger 0; spec ledger 0; plan 0.

## Unreached

- `:sdk-shrink-test:r8Run`: environment limit (`dl.google.com` refused by the proxy, 403), not counted.

## Skills

`contract.md` item 4 (`refusal-regression`: run each newly refused input on `$main`) found I1 and N1 again; item 3
framed the Java 8 caller of `TransportFailures.interrupted`. Neither was wrong. Round 7's gaps (no rule to probe a
transport's interrupt behaviour per phase and protocol; no testing rule that `RecordedRequest.url` normalises the path)
still stand, not filed (no GitHub writes this round).
