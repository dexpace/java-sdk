# Rendered by gen.py (exec): writes the whole ledger to LEDGER.
import collections
import textwrap


def wrap(text, indent=""):
    return "\n".join(textwrap.wrap(text, 120, subsequent_indent=indent, break_long_words=False, break_on_hyphens=False))


def fmt_row(r):
    n, verdict, how, design, proof, rem = r
    return f"| #{n} | {TITLES[n]} | {verdict} | {how} | {design} | {proof} | {rem} |"


HEAD = """# Pipeline plugins — issue ledger

**Date:** 2026-12-16 · **Checked against:** `a204323` (`origin/main`); issue states and titles read on 2026-12-16 at
12:45 UTC · **Status:** draft for maintainer approval, with the design it belongs to · **Design:**
`docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (section and `SD-n` references below are its) ·
**Tracking:** #552, #524

This ledger gives each issue the design names, and each open issue its tracker searches return, one row: its verdict
when the pull request merges, how it closes, where the design settles it, what proves it, and what stays open. The
design keeps the summaries (§1.2, §1.3) and the closing decision (SD-92); the rows derive from them. Where a row and
the design disagree, the design is corrected rather than the row read to fit it.

## How to read a row

**Verdict at merge:** `done` (every ask met at the head, in the shape the row's last column names where it differs
from the issue's), `fixed` (a defect gone at the head, proved by the named test), `moot` (the code the issue is about is
deleted), `partly done` (a remainder is declined or blocked, named in the last column), `answered` (the spike),
`tracking`, `out of scope` (a non-goal, an open decision or a prerequisite the design names), `left open` (the pull
request touches the issue's symbol or mechanism without doing what it asks), `unaffected`, and for closed issues
`followed` or `reversed` (the design follows or departs from their recorded decision).

**How it closes** (SD-92, `.claude/skills/java-sdk-shipping-prs/references/closing-issues.md`):

| Token | Meaning |
|---|---|
| **Closes** | One `Closes #N` line in the PR body (section 16); every ask met at the head, or the defective code deleted or replaced |
| **Comment** | Closed by a comment, never a keyword or a sidebar link: after merge, recording the declined part, or, for #526, with the foundation slice's numbers |
| **Not planned** | Closed after merge as not planned, the comment naming the deleted symbol or the decision |
| **Referenced** | Named in the PR body with another verb (`closing-issues.md#negated-keyword-still-closes`) and left open |
| **Untouched** | Not named; the diff does not reach it |
| **Closed already** | Closed before this pull request |

A row governed by a decision marked "needs maintainer confirmation" shows the outcome under the design's recommended
answer, then the outcome if it is refused. The answer comes before the build of that part, so before the pull request
opens (SD-92 item 4).

**Proof** names the test that must pass at the head. For a defect it also says what `a204323` does on the same input,
the issue's own reproduction; each is run at `a204323` in a throwaway worktree and at the head, and the Test plan quotes
both results (§10.5). Before the pull request opens, and again before a report says it closes an issue, each closing
issue is re-read whole, comments included, and its `updatedAt` recorded
(`closing-issues.md#closing-issue-read-whole`); the states and titles here are those of 2026-12-16.

## Tracker searches this ledger rests on

The design's §12 loop, run on 2026-12-16 through the REST form, since `gh issue list` reaches GraphQL, which refused:

```bash
for t in <term>…; do
  gh api -X GET search/issues -f q="repo:dexpace/java-sdk is:issue $t" -f per_page=100 --paginate \\
    --jq '.items[] | "\\(.number)\\t\\(.state)"'
done | sort -n -u
```

- **The terms up to `BYO`** (`pipeline` … `secret`, `followRedirects`, `BYO`): 356 issues, 263 open and 93 closed.
  #524's body, #552's body and the approved design mention 79 of the open ones, which sections 1–12 hold; 184 open
  issues are mentioned by none of them (§1.3).
- **The six terms `303`, `interrupt`, `cancel`, `challenge`, `Retry-After`, `replayable`:** 133 issues, five of them
  outside the 356: #246, #297, #240 and #367 open, #5 closed.
- **The seventeen terms from `Configuration` to `HttpTransport`** (`Configuration`, `internal`, `util`, `generics`,
  `Builder`, `"data class"`, `InstrumentationContext`, `TraceId`, `OpenTelemetry`, `FileRequestBody`, `readTimeout`,
  `closeQuietly`, `ProxyOptions`, `ClientLogger`, `Digest`, `package`, `HttpTransport`): 248 issues, 40 of them outside
  the 356 and the six terms' results, 31 open and 9 closed. Two of the 31 are #552's section 4 folds #341 and #343, so
  29 are unlisted.
- **With `created:>=2026-12-16`** added, no term can return an issue: `gh api -X GET search/issues -f
  q='repo:dexpace/java-sdk is:issue created:>=2026-12-16' --jq .total_count` printed 0 at 13:12 UTC. SD-94 re-runs
  the dated loop before S1.

So section 13 holds 217 open issues, the 184 and the 33 the later terms add (`comm -13` of the sorted number lists).
States and titles come from one read of every issue, 447 issues of which 333 open, on 2026-12-16 at 12:45 UTC:

```bash
gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=100' --paginate \\
  --jq '.[] | select(.pull_request == null) | [.number, .state, .title] | @tsv'
```

Closed issues appear only where the design names them or follows or departs from their decision (section 14), or
where #552 closed them as moot (section 10); the other closed search results record no decision this pull request
meets. The design also cites merged pull requests (#134, #141, #144, #148, #151, #152) and this pull request's expected
number (#553); those are not issues and have no row.

## Issues the design files before S1

Not in the tracker on 2026-12-16, so without a row; each gets one when SD-94's re-search finds it, with the outcome
named here:

- SD-40's two trusted-origin leaks live at `a204323`, the lookalike host (M13) and the backslash spelling a paginator
  follows (M15): filed with their probes; **Closes**.
- SD-31's OkHttp `proxyAuthenticator` answering an origin's 407 inside a tunnel (M17): filed with its probe;
  **Closes**.
- §1.4's JDK client `authenticator()` behaviour (M18): filed; **Referenced**, left open.
- SD-55's contradiction between RETRY-5 and RFC 9110 §9.2.2, filed against `docs/product-spec.md`: **Referenced**.
- The deferred features: the approved design §13's list, `Monitor` async delivery (SD-72), the Reactor `Context` mapping
  (SD-82) and #543's transport connection events, carried there from #540, #543 and #544 (SD-92): **Referenced**.
- SD-91's precondition, where it comes as an issue rather than the maintainer's own message: **Closes** (S10 meets it).
"""

