# Closing issues

Which issues a pull request closes, and how to show each is finished before a report says it is.

## Close only the issues the PR finishes, one keyword each
`closing-keywords`

- **Rule.** On merge, GitHub closes each issue that `close`, `fix` or `resolve`, in any tense and
  case, colon or not, precedes as `#N` or `<owner>/<repo>#N` anywhere in the body
  (`references/closing-issues.md#negated-keyword-still-closes`), and a
  keyword reaches only the reference after it. Write one `Closes #N` line per finished issue,
  narrate other work with other verbs ("landed"), and give a stack landing through one PR every
  child's `Closes #N`: a keyword links only in a PR based on `main`. A sidebar link closes one too
  (`references/closing-issues.md#closing-sidebar-link`).
- **Why.** `closed #907`, written about another PR, made dexpace/morphic#948 claim
  dexpace/morphic#907; dexpace/morphic#1016 wrote a line per issue, since a list after one keyword
  closes its first alone; dexpace/morphic#464 left its stack's issues open.
- **Probe.** Read each (`references/closing-issues.md#closing-issue-read-whole`), and compare the
  numbers by `references/closing-issues.md#closing-sidebar-link`.

## A negated closing keyword still closes the issue
`negated-keyword-still-closes`

- **Rule.** A closing keyword closes `#N` however the sentence around it reads: a negation such as
  "not closed: #N" or "not fixed by this: #N" still closes `#N`. Name an issue left open with
  another word ("left open", "related").
