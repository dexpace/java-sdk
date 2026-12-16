# Reviewer brief (shared by every reviewer of every round)

You review AND FIX. You are one of several reviewers working on the same documents at the same time, each with a
different angle. You are responsible for fixing every finding of your angle directly in the documents.

## Documents under review (in the repository, uncommitted)
- `/home/user/java-sdk/docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (the system design)
- plus any other files your round's prompt lists (ledgers, plan).

They describe ONE pull request that does all the work tracked by issue #552, i.e. the whole pipeline plugins
redesign (#524, issues #525–#549) plus #552 sections 2–4. The maintainer-approved architecture they refine is
`docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md`. Base revision: `a204323` (origin/main).

## Evidence you may use
- The repository at `a204323` (read code, grep, run builds/probes in throwaway copies only).
- Research notes at `/tmp/claude-0/s/270675820248/scratchpad/research/r{1,2,3,4a,4b,5}-*.md` (inventory, build and
  probes, spec map, redesign issues, folded issues, repository rules). They are claims with commands: re-check a
  claim before a finding rests on it.
- Issue bodies: `/tmp/claude-0/s/270675820248/scratchpad/issues/<N>.md`; `gh api` (REST, read-only) for anything
  else. GraphQL and `gh issue/pr list|view` do not work here; use `gh api` REST.
- Probe projects (Kotlin 2.4.0 compiler setups, JMH, timeouts) under `/tmp/claude-0/s/270675820248/scratchpad/`
  (`probes/`, `kprobe/`, `kc/`). Create your own under `/tmp/claude-0/s/270675820248/scratchpad/probes/<your-angle>-r<N>/`.
- `CLAUDE.md` and `.claude/skills/` — binding rules. Load the skill references your angle names.

## How to review
1. Read `CLAUDE.md`, then the documents in full, then the approved design.
2. Build your angle's matrix (rows = the documents' sections/components; columns = your angle's checks). Fill every
   cell with a result or "unreached: <why>". Never report an unreached cell as clean.
3. Decide nothing on assumption: probe facts where they happen (compile a signature, grep the code, run a test in
   a throwaway clone, read the RFC/spec text). Try to disprove each finding before keeping it.
4. Rank each finding `issue:` (wrong, incomplete, unbuildable, contradictory, unsafe), `nit:` (defect breaking
   nothing: imprecise wording, stale cross-reference, count without its command), `suggestion:` (no defect), or
   `question:`.

## How to fix
- Fix every `issue:` and `nit:` yourself, in the documents. Design the fix first (smallest change that removes the
  class of defect, not just the instance), then apply it.
- CONCURRENT EDITING: other reviewers edit the same files now. Use the Edit tool with small, unique `old_string`
  anchors; Read the region again immediately before each Edit; NEVER rewrite a whole document with Write. If an
  Edit fails because the text moved, re-read and re-apply. If your fix collides with another reviewer's change,
  reconcile in favour of correctness and say so in your report.
- A fix that changes a decision updates every place stating it (search the documents for the old wording) and the
  decision's entry in the decisions list, including its rejected alternatives and evidence.
- When the correct answer reverses a maintainer-approved choice, still decide it, and mark it "needs maintainer
  confirmation" with the recommended answer and the evidence.
- Keep the documents self-contained and human-framed: never mention scratchpad paths, research notes, agents,
  reviewers, rounds, "the brief", sessions, or model names. Quote the command behind any number you add and name the
  revision. Wrap Markdown at 120 characters.
- Do not modify any other repository file. Do not commit. Do not write to GitHub.

## Report
Write `/tmp/claude-0/s/270675820248/scratchpad/reviews/<round>-<angle>.md` with: your matrix (every cell filled);
each finding (rank, location by section heading, the defect, the evidence/probe, the fix applied); anything you
could not fix and why; every cell unreached. Final reply (at most 200 words): counts of `issue:`/`nit:` found and
fixed, items left unfixed, unreached cells, and any decision you marked "needs maintainer confirmation".
