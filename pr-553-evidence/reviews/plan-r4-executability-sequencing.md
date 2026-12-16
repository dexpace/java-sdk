# plan-r4 — executability-sequencing

Document: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`, read whole at `d32af9c`, then
what moved during round 6 (`git diff 5290649 d32af9c -- docs/superpowers/`: plan 232 lines, design 361, ledgers 110),
deep, with each moved fact grepped across the four documents; re-read before each edit while other reviewers committed
(`1ad9c85`, `d3075f5`, `9947a22`, `73e1a6b`, `0e77840`, `1b07969`). Throwaway clone of `a204323`:
`probes/executability-sequencing-r4/repo`. Skills loaded: `java-sdk-planning-work` (`large-changes.md`),
`java-sdk-verifying-changes` (`toolchain.md`).

## Matrix

Columns: A created before use · B nothing deleted while used · C `apiDump` with the API change · D Kover floor ·
E detekt/ktlint/`allWarningsAsErrors` · F commands exist and do what they say · G parallel parts (owners, provisions,
joins) · H what moved since `5290649` reflected.

| Row | A | B | C | D | E | F | G | H |
|---|---|---|---|---|---|---|---|---|
| Header, P1–P9 | ok | n/a | n/a | n/a | n/a | P5's `perl` command printed two subjects, not one (finding 1); new P5 checks probed: `git ls-tree -r --name-only HEAD -- docs/superpowers \| grep -c 2026-12-16` → 4, `git ls-files pr-553-evidence \| wc -l` → 1620 now and 0 on a simulated merge with the folder deleted; P9's open-PR command → 553; squash setting → `COMMIT_MESSAGES` | n/a | P5 through #553: findings 1, 2 |
| §1.1 | SD-6's first excess blocks c9, SD-94 blocks P3 | n/a | n/a | n/a | n/a | twelve decisions = the design header's twelve | n/a | ✓ |
| §1.3–§1.7 | ok | n/a | n/a | n/a | n/a | §1.3's five fact commands re-run (`a406a72`, the branch, `{"enabled":false}`, 0 releases, 0 tags); §1.6's loop on a simulated post-P5 `main`: prints nothing, and with `UrlRedactor.kt` changed prints it with 37 hits | n/a | ✓ |
| §2.1–§2.3 | ok | n/a | n/a | n/a | n/a | 87 subjects re-measured: max 69, 0 mismatches; `subjects.py` on the title at 554 and 99999: clean; closing block 5,866 (finding 3) | n/a | ✓ |
| §2.4 | ok | ok | via `check` | ok | ok | commit gate run at `a204323` (module form `:sdk-core:check :koverVerify :sdk-example:check :sdk-shrink-test:check -x …`, docs form `help`); skills lint and Upkeep unit tests under Python 3.14.6 (lint clean; 55 and 27 tests OK); §2.2's lint claims reproduced (`Futures.kt` move → exit 1; `steps` move → 6 findings; `classifyExecuteFailure` renamed → exit 1); §5 step 4's Appendix D claim reproduced (no definition → 2 findings; Appendix D row → clean) | n/a | ten scenarios at 200 ✓ |
| §3.1–§3.3 | ok | ok | join `apiDump` | n/a | n/a | `subjects.py --base`/`--pushed` exist (`--help`) | R1 owns the resolver, P1 calls it after the S6 join; `UrlCorpusTest` edited by R1 alone among S6 parts | ✓ |
| §3.4 | per-commit placement against each row's conformance note: five rows before the commit their test can be written whole (finding 4) | n/a | n/a | n/a | n/a | row check: 404 ids, 0 missing, 0 extra, 0 duplicates (before and after the moves) | ok | changed rows re-placed (REDIR-14, -18, -28, PAGE-19, CALL-4, PIPE-59, TRUST-8, TRANSPORT-30): no slice moves |
| §3.5 | ok | n/a | n/a | n/a | n/a | ok | n/a | issue-ledger changes are Proof notes only; placement unchanged |
| S1–S3 | ok | ok | ok | ok | ok | ok | n/a | ✓ |
| S4 | c1's corpus on `URL(root, ·)` until R1; c8's interrupt check, its fifth plant (added concurrently); c9's eight scenarios and ordered tests, each piece built by c9, the side-call ordered test added to §10.9 this round excepted (finding 5); c14's binding, two fork scenarios, nested-pipeline test, and the deadline row's bound-call plant, now held by `SidePipelineTest` (design edited concurrently); PIPE-59 c8 → c9 (finding 4) | legacy untouched | per commit | engine covered by `test` | unwritten | ok | provisions name the binding | ✓ |
| S5 | c2's new contract row and plant (added concurrently) | old SPI till S9 | per commit | ok | ok | ok | vs S6 parts by rule | ✓ |
| S6 parts | R1's plants 1, 3, 4 and the redacted-`Location` plant; T1/J2 split; OBS-37, OBS-39 L1 → L2 and AUTH-41 A1 → A2 (finding 4) | ok | own lines | ok | ok | ok | ok | ✓ |
| S6 join | J2 RETRY-46; J3's REDIR-14 contract row (`RecordedRequest.getTarget()` exists in mockwebserver3 5.0.0, `javap`) | ok | J1 | ok | ok | ok | n/a | ✓ |
| S7 | ok | ok | ok | ok | ok | ok | n/a | ✓ |
| S8 | P1's plants 2 and 4; SEAM-24 D2 → D3 (finding 4) | ok | ok | ok | ok | ok | ok | ✓ |
| S9, S10, §4–§6 | ok | ok | gate | ok | ok | ok | n/a | ✓ |
| §7 | n/a | n/a | n/a | n/a | n/a | CI figures re-derived (below) | n/a | ✓ |
| §8 | ok | n/a | n/a | n/a | n/a | ok | n/a | ✓ |

**CI figures.** `gh api 'repos/dexpace/java-sdk/actions/runs?branch=main&status=success&per_page=100'` lists 74 runs,
`a204323`'s (49537009318) first; per run, `…/jobs` with the `Build` step selected gives 73 values (run 28973843924, at
`941cb74`, lists no steps): 55–280 s, median 163, `a204323`'s 71. §7's sums: 163 + 60–105 = 223–268, 280 + 60–105 =
340–385. Holds.

## Findings

1. **issue — P5 (text from `89ee3e6`, the commit that pushed the second over-long subject).** P5 said one pushed subject,
   `eaee5f7`'s, is over the cap and that the `perl` command prints it alone; it printed two: `89ee3e6`'s (74 characters)
   and `eaee5f7`'s (73), and `subjects.py --base a204323 --pushed origin/claude/festive-volta-g6jd3q 553 "<title>"`
   reported "2 finding(s) on pushed commits alone". **Already fixed** by another reviewer in `1ad9c85` (the list derived
   by the command, both named at `d32af9c`); I checked the fix and made no edit. #553's live body still names one
   subject (`gh api repos/dexpace/java-sdk/pulls/553 --template '{{.body}}'`), which P5's builder rewrites; not edited
   (no writes to GitHub).
2. **issue — P5's done-when (text from `89ee3e6`).** #553 carries `pr-553-evidence/` (1,620 files), which its body and
   README say a commit deletes before merge, while P5 checked only `docs/superpowers` on `main`, so a merge carrying the
   folder passed P5 and §1.6's loop would then grep 1,620 basenames. **Already fixed** in `1ad9c85` (P5 names the
   deletion and checks `git ls-tree -r --name-only origin/main -- pr-553-evidence` empty); probed on a simulated merge.
3. **nit — §2.3's closing-block length (text from `de25a2e`).** 5,864, stale since `ebe17d1` renamed one `#<…>` line:
   5,866 by the plan's own `python3` command. **Already fixed** in `1ad9c85` ("5,866 … at `d32af9c`").
