# Round 3 addendum (read after REVIEWER-BRIEF.md; it overrides the brief where they differ)

Round: `design-r3`. Documents under review now include all three:
- `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (the design)
- `docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md` (new since round 2 started: read in full)
- `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md` (new since round 2 started: read in full)

Committed state at the start of this round: `2a7fbdc`. Round 1 ended at `c7a7fdc`.

## What to read (later-rounds rule: read what moved)
1. Every design hunk changed since round 1: `git -C /home/user/java-sdk diff c7a7fdc 2a7fbdc --
   docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`. Read each changed hunk deep, and the text
   that lives with it broad (the whole decision or section it sits in, and every other place that states the same
   fact — grep for it).
2. Both ledgers in full, from your angle (your prompt says which rows matter most).
3. Every cell your angle's round-2 report left unreached or reopened:
   `/tmp/claude-0/s/270675820248/scratchpad/reviews/design-r2-<your-angle>.md`.
You need not re-read unchanged design text that rounds 1 and 2 cleared, except where a changed hunk or a ledger row
depends on it.

## How to fix (question the fixed text first)
For a finding in text an earlier fix added (`git -C /home/user/java-sdk log -S'<fragment>' --format='%h %s'` names
the adding commit), first ask whether the text is needed. Candidate fixes start with removing it, or narrowing it to
what was measured and stating the limit where the rule lives; choose a new mechanism only where a consumer gets a
wrong result without one. Do not widen scope. A fix that changes a decision updates the design and every ledger row
that states it.

## Ending condition
The review ends on a round with no `issue:` and no `nit:` and no cell unreached or reopened. Report honestly: if
you find nothing, say so with the matrix that shows what you checked.

Report to `/tmp/claude-0/s/270675820248/scratchpad/reviews/design-r3-<your-angle>.md`.
