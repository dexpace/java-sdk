# Rule format

A rule stays within 150 words by `wc -w`, heading and key included, or becomes two, the first
citing the second. A cut made to fit the cap never drops a fact the rule's Probe needs or anything
a closing issue asked for, such as a platform's spelling, a step or an option.
`.claude/skills/java-sdk-reviewing-prs/references/claims-and-process.md#cut-against-mains-words`
checks a cut for what `main`'s words held, and
`.claude/skills/java-sdk-shipping-prs/references/closing-issues.md#closing-issue-met-at-its-site`
for each step a closing issue's Direction asks. No narrative, dates or first person, and no count a
command beside it does not derive, bar a Why's evidence, measured as the Probe asks. That evidence
is pinned by an issue, a merged PR or a revision
(`references/rule-format.md#pin-a-revision-where-it-stays`), never by a claim resting on an open
PR's moving head. A Why may name an open PR as its evidence's source when the pin is durable; the
PR adding the citation is such a pin, merged by the time the citation lands.
`gh pr view <N> -R dexpace/java-sdk --json state --jq .state` prints a cited PR's `OPEN`, `CLOSED`
or `MERGED`; for one cited as dexpace/morphic#N, `gh pr view <N> -R dexpace/morphic` does. Cite
a rule as `references/<file>.md#<key>`, from another skill by its full path.

## Pin a revision to `main` or to the PR whose head holds it
`pin-a-revision-where-it-stays`

- **Rule.** A revision a Why or Probe cites is on `main`, or is named with the PR whose head holds
  it (#N's `<sha>`): a branch can be deleted or moved, but `pull/<N>/head` keeps any PR's head.
- **Why.** Skills cited revisions of open and squashed PRs, such as dexpace/morphic#1340's
  `4cb221a80`, naming no PR (dexpace/morphic#2379).
- **Probe.** `git merge-base --is-ancestor <sha> origin/main; echo $?` prints 0 for a revision on
  `main`. Off it, `gh api 'repos/{owner}/{repo}/commits/<sha>/pulls' --jq '.[].number'` lists its
  PRs, the cited #N among them, and
  `git fetch -q origin pull/<N>/head && git merge-base --is-ancestor <sha> FETCH_HEAD; echo $?`
  prints 0. Either check prints 1 outside it and 128 for a hash the clone lacks; the API call
  exits 1 for one GitHub lacks. A morphic revision's PRs:
  `gh api 'repos/dexpace/morphic/commits/<sha>/pulls' --jq '.[].number'`.

## Hold a rule's heading and key to its Rule's scope after every edit to either
`heading-matches-the-rule`

- **Rule.** After every edit to a rule's heading or key, or to its Rule, read the heading and key
  against the Rule's scope: who acts, when, and which cases. Neither may be narrower, sending a
  reader past the rule, or wider, sending one to it for a case it does not cover. No lint judges
  scope: author and reviewer read it.
- **Why.** Headings disagreed with their Rule in dexpace/morphic#1338, dexpace/morphic#1510 and
  dexpace/morphic#2379, which headed a rule of `morphic-planning-work` for a design reviewed over
  days while its Rule asked before every build (dexpace/morphic#2402).
- **Probe.** `git diff -U20 origin/main...HEAD -- .claude/skills | grep -E -A1 '^[-+ ](## |- \*\*Rule\.)'`
  prints each heading and key near a change beside its Rule's opening.

## Route each rule a change adds, moves or rewords, and keep each topic line it shortens whole
`each-rule-is-routed`

- **Rule.** Each rule a change adds, moves or rewords is reached by a citation, or by the topics
  its file's line in its `SKILL.md` gives (under References in most skills). A topic line a change
  shortens still covers every rule its file holds. The skills lint checks that each citation names
  a rule, not that each rule is named.
- **Why.** dexpace/morphic#2379 cut topics from three References lines whose files still held the
  rules, and added a rule to `morphic-verifying-changes` cited from nowhere and outside its file's
  topics (dexpace/morphic#2406).
- **Probe.** For each such key,
  `git grep -n -F '#<key>' -- .claude CLAUDE.md AGENTS.md docs` lists its citations; with none,
  read its file's topic line. `grep -n '^## ' <file>` lists the rules a shortened line must still
  cover.
