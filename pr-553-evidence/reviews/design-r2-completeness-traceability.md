# design-r2 — completeness-traceability

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (edited concurrently; every edit by a
small anchor after a fresh read; all of mine re-verified present by grep after the others' edits landed). Base
`a204323` (remote `main` still `a2043235…`, 2026-12-16; no issue created since 2026-12-16; no open PR). Ledgers not
touched.

## Round-1 fixes re-verified

| Round-1 fix | Holds? |
|---|---|
| §1.1 override sentence; all #552 in the PR; SD-98, §4.15 SD-99–SD-107 | yes |
| SD-29 body-read bound (SD-104, #221) | yes |
| SD-92 one moot rule (bugs keyword, non-bugs comment) | yes, but #343 was missed (finding 1) |
| §1.3 verdict tables; #476, #291, #263 | yes |
| #297/#260 class 2; #503 open; `AuthorizationHeader.toString` redacts | yes |
| pathspec `'sdk-*/src/main/**'` at the header, SD-58, §7.3, SD-98, SD-107 | yes (header's 26 files / 10 commits re-derived) |
| §2.2 derivations | yes |
| #445/#446/#447 shapes stated | yes |
| A.6 | yes (one row updated, finding 16) |
| r1 unreached "BCV `nonPublicMarkers` on file facades" | now reached by §B.1's last run (another reviewer's probe) |

## Matrix (rows = sections/decisions; columns = checks)

Columns: M = mechanical consistency (SD refs exist and agree, renamed types, requirement ids, cross-refs,
confirmation list); T = traceability (issue → SD → test → slice); D = decisions stated as made, one result; C = claims
(counts with command and revision); P = process (`large-changes.md`, `closing-issues.md`, prose hygiene).

| Row | M | T | D | C | P |
|---|---|---|---|---|---|
| Header | confirmation list = body's 9 (SD-3, 6, 31, 52, 58, 60, 69, 82, 98): ok | n/a | ok | 10 commits, 26 files re-derived: ok | base named; origin/main unmoved: ok |
| §1.1 | ok | ok | ok | ok | ok |
| §1.2 | fixed: #343, #218, #468 (1, 7, 10) | all 41 open #552 sub-issues present (`552-subs.tsv` vs §1.2 numbers: none missing) | ok | ok | fixed (1) |
| §1.3 | fixed: "closed #150" is a PR (12) | classes 1–4 issues each traced to an SD or test or the ledger; states read by `gh api` (only #32 and PR #150 closed, both cited as closed) | ok | 184 from §12: ok | ok |
| §1.4 | ok | ok | ok | ok | ok |
| §2 | fixed §2.1 row label (18) | n/a | n/a | fixed §2.3 (19): all six rows re-derived | ok |
| §2.5 | fixed #150 (12) | ok | n/a | ok | U cells named: ok |
| §3 | fixed rows 11, 19 (9, 17) | ok | ok | ok | ok |
| §4.1 SD-1–4 | ok | fixed SD-1 closes column (11) | ok | ok | ok |
| §4.2 SD-5–9 | ok | ok | ok | ok | ok |
| §4.3 SD-10–13 | ok | ok | ok | ok | ok |
| §4.4 SD-14–23 | ok | ok | ok | ok | ok |
| §4.5 SD-24–28 | ok | ok | ok | ok | ok |
| §4.6 SD-29–34 | ok | ok | ok | ok | ok |
| §4.7 SD-35–39 | ok | ok | ok (deciding inputs present) | ok | ok |
| §4.8 SD-40–46 | ok | ok | ok | ok | ok |
| §4.9 SD-47–53 | ok | ok | fixed SD-47 order (3) | ok | ok |
| §4.10 SD-54–68 | ok | ok | fixed SD-62 attempt-span name (20) | ok | ok |
| §4.11 SD-69–73 | fixed SD-70 vs SD-26 (2) | ok | fixed `errorType` (21) | ok | ok |
| §4.12 SD-74–78 | ok | fixed SD-75 slice (11) | ok | ok | ok |
| §4.13 SD-79–88 | ok | ok | ok | ok | ok |
| §4.14 SD-89–98 | ok | ok | ok | ok | fixed SD-92 (5) |
| §4.15 SD-99–107 | fixed CFG-18 (4) | ok | ok | SD-99's 20/10/1 and SD-101's 12 re-derived | ok |
| §5 | ok | ok | ok | ok | ok |
| §6.1–§6.4 | fixed §6.2.2 (2), §6.4 comment (8), §6.2 #218 (7) | ok | ok | ok | ok |
| §6.5–§6.9 | fixed §6.5 #453, §6.9 #365, §6.8 rows and `HttpLogLevel` (7, 1, 14, 22, 23) | fixed §6.7 test (3) | ok | ok | ok |
| §6.10–§6.18 | fixed §6.18 TRANSPORT-37, CFG-18 (13, 4) | ok | ok | ok | ok |
| §7 | fixed §7.1 CFG-21 (4) | ok | ok | §7.3 counts: r1-derived | ok |
| §8 | fixed §8.1 conditions (15), §8.3 span row (20) | every SD that changes a signature has a §8.2 row (checked SD-13…SD-107; SD-105/107 symbols are not in any dump: `git grep … '*/api/*.api'`) | ok | ok | ok |
| §9 | fixed §9.1 CFG rows (4) | ok | ok | 664 rows re-derived | ok |
| §10 | ok | fixed mutation row (3) | ok | ok | ok |
| §11 | fixed refusal row (6) | ok | ok | ok | ok |
| §12 | ok | dated REST search re-run: 0 issues | n/a | ok | ok |
| App. A | fixed A.1 #2, #5, #33; A.4 rows; A.6 #543 (9, 16, 17) | A.4 row added for SD-47 | ok | ok | ok |
| App. B | fixed line wraps in B.1 | n/a | n/a | not re-run | ok |

Mechanical checks run on the final text: SD-1…SD-107 each defined once, every `SD-n` mention in range (also every
`SD-a–SD-b` range); every requirement id cited exists in `docs/product-spec.md` or is in §9.1's new-id ranges, and no
new id collides with an existing one (script); every `§n` reference to this document resolves to a heading; old names
(`HttpClient`, `HttpPipelineBuilder`, `*Builder`, `util.`, `generics.`, `InstrumentationContext`, `TraceId`,
`FakeHttpClient`) remain only as base-state, rename-row or probe references; no session artifact or internal finding
label in the prose (grep); prose lines ≤ 120 but two unbreakable code spans (a `git grep` command in SD-58, a skill
anchor in SD-75).

## Findings (all fixed)

1. issue — §1.2 "#552 §4 folds", §6.8 Logging row, SD-92: #343 (labelled tech-debt) was closed by keyword while SD-63
   deletes `LoggableResponseBody`, making it a moot non-bug, which SD-92 closes after merge as not planned. Fixed in all
   three. Miss of round-1 cell §1.2 × T ("moot handling inconsistent" was fixed without this issue).
2. issue — SD-70's `DeadlineExceeded`/`CallCancelled` row ("never by the … scheduler thread") and §6.2.2's PIPE-58
   statement contradicted SD-26, whose rejection unwinds run engine and plugin code on the rejecting thread. Fixed both.
3. issue — SD-47/SD-48: the restore order of propagators was unstated, and it decides the result: `MdcSnapshot.restore`
   calls `MDC.setContextMap` (replaces the map) and `makeCurrentWithLoggingContext` puts `trace.id`/`span.id`
   (`SpanLoggingExtensions.kt`, `MdcSnapshot.kt` at `a204323`), so restoring the MDC after the call span drops the trace
   id in every hook. Fixed: SD-47 fixes the order (MDC, application propagators, call span) with a deciding input;
   `PropagationTest` row, §10.6 mutation, A.4 row. Miss: round-1 matrix had no §4.9 row (cell left unlisted).
4. issue — SD-107 deletes `Futures.delay`, which CFG-18 (SHOULD, §16.4) asks for, and §7.1 deletes `interruptibleFuture`,
   which CFG-21 describes; neither was named. Fixed: CFG-18 deleted (successor CALL-9) in SD-107 and §6.18; CFG-21
   amended in §7.1; §9.1's §16 entry lists them. Miss: round-1 cell §9 × T.
5. issue — SD-92 did not apply `closing-issue-read-whole`, `closing-issue-open-questions` or
   `closing-issue-cited-in-the-tree`; at `a204323` 12 lines of `docs/codegen/*` call #467/#471/#472 undecided
   (`git grep -nE '#(467|471|472)([^0-9]|$)' a204323 -- docs/codegen | wc -l` → 12) and `design-rules.md` states #476's,
   #258's and #448's defects as current. Fixed: SD-92 paragraph with the command. Miss: round-1 cell SD-92 × P.
6. issue — §11's refusal row said the governed part "is rebuilt"; the header and SD-92 (4) make its build wait for the
   answer. Fixed.
7. nit — #218 (an enhancement, async redirects) was called a moot bug in §1.2, §6.2 and §6.8; its ask is met. Fixed.
8. nit — §6.4 comment "compiled top-level as HttpPipelineBuilder"; §B.1's last run compiled the nested builder. Fixed.
9. nit — confirmation marks missing at §3 row 11 (SD-69), A.1 #5 (SD-6), A.1 #33 and A.4's two ladder rows (SD-60),
   A.4's native-redirect row (SD-31). Fixed.
10. nit — §1.2's #468 cell named only SD-58's refusal; SD-69's also leaves part of #468. Fixed.
11. nit — SD-1's "Closes or advances" lacked #443–#447, #471, #291 (S4), #339 and the partial #448/#460/#463 (S6), #366
    (S7), #442 and #459 (S8), #472 and #374 (S9); SD-75's `Tracer` change had no slice. Fixed (S7).
12. nit — "closed #150" (§1.3, §2.5, SD-98, A.4): #150 is a closed pull request (`gh api …/issues/150`: a PR, not
    merged). Fixed.
13. nit — §6.18 "a new TRANSPORT requirement" → TRANSPORT-37. Fixed.
14. nit — §6.8 `HttpLogLevel` lacked the `fromConfiguration` companion SD-98 moves unchanged (signature read at
    `a204323`). Fixed, marked not recompiled.
15. nit — §8.1 stated the SD-58/SD-69/SD-98-slot deletions unconditionally. Fixed with a note.
16. nit — A.6 #543 named only `monitorIdle`; after a concurrent SD-73 change the guard's test is `EmitTest`. Fixed.
17. nit — A.1 #2 and §3 row 19 omitted `eventPath`/`eventPathMonitorIdle`. Fixed.
18. nit — §2.1 "Rewritten in place" lists `HttpClient.kt` (SD-103 renames) and `BearerTokenProvider.kt` (SD-61
    deletes). Fixed label.
19. nit — §2.3 files and lines had no command and two lists ended in "…". Re-derived every row at `a204323`
    (22/6,995/311; 17/8,152/319; 5/1,958/80; 16/2,100/119; 9/1,325/41; 4/1,053/39: all match) and added the derivation
    with the file sets. Miss: round-1 cell §2 × C.
20. nit — SD-62 left the attempt span's name open, and §8.3 lacked the new call-span parent. Fixed: `http <method>` as at
    `a204323` (`DefaultInstrumentationStep.kt:79–81`); §8.3 row.
21. nit — SD-70's `errorType` "exception class name" admitted simple or qualified name; fixed to `Class.getName()`
    (#263: the simple name of an anonymous class is empty).
22. nit — §6.9 "#365 (if SD-58 is confirmed)" vs §1.2 (closed either way). Fixed.
23. nit — §6.5 "Resolves #453" vs §1.2 (left open). Fixed to "advances".

Collision: SD-73 and §10.6 were changed concurrently (payload guard held by `EmitTest`, not the gate pairs); A.6 #543
reconciled to it. No other collision.

## Not fixed
None of my findings. Two prose lines stay over 120 characters because each is one code span. At my final pass four
more prose lines over 120 characters sat inside text other reviewers were still editing (SD-70's `emitIfObserved`
paragraph, SD-83's size-cap sentence, an SD-10x line near file line 1617, a §6.5 skill link near line 2110); left to
their authors to avoid colliding with edits in progress.

## Unreached cells
- The issue and spec ledgers (instructed to leave them); so the 184's per-issue rows and the 399-row split stay
  unchecked here.
- Reading every closing issue whole for its open questions (about 130 issues): left to PR time, which SD-92 now
  requires.
- §B's probes were not re-run.

## Needs maintainer confirmation
No new decision marked.

## Skills
`large-changes.md` and `closing-issues.md` helped: the `closing-issue-cited-in-the-tree` Probe found the stale
`docs/codegen` and skills sentences. Nothing wrong found in them this round.
