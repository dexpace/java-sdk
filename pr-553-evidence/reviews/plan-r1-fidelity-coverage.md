# plan-r1 — fidelity-coverage

Plan under review: `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md` (working tree, edited
concurrently). Design and ledgers as in the working tree / HEAD `a12d462` during the review. Probes and scripts:
`/tmp/claude-0/s/270675820248/scratchpad/probes/fidelity-coverage-plan-r1/` (`tools/plan_rows.py`, `tools/sdmap.py`,
`tools/plants.py`, `tools/sd4.py`, `gitadj/`).

## Matrix

| Check | Method | Result before fixes | After fixes |
|---|---|---|---|
| (1) every SD-1…SD-107 in a named commit or stated as needing none | `tools/sdmap.py`: every `SD-n` (ranges expanded) located by plan section / commit row | 5 SDs never cited (SD-12, 15, 24, 37, 97); SD-10 only in §5; SD-73 only in §7. SD-12/15/24/37 were built in S4 commit 8 without citation; SD-97's review duty unstated (another reviewer then added §2.4's detekt bullet) | every SD cited; commit-less ones are process (SD-1, 2, 3, 9's contingent commit, 93, 94, 96), cross-cutting rules (SD-10 and SD-12/75 in §2.2, SD-97 in §2.4) or slice-level (SD-6, 34, 73, 89, 95) |
| (2) §7 deletions in named commits; nothing deleted §7 omits | each §7.1/§7.2 row mapped by hand to a commit | all §7.1 rows mapped, but S7 commit 4 omitted `Tracer`'s companion helper; plan deleted three things §7.1 did not list (`RequestOptions.tags` S9/8, `SC_*`/`isErrorStatus` S9/3, `HttpInstrumentationOptions.meter` S7/2); `LeakDetector.kt`'s `CTX-19` hand-sweep in no commit; §5's dump check one-way | §7.1 gains the three rows (design fix); S7/4 deletes the helper; S9/4 sweeps `CTX-19`; §5 step 2 two-way |
| (3) every non-`keep` spec row in exactly one commit, in SD-4's slice | `tools/plan_rows.py` (402 rows: 165 amend, 117 delete, 2 move, 118 new, from the ledger's own grep) vs §3.4 and every commit table; `tools/sd4.py` vs SD-4's per-section row | all 402 in §3.4 once and in commit tables once, slices agreeing; but D1–D3 held 14 rows jointly (not one commit); SD-4's per-section row disagreed with the plan (and SD-2) on 219 of 402 rows; rows whose §10.8 test lands later (CALL-17, RETRY-13, AUTH-27, PIPE-50, CALL-18) and TRUST-8 (waits on SD-52, built in S4/14) placed early; rule 2's "a new row by its section" did not produce the table | 402/402 each in exactly one commit (`tools/plan_rows.py` → no missing, no duplicate, no slice mismatch); SD-4 rewritten per row (design fix); rule 2 rewritten to the test that drives the note |
| (4) closing/comment/not-planned rows map to a commit; body block equals ledger's | ledger rows (124 Closes, 5 Comment, 8 Not planned at `e32a1fe`) vs `#N` in slice sections | 60 rows named by no slice section; closing block text stale against the ledger's advisory routing | new §3.5 maps all 60 (proof commit + deleting commit); script → 0 unmapped; §2.3 block = ledger §16 plus its advisory line by §1.3's route |
| (5) every §10 test and plant written in a named commit, before or with its code | `tools/plants.py` over §10.6's rows (134 at review end) both ways; §10.1–§10.5, §10.8 read by hand | 18+ §10.6 plants in no commit, 6 plan plant names absent from §10.6 (renamed/stale), `UrlCorpusTest` and `MonitorRecipeTest` in no commit, §10.3's "arm the `AsyncTimeout` with `remaining()` unrounded" plant missing | every §10.6 rule named in a commit (4 by an unambiguous prefix); no stale plant name; both test classes placed |
| (6) every "needs maintainer confirmation" in §1.1 with the step it blocks | design header list (11) vs §1.1; each refusal alternative traced to its commit | all 11 present; SD-58's refusal (a `Logging` option) lands in S6 L1, not S7/3; SD-69's refusal changes S7/4; SD-60's refusal adds #420 item 3; SD-6's refusal changes NFR-18's value | rows corrected; S6 and S7 Entry lines match |
| (7) no contradiction of a decision | read each step against the decision it cites | `-PjmhLatency` (no such switch; SD-6 names the JMH-jar run; fixed concurrently by another reviewer); §1.3 route B "or records disclosure is accepted" vs SD-92; caller-set `Proxy-Authorization` "left open" vs SD-31 (now fixed); M18 `CONNECT` 407 **Referenced** vs SD-31/ledger (now **Closes**); `testOnJdk21` filter vs §6.7; S6 shared facts "own sections" false | all fixed |
| (8) design preconditions in the plan | SD-91, SD-94's list, §12, base drift | P2, P3/P4 (lists match SD-94), P8 (§12 terms identical), P7 present | unchanged; §1.4 updated to the ledger's outcomes |

