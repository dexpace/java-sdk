# Round 8 addendum (design round 8 and plan round 5 run together; read after REVIEWER-BRIEF.md, ROUND3-ADDENDUM.md,
ROUND4-ADDENDUM.md and, for plan angles, PLAN-ADDENDUM.md; this overrides them where they differ)

Round: `design-r8` (plan angles: `plan-r5`). Documents: the design, both ledgers
(`docs/superpowers/specs/2026-12-16-pipeline-plugins-*.md`) and the implementation plan
(`docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`). They are on draft pull request
dexpace/java-sdk#553; do not post to it. The folder `pr-553-evidence/` on the same branch holds earlier rounds' reports
and probes (read it freely; do not edit it). Committed state at the start of this round: `4ade8be`. Round 7 started at
`d32af9c`.

## What to read
1. Every hunk changed during round 7, in every document your angle covers:
   `git -C /home/user/java-sdk diff d32af9c 4ade8be -- docs/superpowers/` — deep, and the text living with each hunk
   broad (grep for every other statement of the same fact, in all four documents).
2. Every cell your angle's round-7 report left unreached or reopened (`design-r7-<angle>.md` or `plan-r4-<angle>.md`
   in `/tmp/claude-0/s/270675820248/scratchpad/reviews/`).
3. Your prompt's specific assignment.

Convergence rules from ROUND4-ADDENDUM.md hold. `issue:` findings per design round: 107, 66, 63, 28, 17, 21, 17. The review
ends on a round with no `issue:`, no `nit:` and no unreached cell other than the named environment limits (`r8Run`:
Google's Maven host is refused here). Say plainly when your angle is clean.

Report to `/tmp/claude-0/s/270675820248/scratchpad/reviews/design-r8-<your-angle>.md` (plan angles:
`plan-r5-<angle>.md`).
