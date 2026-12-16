# plan-r5 — executability-sequencing

Document: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`, read whole as a fresh reader at
`4ade8be`, then what moved during round 7 (`git diff d32af9c 4ade8be -- docs/superpowers/`: plan 117 lines, design 392,
ledgers 39), deep, each moved fact grepped across the four documents; then every hunk other reviewers committed during
this round (`f49a0a1`, `cd1633c`, `f05240d`, `b77e035`, `864b6ae`, `0628735`, `d31ad72`, `8d0cc1a`, `db70a6d`), the
largest being the move of the link refusal's host test into the transports (`canSend`, TRANSPORT-38). Re-read before
each edit. Throwaway clone of `a204323`: `probes/executability-sequencing-r5/repo` (styleguide submodule initialised).
Skills loaded: `java-sdk-planning-work` (`large-changes.md`), `java-sdk-verifying-changes` (`toolchain.md`).

## Matrix

Columns: A created before use · B nothing deleted while used · C `apiDump` with the API change · D Kover floor ·
E detekt/ktlint/`allWarningsAsErrors` · F commands exist and do what they say · G parallel parts (owners, provisions,
joins) · H what moved since `d32af9c` reflected.

| Row | A | B | C | D | E | F | G | H |
|---|---|---|---|---|---|---|---|---|
| Header, P1–P9 | ok | n/a | n/a | n/a | n/a | P5's `perl` re-run on the branch head: still `89ee3e6` (74) and `eaee5f7` (73), no third; `dl.google.com` → 403 | n/a | P3/§1.3 now seven leaks (M16, raw `Location` record added concurrently): route B commits checked (S5 c3, R1) |
| §1.1 | SD-6's first excess at c9 | n/a | n/a | n/a | n/a | twelve decisions = header's twelve | n/a | ✓ |
| §1.2–§1.7 | ok | n/a | n/a | n/a | n/a | §1.4's new connect-interrupt issue → S5 c2 | n/a | REDIR-28 carve-out in S10's sweep; the skill is stale R1→S10 but nothing lints it (no finding) |
| §2.1–§2.3 | ok | n/a | n/a | n/a | n/a | closing block 5,866 at `d32af9c` and `4ade8be` (same `python3` command) | n/a | ✓ |
| §2.4 | ok | ok | via `check` | ok | ok | Lincheck count check probed (below); D4-like module deletion leaves the skills lint clean | n/a | twelve scenarios, the 350 one, half-count re-run (added concurrently) ✓ |
| §3.1–§3.3 | ok | ok | join `apiDump` | n/a | n/a | ok | R1 alone among S6 parts edits `UrlCorpusTest` and needs a `canSend` knob on `FakeHttpTransport` (suggestion 1) | ✓ |
| §3.4 | rule 2's floor contradicted TRANSPORT-38's place (finding 5) | n/a | n/a | n/a | n/a | `rows.py`: 406 ids, 0 missing, 0 extra, 0 duplicates (after SSE-31 and the 168 count, fixed concurrently); floor check over every row (finding 5) | ok | changed rows REDIR-14/18/28, PAGE-19, PIPE-59, TRUST-8, SSE-31, TRANSPORT-38 re-placed: none moves; revision line (finding 4) |
| §3.5 | ok | n/a | n/a | n/a | n/a | ok | n/a | issue-ledger changes are Proof notes and new pre-S1 issues, placed by §1.3/§1.4 |
| S1–S3 | ok | ok | ok | ok | ok | ok | n/a | ✓ |
| S4 | c5's deferred pipeline row unnamed in c8 (finding 2); `canSend` in c6 (SPI, `HttpTransportSpiTest`) and c8 (`asTransport()`); bound-call flag reads and yielding loops in c6/c8/c14 by SD-26/27/33; c9's eight scenarios, c14's four, each piece built first | legacy untouched | per commit | ok | unwritten | ok | provisions name the binding; the SD-45 hook in c14 | ✓ |
| S5 | c2's catch-all claimed rows c4, J3 and E1 own (finding 1); connect-interrupt row passes on JDK at c3 (SD-32's `get()` path) | old SPI till S9 | c2/c3 dumps take `canSend` | ok | ok | ok | vs S6 parts by rule | `canSend` plants c2/c3, TRANSPORT-38 c3 ✓ |
| S6 parts | R1 lacked its leak's reproduction (finding 3); R1's refusal plants (first, third–sixth, eighth) and `redactUrlValue` from S4 c1 | ok | own lines | ok | ok | ok | ok | ✓ |
| S6 join | TRUST-8's new handle clause testable at J3 by firing the internal handle | ok | J1 | ok | ok | ok | n/a | ✓ |
| S7 | ok | ok | ok | ok | ok | ok | n/a | ✓ |
| S8 | P1's second, fourth and seventh refusal plants; E1's SSE-31 and Call.NONE abort-hook plant need S5 c1's attach (S5 before S8) | ok | ok | ok | ok | ok | ok | ✓ |
| S9, S10, §4–§6 | ok | ok | gate | ok | ok | ok | n/a | §4's per-scenario trim (concurrent) ✓ |
| §7 | n/a | n/a | n/a | n/a | n/a | twelve "at 200" stale after the 350 scenario (finding 6) | n/a | ✓ after fix |
| §8 | ok | n/a | n/a | n/a | n/a | ok | n/a | ✓ |

## Findings

1. **issue — S5 commit 2's contract rows (text from `eaee5f7`, the Redirect row's part from `9e2627c`; a cell of S5 × A/G
   every earlier round passed).** The cell claimed "§10.3's rows but the BYO, proxy, read-timeout and JDK-only ones",
   which takes in three classes other commits own: the dropped-connection row (S5 commit 4 claims it by name; its BYO
   half needs commit 4's derived client, though the managed client already sets `retryOnConnectionFailure(false)` at
   `OkHttpTransport.kt:511`), the REDIR-14 row (J3; it needs the Redirect plugin, absent from the pull request branch at
   S5) and the two SSE rows (E1, "this part owns those two rows"; the race one fails about 1 % of races while #260 is
   open, so written at S5 it would land flaky). Probe: each §10.3 row mapped to the commit naming it. Fix (narrowed, one
   cell): "§10.3's rows but the BYO, dropped-connection, proxy, read-timeout and JDK-only ones (commits 3–5), the Redirect
   row (J3) and the two SSE rows (E1)".
2. **nit — S4 commit 8 (text from `eaee5f7`).** Swept finding 1's mechanism (a commit deferring a test to another whose
   cell does not name it) across every deferral: commit 5 sends `RequestOptionsConfigurationTest`'s pipeline row (#467's
   acceptance, design SD-98's *Test*) to commit 8, whose cell did not list it; every other deferral (c1→c13, c1→S5 c3,
   c8→J3, c8→S5 c2, c9→c14, c11→J3, c13→J3, T1→J2, F1/F2→J3) is named at both ends. Fix: c8's tests add
   "`RequestOptionsConfigurationTest`'s pipeline row (commit 5's)".
3. **nit — R1 (text from `cd1633c`, added this round).** §1.3 places the raw-`Location` leak's reproduction at base in R1,
   and every other leak commit names its reproduction in its cell (S4 c1, c13, S5 c4, P1), while S6's exit, unlike S4's
   and S5's, names none. Fix: R1's tests add "reproductions at base (the raw `Location` record, quoted as §1.3 says)".
4. **nit — §3.4's revision (text from `cd1633c`).** "at `7d8b20d`, its rows' last change" went stale when `cd1633c`
   changed PIPE-59 and TRUST-8; I re-applied the rule to both (PIPE-59's added clause keeps c9; TRUST-8's new handle
   clause is testable at J3 by firing the internal handle, as c14's ordered test does) and set `cd1633c`. `0628735` and
   `d31ad72` then changed REDIR-18, PAGE-19, SSE-31 and TRANSPORT-38; another reviewer set `d31ad72`, added SSE-31 to S8
   and corrected the count to 168 `amend`, all of which I verified (`rows.py`: 406/0/0/0).
5. **issue — §3.4 rule 2 against its own table (TRANSPORT-38, placed in S5 commit 3 by `0628735`).** Rule 2 lands a row
   "no earlier than the latest slice among the decisions its Design column cites"; TRANSPORT-38 cites SD-29 and SD-59
   (Redirect, S6), so the rule put it in S6 while the table put it in S5. Probe: a Design-column floor check over every
   row (`designcol.py`, an SD→slice map for SD-30–32, 42, 44, 46, 54–73, 79–88, 104–106) printed TRANSPORT-38 and
   HTTP-34 (SD-88, whose `operationName` field S4 commit 4 builds and whose `toRequestContext` deletion is S9's: no
   defect). Every placement of TRANSPORT-38 leaves its descriptive sentence ("Redirect and the paginator ask it")
   briefly ahead of the code, and moving it would leave R1's REDIR-18 citing a row absent until the join; its MUSTs bind
   the SPI and the transports alone, which S4 and S5 build and its test (the §10.3 `canSend` row) needs both of. Fix
   (rule narrowed, the table kept): rule 2's exception gains "SD-59 as S5 for TRANSPORT-38, whose requirement binds the
   transports alone and names Redirect and the paginator only as its callers".
6. **nit — §7's CI estimate (text from `4ade8be`; stale since `8d0cc1a` ran the two-level bound-call scenario at 350).**
   "design §10.9's twelve scenarios at 200 invocations, which took 47–50 s" → "…twelve scenarios, which took 47–50 s at
   200 invocations each …, about 2 s more with the two-level one at its 350" (design §B.20: 6.7–7.2 s at 350 against
   4.8–4.9 s at 200); the 50–70 s Gradle figure and the sums hold (12 × about 5.7 s, plus about 0.6 s at 350, by §2.4's
   own measurement). Paragraph rewrapped.

Counts: 2 `issue:` (1, 5), 4 `nit:` (2, 3, 4, 6), all fixed by me; finding 4's second half was fixed concurrently and
verified. Net change I made to the plan: +2 lines (rule 2's clause and §7's rewrap; the rest are table cells). No
design or ledger edit. Nothing marked "needs maintainer confirmation".

## Probes behind facts the plan states

- §2.4's "each plant's run is repeated with half its scenario's count … and fails there too": the prototype's own-flags
  plant (`concurrency-robustness-r7/lin7`, `Rows boundKind`, `-Dplant.OWN_FLAGS_ONLY=true`, JDK 8u514) FAILED at counts
  99, 100 and 101 (reported `ran=100` each time), so a plant reported at 100 fails at a count of 100.
- `java.net.URI` reads no host from `straße.kiosk.example`, `ıbm.example` and `İbm.example` (JDK 8u514); this mattered
  while SD-59 refused such hosts in core (suggestion 2), not after `0628735`.
- D4: `git rm -r sdk-async-virtualthreads` at `a204323` leaves `skills_lint.py` clean (8 skills), so D4 needs no skill
  edit; `CLAUDE.md` waits for S10 as §2.2 says.
- S5 commit 2's behaviour break: no test under `sdk-transport-okhttp/src/test` at `a204323` names
  `InterruptedException`; its interrupt tests assert what the change keeps.
- The `sdk-core` log seam R1's redacted-WARN plant needs exists at base (`ClientLogger.forTesting(FakeSlf4jLogger)`).

## Suggestions (no edit)

1. **`FakeHttpTransport`'s `canSend` answer (G).** R1 (sixth and eighth killers), P1 (seventh, PAGE-19's conformance) and
   J3's M13 cell need a `FakeHttpTransport` whose `canSend` refuses or takes a URL; commit 6 builds the fixture without
   naming one, so R1 would add it to an S4 file no owner table lists. Only R1 among S6's parts needs it (P1 comes after
   the join), so the join's overlap check stays clean, and a delegating lambda transport serves as well.
2. **The URL corpus's resolution (design §10.5), carried from round 4.** Read as resolve-or-refuse, R1's move of the
   corpus onto SD-59's function dropped rows reaching SD-40; with `0628735` core refuses only an empty `URL.host`, a bad
   port or text `java.net.URI` rejects, so only the `\` rows drop, whose plant §10.5's ATTEMPT-hook row also kills.
3. **No plant for the yields (testing angle).** Nothing fails if SD-26's driver wait or SD-27's lock loop loses
   `Thread.yield()` (§B.20's one-carrier hang); c9 now runs `testOnJdk21` with one carrier, which a row could use.
4. **§2.4's lambda grep scope**, carried from round 4: it covers all of `sdk-core/src/main`.

## Unreached cells

- `r8Run` (§1.5, S2, S8, §5): `dl.google.com` refused (403 from the proxy, re-probed); environment limit, named.
- S4–S8 × E: detekt, ktlint and warnings over code not yet written; inherent.
- The tasks the plan creates over real code (`verifyAllocations`, `allocationHistogram`, `testOnJdk21`,
  `interleavingTest`): unwritten; their shapes were probed in rounds 2 and 3, the Lincheck count rule above.

## Skills

`large-changes.md#parts-settle-what-they-share` framed G (R1's `UrlCorpusTest` and `canSend` knob; E1's and J3's contract
rows against S5 commit 2). It, and `toolchain.md`, have nothing on finding 1's or 5's shape: a catch-all ("X's rows but
…") silently re-claims rows a later commit owns, and a placement rule and its result table can disagree while every
count matches. Lesson candidate: "check a catch-all's exclusions against every commit naming the same rows, and the
placement rule against each row, not only the table's totals" (not filed: no writes to GitHub in this review).
