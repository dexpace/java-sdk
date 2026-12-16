# plan-r2 — fidelity-coverage

Plan: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` (working tree; HEAD moved from
`344b327` to `3c6a727` during the round as the coordinator committed). Design and ledgers read as they stood during the
round (design round 5 edited them concurrently: §10.9's own Lincheck task, the Redirect query-only `Location` issue,
REDIR-14's new note, #249 → **Comment**). Scripts and outputs:
`/tmp/claude-0/s/270675820248/scratchpad/probes/plan-fidelity-r2/` (`tools/ledger.py`, `tools/plan_rows.py`,
`tools/needs.py`, `tools/table34.py`, `tools/adjacent.py`, `tools/sdmap.py`, `tools/plants.py`, `tools/issues.py`,
`tools/issuemap.py`, `tools/sdtext.py`; `moves.txt` lists every row moved).

## Matrix

| Check | Method (script) | Result before fixes | After fixes |
|---|---|---|---|
| (1) every SD in a named commit or needing none | `sdtext.py` (107 `**SD-n —` headings, no duplicate); `sdmap.py` over the plan | 107/107 cited; 93 in a commit row; 14 not (SD-1, 2, 3, 6, 9, 10, 34, 73, 89, 93, 94, 95, 96, 97), each process, a cross-cutting rule (§2.2, §2.4) or slice-level, as round 1 found | unchanged, 0 uncited |
| (1b) every SD changed since `eaee5f7` reflected | `sdtext.py design-eaee5f7.md design-now.md` → 22 SDs changed; word-diffed each | all reflected (SD-4 per row, SD-6 JMH jar, SD-18/33 interrupt check S4/8, SD-25/26/27 plants S4/6–9, SD-31 S5/4, SD-40/41/70 S4/1/13, SD-52 `isSideCall` J2, SD-91 §2.2, SD-92/94 §1.3) except SD-4's "with the test that drives its conformance note", applied to 6 rows only (finding 1) | applied to all 404 rows |
| (1c) non-SD design changes since `eaee5f7` | section diff (33 sections changed) | §10.9 Lincheck test in no commit (another angle added it to S4/9, S4/14 and §2.4 concurrently; I added Lincheck to §1.5's network row and `interleavingTest` to §7's CI estimate); §8.3's new rows built where they break (S4/8, S5/4) | done |
| (2) §7 deletions in named commits, nothing else | §7.1 (26 rows) and §7.2 (12 rows) mapped by hand; plan "delete" phrases read back | all mapped; no deletion outside §7.1/§7.2 but test fixtures and benchmark forms | unchanged |
| (3) every non-`keep` row in exactly one commit, in SD-4's slice | `ledger.py` (457 verdict rows: 171 keep, 167 amend, 117 delete, 2 move; 118 new = 404 to place); `plan_rows.py`; `needs.py` flags each row whose note names code a later commit or another part builds, each read by hand | 404/404 placed once, §3.4 = commit cells; but 41 rows landed before the test their conformance note needs can exist (finding 1), and REDIR-14's new note needs both transports | 404/404 once, §3.4 = cells, 0 slice mismatch, every planned move applied (`plan_rows.py` → 0 missing, 0 duplicate; move-diff → 0 mismatches) |
| (4) closing/comment/not-planned rows mapped | `issues.py` (345 rows; Closes 123, Comment 6, Not planned 8 after #249 moved) + `issuemap.py` | 0 unmapped (Goal lines, §3.5, commit cells, §6) | 0 unmapped; #249's move already carried by another angle |
| (5) body closing block = ledger's | ledger's own `diff` of `Closes` rows vs block; plan §2.3 uses §16's block by reference | equal (empty diff); 3 `#<…>` placeholders (filed-before-S1 issues) | unchanged; block measures 5,442 characters |
| (5b) body fits GitHub's limit (coordinator item 2) | sizes of the body's sources | no bound stated; per-row lists (plants, reproductions, coverage, dispositions) unbounded | §2.3: per-row lists in linked comments, every send gated on a character count < 65536 |
| (6) every §10 test and plant in a commit before or with its code | `plants.py` over §10.6 (136 rules); §10.9's 15 rows; §10.8's 36 rows and §10.5 read by hand | §10.6 136/136 (4 by unambiguous prefix); "Idempotency key once per call" placed in F1, whose test needs Retry; §10.9 absent at round start; §10.8: CALL-1, PIPE-58, OBS-23/26, CALL-9, PLUG-3 … before their named test (finding 1) | 136/136; plant moved to J3; §10.9: 14 rows S4/9, fork row S4/14; every §10.8 row's IDs land with or after its test |
| (7) confirmations with the step they block | header (11) vs §1.1 | 11/11; SD-52's refusal omitted AUTH-42; SD-69 must also block S7/5 once EVT-13 lands there | fixed |
| (8) every precondition the design states | grep "before S1 / before the build / precondition" | SD-91 → P2, SD-94 → P3/P4/P8, SD-96 → P5, §12 → P8, base drift → P7, SD-3/SD-92 (4) → P1; the new Redirect issue already in §1.4 (another angle) | unchanged |
| Round 1's 14 fixes | grep each | all hold (SD-4 per row, D2/D3/D4 split, §7.1 rows, §5 two-way dump check, §3.5, UrlCorpusTest/MonitorRecipeTest, `testOnJdk21` filter, §7.3 "every command", advisory routing, §1.1 refusals, read function, §2.2 rule) | — |

