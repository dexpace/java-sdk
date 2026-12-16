# design-r5 — completeness-traceability

Documents: the design, the issue ledger, the spec ledger (and the plan where a fix changed a fact it states). Start:
`344b327`; the coordinator committed `eb9c06e`…`c1f2bce` during the round, which carry my edits; other reviewers edited
the same files concurrently (every edit by a small unique anchor after a fresh read; all re-verified by grep at the end).
Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/completeness-traceability-r5/`.

Skills loaded: `large-changes.md`, `claims-and-process.md`, `closing-issues.md`, and
`commits-and-prs.md#limitation-stated-where-it-lives` (which `closing-issues.md` routes declines to).

## Matrix

| Check | Result |
|---|---|
| Closing block = **Closes** rows | ledger §16 `diff` exit 0 (123 = 123 after F1); each non-keyword list equals its rows: partly done/Referenced 9, left open 77, out of scope 7, tracking 2, **Comment** 6 (#27 #249 #448 #459 #463 #526), **Not planned** 8 |
| Confirmation marks | header names 11 (SD-3/6/31/47/52/58/60/69/80/82/98); each SD body carries the mark; issue-ledger rows per decision found (SD-3 #526, SD-6 #525, SD-31 #159, SD-47/52 #533, SD-58 #365 #468, SD-60 #292 #356 #360 #420 #460, SD-69 #263 #312 #366 #468 #545, SD-80/82 #540, SD-98 #467); spec-ledger "waits on" rows: SD-6 NFR-18, SD-31 TRANSPORT-1/35, SD-52 TRUST-8 AUTH-42, SD-58 OBS-28/29, SD-69 OBS-31/32/33 EVT-13, SD-82 SEAM-24 ASYNC-10, SD-98 CFG-13/28/37 OBS-41 (SD-3/47/60/80: no row text depends on the answer, AUTH-1…7 stated under either); plan §1.1 matches |
| SD / M / B / § references | SD-1…107 defined once, no undefined ref in the four documents; M1…M20, M22 defined (M21 removed in round 4), every M ref resolves; B.1…B.20 defined, every §B ref resolves; every design-internal § ref is a heading or an RFC / approved-design / product-spec section |
| Requirement IDs | every ID in the four documents is one of `a204323`'s 664 or the spec ledger's 118 new (script, 0 unknown) |
| Counts | issue ledger §15 re-derived by its commands (345; verdicts; outcomes; 6 confirmation rows), updated for F1; spec ledger §5 re-derived (457 = 171/167/117/2, per prefix, 118 new, union 311+94+52 exact by `comm`) |
| Session artifacts | none (grep for scratchpad, reviewer/round/brief/agent/session/model names, finding IDs) |
| Advisories routed | SD-31 (M17 ×2), SD-40 (M13, M15), SD-70 (M19), SD-92, SD-94, ledger filed-before-S1 and §16, plan §1.3/§2.3/§6: consistent after F6 and two concurrent fixes; nothing names one beyond the pushed design branch |
| Declines (#27, #249, #448, #459, #463) | ledger rows, design §1.2/§1.3/SD-92, §16 line naming each part (F5), after-merge comment (plan §6); code site required by SD-92 item 2 (F5) |
| Round-4 acceptance changes | #533 ok (four classes on three paths + VT; §6.2.6 filter = ledger #523); #221 ok (Shape in row and `Closes` line; #221's own comment names `readTimeout`); #365 ok; #27 ok; #459 F3; #230/#313 ok in design and ledger after a concurrent change, plan F10; #262 ok (status, error, SD-62's attributes); #515 F2; #249 F1 |
| JDK 407 NPE → Closes | ledger filed list, §16 `#<…>` line, SD-31, SD-94, plan §1.4, §8.3, §10.3, §10.6, A.4: consistent; §1.4's "Each … filed" F4 |
| Tracker re-search | 50 §12 terms × `is:issue` and `is:pull-request`, `created:>=2026-12-16`, 14:47–14:51 UTC: 0 each; `total_count` 0 for both; newest issue #552; no issue updated after 2026-12-15T10:19:43Z (#499), so no closing issue is newer than the ledger's reading; open PRs 0 |
| Width, tables | every added line ≤ 120 characters (counted in characters); every table row one line |

## Findings

1. **issue** — §13.4 #249, §16, design §1.3 and SD-92. #249 closed by keyword while its row declines its first
   scenario (a runtime exception declaring `Retryable` is still never retried, SD-23); SD-92 item 1 needs every ask met
   and item 2 routes a declined part to a comment; `commits-and-prs.md#limitation-stated-where-it-lives`: "A partly
   addressed issue is referenced, not closed." #249's body (`gh api repos/dexpace/java-sdk/issues/249`) lists that
   scenario and suggests consulting `Retryable` first. Text from `e03fd41`. Fix (reworded): row → partly done,
   **Comment**; `Closes #249` line removed, #249 joins the comment list; §15 counts (fixed 35, partly done 14, Closes
   123, Comment 6, re-derived); SD-92 item 2 and §1.3's class row name it; plan §3.5 S6 row and §6 step 1.
2. **issue** — §10.5 URL corpus (d), #515. #515's Direction asks the generated test to assert scheme, host, port and
   path kept (OBS-14); (d) compared scheme, host and port only. Probe (copy of the security prototype `Corpus5.java`,
   1,149 rows): a redactor writing `/` for every path passed (d) on 8u514 and 21.0.13 (d=0); with the path compared,
   the rules as written failed no row on 8u514, 11.0.33, 17.0.21, 21.0.13 and that plant failed 1,101 rows (8/11/17)
   and 960 (21). Text from `ac4e488`. Fix (added): "and path" in (d), the numbers in M15, a §10.6 plant row, ledger
   #515's row, plan S4 commit 1's plant list; and a B.13 sentence describing the corpus prototype, which M15 cited
   with no Appendix B description.
3. **nit** — design §1.2 group row and §6.12 *Resolves*: #459's decline named Netty only after round 4 added the
   paginator `asFlow()` (`e70d378`, stale since `407ef30`). Reworded.
4. **nit** — design §1.4 M18 row: "Each pre-existing … filed" covered three behaviours; the ledger and plan file one
   issue for the first two, and round 4 made the third the JVM's setting (`e03fd41`). Narrowed to the first two.
5. **nit** — ledger §16 named declined issues by number alone; the rule's Probe: "an issue number alone is none"
   (`b8cee26`). Reworded the line to name each part; SD-92 item 2 gains one clause (PR body and the code state it).
6. **nit** — ledger filed-before-S1: advisories get "no line in the closing block", against §16's advisory line and
   SD-92's route B (`0cabe0e`). Narrowed to "no `Closes` line".
7. **nit** — ledger §16 intro named only the NPE and SD-91 `#<…>` lines after this round added the `Location` issue's
   (`8517a55`). Reworded to point at the filed-before-S1 section.
8. **nit** — ledger #540 row lacked SD-92 item 1's new condition (the maintainer records the move on #540), added
   concurrently this round. Reworded.
9. **nit** — spec ledger §4.1 row 26 called RETRY-6's TRACE omission part of "the conflict filed", while SD-55 keeps it
   as no departure and the filed issue (ledger, plan §1.4) covers RETRY-5 and RETRY-12 (`c52b9fe`). Reworded.
10. **nit** — plan S4 commit 1 (which fixes #230/#313) lacked the `UrlRedactorTest` rows with their inputs that design
    §10.5 now names (a concurrent design change). Added to its test column.

Found and fixed concurrently by another reviewer before my edit (not counted): SD-31's "closes with this PR" for the
caller-set `Proxy-Authorization` advisory; the ledger's "never the `a204323` result of an advisory's input" (SD-92 says
before publication).

Net lines (mine, about): design +9 (SD-92 +2, (d) +1, §10.6 +1, B.13 +5); issue ledger +2; spec ledger 0; plan 0.

## Not fixed

- **question:** plan §1.3 now recommends public issues for the leaks (probes public on the pushed branch, P5's merge,
  `CLAUDE.md`'s route, nothing released), while SD-94 keeps draft advisories as the default "unless the maintainer
  decides otherwise". Two documents recommend different channels. Left as the coordinator's recorded decision; adopting
  the plan's would flip SD-31/SD-40/SD-92/SD-94 and the ledger's filed-before-S1 paragraph to public issues with rows.
- suggestion: M numbering skips M21 (removed in round 4; nothing cites it).

## Unreached cells

None in this matrix. Outside it (other angles' cells): running each closing issue's reproduction (the build's Test
plan; B.19 holds those probed) and a semantic read of the spec-ledger rows.

## Notes

- The assignment's search form `q='repo:dexpace/java-sdk <term> created:>=…'` returns HTTP 422 ("Query must include
  'is:issue' or 'is:pull-request'") for every term; the design §12, ledger and plan §1.7 forms carry `is:issue`.
- Skills: `closing-issues.md` and `limitation-stated-where-it-lives` decided F1 and F5 and held.
  `large-changes.md#re-search-the-tracker-before-the-build`'s Probe gives only `gh issue list`, refused here (GraphQL);
  its REST form needs `is:issue`, which the skill does not say (an enhancement to file as `skills:`; not filed, no
  GitHub writes this round).