4. **issue — §3 per-commit spec rows (texts from `eaee5f7`, `c7a32e1`, `d91b5c1`; a cell of §3.4 × A no earlier round
   reached: rounds checked rows per slice, not per commit against each conformance note).** §3.4's rule 2 lands a row
   "in the first commit where that test can be written whole"; five rows sat one commit early, each amended in a commit
   that cannot test all its note says, so the slice's review would find the row untested:
   - PIPE-59 in S4 commit 8: its note interrupts "a caller parked on a non-blocking stage"; a sync caller awaits
     `executeAsync` from commit 9 (the plan's c9 and §1.1's SD-6 row say so). Moved to commit 9.
   - OBS-37 and OBS-39 in L1: both cite SD-63 (L2's), OBS-37's note is the opt-in read-ahead and OBS-39's the
     `http.response.body` line, both L2's body observation. Moved to L2.
   - AUTH-41 in A1: "each built-in authenticator's string form … free of a planted key, password and token"; the bearer
     authenticator is A2's. Moved to A2 (as AUTH-45, "each built-in", already was).
   - SEAM-24 in D2: "run an async request through each adapter"; Netty's is D3 (the plan's own D1 cell lands rows naming
     another adapter later). Moved to D3.
   Swept every multi-commit slice and part (S4, S5, S6's parts and joins, S7, S8a and S8's parts, S9) by dumping each
   row's conformance note and Design column; no other site. Fix (narrowed: four cells re-split, no text added);
   `rows.py` after: 404/0/0/0; §3.4's slice table unchanged (each move stays in its slice).