out = [HEAD]
first13 = True
for t, intro, rows in rows_by_group:
    if t.startswith("13."):
        if first13:
            out.append("## 13. Open issues neither tracking issue lists\n")
            out.append("The 184 of §1.3 and the 33 the later search terms add, by class. Classes follow §1.3's table, "
                       "with the test gaps\nand the issues left open as their own subsections.\n")
            first13 = False
        out.append(f"### {t}\n")
    else:
        out.append(f"## {t}\n")
    if intro:
        out.append(wrap(intro) + "\n")
    out.append("| # | Title | Verdict | How it closes | Design | Proof | Remainder or blocker |")
    out.append("|---|---|---|---|---|---|---|")
    out.extend(fmt_row(r) for r in rows)
    out.append("")

# ------------------------------------------------------------------ counts
allrows = [r for _, _, rows in rows_by_group for r in rows]
verdicts = collections.Counter(r[1] for r in allrows)
hows = collections.Counter(r[2].split("**")[1] for r in allrows)
cond = [r[0] for r in allrows if "if SD-" in r[2]]
F = "docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md"

out.append("## 15. Counts\n")
out.append(f"Derived from the rows, never kept by hand. With `F={F}`:\n")
out.append("```bash")
out.append("grep -cE '^\\| #[0-9]+ \\|' \"$F\"                                     # rows")
out.append("grep -E '^\\| #[0-9]+ \\|' \"$F\" | awk -F' \\\\| ' '{print $3}' | sort | uniq -c   # by verdict")
out.append("grep -E '^\\| #[0-9]+ \\|' \"$F\" | awk -F' \\\\| ' '{print $4}' | grep -oE '^\\*\\*[A-Za-z ]+\\*\\*' | sort | uniq -c")
out.append("grep -E '^\\| #[0-9]+ \\|' \"$F\" | awk -F' \\\\| ' '$4 ~ /if SD-/' | wc -l      # rows a confirmation decides")
out.append("```\n")
out.append(f"{len(allrows)} rows, one per issue (each number appears in one row).\n")
out.append("| Verdict | Rows |\n|---|---|")
for v, c in sorted(verdicts.items(), key=lambda x: (-x[1], x[0])):
    out.append(f"| {v} | {c} |")
out.append("")
out.append("| How it closes | Rows |\n|---|---|")
for v, c in sorted(hows.items(), key=lambda x: (-x[1], x[0])):
    out.append(f"| **{v}** | {c} |")
out.append("")
out.append(wrap(f"{len(cond)} rows change outcome if a confirmation is refused: "
           + ", ".join(f"#{n}" for n in sorted(cond))
           + ". Refused, #292, #356 and #360 are untouched, #460 is referenced, and #467 and #468 are "
             "closed after merge by a comment; the **Closes** count then falls by four and the **Not planned** count "
             "by two.") + "\n")

