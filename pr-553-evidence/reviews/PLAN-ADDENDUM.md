# Plan review addendum (read after REVIEWER-BRIEF.md; overrides it where they differ)

Round: `plan-r<N>` (your prompt gives N). The document under review is the implementation plan:
`/home/user/java-sdk/docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`.
It builds the system design (`docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`) and its two ledgers
(`...-issue-ledger.md`, `...-spec-ledger.md`) as ONE pull request. Those three are authoritative for WHAT and WHY;
the plan owns HOW, ORDER, COMMANDS and CHECKPOINTS. Read the plan in full, and the design's §4 (decisions; SD-1 slices,
SD-2 green commits, SD-4 owners), its header, §7, §8, §10, §11 and §12, plus whatever your angle needs.

The design and ledgers are being edited concurrently by their own reviewers (small fixes). You may fix the plan
freely. Fix the design or a ledger only where the plan exposes a defect in it that the plan cannot work around; use
small Edit-tool edits, re-reading the region first, and say so in your report.

The plan is executed by a builder in another session with no access to this preparation: it must be self-contained,
cite the design by `SD-n`/`§` (never by line number), state every count as a cap or derive it by a command, and
contain no session artifacts (scratchpad paths, agents, reviewers, rounds of this preparation, model names).

Convergence rules: prefer deleting or narrowing plan text over adding; add only what a builder would otherwise get
wrong, and say what they would get wrong.

Report to `/tmp/claude-0/s/270675820248/scratchpad/reviews/plan-r<N>-<your-angle>.md`.
