# Correctness

The first angle, as the rest weigh only correct options: whether every input gives the result a
consumer should get, on the head as it will merge. That result is the requirement in
`docs/product-spec.md` where one exists (`CLAUDE.md`, "Correctness comes first"), which
`references/conformance.md` holds by ID. It loads `java-sdk-verifying-changes`, and
`java-sdk-curating-skills` for `.claude/skills`.

1. Read the diff before the PR body (`references/correctness.md#code-before-claims`).
2. For each result the change alters (a return value, an exception, the request that reaches the
   server, a body, a log line or a metric), state the result a consumer should get on real input,
   then drive it on `$main` and in the worktree with a probe or a scratch test, against
   `mockwebserver3` where a transport is involved, and read everything each run produces. Where
   they differ, take `references/correctness.md#better-than-main`.
3. Probe each `CLAUDE.md` convention the diff could reach rather than reading for it. Conformance,
   Concurrency, Robustness and Contract take the spec's requirements, threads and cancellation,
   limits and credentials, and what callers compile against.
4. Drive each changed behaviour through every path that reaches it: the sync and the async
   pipeline, each transport, each async adapter, and a Java caller where the declaration is public.
5. Sweep every site of each changed mechanism
   (`.claude/skills/java-sdk-verifying-changes/references/sweep-every-site.md#sweep-every-site-of-the-mechanism`),
   and fix a defect at the owner of the invariant it breaks
   (`.claude/skills/java-sdk-verifying-changes/references/sweep-every-site.md#fix-at-the-invariants-owner`).

A skill or document has no output to compare: run each command it prescribes and each claim it
makes (`references/claims-and-process.md`). The matrix is each altered result with the result due,
its requirement where one exists, and both trees' runs.

## Probe the code before the claims
`code-before-claims`

- **Rule.** Read the diff before the PR body, and in the first round, before any suite runs: diff
  old against new semantics at every named bound, ask which input class the tests cannot contain
  (deep nesting, oversized bodies, aliasing), probe each new distinction on an input where what it
  compares ignores its property, and grep for mutable globals and layering breaks.
- **Why.** Three rounds that took their agenda from the PR body found only body defects. A fourth
  that read the new file found two code defects in it (dexpace/morphic#340). On
  dexpace/morphic#1406, its suite passed while its new checks fired on text writing no reference.
- **Probe.** The report's first entries come from `git diff "$b"...HEAD` alone, each with the input
  class it names, and its findings on the PR body come after them.

## Never accept "as on main" inside the change's mechanism
`better-than-main`

- **Rule.** Where head and `main` differ, decide which is right on the specification's own terms,
  `docs/product-spec.md`'s requirement first. If `main` is right, fix the head. If neither is,
  build the right rule at its owner. A better behaviour that changes output is stated in the PR
  body: under Breaking, with a `!` title, where
  `.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md#behaviour-break-needs-bang`
  makes it a break, else in its Summary. A defect `main` shares is fixed or filed, never a reason
  to stop.
- **Why.** A parity round copied a library defect and kept an order dependence "as on main"
  (dexpace/morphic#1016). Merged PRs tie the section to the `!`, so a `fix` changing an exit code
  states it in its Summary (dexpace/morphic#1181, dexpace/morphic#1186).
- **Probe.** For each difference, the report gives the input, both trees' results and the
  requirement or text deciding which is right.
