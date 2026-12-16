# design-r4 — completeness-traceability

Documents: the design, the issue ledger, the spec ledger. Committed state at start `e2bddca`; `eaee5f7`, `ccf8eb4` and
`a15383c` landed during the round, and other reviewers edited the same files concurrently (every edit of mine by a small
unique anchor after a fresh read; all re-verified present by grep at the end). Probes:
`/tmp/claude-0/s/270675820248/scratchpad/probes/completeness-traceability-r4/`.

Skills loaded: `large-changes.md`, `claims-and-process.md`, `closing-issues.md`.

## Matrix

Columns: W = read whole (body and comments, REST, `updatedAt` recorded); A = every acceptance criterion / Done-when /
Direction item met by an SD and a named test, or the row states the part left (declined, shape, blocked); O = out-of-scope
items and deferred alternatives carried (`closing-issue-open-questions` grep run over all 137).

All 137 issues the ledger closes (124 **Closes**, 5 **Comment**, 8 **Not planned**) fetched by
`gh api repos/dexpace/java-sdk/issues/<N>` and `/comments` at about 14:00 UTC 2026-12-16; all open; newest `updatedAt`
2026-12-15T09:06:12Z; nine carry comments (#107, #219–#223, #467, #471, #472), all read.

| Group | W | A | O |
|---|---|---|---|
| Redesign #525, #527–#546, #548, #549 | done | #533 missed (F1); #525 latency is posted on #526 (SD-3, SD-6), allocation baseline committed; #530's "nothing per call" held by the gate; #532's four cases now computed by the fixed rule (F6); #542, #548 proof reach fixed (F2); #546's policy is PLUG-13 | ok (#545's optional metrics module: no pending work asked) |
| Spike #526 (Comment) | done | ok (SD-3 marked) | ok |
| #552 §2 settled #443–#447, #471, #472 | done | ok (#444 `operationName` span, #445 `defaults`, #471/#472 decision comments) | ok |
| #552 §2 remainder/partly #448, #458, #459, #460, #463, #467, #468, #469 | done | #459 missed `Paginator<T>.asFlow()` (F5); #467's comment acceptance = SD-98's test; #469 data classes per SD-101 | ok |
| #552 §3 #339, #346, #347, #353, #365, #366, #374, #396, #420, #442, #479, #361 | done | #365's doc ask unstated (F7) | #479's "a check" item: no pending work, suggestion only |
| #552 §4 #341, #343, #379, #394, #401, #405, #406, #412, #414, #424 | done | ok (#341 constructor direct, #414 `PageWalker` init, #401 bridge) | ok |
| §12 bugs #218, #220, #222, #223, #228, #235, #247, #324 | done | ok (#218's opt-in criteria superseded, stated "every caller follows redirects"; #223's interrupted-wait trail = §10.1's interrupt-in-backoff row) | ok |
| 13.1–13.2 moot #219, #225, #234, #238, #252, #259, #263, #265, #279, #281, #285, #292, #294, #316–#318, #320, #325, #356, #360, #371, #487, #488 | done | ok (#487's acceptance carried to SD-104's watchdog test) | ok |
| #27 (Comment) | done | "validation" override missed (F4) | ok |
| 13.4 #107, #108, #230, #236, #237, #239, #243–#246, #248, #249, #254, #257, #258, #260, #262, #266, #268, #270, #271, #276, #282–#284, #297, #302, #312–#314, #397, #477 | done | ok (#262's server address/port in SD-62; #276 via `execute`) | ok (#477 → #309, referenced) |
| 13.5 #221, #264, #291, #376, #390, #392, #418, #476 | done | #221 shape unstated (F3); #418 catalog entry; #476 one test per site incl. SSE reader | ok (#476 → #323, #255 referenced) |
| 13.6 #331, #484, #514, #515 | done | ok | ok (#515 → #333, #484, #231) |
| Cross-document: closing block = **Closes** rows | `diff` exit 0 after all edits; no keyword before `#` outside `Closes` lines (regex) | | |
| §15 counts | re-derived: 345; verdicts 77/69/66/54/36/17/13/7/3/2/1; 124/95/69/44/8/5; 6 confirmation rows | | |
| SD / M / § references | SD-1…107 all defined, none dangling; M1…M22 defined; ledger `§` refs resolve (the others are product-spec/RFC sections) | | |
| Requirement IDs | every ID the design and issue ledger cite is at base or a spec-ledger row | | |
| Issue numbers | every number in design and spec ledger has a row, but PRs #134…#152, #553 | | |
| Tests named in closing rows | each exists in the design (script) | | |
| Session artifacts, width | none; only unbreakable command/path lines exceed 120 | | |
| Moved since round 3 | §1.3's last table moved to ledger 13.7 by another reviewer: no stale "last table" reference; #366, #263 statements agree | | |

## Findings (all fixed)

1. issue — #533's Done-when "each service is covered on blocking, executor and virtual-thread paths": the ledger row
   claimed it, but §6.7 named no path and §6.2.6 filtered `testOnJdk21` to "the engine and propagation tests", so
   `WaitsTest`, `ForkTest` and `SidePipelineTest` never ran on a virtual thread (a monitor held across a park in a wait
   or fork goes unseen). Text from `e70d378` (ledger) and `a406a72` (filter). Narrowed/added: the filter names §6.7's
   four classes; §6.7's Tests gets one sentence naming the paths; ledger #523 row updated. Plan S4 commit 9 still states
   the old filter (plan left alone this round).
2. issue — §7.3's sweep (#542's and #548's proof) missed deleted names base files outside its exclusions use: a fourth
   pattern I measured matches 113 lines in 18 files at `a204323`, 93 on no line the three commands match, e.g.
   `docs/codegen/service-method-tiers.md`'s `ThrowOnHttpErrorStep`/`HttpRedirectOptions` and `docs/io.md`'s
   `LoggableResponseBody`, which §9.2's partial rewrites never reach. Text from `e70d378`. Added two commands (the other
   §7.1/§7.2 names; SD-58/60/69's names while confirmed), one paragraph with the measurement, and the English-word /
   OpenTelemetry-type names read hit by hit. Checked: no spec-ledger amended/new/deleted text names an added name;
   `MAX_RETRY_ATTEMPTS` left out (kept CFG-3 uses it as a key example).
3. issue — #221's acceptance asks the per-call `timeout` to bound body reads; SD-104 bounds them by the builder's
   `readTimeout`. The ledger row and `Closes` line gave no shape. Row from `7058518`. Added the shape to both.
4. issue — #27's acceptance "per-call timeout/validation/credential override": the response-validation override is
   neither built nor recorded as declined. Row from `b8cee26`. Added the decline (ThrowOnHttpError per pipeline,
   approved design §8; derived pipeline) to the ledger row and design §1.3.
5. issue — #459's proposal lists `Paginator<T>.asFlow()`; not built, not recorded. Row from `b8cee26`. Added to the
   decline (approved design §10.1's adapter list), ledger row and design §1.2.
6. nit — §10.5's computed rule "`http` to a trusted origin with credentials throws" reads caller-set credentials as
   throwing, against SD-43, TRUST-4 and #532's fourth Done-when case. From `a406a72`. Reworded (Auth selecting an
   authenticator; trusted requests carry what the caller sets, any scheme).
7. nit — #365 asks the docs' mentions updated; two of its three documents are historical (SD-90). Row from `b8cee26`.
   Added the shape.
8. Coordinator's decision (credential leaks are draft security advisories): removed the three `Closes #<…>` advisory
   placeholders; ledger filing section lists the advisories (M13, M15, M17's two, M19) with no row and no block line;
   Proof paragraph never quotes an advisory input's base result; block line "Security advisories fixed here: by
   identifier once published"; SD-92 paragraph (no outcome, nothing public before publication, routes A/B from the
   plan's §1.3, maintainer records the merge commit after merge); SD-94 (re-search does not find them, no row); SD-40's
   "closes with this PR" (from `a406a72`) replaced. A concurrent reviewer then made the caller-set `Proxy-Authorization`
   fixed (SD-31) and the M18 NPE closing; their edits and mine reconcile (checked).

Net lines (mine): design about +28; issue ledger about −3; spec ledger 0.

## Not fixed

None.

## Unreached cells

- Each closing issue's reproduction run at base and head: not runnable before the build (the Test plan's job).
- Semantic read of the 575 spec-ledger rows: not this round's assignment.

## Needs maintainer confirmation

None new. The advisory route (A or B) is the maintainer's, already recorded in the plan's §1.3 and now cited by SD-92.

## Skills

`closing-issues.md#closing-issue-read-whole` and `#closing-issue-open-questions` gave the method and the grep; they
held. The grep's word list misses criteria phrased as acceptance checkboxes or Done-when (F1, F4 were found only by
reading whole). `claims-and-process.md#citation-per-case` described F2's class. Nothing wrong found in them.
