# design-r8 — design-reuse-performance

Documents: the design, both ledgers and the plan's gate and CI-time steps, from `4ade8be`, then the working tree as the
other reviewers changed it (the main session committed `f49a0a1` and `cd1633c` during the round; every edit of mine
re-read its region first). Read: the whole `d32af9c..4ade8be` diff of `docs/superpowers/`
(`probes/design-reuse-performance-r8/r7.diff`, 1,041 lines), the design's part deep (SD-26, SD-27, SD-30, SD-33,
SD-59, M24, §6.2, §6.7, §8.3, §10.3, §10.6, §10.9, §11, §B.18–§B.20), the plan's §1, §2.4, §3.4, S4, S5, S6, S8, §4, §7
and §8 hunks deep, the ledger hunks (REDIR-14/18/28, PAGE-19, PIPE-59, contradiction 27, the issue-ledger rows) broad.
My round-7 report left `r8Run` alone unreached. Skill references loaded: reviewing-prs `design.md`, `reuse.md`,
`performance.md`; `java-sdk-designing-code` (`SKILL.md`, `design-rules.md`, `deciding-once.md`).

## Probes (`/tmp/claude-0/s/270675820248/scratchpad/probes/design-reuse-performance-r8/`)

- `trim12/PerBudget.java` + `run.sh`: the twelve §10.9 scenarios over the concurrency angle's round-7 prototype
  (`probes/concurrency-robustness-r7/lin7`, read-only), one JVM per run, JDK 8u514, each at 200 invocations against
  each at twice the invocation where its own latest plant fails (`rate7-8-200.log`: 8, 24, 62, 20, 24, 22, 80, 154, 8,
  4, 34, 200). Three runs each, alternating: `trim12/per-budget12.log`.
- `lockalloc/LockAlloc.java`: a region table holding a `ReentrantLock` taken only by `tryLock()` against one holding a
  compare-and-set owner field (JDK 8u514, 11.0.33, 21.0.13, escape analysis off).
- `resolver/ResolveAlloc8.java`: round 7's resolver sketch with round 7's rule (the host and port read by `java.net.URI`
  from the target, its userinfo removed) against `a204323`'s `URI.resolve(...).toURL()`, M20's flags.