No cell unreached.

## Findings

1. **issue — §3.4 rule 2 and every commit's Spec-rows cell (missed by round 1's cell 3).** SD-4 puts a row "with the
   test that drives its conformance note" (§10.8: "lands with a test that drives its conformance note"), and the plan's
   rule 2 said so, but applied it to six rows; 41 rows landed before that test can be written. Probe:
   `tools/needs.py` flags each row whose note names code a later commit or another part builds; read by hand, the
   true ones: PLUG-2 (503 → retry → 302, the very input that moved CALL-17 to J3), EVT-5 (503 → 302 → 200), CALL-5,
   PLUG-16, PIPE-52, TRUST-3, TRUST-8, XCUT-2, XCUT-16, XCUT-17, RECOV-32, PIPE-37, OBS-44, BODY-38 (need Retry,
   Redirect or Auth together, or a transport: J3); CALL-4, CALL-6, XCUT-1, XCUT-3 (Retry: T1); OBS-45, REDIR-29,
   RETRY-50 (the `redirectRetry`/`standard` scenarios: J5); EVT-2, PIPE-56 (idle-`Monitor` pairs: S7/6); PIPE-55,
   PLUG-10 (the gate on the new engine: S4/15); OBS-23, OBS-26, OBS-32, EVT-13 (`OpenTelemetryTracingTest`,
   `MonitorRecipeTest`: S7/5); CALL-9 (NFR-19's test: J4); CALL-16 (adapter suites: D3); PLUG-11, NFR-20 (contract on
   the built-ins: K2); CALL-1, CALL-7, PLUG-3 (dispatch test, future completion kinds: S4/9); PIPE-41, PIPE-58
   (events: S4/11); PLUG-5 (`requires`: S4/12); CALL-3 (`call.send`: S4/14); XCUT-4 (EngineTest deadline rows: S4/8).
   Fix: rule 2 rewritten to what it applies (first commit where the note's test can be written whole; S4's tests may
   stand in for a slot through the internal slot configuration, as CALL-18 already did; a plugin's own behaviour lands
   with its part or the join; gate notes with their scenario; suites with their suite); §3.4 table regenerated by
   `tools/table34.py` (which reproduced the old table byte for byte first); cells of S4/6, 8, 9, 11, 12, 13, 14, 15,
   S5/3, R1, T1, A1, L1, L2, F1, F2, J3, J4, J5, S7/2, 4, 5, 6, K1, K2, D3 updated; J3's work names the cross-part
   rows, J5's the `redirectRetry` class count, S4/11 the dispatch test's event rows; the "Idempotency key once per
   call" plant moved F1 → J3; S6 shared facts add §7 (CALL-4/6 Retry, CALL-15 Auth); §3.3's XCUT-16/XCUT-17 example,
   false once both land in J3, replaced by the general statement (`tools/adjacent.py`: no other cross-part adjacency at
   `a204323` but REDIR-28/AUTH-1 in Appendix C, which S4's TRUST rows separate); §8's SD-4 correction text updated.
2. **issue — REDIR-14 (design change during the round).** The ledger's new note ("on every transport") needs S5's
   transports, absent from the Redirect part. Fix: REDIR-14 → J3 with "REDIR-14's row on both reference transports";
   §3.4's last paragraph names this as the example of a note change moving a row. P1 now says PAGE-19 uses the
   resolution function R1 writes (SD-59's new "one internal function").
3. **issue — §1.1.** SD-69's EVT-13 now lands in S7/5: Blocks "S7 commits 2, 4 and 5", Meanwhile "1, 3, 6", refusal
   "EVT-13 not added" (a new row is not added, not "as at base"); S7 Entry says so. SD-52's refusal now names AUTH-42
   (A2) and TRUST-8 (J3), each applied without its waiting part. Rule 2's "refused, it stays as at `a204323`" was wrong
   for "waits on SD-n for" rows and new rows; it now cites spec ledger §2's header.
4. **issue — §2.3 body size (coordinator item 2).** Fix: the body's Test plan keeps commands, gate values and counts;
   each per-row list is a linked comment, split under the limit and kept to the head; every send gated on a character
   count; the closing block alone measures 5,442 characters (`python3 -c … len(open(f).read())` on ledger §16's block,
   2026-12-16). "The Test plan" is defined as the section with its comments, so the plan's other references hold.
5. **nit — §1.5, §7, §2.4.** Lincheck 4.0 added to the Maven Central row; `interleavingTest` (capped at 60 s by §2.4)
   added to §7's CI estimate ("about two minutes, three with the rest"); the plant step names §10.9's defects.
6. **nit — §3.4 intro.** "applied to the spec ledger at `ccf8eb4`" → as of REDIR-14's amendment (2026-12-16); counts
   paragraph says the counts are those of `ccf8eb4` still.

Coordinator item 1 (Lincheck commit row): found already placed by another angle during the round (S4/9 adds
`interleavingTest` and Lincheck to `gradle/libs.versions.toml`, 14 rows; S4/14 the fork row); checked against §10.9
(15 rows, one fork row) and completed with §1.5 and §7.

## Not fixed

- None. Judgement recorded: notes quantified over the whole engine grid ("every phase", "every hostile row": PIPE-57,
  ASYNC-3) stay in S4 with J3's slot columns extending the same tests; notes naming a specific plugin input moved.

## Needs maintainer confirmation

None new.