# ------------------------------------------------------------------ closing block
NOTES = {
    525: "the gate is a task under `check`, run by every build (§3 row 17)",
    529: "the transport SPI is `HttpTransport` (SD-103)",
    530: "static `Order.before/after` with `andBefore/andAfter` (SD-37)",
    532: "secrets also include query parameters and userinfo (SD-41)",
    533: "a bound only the attempt deadline ends raises a retryable `NetworkException` (SD-21)",
    535: "retry-safety as SD-55 states it",
    539: "`AsyncPaginator` needs an executor (SD-84)",
    540: "`sendAwait` (SD-80); Reactor `Context` is not mapped (SD-82) and goes to the deferred-features issue",
    543: "transport connection events go to the deferred-features issue",
    544: "async delivery goes to the deferred-features issue (SD-72)",
    549: "the parser is internal (SD-83)",
    445: "`callTimeout` is `timeout`; a hint past the deadline returns the response (SD-16, SD-55)",
    446: "two positions and runtime-owned slots; no `PER_HOP` or `PER_ATTEMPT_AUTHENTICATED` (approved design §5.1)",
    447: "`asTransport()` and `newBuilder()` (SD-15, SD-35)",
    406: "`null` means the sender's executor, not inline (SD-84)",
    424: "a `ByteArrayOutputStream` in the push parser (SD-83)",
    396: "public only inside the opt-in internal tier (SD-99)",
    218: "every caller follows redirects (§8.3)",
    220: "the Auth slot replays only a replayable body (SD-56)",
    222: "the Retry slot skips the surfaced exception (SD-55)",
    235: "cancelling the future aborts the call (SD-27)",
    263: "no SDK code records the metric (SD-69, #545)",
}
MOOTSYM = {
    219: "`CrossOriginRedirectMarker`", 220: "`AsyncAuthStep`", 222: "`DefaultRetryStep`'s trail code",
    223: "`RetryRecovery`", 234: "`asAsyncCoroutines`", 235: "the async steps", 238: "`RetryRecovery`",
    247: "`DefaultAsyncRetryStep`", 252: "`AsyncHttpClient.asBlocking`", 259: "`interruptibleFuture`",
    263: "the metric recording", 265: "`RetryRecovery`", 279: "OkHttp's async path", 281: "`HttpPipeline.steps`",
    285: "`DefaultAsyncInstrumentationStep`", 292: "the descriptor ladder",
    294: "`BearerTokenProvider`", 316: "`RetryRecovery`", 318: "`RetryRecovery`", 320: "`RequestRecoveryChain`",
    325: "`sdk-async-virtualthreads`", 487: "`RetryRecovery`'s scheduler",
}
closes = sorted(r[0] for r in allrows if r[2].startswith(C))
out.append("## 16. The PR body's closing block\n")
out.append("As it should appear under the recommended answers, one keyword per issue "
           "(`closing-issues.md#closing-keywords`); each\nproving test is in the Test plan. The lines after the "
           "`Closes` lines use no closing keyword before a number, so they\nclose nothing "
           "(`closing-issues.md#negated-keyword-still-closes`).\n")
out.append("```text")
for n in closes:
    note = NOTES.get(n) or (f"deleted: {MOOTSYM[n]}" if n in MOOTSYM else "")
    out.append(wrap(f"Closes #{n}" + (f" — {note}" if note else ""), "  "))
out.append("")


def nums(pred):
    return ", ".join(f"#{r[0]}" for r in sorted(allrows, key=lambda r: r[0]) if pred(r))


out.append(wrap("- Left open, partly done (the remainder named in the issue ledger): "
           + nums(lambda r: r[1] == "partly done" and r[2].startswith(R)), "  "))
out.append(wrap("- Left open on a symbol or mechanism this pull request touches: "
           + nums(lambda r: r[1] == "left open"), "  "))
out.append(wrap("- Out of scope, open decisions and prerequisites: " + nums(lambda r: r[1] == "out of scope"), "  "))
out.append("- Tracking, bodies updated in place: #524, #552")
out.append(wrap("- After merge, by a comment recording the declined part: "
           + nums(lambda r: r[2].startswith(CM) and r[0] != 526) + "; #526 by a comment with S4's numbers", "  "))
out.append(wrap("- After merge, as not planned: " + nums(lambda r: r[2].startswith(NP)), "  "))
out.append(wrap("- Deferred features (approved design §13, SD-72, SD-82): the issue filed for them before this pull "
           "request opens (SD-92)", "  "))
out.append("```\n")
out.append(wrap("If a confirmation is refused, the block changes as section 15 says: the `Closes` lines of #292 "
                "(SD-60), #460 (SD-60), #467 (SD-98) and #468 (SD-58, SD-69) go, #460 joins the partly-done list, "
                "#467 and #468 the comment list, and #356 and #360 leave the not-planned list.") + "\n")
out.append("Check, before opening and after each body edit: the numbers after `Closes` equal the **Closes** rows, and "
           "GitHub's\nlinked set equals them (`closing-issues.md#closing-sidebar-link`):\n")
out.append("```bash")
out.append("diff <(grep -E '^\\| #[0-9]+ \\|' \"$F\" | awk -F' \\\\| ' '$4 ~ /^\\*\\*Closes/ {print substr($1, 4)}' | sort -n) \\")
out.append("     <(grep -oE '^Closes #[0-9]+' \"$F\" | grep -oE '[0-9]+' | sort -n)")
out.append("gh pr view <N> -R dexpace/java-sdk --json closingIssuesReferences --jq '.closingIssuesReferences[].number' | sort -n")
out.append("```")
out.append("")

open(LEDGER, "w", encoding="utf-8").write("\n".join(out))
print("rows", len(allrows), dict(verdicts), dict(hows), "cond", cond, "closes", len(closes))
