# design-r8 / plan-r5 — completeness-traceability (design, ledgers), fidelity-coverage and process-shipping (plan)

Start `4ade8be` (round 7 started at `d32af9c`). The coordinator committed mid-round (`f49a0a1`, `cd1633c`, `f05240d`,
`b77e035`); every edit below is in `b77e035`, each by a small unique anchor after a fresh read. Concurrent edits by
other angles in the same files (SD-26's abort rule, SD-45's `asTransport()` hook with its §10.9 plants and plan c14
cell, M16 and the raw `Location` record as leak issues, SD-59 port 0, plan S5 c2's contract-row list, §4/§11's
per-scenario trim): no collision; I re-ran every check below on `b77e035` after them.
Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/completeness-traceability-r8/` (round-7 diffs per document,
`tools/refs.py`, `verd.tsv`/`new.tsv`/`map.json`, `s106.md`/`plants.tsv`, `issues.tsv`/`issuemap.tsv`, `subjects.tsv`,
`pr553-body.md`, `block*.txt`, `prefix-*.txt`, `appB.md`, `uri/L.java`); round 2's `plan_rows.py`, `plants.py`,
`issues.py`, `issuemap.py`, `subj.py` rerun.

Skills loaded: `large-changes.md` (whole), `claims-and-process.md` (whole), `java-sdk-shipping-prs` whole (SKILL.md,
`commits-and-prs.md`, `closing-issues.md`, `merging-main.md`); `subjects.py` run under `python3.14` (present now).

## Matrix

| Check | Result |
|---|---|
| Closing block = Closes rows | ledger §16's own `diff` (`B="$F"`) exit 0 at `b77e035`, 123 = 123; Referenced 95 = 9 + 77 + 7 + 2; Comment 6 and Not planned 8 equal their lists; 345 rows, no duplicate; placeholders: seven leak lines = the seven leak issues of "Issues the design files before S1" = "seven" in ledger §16 (twice) and plan §1.4; block 6,206 chars (`python3 … len(...)`), plan §2.3's "5,866 at `d32af9c`" still true of that revision |
| 12-decision list | header 12 = SD bodies 12 (SD-82 inline in SD-81's paragraph; SD-94's mark wraps a line) = plan §1.1 rows 12; issue ledger names all 12; spec ledger's "waits on" covers only requirement-changing ones (SD-6, 31, 52, 58, 69, 82, 98), as its §2 header defines |
| SD / M / B / requirement refs | SD-1…107 defined once each (`\*\*SD-n —` anywhere); M1–M20, M22–M24; B.1–B.20; no undefined SD, M or §B in any of the four; requirement IDs in all four ⊆ `a204323`'s 664 ∪ the 118 new (none unknown) |
| Design § refs | every "design §n" in the ledgers and plan resolves to a heading; the design's bare §refs that do not are approved-design, RFC or product-spec sections by context |
| Counts re-derived | ledger §15 (345; 77/69/66/54/35/17/14/7/3/2/1; 123/95/69/44/8/6; 6 by `if SD-`); spec ledger §5 (457 = 171/167/117/2; 118 new by prefix; per-prefix table equal to a re-derivation, `diff` exit 0; contradictions 27 — **F1**); §10.9 twelve scenarios (enumerated: 12) in design §10.9, §11, B.20 and plan §2.4, §7; "at most 100" = B.20's own-flags plant; 47–50 s = B.20's 46.7–50.0 s; plan §7's 235–280 s and 350–395 s = 163 or 280 s + (20–45) + (50–70) s, rounded; §6.17's "about 14 s" for SD-5's 13 scenarios |
| Session artifacts | push-checklist leak grep over the four documents and #553's body → 0; commit messages `origin/main..b77e035` → 0; other hits are `.claude` paths, Kover's agent, a JUnit launcher session, the build's own slice reviews, a "session cookie" |
| Widths | two pre-existing unbreakable lines over 120 (design SD-58's `git grep` evidence, SD-74's skill path), counted in characters (`perl -CSD`) |
| Plan fidelity, round 7 → plan | SD-26 drivers (S4 c8 `SyncDriver`, via SD-1's S4 row "the engine and both drivers"); SD-27 lock loop (S4 c6/c9, §10.9 prior-flag plant split c9/c14); SD-30 connect `InterruptedException` (S5 c2: text, plant, §10.3 row); SD-33 any-depth (c14's region-end plant); SD-59 (R1: six-plant rule's 1st/3rd–6th and the redacted-log plant; P1: 2nd and 4th; §6.8, §6.10 rows); SD-91's REDIR-28 carve-out (plan §1.2, S10 c6 "SD-91's list"); §6.2's `timeout` row and SD-33's fifth plant (c8); §6.7's parent-deadline row (c14); §10.3 rows (c2; REDIR-14's in J3); §10.5 lookalike row (S4 c13 for the hook half, J3 whole); §10.9's two new scenarios and plants (c14); §11 and §6.17 times (plan §4, §7); advisory wording (P3, §1.1, §1.3, §2.3, §6, §8) — all in a named commit |
| Spec rows placed | `plan_rows.py`: 404/404 once in §3.4 and once in a commit, slices agree (one `SD-52` parse artefact); a keyword sweep of every placed row's conformance note against the commit introducing what it names flagged 14, all clear on reading (CALL-18-style stand-ins, transport-level 302/407, AUTH-30's §10.8 test needing no Logging); the nine rows round 7 changed or moved (REDIR-14/18/28, PAGE-19, PIPE-59, SEAM-24, OBS-37/39, AUTH-41) read against their conformance: each in the first commit that can test it |
| Plants placed | §10.6: 139 rules, 135 by name, 4 by prefix (each confirmed); every plant name the plan quotes resolves to a §10.6 rule; §10.9: every plant (incl. round 7's region-end, entry `lock()`, cascade, and the concurrent SD-45 ones) in c9 or c14 by the plan's split |
| Issues → commit | `issuemap.py`: 137 Closes/Comment/Not planned, 0 unmapped; filed-before-S1 issues map through plan §1.4's Outcome column |
| Plan subjects | 87, each equal to its stated count, form ok, longest 69; #553's title 59 (66 with ` (#553)`); build title 60 (67 with ` (#554)`; 553 is the latest number) |
| Prescribed command (plan §2.4, round 7) | `git grep --untracked -nwE 'getAndUpdate\|updateAndGet\|getAndAccumulate\|accumulateAndGet' -- sdk-core/src/main` at `a204323`: exit 1, nothing; with a planted `a.updateAndGet { it or 1 }` and `getAndAccumulate(1) {…}`: both named, exit 0; the `updateAndGet\(` form misses the trailing lambda, exit 1 — as the plan says |
| #553 subjects | `python3.14 …/subjects.py --base origin/main --pushed origin/claude/festive-volta-g6jd3q 553 "<title>"` → exit 0, two `pushed commit` findings, `89ee3e6` (74) and `eaee5f7` (73), 100 own subjects at `b77e035` (= `git rev-list --count --first-parent --no-merges … --not origin/main`); both named in #553's body and plan P5 |
| #553 process | no label; no closing keyword (`closing-sidebar-link` regex → none); no sidebar link (REST, below); no conflict with `main`; CI `build` success at `4ade8be` and `f49a0a1`; leak grep on title, body and messages → none; squash settings `COMMIT_OR_PR_TITLE` / `COMMIT_MESSAGES`, as P5 says; open PRs: #553 alone; issues created ≥ 2026-12-16: 0 |
| #553 body claims | read sentence by sentence on `b77e035`: two Test plan items fail (coordinator, below) |
| Round-7 unreached cells | `python3.14`: reached (present). GraphQL: still refused; `closingIssuesReferences` reached by REST instead (issues/553, /552, /524 timelines hold no `connected` event, which GitHub's `issue-event-types` docs define as a manual link); `scope-settled-by-the-second-round` has no member (no closing keyword in the body). Advisory capabilities: reached read-only — `POST /repos/{owner}/{repo}/security-advisories/{ghsa_id}/forks` in `github/rest-api-description`'s changelog and "Request CVE" / "temporary private fork" in `github/docs` (code search) |

## Findings

1. **nit — spec ledger §5, "Contradictions resolved: 26 rows" (`2a7fbdc`).** Round 7 added row 27 (REDIR-28 vs XCUT-19,
   OBS-16; `9947a22`), so §4.1 holds 27 rows, 26 resolved by an amendment or deletion; the line quoted no command.
   Narrowed: the line now carries `sed -n '/^### 4.1/,/^### 4.2/p' <this file> | grep -cE '^\| [0-9]+ \|'` → 27, and
   26 resolved. Net 0 lines.
2. **nit — plan §3.4, "applied to every row of the spec ledger at `d32af9c`" (`1ad9c85`).** At `d32af9c` the rule's
   result was wrong for five rows whose conformance text was already there (PIPE-59 in c8, SEAM-24 in D2, OBS-37/39 in
   L1, AUTH-41 in A1), which `7d8b20d` moved; the ledger's rows have not changed since (`git diff --quiet 7d8b20d HEAD
   -- <spec ledger>` exit 0, my F1 edit being no row). Anchor now `7d8b20d`, "its rows' last change". Net 0.
3. **nit — design Appendix B's intro (`e70d378`).** "OpenJDK 8u514, 11.0.33 and 21.0.13 installed", while eight of
   Appendix B's own lines cite 17.0.21 (from `3dd4932`; `java -version` here: 17.0.21.1). Added 17.0.21. Net 0.
4. **issue — an `a204323` defect the design fixes, with no issue and no reason (`9947a22`/`1ad9c85`, SD-30).**
   `OkHttpTransport.execute` lets the `InterruptedException` OkHttp 5's connect throws escape its
   `@Throws(IOException)`, the flag cleared (`CLAUDE.md`'s blocking-call convention). The design fixes it (SD-30, S5 c2,
   §8.3, a §10.3 row and plant) but, unlike M18's `CONNECT` 407 NPE in the same layer, files nothing: not in SD-94's
   list, the issue ledger, plan §1.4 or the closing block (`large-changes.md#found-issue-goes-to-its-mechanism`). #297 is
   another site (`FileRequestBody`'s `ClosedByInterruptException` in `sdk-core`), and §8.3 attributes #297 to "the
   first two" only; four tracker searches (`InterruptedException`, `OkHttp`, `OkHttpTransport interrupt`,
   `fast-fallback`) find none. Fixed by the existing mechanism: SD-94's list, an issue-ledger bullet (**Closes**), a
   closing-block placeholder, a plan §1.4 row (S5 c2 fixes it), S5 c2's cell ("§1.4's issue it closes") and S5's Exit
   reproduction list. Sweep for the class: §8.3's rows citing no `#N` are deliberate changes, or defects traced to an
   issue (M13, M15, M16, M17, M18, M19, RFC 2396, the raw `Location` record); none else. Net: design +1, issue ledger
   +4, plan +1.

Counts: 1 `issue:`, 3 `nit:`, all fixed. Net lines about: design +1, issue ledger +4, spec ledger 0, plan +1.

## Suggestions (no defect)

- §10.5's targets bullet gives the `\` target "Redirect and the paginator send no request"; the M13 lookalikes `ıbm`
  and `İbm` now get the same under SD-59 (`java.net.URI` reads no host from either on JDK 8u514, 11.0.33, 17.0.21 and
  21.0.13, `uri/L.java`; a trailing dot keeps its host). The outcome rule below the axes already computes "not sent",
  so a builder gets it right; saying it beside the lookalikes would match the `\` clause.
- SD-26's yielding wait has no test row or plant, though §B.20 measured a hang without the yield on one carrier
  (testing or concurrency angle's call).

## For the coordinator (GitHub writes are outside this review)

- **issue — #553's body, Test plan item 2** (checked): "Every count in the documents quotes the command that derives
  it and names the revision (`a204323`); every measured claim names its probe in the design's Appendix B." False on
  `b77e035`: measurements stated inline as probed with no Appendix B entry (`grep -cF` in Appendix B → 0 for each):
  SD-30's HTTP/2 and connect probes (`1.5 s hold`, `interrupted before`), SD-59's `////h/p`, `http://h:x/p`, `my_host` /
  `ex%61mple.com`, ports 65536 and 0 and `location.raw`; SD-30's HTTP/1.1 interrupt probe (`3 s` hold) is not there
  either; counts also name other revisions (plan §2.3 at `d32af9c`, §3.4 at `7d8b20d`), and one had no command (F1,
  fixed). Recommended narrowing: "Counts quote the command that derives them and name their revision; measurements
  name their probe, in Appendix B or inline with the versions they ran on."
- **nit — Test plan item 1**: "Documents only: no source, build script or test changes" — the branch adds 26 `.kts`,
  2 `.gradle`, 201 `.java` and 56 `.kt` files under `pr-553-evidence/` (outside the Gradle build; CI passed). Suggest
  "no module source, build script or test changes (the probe programs in `pr-553-evidence/` are outside the build)".
- Skills, to file as `skills:` `enhancement`: `closing-sidebar-link`'s, `scope-settled-by-the-second-round`'s and
  `tracking-issue-state-in-its-body`'s Probes need GraphQL, which these sessions refuse; the REST timeline
  (`gh api --paginate repos/dexpace/java-sdk/issues/<N>/timeline --jq '.[] | select(.event=="connected")'`) answers the
  sidebar-link question. The security angle's round-7 wrong rule (`secrets-leave-only-through-a-redactor`) is still to
  file.

## Needs maintainer confirmation

Unchanged list of 12.

## Unreached

- GraphQL (environment): its probes reached by REST as the matrix says. `r8Run` is not in these angles.

## Skills

`subjects.py` (now under `python3.14`) and `pushed-subject-is-disclosed` confirmed P5 and the body; `run-prescribed-
commands` ran plan §2.4's new grep; `pr-claims-match-evidence` found the body's Test plan overclaim;
`found-issue-goes-to-its-mechanism` found F4. Wrong or missing: the GraphQL-only Probes above.
