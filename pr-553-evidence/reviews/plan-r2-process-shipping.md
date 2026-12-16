# plan-r2 — process-shipping

Document: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` as it stands over `344b327`
(commits `eb9c06e` and `8968821` landed concurrently and carry my first edits), with the design and both ledgers.
Fresh reader. Skills loaded whole: `java-sdk-shipping-prs` (SKILL.md, commits-and-prs, closing-issues, merging-main,
`subjects.py`), `java-sdk-reviewing-prs` (SKILL.md, rounds, later-rounds, readers, claims-and-process),
`java-sdk-planning-work` (SKILL.md, large-changes), `java-sdk-curating-skills` (SKILL.md, recorded-lessons,
rule-format, `skills_lint.py`); `CLAUDE.md`'s "Commits & pull requests", "Filing issues", "Skills";
`api-lessons.md#behaviour-break-needs-bang`. Probes in `/tmp/claude-0/s/270675820248/scratchpad/probes/process-shipping-r2/`
(`clone/`: `git clone -n` at `a204323`, styleguide initialised, python3.13 for the 3.14 scripts; `subj.py`, `spans.py`).

## Round-1 fixes re-checked

F1 (span rule, lint every commit) holds — widened by G4 below. F2, F3 (facts re-probed today: repo public, branch
`claude/festive-volta-g6jd3q` at `344b327` on GitHub, `a406a72` first `ıbm` commit, PVR `{"enabled":false}`, 0 releases,
no tags, `0.0.1-alpha.1`), F4, F5, F6, F7, F8 (part-merge default title also probed: `Merge branch 'part/s6-redirect'
into feat/pipeline-plugins`, two parents), F9 (amended by G1), F10, F11, F12, F13, F15 (amended by G3/G15), F16, F17:
all present and still true. F14's fix text carried a defect (G13).

## Matrix

Columns: A subjects (chars, form) · B types and scopes · C `!` and break bodies · D PR title and number · E PR body
sections and sources · F closing block (declined parts, advisories, keyword safety) · G opening, draft, CI gating ·
H slice reviews and whole-PR rounds · I merging `main`, no rewrite · J `CLAUDE.md`/skills authorisation and Upkeep ·
K issues filed before S1 (title, labels, severity, body) · L credential-leak channel options · M tracking issues,
#526, after-merge steps · N REST forms for GraphQL-only commands · O session artifacts · P preconditions actionable in
one pass. "—" = section read whole, holds nothing of that kind.