- **Why.** dexpace/morphic#1900's first body wrote `closed: #1368` inside a negation
  (`38:closed: #1368`, dexpace/morphic#1902).
- **Probe.** Run `references/closing-issues.md#closing-sidebar-link`'s regex on the body and verify
  `gh pr view <N> -R dexpace/java-sdk --json closingIssuesReferences` lists no unintended issue.

## Unlink from the sidebar an issue the PR does not finish
`closing-sidebar-link`

- **Rule.** An issue linked in the PR's Development sidebar closes on merge with no keyword in the
  body. A partly addressed issue is unlinked there as well as left without a keyword.
- **Why.** dexpace/morphic#1498's body only referenced dexpace/morphic#604, whose union-branch half
  it left open, while a sidebar link would have closed dexpace/morphic#604 on its merge
  (dexpace/morphic#1658).
- **Probe.** Seconds after each body edit, as the field lags, compare
  `gh pr view <N> -R dexpace/java-sdk --json closingIssuesReferences` with the body's:
  `grep -noiE '(^|[^[:alnum:]_])(close[sd]?|fix(e[sd])?|resolve[sd]?):? +([[:alnum:]_.-]+/[[:alnum:]_.-]+)?#[0-9]+'`.
  A number only the first lists is a sidebar link, removed or given a `Closes` line.

## Read each issue a PR closes whole, and again before saying it closes
`closing-issue-read-whole`

- **Rule.** For each closing issue (keyword or sidebar link,
  `references/closing-issues.md#closing-keywords`), read
  `gh issue view <number or URL> -R dexpace/java-sdk --json state,stateReason,body,comments,updatedAt`
  when the PR opens and again before a report says it closes. A closed issue's closing comment is a
  recorded decision, its reference leaving the body; a comment or body edit is part of the ask;
  each `## Out of scope` item or deferred alternative
  (`references/closing-issues.md#closing-issue-open-questions`) naming pending work goes to an open
  issue, stated where `references/commits-and-prs.md#limitation-stated-where-it-lives` places it.
- **Why.** dexpace/morphic#1210 kept `Closes #1251` after dexpace/morphic#1251 closed as not
  planned, and missed asks in eight issues' comments or later edits; closing dexpace/morphic#1433
  would have stated an out-of-scope case nowhere (dexpace/morphic#1210, dexpace/morphic#1435).
- **Probe.** The report gives each closing issue's `updatedAt` as last read, none newer, then
  `references/closing-issues.md#closing-issue-met-at-its-site`.

## Carry every question a closing issue leaves for its own decision
`closing-issue-open-questions`

- **Rule.** A question a closing issue leaves for a decision of its own is carried like an
  `## Out of scope` item, to an open issue or the PR's own text, stated where
  `references/commits-and-prs.md#limitation-stated-where-it-lives` places it.
- **Why.** dexpace/morphic#1714 closed dexpace/morphic#1699 while dropping its open question
  ("wants its own decision"), which round 2 caught and dexpace/morphic#1716 now holds
  (dexpace/morphic#1717). Items phrased as "whether", "a separate question" or "filed beside this"
  passed the grep (dexpace/morphic#2352), as did an alternative left "for that issue to weigh"
  (dexpace/morphic#2363).
- **Probe.** Read the issue's `## Out of scope` and `## Direction` sections whole, and
  `gh issue view <N> -R dexpace/java-sdk --json body,comments --jq '.body, .comments[].body' | grep -niE 'decision|decide|whether|own issue|separate|left open|later|beside|apart|alternative|weigh'`;
  each item and hit is matched to an open issue or the PR text.

## Hold a closing issue's title and Direction to the head
`closing-issue-met-at-its-site`

- **Rule.** Before a report says a PR closes an issue, read its title against the site it names on
  the head, where a defect it states must now be false, shown by its reproduction where it gives
  one (`references/closing-issues.md#closing-issue-reproduction-reruns`), an imperative done and a
  question answered, and match each step of its Direction to the line meeting it, or say in the
  body why none does.
- **Why.** At `78c30a744`, dexpace/morphic#1522 closed dexpace/morphic#1294, dexpace/morphic#1326,
  dexpace/morphic#1348, dexpace/morphic#1362, dexpace/morphic#1461 and dexpace/morphic#1495 while
  the rule each named, in its title or its Direction, read as before, the fix sitting in a new rule
  the old one never cited, and dropped dexpace/morphic#1347's step running the gate steps after a
  failure (dexpace/morphic#1522).
- **Probe.** For each closing issue, quote the site its title names, as it reads at the head.
  Then `references/closing-issues.md#closing-issue-cited-in-the-tree`.

## Rewrite what calls a closing issue open or shows its old behaviour
`closing-issue-cited-in-the-tree`

- **Rule.** For each issue the PR closes, `git grep` the head for its number and for the input its
  reproduction writes, and read each hit. A sentence calling the issue open, planned or
  pending, or taking its input as an example of the old behaviour, is rewritten on the branch; a
  test or comment citing it as the reason for a fix stays.
- **Why.** At dexpace/morphic#1361's `3d7252950`, after a round read each closing issue at its
  site, three documents still called dexpace/morphic#664, dexpace/morphic#668 and
  dexpace/morphic#987 open, one stating a rule the new field contradicted; at `894da789c`,
  dexpace/morphic#1647 kept two examples quoting dexpace/morphic#1309's input, which no number
  found (dexpace/morphic#1642).
- **Probe.** Over the closing issues' numbers, `git grep -nE '(#|issues/)(<N>|<M>)([^0-9]|$)'`,
  then `git grep -nF '<a line of each reproduction>'`.

## Rerun a closing issue's reproduction on the base and on the head
`closing-issue-reproduction-reruns`

- **Rule.** Where an issue a PR closes reproduces its defect, by a test, a script, an input or a
  command with its output, run it on the PR's base and on its head: the defect shows on the base
  and not on the head, or the report says why not. Reading the site its title names clears a fix
  made at one site of the mechanism while another beside it keeps the defect.
- **Why.** At dexpace/morphic#1619's `51bcb107`, the review setup pinned
  `main=$(git rev-parse origin/main)` and merged `"$main"`, which read as meeting
  dexpace/morphic#1590's title, while its first merge still read `origin/$base`, `origin/main`
  itself for a PR on `main`, and dexpace/morphic#1590's reproduction failed that merge as it failed
  `main`'s (dexpace/morphic#1627).
- **Probe.** The report quotes each reproduction's output on the base and on the head
  (`references/closing-issues.md#closing-issue-fixed-upstream`).

## Close an issue only when this PR's own diff holds the fix
`closing-issue-fixed-upstream`

- **Rule.** Where a merge into the base, or a stacked base, already fixed an issue listed to close,
  the PR closes it only if its own diff holds the fix. Otherwise drop its `Closes` line, close the
  issue citing the PR that fixed it, and name that PR in the body; the base's reproduction then
  shows the fix, and the report says so.
- **Why.** dexpace/morphic#2098 carried `Closes` lines for dexpace/morphic#2011,
  dexpace/morphic#2017 and dexpace/morphic#1856's body case after upstream PRs had already landed
  those fixes (dexpace/morphic#2129).
- **Probe.** Run the issue's reproduction on the base; if the defect is already gone on the base,
  check `git log` for the commit that fixed it.
