# design-r3 — completeness-traceability

Documents: the design, the issue ledger and the spec ledger (all edited concurrently; every edit of mine by a small
unique anchor after a fresh read, and all re-verified present by grep at the end). Committed state at start `2a7fbdc`;
two commits by others landed during the round (`e03fd41`, `3dd4932`). Base `a204323` (`git ls-remote origin main` →
`a2043235…`). Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/completeness-traceability-r3/`.

Skills loaded: `large-changes.md`, `claims-and-process.md`, `closing-issues.md`, `derive-never-maintain.md`.

## Matrix

Columns: X = cross-document consistency (mechanical, by script); C = counts re-derived (command run now); D =
confirmation dependencies marked exactly; R = references resolve and agree; H = prose hygiene (artifacts, width).

| Row | X | C | D | R | H |
|---|---|---|---|---|---|
| Design header | confirmation list = body marks (11: SD-3, 6, 31, 47, 52, 58, 60, 69, 80, 82, 98; script over SD paragraphs, SD-6's mark split across lines read by hand) | 10 commits, 26 files re-derived | fixed SD-52 scope (F1) | ok | ok |
| Design §1.2 | outcomes = ledger rows for every listed issue | — | ok | fixed #338 row (F5) | ok |
| Design §1.3 | every class list = ledger §13.x rows (diffed: 13.1, 13.2, 13.3, 13.4, 13.5, 13.6; 13.7 = last table + #213, 255, 274, 303, 305, 322, 338, 505, all named elsewhere in §1.3/§1.4) | 184/33/31 re-derived by REST; fixed the #552 off-by-one (F7) | ok | fixed "Untouched" wording (F11) | ok |
| Design §1.4 | every issue has a Referenced row | — | ok | ok | ok |
| Design §3 rows 11, 13, 15, 18–20, 35, 36 | marks = header | — | fixed row 15 scope (F1) | ok | ok |
| SD-3, SD-6, SD-31, SD-47, SD-52, SD-58, SD-69, SD-80, SD-82, SD-98 | each refused path checked against both ledgers | — | fixed SD-52, SD-69 (F1, F3) | ok | ok |
| SD-60 | no alternative named; spec rows wrongly waiting | — | fixed (F4) | ok | ok |
| SD-89 | vs spec ledger §4.1 rows 1–7 and #338 | — | — | fixed (F5, F9) | ok |
| SD-92 | outcome 3 vs ledger **Referenced** (diffed: 95 = 95 after fix); intro vs #475 | — | ok | fixed (F10) | ok |
| SD-94 | vs ledger "Issues the design files before S1" | — | — | fixed (F12) | ok |
| Design §6.8 Logging/Idempotency/UserAgent rows | verdict claims vs spec ledger (script over every line and paragraph of the design: only these disagreed) | — | — | fixed (F13) | ok |
| Design §9.1 | sections list vs spec ledger §1.1; counts vs ledger §5 | counts removed from the design (F6) | — | fixed (F6) | ok |
| Design §9.3, §12 | #77 named; 184 | re-derived | — | fixed (F11, F7) | ok |
| Design A.1–A.6 | A.6 tests vs ledger Proof for #525–#549 | — | ok | fixed ledger #543 (F14) | ok |
| Issue ledger rows (345) | titles and states vs one REST read of all 447 issues: all equal; every design number has a row (but PRs #134…#152, #553); SD/§ refs resolve; Closes rows = closing block (diff exit 0); every block list = its rows | §15 tables re-derived (345; 77/69/66/54/36/17/13/7/3/2/1; 124/95/69/44/8/5; 6 confirmation rows) | fixed #525, #526, #533, #540, #159, #312 (F2) | heuristic clause-vs-SD scan: 6 hits read, all hold | ok |
| Issue ledger header counts | 356/263/93, 133 + five, 248/40/31/9/29, 217, 447/333, dated search 0, open PRs 0 | all re-derived (REST, `comm`) | — | fixed 79 sentence and #150 (F7, F8) | ok |
| Spec ledger §2 (457 rows) and §3 (118 new) | rows = union of the three selections (diff exit 0); every cited ID at base or new; no amended or new text cites a deleted ID; kept rows' base text cites no deleted ID; §1.1 claims vs verdicts (token parser) | 311, 94, 52, free prefixes 0×4, base maxima, contiguity re-derived; §5 per-prefix table matches | fixed CALL-11, CALL-13, AUTH-42, OBS-32, AUTH-1…7 (F1, F3, F4) | fixed PAGE-23, §4.1 intro, §4.2 lead (F5, F15) | ok |
| Session artifacts | grep `scratchpad`, `/tmp/`, `agent`, `reviewer`, `round`, `brief`, `session`, model names: only `.claude/skills` paths, `AGENTS.md`, PR-process "review round", `LauncherSessionListener` | — | — | — | clean |

## Findings (all fixed)

1. issue — Spec ledger CALL-13 "Waits on SD-52" wholesale: refusing SD-52 (header: "side requests never their own
   trust root") would drop the side-pipeline requirement, which is approved design §7.4 and whose text holds under
   either answer; AUTH-42, whose last sentence and conformance case do depend on the trust rule, had no mark; design
   §3 row 15 put the mark after SD-45's clause too. Fixed: CALL-13 not waiting (reason stated); AUTH-42 "Waits on SD-52
   for its sentence…"; §3 row 15 and SD-52 scope the mark to rule (1).
2. issue — Issue-ledger rows governed by a confirmation decision without the mark or the refused outcome the ledger's
   own rule requires: #525 (SD-6), #526 (SD-3), #533 (SD-47, SD-52), #540 (SD-80 unmarked and its `serverSentEvents`
   shape missing from the row and its `Closes` line, though #540 names `events`; SD-82 no refused outcome), #159
   (SD-31). #312 cited SD-69 for a mootness that holds either way. Fixed rows and the #540 `Closes` line.
3. issue — Spec ledger OBS-32 waited on SD-69: refused, its base text ("the default HTTP instrumentation SHOULD emit …
   `ms`") would describe code deleted with the steps either way (#545) and contradict #263's closing, which holds either
   way; SD-69's refused clause omitted OBS-31 and EVT-13, which wait. Fixed OBS-32's column; SD-69 points at the
   ledger's waiting rows and says what holds either way.
4. issue — SD-60 named no alternative (§11: "each names its alternative"), and AUTH-1…7 waited on SD-60 although they
   specify SD-56's `SecurityRequirement` selection, which the Auth slot uses either way: refused, the spec would keep
   base AUTH-4…7 (tier resolution over descriptors, MUST) that the shipped slot does not follow. The ladder has no
   caller outside itself at `a204323` (`git grep -lw` per type, probed). Fixed: SD-60 states the refused path; AUTH-1…7
   amended under either answer, with a §2.9 note. Decision, not marked for confirmation itself: it follows from SD-56,
   which needs none.
5. issue — #338's remainder stated three ways: design §1.2 put SSE-14/16 "in sections this PR does not rewrite" (the
   ledger rewrites §13.3 and amends SSE-14/16, keeping the divergence); spec ledger §4.1 counted row 22 among the rows
   "the PR decides" while row 22 leaves it open; SD-89 omitted OBS-32; the issue ledger's #338 row said every row in a
   rewritten section is decided. Fixed all four to one statement (SD-89 owns the list).
6. issue — Design §9.1's "Sections rewritten" list contradicted the spec ledger's §1.1 (§11.2 rewritten, and §10.1,
   §11.3, §20.6 amended, omitted; §2, §3.5–§3.7, §6.5, §9.2, §10.3–§10.4, §16.3–§16.5, §19.1–§19.4, §20.1–§20.4 called
   rewritten; "§8.2–§8.3 deleted" while new §8.2 holds PLUG), and its verdict counts went stale twice during this round
   (163/118 → 164/117 → ledger 165/173). Fixed by pointing at the ledger's §1.1 and §5 (no count kept in the design);
   spec ledger selection 2 no longer calls its sections "rewritten whole".
7. nit — "#524's body, #552's body and the approved design mention 79" (they mention 78; #552 itself is the 79th), so
   "184 … mentioned by neither" re-derives as 185 by its own definition. Fixed in the ledger (with the command) and in
   design §1.3 and §12.
8. nit — Ledger §15 "one per issue": #150 is a pull request. Fixed.
9. nit — SD-89 "The 17 contradiction rows become amendments": BODY-22/23 are deleted and NFR-2 kept. Fixed.
10. nit — SD-92 covered neither #475 (untouched) nor the Referenced rows that are not blocked (#332–#335, #255, #274,
    #303, #305, #322, #505, §1.4's out-of-scope, tracking). Fixed; outcome 3 now equals the 95 Referenced rows (diff).
11. nit — §9.3 did not name #77, which the ledger's reversed row cites it for; design §1.3's "Untouched" collided with
    the ledger's token. Fixed both; ledger #77 row names pull request #86.
12. nit — SD-94 is cited as where issues are filed before S1 but said nothing of filing. Fixed (pointer to the ledger).
13. nit — Design §6.8: "BODY-22…29 amended" (22, 23, 28 deleted); RECOV-32/33 "amended" (ledger: moved). Fixed.
14. nit — Ledger #543 omitted `EmitTest` (A.6 has it) and said "the gate shows no allocation" for the guard SD-73 now
    gives to `EmitTest`. Fixed. #497's row said RECOV-17…34 retire; 32 and 33 move. Fixed.
15. nit — Spec ledger §1.1 "PAGE-23, PAGE-37 new" (PAGE-23 is amended); §4.2's "The design was edited to match each"
    for "not named" rows; the waits legend did not define a partial wait or a new row's refusal. Fixed. Also
    "#16", "#6", "#5" as list numbers of other documents in design §4.7/§9.3 read as issue references (#5 has a ledger
    row): now "item N". One 121-character line (§6.12) rewrapped.

## Collisions

Others changed RETRY-30 (delete → amend) and the counts while I worked; I removed the design's restated counts rather
than chase them. Another reviewer had already added RETRY-12 to the ledger's filing item; SD-94 matches it.

## Not fixed

None of my findings.

## Unreached cells

- Content of each of the 575 spec-ledger rows against its SD beyond the mechanical checks above (ID existence,
  verdict claims, deleted-ID citations, section map, confirmation marks): unreached, a semantic read of every text.
- Closing issues read whole for open questions (about 130): left to PR time, as SD-92 requires.
- Design hunks since round 1 read for my angle's facts only (references, counts, verdicts), not deep for content.

## Needs maintainer confirmation

No new decision marked. F4's refused-path wording for SD-60 is recorded inside SD-60, which is already marked.

## Skills

`closing-issues.md` and `derive-never-maintain.md` helped (`single-source-no-restatement` gave F6's class fix).
`large-changes.md#changed-decision-updates-every-record` held as a Probe for each fix. Nothing found wrong in them.
