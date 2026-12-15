# Design

The angle that attacks the change's mechanism and pushes for a better one where one exists. It loads
`java-sdk-designing-code`, whose criteria it applies, weighed only among correct options:

- **Scales** with the input: each walk reads once per call, and each limit bounds what the work
  grows with.
- **Extends** to the next transport, async adapter or codec without a rewrite, and to a port in
  another language, as `docs/product-spec.md` specifies the product for one. Future-proof means
  fitting the work `docs/` and the tracking issues plan, never a seam with no user.
- **Simplest**: no layer that only forwards, and each fix at the owner of the invariant it restores
  (`.claude/skills/java-sdk-verifying-changes/references/sweep-every-site.md#fix-at-the-invariants-owner`).
- **Maintainable**: a maintained library's feature before a hand-rolled mechanism, where the
  module's dependencies admit one (`sdk-core` admits none beyond SLF4J, `CLAUDE.md`).
- **No decision settled as a side effect** (`CLAUDE.md`, "Commits & pull requests"): each open
  decision, as `gh issue list -R dexpace/java-sdk --state open --limit 1000 --search 'Decision in:title'`
  and the same with `--search 'decide in:title'` list them, is taken in its issue, not by a change
  reaching the code it covers.

1. Name what the change must deliver, and weigh it against its alternatives
   (`references/design.md#weigh-against-alternatives`).
2. Hold each new type, function and module to the rules of `java-sdk-designing-code` it meets.
3. Where the change touches both pipeline layers (`docs/pipelines.md`) or both transports, read
   whether the mechanism is written once or twice, and why.

A finding attaches the better design's prototype and what it measured. One replacing the mechanism
leaves the round running, as the other angles' findings on the current code say what the
replacement must also get right. The matrix is each alternative with what it keeps, its cost and
the run measuring it.

## Weigh a change's design against the alternatives it gave up
`weigh-against-alternatives`

- **Rule.** Before judging a mechanism's details, name what the change must deliver (a defect
  fixed, sites covered, regressions guarded) and its alternatives: the issue's proposals, a
  narrower scope and no mechanism. Probe or prototype each on `main` for what it keeps, and weigh
  lines, scope, reliance on undocumented behaviour and the planned work it constrains
  (`gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "<the mechanism's vocabulary>"`).
  One keeping as much at a measured lower cost is a finding, its prototype attached.
- **Why.** dexpace/morphic#1233's rounds checked an architecture rule's completeness
  (dexpace/morphic#1401) while the tree built commands in two forms and dexpace/morphic#704 plans
  code it would trip; none asked what its breadth bought.
- **Probe.** The report lists each alternative, what it keeps, its cost and the run measuring it;
  one weighed against none is unreviewed.
