---
name: java-sdk-planning-work
description: "Use when scoping or designing a change that closes several issues or builds a whole feature, in one pull request or several (a tracking issue, a milestone, a handoff): cutting it into slices or pull requests, writing a design or brief that another session builds from, building parts in parallel and joining them, deciding where an issue found during that work goes, or updating a tracking issue's state."
---

# Planning large java-sdk changes

A change that closes several issues or builds a feature lands either as one pull request, built in
slices when large, or as several pull requests at once. Each pull request stays `CLAUDE.md`'s one
logical change, and a large one is reviewed slice by slice. The rules are in
`references/large-changes.md`, in the order of the sections below.

## Any change that closes several issues

- **Before designing**, measure the family the issues belong to
  (`references/large-changes.md#measure-the-family-first`), read every consumer against every
  mechanism (`references/large-changes.md#sweep-consumers-before-recommending`), follow what
  the tracker has decided
  (`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#follow-recorded-decisions`),
  and read the requirements in `docs/product-spec.md` the change falls under (`CLAUDE.md`'s "The
  spec is in charge").
- **The design** is written when its change is next, against a recorded base
  (`references/large-changes.md#design-against-its-base`), with every decision made in it
  (`references/large-changes.md#decisions-made-before-the-build`), each order or choice admitting
  one result (`references/large-changes.md#order-or-choice-admits-one-result`), and the tracker
  searched again before the build
  (`references/large-changes.md#re-search-the-tracker-before-the-build`). It names by ID each
  requirement its change touches, with the amendment for each one whose behaviour it changes
  (`CLAUDE.md`'s "The spec is in charge"), and its code decides each fact once
  (`.claude/skills/java-sdk-designing-code/references/deciding-once.md#decide-each-policy-once`,
  `.claude/skills/java-sdk-designing-code/references/deciding-once.md#shared-transport-logic-in-core`).
- **Handing work on** points at the design and caps every count
  (`references/large-changes.md#handoff-points-at-the-design`); a changed decision changes every
  record of it (`references/large-changes.md#changed-decision-updates-every-record`).
- **What the work finds** goes to its mechanism's owner with a number
  (`references/large-changes.md#found-issue-goes-to-its-mechanism`); a deferred finding is recorded
  by symbol (`references/large-changes.md#deferred-finding-by-symbol`). Scope settles by the second
  review round
  (`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#scope-settled-by-the-second-round`).
- **A tracking issue** keeps its state in its body
  (`references/large-changes.md#tracking-issue-state-in-its-body`), and each lesson it records goes
  to the skills before its state is updated (`java-sdk-curating-skills`).

## A change built in slices or in parallel parts

- Each slice is reviewed as it lands, the foundation first
  (`references/large-changes.md#review-each-slice-as-it-lands`).
- Parallel parts settle in the design what they share, and the join diffs it
  (`references/large-changes.md#parts-settle-what-they-share`).

## Several pull requests at once

- Each field, option and file two of them touch has one owner
  (`references/large-changes.md#one-owner-per-shared-fact`).
- Those touching one fact are reviewed on their trial merge, or become one
  (`references/large-changes.md#review-together-what-touches-one-fact`).
- Another contributor's pull request on a shared fact is recorded, and left its author's
  (`references/large-changes.md#another-contributors-pull-request`).

## References

- `references/large-changes.md`: scoping, designing, handing on, slicing and joining a change that
  closes several issues, and running several pull requests at once.
