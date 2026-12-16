# design-r6 / plan-r3 — completeness-traceability (design, ledgers), fidelity-coverage and process-shipping (plan)

Start `5290649`; the coordinator committed `de25a2e` and `4a55303` during the round, which carry my edits up to that
point; the rest are uncommitted in the working tree. Other reviewers edited concurrently (every edit by a small unique
anchor after a fresh read). Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/completeness-traceability-r6/`
(re-run of round 5's ID/SD/M/B checks; round 2's `plan_rows.py`, `plants.py`, `issues.py`, `issuemap.py`, `sdmap.py`,
`subj.py`).

Skills loaded: `large-changes.md` (whole), `claims-and-process.md` (whole), `java-sdk-shipping-prs` whole (SKILL.md,
`commits-and-prs.md`, `closing-issues.md`, `merging-main.md`, `subjects.py`).

## Assignment 1 — one recommendation for the credential leaks

Done. The documents now state one recommendation: the five leaks (M13, M15, M17's two, M19) are **public issues**, filed
by `CLAUDE.md`'s "Filing issues", with issue-ledger rows and `Closes` lines like any defect; private draft advisories are
the stated alternative; **SD-94 needs maintainer confirmation** and is in the design header's list (now 12).

Facts re-probed today: repo public (`gh api repos/dexpace/java-sdk --jq .private` → false); PVR off (`{"enabled":false}`);
0 releases; no tags; `0.0.1-alpha.1`; no `sdk-*` on Maven Central; `a406a72` earliest `ıbm` commit, on
`origin/claude/festive-volta-g6jd3q`, now the head of open draft #553.

Records updated (grep for `privately|reported that way|unless the maintainer decides otherwise|design's default` → only
the alternative's own wording remains):
- Design: header list (+SD-94); SD-40 ("reported … as a draft security advisory … which no keyword closes" → "filed");
  SD-92's leak paragraph (public issues take outcomes 1/none by route; the advisory rules kept, scoped to SD-94's
  alternative); SD-94 (public issues, the reasons, the mark, the alternative). SD-31 already said "filed … (SD-94)" —
  now literally true; no change. Design §1.4 states no channel; no change.
- Issue ledger: Proof paragraph (advisory quoting rule scoped to the alternative); "Issues the design files before S1"
  (leaks are issues, **Closes**, or **Closed already** under route A; the confirmation mark); §16 intro, five new
  `Closes #<filed before S1: …>` placeholder lines, the advisory list line removed and moved into the refusal paragraph.
  §15 counts unchanged (the leak issues have no rows until filed; re-derived: 345; 123/95/69/44/8/6; 6 confirmation
  rows). Spec ledger: mentions no channel; no change.
- Plan: P3; §1.1 (twelve; SD-94 row); §1.3 (default stated as SD-94's, advisories the alternative, #553 added to the
  public-probe fact, reproductions quoted publicly unless the alternative); §1.4 (leak issues filed by its rules, labels,
  outcomes); §1.5 `gh` row; §1.7 and §2.3 ("P3's and P4's issues"); §2.3 closing block; §6 step 1; §8 decided-here and
  corrections entries. Closing block re-measured: 5,442 → **5,864** characters (python command in §2.3).

Route: the plan's route A recommendation is kept (not in my assignment); every record now says what each route does to
a leak issue (route B: `Closes`; route A: **Closed already**, no line).

## Matrix

