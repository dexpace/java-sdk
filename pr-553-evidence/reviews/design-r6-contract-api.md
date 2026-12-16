# design-r6 — contract-api

Documents: the design, both ledgers and the plan's API steps, at `5290649` plus the working tree (other reviewers editing
concurrently; every edit re-read first). Round 5's diff `344b327..5290649` read in full for all four documents
(`probes/contract-api-r6/{design,ledgers,plan}.diff`), with §8 whole, SD-23, SD-29–SD-33, SD-46, SD-59, SD-93, §6.3 and
the plan's §2.2, §2.3, §3 S2/S5/S9 and §5 as the text living with the contract-relevant hunks. Skills loaded:
`java-sdk-reviewing-prs` contract / developer-experience / consistency, `java-sdk-changing-the-public-api`
(api-lessons), `java-sdk-checking-style`.

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r6/`)

- `blocks.py` (round 4's) over `design-344.md` → `design-529.md` → `design-now.md`: no code block changed in round 5 or
  since. So no signature block to compile anew; the round-4 probe project, copied to `proj/` without build outputs and
  rebuilt here (`./gradlew --offline :javause:compileJava :kuse:compileKotlin apiCheck`, Kotlin 2.4.0, explicit API
  strict, `allWarningsAsErrors`, `NO_COMPATIBILITY`, JVM 1.8, the Java 8 caller sources on a JDK 8 toolchain) → exit 0
  (`proj-build.log`: only `-Xlint` try warnings in the Java sources).
- `tokens6.py`: every identifier in a backtick span on an added line of round 5's diff is declared at `a204323`, in a §6
  block or the probe sources, or is a test, internal, JDK, OkHttp, Lincheck or command name; round 5 names no new
  public declaration.
- `Res.java` (JDK 11.0.33): `URI("https://h/v1/items?page=1").resolve("?page=2")` and `URL(base, "?page=2")` both give
  `/v1/?page=2`; both keep `/v1/../v2` as written; `../../../x` → `/../../x` under both. §8.3's new row's "Before" holds
  for Redirect (`URI.resolve`) and the paginator (`URL(base, ref)` after its query-only special case,
  `LinkHeaderPaginationStrategy.kt:86–92` at `a204323`).
- `repo/` (a `--shared` clone at `a204323`), scratch
  `sdk-transport-okhttp/src/test/kotlin/org/dexpace/sdk/transport/okhttp/probe/DirectInterruptProbeTest.kt`: a direct
  `OkHttpTransport.builder().build().execute(request)`, the caller interrupted 300 ms into a 1.5 s `headersDelay` →
  `PROBE result=200 after=1643ms flag=true` (`direct-interrupt.log`, JDK 8 `test` task).
- `git grep` at `a204323`: `DefaultRedirectStep.kt:284` removes `Proxy-Authorization` (with `Cookie`) on a cross-origin
  hop; `OkHttpTransport.kt:142–147` `classifyExecuteFailure` maps every failure but a non-socket-timeout
  `InterruptedIOException` on an interrupted thread to `NetworkException`; `DefaultRetryStep.kt:415` and
  `RetryRecovery.kt:357` restore the flag and throw `InterruptedIOException` on an interrupted sleep.

## Matrix

C compiles / Java 8 caller; B §8.2 (signatures); H §8.3 (behaviour); P plan API steps (`apiDump`, Breaking assembly);
N names and consistency across the four documents.

| Row | C | B | H | P | N |
|---|---|---|---|---|---|
| §6 signature blocks | no block changed in round 5 (`blocks.py`); round-4 probe rebuilt, Java 8 caller compiles, `apiCheck` passes | — | — | — | — |
| API names in round-5 prose | `tokens6.py`: none new; the link resolver is internal | ok: no §8.2 row needed | — | — | ok |
| Shared link resolver (SD-59, REDIR-14, PAGE-19) | — | none (internal) | ok: row present, "Before" probed (`Res.java`); `../../../x` also changes on the JDK transport (S5 below) | — | REDIR-14 ledger row and §6.8's `RedirectTest` agree |
| `Proxy-Authorization` tunnel-only (SD-31, TRANSPORT-30, §1.4) | — | none | row present and right; FIXED I1 (`trustOrigin` row) | S5 commit 4's interceptor text and plant name match §10.6 | TRANSPORT-30, §1.4, §10.3, §10.5 agree |
| Nested-call cascade (SD-27, SD-45, CALL-7) | — | none | covered by the nested-pipeline row ("the outer call's … cancellation") | — | ok |
| Every blocking region's interrupt check (SD-33) | — | none | backoff: base already threw `InterruptedIOException` with the flag kept (no row); OkHttp row FIXED N1 | FIXED I2 | §6.2.2, PIPE-59, A.4 agree after N1 |
| 407 handling (SD-31, M17, M18) | — | none | in-tunnel 407 and `CONNECT` 407 rows hold; the JDK client's one native re-send is unchanged from base | — | ok |
| Async allocation excess (SD-6, M23) | — | none | not a behaviour; no row | — | ok |
| SD-21/SD-55 bound call gives up at the parent's attempt deadline | — | none | new API (side calls, nested pipelines); the nested row covers the deadline | — | RETRY-46 ledger row agrees |
| #249 to a closing comment | — | — | its row (runtime `Retryable`) unchanged | closing block and §6 after-merge list agree | ok |
| Plan §2.3 *Breaking* and SD-93 | — | — | reads §8.3 as amended | ok: dump diff by class, `@Throws` grep, §8.3; checked against §8.2 | ok |
| Plan §5 step 2, S2 exit, S9 exit, join snippet | — | ok against §8.1/§8.2 as they stand (jvm-default bridges read by class are not lost) | — | ok (S6 below) | ok |
| Round 5 suggestions S1, S2 | — | — | decided below | — | — |
| Round 5 Q1 (gateway reading `Proxy-Authorization`) | — | — | resolved by round 5's SD-31 change (`1c4d19f`): a direct route keeps it; §8.3 names who still loses it | — | — |
| `:sdk-shrink-test:r8Run` | unreached: environment limit (Google's Maven host refused), not counted | | | | |

## Findings

- **I1 issue** (§8.3, the `trustOrigin` row). It read "cookies stripped cross-origin | kept". SD-46 moves REDIR-9's
  cross-origin strip of `Cookie` and `Proxy-Authorization` to the secret check, "a behaviour change listed under
  Breaking"; until round 5 a kept `Proxy-Authorization` reached no origin on either transport, but round 5's SD-31 keeps
  it on a route without an HTTP proxy, so through OkHttp a `trustOrigin` host now receives the caller's
  `Proxy-Authorization` where `a204323` stripped it (`DefaultRedirectStep.kt:284`), as §10.5's `trustOrigin` row says.
  The Breaking section, derived from §8.3 (SD-93), would not tell a consumer whose proxy credential this is. Row added by
  `e70d378`, made incomplete by `67ad89c`. Fix: reworded in place (0 lines): "`Cookie` and `Proxy-Authorization`
  stripped cross-origin | kept (SD-46), so a caller-set `Proxy-Authorization` reaches such a host through OkHttp on a
  route without an HTTP proxy (SD-31)".
- **I2 issue** (plan §3 S5, commit 2's "What it touches"). It said the old `execute(Request)`, now run through
  `execute(request, call)`, gives "a sync caller interrupted while waiting for headers … `InterruptedIOException` where
  it got the response", and named that as the commit's `!`. SD-33 puts that check in the pipeline alone (it rejects a
  check in each transport), SD-30's transport does not read the flag on return, and `Call.NONE` arms no watchdog; at
  `a204323` the same direct call returned the 200 at 1,643 ms with the flag set (probe above), and nothing at the head
  changes that path. A builder following the sentence writes a test that fails, or moves the check into the transport.
  The commit's real break through that path is #297's classification (§8.3's `ClosedByInterruptException` row; a
  `SocketTimeoutException` on an interrupted thread likewise). Added by `d91b5c1` (plan rounds 1 and 2 passed it). Fix:
  reworded (0 lines): the `!` now rests on #297's change, and the cell says a response arriving after the interrupt
  still reaches that direct caller (SD-33).
- **N1 nit** (§8.3's OkHttp interrupt row; SD-30's sentence the `OkHttpTransport` KDoc copies). Both said the
  interrupt ends the call when `execute()` returns without saying the pipeline makes that check, the wording I2's
  sentence grew from; a direct caller reading the Breaking entry or the KDoc would expect `InterruptedIOException`.
  Added by `8517a55`. Fix: narrowed (0 lines): "A pipeline's sync caller …; a direct `transport.execute(request)` still
  returns it, since the pipeline makes the check", and in SD-30 "where the pipeline's check (SD-33) closes the response
  and fails the attempt (a direct `execute(request)` returns the response)".

## Round 5's suggestions, decided

- **S1** (a `VirtualMachineError` from user code thrown out of `sendAsync` on a direct executor): no §8.3 row. At
  `a204323` the async pipeline already threw it out of the call unless `DefaultAsyncInstrumentationStep` was installed,
  whose swallowing is #285's defect (the ledger's re-probed #285 row); the head's rule is SD-23's and ASYNC-2's, and no
  consumer handles an `Error` as a result, so no consumer gets a wrong result without the row.
- **S2** (`HttpTransport.execute`'s KDoc describing SD-33's check): not as KDoc text. I2 shows a reader taking the
  pipeline's check for the transport's, so the fact went where that reader meets it: §8.3 (the Breaking source) and
  SD-30 (the KDoc it mandates), as N1. A transport author needs nothing from it.

## Suggestions (not applied)

- S3: §8.3's resolver row could name `../../../x` (→ `/../../x` on the JDK transport at `a204323`, `/x` at the head);
  "resolved by RFC 3986 §5.2.2" already covers it.
- S4: the plan's S2 exit list "(`$DefaultImpls`, `util`, `generics`, the builders, the data classes, `fold`)" omits
  SD-101's `ProxyOptions` and `ClientLogger(KClass…)` constructors; "§8.2's S2 rows" (SD-74, SD-99–SD-101) includes
  them, so a builder reads it right.
- Carried: internal constructors are public in bytecode (Java can `new` them); §8.2 sends Java `readServerSentEvents`
  callers to `readServerSentEventsAsIterable`, which #422 proposes deleting.

## Net line change (mine)

Design 0 (two §8.3 rows edited in place; SD-30's four lines rewrapped to four); issue ledger 0; spec ledger 0; plan 0
(one cell).

## Unreached

- `:sdk-shrink-test:r8Run`: environment limit (Google's Maven host refused), not counted.

## Skills

The contract rules routed the work: `contract.md` item 4 (run the input on `$main`) found I2, and
`behaviour-break-needs-bang` framed the `!`. A gap, not filed (no GitHub writes this round): no rule says to probe a
claimed behaviour break through the member the claim names; I2's break lived in the pipeline while the text put it on
the transport (`skills:` `enhancement`). Round 5's two gaps (`dependency-scope-follows-the-abi` reads only the POM, not
Gradle module metadata; the `$default` grep's false positive on a private constructor) still stand.