| Section | A | B | C | D | E | F | G | H | I | J | K | L | M | N | O | P |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Header | — | — | — | — | — | — | — | — | — | — | — | — | — | — | ok | — |
| §1 P1–P9 | G1 (P5) | — | — | — | ok | — | — | ok (P5 review until clean) | — | ok | — | ok | ok (P5 bodies) | ok (P9 REST, rerun: empty) | ok | G7 (P5 no recommendation) |
| §1.1 | — | — | — | — | — | G5 (SD-82/#540) | — | — | — | — | — | — | ok | — | ok | G8 (SD-31 wording) |
| §1.2 | — | ok | — | — | — | ok | — | — | — | G4, G14 | ok (`skills:` title, `documentation`) | — | — | — | ok | G7 (P2 no recommendation) |
| §1.3 | — | — | — | — | — | ok (no keyword reaches an advisory line) | — | — | — | — | ok (`bug`,`security`,area,severity) | G6 | ok | ok | ok (branch name is evidence) | G6 |
| §1.4 | — | — | — | — | — | ok | — | — | — | ok | G13 | ok | — | ok | ok | ok |
| §1.5 | — | — | — | — | ok (r8Run named in Test plan) | — | ok | — | — | ok (submodule, python3.14) | — | — | — | — | ok | — |
| §1.6 | — | — | — | — | ok | — | — | — | ok | — | — | — | — | — | ok | — |
| §1.7 | — | — | — | — | — | — | — | — | — | — | ok (search: 0 new issues today) | — | — | ok | ok | — |
| §2.1 | — | — | — | — | — | — | — | ok | ok (parts never rewritten) | — | — | — | — | — | ok (part/ names: suggestion S1) | — |
| §2.2 | ok (rule) | ok | ok | ok | ok | — | — | — | ok (merge `-m` kept) | G4 | — | — | — | — | ok | — |
| §2.3 | — | — | — | ok (60; 67 at #553; 69 at #99999; latest number 552 today) | ok | G2 | ok (`pull_request` runs drafts; concurrency) | ok | — | — | — | — | ok | ok | ok | — |
| §2.4 | — | — | — | — | — | G3 | ok | ok (plant log) | ok | ok (lint before commit, untracked read) | — | — | — | G15 | ok | — |
| §3.1 | — | — | — | — | — | — | — | ok | — | — | — | — | — | — | ok | — |
| §3.2 | — | — | — | — | — | — | ok (`gh run list` REST works here) | ok | ok | — | — | — | — | ok | ok | — |
| §3.3 | ok (`subjects.py --base` from part) | — | — | — | — | — | ok | ok | ok (default title probed) | — | — | — | — | — | ok | — |
| §3.4 | — | — | — | — | — | — | — | — | ok (row conflicts) | — | — | — | — | — | ok | — |
| §3.5 | — | — | — | — | — | ok | — | — | — | — | — | — | — | — | ok | — |
| S1 | ok | ok | ok | — | ok | — | ok (round 1, push, draft) | ok | — | ok (c3 `docs(skills)`) | — | — | — | — | ok | — |
| S2 | ok | ok (c6, c7 core-only: grep) | ok | — | — | — | — | ok | — | ok (c3, c4 spans) | — | — | — | — | ok | — |
| S3 | ok | ok | ok | — | — | — | — | ok | — | ok | — | — | — | — | ok | — |
| S4 | ok | ok (fixtures core-only: grep) | ok (c1 output change, c2 fail→succeed, c8 new API) | — | — | — | — | ok | — | — | — | ok | ok | — | ok | — |
| S5 | ok | ok | ok (§8.3 rows mapped) | — | — | — | — | ok | — | G4 (`classifyExecuteFailure`) | — | ok | — | — | ok | — |
| S6 | ok | G9 (L2, J1) | ok (J1) | — | — | — | — | ok | ok | — | — | — | — | — | ok | — |
| S7 | ok | ok (no metrics/tracer use outside core) | ok | — | — | — | — | ok | — | — | — | — | — | — | ok | — |
| S8 | ok | G10 (C2) | ok (P1, D2) | — | — | — | — | ok | ok | — | — | ok | — | — | ok | — |
| S9 | ok | G9 (c10) | ok | — | — | — | — | ok | — | ok (c1, c5 no scope) | — | — | — | — | ok | — |
| S10 | ok | ok | — | — | — | — | — | ok | — | ok | — | — | — | — | ok | — |
| §4 | ok (perf 58) | ok (`ci:`) | — | — | — | — | ok | G11 | ok | — | G12 | ok | ok | — | ok | — |
| §5 | — | — | ok | ok | Q1 | G2 | ok | ok | ok | ok | — | — | — | ok | ok | — |
| §6 | — | — | — | — | — | G3 | — | — | — | ok (lesson edits need authorisation) | G12 | ok | ok (#526: 3 questions, 3 Done-when) | ok | ok | — |
| §7 | — | — | — | — | — | — | ok | — | — | — | — | — | — | — | ok | — |
| §8 | — | — | — | — | — | — | — | — | — | G4 | — | G6 | — | — | ok | G7 |

Mechanical sweeps behind the cells: every subject (87 after edits) measured by characters and held to `subjects.py`'s
form — `subj.py` → all match their stated counts, longest 69; a branch of all 87 as empty commits →
`subjects.py --base origin/main 553 "<title>"` and `99999` both `clean` (exit 0). Leak grep of the push checklist over
the plan, design and ledgers → no hit. Ledger §16 block: 124 keyword hits, all `^Closes #N`; no negated or stray
keyword.

## Findings

**G1 — issue — §1 P5 (miss of round 1's §1 A cell).** P5 cut its docs branch at the design branch's head, whose history
holds `eaee5f7` "docs: draft the implementation plan for the pipeline plugins pull request", 73 characters. Probe:
branch at `344b327`, `subjects.py --base origin/main 553 "<title>"` → `commit: 73 characters, over 72`, exit 1; the
push checklist refuses it and the P5 review would rank it. Fix: P5's branch is cut from `origin/main` as one commit
holding the files as at the design head (the history stays on the design branch), its subject and title measured;
the over-cap subject named by a command, not a SHA; §8's bullet updated.

**G2 — issue — §2.3, §5 step 7 (miss of round 1's §2.3/§5 F cells).** The plan ran "the ledger's check" (issue ledger
§16's `diff`) against the body, but both inputs read `$F`, the ledger. Probe: as written → exit 0; with a one-line body
file → still exit 0; pointed at that body file → 124 difference lines. Fix: the `diff`'s second input is the body
file (the fetched body after opening), stated at both sites. The ledger's own text was left as a ledger self-check.

**G3 — issue — §2.4, §6.** Where GraphQL is refused (it is here: `gh api graphql` → 403), the plan's fallback for
GitHub's linked set had the maintainer confirm the sidebar links "nothing more": nothing checked that all 124 keyword
issues are linked, and no java-sdk PR has carried more than 4 closing keywords (scan of 300 closed PRs: max 4, #141).
Fix: the maintainer confirms the sidebar lists exactly those issues; §6 step 1 reads each `Closes` issue's state after
merge and closes any left open with a comment naming the merge commit.

**G4 — issue — §2.2, §1.2, §8; design SD-91 (miss of round 1's §2.2 J cell).** The skills lint also holds a name a
skill pins in a file (`` `name` in `path` ``, 15 such spans). Probe: renaming `classifyExecuteFailure` in
`OkHttpTransport.kt` at `a204323` → `skills_lint.py` exit 1 (`` `classifyExecuteFailure` is not in … ``); SD-29 has
both transports classify through `TransportFailures.classify`, and `SetDateStep`/`lock` lose their files in S9. The
plan's rule and the authorised list covered moved or deleted files only, so such a commit would either fail its gate
or make an unauthorised edit. Fix: §2.2's rule, §1.2's list, §8 and SD-91 cover names removed or renamed; such a
commit takes no scope.

**G5 — issue — §1.1 SD-82 row; design SD-92 item 1 (closing block).** #540 closes by keyword while its Reactor
`Context` mapping is deferred; SD-92 justified this as an "optional part", but #540's Scope lists the mapping
unconditionally (`issues/540.md`: "subscriber `Context` mapped through propagators"), and
`limitation-stated-where-it-lives` says a partly addressed issue is referenced, not closed. Fix: confirming SD-82, the
maintainer records on #540 that the mapping moves to the deferred-features issue (a comment is part of the ask,
`closing-issue-read-whole`), so the keyword closes a finished issue; SD-92's sentence now says so (#543 and #544's
deferred parts are optional in their texts and stay as they were).

**G6 — issue — §1.3, §8 (preconditions in one pass).** The channel for the leaks was put to the maintainer with no
recommendation, though the plan's own four facts decide it. Fix: public issues recommended (nothing left to keep
private; `CLAUDE.md`'s route), SD-94's default holding until the maintainer chooses. **Needs maintainer
confirmation**: it departs from SD-94's default; the design's security owners may want SD-94 to say the same.

**G7 — nit — P2 (§1.2), P5.** Two more choices without a recommendation. Fix: P2 — the issue route (the pull
request's reviewers can read it); P5 — accept the plan onto `main` (§8's decisions are recorded nowhere else).

**G8 — nit — §1.1 SD-31 row.** "are fixes whatever the answer …, so ask them as their own question" asked a question
with no choice in it. Fix: "are built whatever the answer, so the question names only the three options".

**G9 — nit — S6 L2, S6 J1, S9 c10 (miss of round 1's S6 B "ok" and S9 B cells).** Scoped commits spanning modules:
L2 moves eight tests out of `sdk-io-okio3`; J1 edits the `oneHook` benchmark in `sdk-benchmarks`; c10 changes both
transports' `proxyFromEnvironment*` tests (`git grep -lE 'GlobalConfiguration' a204323 -- '*/src/test/**'` lists
`JdkHttpTransportTest.kt` and `OkHttpTransportTest.kt`). Fix: `feat: record response bodies for logging as they are
read` (57), `feat!: install Redirect and Retry in every new pipeline` (55), `refactor!: delete the process-wide
configuration slot` (53), each with its reason in the cell.

**G10 — nit — S8 C2.** A plugin-SPI keep rule, if `r8Run` needs one, goes into `sdk-core.pro`, which would make
`test(shrink-test)` mis-scoped and mis-typed. Fix: such a rule lands first as `fix(core): keep the plugin SPI through
R8` (41), C2's plant deleting it.

**G11 — nit — §4 rule 4.** Its last sentence held scope to the mechanism only from §5's second round; the rule holds
it from the PR's second review round, which is S1's (the draft opens after S1's round 1), as §2.3 already applies it.
Fix: one sentence, timing from S1's second round, the redundant sentence removed.

**G12 — nit — §6 step 3, §4 rule 4.** Skill flaws were batched for filing after merge, while each slice report must
name each outside defect with a number (`found-issue-goes-to-its-mechanism`; `CLAUDE.md` "Skills": file after using
the skill). Fix: §4 rule 4 files a skill's flaw as found; §6 step 3 keeps only the catch-all.

**G13 — nit — §1.4 deferred-features row (round 1's F14 text).** The title cell carried "(approved design §13, SD-72,
SD-82, …)", which a builder copying the cell would put in a public title citing `SD-n` before the design is on `main`,
against the section's own rule. Fix: moved to the Mechanism column.

**G14 — nit — §1.2.** The authorised S1 item named only "Build & Run", while S1 commit 3 also edits "Repository
Layout"; and "each `skills` commit runs the Upkeep checks" was narrower than §2.4's "a commit editing … a skill" (the
span commits of §2.2 take no scope). Fix: both named; Upkeep by content, not scope.

**G15 — nit — §2.4 REST forms.** "Two have no REST form" omitted the opening body's edit history, which
`scope-settled-by-the-second-round` reads through GraphQL's `userContentEdits`. Probe: REST `pulls/551` has only
`updated_at`; its timeline lists no edit event. Fix: three, with the file the draft was opened with kept as the record.

## Questions (not fixed)

- **Q1 — §2.3/§5 body size.** GitHub refuses a PR body over 65,536 characters (not probed: any probe writes). The
  sources the plan sends to the body already sum to about 49 KB (closing block 5,330 B; design §8.2 + §8.3 about
  15.6 KB; §10.6's plant table 24 KB; §1.4's limitations 4.3 KB), before the per-row plants of about 440 ported test
  methods, 124 reproduction pairs and the per-class coverage list. Direction: leave the per-row plant verdicts and the
  disposition lists to the commit bodies that already carry them, the Test plan naming those commits.
- **Q2 — GitHub's handling of 124 closing keywords in one body.** Unprobed (`docs.github.com` is outside this host's
  network; no repository precedent above 4). G3's after-merge state read catches any shortfall whatever its cause.

## Out of angle, seen

- Design §10.9's `CallStateInterleavingTest` (Lincheck 4.0, a `gradle/libs.versions.toml` entry) is named by no S4
  commit row; the commit adding it changes a catalog file, so the gate takes its full form. Left to the fidelity angle.
- Two prose lines over 120 characters (plan lines near 354 and 1034) came from concurrent edits during this round.

## Suggestion

- Pushed part branches named `part/…` sit outside `type/short-desc`; `feat/pipeline-plugins-s6-redirect` would keep
  the convention. No rule binds a non-PR branch, so not ranked.

## Unreached

- The REST write forms (`pulls -F draft=true`, `issues` create, `PATCH … state_reason`, `ccr/ready_for_review`) — no
  write to GitHub is allowed here; the refusal text names the draft and ready routes.
- Q1 and Q2 (GitHub limits): no non-writing probe exists from this host.

## Skill feedback (for `skills:` issues; nothing filed from here)

- `java-sdk-curating-skills` / `skills_lint.py` pins names in files (`` `X` in `path` ``), and no rule in
  `java-sdk-shipping-prs` tells a commit that renames such a name to update the span (the lint finds it only at the
  gate) (`enhancement`).
- `closing-issues.md` has no after-merge check that each keyword issue closed, and its sidebar Probe needs GraphQL
  (`enhancement`).
- `limitation-stated-where-it-lives` ("a partly addressed issue is referenced, not closed") and
  `closing-issue-met-at-its-site` ("or say in the body why none does") read as permitting opposite outcomes for an
  issue with one unmet step (`documentation`).

## Net change

Plan: about +25/−15 lines (G1–G15); design: SD-91 (2 sentences), SD-92 item 1 (1 sentence).