| Check | Result |
|---|---|
| Closing block = Closes rows | ledger `diff` exit 0 (123 = 123); every list = its rows (partly done 9, left open 77, out of scope 7, tracking 2, Comment 6, Not planned 8); 123 keyword hits in the block, all `^Closes #N`; 8 `#<…>` placeholders |
| Confirmation marks | header 12 = SD bodies 12 (script per SD body) = plan §1.1 rows 12; ledger rows/sections for each (SD-94 in "Issues the design files before S1"); spec ledger: NFR-18 waits on SD-6's value; SD-6's excess and SD-94 change no requirement text (checked NFR-*) |
| SD / M / B refs | SD-1…107 defined once; no undefined SD in four documents; M1–M20, M22, M23 defined, every ref resolves; B.1–B.20, every §B ref resolves |
| Requirement IDs | every ID in four documents ∈ `a204323`'s 664 ∪ ledger's 118 new |
| Design § refs | plan/ledger "design §n" all headings; unmatched design § refs are approved-design, product-spec or RFC sections |
| Counts | issue ledger §15 re-derived (unchanged); spec ledger §5 (457 = 171/167/117/2; 118 new) re-derived; closing block 5,864 |
| Session artifacts | push-checklist leak grep over the round's added lines → none; review-word grep → only the build's own rounds/agents |
| Widths | every non-table line added since `344b327` ≤ 120 (one of mine fixed) |
| Plan fidelity: design changes since `344b327` | walked every hunk: header/SD-6 excess (F3), M23 (S4 exit 184 B), SD-21/55 bound-call give-up (J2, done concurrently; nit F6), SD-25/26/27 (§10.9 rows in S4 c9/c14), SD-33 region-end check (S4 c8, concurrent), SD-45 registration, SD-59 resolver (R1, P1; corpus via `URL(root, spelling)` until R1, concurrent), §8.3/§10.3 Proxy-Authorization (S5 c4), #249/#540/#459 (§3.5, §1.1, §6), query-only Location issue (§1.4), §10.6 new plants, §10.7 task list, §11 CI time (§7) — all reflected |
| Spec rows placed | `plan_rows.py`: 404/404 once, §3.4 = commit cells, 0 slice mismatch (one `SD-52` parse artefact) |
| §10.6 plants | 136/136 placed (4 by prefix, confirmed by grep) |
| Closing/Comment/Not planned rows | 0 unmapped |
| SDs | 107/107 cited; the same 14 process-level SDs as round 2 outside commit rows |
| Subjects | 87, all equal their stated counts, form ok, longest 69; title 60, 67 with ` (#554)`, 69 with five digits |
| Tracker | `is:issue created:>=2026-12-16` → 0; issues updated since the ledger's reading → none (only PR #553) |
| Round-5 unreached (plan-r2 process Q2) | keyword-link cap: web search finds none documented (a ten-issue cap is for manual sidebar links); docs.github.com is outside this network; the plan's after-merge state read covers a shortfall |

## Findings

1. **issue — design SD-94/SD-92/SD-40, issue ledger, plan §1.3 (text from `eaee5f7`, plan's from `c7a32e1`).** Two
   documents recommended different channels. Fixed as assignment 1 (reworded; net about +6 design, +6 ledger,
   +6 plan lines).
2. **issue — plan P5, P9 (`eaee5f7`, `eb9c06e`).** #553 is open as a draft from the design branch: P9's "printed nothing
   on 2026-12-16" is false now (it prints 553), and P5 would have a builder open a second docs pull request on the same
   four files beside it. `subjects.py --pushed origin/claude/festive-volta-g6jd3q 553 "<#553's title>"` → exit 0, `pushed
   commit: 73 characters` (disclosed, not refused). Fixed: P5 says #553 (that history, a branch outside
   `type/short-desc`) is closed unmerged once P5's pull request opens, which names it; P9's fact restated; §8 line.
   **question for the coordinator**: if #553 is meant to be P5's pull request, P5 instead needs its body to disclose the
   73-character pushed subject and to state the branch-name departure.
3. **issue — plan §1.1 SD-6 row (`5290649` changed the design).** Round 5 added "the calls over a non-blocking transport
   that exceed it" to SD-6's confirmation, whose refusal makes a sync caller call `execute` (SD-33), built in S4 commit 9;
   the plan blocked only S4 commit 15. Fixed: blocks S4 commit 9 (excess) and 15 (margin); refusal stated.
4. **issue — issue ledger §16 check (`b8cee26`).** Its text checks the body "after each body edit" but both `diff`
   inputs read `$F`: probed, a one-line body passes (exit 0); with the body as second input, 123 lines differ. The plan
   only worked around it in prose. Fixed in the ledger (`B` the body file, `B="$F"` for the block); plan §2.3 and §5
   step 7 shortened to cite `B`.
5. **nit — design SD-93, plan §2.3, issue ledger (`e70d378`, `b8cee26`).** "#553" as this build's number: #553 is now
   the docs draft. Design: "67 with a three-digit ` (#N)`"; plan: 554 derived (`gh api … issues?…per_page=1` → 553);
   ledger: the "expected number (#553)" clause removed (the design no longer cites it).
6. **nit — design SD-31 (`b8cee26`).** "`proxyAuthenticator`, `tunnel` finds only #397, #278, #215, #290": the search now
   also returns the closed docs issue #109. Added.
7. **nit — plan J2 (`de25a2e`).** RETRY-46, a new row, listed without "new". Fixed.

Counts: 4 `issue:`, 3 `nit:`, all fixed. Net lines about: design +7, issue ledger +8, plan +8.

## Needs maintainer confirmation
- SD-94 (new in the header): leaks as public issues; alternative private draft advisories.

## Unreached
- None in my matrix but the named environment limits: GitHub writes (REST write forms) and docs.github.com (outside
  this network); `r8Run` (Google's Maven host) is not in my angle.

## Skills
- `closing-issues.md#closing-sidebar-link` and `large-changes.md#re-search-the-tracker-before-the-build` Probes need
  GraphQL (refused here); already recorded in earlier rounds, not filed (no GitHub writes this round). The skills
  helped: `limitation-stated-where-it-lives`, `pushed-subject-is-disclosed` and `closing-issue-fixed-upstream` decided
  findings 1, 2 and the route wording.