**Suggestion (no edit), for the testing angle — design §10.5 and SD-59.** The corpus resolves each spelling "by the one
function Redirect and the paginator resolve a link with (SD-59)", and since `36063b7` SD-59 calls a target `java.net.URI`
rejects unresolvable (`\`, space, `|`, …). If R1's function returns "unresolvable", the corpus's `\` rows stop reaching
(a), (b) and (d) after R1, and §10.6's "No origin for an authority outside RFC 3986" names those rows as a killer they
no longer are (the plant still dies on `OriginTest` and §10.5's ATTEMPT-hook row, so no commit goes red). A builder
guided by §10.6 would resolve without the refusal; one phrase in §10.5 ("before its refusal") would settle it.

**Suggestion (no edit) — §2.4's "(each plant's run is repeated with the count set to 100, and fails there too)".** It
states a check without a response if a real-code plant fails between 101 and 200; the design's rule ("at least twice
the latest at which one of its plants fails") already says what to do (raise that scenario's count). §B.20 now records
that the failing invocation does not move with the count (`d3075f5`'s neighbour hunk), which lowers the odds.

Resolved during the round by others: the deadline row's bound-call plant had no named killer in §10.9 (c14 listed the
plant beside no test); §10.9 now names `SidePipelineTest`'s side-call-under-parent-deadline row, which c14 writes.

**Suggestion (no edit) — §2.4's lambda-update grep (added concurrently this round).** `git grep --untracked -nwE
'getAndUpdate|updateAndGet|getAndAccumulate|accumulateAndGet' -- sdk-core/src/main` prints nothing at `a204323`
(probed), but covers all of `sdk-core`'s main code while its reason (design §10.9) covers the per-call state; a
copy-on-write list `Monitor` (SD-71) or the bearer cache (SD-57) built with `updateAndGet` would void every
`interleavingTest` run. The builder rewrites it as a `compareAndSet` loop, so no result is wrong; naming the scope in
the sentence would save the detour.

Counts: findings 1, 2, 4 and 5 are `issue:`, 3 a `nit:`; I fixed 4 and 5; 1–3 were fixed concurrently by another
reviewer (`1ad9c85`) before my edit, and I verified those fixes. Net change I made to the plan: 0 lines (five table
cells). No design or ledger edit.

## Final §6.2 / §10.9 check

Re-read at the end of the round (working tree after `1b07969`). SD-27's region-lock protocol is unchanged since
`d32af9c` (a thread already inside a region takes the table's lock by `tryLock()` in a yielding loop; no hunk between
its first and last line); S4 commit 6 builds it (`BlockingRegions`, SD-27) and commit 9 runs the plant "a thread inside a
region takes the table's lock with `lock()`" over the scenario "a thread entering and leaving a region … with its own
interrupt set first", which commit 9 carries. §10.9 still names ten scenarios; its rows changed wording only, but its
ordered tests gained one in `73e1a6b`: "a side call awaiting headers when its parent's call deadline aborts the parent
(`SidePipelineTest`; the bound call's error)", which needs `call.send` (commit 14). Commit 14 was updated concurrently
to carry it ("the deadline row's bound-call plant, which `SidePipelineTest`'s parent-deadline row fails"), but commit 9
still ran "its ordered tests but the nested pipeline's", so it claimed the side call's too:

5. **issue — S4 commit 9 (text from `89ee3e6`; defect exposed by `73e1a6b`).** Commit 9's tests named every §10.9
   ordered test but the nested pipeline's, which now includes the side-call ordered test that needs commit 14's
   `call.send`. Fix (narrowed, 4 words): "its ordered tests but the nested pipeline's and the side call's".

Each scenario and ordered test then exists by the commit that runs it: regions and hooks c6; engine and nested driver
c8; scheduler, leaves and rejection unwinds c9; forks, `call.send` and the nested pipeline's binding c14.

## Unreached cells

- `r8Run` (§1.5, S2, S8, §5): Google's Maven repository refused (`dl.google.com` → 403 from the proxy, re-probed);
  environment limit, named, not counted.
- S4–S8 × E: detekt and ktlint over code not yet written; inherent.
- The tasks the plan creates over real code (`verifyAllocations`, `allocationHistogram`, `testOnJdk21`,
  `interleavingTest`): their code is unwritten; the tasks' shapes were probed in rounds 2 and 3.
- Reached this round, unreached before: the skills lint and Upkeep unit tests under Python 3.14 (installed here as
  3.14.6), and the lint claims §2.2 and §5 make.

## Skills

`large-changes.md#parts-settle-what-they-share` framed G (R1/P1 resolver, `UrlCorpusTest`'s one editor).
`toolchain.md` had nothing on what finding 4 needed: a rule placing spec rows per commit is a placement a row count
cannot check, since every count still matched; worth a lesson ("check a placement against each row's note, not the
table's totals"), not filed (no writes to GitHub in this review).
