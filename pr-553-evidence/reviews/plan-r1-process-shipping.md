# plan-r1 — process-shipping

Document: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` (working tree over `eaee5f7`),
with the design, both ledgers, `CLAUDE.md` and the skills it names. Skills loaded: `java-sdk-shipping-prs` (SKILL.md,
commits-and-prs, closing-issues, merging-main, subjects.py), `java-sdk-reviewing-prs` (SKILL.md, rounds, later-rounds,
readers, claims-and-process), `java-sdk-planning-work` (SKILL.md, large-changes), `java-sdk-curating-skills` (SKILL.md,
recorded-lessons, rule-format, skills_lint.py), `java-sdk-changing-the-public-api` (SKILL.md, behaviour-break rule).
Probes in `/tmp/claude-0/s/270675820248/scratchpad/probes/process-shipping-r1/` (a `git clone -n` of the checkout at
`eaee5f7`, styleguide initialised; python3.13 runs the 3.14 scripts).

## Matrix

Columns: A subjects (chars, form) · B types and scopes · C `!` and break bodies · D PR title and number · E PR body
sections and sources · F closing block, comment and not-planned closes · G opening, draft, CI gating · H review cadence
· I merging `main`, no rewrite · J `CLAUDE.md`/skills authorisation, Upkeep, skills lint · K issue filing (title,
labels, severity, self-contained) · L credential-leak route · M tracking issues, #526, lessons · N REST forms of `gh`
GraphQL commands · O no session artifacts. "—" = the section holds nothing of that kind (read whole to establish it).

| Section | A | B | C | D | E | F | G | H | I | J | K | L | M | N | O |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Header | — | — | — | — | — | — | — | — | — | — | — | — | — | — | F9 (fixed) |
| §1 P1–P9 | — | — | — | — | F10 | — | — | F9 (P5 review) | — | F2 | — | F3 | F9 (tracking at P5) | ok (P9 REST) | ok |
| §1.1 | — | — | — | — | — | ok (refusal outcomes match ledger §15) | — | — | — | — | — | ok (SD-31 note) | — | — | ok |
| §1.2 | — | ok (`skills:` title) | — | — | — | ok (Closes S10) | — | — | — | F2, F1 | ok | — | — | — | ok |
| §1.3 | — | — | — | — | — | ok | — | — | — | — | F3 | F3 | — | ok (REST) | ok (branch name is evidence) |
| §1.4 | — | — | — | — | — | ok | — | — | — | F2 | F14 | F3 | — | F15 | ok |
| §1.5 | — | — | — | — | — | — | — | — | — | ok (python3.14, submodule) | — | — | — | ok | ok |
| §1.6 | — | — | — | — | ok (new base in body) | — | — | — | ok | — | — | — | — | — | ok |
| §1.7 | — | — | — | — | — | — | — | — | — | — | F16 | — | — | ok (REST search; ran 50/50 ok) | ok |
| §2.1 | — | — | — | — | — | — | — | — | ok (parts never rewritten) | — | — | — | — | — | ok |
| §2.2 | ok (rule) | F1 (scope when a skill is edited) | ok | ok | ok (bodies stand on main) | — | — | — | F8 | F1 | — | — | — | — | ok |
| §2.3 | — | — | — | ok (60; 67 at #553; 69 at five digits) | F10 | F4 | F17, F15 | ok | — | F1 (Upkeep every push) | — | ok | F9 (tracking at opening) | F15 | ok |
| §2.4 | — | — | — | — | — | — | — | — | ok (merge gate) | F1 (lint in gate) | — | — | — | F15 | ok |
| §3.1 | — | — | — | — | — | — | — | ok | — | — | — | — | — | — | ok |
| §3.2 | — | — | — | — | — | — | ok (gate cell by full SHA, REST jobs read) | ok (round 1 all angles, fresh round 2, ends clean) | ok (merge before round) | — | — | — | — | ok | ok |
| §3.3 | ok (subjects.py from part) | — | — | — | — | — | ok (no CI on parts, stated) | ok (part round 1) | ok (`--no-ff --no-commit`, title probed) | — | — | — | — | — | ok |
| §3.4 | — | — | — | — | — | — | — | — | — | — | — | — | — | — | ok |
| S1 | ok (4) | ok | ok | — | ok | — | ok (round 1 then draft) | ok | — | ok (c3 `docs(skills)`) | — | — | — | — | ok |
| S2 | ok (7) | ok | ok | — | — | — | — | ok | — | F1 (c3, c4) | — | — | — | — | ok |
| S3 | ok | ok | ok | — | — | — | — | ok | — | F1 | — | — | — | — | ok |
| S4 | ok (15) | ok | ok (c1, c2 not breaks by `behaviour-break-needs-bang`) | — | — | — | — | ok | — | — | — | ok (route B commits named) | ok (#526 numbers) | — | ok |
| S5 | ok | F6 (c3, c5) | F5 (c2) | — | — | — | — | ok | — | — | — | ok | — | — | ok |
| S6 | ok (R1…J5) | ok (J4 module scope) | ok (J1) | — | — | — | — | ok (parts, join) | ok | — | — | — | — | — | ok |
| S7 | F7 (c2 subject) | ok | ok | — | — | — | — | ok | — | — | — | — | — | — | ok |
| S8 | ok | F6 (E1) | ok | — | — | — | — | ok | ok | — | — | ok | — | — | ok |
| S9 | ok (18) | F1 (c1 scope) | ok (c14 not a break by the rule: the loop never returned) | — | ok (dispositions) | — | — | ok | — | F1 | — | — | — | — | ok |
| S10 | ok (6) | ok | — | — | — | — | — | ok | — | F11 | — | — | — | — | ok |
| §4 | ok (perf subject 58) | ok (`ci:` commit) | — | — | ok | — | ok (one job kept) | ok | ok | — | ok | F3 (rule 4 wording) | ok (records at once) | — | ok |
| §5 | — | — | ok (Breaking derived) | ok (remeasure) | ok | F4, F12 | F15 | ok | ok | F11 | — | — | — | F15 | ok |
| §6 | — | — | — | — | — | F15 (state_reason) | — | — | — | ok (lesson edits need authorisation) | ok (`skills:` filing) | ok | F13 | F15 | ok |
| §7 | — | — | — | — | — | — | ok (CI time vs 10-min timeout) | — | — | — | — | — | — | — | ok |
| §8 | — | — | — | — | — | — | — | — | — | — | — | F3 | — | — | ok (updated) |

Unreached: one cell — the REST *write* forms in §2.4/§2.3 (`gh api repos/…/pulls -F draft=true`, `POST …/issues`,
`PATCH …/issues/<N> state_reason`) were not executed, since nothing may be written to GitHub here; they follow the
GraphQL refusal's own text (it prescribes `gh api repos/<owner>/<repo>/pulls … -F draft=true`) and the REST API's
fields. The read forms were run (`pulls/551 --jq .title,.head.ref,.base.ref`, `--template '{{.body}}'` with no added
newline, `issues/526`, `labels`).

## Findings

**F1 — issue — §2.2/§2.3/§2.4, S2, S3, S9.** The push checklist runs Upkeep's checks on every push (the skill's command
chain has `<Upkeep's checks> &&` unconditionally); the plan narrowed it to "`skills` commits", and the skills lint fails
from S2 on. Probe in the clone: `git mv sdk-core/.../util/Futures.kt …` → `skills_lint.py` exit 1
(`design-rules.md:286: …/util/Futures.kt does not exist`); `git mv http/pipeline/steps http/pipeline/legacy/steps` →
6 findings; D4's module deletion → clean. Every push from S2 to S10 would fail the checklist or skip it.
Fix: §2.2 rule — a commit moving or deleting a file a skill names updates the span in the same commit (current path →
new path or successor; a pinned-revision citation → a `git show <rev>:<path>` command span, probed: the finding goes),
taking no scope; commit gate runs the lint every commit; P2, §1.2, S2 c3/c4, S3, S9 c1 (`refactor!:`, scope dropped)
and the push bullet updated; design SD-91 notes the no-scope case.

