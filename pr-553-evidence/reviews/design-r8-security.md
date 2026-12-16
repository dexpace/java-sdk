# design-r8 — security angle (design, ledgers, the plan's security steps)

Fresh reader. Round start `4ade8be`; the coordinator's `f49a0a1`, `cd1633c`, `f05240d` and `b77e035` landed while I
worked and swept my edits in (each re-checked present with `git grep -F … HEAD`; the S5 exit edit is still in the
working tree). Loaded: `CLAUDE.md`; `robustness.md` (items 1–6, `new-route-open-bugs`, `boundary-guard-read-whole`);
`java-sdk-designing-code` (SKILL.md, `credentials-stay-with-the-seed-origin`, `secrets-leave-only-through-a-redactor`,
`redactor-masks-what-it-cannot-parse`, `interrupt-or-timeout-by-flag`, `redirect-safety-at-the-choke-point`). Read: the
whole `d32af9c..4ade8be` diff of the four documents (design 40 hunks, ledgers, plan word diff), deep for SD-59, SD-26,
SD-27, SD-30, SD-33, SD-92, SD-94, §6.8's Redirect row, §6.10, §8.3, §10.5, §10.6, REDIR-14/18/28, PAGE-19, PIPE-59,
contradiction 27, plan §1.3/§1.4, R1, P1, S5 commit 2; SD-40, SD-41, SD-44, SD-45, SD-59 whole after round 7's last
change to what feeds SD-40 (`d0ce45e`, the `java.net.URI` host refusal).

## Probes (`probes/security-r7/r8/`; `a204323` jars, OkHttp 5.0.0, `env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS`)

