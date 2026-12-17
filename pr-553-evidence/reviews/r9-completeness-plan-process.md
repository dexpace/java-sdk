# Round 9 Review Report — Completeness, Plan, and Claims & Process (PR #553)

- **Reviewed tree:** detached worktree `229f07a` (`Merge branch 'main' into claude/festive-volta-g6jd3q`, merging `origin/main` `d83be59` #554 into PR #553 head `eb6fc0e`)
- **Angles owned:** `completeness-traceability` (design + issue ledger + spec ledger); `plan` `fidelity-coverage`, `process-shipping`, `executability-sequencing`; `claims-and-process` (PR #553 body, commit subjects, `origin/main` move to `d83be59` #554)
- **Loaded skills & rules:**
  - `CLAUDE.md`
  - `.claude/skills/java-sdk-reviewing-prs/SKILL.md` + `references/claims-and-process.md`
  - `.claude/skills/java-sdk-planning-work/SKILL.md` + `references/large-changes.md`
  - `.claude/skills/java-sdk-shipping-prs/SKILL.md` + `references/commits-and-prs.md`, `references/closing-issues.md`, `references/merging-main.md`
- **Verdict:** **2 `issue:`**, **4 `nit:`**, **0 `question:`**, **1 `suggestion:`**. Zero unreached cells.

---

## 1. Findings

### `issue:` (2)

#### I1. Plan §7 and §8 still state `200 invocations` for every `interleavingTest` scenario after Round 8 raised the two-level bound-call scenario to `350`
- **Angle:** `plan` `fidelity-coverage` / `executability-sequencing`
- **File & lines:** `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` L1058, L1122
- **Rule broken:** `large-changes.md#changed-decision-updates-every-record`; `commits-and-prs.md#reread-prose-after-a-redesign`
- **Commit introducing text:** `89ee3e6` (`docs: build the nested-call binding and land #553 as the docs pull request`); left stale by Round 8 commit `eb6fc0e` (`docs: test the port floor, the yielding wait and nested bound calls`), which raised the two-level bound-call scenario to 350 invocations in design §10.9 (L4518), plan §2.4 (L413), and plan §7 CI time (L1076).
- **Proof:**
  - Command: `rg -n '200 invocations' docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`
  - Output:
    - `L1058`: `a §10.9 plant survives its scenario's 200 invocations → its row is not counted, and its scenario is cut to the actors that row needs until the plant fails;`
    - `L1122`: ``[WARN]` lines); the task's name, its 200 invocations per scenario, and S4 commits 9 and 14 as the commits``
- **Attempt to disprove:** Checked whether L1058/L1122 scope themselves to the eleven 200-invocation scenarios. Neither does: L1058 is the S4 failure trigger for every §10.9 plant, and L1122 summarizes the plan's §2.4 decision for `interleavingTest`. Under L1058 as written, a builder testing the two-level bound-call scenario (whose plants fail at 142 and 171, §B.20, budgeted at 350 with half-count check 175) is given the wrong cap.
- **Smallest convergent fix:**
  - L1058: delete `200 ` → `a §10.9 plant survives its scenario's invocations`.
  - L1122: replace `its 200 invocations per scenario` with `its per-scenario invocation counts (§2.4)`.

#### I2. Plan §3.5 omits 9 `Closes` issues from `Goals ∪ §3.5` despite claiming to deliver every remaining `Closes` / `Comment` / `Not planned` row, and pins `e32a1fe` while reflecting `#249`'s later change
- **Angle:** `plan` `fidelity-coverage`
- **File & lines:** `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` L606–618 (and S6 J3 L820 citing `reproductions at base for every issue S6 closes (§3.5)`)
- **Rule broken:** `claims.md#pr-claims-match-evidence`; `large-changes.md#changed-decision-updates-every-record`
- **Commit introducing text:** `d91b5c1` (`docs: make the plan's checks reach what they claim`) and `53c7e6e` (`docs: align the plan with the repository's shipping rules`); `c7a32e1` (`docs: align the plan's shipping steps and check its closing block`) updated `#249` in L616 to `#249 (closed after merge by a comment)` without advancing L609's `e32a1fe` anchor.
- **Proof:**
  - Command: Python set-difference of all 137 `**Closes**` / `**Comment**` / `**Not planned**` rows in `2026-12-16-pipeline-plugins-issue-ledger.md` against `Goals ∪ §3.5` in `2026-12-16-pipeline-plugins-implementation-plan.md`, plus `git diff e32a1fe eb6fc0e` on verdict/outcome columns of the issue ledger.
  - Output:
    - Ledger action rows: `137` (123 `**Closes**` + 6 `**Comment**` + 8 `**Not planned**`).
    - Missing from both Goals and §3.5 (`9`): `#222`, `#228`, `#237`, `#244`, `#246`, `#260`, `#262`, `#263`, `#268` (all 9 are `**Closes**`).
    - Outcome change since `e32a1fe`: `#249` (`fixed` / `**Closes**` → `partly done` / `**Comment** after merge, recording the decline`), already reflected in L616 while L609 still says `Applied to the issue ledger at e32a1fe`.
- **Attempt to disprove:** Checked whether the 9 issues appear elsewhere in §3. Every one of the 9 *is* named in a commit cell (`#222`, `#228`, `#244`, `#246` in S6 J3 L820; `#262`, `#263` in S7 c5 L840; `#237`, `#268` in S8 P1 L862; `#260` in S8 E1 L863), so none is lost from the build. However: (a) §3.5 L606–607 explicitly claims *"Each slice's Goal names the issues its own decisions close. The issue ledger's other **Closes**, **Comment** and **Not planned** rows are delivered here"*, which is false for these 9; (b) S6 J3 L820 routes base reproductions through `reproductions at base for every issue S6 closes (§3.5)`, which misses `#222`, `#228`, `#244`, `#246` (and `#262`, whose proof is in S6 L1 `LoggingTest` as well as S7 c5); and (c) L609's `e32a1fe` anchor disagrees with L616's `#249`.
- **Smallest convergent fix:** Add the 9 issues to §3.5 (`S6`: `#222, #228, #244, #246 (J3)`, `#262 (L1)`; `S7`: `#262, #263 (5)`; `S8`: `#237, #268 (P1)`, `#260 (E1)`) and update L609's anchor from `e32a1fe` to `00581ff` (the issue ledger's last change).

---

### `nit:` (4)

#### N1. Design §10.5 still calls `#292`, `#294` and `#325` "the issue ledger's rows with no proof" after `00581ff` added probed reproductions to all three
- **Angle:** `completeness-traceability`
- **File & line:** `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` L4239
- **Rule broken:** `commits-and-prs.md#reread-prose-after-a-redesign`
- **Commit introducing text:** `64b9519`; made stale by Round 8 commit `00581ff` (`docs: keep each transport contract row in the commit that owns it`).
- **Proof:**
  - Design L4238–4240: `a moot issue whose input the head cannot express, its whole API deleted with no successor (#292, #294 and #325, the issue ledger's rows with no proof), closes on the deletion, which the PR body names.`
  - `git show 00581ff -- docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md`: replaced `—` in the Proof column of `#325`, `#292`, and `#294` (and `#488`, `#317`) with probed `a204323` reproductions (§B.19).
- **Attempt to disprove:** They still have no *successor test* on the head, only a base reproduction. Calling them "rows with no proof" contradicts their now-populated Proof cells in the issue ledger, though it breaks no build step (`nit:`).
- **Smallest convergent fix:** Delete `, the issue ledger's rows with no proof` on design L4239 (leaving `(#292, #294 and #325)`).

#### N2. Plan S4 commit 14 enumerates 4 of the 5 bound-call plants in design §10.9 row 8, omitting `a refused registration cancels its bound call as cancelled`
- **Angle:** `plan` `fidelity-coverage`
- **File & line:** `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` L740
- **Rule broken:** `large-changes.md#changed-decision-updates-every-record`; `commits-and-prs.md#reread-prose-after-a-redesign`
- **Commit introducing text:** `f05240d` (`docs: make the CI-trim fallback work per interleaving scenario`) added `separately, a refused registration cancels its bound call as cancelled` to design §10.9 row 8 (L4550) and the started-after-abort row to `SidePipelineTest` (design L3075, L4532); `8d0cc1a` updated plan L740's parenthetical without adding it.
- **Proof:**
  - Design §10.9 row 8 (L4550) lists 5 bound-call plants: (1) cascade cancels as cancelled, (2) refused registration cancels as cancelled, (3) region end reads own flags alone, (4) driver reads own flags alone, (5) both read parent's flags and none further up.
  - Plan S4 c14 (L740): `with the deadline row's bound-call plants (the cascade's, which SidePipelineTest's parent-deadline row fails, the region end's, the driver's and the parent-only walk's)` — enumerates 4 and omits #2.
- **Attempt to disprove:** The general noun phrase `the deadline row's bound-call plants` precedes the parenthetical, so a builder reading §10.9 row 8 still sees plant #2; hence `nit:` rather than `issue:`.
- **Smallest convergent fix:** Add `and refused registration's` in L740: `(the cascade's and refused registration's, which SidePipelineTest's parent-deadline rows fail, the region end's, the driver's and the parent-only walk's)`.

#### N3. Plan §2.3 cites `(#554)` as the next pull request number, now taken by merged PR #554 on `origin/main` (`d83be59`)
- **Angle:** `claims-and-process` (`origin/main` move to `d83be59`)
- **File & lines:** `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` L287–289
- **Rule broken:** `merging-main.md#reread-what-cites-a-merged-pr`
- **Commit introducing text:** `de25a2e`, `f6f8aa0`.
- **Proof:**
  - Command: `git diff origin/main...HEAD -- docs/superpowers/ | grep -n '^+.*#554'`
  - Output: `293:+- **Title:** feat!: replace the step pipeline with plugins and one engine (SD-93): 60 characters; with (#554) appended, 67`
  - Command: `gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1' --jq '.[0].number'` → `554` (`chore(skills): add agent environment setup`, merged at `d83be59`).
- **Attempt to disprove:** L289 dates the reading `on 2026-12-16` (true then) and the next sentence says P3/P4 issues take numbers first and `subjects.py` re-measures at opening (valid through 5 digits). Still, on `229f07a` `#554` is a merged PR on `main` and GitHub auto-links `#554` in the rendered plan to an unrelated PR; hence `nit:`.
- **Smallest convergent fix:** Replace `with (#554) appended, 67 (554 is one past ... → 553, ... on 2026-12-16)` with `with a 3-digit (#N) appended, 67` (deleting the hardcoded PR number removes drift), or update to `(#555)` / `→ 554` on 2026-12-17.

#### N4. All four document headers still label `a204323` as ``(`origin/main`)`` after `origin/main` moved to `d83be59`
- **Angle:** `claims-and-process` (`origin/main` move to `d83be59`)
- **File & lines:**
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` L3 (`e70d378`)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md` L3 (`b8cee26`)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md` L3 (`0b54a2c`)
  - `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` L3 (`eaee5f7`)
- **Rule broken:** `large-changes.md#design-against-its-base`; `claims.md#pr-claims-match-evidence`
- **Proof:** `git show --stat d83be59` shows `origin/main` is `d83be59` (`.agents/environment.json`, `.agents/setup.sh`, 2 files, +31 lines), not `a204323`.
- **Attempt to disprove:** Every probe did run at `a204323`, `git diff --stat a204323..d83be59 -- . ':!docs/superpowers'` changes only `.agents/` (zero code, test, build, doc, or skill drift), and plan §1.6 explicitly checks `a204323..origin/main` before S1. Still, writing `` `a204323` (`origin/main`) `` unqualified on a branch merged with `d83be59` calls `a204323` the current `origin/main`; hence `nit:`.
- **Smallest convergent fix:** Drop ` (`origin/main`)` from the four headers (leaving ``**Checked against:** `a204323` `` / ``**Base:** `a204323` `` — deleting the moving-ref parenthetical prevents drift whenever `main` moves).

---

### `suggestion:` (1)

#### S1. Plan §2.3 L310 closing-block size illustration still cites `5,866 by it at d32af9c` (now `6,206` at `d31ad72`)
- **File & line:** `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` L310 (`1ad9c85`).
- **Evidence:** Measured by plan L309's exact Python command: `5,866` at `d32af9c` (so literally true as pinned — no defect), `6,206` at `d31ad72` and `eb6fc0e` after Round 8 added 3 placeholder lines (`864b6ae`, `d31ad72`). Updating to `6,206 by it at d31ad72` aligns with §3.4's `d31ad72` anchor.

---

## 2. Verification Matrix (All Cells Reached)

| Cell | Scope | Commands / Checks Run | Result |
|---|---|---|---|
| **Cell 1a** | Every Round 8 hunk (`4ade8be..eb6fc0e`) read deep | `git diff 4ade8be eb6fc0e -- docs/superpowers/` (1,168 lines read in full across 4 chunks) | Complete; surfaced **I1**, **N1**, **N2** |
| **Cell 1b** | Broad sweep of all moved facts across all 4 docs | Sweeps for `canSend`, `TRANSPORT-38`, `SSE-31`, `PIPE-59`, `TRUST-8`, `SD-45` hook, `SD-52` committed side response, `SD-26`/`SD-27`/`SD-33` bound calls & `350`/`175`/`200`, `SD-30` connect interrupt, 7 vs 5 credential leaks, `M16`, raw `Location`, `552 B`/`296`/`136` vs `536`/`280`/`120`, CI trim wording, `updateAndGet` grep, §10.5 `Lookalike host` (disproved: S4 c13 tests matrix `lookalike hosts` via ATTEMPT hook; 302 row runs in S6 J3) | Clean except **I1** (L1058, L1122 `200 invocations`), **N1** (`#292/#294/#325`), **N2** (refused-registration plant) |
| **Cell 2a** | Issue ledger §15 & §16 counts, closing block `diff`, placeholders, char length | Exact §15 bash commands → 345 rows, exact verdict/how-it-closes/6-confirmation-row match; exact §16 `diff` (`B="$F"`) → `rc=0`, empty output; 11 placeholders verified (7 leaks + M18 CONNECT 407 + SD-30 + SD-59 + SD-91); closing block length `6,206` at HEAD vs `5,866 at d32af9c` | Clean (**S1** for L310 anchor) |
| **Cell 2b** | Spec ledger §5 counts, 3 selections, §4.1 contradictions, revision anchor | 458 rows (171 keep / 168 amend / 117 delete / 2 move); exact selections 311 + 94 + 53 = 458 (0 overlap, exact match); per-prefix table 0 mismatches; 119 new rows (exact per-prefix match); Appendix C 664 − 117 + 119 = 666; §4.1 27 rows (26 resolved, #26 left open); `git log d31ad72..eb6fc0e -- ...spec-ledger.md` → empty (anchor `d31ad72` exact) | Clean |
| **Cell 2c** | Plan §3.4 row placement, slice commit tables, Rule 2 floor (`designcol`-style) | All 406 non-keep + new rows placed once in §3.4 and once in S1–S9 commit tables (exact 1-to-1 match; verified S7 c3 escaped-pipe row directly). Rule 2 floor holds for all R8 rows (`TRANSPORT-38`, `SSE-31`, `REDIR-18`, `PAGE-19`, `PIPE-59`, `TRUST-8`) and existing rows (note: `TRUST-4` cites `SD-43` as cross-ref and `PIPE-45` cites `SD-13` for no-`close()` which lands in S4 c8 — both conformance tests run whole in S4) | Clean |
| **Cell 2d** | Cross-references: SD-1..107, M1..M24, §B.1..B.20, design § refs, req IDs, 12 confirmation decisions, Plan §3.5 | All 107 SDs defined and referenced validly; M1..M20, M22..M24 (M21 retired in `ccf8eb4`, 0 stale refs); §B.1..B.20 all defined; 0 broken `design §X` refs; all 285 design req IDs covered in spec ledger; exact 12 confirmation decisions (`SD-3, 6, 31, 47, 52, 58, 60, 69, 80, 82, 94, 98`) match across design header, body, and plan §1.1. Plan §3.5 check surfaced **I2** | Clean except **I2** |
| **Cell 2e** | Plan §10.6 & §10.9 plants placement, deferrals at both ends, commit subjects & sequencing | All 142 §10.6 plants found in plan; only quote outside §10.6 explicitly cites §10.3 (`arm the AsyncTimeout with remaining() unrounded`, verified in §10.3); all 22 S4/S5/S6/S8 cross-commit deferrals verified at both ends; all 59 table commit subjects + inline subjects pass Conventional Commits, exact char counts (max 69 ≤ 72), no sequencing violations | Clean except **N2** (§10.9 row 8 refused-registration plant) |
| **Cell 3a** | `origin/main` move to `d83be59` (#554), tracker/PR state | `git show d83be59` (only `.agents/environment.json` & `.agents/setup.sh`, 0 code/doc/spec/skill drift); `issues?state=all&per_page=1` → `554`; open PRs → `[553]`; issues created `>= 2026-12-16` → PR #553, PR #554 only (0 new issues) | Surfaced **N3** (`#554` in plan L287), **N4** (headers) |
| **Cell 3b** | `subjects.py`, commits `864b6ae..eb6fc0e`, PR #553 body, GraphQL, leaks, 120-char width, `r8Run`/M12 | `subjects.py --base origin/main --pushed origin/claude/festive-volta-g6jd3q 553 "docs: add the pipeline plugins system design and build plan"` → exit 0 (title 66 chars with ` (#553)`, 107 non-merge commits, only the 2 disclosed pushed commits `eaee5f7` 73 & `89ee3e6` 74; all 7 commits `864b6ae..eb6fc0e` are 57–67 chars). PR #553 body verified sentence by sentence against `eb6fc0e`: 0 labels, `closingIssuesReferences` = `[]` (GraphQL works in this VM), 0 closing keywords, CI `build` = `SUCCESS`, `MERGEABLE`, `pr-553-evidence/` outside Gradle projects and tracked for pre-merge deletion in draft Test plan. 0 session-artifact leaks in docs/commits/PR body. 120-char prose width: 0 wrappable violations (only 2 unavoidable single-token lines: design L1552 regex, L1819 skill link). All 27 `r8Run` mentions & M12 properly revision-/environment-scoped or conditional on §1.5 | Clean |

---

## 3. Skill Feedback (`CLAUDE.md`, "Skills")

All three loaded skills (`java-sdk-reviewing-prs`, `java-sdk-planning-work`, `java-sdk-shipping-prs`) worked cleanly and had no wrong rules or broken scripts in this run: `subjects.py` ran cleanly on `python3.14`, `merging-main.md#reread-what-cites-a-merged-pr` caught **N3** (`#554`), and `large-changes.md#changed-decision-updates-every-record` caught **I1**, **I2**, **N1**, and **N2**.
