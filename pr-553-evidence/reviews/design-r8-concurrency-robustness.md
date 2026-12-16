# design-r8 — concurrency-robustness

Documents: the design, both ledgers, the plan (`docs/superpowers/`), from `4ade8be`; HEAD moved to `864b6ae` during the
round (the main session committing reviewers' edits, mine included, in `f49a0a1`, `cd1633c`, `b77e035`). Every edit
re-read its region first. Skill references loaded: `java-sdk-reviewing-prs/references/concurrency.md`, `robustness.md`,
`java-sdk-designing-code/references/design-rules.md`, `java-sdk-verifying-changes/references/mutation.md`.

Probes: `/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r8/`
- `lin8/` (round 7's Lincheck prototype, copied): `ratejdk.sh` → `ratejdk-400.log` (each of the 14 plants in a JVM of
  its own at 400 invocations on JDK 8u514, 11.0.33, 17.0.21, 21.0.13); `jdk11.sh` → `jdk11-ownflags.log` (the own-flags
  plant on 11.0.33: 230 in each of 3 JVMs, no failure at 200; clean at 400); `textrule.sh` → `textrule-8.log` (the
  prototype switched to SD-27's abort rule, `-Dtext.abortRule=true`: 15 scenarios clean at 200, `boundKind2` clean,
  every plant at the same invocation as before); `src/proto/NestedHandle.java` → `nested.log`, `seq.log` (two calls, a
  nested call committing its response against the outer cancel; with and without SD-45's hook, and the plant
  `HOOK_READS_FIELD`); `src/proto/Refused.java` (a refused bound registration's abort kind, with the plant).
- `model8/CallModel.java` (round 7's model plus one probe row, `-Dprobe.pipe59=true`) → `pipe59-probe.log`.
- `sseclose/SseCloseBase.java` → `base-okhttp.log` (at `a204323`, an `SseStream` over a direct OkHttp call closed from
  another thread during a stall).

## Assignment (1): the protocol re-derived from the current text, step by step

| Step (text) | Lincheck prototype (`proto/CallState`) | `CallModel` / `NestedCallModel` | Verdict |
|---|---|---|---|
| Flags: abort bit set by CAS "only while done is not set" (SD-27) | sets one only while no abort bit is set either (first abort wins) | only while done and that same bit are clear | prototype stricter than the text; re-run under the text's rule: same verdicts (`textrule-8.log`); stated in §B.20 (F7) |
| Cancel order: flags → table → under lock snapshot + interrupt (found clear = delivered, never self) → cascade forks and bound calls with this call's abort → hooks → leaf | same | same | match |
| Region entry: owner CAS, else yielding `tryLock()` loop, refused under the lock when aborted | same (`lockAny`) | same | match |
| Region exit: owner CAS, else under the yielding loop, clear the flag iff delivered | same | same | match |
| SD-33 region-end check reads the binding chain | `regionEndCheck` + `abortedHereOrAbove` | nested driver reads O's flags | match |
| Driver: no flag clear; cancels only when neither call nor any bound-to call is aborted; yields until the cancel's resumption | n/a (no driver) | `SYNC_KEEPS_FLAG`, nested driver | match; the text's reason "(the interrupt is that abort's)" was false for a top-level caller's own interrupt (F3) |
| Refused bound registration: "cancelled before it sends" — kind unstated | parent's abort, else cancelled | nested model: always cancelled | text silent, encodings disagree (F4) |
| Bound-call registration removed when it ends | never removed (a cancel of a done call does nothing: equivalent) | removed | equivalent for the rows |
| Hooks field, markers, leaf order | same | same | match |
| Committed nested call's exchange vs the outer abort / outer handle | not in the models or scenarios | not modelled | text had no path (F1) |

## Assignment (2): which call a nested pipeline's abort handle reaches — decided

While the nested call runs, the outer cancel reaches it through its registration (before the outer attempt's hooks,
CALL-7's order; with the outer abort's kind, the deadline cascade). Once it returns its response it is committed and
its registration ends, so nothing reached its exchange: an outer cancel while the outer engine held the response (a
hook, interceptor or Logging reading the body) aborted nothing, and the delivered response's handle — which the outer
engine sets to its own call — fired the outer attempt's hooks, which held none. Decided: both, outer first: the handle
is the outermost call's, and `asTransport()` registers on the outer attempt one `onAbort` hook holding the nested call
that fires its delivered attempt's hooks (the hook phase, as for any transport's exchange after headers). The hook must
hold the call, not read the response's field when it fires (it would find the outer call and reach nothing: plant
`HOOK_READS_FIELD`, `seq.log`). Late cancel after the outer delivery still aborts nothing (ASYNC-20).

## Assignment (3): the Lincheck verdict rule and the toolchain

Invocation at which each plant failed (400 budget, one JVM per plant and JDK; Lincheck seeds `Random(0)`):
11 of 14 equal on 8u514/11.0.33/17.0.21; re-read before registering 12/8/8; no check after arming 31/23/23; own-flags
check 100/230/192. On 21.0.13 four plants not found within 400 and one stopped on Lincheck's
`IndexOutOfBoundsException`. So "200, twice the latest kill" held on JDK 8 only; on JDK 11 a 200 budget passes the
own-flags plant (shown: no failure at 200). The text named no toolchain for the margin, and nothing would catch a change
of the task's launcher: the plants run once, at S4, and re-run only when a planted file changes (F2).

## Assignment (4): round 7's moved text; its unreached cell

Round 7's hunks in this angle (SD-26's yield and driver rule, SD-27's lock-everywhere rule and *Rejected*, SD-33's
binding-chain check, SD-30's HTTP/2 and connect `InterruptedException`, §6.2.6's PIPE-59 deadline row, §6.7's cascade
row, §10.6's SD-33 fifth plant, §10.9's twelve scenarios and budget, §B.20's new paragraphs, plan §2.4 and §7, S4
commits 9/14): read deep; re-derived above; F1–F4 and F7 are the defects found there or beside them. SD-30's connect
path: the consumed-and-restored flag sits inside ASYNC-4's stated limit; consistent. Round 7's unreached cell (ordered
tests and Lincheck over the engine itself) stays unreached: no engine code exists until S4.