**F2 — issue — §1.2, §1.4, P2.** The SD-91 issue was "filed by the builder", which would authorise the builder's own
edits; Upkeep: "an agent's message alone never authorizes one". Fix: it authorises only when the maintainer files it
or names it in their own message (plan §1.2, P2, §1.4 row; design SD-91).

**F3 — issue — §1.3, P3, §4 rule 4, §8.** The private-advisory route departs from `CLAUDE.md`'s "Filing issues" (public,
`security` + severity), which the tracker followed for the same kind of leak (#228 critical, #230 high, #268 medium:
`gh api 'repos/dexpace/java-sdk/issues?labels=security&state=all'`), without saying so; the public-branch fact was
given only as an argument for route A; and route B ("advisories stay drafts until the push that discloses each fix")
contradicted P5, whose merge puts every leak and probe on `main` before S1. Facts probed 2026-12-16: repo public;
branch `claude/festive-volta-g6jd3q` on GitHub (`gh api …/branches/…`), `a406a72` the first commit naming `ıbm`;
private vulnerability reporting `{"enabled":false}`; no release (`releases` → 0, no tags, `org/dexpace/` on Maven
Central lists no `sdk-*`; version `0.0.1-alpha.1`). Fix: §1.3 now states the four facts plainly, offers two channels
(public issues by "Filing issues", or advisories — the design's default and a departure only the maintainer decides)
and two fix routes (A recommended), with every advisory published by P5's merge; P3 unblocks P5; design SD-92's route-B
publication moved to "no later than this design reaches `main`". A concurrent edit to §1.3/§1.4 (caller-set
`Proxy-Authorization` and the `CONNECT` 407 now fixed by S5 commit 4) was kept; my "neither route fixes" line was
superseded by it.

**F4 — issue — §2.3, §5 step 8.** "Closing block: added only when marked ready" contradicts the issue ledger §16 ("Check,
before opening and after each body edit"), `scope-settled-by-the-second-round` (compares `Closes` lines with the opening
body: every issue would read as joining late) and `closing-issue-read-whole` ("when the PR opens"). Fix: block from the
draft's opening (a draft cannot merge), confirmation-gated issues without keyword until answered, issues read whole
before the first push, re-derived at ready.

**F5 — issue — S5 commit 2.** `feat:` without `!`, while the old `execute(Request)` runs through the new path and an
interrupted sync caller gets `InterruptedIOException` where it got the response (design §8.3 row; SD-30;
`api-lessons.md#behaviour-break-needs-bang`: "throw where it returned"). Fix: `feat!: implement HttpTransport on OkHttp
with its contract` (58), the break named in the row. Checked the other §8.3 rows: S4 c1 (output change, no
reject/throw/fail), S4 c2 (fails→succeeds), S9 c14 (a loop that never returned) are not breaks by that rule; the rest
carry `!` or land on new API.

**F6 — nit — S5 c3, S5 c5, S8 E1.** Scoped to one module while touching another (`sdk-core`'s `TransportFailuresTest`
rows; `HttpTransportContract` in `sdk-plugin-testing`); `CLAUDE.md`: omit the scope when a commit spans modules. Fix:
`feat!: implement HttpTransport on the JDK client over sendAsync` (63), `feat!: bound the JDK transport's body reads
by a timeout` (56), `feat: parse server-sent events from pushed chunks` (49).

**F7 — nit — S7 commit 2.** "move metrics out of the core" names a move; the commit deletes the SPI (SD-69). Fix:
`refactor(core)!: remove the metrics SPI from the core` (53).

**F8 — issue — §2.2.** `git merge origin/main` "titled `Merge branch 'main' into …`": Git titles it `Merge remote-tracking
branch 'origin/main' into feat/pipeline-plugins` (probed with `--no-commit`, `MERGE_MSG`), which `git commit --no-edit`
keeps, against `merging-main.md#merge-titled-for-the-branch`. Fix: `git merge --no-ff --no-commit -m "Merge branch
'main' into feat/pipeline-plugins" origin/main` (probed: title kept, two parents).

**F9 — issue — header, P5.** The plan's own landing on `main` was attributed to SD-96, which names only the design and
ledgers, and departs unstated from `commits-and-prs.md#diff-contains-only-in-scope-files` (its probe greps added
`docs` paths for `plan|superpowers`). P5 also named no branch (the design branch `claude/festive-volta-g6jd3q` breaks
`type/short-desc`), no title measurement, no review of the docs pull request, and no tracking-issue update though the
plan changes (`tracking-issue-state-in-its-body`; #524 reads "planned, not started"). Fix: P5 and the header make the
plan's landing the maintainer's choice, require a `docs/` branch, measured title, review until clean, and #524/#552
bodies naming the design; §2.3 updates them again at opening.

**F10 — issue — P1, §2.3 Summary.** The single-pull-request scope overrides `CLAUDE.md`'s one-logical-change rule
(design §1.1 item 2: "the request for this work"), a decision with no public record the body can cite
(`follow-recorded-decisions`); #552's body and comments hold none (`gh api …/issues/552/comments` → none). Fix: P1 asks
the maintainer to record it on #552; the Summary states the departure and cites it.

**F11 — issue — §5 step 4, S10; design §7.3, SD-89, A.1 row 42.** The design said the skills lint reports stale `PIPE-29`
citations once retired; the lint's `INDEX_ROW` reads the spec ledger's Appendix D row `| PIPE-29 | … |` as a
definition. Probe: PIPE-29's definitions removed → 2 findings; Appendix D row added → clean. Fix: §5 step 4 greps every
Appendix D id over `.claude CLAUDE.md AGENTS.md docs` (probed: finds the backticked `PIPE-29` and unbackticked
`CTX-19`); design §7.3, SD-89 and row 42 corrected.

**F12 — issue — S10 c1, §5 step 7; spec ledger.** `grep -cE '^\| [A-Z]+-[0-9]+ \|' docs/product-spec.md` counts Appendix D's
rows too (probe: 664 → 665 after one D row; the range form stays 664), so the spec's new count line and the plan's
checks would read 782, not 665. Fix: count within `sed -n '/^## Appendix C/,/^## Appendix D/p'` in the plan and in
the spec ledger's Appendix C rule and §5 sentence.

**F13 — issue — §6.1.** #526's closing comment listed numbers for questions 1 and 2 only; #526 asks three questions (the
third: hooks and blocking interceptors from Java and Kotlin) and three "Done when" items (margin, prototype discarded).
Fix: the comment answers each (Java caller and plugin tests, `sdk-example`; SD-6's margin; SD-3's slice), revisions
named as `#<N>`'s `<sha>`.

**F14 — nit — §1.4.** The deferred-features issue had no title; no labels per issue; bodies could cite `SD-n`/`M-n` of a
design not yet on `main`. Fix: title `Pipeline redesign: track the features the redesign defers` (prefix in use),
labels column (`documentation` as #338 for the spec question; `bug` + probed severity; `enhancement`, `sdk-core`,
`pipeline-redesign`), bodies stand alone.

**F15 — nit — §1.4, §2.3, §2.4, §5, §6.** `gh pr ready`, `gh pr view` (title, refs, `closingIssuesReferences`),
`gh label list`, `gh issue create/view`, `gh issue close --reason` are GraphQL; here `gh api graphql` → 403. Fix: one
"REST forms" paragraph in §2.4 (reads probed), `gh pr ready` and the linked set named as having no REST form, with the
fallback; closes carry `state_reason`.

**F16 — nit — §1.7.** A failed search printed nothing and the loop went on. Fix: `|| echo "search failed: $t" >&2`.
(Ran the loop: 50 of 50 searches succeeded, no results since 2026-12-16.)

**F17 — nit — §2.3.** `ci.yml` has `cancel-in-progress: true`; a second push before a run ends leaves the first head with
no result, so its gate cell is lost. Fix: one sentence; §3.2 already pushes once per round.

## Not fixed / left

- Whether this plan lands on `main` (P5), the reporting channel (§1.3) and the one-pull-request record (P1) are the
  maintainer's; the plan now asks each.
- Out of angle, seen: the plan's §3.4 count "165 amend" is pinned at `e2bddca` while the ledger's §5 now reads 167;
  left to the completeness angle.

## Skill feedback (for filing as `skills:` issues; nothing was filed from here)

- `java-sdk-shipping-prs`: the push checklist, `closing-sidebar-link`, `scope-settled-by-the-second-round` and
  `edit-body-from-live-copy` give only GraphQL `gh` commands; no REST form for a host that refuses GraphQL
  (`enhancement`).
- `merging-main.md#merge-titled-for-the-branch`: the Rule lists "a merge by commit, by a ref of one's own or in a
  detached worktree" as needing `-m`, not a remote-tracking ref, though `git merge origin/main` mistitles the same way
  (`documentation`).
- `skills_lint.py` reads any `| ID |` row of the spec as a definition, so once retired ids sit in an appendix the lint
  can no longer flag a stale citation (`enhancement`).
