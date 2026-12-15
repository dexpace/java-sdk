---
name: java-sdk-reviewing-prs
description: Use when asked to review a pull request, branch or commit range in this repository, before a branch's first push, right after opening a pull request here, or for a re-review of a PR's final state after new commits or a merge of main.
---

# Reviewing java-sdk pull requests

A review finds every flaw in round one and confirms fixes in round two. A full round runs every
angle below regardless of earlier findings, deep into the change and broad over surrounding code
(`references/rounds.md#deep-and-broad`). Each angle loads its skills and fills a matrix, each cell
holding a run or reason. Decide nothing on assumption (`references/rounds.md#decide-on-evidence`),
and each finding survives an attempt to disprove it (`references/rounds.md#disprove-each-finding`).
Post nothing unless asked, then by `references/rounds.md#posted-findings`.

## Angles

| Angle | Attacks | Loads |
|---|---|---|
| `references/correctness.md` | each altered result, against a consumer's due result and `main` | `java-sdk-verifying-changes`; `java-sdk-curating-skills` for `.claude/skills` |
| `references/conformance.md` | each touched behaviour, against its `docs/product-spec.md` requirements by ID and the external texts they cite | `java-sdk-verifying-changes` |
| `references/concurrency.md` | shared state, locks, interrupts, cancellation both ways, ordering | `java-sdk-designing-code`, `java-sdk-verifying-changes` |
| `references/robustness.md` | each limit, resource and foreign call with hostile input, and credential hygiene | `java-sdk-designing-code` |
| `references/contract.md` | the public API, binary compatibility, Java callers, SPIs, JVM targets | `java-sdk-changing-the-public-api`, `java-sdk-shipping-prs` |
| `references/design.md` | the mechanism, against the simplest correct one that scales and extends | `java-sdk-designing-code` |
| `references/reuse.md` | each addition, against what the tree, the JDK or a library could own | `java-sdk-designing-code` |
| `references/testing.md` | each changed function by input class, each test by planted defect | `java-sdk-verifying-changes` |
| `references/performance.md` | new work's growth and cost against `main` | `java-sdk-verifying-changes` |
| `references/developer-experience.md` | names, placement, comments, messages | `java-sdk-checking-style` |
| `references/consistency.md` | each construct and name, against the codebase's own | `java-sdk-checking-style`, `java-sdk-designing-code` |
| `references/claims-and-process.md` | every sentence the change writes, and how it ships | `java-sdk-shipping-prs` |

Run them in order in one reader unless split or asked to fan out
(`references/readers.md#fan-out-an-angle-to-a-reader`); settle an inapplicable angle in one line
saying why.

## Rounds

1. **Setup**: the merged tree in a throwaway worktree, as `references/rounds.md` opens, after
   `scripts/unpushed_work.py` lists where unpushed work on the PR is held.
2. **Gate**: CI's run (`references/rounds.md#ci-is-the-gate`).
3. **Angles**: the whole change in rounds one and two
   (`references/rounds.md#first-round-finds-everything`), then what moved
   (`references/later-rounds.md#later-rounds-read-what-moved`,
   `references/later-rounds.md#nit-round-checks-its-fixes`).
4. **Posted reviews**: after each round's angles, from the first on an open PR
   (`references/rounds.md#read-standing-reviews`).
5. **Fixes** (its own PR, or asked): design each first (`references/rounds.md#design-the-fix-first`)
   and review it before it leaves (`references/rounds.md#review-own-fixes`).
6. **Next round**: from Setup when branch, base, `origin/main` or PR body moves
   (`references/rounds.md#recheck-against-final-tree`), until
   `references/rounds.md#review-ends-with-nothing-left`.

## Findings

Rank each finding `issue:`, `nit:` (a defect breaking nothing), `suggestion:` (no defect) or
`question:` (`references/rounds.md#rank-by-what-was-shown`). Fix or justify in writing every
`issue:` and `nit:` before merge. Each names its angle, broken rule, file and line, run and output,
and smallest fix removing the class, not the instance. A defect the change introduces, exposes or
makes reachable is in scope however old its root; a stated limitation is an `issue:` when a valid
input shows head worse than base. Report each angle's matrix and each equivalent mutant's reason.