## Coordinator's two questions (performance angle)

- **(1) `call.send`'s committed response held by a handler, the parent cancelled afterwards.** Decided as the rules
  say (CALL-7: a committed call is not cancelled; ASYNC-20): the response is the handler's to read and close, as a
  delivered response is its caller's; the parent's cancel reaches it only as the interrupt of the handler's thread in
  its region, so an uninterruptible read (OkHttp over HTTP/1.1) ends when it returns or at the idle read timeout, as a
  caller's body read does (CALL-4). It differs from the nested pipeline because that response is still the outer
  attempt's own until the outer call delivers it. No mechanism added; stated in SD-52 (F6).
- **(2) Fast path 1's response carries no handle.** Async: n/a, `sendAsync` never takes a fast path (SD-18); deadline:
  n/a, fast path 1 runs only without a timeout, and on the engine path too neither a deadline nor a cancel after
  delivery touches the body (CALL-4, ASYNC-20). The one mechanism that does reach a delivered body is the abort handle
  an `SseStream` closed from another thread fires (SD-83, SSE-31): a fast-path-1 or direct `execute(request)` response
  had none (`Call.NONE` drops hooks, CALL-3), so the close could not end a stalled read — with `readTimeout(ZERO)`, the
  setting the docs give for SSE, never. At `a204323` the close ended that read about 100 ms later (`base-okhttp.log`,
  three runs, JDK 21.0.13) by closing the body under the reader (#260's race). Fixed (F5); fast path 2 also had no
  stated handle (SD-18's shared-function list), now stated.

## Findings

1. **issue** — SD-45, SD-27 (nested call's registration, `d59599e`; the handle field, `53c7e6e`). A committed nested
   pipeline's exchange was reached neither by the outer call's abort nor by the outer response's handle. Consumer: an
   `asTransport()` user whose outer call is cancelled while an outer interceptor or Logging reads the body, or whose SSE
   stream is closed from another thread, keeps a blocked read (OkHttp HTTP/1.1, or forever with read timeout 0).
   Probe: `NestedHandle` race, 400 invocations, JDK 8u514 and 17.0.21 — text: "exchange aborted 0 times"; fix: no
   failure; seq: outer handle reached nothing / once. **Fix (added):** SD-45's hook holding the nested call; SD-27's
   handle sentence (each engine writes its own call) and *Rejected* clarified; §10.9 row + two plants + the ordered
   test; TRUST-8 text and conformance; A.4 row; §B.20 evidence; plan S4 commit 14; M24 wording (the measured hook held
   the response; one reference either way). The design-reuse-performance angle priced the hook at 16 B (M24 552 B,
   SD-6 296/136 B) concurrently.
2. **issue** — §10.9 / plan §2.4 (the budget, `89ee3e6`/`4ade8be`). The "twice the latest kill" rule named no
   toolchain; on JDK 11.0.33 a 200 budget misses the own-flags plant (230). **Fix (narrowed + one guard):** the rule is
   stated for JDK 8 with the per-JDK figures; the test fails (never skips) unless `java.specification.version` is
   `1.8`, so moving the task re-measures first (plan: shown once after commit 9 on the JDK 21 launcher); another JDK 8
   build is stated as unmeasured; §B.20 evidence.
3. **issue** — PIPE-59 (ledger, `ebe17d1`), §10.9's sync-caller row (`36063b7`), §6.2.2, SD-26's parenthetical. An
   interrupted sync caller whose call deadline aborted the call before the driver saw the interrupt ends with
   `DeadlineExceededException`, flag set (SD-26 and CALL-6 require it; `CallModel` reaches it in 2 scenarios,
   `pipe59-probe.log`), while PIPE-59 and the row allowed the deadline error only where a bound ended an
   uninterruptible `execute`. **Fix (reworded):** PIPE-59, the row, §6.2.2 and SD-26 name the case.
4. **issue** — SD-27, the refused bound registration (`d59599e`): the abort kind was unstated and the two encodings
   disagreed; an interceptor's `call.send` after its call's deadline abort could end with `InterruptedIOException`
   where CALL-6 requires the deadline error. **Fix (reworded + test):** cancelled with this call's abort, else as
   cancelled; §6.7 `SidePipelineTest` row; §10.9 plant and ordered-test mention (`Refused.java`).
5. **issue** — SD-18/SD-83/SD-105 (`a406a72` for SD-83's handle). Responses with no abort handle (fast path 1, a
   direct `execute(request)`) broke SSE-31's in-flight close (kept MUST): a regression against `a204323` for stalled
   streams. **Fix (added, no new object):** `ResponseAssembly` attaches, on `Call.NONE`, the hook the transport already
   builds to the response as its handle (SD-105, SD-27); fast path 2 attaches the call's (SD-18); SD-83 states the
   third-party remainder; SSE-31 amended in the ledger (row, §1.1 map, selection 3 → 53, §5 counts → 458 rows / 168
   amend, SSE 6 amend; re-derived by the §5 commands); §8.3 behaviour-break row; §10.3 stall row gains a direct case;
   §10.6 plant; SD-83 *Evidence* (the base probe); plan S5 commit 1 and E1.
6. **nit** — SD-52 (`e70d378`): "cancelling the parent cancels it" left a committed side response's owner and reach
   unstated. **Fix (reworded):** the handler owns it; the parent's cancel reaches it only as its thread's interrupt.
7. **nit** — §B.20 (round 7's Lincheck paragraph): the prototype's verdicts were cited as the text's while it encoded
   first-abort-wins, which SD-27 does not say. **Fix (added one sentence):** the difference and the re-run under
   SD-27's rule, same verdicts.

No decision marked "needs maintainer confirmation". SSE-31's amendment narrows a MUST only for third-party transports
called on `Call.NONE`; recorded in §8.3.

## Matrix

Columns: A real threads / probe · B Lincheck (prototype) · C model · D plants · E text.

| Row | A | B | C | D | E |
|---|---|---|---|---|---|
| Flags word, abort rule | — | text rule: same verdicts | text's rule | 14 plants same invocations | F7 |
| Cancel order, cascade kind | — | `boundKind` clean | nested model clean (r7) | `BOUND_AS_CANCELLED` 2 | ok |
| Refused registration kind | `Refused` 2 vs 1 | — | model: cancelled (differs) | plant | F4 |
| Region entry/exit, yielding lock | — | clean 200 (JDK 8) | (r7) | 3 plants as r7 | ok |
| Driver interrupt rule, top-level caller after deadline abort | — | — | 2 scenarios reach the deadline error | — | F3 |
| Nested committed response: outer abort / outer handle | `NestedHandle` seq | race 400, JDK 8 and 17 | not modelled | no hook; `HOOK_READS_FIELD` | F1 |
| Side-call committed response, parent cancelled | read (CALL-7, ASYNC-20) | — | — | — | F6 (decided, no mechanism) |
| Fast path 1 / direct call: handle | base probe (3 runs) | — | — | §10.6 plant | F5 |
| Fast path 2: handle | — | — | — | — | F5 (stated) |
| Lincheck budget per JDK | 4 JDKs × 14 plants; JDK 11 ×3 | as A | — | — | F2 |
| Round 7 moved text (SD-26/27/30/33, §10.9, §B.20, plan §2.4/§7, S4 9/14) | — | — | — | — | read; F1–F4, F7 |
| Engine-level ordered tests and Lincheck | unreached: no engine code until S4 | — | — | — | — |

## Net line change (mine, approximate, the main session committing between my edits)

- System design: about +45 (SD-45 +5, SD-27 +3, SD-26 +1, SD-18 +2, SD-52 +4, SD-83 +5, SD-105 +3, §6.7 +2, §8.3 +1,
  §10.3/§10.6 +1, §10.9 +5, §B.20 +14; table cells in place).
- Spec ledger: +2 (SSE-31 row, §1.1 row); PIPE-59, TRUST-8 and counts in place.
- Plan: +2 (§2.4); S4 commit 14, S5 commit 1 and E1 in place.
- Issue ledger: 0.

## Collisions

The design-reuse-performance angle priced SD-45's hook while I wrote it (M24 552 B, SD-6 296/136 B); I kept their
figures and reworded M24's "holding the nested response" so it does not describe SD-45's hook wrongly (the hook must hold
the call). No other collision seen.

## Not fixed; unreached

- Nothing of this angle's left unfixed.
- Unreached: the engine itself (S4); whether another JDK 8 build moves the plants (one JDK 8 at hand; stated in §10.9).

## Skills

`concurrency.md` framed the matrix but has no item for a resource a committed sub-call returns to code of a parent that
is later cancelled (who aborts it, who closes it), which F1, F5 and F6 all turned on. `mutation.md#kill-rate-for-a-
scheduled-detector` still treats a schedule as random; a seeded model checker fails a plant at a fixed invocation that
moves with the JDK (100/230/192 here), so its margin must be stated per toolchain. Not filed: no GitHub writes in this
review.
