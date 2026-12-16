# design-r7 / plan-r4 — completeness-traceability (design, ledgers), fidelity-coverage and process-shipping (plan)

Start `d32af9c` (round 6 started at `5290649`). All edits uncommitted in the working tree, each by a small unique
anchor after a fresh read; other round-7 reviewers edited the same files concurrently (SD-30's connect interrupt,
SD-59's `////h/p`, a new §10.3 row and §10.6 plant, the issue ledger's SD-59 issue text); no collision with mine.
Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/completeness-traceability-r7/` (round-6 diffs per document,
`pr553-body.md`, `block.txt`, `verd.tsv`/`new.tsv`, `plants.tsv`, `issues.tsv`, `subjects.tsv`, `runs.tsv`,
`build-steps.tsv`, `uri/R.java`); round 2's `plan_rows.py`, `plants.py`, `issues.py`, `issuemap.py`, `subj.py` rerun.

Skills loaded: `large-changes.md` (whole), `claims-and-process.md` (whole), `java-sdk-shipping-prs` whole (SKILL.md,
`commits-and-prs.md`, `closing-issues.md`, `merging-main.md`; `subjects.py` run under Python 3.13, 3.14 being absent).

## Matrix

| Check | Result |
|---|---|
| A1: every record of the advisory alternative | design SD-92, SD-94; issue ledger Proof paragraph, "Issues the design files before S1", §16 refusal line; spec ledger (none: `grep -niE 'advisor|leak|SD-9[246]'` finds no channel); plan P3, §1.1 SD-94 row, §1.3 (fact 2, the alternative, route B, reproductions), §2.3 closing block, §6 step 1, §8 decided-here and corrections — all now say what an advisory can do (temporary private fork for the fix, a CVE identifier) and cannot (keep a description or probe private); no privacy promise left (`grep -niE 'before it is published|published by P5|identifier alone|no public text|outside the tracker|go public alone|no later than|discloses it|published advisory'` → only §1.1's unrelated "no later than that step") |
| A1 fact behind it | `gh api repos/dexpace/java-sdk --jq .private` → false; the design on `claude/festive-volta-g6jd3q` via the contents API holds 44 matches of `ıbm`/`B\@A`/`Proxy-Authorization`; `pr-553-evidence/probes/security-r*` is on GitHub too; PVR `{"enabled":false}`; `security-advisories` → 0 |
| A2: #553 in P5 | evidence deletion, its `git ls-files pr-553-evidence \| wc -l` → 0 check, the after-merge `ls-tree` checks, both departures, the squash body, title 66 with ` (#553)` — now all in P5 (F2); no other docs PR assumed for the four documents (§1.6, stop rule 1 and §8's docs PRs all follow P5's merge) |
| Closing block = Closes rows | the ledger's own `diff` (`B="$F"`) exit 0, 123 = 123; Referenced 95 = the four lists' union (9 + 77 + 7 + 2); Comment 6 and Not planned 8 equal their lists; 345 rows, no duplicate |
| Confirmation list | header 12 = SD bodies 12 (SD-82 sits inline in SD-81's paragraph) = plan §1.1 rows 12; SD-6's three excesses in header, SD-6, §3 row 19, §6.2.3, §11, Appendix A row 5, issue ledger #525, plan §1.1 and S4's Entry; NFR-18 waits on the margin only, the excesses changing no requirement text |
| SD / M / B / requirement refs | SD-1…107 once each; M1–M20, M22–M24, B.1–B.20; no undefined SD, M or §B in any document; every requirement ID ∈ `a204323`'s spec ∪ the 118 new |
| Design § refs from plan and ledgers | every "design §n" resolves to a heading; plan bare §refs are its own sections, the product spec's or RFC 9110's |
| Counts | issue ledger §15 (123/95/69/44/8/6; verdicts 77/69/66/54/35/17/14/7/3/2/1 = 345); spec ledger §5 (171/167/117/2 = 457; 118 new; 664 base rows) by its own commands; closing block 5,866 (F3); CI `Build` step 55–280 s, median 163 s re-derived over 73 runs (F4) |
| Session artifacts | push-checklist leak grep over the four documents and #553's body → none; review/agent/session hits are `.claude` paths, Kover's agent, JUnit's launcher session and the build's own reviews |
| Widths | every non-table, non-fence line ≤ 120 but five pre-existing unbreakable spans/commands |
| Plan fidelity, round 6 → plan | SD-6 excesses (§1.1, S4 Entry); M24 (no gate, §1.1); SD-21/55 bound-call give-up (J2); SD-24 interceptor without a frame (S4 c8 by SD-24); SD-27 bound-call abort (S4 c14's bound-call plant) and `tryLock` exit (S4 c9, §10.9 plants); SD-30 direct `execute` (S5 c2); SD-31 no-tunnel route (S5 c4 plant); SD-40/92/94 (§1.3, §1.4); SD-59 (R1 plants 1 and 3, P1 plant 2, unresolvable-target plants, J3's REDIR-14 contract row, §1.4 issue); §6.2 interrupt rows (S4 c8, J3); §6.2/§6.17/§11 timings (§2.4, §4, §7); §10.5/§10.6/§10.9 (J3, P1, S4 c9/c14); PIPE-59, REDIR-14, PAGE-19, TRUST-8, CALL-4 rows placed — all reflected in a named commit |
| Spec rows placed | `plan_rows.py`: 404/404 once, §3.4 = commit cells, no slice mismatch (one `SD-52` parse artefact) |
| §10.6 plants | 139/139 placed (4 by prefix, confirmed by grep), the concurrent "OkHttp's connect `InterruptedException` is classified" included |
| Closes/Comment/Not planned → commit | `issuemap.py`: 0 unmapped |
| Subjects | 87 in the plan, each equal to its stated count, form ok, longest 69; build title 60, 67 with ` (#554)` (553 is the latest number), 69 with five digits; #553's title 66 with ` (#553)` |
| #553's own process | no label; no closing keyword (`grep -noiE` → none); leak grep → none; CI `build` success at `d32af9c`; `subjects.py --pushed` → two pushed subjects over the cap (F2) |
| Tracker | `is:issue created:>=2026-12-16` → 0; issues updated since the ledger's 12:45 reading → only #553; open PRs → 553 alone (P9 holds) |
| Round-6 unreached | none in my angles but the environment limits below |

## Findings

1. **issue — design SD-92 and SD-94, issue ledger (Proof, "Issues the design files before S1", §16), plan P3, §1.1,
   §1.3, §2.3, §6, §8.** The advisory alternative promised that no leak description or `a204323` result would go
   public before an advisory is published (and that each is published no later than P5's merge, M19 "may go public
   alone", texts handed over "outside the tracker"); the design, on #553's public branch, already describes each leak
   with its probe, and `pr-553-evidence/` holds the probes. Text from `0cabe0e`, `eaee5f7`, `c7a32e1`, `ac4e488`,
   `53c7e6e`, `de25a2e`. Fixed by narrowing: every record now says an advisory can coordinate the fix (a temporary
   private fork) and a CVE identifier but cannot keep a description or probe private; the rules that only enforced the
   false privacy were deleted (no quoting ban, no naming ban, no publish-by deadline); reproductions are quoted in
   either channel; the closing block names an advisory "by identifier"; after merge the maintainer records the fix
   and publishes it.
2. **issue — plan P5 (`f6f8aa0`).** (a) "one pushed subject, `eaee5f7`'s … prints it alone" is false:
   `git log --format=%s origin/main..origin/claude/festive-volta-g6jd3q | perl -CS -nle 'print if length > 72'`
   prints `89ee3e6` (74 characters) too, and `subjects.py --base origin/main --pushed origin/claude/festive-volta-g6jd3q
   553 "<title>"` prints both (exit 0). (b) P5 had no step deleting `pr-553-evidence/` (1,620 tracked files) before
   merge. (c) "lists the four 2026-12-16 documents beside the approved design" omits the transport-layer design the
   directory also holds. Fixed: P5 names both over-cap subjects with the command and the revision, puts the evidence
   deletion before #553's last review round (so that round reads the head that merges; `git ls-files
   pr-553-evidence | wc -l` → 0 there), sets the squash body without the over-cap subjects or the evidence folder's
   commits (`squash_merge_commit_message` → `COMMIT_MESSAGES`), and checks after merge
   `ls-tree … docs/superpowers | grep -c 2026-12-16` → 4 and `ls-tree … pr-553-evidence` → nothing (probed on the
   branch: 4 and 0). §8's P5 bullet follows.
3. **nit — plan §2.3 (`de25a2e`).** "measures 5,864": round 6 renamed the SD-59 placeholder line afterwards
   (`ebe17d1`), and the block measures 5,866 at `d32af9c`. Fixed, revision named.
4. **nit — design §6.17 and plan §7 (`5327399`, `89ee3e6`).** "the 73 green runs": the quoted query returns 74 green
   `main` runs; `941cb74`'s run (28973843924) lists no steps, the other 73 give 55–280 s, median 163 s (re-derived).
   Fixed: "73 of the 74 … that list one" (design names the run); the plan's paragraph reflowed to 120.
5. **issue — spec ledger REDIR-18 (`f6f8aa0` added the rule to SD-59).** SD-59 makes a `Location` resolving to an
   empty host unresolvable, "Redirect returns the 3xx (REDIR-18)", and §8.3 lists the break (`a204323`'s `URI.resolve`
   maps `///h/p` to `http://api.example/h/p`, probed, JDK 11), while REDIR-18's amended text listed no empty host and
   PAGE-19's did. Fixed by adding "an empty host once resolved" to REDIR-18 (a concurrent edit already added the site
   to the filed issue's text and cites REDIR-18).
6. **nit — plan §3.4 (`9e2627c`).** "as of RETRY-46's bound-call amendment" predates round 6's REDIR-14/PAGE-19/PIPE-59
   amendments; the rule was re-checked on every row (`plan_rows.py` clean), so the anchor now names `d32af9c`.
7. **nit — issue ledger Proof paragraph.** Ragged after the deletion in F1; reflowed.

Counts: 3 `issue:`, 4 `nit:`, all fixed. Net lines about: design +1, issue ledger −1, spec ledger 0, plan −1.

## For the coordinator (GitHub writes are outside this review)

- #553's body names one over-cap pushed subject; `89ee3e6` (74) must be named too
  (`commits-and-prs.md#pushed-subject-is-disclosed`), and the body may add that the squash body omits the evidence
  folder's commits. `subjects.py` refuses what a push adds, so the push carrying `89ee3e6` did not run behind it.

## Needs maintainer confirmation

Unchanged list of 12; SD-94's alternative is restated, not re-decided.

## Unreached (environment limits)

- GitHub writes: #553's body (above). GraphQL is refused, so `closingIssuesReferences` and the opening-body diff of
  `scope-settled-by-the-second-round` stay unrun. The CVE and private-fork capabilities rest on GitHub's documented
  advisory endpoints, not on a write probe. `python3.14` is absent (`subjects.py` ran under 3.13); `r8Run` is not in
  these angles.

## Skills

`pushed-subject-is-disclosed` and `subjects.py` found F2(a) (the script ran correctly under Python 3.13);
`large-changes.md#changed-decision-updates-every-record` drove F1's sweep. The `closing-sidebar-link` Probe still needs
GraphQL, as recorded in earlier rounds; nothing new to file.
