# design-r7 — security angle (design, ledgers, the plan's security steps)

Fresh reader. Round start `d32af9c` (PR #553's head when checked, `gh api repos/dexpace/java-sdk/pulls/553`); the
coordinator's commits `1ad9c85` and `d3075f5` swept part of my edits in while I worked (each re-checked present at the
end). Loaded: `CLAUDE.md`; `robustness.md` (items 4–6, `new-route-open-bugs`, `boundary-guard-read-whole`);
`java-sdk-designing-code` (SKILL.md, `credentials-stay-with-the-seed-origin`, `secrets-leave-only-through-a-redactor`,
`redactor-masks-what-it-cannot-parse`, `redirect-safety-at-the-choke-point`). Read: the `5290649..d32af9c` design diff
(40 hunks, word diff), its ledger and plan hunks, and the working-tree diff during the round; SD-21, SD-27, SD-29, SD-31,
SD-40, SD-41, SD-44, SD-45, SD-46, SD-52, SD-57, SD-59, SD-70, SD-91, SD-92, SD-94 whole; §6.8 Redirect row, §6.10
paginator tests, §8.3, §10.5 (security suite, URL corpus), §10.6 plants; spec rows REDIR-14/18/28, PAGE-19, TRANSPORT-30,
XCUT-19, OBS-16/17, CALL-4/6/7/14, TRUST-8, AUTH-42, contradictions §4.1; plan §1.2, §1.3, P3, S4 commits 1/13/14, R1, P1.

## Probes (`probes/security-r7/`; `a204323` jars, OkHttp 5.0.0, `env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS`)

