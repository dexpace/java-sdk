# Round 4 addendum (read after REVIEWER-BRIEF.md and ROUND3-ADDENDUM.md; this overrides both where they differ)

Round: `design-r4`. Documents: the design, the issue ledger and the spec ledger (all under
`docs/superpowers/specs/2026-12-16-pipeline-plugins-*.md`). Committed state at the start of this round: `e2bddca`.
Round 3 started at `2a7fbdc`. An implementation plan is being written concurrently under `docs/superpowers/plans/`;
leave it alone this round.

## What to read
1. Every hunk of the three documents changed since round 3 started:
   `git -C /home/user/java-sdk diff 2a7fbdc e2bddca -- docs/superpowers/specs/` — deep, and the text living with each
   hunk broad (the whole decision, and every other place stating the same fact: grep for it).
2. Every cell your angle's round-3 report left unreached or reopened:
   `/tmp/claude-0/s/270675820248/scratchpad/reviews/design-r3-<your-angle>.md`.
3. Your prompt's specific assignment.

## Convergence rules (binding this round)
- Round 3 found 63 `issue:` and 44 `nit:`, barely fewer than round 2. Many sat in text earlier fixes added. So: for
  every finding, first ask whether the text it sits in is needed. Prefer, in order: delete the text; narrow it to
  what was measured and state the limit where the rule lives; reword. Add a new mechanism, decision, test row or
  section only where a consumer of the SDK gets a wrong result without it, and say which consumer and which result.
- A finding about missing detail a competent builder would decide the same way unaided is a `suggestion:`, not an
  `issue:` — do not add text for it.
- Report each finding with the commit that added the text it sits in
  (`git -C /home/user/java-sdk log -S'<fragment>' --format='%h %s' -- docs/superpowers/specs/`), and whether you
  deleted, narrowed or added text to fix it. Report the net line change you made per document.

Report to `/tmp/claude-0/s/270675820248/scratchpad/reviews/design-r4-<your-angle>.md`.