- `probes/design-reuse-performance-r6/repo` (my own throwaway clone): M24's JMH prototype gains
  `l8NestedWithHandleHook`, the nested pipeline with one `onAbort` hook holding the nested response registered on the
  outer call once the nested call returned it (this round's SD-45 hook); gate flags, JDK 21.0.13 and 11.0.33:
  `jmh21-l8.log`, `jmh11-l8.log`.
- `curl https://dl.google.com/...r8/maven-metadata.xml`: 403 from the proxy (`dl.google.com:443` connect_rejected).

| Measurement | Value |
|---|---|
| Twelve scenarios at 200 / each at twice its own latest plant (JVM start excluded; load average at the end of each pair) | 58.3 / 45.3 s (2.7); 72.4 / 56.7 s (7.6); 76.1 / 47.9 s (5.5) |
| The same at twice the latest plant of all twelve (100 → 200) | the count unchanged: 200 |
| Region table with a `ReentrantLock` / with a CAS owner field | 72 / 24 B per table (JDK 8, 11, 21 alike) |
| Bytes per link resolution, `a204323` / round 7's rule (`/v2/items?page=2`, `?page=2`, `../x`, absolute) | JDK 21: 1,968/1,776, 1,864/1,656, 1,736/1,272, 1,496/1,280; JDK 11: 1,968/1,776, 1,904/1,800, 1,744/1,448, 1,496/1,280 |
| Nested pipeline, registered / plus SD-45's hook; one hook | 536 / 552 B; 184 B (JDK 21.0.13 and 11.0.33 alike) |

## The assignment

**The CI-trim lever — not adopted.** CI time is no consumer-facing harm at the current figure: the plan's §7 estimate
puts the `Build` step at 235–280 s at the base median and 350–395 s at its slowest, against §4's 480 s trigger and the
step's 600 s limit, and a consumer of the SDK sees nothing of it. Even my slowest twelve-scenario run (76.1 s at a load
average of 5.5–7.6 on 4 cores, 6 s over the plan's 50–70 s) moves the slowest step to about 400 s. Adopting the trim now
would add a per-scenario count table to §10.9, each count re-measured on the engine, to save 13–28 s. It stays the
first fallback of design §11 and plan §4, where it was found broken (N1 below) and fixed. The single CI-time figure
agrees everywhere at the end of the round: §10.9 twelve scenarios at 200 (47–50 s measured, §B.20 46.7–50.0 s), design
§11 50–70 s, plan §2.4 50–70 s, plan §7 47–50 s measured / 50–70 s in Gradle, 235–280 s and 350–395 s (163 + 20–45 +
50–70; 280 + 70–115). This round's other additions (SD-45's ordered rows, `SidePipelineTest`'s started-after row) are
ordered tests under a second each, no Lincheck scenario, so the figure does not move.

**Round 7's mechanisms, by the simplicity rule.**

| Mechanism (round 7) | Needed (a consumer's wrong result without it) | Simplest? Alternatives weighed | Cost | Verdict |
|---|---|---|---|---|
| SD-26: every driver's wait with its flag set is a loop that yields | Yes: without the yield a virtual thread held its carrier from the cancel it waited for (concurrency angle, 6/6 JVMs hung) | A park returns at once and `sleep`/`wait` throw while the flag is set; every JDK wait that tolerates the flag consumes it; `Thread.onSpinWait` is Java 9+ (`sdk-core` targets 8). A yielding spin is the least that keeps the flag readable | cancel path only; 1.4–27 µs (concurrency angle) | kept |
| SD-27: every acquisition of a region table's lock is a yielding `tryLock()` | Yes: `lock()` hides a waiting thread's interrupt from another call's cancel (100/100 ordered) | A CAS owner field instead of the `ReentrantLock` saves 48 B per table (probe above), off the gate path (no scenario creates a table); not adopted: the JDK lock gives the owner and `isHeldByCurrentThread`, which §10.9's ordered "hook reading whether its thread holds the table's lock" reads, and keeps the repository's lock convention (S1) | cancel path only | kept |
| SD-26/SD-33: an interrupt cancels a call only when neither it nor a call it is bound to, at any depth, is aborted | Yes: a bound call ended `InterruptedIOException` for its parent's deadline (CALL-6; 100/100 ordered). "Any depth" is needed: a grandparent's interrupt can reach the thread before the cascade reaches the parent | one rule, stated at its two sites (the driver, the region-end check), which a builder writes as one walk | a parent-chain walk on an interrupt only | kept |
| SD-59: no host `java.net.URI` reads, or a port outside 1–65535, is unresolvable | Yes: the JDK client ends the call with `IllegalArgumentException` on such a host, OkHttp follows it (§8.3 states the break) | one predicate on the `URI` the text check already parsed; no resolver at `a204323` to reuse (`git grep -n 'Thread.yield\|onSpinWait\|tryLock' a204323 -- '*/src/main'` and the host grep found none) | ≤ `a204323` per resolution (table above) | kept |
| SD-59: `////` keeps its empty authority, then the empty-host refusal | Yes: `URL(base, ref)` reads `////h/p` as a path on the base's host | one prefix case; `//` and `///` need none (the host check refuses them as resolved) | a prefix test | kept |
| REDIR-28: the unresolvable `Location`'s WARN record through `redactUrlValue` | Yes: a key echoed into a malformed `Location` was logged raw | reuses `UrlRedactor.redactUrlValue` (`a204323`: `UrlRedactor.kt:100`) | per unfollowed 3xx | kept |
| §10.9: twelve scenarios (`crossCall`, `boundKind`) | Yes: each holds a plant only it fails within the engine's own seams (`ENTRY_LOCK` 17, `OWN_FLAGS_ONLY` 100); the ordered probes that also fail them needed a hook inside the cancel's critical section, which the engine does not have | — | +about 10 s of CI, priced | kept |

## Matrix

Columns: A = simplest and needed; B = each policy decided once; C = reuse; D = cost per call; E = CI cost, and whether
the gate reaches the code; F = extends.

| Row | A | B | C | D | E | F |
|---|---|---|---|---|---|---|
| SD-26 yielding driver wait (r7) | ok (table above) | ok: one rule for every driver | ok: JDK `Thread.yield`; nothing in the tree (`git grep` above) | none on the gate path | ok | ok: any driver started inside a region |
| SD-27 every-acquisition `tryLock` loop (r7) | ok | ok | ok: `ReentrantLock`; CAS field weighed (S1) | none on the gate path; +48 B per table against a CAS field, off it | ok: `ENTRY_LOCK` and exit plants in §10.9 | ok |
| SD-26/SD-33 bound-call interrupt rule (r7) | ok | ok: one rule at two sites | — | reads only, on an interrupt | `boundKind`, priced | ok: any depth |
| SD-27 cascade with the parent's abort (r6/r7) | ok | ok | — | a flag, no object | priced | ok |
| SD-59 host/port refusal (r7) | ok | ok: one function for Redirect and the paginator | ok: `java.net.URI`; no resolver at base | ≤ base per hop (probe) | unit rows, no real clock | ok |
| SD-59 `////` and empty host (r7) | ok | ok | — | a prefix test | unit rows | ok |
| REDIR-28 redacted record, contradiction 27 (r7) | ok | ok: OBS-16's one redactor | ok: `redactUrlValue` | per unfollowed 3xx | — | ok |
| SD-30 OkHttp connect `InterruptedException` (r7) | ok: it escaped `@Throws(IOException)` with the flag cleared | ok: through `TransportFailures.interrupted` | ok | a catch | one contract row, immediate | ok |
| §6.2, §6.7, §10.3 rows added (r7: deadline at headers, parent-deadline cascade, interrupted connect) | ok | ok | — | — | `FixedClock` or a direct `cancel`, no real-clock wait | — |
| §10.9 twelve scenarios, plants, "at most 100" (r7) | ok | ok: §10.9, §B.20, plan §2.4 agree | — | — | 47–50 s measured; 58–76 s mine at load 2.7–7.6 | ok |
| §11 CI row, plan §2.4, §4 rule 2, §7 (r7, single figure) | ok | ok: one figure everywhere (above) | — | — | ok; **N1** fixed in the lever | — |
| CI-trim lever (r6 text, made a no-op by r7) | decided above: not adopted | ok after N1 | — | — | 22–37 % of the task per scenario; 0 read across §10.9 | — |
| M24, SD-27 *Rejected* (r7: 384 B, 152 B) | ok | ok: 536 − 384 = 152 B, and 552 − 400 = 152 B with SD-45's hook on both sides | — | measured | no scenario nests | — |
| SD-45's post-delivery hook (r8, another angle; answers my r7 question on the abort handle) | ok: the outer abort and the outer response's handle reach the nested exchange | ok: reuses `onAbort` as a transport does | ok | +16 B per nested call (probe); **N2** fixed in SD-6, M24, §B.18 | an ordered row, under a second | ok for nested pipelines; Q1 for side calls |
| Plan S4 commits 8, 9, 14 cells (r7) | ok | ok: the twelve split 8 + 4 between commits 9 and 14 | — | — | ok | — |
| Ledger hunks (REDIR-14/18/28, PAGE-19, PIPE-59, #230/#260/#271/#313 rows) | ok | ok | — | — | — | — |
| `r8Run` | — | — | — | — | unreached: `dl.google.com:443` refused (403), the named environment limit | — |

## Findings

- **N1 nit** — design §11, "CI time grows…" row, last column ("§10.9's invocations down to twice the latest at which
  a plant fails"), and plan §4 rule 2 ("`interleavingTest`'s invocations down to twice the latest at which a §10.9
  plant fails"). Added by `89ee3e6`; made a no-op by `4ade8be`, whose own-flags plant fails at 100: read across §10.9
  (as plan §2.4 states the setting, "the latest at which one of their plants fails"), twice the latest is 200, the
  current count, so the first fallback changes nothing and the rule falls through to raising `timeout-minutes`. Read
  per scenario, as §10.9 states the setting ("one of its plants") and as round 7 measured it, it saves 22–37 % of the
  task (probe above). Fix (narrowed, reworded): "each §10.9 scenario's invocations down to twice the latest at which one
  of its own plants fails" in design §11, and the same for each `interleavingTest` scenario in plan §4. Net 0 lines
  (plan lines reflowed, each ≤ 120 characters).
- **N2 nit** — design SD-6, the nested pipeline's excess ("SD-45's hook for its response, one object more, not
  measured", written into the working tree this round alongside SD-45's new hook), M24 (536 B) and §B.18's M24 method.
  A cost the design states, unmeasured: SD-45's hook adds 16 B per nested call (552 B against 536 B, JDK 21.0.13 and
  11.0.33 alike, gate flags). Fix (narrowed to the measurement): SD-6's excess 280 → 296 B with one hook in each and
  120 → 136 B with a margin per pipeline, "SD-45's 16 B hook for its response"; M24 gains the 552 B configuration;
  §B.18 names the variant. Arithmetic: 552 − (96 + 160) = 296; 552 − (96 + 320) = 136. SD-27's *Rejected* 152 B still
  holds (both sides gain the hook). SD-6's confirmation is unchanged (the excess was over the margin already). Net
  design +1 line.

No `issue:`.

## Questions (not my angle's to decide; not probed on an engine)

- **question:** SD-45's post-delivery hook makes the outer call's abort and the outer response's handle reach a
  committed nested call. A side call's response (`call.send`, SD-52) that a handler holds or returns as the call's
  result is not reached once committed (CALL-7's "or already committed"), so a parent's deadline does not abort a side
  body the handler is still reading, and an SSE stream so returned cannot be closed from another thread. Registering
  the same hook per side call would grow the attempt's hook array with every side request and keep each `Response` until
  the attempt ends, against SD-27's "a long call making many side requests keeps none". Whether the `call.send` KDoc
  should state this limit is the concurrency angle's to decide.
- **question:** fast path 1 (SD-18) sends with `Call.NONE`, whose `onAbort` is a no-op, so its response carries no abort
  handle and SD-83's close from another thread cannot fail a read blocked on it (a pipeline with no plugins, no
  `timeout` and no sink). Read from the text, not probed.

## Suggestions (not applied)

- **S1:** a CAS owner field in place of the region table's `ReentrantLock` saves 48 B per table, off the gate path;
  rejected above (reuse of the JDK lock, an ordered test reading `isHeldByCurrentThread`, the lock convention).
- Round 7's suggestions stand (narrowing plan §2.4's lambda-update grep, which prints nothing at `a204323`:
  `git grep -nwE 'getAndUpdate|updateAndGet|getAndAccumulate|accumulateAndGet' a204323 -- sdk-core/src/main`).

## Net line change (mine)

Design +1 (§B.18; SD-6 and §11's and M24's cells reworded in place). Plan 0 (§4 rule 2 reworded, six lines reflowed).
Issue ledger 0. Spec ledger 0.

## Collisions

SD-6's sentence carried another reviewer's same-round clause ("one object more, not measured"); I replaced it with
the measurement rather than adding beside it. SD-45's hook text, §10.9's rows and §B.20 are the concurrency angle's and
were left as they stand.

## Unreached

- `r8Run` (named environment limit: Google's Maven host is refused by this proxy, 403 this round).
- None else: every round-7 hunk of my angle's documents was read; each assignment item was probed or decided above.

## Decisions marked "needs maintainer confirmation"

None added or changed. SD-6 stands with its excesses re-priced (nested pipeline 296 B, 136 B with a margin per
pipeline).

## Skill feedback

`performance.md` step 5 ("hold each cost … to a run") found N2: a hook added this round carried "not measured" beside a
measured total. `design.md`'s "weigh against alternatives" made me price the CAS lock (S1) before keeping the
`ReentrantLock`. Missing: neither reference says to check that a fallback lever named in a risk table still moves
anything after the quantity it is defined against changes (N1: "twice the latest" became the current count); a
one-line rule in `performance.md` would have caught it in round 7. Not filed: no GitHub writes this round.