No cell unreached.

## Findings

1. **issue — design SD-4, plan §3.4/§3.3/S6 shared facts.** SD-4's `docs/product-spec.md` row assigned sections to
   slices (SEAM-29 S2 — a `keep` row; §19/§20 S10; §15 S6 …), while SD-2 and the spec ledger apply a row in the slice
   building its behaviour. Probe: `tools/sd4.py` → 219 of 402 rows off SD-4's slice (e.g. XCUT-1/3/4/11 in S4, NFR-17
   in S1, CTX deletions in S9). The plan silently reread SD-4 as "owner among parallel parts", and its S6 shared-facts
   row claimed each part writes "its own sections" — false: Retry, Auth and Redirect all amend §19; Logging and
   Redirect §10.2; three parts §6. Probe `gitadj/`: two branches editing adjacent lines (XCUT-16 Auth, XCUT-17 Redirect,
   consecutive at `a204323`) → `CONFLICT (content)`, and §3.3 resolved conflicts only in the appendices. Fix: SD-4's
   row now owns the spec per row (SD-2, §10.8), structural edits by the first slice, joins keep both sides' rows in ID
   order in the body too; plan §3.4 intro, §3.3 conflict rule and S6 shared-facts row updated; §8 records the
   correction.
2. **issue — plan S8 adapters.** 14 spec rows given to "D1–D3" jointly. Fix: split by the last adapter each text
   names (D2: ASYNC-10, 21, 26, SEAM-24, SSE-39; D3: ASYNC-6, 19, 23…25, SEAM-18, 30, deleted ASYNC-7; D4 gains
   SEAM-17, whose "virtual threads need no adapter" is D4's).
3. **issue — plan §3.4 rule 2 and rows.** Rule placed rows by their Design column only; five rows' conformance needs
   later code (CALL-17's 503→retry→302 and AUTH-30's replay; RETRY-13's side-call retry; AUTH-27's slot order;
   PIPE-50's `Idempotency` line; CALL-18's async wake) and "a new row by its section" did not produce the table. Fix:
   rule 2 now lands a row with the test driving its note (§10.8); CALL-17 → J3, PIPE-50 and AUTH-27 → J1, RETRY-13 → J2,
   CALL-18 → S4/9; TRUST-8 (waits on SD-52 for its side-call sentence) → S4/14; §3.4 table updated.
4. **issue — design §7.1.** Missing `RequestOptions.tags`/`Builder.tag(…)` (SD-16), `HttpExceptionFactory`'s 20
   `SC_*` ints and `isErrorStatus` (SD-68; `grep -cE 'private const val SC_'` at `a204323` → 20) and
   `HttpInstrumentationOptions.meter` (SD-69), all in §8.2 and deleted by the plan. Fix: rows added.
5. **issue — plan §5 step 2.** Dump check only one-way (removals ⊆ §8.2), so a §7.1 deletion no commit makes passes.
   Fix: every kept §8.2 row must show among the removals; added types in SD-10's package.
6. **issue — plan §3.5 (new).** 60 Closes/Comment/Not-planned rows mapped to no slice ("and their folds"). Fix: §3.5
   maps each to the commit writing its proof and, for moot issues, the commit deleting the code; S6/S8 Goals and J3
   point to it. Script check → 0 unmapped.
7. **issue — plants (§10.6, §10.3).** Added to their commits: relative `Location` (R1); paginator userinfo/origin
   functions (P1); `UrlRedactor` sentinel and `redactUrlValue` scheme-relative (S4/1; JDK-message row S5/3); event
   URL header (S4/11); log/event query names, Logging-at-NONE stage (L1); side Redirect body (J2); plain-proxy 407,
   `Proxy-Authorization` only to a proxy, null JDK body (S5/4); Auth trust function (A1); bearer clock (A2); JDK
   `get()` `CancellationException`, JDK 11 late response, deadline through both members (S5/3); watchdog after
   `execute()`, `AsyncTimeout` unrounded, interrupt-at-return stage plant (S5/2); its fast-path plant, cancel never
   interrupts, region-exit CAS (S4/9); class loader, buffered read arms nothing (S5/5); zero read on the observer (L2).
   Stale names replaced ("Origin compared with ASCII-only folding" → "Lookalike hosts have no origin"; "OkHttp turns an
   interrupt…"; "JDK < 16 no native cancel"; "JDK `execute` reaches its late response"; "The transport contract
   reaches both members"; a non-existent "`install()` scope" removed).
8. **issue — tests in no commit.** `UrlCorpusTest` (design §10.5; replaces #515's generated set) → S4/1 rows (b)–(d)
   with OkHttp as a `sdk-core` test dependency, (a) in S4/13; `MonitorRecipeTest` (§6.9; #545, #263) → S7/5.
9. **issue — coordinator item: `testOnJdk21` filter.** S4/9 stated "engine and propagation tests"; design §6.2.6/§6.7
   and #533's row need `WaitsTest`, `ForkTest`, `SidePipelineTest` and `UrlCorpusTest`. Fix: S4/9 filters engine
   tests, `WaitsTest`, `UrlCorpusTest`; commits 10 and 14 add the others; Verify re-checks after 10 and 14 and counts
   commits 1/14 as build-script changes.
10. **issue — coordinator item: §7.3 sweep.** S9 exit ran "first and third commands", S10 exit and §5 step 4 "three
    commands"; §7.3 now lists more plus hit-by-hit reads. Fix: "every command" (the fifth without a refused SD-58/60/69's
    names), the hit-by-hit reads, the hand-swept ids; no count stated.
11. **issue — coordinator item: advisory routing.** §1.3 still said the caller-set `Proxy-Authorization` is left open
    and that advisories get ledger rows; route B allowed "disclosure accepted" against SD-92; §1.4 had M18's `CONNECT`
    407 as **Referenced**; §2.3 and §6 did not carry SD-92's identifier-only line and merge-commit record. Fix: all
    aligned with SD-31, SD-92 and the ledger; advisory reproductions' results kept out of public text (S4 exit, S5 exit,
    P1); S5/4 builds the interceptor and the null-body read.
12. **issue — §1.1 refusals.** SD-58 blocks S6 L1; SD-69 blocks S7/4 too; SD-60's refusal adds #420 item 3; SD-6's
    refusal changes NFR-18's reference value; SD-31 row names all three proxy fixes as separate questions.
13. **nit — L2/E1 and SD-107.** The observer and SSE reader must read through S4's shared read function; stated.
14. **nit — §2.2.** Added one rule: SD-10 package, SD-12 names, SD-75 shapes; ported tests carry dispositions and no
    #479 marker. S4/8 now cites SD-12, 15, 24, 37; §2.4 cites SD-97.

## Not fixed

- Two overlong lines another reviewer was editing (§3.3 "S4 adds up front…", S8 shared facts), left to that edit.
- The plant names "Retry-safety", "Interrupt handshake (both)", "Unchecked user exceptions skip `onFailure`", "A bound
  call takes its parent's deadlines" are prefixes of §10.6's rule names; unambiguous, left.

## Needs maintainer confirmation

None new. SD-4's change aligns it with SD-2 (no approved choice reversed).