- `Corpus8.java` (8u514, 11.0.33, 17.0.21, 21.0.13): SD-59 exactly as written at `4ade8be` (unchanged in SD-59's rule
  through `b77e035`; `f49a0a1` changed only the port-0 evidence): the function (`URL(base, ref)`; RFC 3986 §5.2.2 where
  they differ: empty-path authority-less reference keeps the base path, a `////` reference keeps the empty authority,
  any other relative one has its dot segments removed and is recomposed per §5.3; absolute as written, both readings)
  and the three refusal clauses (`URI` rejects the text with userinfo in it; `URL(base, ref)` refuses it; once SD-41's
  strip removed the userinfo, `URI` reads no host or a port outside 1–65535), for Redirect (always strips) and the
  paginator (strips when the resolved URL's origin differs or is none). Inputs: round 6/7's generated corpus (G, H, N, R
  rows), RFC 3986 §5.4's 42 examples, round 7's malformed spellings, and 50 new ones for this round's clauses
  (`my_host`, `ıbm`, `ex%61mple`, ports 0/65536/99999999999/`+443`/`0443`/empty, `-a.`, `a-.`, `a..`, `1.2.3`, `127.1`,
  `0x7f…`, `2130706433`, zone ids, a 63- and a 64-character label, `////h/../p`, whitespace-prefixed `////h/p`, …)
  against 9 roots (round 7's 8 plus `https://ibm.example/`), with and without a secret-bearing suffix: **34,304 rows per
  JDK**. Each followed hop is compared with OkHttp (`Request.Builder().url(toExternalForm())`, as `RequestAdapter` does)
  and the JDK transport (`URL.toURI()`, host required, port 0–65535 as `InetSocketAddress` takes it). Result, identical
  on all four JDKs: **trusted but a transport connects elsewhere = 0; userinfo either transport reads on the wire = 0;
  followed rows the JDK transport refuses = 0; followed rows OkHttp refuses = 1,826, every one `Invalid URL host` for
  an IPv6 zone id or the 64-character label (the two SD-59 names), the message quoting the host alone; raw `Location`
  values through SD-70's `redactUrlValue` model leaking a token = 0; followed URLs through the `redact` model (Logging's
  `url.full`, `RedirectFollowed.to`) leaking = 0; redacted text naming another host than OkHttp reaches = 0.** Followed
  set 13,866 on every JDK (9,258 trusted); JDK 21 moves 3,160 rows from `URI`- to `URL`-refused only. Variants:
  `-Dtrim=true` (the `////` and empty-path tests after `URL`'s own whitespace trim) and `-Dcheck=sent` (clause 3 on the
  URL the paginator sends, a same-origin link keeping its userinfo): every count above the same but 144 whitespace-
  prefixed `////h/p` rows moving from followed-to-the-base-host to refused under trim (both safe). §5.4: the function
  misses only `g:h` (unknown scheme, not followed), as SD-59 says.
- Plants through the same corpus (JDK 8 and 21; the host-by-`URL` one on 11 and 17 too): drop the no-host clause →
  `///h/p`, `////h/p`, `//`, `my_host` followed, OkHttp reaching `h`/`v1`, 172 userinfo-on-wire rows (no-authority
  URLs), 1,256 redacted-host mismatches; test the host by `URL.host` → `my_host`, `ıbm…` followed, JDK refuses 3,712
  followed rows, a = 0; drop the port clause → port 65536 followed; drop the `URI` clause → only userinfo-bearing rows
  change (clause 3's parse catches the rest), a = 0; drop the `////` rule → `////h/p` followed to the base host,
  trusted, a = 0. So the §10.6 plants' named rows (`///h/p`, `my_host`, port 65536) do flip, as §10.6 states; and a
  host-refusal rule narrowed to an empty host (the transport left to fail or follow the rest) keeps (A) and (B) at 0 on
  all four JDKs, should the rule be changed that way.
- **Re-run on SD-59 as it stands at the end of the round** (the correctness angle's change, in the working tree after
  `0628735`): clause 3 now refuses an empty `URL.host` or a `URL.port` outside 1–65535, and a fourth asks the
  transport's `canSend` (TRANSPORT-38: OkHttp's `toHttpUrlOrNull()` non-null; the JDK's `URI` adaptation with a host
  and a port of at most 65535), Redirect always, the paginator only when its `Sender` is a pipeline. `Corpus8
  -Dplant=cap -Dtransport=ok|jdk|none`, 34,304 rows × 3 transports × 4 JDKs: **trusted but a transport connects
  elsewhere = 0, userinfo on the wire = 0, log leaks = 0, event leaks = 0, redacted-host mismatches = 0 in every run**;
  over OkHttp 15,096 followed (8,400 trusted), none OkHttp refuses (`ıbm…`, `bücher…` followed and untrusted, as §10.5's
  updated lookalike row says; `my_host`, `ex%61mple.com`, `+443` followed, SD-40 reading the host OkHttp reaches or
  judging the spelling a distinct origin); over the JDK transport the same 13,866/9,258 as the previous rule; over a
  lambda `Sender`, not asked, 17,290 followed, still 0 on every security count. SD-59's "a percent-encoded or non-ASCII
  spelling … can only lose a credential by it" holds: a percent-encoded host is trusted only against the same spelling,
  which OkHttp decodes alike for root and hop.
- `Port0.java` (JDK 11.0.33, 21.0.13): port 0 → JDK client `ConnectException`, OkHttp `Invalid URL port: "0"`; port
  65536 → `IllegalArgumentException` through both (the SD-59/§8.3 port-0 wording `f49a0a1` corrected concurrently).
- `RedirLog` (`a204323` `DefaultRedirectStep` over OkHttp, JDK 11.0.33, re-run): `Location: /a b?api_key=S3CR3T` →
  `WARN … location.raw="/a b?api_key=S3CR3T"`, the 302 returned (`r8/redirlog-jdk11.txt`).
- `M16.java` (`a204323` `JdkHttpTransport` over a BYO client, JDK 11.0.33): `https://localhost:1/search?q=a
  b&api_key=planted` → `URISyntaxException: … https://localhost:1/search?q=a b&api_key=planted`; `https://ıbm.example/
  x?api_key=planted` → `IllegalArgumentException: unsupported URI https://ıbm.example/x?api_key=planted`.
- `gh api` (2026-12-16): `search/issues` for `"unsupported URI"`, `URISyntaxException`, `"location.raw"`, `malformed
  redirect log`, `exception message URL secret` → only #256 (the checked `URISyntaxException`, no word on the key in
  the message), #231, #329, #482 (lists #256 only), #245, #218, #467, #524; none on either leak.
  `private-vulnerability-reporting` → `{"enabled":false}`; `releases` → 0; PR #553 open draft; no issue created since
  2026-12-16.

