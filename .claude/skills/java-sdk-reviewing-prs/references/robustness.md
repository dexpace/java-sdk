# Robustness

The angle that treats every input as hostile, since a server, a caller and a provider found on the
classpath all reach the SDK: each new loop, buffer, queue, retry and redirect has an explicit limit,
each resource the change opens is closed on every path, a failure in code the module does not own
reaches the caller as its contract says, and no credential leaves where it belongs. It loads
`java-sdk-designing-code`, which holds the security rules.

1. Name the limit on each loop, recursion, buffer, queue, retry and hop the change adds, and what
   the work grows with under it. Hold each limit at N and N+1 by lowering it by one at each site.
2. For each value a server controls (a response body, a header, `Retry-After`, a redirect target, a
   page cursor, an SSE stream) or a caller does, name the work or memory it can make the SDK spend,
   and require a bound or a reason none is needed. A crash or exhaustion on the head that `main`
   survives is an `issue:`.
3. Close each resource the change opens (a response body, a stream, a connection, a page, an
   executor) on every path: success, each exception, cancellation and abandonment, the SDK's own
   resources only, as a client the caller brought is never closed by the SDK (`CLAUDE.md`).
4. Throw each callee's exception, a transport's, a provider's and a serde's included, and read what
   the caller gets: its type, its message, and whether the original is kept as the cause.
5. Credential hygiene: carry a credential (an `Authorization` or `Proxy-Authorization` header, a
   token, a password, a cookie) through each path the change touches, and read each log line,
   `toString()`, exception message, metric and redirected request for it; it appears redacted, or
   not at all (`.claude/skills/java-sdk-designing-code/references/design-rules.md#credentials-stay-with-the-seed-origin`,
   `.claude/skills/java-sdk-designing-code/references/design-rules.md#secrets-leave-only-through-a-redactor`,
   `.claude/skills/java-sdk-designing-code/references/design-rules.md#redactor-masks-what-it-cannot-parse`,
   `.claude/skills/java-sdk-designing-code/references/deciding-once.md#redirect-safety-at-the-choke-point`).
6. Reach each guard from every input route, the routes a change joins included
   (`references/robustness.md#new-route-open-bugs`), and read a guard of a boundary whole after its
   last design change (`references/robustness.md#boundary-guard-read-whole`).

The matrix is each new limit, resource, foreign call and credential path, with the input that tests
it and both trees' results.

## A new route inherits the old route's open bugs
`new-route-open-bugs`

- **Rule.** When a change makes X "work as Y does", rewrite each open repro of Y
  (`gh issue list -R dexpace/java-sdk --state open --limit 1000 --search "<mechanism>"`) into X's
  spelling and run both trees. A new crash path is a regression even when its root is an open
  issue. Check merged and open PR bodies for hand-offs:
  `gh pr list -R dexpace/java-sdk --state all --limit 1000 --search "#<N> in:body"`.
- **Why.** A mapping resolved "as a reference would" made a reference-only crash reachable
  (dexpace/morphic#564, dexpace/morphic#749), and another reached an unbounded library recursion
  (dexpace/morphic#763).
- **Probe.** The report lists each open repro the search returned, rewritten in X's spelling, with
  its result on both trees.

## Read a boundary guard whole after its last design change
`boundary-guard-read-whole`

- **Rule.** Code guarding a boundary, such as the hosts a request may reach, is read whole by one
  reader after its last design change. What it settles
  between askers is decided by a table of every order of askers by every route a request takes,
  redirects included, each row run; and that decision is a design change, read whole again.
- **Why.** Point reviews of dexpace/morphic#1940's address guard found four defects while it was
  written; a whole reading found three more and a decision, settled by a table; reading it whole
  again found that decision serving a redirected read in one order and refusing it in the other
  (dexpace/morphic#1940).
- **Probe.** The report names the guard's last design commit, the whole reading after it, and each
  table row's verdict in both orders.