- `Corpus7.java` (8u514, 11.0.33, 17.0.21, 21.0.13): SD-59 as written at `d32af9c` — the function (`URL(base, ref)`;
  empty-path authority-less reference keeps the base path; any other relative one has its resolved path's dot segments
  removed, recomposed per RFC 3986 §5.3; absolute used as written, read both as `URL(ref)` and as `URL(base, ref)`) and
  the callers' refusal (`URI` rejects the resolved text with userinfo in it, or `URL.host` empty after SD-41's strip),
  for Redirect (always strips) and the paginator (strips when the origin differs or is none). Inputs: round 6's corpus
  (G, H, N, R rows) + RFC 3986 §5.4's 42 examples + the malformed spellings `::not a url::`, `/a b`, `\`, `//`,
  `///h/p` + 40 extras, against 8 roots, with and without a secret-bearing suffix: 27,408 rows per JDK. Each followed hop
  judged by SD-40's origin and compared with OkHttp (`Request.Builder().url(toExternalForm())`) and the JDK transport
  (`URI`, host required). Result on every JDK: **(a) trusted but a transport connects elsewhere = 0; userinfo either
  transport reads on the wire = 0**. Verdicts (JDK 8, before F1's fix): 8,292 trusted, 5,104 untrusted, 1,264 empty-host, 8,060
  `URI`, 4,688 `URL` refused; JDK 21 moves 2,720 rows from `URI`- to `URL`-refused (`https://B\@A/` gets one outcome, as SD-59
  says). §5.4: the function misses only `g:h` (unknown scheme, `URL` throws, not followed); `URL(base, ref)` misses
  exactly the five relative examples SD-59 names (plus the absolute `g:h`, `http:g`) — the design's claim holds on all
  four JDKs. Every malformed spelling is refused by both callers; unrefused, OkHttp would have sent `::not a url::`,
  `/a b`, `\` to `api.example` and `//`/`///h/p` to hosts `v1`/`h`, and the JDK transport refused all five.
- `-Dplant=noScan` through the callers: a=0 (the `URI` refusal takes every `\` row first), so on the Redirect and
  paginator routes SD-40's scan is reached only by lookalikes (`noScan+ignoreCase`: 128 rows, `apİ`/`apı`
  → `xn--…`) and by the `é@` paginator row; the ATTEMPT-hook path and the corpus reach the `\` rows, as §10.6 states.
- `-Dmode=naive` (recomposition by `URL(u, path)`): `/..//evil.example` goes to `evil.example`, untrusted, a=0.
- `Corpus6n.java`: round 6's full corpus with its (a)–(d) and value checks through the new function (with F1's fix):
  0 on four JDKs; its 10 plants still fail (e.g. JDK 8: `noScan` a=105, `userInfoField` b=190, `semicolon` c=6,393).
- `Unc.java`, `Abs4.java` (8u514, 11.0.33, 17.0.21, 21.0.13): `URL(base, "////h/p")` → `https://<base host>////h/p`
  (Java's UNC rule), `URI.resolve` → `https://<base host>//h/p`, OkHttp's resolve → host `h`; RFC 3986 §3.2 reads an
  empty authority. `URL("https:////h/p")` → empty host.
- `RedirLog.java` (`a204323` `DefaultRedirectStep` over OkHttp, logback `%kvp`, JDK 11.0.33): `Location: /a b?api_key=
  S3CR3T` → `WARN … location.raw="/a b?api_key=S3CR3T"`, 302 returned; `///h/p?…`, `//?…`, `////h/p?…` → followed,
  logged `api_key=***`. `ValRed.java`: `a204323`'s `redactUrlValue` and the SD-70 model keep no `S3CR3T` for any of
  them (`/a b?***`, `[malformed url]`, …).
- `StripUri.java`: 824 followed rows whose host `URI` reads as registry-based (`a!pi.example`, `_` hosts) are refused by
  the JDK transport's adapter (SD-29); valid RFC 3986 reg-names, not malformed Locations, and credential-free either way.
- `gh api`: PR #553 open draft, head `d32af9c` at the check; `search/issues` `is:issue` for `REDIR-28`, `malformed
  Location`, `raw Location`, `Location logged raw` → #218, #245, #484, #20, none on the raw record.

## Matrix

Columns: (A) a credential reaches an origin not meant for it; (B) a secret logged or emitted; (C) normative text
consistent across design, ledgers and plan; (D) tested by a plant that can fail.

| Component | A | B | C | D |
|---|---|---|---|---|
| SD-59 resolution function, the complete RFC 3986 rule (assignment 1) | 27,408 rows × 4 JDKs, both readings of "as written", both callers: 0 | n/a | **F1** `////h/p` resolves to the base host → fixed | `////h/p` row added to `RedirectTest`; the resolution plant's first mutant also fails it |
| SD-59 malformed-target refusal (`URI`, empty host) | refused rows send nothing; trust unchanged where they would have been sent | **F2** routes empty-host `Location`s into REDIR-28's raw record → fixed | REDIR-18 (amended this round elsewhere), PAGE-19, REDIR-28 now agree | new §10.6 plant "Redirect logs an unresolvable `Location` redacted"; plan R1 runs it |
| RFC 3986 §5.4 examples | same-origin ones reach `a` on both transports; `//g` untrusted; `http:g` refused (or same origin) | n/a | SD-59's §5.4 claim holds on 4 JDKs | n/a |
| Malformed spellings `::not a url::`, `/a b`, `\`, `//`, `///h/p` | refused on 4 JDKs by both callers | F2 | ok | `RedirectTest` rows |
| Deadline-abort cascade to bound calls (SD-21, SD-27; assignment 2) | trust fixed at the bound call's start (SD-45, SD-52, AUTH-42); the abort carries only its kind; nothing sent after (send check, Retry never re-sends `DeadlineExceededException`, token waiters restart under their own `sideSender`) | n/a | SD-27, CALL-4/6/7/14, TRUST-8, AUTH-42, SD-57 agree | §10.9 row and plant (another angle's) |
| Advisory text (assignment 3) | n/a | no addition in `d32af9c..` working tree names an input, host or mechanism beyond PR #553's text (scanned) | wording is another angle's | n/a |
| SD-31/TRANSPORT-30 round-6 hunks, §8.3 `trustOrigin` row, §10.5 `trustOrigin` and paginator rows | consistent with round 6's probes | n/a | consistent | `é@` row reaches the scan through the paginator (probed) |
| Round 6's unreached cells | none | none | none | none |

Guard read whole (`boundary-guard-read-whole`): the guard (SD-40) did not change this round; what feeds it did (SD-59's
function and refusal, `ebe17d1`, `f6f8aa0`). SD-40, SD-41, SD-44, SD-45, SD-46, SD-52 and SD-59 read whole after them.

## Findings and fixes

- **issue F1 — SD-59, the function's description (`c7a32e1`, extended in `ebe17d1`).** A reference of four or more
  slashes (`////h/p`) has an empty authority (RFC 3986 §3.2), so REDIR-14 and PAGE-19 as amended ("resolved per RFC
  3986") make it an empty host, which REDIR-18 and PAGE-19 refuse; but `URL(base, ref)` reads it as a path on the base's
  host on all four JDKs, and neither of SD-59's corrections touches it, so the design followed `https://<base
  host>////h/p` with the call's credentials (a consumer whose server answers such a `Location` gets a followed redirect
  the requirement refuses; no credential leaves the origin). Added (narrowly): the function gives such a reference RFC
  3986's empty authority; the refusal's examples and `RedirectTest`'s inputs gain `////h/p`; "where that follows RFC
  2396" became "where the two differ" (Java's UNC rule is neither RFC). Fix probed (`-Dfix4=true`, JDK 8): 256 trusted
  rows, all four-slash, become empty-host refusals; a, userinfo-on-wire and §5.4 unchanged.
- **issue F2 — spec ledger REDIR-28 (`0b54a2c`), widened by SD-59's refusals (`f6f8aa0`, `ebe17d1`).** REDIR-28 as
  amended kept "the malformed-Location record logs the raw Location string", which XCUT-19 (b) and OBS-16 (MUST) forbid
  for a query value, and its reason ("cannot be redacted") is false: `redactUrlValue` redacts unparseable values (probed).
  Round 6 made empty-host `Location`s unresolvable, so `///v1/items?api_key=<key>` — what a redirect echoing the request
  URI with an empty host produces, `ApiKeyAuthenticator.query` having put the key there — goes from "followed, logged
  `api_key=***`" at `a204323` (probed) to the raw WARN record. Fixed: REDIR-28's row now routes the record through the
  URL-value redactor, with a conformance line; contradiction 27 added (REDIR-28 vs XCUT-19, OBS-16); SD-59 states it
  with the probe; `RedirectTest`'s unresolvable inputs carry `?api_key=SECRET` and assert no `SECRET` in the WARN
  record; one §8.3 row; one §10.6 plant, named in plan R1's cell; SD-91 and plan §1.2 name the skill sentence it makes
  stale (`design-rules.md#secrets-leave-only-through-a-redactor`: "REDIR-28's … logged raw, is the spec's one
  carve-out"). Not marked for maintainer confirmation: REDIR-28 is already an amended row and the change obeys two MUSTs.

Counts: 2 `issue:` found, 2 fixed; 0 `nit:`. Net lines: design +6 (SD-59 +4, §8.3 +1, §10.6 +1; SD-91 reflowed 0),
spec ledger +1 (contradiction row; REDIR-28 in place), plan 0 (R1 cell in place, §1.2 reflowed), issue ledger 0.

## Suggestions and observations (no text added)

- **S1.** No `RedirectTest` row has a dot-segment result starting with `//` (`/..//evil.example/p`); a recomposition by
  `URL(u, path)` sends it to `evil.example` (credential-free, trust holds). RFC 3986 §5.3 decides it; a builder following
  it gets `https://<base host>//evil.example/p`.
- **S2.** §10.6 has no plant for SD-59's empty-host clause itself; the `//`/`///h/p` rows fail when it is dropped.
- Plan P1 attributes plant "No origin for an authority outside RFC 3986" to the lambda `é@` row, which §10.6's row for
  that plant does not list; the plant does fail that row (probed via `noScan` on the paginator route), so no defect.
- Registry-based hosts (`a_b.example`): followed by the rule, refused by the JDK transport's adapter, as at `a204323`.

## Skills

`new-route-open-bugs` framed F2 (a new route into an old carve-out). `boundary-guard-read-whole` again has no order of
askers to tabulate for a per-call trusted set. **Wrong rule (to file as `skills:`, `bug`, `severity: low`; this review
writes nothing to GitHub):** `design-rules.md#secrets-leave-only-through-a-redactor` sanctions REDIR-28's raw record as
"the spec's one carve-out", though XCUT-19 (b) and OBS-16 forbid it and `UrlRedactor.redactUrlValue("/a b?api_key=K")`
returns `/a b?***` at `a204323`; the rule should send the reader to the contradiction, not past it.

## Unreached cells

None. Environment limits named in the addendum (`r8Run`, `python3.14`) do not touch this angle. Not fixed: none.
Needs maintainer confirmation: none added.