## Matrix

Columns: (A) a credential reaches an origin not meant for it; (B) a secret logged, emitted or in a message; (C)
normative text consistent across design, ledgers and plan; (D) tested by a plant that can fail.

| Component | A | B | C | D |
|---|---|---|---|---|
| SD-59 refusal: no `URI` host, port outside 1–65535 (assignment 1), then the `canSend` rule that replaced it | 34,304 rows × 4 JDKs, both callers, both readings: 0 under both rules, each transport and a lambda `Sender`; under the first, JDK refuses no followed row and OkHttp only the two named host classes; under `canSend`, the asked transport refuses none | 0 (logs, events, OkHttp's messages quote a host) | SD-59, §6.8, §6.10, §8.3, §10.5's lookalike row, §10.6, TRANSPORT-38, REDIR-18, PAGE-19, plan R1/P1 agree at the end; port-0 evidence fixed by `f49a0a1` (not mine) | the clauses' plants flip their named rows (probed for empty host, port, `URI`, `URL.host`, `////`) |
| SD-59 `////` empty authority (assignment 2) | refused on 4 JDKs; dropped, it reaches the base host only | 0 | ok | resolution plant 1 also fails the `////h/p` row (round 7) |
| Redacted record of an unresolvable `Location` (assignment 3) | n/a | model 0 leaks over every raw value | **F1** §6.8's row no longer gave `/a b`, `///h/p` a `SECRET` → fixed; **F2** the leak is missing from the filed-leak list → fixed | §10.6 plant names `/a b`, `///h/p`, which now carry `SECRET` |
| OkHttp's raw `InterruptedException` (assignment 4; SD-30, SD-29) | n/a | converted by `TransportFailures.interrupted`, a message naming no URL; OkHttp's `poll` exception has none | SD-30, §8.3, §10.3, §10.6, plan S5 commit 2 agree | §10.6 plant on the contract row |
| Cascade fixes (assignment 5; SD-21, SD-26, SD-27, SD-33, SD-45) | trust fixed at a bound call's start (SD-45, SD-52) unchanged; the abort carries its kind; nothing new sends | n/a | SD-26/27/33, CALL-6, PIPE-59 agree (concurrency angle's wording) | the yield loops are bounded by the `onAbort` contract "neither block nor interrupt" (SD-27, its KDoc); no server input reaches them |
| Leak channel and fix route (SD-92, SD-94, plan §1.3/§1.4, ledger, closing block) | n/a | **F2**: two live leaks the design records (M16; SD-59's raw record) were outside the list | fixed in all four documents | n/a |
| SD-40/41/44 read whole after `d0ce45e` (`boundary-guard-read-whole`) | per-call trusted set: no order of askers to tabulate; corpus (A) = 0 on every route Redirect and the paginator take | ok | ok | ok |
| Round 7's unreached cells | none | none | none | none |

## Findings and fixes

- **nit F1 — §6.8, Redirect row (`RedirectTest`).** The clause "each of these, `?api_key=SECRET` appended, … its WARN
  record holding no `SECRET`" sat, after `7d8b20d`, inside the `my_host`/`:65536` parenthetical, so it covered those two
  rows only; §10.6's plant "Redirect logs an unresolvable `Location` redacted" names the `/a b` and `///h/p` rows as the
  ones that fail, and REDIR-28's conformance names `/a b?api_key=SECRET` and `///h/p?api_key=SECRET`. Narrowed in place:
  "…`:65536/` (no host …, a port outside 1–65535), each from `http://h:x/p` on, `?api_key=SECRET` appended, …" (the
  missing and empty `Location` rows stay without it: an empty one plus the suffix is a valid query-only reference).
  Design 0 lines. The correctness angle's later rewrite of the row for `canSend` kept the clause, now covering the
  `my_host` row through a refusing transport too (re-read at the end).
- **issue F2 — SD-92, SD-94; plan §1.3, §1.4, S5 exit; issue ledger "Issues the design files before S1" and §16 (list
  from `eaee5f7`/`de25a2e`).** The design files "live credential leaks at `a204323` that no issue tracks" and lets the
  maintainer choose their channel and route (route A: fix on `main` first). Two it records were outside that list: the
  raw REDIR-28 record SD-59 now redacts (`location.raw="/a b?api_key=S3CR3T"`, re-probed; added by `1ad9c85`), and M16,
  the JDK transport's `URISyntaxException`/"unsupported URI" quoting the whole request URL, an Auth query key included
  (re-probed; A.4 row from `b8cee26`, fixed by SD-29). Neither is in the tracker (searches above; #256 names only the
  checked exception). A consumer on `main` whose server answers a malformed `Location` echoing its key, or whose JDK
  transport request URL holds a space beside `ApiKeyAuthenticator.query`'s key, gets the key in a WARN line or an
  exception message, and under route A those two stay live until the redesign lands while the other five are fixed
  first. Added (one mechanism each, CLAUDE.md): both to SD-92's and SD-94's lists, the ledger's list and its leak
  bullet (M19's bullet narrowed: its "JDK transport quoting it" site moved under M16's issue, so no site sits in two
  issues), two `Closes #<…>` lines and "seven credential-leak lines" (×2), plan §1.3's list, "one report per
  mechanism", route A's fix list, route B (S5 commit 3 for M16, S6's R1 for the record), the reproduction list, §1.4's
  count ("seven", four in core), and S5's exit. Not marked for maintainer confirmation: it applies SD-94's pending
  decision to two more leaks; the maintainer's answer to SD-94 covers them.

Counts: 1 `issue:` found, 1 fixed; 1 `nit:` found, 1 fixed. Net lines: design +2 (SD-94; the §6.8 row and SD-92 in
place), issue ledger +7, plan +6, spec ledger 0.

## Suggestions (no text added)

- **S1.** A.4 lists M16 but not the raw `Location` record (contradiction 27 holds it); an index row would not change
  what a consumer gets.
- **S2.** A whitespace- or tab-prefixed `////h/p` is followed to the base host where a trimmed reading refuses it; HTTP
  field parsing strips that whitespace from a `Location`, and either outcome keeps credentials on the trust root.
- **S3.** A dot-segment result starting with `//` recomposed with `URL(u, path)` goes to another host (round 7's S1):
  untrusted, so credential-free; RFC 3986 §5.3, which SD-59 cites, decides it.

## Skills

`robustness.md` item 5 and `new-route-open-bugs` led to F2 (the redactor's new route, the record, and the transport's
message route of the same leak class). **Still wrong (to file as `skills:`, `bug`, `severity: low`; this review writes
nothing to GitHub):** `design-rules.md#secrets-leave-only-through-a-redactor` calls REDIR-28's raw record "the spec's
one carve-out"; `a204323` logs `location.raw="/a b?api_key=S3CR3T"` (re-probed), which XCUT-19 (b) and OBS-16 forbid
(SD-91 already names the line). `boundary-guard-read-whole` again had no order of askers to tabulate.

## Unreached cells

None. The addendum's environment limits (`r8Run`) do not touch this angle. Not fixed: none. Needs maintainer
confirmation: none added.
