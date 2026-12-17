# Pipeline plugins — implementation plan for the single redesign pull request

**Date:** 2026-12-16 · **Base:** `a204323` · **Status:** draft for maintainer approval · **Implements:**
`docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (the *design*; `SD-n` and `§n` below are its),
`docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md` (the *issue ledger*),
`docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md` (the *spec ledger*) and the approved architecture
`docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md` (the *approved design*) · **Tracking:** #552, #524

This plan tells the builder what to do, in order, to land the design as one pull request. It does not restate the
design: every step cites the decision (`SD-n`) or section that says what to build and why, and adds the how, the order,
the commands and the checkpoints. Where the design is silent on something the build needs, this plan decides it and
says so at the place; §8 lists those decisions and the corrections made to the design with this plan. Every number
here is a cap, an estimate labelled as one, or derived by the command quoted beside it. The design and its two ledgers
land on `main` before the build starts (SD-96), this plan with them through #553 (P5), so the build pull request adds no
file under `docs/superpowers/`.

---

## 1. Preconditions before the first commit

Nothing below S1 starts until every row of this table is done, except where a row says which later step it gates.

| # | Precondition | Who acts | Unblocks | Done when |
|---|---|---|---|---|
| P1 | The maintainer answers every decision the design's header marks **needs maintainer confirmation** (§1.1 below) | maintainer | the part each decision governs; all answers before the pull request is marked ready (SD-92 item 4) | each answer is recorded in the design and the ledgers on `main`, a refused decision rewritten to its alternative before that part is built (large-changes.md#decisions-made-before-the-build); and the one-pull-request scope, which departs from `CLAUDE.md`'s one-logical-change rule (design §1.1, item 2), is recorded by the maintainer on #552, where the pull request body cites it (§2.3) |
| P2 | Authorisation for the `CLAUDE.md`, `AGENTS.md` and `.claude/skills` edits (§1.2) | maintainer | S1 (SD-91: the build does not start without it), and every commit that edits `CLAUDE.md` or a skill (§2.2) | the maintainer's own message names the edits, or an issue listing them was filed by the maintainer or is named in such a message (§1.2) |
| P3 | The credential leaks the design records are filed as public issues (SD-94), or reported as draft advisories should the maintainer refuse SD-94, and their fix route is chosen (§1.3) | maintainer (SD-94's answer, the route, the advisories under the alternative); builder (issues, probes, advisory texts) | P5, whose documents carry each issue's number and whose merge puts every leak and its probe on `main` | each is a public issue with its probe, its number written into the design and the issue ledger as P4's are, or, under the alternative, a draft advisory with its probe; under route A its fix is on `main`; the route is recorded in the design and the issue ledger |
| P4 | The other issues the design files before S1 are filed (§1.4) | builder | S1 (SD-94 searches after them); the KDoc lines that cite them | each has a number, written into the design and the issue ledger in place of its description |
| P5 | The design, both ledgers and this plan reach `main` through the draft pull request #553, which holds them (branch `claude/festive-volta-g6jd3q`), squash-merged under its title `docs: add the pipeline plugins system design and build plan`; SD-96 names the first three, and the plan lands with them, since the decisions §8 lists are recorded nowhere else | builder (body, review, marking it ready by §2.3's route); maintainer merges | S1 | #553's body states two departures: its branch name, assigned when the work began, does not follow `type/short-desc` (`CLAUDE.md`, "Repository rules"); and its pushed subjects over the cap, each named (`git log --format=%s origin/main..origin/claude/festive-volta-g6jd3q \| perl -CS -nle 'print if length > 72'` printed `eaee5f7`'s, 73 characters, and `89ee3e6`'s, 74, at `d32af9c`), the branch never rewritten (`CLAUDE.md`, "Never rewrite a pushed PR branch"); its title measured by `subjects.py` (66 characters with ` (#553)`); `pr-553-evidence/`, the review evidence the branch carries, deleted by a commit before the review's last round, so that round reads the head that merges (#553's Test plan: `git ls-files pr-553-evidence \| wc -l` prints 0 there); its review run until clean (`CLAUDE.md`, "Review a PR as soon as it opens"); the squash body set at merge time, without the over-cap subjects or the evidence folder's commits, which the default would paste (`gh api repos/dexpace/java-sdk --jq .squash_merge_commit_message` → `COMMIT_MESSAGES`); after merge, `git ls-tree -r --name-only origin/main -- docs/superpowers \| grep -c 2026-12-16` prints 4 and `git ls-tree -r --name-only origin/main -- pr-553-evidence` prints nothing; #524's and #552's bodies name the design as their current plan, edited in place (large-changes.md#tracking-issue-state-in-its-body) |
| P6 | Toolchains, network and tools (§1.5) | builder | every slice; `r8Run` in S2, S8 and the finish | each check of §1.5 passes on the build machine, or, for Google's Maven repository, the fallback its row gives is taken and named in the Test plan |
| P7 | Base drift is re-checked (§1.6) | builder | S1 | every finding resting on a file `main` changed since `a204323` is re-checked and recorded |
| P8 | The tracker is searched again (§1.7) | builder | S1 | every result is placed in the issue ledger with a decision, or named outside it with the reason |
| P9 | No open pull request touches the files this one does (large-changes.md#another-contributors-pull-request) | builder | S1 | `gh api 'repos/dexpace/java-sdk/pulls?state=open&per_page=100' --jq '.[].number'` prints nothing, or each listed pull request's files (`gh api --paginate 'repos/dexpace/java-sdk/pulls/<N>/files' --jq '.[].filename'`) are named in this plan and in the pull request body; on 2026-12-16 it printed 553 alone, the pull request P5 merges |

Order: P1 and P2 first (they decide the rest), then P3 and P4, whose numbers and answers go into the documents of P5,
then P5, then P6 to P9 on the merged `main`, immediately before S1.

### 1.1 Maintainer confirmations

The design's header lists twelve decisions. Each blocks only the step named; the builder builds the rest meanwhile, in
slice order. The answer is needed no later than that step; asking all twelve at once, before S1, is the recommended
course, since a refusal can change work an earlier slice does for a later one.

| Decision | Blocks (step of §3) | Meanwhile | If refused |
|---|---|---|---|
| SD-3: the spike is the foundation slice | S4 commit 1 | S1–S3 | before S4, a throwaway engine spike on a branch of its own answers #526's three questions against SD-6's margin and SD-9's rule; S4 is then built as written |
| SD-6: the 160 B margin, and the excesses of a call suspended on a non-blocking transport's stage, through an interceptor and through a nested pipeline | S4 commit 9 for the first excess (a sync caller awaits `executeAsync` there, SD-33); S4 commit 15 for the margin, the first commit whose gate verdict it decides (S1 records 160 as one line of the baseline file, §3 S1) | S1–S4 commit 8 | the margin: a commit before S4 commit 15 changes the baseline file's margin line to the confirmed value, its reason in the file's header, and NFR-18's reference value with it; the first excess: S4 commit 9 has a sync caller call `execute` whatever `executeAsync` returns, and the async call's own margin is written into the design first (SD-6's alternative); the other two: their own margins are written into the design, no code changing (no scenario gates them, M24) |
| SD-31: BYO clients' native redirects, retries and origin authenticator off | S5 commit 4 | S5 commits 1–3 and 5, S6's parts | S5 commit 4 builds the alternative the maintainer names; §10.3's BYO rows, TRANSPORT-1 and TRANSPORT-35 change with it. The `proxyAuthenticator` gate and the `Proxy-Authorization` interceptor (M17's two leaks, §1.3) and the null-body read of a `CONNECT` 407 (M18, §1.4) are built whatever the answer, so the question names only the three options |
| SD-47: `CapturedContext.restore()` | S4 commit 10 | S4 commits 1–9 | `run { }` as approved, with §B.1's two compile failures stated in its KDoc |
| SD-52: side requests never their own trust root | S4 commit 14 and S6 join commit J2 | S4 commits 1–13 | rule (1) of SD-52 dropped; `SidePipelineTest`'s trust rows change with it, and TRUST-8 (J3) and AUTH-42 (A2) land without the part each waits on |
| SD-58: `HttpTracer` deleted | S6's Logging part (commit L1, where a refusal adds the option) and S7 commit 3 | S7 commits 1, 2, 4–6; S6's other parts | the family is wired as a `Logging` option in L1 (SD-58's alternative); S7 commit 3 is dropped; OBS-28 and OBS-29 stay |
| SD-60: the auth descriptor ladder deleted | S9 commit 7 | everything else | the ladder stays; #460 is referenced, not closed; #292, #356 and #360 are untouched (issue ledger §15); #420's item 3 (`scheme = checkRequired("scheme", scheme)`, SD-107) joins S9 commit 17 |
| SD-69: the metrics SPI deleted | S7 commits 2, 4 and 5 (EVT-13) | S7 commits 1, 3, 6 | the interfaces stay, OBS-31 and OBS-33 as at base, EVT-13 not added, and #366's overloads go onto `LongCounter.add` and `DoubleHistogram.record` in commit 4 |
| SD-80: the SSE adapter function named `serverSentEvents` | S8's adapters part (commits D1, D2) | S8's other parts | `events` in both adapters |
| SD-82: Reactor `Context` not mapped; confirmed, the maintainer records on #540 that its mapping moves to the deferred-features issue, as #540's scope lists it unconditionally and a `Closes` line closes only a finished issue (`closing-issues.md#closing-keywords`) | S8 commit D2 | S8's other parts | the mapping is built to the key convention the maintainer names; SEAM-24 and ASYNC-10 take its text |
| SD-94: the credential leaks filed as public issues | P3 (§1.3), so P5 and S1 | P2, P4 | each leak is a draft advisory (§1.3's alternative): no issue-ledger row and no `Closes` line, the closing block as issue ledger §16 says for that refusal (SD-92) |
| SD-98: the process-wide `Configuration` slot deleted | S9 commit 10 | everything else, S9 commit 9 (the two keys) included | the slot stays; CFG-13, CFG-28, CFG-37 and OBS-41 as at base; #467 is closed after merge by a comment |

### 1.2 Authorisation for `CLAUDE.md` and the skills

`java-sdk-curating-skills` ("Upkeep") requires the maintainer's own message, or an open issue filed before the work
began or named in such a message, for any edit to `CLAUDE.md`, `AGENTS.md`, `.agents/` or `.claude/skills`. The edits
this build makes are SD-91's list: the allocation gate's local skip and baseline procedure in "Build & Run" and
`sdk-benchmarks` among "Repository Layout"'s unpublished modules (S1, SD-7), the `-jvm-default` departure rule in
`java-sdk-checking-style/references/departures.md` (S2, SD-74), each skill's code span naming a file a commit moves
or deletes, or a name in a file it removes or renames, updated in that commit (§2.2), and the sweep of S10 (module
table, Java-21 and detekt exceptions, package list, architecture layers, references to deleted paths, modules and
requirement ids, the `design-rules.md` statements SD-92 names, and its raw REDIR-28 carve-out, which SD-59 removes).
An issue filed for it is titled `skills: update CLAUDE.md and the skills for the pipeline plugins redesign`, labelled
`documentation`, and its body lists those edits; the issue ledger's row for it says **Closes** (S10 meets it). It
authorises only if the maintainer files it or names it in their own message: one the builder files alone does not, as
Upkeep lets no message but the maintainer's authorise an edit. Recommended: the issue, which the pull request's
reviewers can read where a message to the builder leaves them no record. Each commit runs the skills lint, and each
editing `CLAUDE.md` or a skill the other Upkeep checks (§2.4).

### 1.3 Credential leaks: the channel and the fix route

The design records live credential leaks at `a204323` that no issue tracks, and files each before S1:

- the lookalike host that `DefaultRedirectStep` judges same-origin (M13, SD-40);
- the backslash authority `LinkHeaderPaginationStrategy` resolves to the trusted host while OkHttp connects elsewhere
  (M15, SD-40);
- OkHttp's `proxyAuthenticator`, managed and BYO, answering an origin's 407 inside an HTTPS tunnel with the proxy
  credentials (M17, SD-31);
- a caller-set `Proxy-Authorization` that OkHttp sends to the origin inside a tunnel (M17, SD-31);
- `UrlRedactor` returning an `http` or `https` URL with no authority verbatim, userinfo included (M19, SD-70);
- the JDK transport's URL failures (`URISyntaxException`, "unsupported URI") quoting the whole request URL, a key in
  its query included (M16, SD-29);
- `DefaultRedirectStep`'s WARN record of a `Location` it cannot resolve, which logs the value raw, a key a server
  echoes into its query included (SD-59, REDIR-28).

The design files each as a public issue (SD-94, which **needs maintainer confirmation**), for four facts:

- **The probes are already public.** The repository is public, and so is the branch holding the design: with `D` the
  design's path, `git log -S'ıbm' --format=%h -- "$D"` → `a406a72` as the earliest commit naming the lookalike host,
  `git branch -r --contains a406a72` → `origin/claude/festive-volta-g6jd3q`, and
  `gh api repos/dexpace/java-sdk/branches/claude/festive-volta-g6jd3q` finds it on GitHub, the head of the open draft
  pull request #553 (`gh api repos/dexpace/java-sdk/pulls/553 --jq .head.ref`; 2026-12-16). Deleting the branch
  withdraws nothing already fetched.
- **P5's merge puts them on `main`.** The design describes each leak with its probe, so whatever the channel, the
  leaks are public on `main` from P5 at the latest; a private channel keeps them out of the issue tracker, not out of
  public view.
- **The repository's route is a public issue.** `CLAUDE.md`'s "Filing issues" files a defect publicly, labelled
  `security` with a severity, as #228, #230 and #268, credential leaks of the same kind, were filed; it names no
  private route, and private vulnerability reporting is off
  (`gh api repos/dexpace/java-sdk/private-vulnerability-reporting` → `{"enabled":false}`). An advisory departs from
  that rule, which only the maintainer can decide.
- **Nothing is released.** `gradle.properties` holds `0.0.1-alpha.1`; `gh api 'repos/dexpace/java-sdk/releases'
  --jq length` → `0`; `git ls-remote --tags origin` prints nothing; `https://repo1.maven.org/maven2/org/dexpace/` lists
  no `sdk-*` artifact (2026-12-16). The leaks reach only builds from `main`, and an advisory has no released version to
  name.

The channel, one report per mechanism (`CLAUDE.md`'s "one mechanism per issue": M13 and M15 are two, M17's two
findings are two, M16, M19 and the raw `Location` record are one each):

- **Public issues** (SD-94's answer: by the four facts a private channel has nothing left to keep private, and this is
  `CLAUDE.md`'s route), filed with P4's by §1.4's rules (`bug`, `security`, `sdk-core` where the code is core's, the
  `severity:` the probe shows), each with an issue-ledger row and its line in the ledger §16's block (SD-92).
- **Draft repository security advisories**, the alternative should the maintainer refuse SD-94, which the maintainer
  creates; the builder writes each text with its probe (the §B section the design names). An advisory can coordinate
  the fix in a temporary private fork and request a CVE identifier; it cannot keep a leak's description or probe
  private, which the first two facts put in public view before any advisory exists.

The fix route, in either channel:

- **Route A (recommended): fix on `main` first**, since the leaks are live and each fix is small at its `a204323` site
  (an ASCII-only host fold in the redirect step's origin comparison; the RFC 3986 authority scan where pages and hops
  are resolved; the `CONNECT`-or-no-tunnel gate and the `Proxy-Authorization` network interceptor of SD-31 on OkHttp's
  clients; the no-authority sentinel in `UrlRedactor`; the redacted URL in the JDK transport's URL failures;
  `redactUrlValue` on the redirect step's malformed-`Location` record), while this pull request takes ten slices. Each
  lands before P5 merges, by its own pull request closing its issue or through its advisory's temporary private fork.
  The build carries the design's tests as regression tests and resolves nothing of these: a public issue's ledger row
  becomes **Closed already**, fixed on `main` by #N, with no `Closes` line
  (`closing-issues.md#closing-issue-fixed-upstream`), and an advisory takes no row and no line (SD-92). §1.6's drift
  check then lists the fixed files, and the findings resting on them are re-checked.
- **Route B: fix in this pull request** (S4 commit 1 for M19, S4 commit 13 for M13 and M15's origin rule, S5 commit 3
  for M16, S5 commit 4 for M17's two, S8's paginators part for M15's page rule, S6's Redirect part R1 for the raw
  `Location` record): each issue takes a `Closes` line, or each advisory is listed by identifier in the closing block,
  and after merge the maintainer records the merge commit in it as the fix and publishes it (SD-92).

A reproduction at `a204323` of a leak's input (S4 commits 1 and 13, S5 commits 3 and 4, S6's R1, S8's paginators part)
is run as §2.4 says, and its result is quoted in the Test plan as any closing issue's is (§2.3), in either channel
(SD-92).

### 1.4 Issues filed before S1

Filed by the builder with `CLAUDE.md`'s "Filing issues" (search first, probe, one mechanism each, labels from
`gh label list -R dexpace/java-sdk --limit 1000` or its REST form, §2.4), each body read from a file and standing on its
own: it carries its probe as code and cites no `SD-n` or `M-n`, as the design is not yet on `main`.

| Issue | Labels | Mechanism (design) | Outcome (issue ledger) | Cited at |
|---|---|---|---|---|
| JDK transport: a client `authenticator()` fails an unanswered Basic 401 and drops `Authorization` on JDK 17 and 21 | `bug`, the `severity:` its probe shows | M18, §1.4 | **Referenced** | `JdkHttpTransport.create` and `Builder.proxy` KDoc (S5 commit 4) |
| JDK transport: a proxy's `CONNECT` 407 its client does not answer fails with a `NullPointerException` | `bug`, the `severity:` its probe shows | M18, SD-31 | **Closes** (S5 commit 4 fixes it) | — |
| OkHttp transport: an interrupt during connect escapes `execute` as a raw `InterruptedException`, the flag cleared | `bug`, the `severity:` its probe shows | SD-30 | **Closes** (S5 commit 2 fixes it) | — |
| Redirect and the paginator: links resolve by RFC 2396, not RFC 3986 (query-only, dot segments, empty hosts, PAGE-19's `<not a url>`, hosts and ports a transport cannot address) | `bug`, the `severity:` its probe shows | SD-59 | **Closes** (S6's Redirect part R1 and S8's paginator part P1 fix it, asking the `canSend` S5 commits 2 and 3 give each transport) | — |
| `product-spec.md`: decide whether RETRY-5 and RETRY-12 follow RFC 9110 §9.2.2 | `documentation`, as #338 | SD-55 | **Referenced** | `Retry`'s KDoc beside `retryIf` (S6's Retry part) |
| Pipeline redesign: track the features the redesign defers | `enhancement`, `sdk-core`, `pipeline-redesign` | SD-92 item 1 (approved design §13, SD-72, SD-82, #543's connection events) | **Referenced** | `HttpPlugin` KDoc (S4 commit 12), `Monitor` KDoc (S7 commit 1), `ReactorAdapters` KDoc (S8 commit D2) |
| The SD-91 issue, where that route is taken, filed or named by the maintainer (§1.2) | `documentation` | SD-91 | **Closes** | §1.2 |

§1.3's seven leak issues are filed by the same rules, with these (P3, SD-94): labelled `bug`, `security`, `sdk-core`
for the four in core's code (M13, M15, M19, the raw `Location` record) and the `severity:` the probe shows, each with
its issue-ledger row, **Closes** under §1.3's route B and **Closed already** under route A; under §1.3's alternative
they are advisories and take neither. A KDoc or rule line names an issue only by a number the tracker holds
(`commits-and-prs.md#limitation-names-a-filed-issue`): each number replaces its description in the design and the
issue ledger before P5 merges.

### 1.5 Toolchains, network and tools

| Need | Why | Check |
|---|---|---|
| JDK 8, 11 and 21 toolchains (local or provisioned by the foojay resolver in `settings.gradle.kts`) | Java 8 modules; `sdk-transport-jdkhttp` and `sdk-shrink-test` on 11; the gate's launcher and the `testOnJdk21` tasks on 21 (SD-8, SD-78) | `./gradlew -q javaToolchains` lists 8, 11 and 21 (a JDK the resolver provisions is listed only once a build has asked for it, so run it after `./gradlew build` on `a204323`, whose modules ask for all three) |
| Maven Central and the Gradle Plugin Portal | `me.champeau.jmh` 0.7.4 (SD-8), `opentelemetry-api` 1.69.0 (SD-102), JUnit platform 1.10.2 (SD-76), `org.jetbrains.lincheck:lincheck` 4.0 (design §10.9) | `./gradlew :sdk-core:dependencies` resolves; after S1, `./gradlew :sdk-benchmarks:jmh` starts |
| Google's Maven repository (`dl.google.com`) | `com.android.tools:r8` for `:sdk-shrink-test:r8Run` (`CLAUDE.md`, "Build & Run") | `./gradlew :sdk-shrink-test:r8Run` passes on `a204323`. It was unreachable where this plan was checked (a request to `https://dl.google.com/dl/android/maven2/com/android/tools/r8/maven-metadata.xml` was refused by the network proxy on 2026-12-16); a machine without it builds with `-x :sdk-shrink-test:r8Run` (§2.4's `x`), CI's run of each pushed head runs `r8Run` in its place, and the Test plan names the run. A plant is never pushed, so where no machine reaches this host, the one plant `r8Run` judges (S8 C2's: a keep rule is added only if deleting it fails `r8Run`) is read from CI: the rule goes in a commit changing that rule alone, on the pull request branch after the S8 join, once CI's `r8Run` has failed on the joined head (a part branch gets no CI run, §3.2), and that failed run's id is the plant's verdict in the log (§2.4) only where its log shows `:sdk-shrink-test:r8Run` failing on a class of the plugin SPI: CI's `./gradlew build` stops at its first failing task, so a run that failed elsewhere first is no verdict (mutation.md#read-the-kill-in-the-output) and is pushed again once fixed; that head is the one this plan pushes knowing CI fails it, and the Test plan names it |
| `python3.14` and the `styleguide` submodule | the skills lint and the shipping scripts (`CLAUDE.md`, "Skills") | `python3.14 --version`; `git submodule update --init styleguide` |
| `gh` with write access | issues, the leaks' included (§1.3), and the pull request | `gh auth status` |

### 1.6 Base drift

The design was checked against `a204323`. Right before S1, with P5 merged:

```bash
git fetch origin main
git diff --stat a204323..origin/main -- . ':!docs/superpowers'
for f in $(git diff --name-only a204323..origin/main -- . ':!docs/superpowers'); do
  echo "== $f"
  grep -nF "$(basename "$f" | sed 's/\.[a-z]*$//')" docs/superpowers/*/2026-12-16-pipeline-plugins-*.md
done
```

The glob takes in this plan, whose commit rows rest on files too (S3's moved references, the tests §3 names).

Each finding the loop prints rests on a file `main` changed: re-run its probe on `origin/main`, and record the result
in the design through a docs pull request (large-changes.md#design-against-its-base). A finding that no longer holds
is a decision to re-make before the slice that builds on it (§4, first stop rule). The pull request body then names
the new base it was checked against.

### 1.7 Tracker re-search

Run the design's §12 loop in its REST form, with `created:>=2026-12-16`, after P3's and P4's issues exist (SD-94):

```bash
for t in pipeline plugin HttpPipeline AsyncHttpClient RetryRecovery ContextStore Stage interceptor redirect retry \
         auth Authenticator MDC Monitor event metrics paginator SSE virtual adapter transport RequestOptions \
         timeout deadline secret followRedirects BYO 303 interrupt cancel challenge Retry-After replayable \
         Configuration internal util generics Builder "data class" InstrumentationContext TraceId OpenTelemetry \
         FileRequestBody readTimeout closeQuietly ProxyOptions ClientLogger Digest package HttpTransport; do
  gh api -X GET search/issues -f q="repo:dexpace/java-sdk is:issue $t created:>=2026-12-16" --paginate \
    --jq '.items[] | "\(.number)\t\(.state)\t\(.title)"' || echo "search failed: $t" >&2
done | sort -n -u
```

Each result is placed by large-changes.md#re-search-the-tracker-before-the-build: it joins the design with a decision
(a row in the issue ledger, its outcome by SD-92, the design edited where a decision changes) or is named outside it
with the reason. P3's and P4's issues are expected among the results. The same loop runs again before each slice from
S4 on, and before the pull request is marked ready; §4's fourth stop rule places what it finds.

---

## 2. Branch, commits and the pull request

### 2.1 Branches

- **The pull request branch** is `feat/pipeline-plugins` (`CLAUDE.md`, "Repository rules": `type/short-desc`), cut
  from `origin/main` once P5 has merged. S1–S5, S7, S8's kit commits, S9 and S10 are committed on it in order.
- **Part branches** hold the parallel parts of S6 and S8: `part/s6-redirect`, `part/s6-retry`, `part/s6-auth`,
  `part/s6-logging`, `part/s6-small`, `part/s8-paginators`, `part/s8-sse`, `part/s8-adapters` and
  `part/s8-consumers`, with `part/s6-provisions` or `part/s8-provisions` only when a part needs a member S4 owns
  (§3.3). Each is cut from the commit the slice names, built in its own worktree
  (`git worktree add -b part/s6-retry <dir> <base commit>`, then `git branch --show-current` before every commit), and
  joined into the pull request branch by a merge (§3.3). A part branch pushed for safekeeping is never rewritten,
  as for the pull request branch.
- **Throwaway worktrees** hold every plant and every reproduction at `a204323` (§2.4); nothing from them is committed.

### 2.2 Commit rules

- Conventional Commits as `CLAUDE.md` gives them: `type(scope): subject`, imperative, no trailing period, at most 72
  characters. The scope is the module directory without `sdk-` (`core`, `transport-okhttp`, `benchmarks`,
  `plugin-testing`, `instrumentation-otel`, `async-reactor`, …), `skills` for `CLAUDE.md` and the skills, and is
  omitted when a commit spans modules. The subjects in §3 were measured with
  `python3 -c 'import sys; print(len(sys.argv[1]))' "<subject>"` (characters, not bytes); the longest is 69. A
  subject the squash replaces is measured without ` (#N)` (`subjects.py`), and the branch's first push carries more
  than one commit, so no commit lands under its own subject.
- A commit that moves or deletes a file a skill names in a code span, or removes or renames a name a skill pins in a
  file (`` `classifyExecuteFailure` in `…/OkHttpTransport.kt` ``, which the lint holds to that file: renamed at
  `a204323`, it exits 1 on `` `classifyExecuteFailure` is not in … ``), updates that span in the same commit (P2 covers
  it), and so spans the skills and a module and takes no scope: a span naming the file or name as it is now takes the
  new path or name, or once it is gone its successor; one naming it at a pinned revision ("At `941cb74`, in …") becomes
  a command span, which the lint does not hold to the tree (`git show 941cb74:<path>`), so the rule's evidence stays.
  Without it the skills lint, which the push checklist runs on every push, fails from S2 on: at `a204323`,
  `git mv` of `sdk-core/src/main/kotlin/org/dexpace/sdk/core/util/Futures.kt` (S2) or of `http/pipeline/steps` (S3)
  makes `skills_lint.py` exit 1 on `… does not exist`, and S9 commit 1 deletes what S3 moved. The commit gate runs the
  lint (§2.4); `CLAUDE.md`, whose paths it does not hold, waits for S10.
- `!` on every commit that breaks a published signature or behaviour (`java-sdk-changing-the-public-api`), the body
  explaining the break and what a caller writes instead (§8.2 and §8.3 of the design).
- Every commit is green for what it touches (SD-2), checked by §2.4's commit gate before it is made, never after.
  Tests are written first and seen failing on the tree before the implementation; the commit carries both.
- Every public declaration a commit adds takes SD-10's package and SD-12's names and holds SD-75's rules (final
  SDK-implemented types, Java-first signatures, collections copied with a test that downcasts and mutates one, no
  value in `toString` and a line in `RedactedToStringTest`, which S4 commit 13 creates holding the classes S4's
  earlier commits added). A test a commit ports from a file at `a204323` carries
  that file's disposition list in its header (§10.1) and no code-prefixed marker (#479).
- A commit body is written to stand on `main` (the squash pastes every body): what changed and why on its own terms,
  the decisions it builds (`SD-n`), the issues it advances by number without a closing keyword, and, for a test file
  it deletes without a successor, the file's disposition list (§10.1).
- Once pushed, the branch is never amended, rebased, squashed or force-pushed; review fixes go on as new commits, and
  `main` is taken by merging it, never by a rebase:
  `git merge --no-ff --no-commit -m "Merge branch 'main' into feat/pipeline-plugins" origin/main`, as
  merging-main.md#merge-titled-for-the-branch titles it (without `-m`, Git titles it `Merge remote-tracking branch
  'origin/main' into feat/pipeline-plugins`, which `git commit --no-edit` keeps), then the commit gate.
- Each commit ends with the attribution lines `CLAUDE.md` allows when the tool that writes it adds them.

### 2.3 The pull request

- **Opened as a draft after S1's first review round**, from the first push, because CI runs only on pull requests
  (`.github/workflows/ci.yml`: `pull_request` and pushes to `main`), and SD-8 needs CI's own measurement of the
  baseline in S1 and every later slice needs CI's run as its review's gate cell
  (rounds.md#ci-is-the-gate). Opened by `gh api repos/dexpace/java-sdk/pulls -f title="<title>"
  -f head=feat/pipeline-plugins -f base=main -F body=@<file> -F draft=true`; #524's and #552's bodies then name it
  (large-changes.md#tracking-issue-state-in-its-body). CI cancels a ref's running build when a newer push arrives
  (`concurrency` in `ci.yml`), so a head pushed before its run ends has no result: a round's fixes go up in one push.
  It is marked ready for review (`gh pr ready <N> -R dexpace/java-sdk`; REST has no such call, so where `gh`'s GraphQL
  is refused, the route its refusal names, or the maintainer in the web interface) only after §5's
  whole-pull-request review ends and every confirmation of §1.1 is answered, as SD-92 item 4 now says. No label is
  added
  (`commits-and-prs.md#pr-takes-no-labels`).
- **Title:** `feat!: replace the step pipeline with plugins and one engine` (SD-93): 60 characters; with ` (#555)`
  appended, 67 (555 is one past `gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1' --jq '.[0].number'` →
  554, on 2026-12-17). P3's and P4's issues take numbers
  first, so the title is measured again at opening with
  `python3.14 .claude/skills/java-sdk-shipping-prs/scripts/subjects.py --base origin/main <N> "<title>"`; it stays
  within 72 for any number up to five digits (60 + 9).
- **Body**, rewritten in place as each slice lands (`commits-and-prs.md#body-states-the-head`,
  `#edit-body-from-live-copy`, `#send-only-what-the-fetch-produced`, `#grep-an-edited-body-before-its-send`):
  - *Summary*: what the head delivers (design §1.1), the slices built so far, every limitation §1.4 of the design
    states, each with its issue (`commits-and-prs.md#limitation-stated-where-it-lives`), and the departure from
    `CLAUDE.md`'s one-logical-change rule with the maintainer's record of it on #552 (P1;
    `commits-and-prs.md#follow-recorded-decisions`), which a reviewer would otherwise rank as scope.
  - *Test plan*: per slice, the commands of its exit criteria with their results; each closing issue's reproduction at
    `a204323` and its successor at the head (design §10.5; the issue ledger's Proof column); the plants of design
    §10.6 run, each with the failing test's name; the gate's values and the latency runs (§3 S1, S4, S6, S7); the
    per-class coverage review (§5); the dispositions of test files deleted without a successor; every step that could
    not run where it was built, `r8Run` included. GitHub refuses a body or comment over 65,536 characters, and these
    lists run past it (a verdict per §10.6 and §10.9 plant and per ported test's *row*, two results per closing
    issue), so the body's section holds the commands, the gate's values and each list's counts, and each per-row
    list (plant verdicts, reproductions, per-class coverage, dispositions) is a pull request comment the section
    links, split where one would pass the limit and kept to the head as the body is (edited in place from its live
    copy). "The Test plan" below means the section with its comments. Every send of the body or a comment is gated on
    `python3 -c 'import sys; print(len(open(sys.argv[1], encoding="utf-8").read()))' <file>` printing under 65536;
    the closing block alone, ledger §16's under the recommended answers, measures 6,206 by it at `d31ad72`.
  - *Breaking*: derived as SD-93 says, from the dump diff read by class, the `@Throws` grep and design §8.3, each
    entry with what a caller writes instead; checked against design §8.2 (§5).
  - *Closing block*: in the body from the draft's opening, the issue ledger §16's block under the answers known then,
    one `Closes #N` line per issue, then the referenced and after-merge lists with no closing keyword
    (`closing-issues.md#closing-keywords`, `#negated-keyword-still-closes`); each leak issue of §1.3 with its own
    `Closes` line where this pull request fixes it (route B), none under route A, and under §1.3's alternative channel
    a last line naming each advisory it fixes by identifier (SD-92). A draft cannot merge, so no
    keyword closes early, while the ledger's check runs before opening, its `B` the body file (the fetched body after
    opening, §2.4), and `scope-settled-by-the-second-round` holds each `Closes` line the opening body lacked to the
    mechanism it changes:
    an issue whose outcome waits on a confirmation (§1.1) is listed without a keyword until answered. Before the first
    push each closing issue is read whole, those whose `updated_at` is later than the ledger's reading first
    (`closing-issues.md#closing-issue-read-whole`), and each slice's review holds the `Closes` lines of the issues its
    slices finish to their sites (`#closing-issue-met-at-its-site`).
  - It ends with the attribution lines `CLAUDE.md` allows.
- **Each push** runs the push checklist of `java-sdk-shipping-prs` (its artifact grep, the touched modules'
  `ktlintCheck`, `detekt` (where it reaches, §2.4) and `apiCheck`, Upkeep's checks, which it runs on every push, and
  `subjects.py --pushed`),
  with `<N>` the draft's number and its `gh pr view` reads in their REST form where GraphQL is refused (§2.4).

### 2.4 Commands used throughout

**Commit gate (SD-2).** Read `git status --short --untracked-files=all` first; it lists only what the commit means to
add. Then, from the repository root:

```bash
msg=<the file holding the commit message>   # unused by a merge, which keeps its title (§2.2)
d=$(mktemp -d)
x='-x :sdk-shrink-test:r8Run'   # only where §1.5's Google row fails; empty (x=) where it passes
keep() {  # prints each class a keep rule names that no module compiled
  for c in $(sed -nE 's/^-keep[a-z]* (class|interface|enum) (org\.dexpace\.[A-Za-z0-9_.$]+) .*/\2/p' \
               sdk-*/src/main/resources/META-INF/proguard/*.pro); do
    ls sdk-*/build/classes/kotlin/main/"$(printf %s "$c" | tr . /)".class > /dev/null 2>&1 || echo "$c"
  done
}
changed=$({ git diff --name-only HEAD; git ls-files --others --exclude-standard; } | sort -u)
if printf '%s\n' "$changed" |
    grep -qE '\.gradle\.kts$|^gradle|^build-logic/|^config/|^\.editorconfig$|/META-INF/(proguard|services)/'; then
  set -- build            # every module, the gate, :koverVerify and, unless $x skips it, r8Run
elif printf '%s\n' "$changed" | grep -q '^sdk-'; then
  set -- $(printf '%s\n' "$changed" | awk -F/ '/^sdk-/ {print ":" $1 ":check"}' | sort -u) \
    :koverVerify :sdk-example:check :sdk-shrink-test:check
  printf '%s\n' "$changed" | grep -qE '^sdk-(core/src/main|benchmarks)/' &&
    set -- "$@" :sdk-benchmarks:verifyAllocations
else
  set -- help             # no module touched: documents only
fi
python3.14 .claude/skills/java-sdk-curating-skills/scripts/skills_lint.py > "$d/check.log" 2>&1 &&
  ./gradlew "$@" $x >> "$d/check.log" 2>&1 && { [ "$1" = help ] || [ -z "$(keep)" ]; } &&
  git add -A && if git rev-parse -q --verify MERGE_HEAD > /dev/null; then git commit --no-edit
  else git commit -F "$msg"; fi
```

`:sdk-benchmarks:verifyAllocations` exists from S1 commit 2. The skills lint runs on every commit (§2.2); a commit
editing `CLAUDE.md` or a skill runs the rest of the Upkeep checks before its commit. A merge commit runs the same gate
on the merged tree before `git commit --no-edit`. Which form a commit takes is decided by this script alone; a
slice's "Verify" line below only adds checks to it. What each form reaches, so that nothing is credited to it that it
skips:

- `:koverVerify` builds and runs every `Test` task (`test`, `testOnJdk21`) of every module the root Kover aggregate
  lists, but one Kover does not instrument (`interleavingTest`, below), and no task of `sdk-example` or
  `sdk-shrink-test` (`./gradlew :koverVerify --dry-run` at `a204323`). Those two consume the library modules from
  outside the aggregate, so the module form runs their `check` too: a
  declaration a commit removes or renames that either still uses would otherwise pass the gate and fail CI. A root
  `kover(project(…))` line for a module that does not apply the Kover plugin adds nothing and fails nothing (one for
  `sdk-example` at `a204323`: `./gradlew :koverVerify --dry-run` succeeds and lists no `sdk-example` task), so a
  module joining the aggregate (S5 commit 2, S7 commit 5) is shown in it by that dry run listing its `test` task.
- A keep-rule or service file changes what the shrunk consumer sees, so it takes the full build and `r8Run`. `r8Run`
  checks only that the shrunk app still runs, and the app calls the builders and transports directly, so it is not
  built to see a rule naming a class that no longer exists (a renamed builder, S2 commit 5; a deleted `HttpClient`,
  S9 commit 5), which keeps nothing; `keep` catches it. At `a204323` it prints nothing; with
  `Request$RequestBuilder` replaced by `Request$Builder` in `sdk-core.pro` it prints
  `org.dexpace.sdk.core.http.request.Request$Builder`.
- detekt runs in `check` on `src/{main,test}/{kotlin,java}` only, and is disabled in `sdk-transport-jdkhttp` and
  `sdk-shrink-test`: it never meets the JDK transport's new code (S5, S8's SSE part, S9 commit 5), the shrink test
  (S8 C2), the benchmarks' `jmh` sources or `sdk-core`'s `testFixtures` (an `if` with an empty body planted in a
  fixture passed `:sdk-core:detekt` at `a204323`; the same in `Io.kt` failed it). Those lines are held, as SD-97
  asks, as `java-sdk-checking-style`'s `departures.md#detekt-skipped-modules-reviewed` says: detekt run in a
  throwaway copy with the module's disable block removed, or, for a source set it does not read, with
  `detekt { source.from("src/jmh/kotlin") }` (`src/testFixtures/kotlin`) added, on JDK 21, reading findings on the
  slice's lines only (at `a204323` it fails `sdk-transport-jdkhttp` with 71 weighted issues already there; with the
  `testFixtures` line, `:sdk-core:detekt` fails on that planted `if`, and on a finding already at
  `FakeHttpClient.kt:74`).
- `testOnJdk21` (S4 commit 9, S5 commit 3, S8 K1) is a `Test` task, which a Kover module's `check` reaches through its
  own `koverVerify` even unwired (a `Test` task registered in `sdk-core` at `a204323` was listed by
  `./gradlew :sdk-core:check --dry-run`); its script wires it into `check` as design §10.3 and SD-78 say all the same.
  It is checked to run what it claims after the commit that adds it, and again after each commit adding rows to it:
  `grep -ho '<testsuite name="[^"]*" tests="[0-9]*" skipped="[0-9]*"' <module>/build/test-results/testOnJdk21/*.xml`
  lists each class its filter names with `tests` above 0, and
  `grep -h -B1 '<skipped' <module>/build/test-results/testOnJdk21/*.xml | grep -o 'testcase name="[^"]*"'` names no
  virtual-thread or JDK ≥ 16 row: an `assumeTrue` that fails on JDK 21 skips the row, and the task still passes.
- `interleavingTest` (S4 commit 9) runs `CallStateInterleavingTest` alone, on the JDK 8 launcher, with Kover's
  instrumentation disabled for it (design §10.9), `test` and `testOnJdk21` leaving the class out and `check`
  depending on the task, which `:koverVerify` then leaves out (at `a204323`, `./gradlew :sdk-core:check --dry-run`
  listed such a task and `:koverVerify --dry-run` did not). Under Kover's agent, Lincheck 4.0 wrote
  `[WARN] Unable to transform` for the class holding its scenario into the JUnit XML's `system-err`, and the run
  passed with its planted race unfound; so a run counts only where
  `grep -c '\[WARN\]' sdk-core/build/test-results/interleavingTest/*.xml` prints 0 for every file, and
  `git grep --untracked -nwE 'getAndUpdate|updateAndGet|getAndAccumulate|accumulateAndGet' -- sdk-core/src/main`
  prints nothing: Lincheck puts no switch point at those updates (design §10.9), so it never explores a read and such
  an update after it apart (the command prints nothing at `a204323`, and names a planted untracked
  `a.updateAndGet { it or 1 }`; a pattern ending in `\(` misses that trailing-lambda form). It runs design
  §10.9's twelve scenarios at 200 invocations each, the two-level bound-call one at 350, at least twice the latest at
  which one of their plants fails (each plant's run is repeated with half its scenario's count, 100 or 175, and fails
  there too), on JDK 8 alone: where a plant fails moves
  with the JDK (one failed at 230 on 11.0.33, design §B.20), so the class fails at its start on any other
  `java.specification.version` (shown once, after commit 9, by running it on the JDK 21 launcher). Each
  `runConcurrentTest` call costs seconds whatever its invocations (design §B.20): where this plan was checked, 20
  calls over a two-thread scenario of SD-27's region in one Gradle `Test` task without the agent took 55.7 s at one
  invocation each, 105.5 s at 100 and 175.6 s at 1,000 (JDK 8u514, load average about 3), so the twelve take 50–70 s
  and each scenario added later about 5 s more (§7's CI estimate).

**Upkeep checks** (`java-sdk-curating-skills`):

```bash
git submodule update --init styleguide &&
  python3.14 .claude/skills/java-sdk-curating-skills/scripts/skills_lint.py &&
  printf '%s\n' .claude/skills/*/scripts | xargs -n1 python3.14 -m unittest discover -s
```

**Plant** (mutation.md#plant-in-a-throwaway-worktree): after the commit that carries the row's test, so that `HEAD`
holds it, `git worktree add --detach <dir> HEAD`, plant the one defect design §10.6 (or §10.9) names, run
`./gradlew :<module>:test --tests '<FQCN>' --rerun` (or the task the row names: `testOnJdk21`, `r8Run`, or
`interleavingTest` for a test in `CallStateInterleavingTest`), read that
the named test fails and the mutant compiled, then `git worktree remove --force <dir>`; the clean tree passes, and
one no-op plant per batch (a changed comment) survives (mutation.md#mutation-controls). A race row runs at least 10
times, or the count its row names, and reports its kill rate (mutation.md#kill-rate-for-a-scheduled-detector). Every
row a commit's table lists is planted before the slice's first review round; a survivor is a finding, fixed by a new
commit through the gate. Each verdict is appended to the plant log,
`"$(git rev-parse --path-format=absolute --git-common-dir)/java-sdk-review/<N>-plants.md"` (no commit carries it;
before the pull request exists, `<N>` is the number §2.3 derives, the file renamed should it open under another):
the row, its literal edit (file, line, text before and after: claims.md#cite-a-plant-by-its-edit), the command, the
revision planted, and the failing test as the output names it, or `survived`. The Test plan's plant list is copied
from it. Before each hand-off to a review round and before §5's last step, every verdict whose planted file or test
file changed since its revision (`git diff --stat <revision> HEAD -- <planted file> <test file>` prints a line, or
`git ls-files --error-unmatch -- <planted file> <test file>` fails) is planted again and its line replaced
(later-rounds.md#author-pass-before-hand-off, mutation.md#verdict-outlives-unchanged-files).

**Reproduction at base** (design §10.5): `git worktree add --detach <dir> a204323`, write the issue's reproduction
against the API there, run it, keep its output for the Test plan, remove the worktree.

**REST forms** of the `gh` commands the skills and this plan name, for a machine where `gh`'s GraphQL is refused
(`gh api graphql` answering 403): `gh pr view <N> … --json title|headRefName|baseRefName` →
`gh api repos/dexpace/java-sdk/pulls/<N> --jq .title` (`.head.ref`, `.base.ref`); a body, fetched with no added
newline (`commits-and-prs.md#edit-body-from-live-copy`) → `gh api repos/dexpace/java-sdk/pulls/<N> --template
'{{.body}}'` (`issues/<N>` for an issue), sent back by the `gh api -X PATCH … -F body=@<file>` that rule names;
`gh issue view` → `gh api repos/dexpace/java-sdk/issues/<N>` with `--paginate …/issues/<N>/comments`; `gh label list`
→ `gh api --paginate repos/dexpace/java-sdk/labels --jq '.[] | [.name, .description] | @tsv'`; `gh issue create` →
`gh api repos/dexpace/java-sdk/issues -f title="<title>" -F body=@<file> -f 'labels[]=<label>' …`; a closing comment
and close → `gh api repos/dexpace/java-sdk/issues/<N>/comments -F body=@<file>`, then
`gh api -X PATCH repos/dexpace/java-sdk/issues/<N> -f state=closed -f state_reason=completed` (`not_planned`). Three
have no REST form: `gh pr ready` (§2.3); `closingIssuesReferences`, the linked set
`closing-issues.md#closing-sidebar-link` compares, for which the body's keyword lines are compared with the issue
ledger, the maintainer confirms the Development sidebar lists those issues and no other, and each is read `closed`
after merge (§6); and the opening body `scope-settled-by-the-second-round` compares with, an edit history only
GraphQL serves, for which the file the draft was opened with is kept beside the plant log.

---

## 3. The build, slice by slice

### 3.1 Order

```
P1–P9 ► S1 ► review ► S2 ► review ► S3 ► review ► S4 ► review ─┬─► S5 (PR branch) ► review ──┐
                                                               └─► S6 parts (part branches) ─┴─► S6 join ► review ►
S7 ► review ► S8a ► S8 parts (part branches) ► S8 join ► review ► S9 ► review ► S10 ► review ► finishing (§5)
```

S5 and S6's parts start after S4's review has ended (SD-1). S6's parts are reviewed on their branches meanwhile and
joined after S5's review. S8's parts start from S8a's head. Each slice's review ends before the next slice starts on
the pull request branch.

### 3.2 Each slice's review

`java-sdk-reviewing-prs` over the slice's own diff (`git diff <slice base>..<slice head>`), deep into the slice and
broad over the code living with it (rounds.md#deep-and-broad), as SD-1 and
large-changes.md#review-each-slice-as-it-lands require:

- The report goes to `"$(git rev-parse --path-format=absolute --git-common-dir)/java-sdk-review/<N>-S<k>.md"`, one file
  per slice beside the `<N>.md` the whole-pull-request review of §5 keeps (later-rounds.md#keep-each-rounds-report).
- Round 1 runs every angle and fills every cell; round 2 reruns them with a reader who has not seen round 1
  (readers.md#fresh-reader-for-the-second-round); later rounds read what moved
  (later-rounds.md#later-rounds-read-what-moved). The review ends on a round with no `issue:` or `nit:` and no cell
  unreached (rounds.md#review-ends-with-nothing-left).
- The gate cell is CI's run on the pushed slice head, read by its full SHA (rounds.md#gate-run-needs-a-full-sha),
  and records the run's `Build` step in seconds, which §4's second stop rule reads:
  `gh api "repos/dexpace/java-sdk/actions/runs/<run>/jobs" --jq '.jobs[].steps[] | select(.name == "Build") |
  ((.completed_at | fromdate) - (.started_at | fromdate))'` (71 for `a204323`'s run 49537009318).
  S1's first round runs before the pull request exists, with that file's "before the PR exists" setup and the gate
  cell named unreached until the push. CI runs only on the pull request, so a part branch's round 1 (§3.3) has no CI
  run: its gate cell is `./gradlew build` on the part's head, run by the builder with §2.4's `x`, and CI's run reaches
  the part only once its join is pushed.
- Fixes are designed first (rounds.md#design-the-fix-first), committed through the commit gate, and pushed once per
  round (rounds.md#review-own-fixes). `main` is merged in before a round when it has moved
  (merging-main.md#merge-main-first).
- The testing angle reads Kover per class for every class the slice adds or rewrites (`./gradlew koverHtmlReport`),
  and every uncovered line is reached by a test or named with the reason no input reaches it (design §10.7), so the
  finishing review of §5 meets no surprise. For each old test file whose successor the slice writes, it diffs the old
  file's test names against the successor's disposition list (`LC_ALL=C comm -23`) and plants each *row*'s defect in
  the successor (design §10.1), logged as §2.4's plants are, so that a row no successor holds is found before S9
  deletes the old file. Its size, one plant per *row* among the methods
  `git grep -c -E '@(Test|ParameterizedTest)' a204323 -- <the old files>` counts per file, makes it the review work
  of the slice that ports, not of S9.
- A finding in an earlier slice's mechanism reopens that slice's review (design §11, "Review scale"), and a finding
  in a #552 cleanup reopens that cleanup's decision before the next slice (design §11, last row).

### 3.3 Parallel parts and their joins

Parts settle what they share by the owner tables of S6 and S8 below (SD-4,
large-changes.md#parts-settle-what-they-share). A part needing a member of a type S4 owns (`Call`, `Chain`,
`RequestOptions`, `AttributeKey`, `Sender`, `HttpTransport`, `CoreEvents`, `HttpHeaderName`) stops: the owner adds it
as a commit of its own on `part/s6-provisions` (or `part/s8-provisions`), a branch cut from the parts' base and
reviewed as a follow-up of S4; every part of the slice merges that branch, and the join below takes its head as `B`.
Not on the pull request branch: in S6 that branch carries S5's commits past the parts' base, which a merge of one
commit of it would bring into the part, its review and its diff from `B`. S4 adds up front what the parts are known to
need (its "provisions" list). Each part gets round 1 of its review on its own branch before the join. The join, on the
pull request branch, part by part:

```bash
B=<the parts' base commit, or the provisions branch's head>; d=$(mktemp -d); parts="<the slice's part branches>"
for p in $parts; do git diff --name-only "$B...$p" | sort > "$d/${p##*/}.files"; done
for a in $parts; do for b in $parts; do
  [ "$a" \< "$b" ] && comm -12 "$d/${a##*/}.files" "$d/${b##*/}.files"; done; done | sort -u
for p in $parts; do git diff "$B...$p" -- '*/api/*.api' |
  sed -nE 's#^\+public [a-z ]*(class|interface) ([^ ]+).*#\2#p' | sed 's#.*/##; s#\$.*##' |
  sort -u > "$d/${p##*/}.names"; done
for a in $parts; do for b in $parts; do [ "$a" = "$b" ] && continue
  [ -s "$d/${b##*/}.names" ] && git diff "$B...$a" | grep '^+' | grep -wFf "$d/${b##*/}.names"; done; done
```

The second command prints only files the slice's owner table names. The last prints each added line of one part that
names a type another part adds; each hit is read: a use in code is a finding unless the owner table gives that name an
owner, a word in prose is not. Then, for each part in the slice's join order: from the part branch,
`python3.14 .claude/skills/java-sdk-shipping-prs/scripts/subjects.py --base feat/pipeline-plugins <N> "<title>"`
(merging-main.md#measure-a-side-branch-before-merging-it); on the pull request branch,
`git merge --no-ff --no-commit part/<name>` titled `Merge branch 'part/<name>' into feat/pipeline-plugins`; conflicts in
`*/api/*.api` resolved by `./gradlew apiDump`, in `docs/product-spec.md` (its body and its Appendix B, C and D
alike) by taking each ID's line from the part that owns the ID (§3.4) and keeping, in ID order, a line only one side
adds. Neighbours conflict though each row has one owner: where two parts change adjacent lines, each side's hunk holds
its own new line and the other's old one, and "keep both sides" would print each ID twice; then

```bash
./gradlew apiDump && git diff --exit-code -- '*/api/*.api' &&
  [ -z "$(grep -oE '^\| [A-Z]+-[0-9]+ \|' docs/product-spec.md | sort | uniq -d)" ]
```

and the commit gate, before `git commit --no-edit`.

### 3.4 Which slice applies which spec-ledger row

SD-2 and SD-4 put each row in the slice, and among parallel parts the part, whose behaviour it states, with the test
that drives its conformance note (design §10.8). The design does not give the row-by-row split, so this plan decides
it by one rule, applied to every row of the spec ledger:

1. A `delete` row lands in the commit that deletes the code it governs: the old runtime's rows in S9; OBS-28, OBS-29
   and OBS-33 in S7; SEAM-25, ASYNC-7, ASYNC-12, ASYNC-15 and ASYNC-16 in S8.
2. An `amend`, `move` or new row lands with the test that drives its conformance note (design §10.8), in the first
   commit where that test can be written whole, and no earlier than the latest slice among the decisions its Design
   column cites, by SD-1's table (SD-60 and SD-61 count as S6 for `amend` rows, whose text states the authenticators
   that replace those families, and SD-59 as S5 for TRANSPORT-38, whose requirement binds the transports alone and
   names Redirect and the paginator only as its callers). S4's tests may stand in for a slot through S4's internal slot
   configuration where a note needs only the engine's side of it (CALL-18's authenticator stage). A note needing a
   plugin's own behaviour (a retry, a redirect, a replay, a log line, a span) lands with that plugin's part, or in S6's
   join where it needs two parts or a reference transport (CALL-17's and PLUG-2's 503 → retry → 302, REDIR-14's "on
   every transport"); one reading the gate, with the commit adding that scenario or pair (EVT-2's idle `Monitor`, S7
   commit 6); one naming the plugin contract, an adapter suite or a named test (CALL-9's NFR-19 test), with it. A row
   marked "waits on SD-n" is applied once SD-n is confirmed, and one marked "waits on SD-n for" a part applies the rest
   either way (spec ledger §2's header).
3. The first slice that applies a row in a section the spec ledger §1.1 rewrites makes that section's structural
   edit (its heading and the prose replacement of spec ledger §1.2). Between slices a section may hold old and new
   rows side by side; the layout of spec ledger §1.1 holds at S10's head.
4. Each row's Appendix C index row, Appendix B item and Appendix D row land in the same commit as the row (spec ledger,
   "How the ledger is applied"); the Appendix C count line and the Appendix A glossary land in S10.

The result, which each slice's commits below split further:

| Slice | Rows |
|---|---|
| S1 | NFR-17; new NFR-18 |
| S4 | ASYNC-2…4, 8, 11; CFG-20, 21; HTTP-34, 35; OBS-11, 12, 16, 24; PIPE-10; TRANSPORT-17; XCUT-4, 11; new BODY-39, 40; CALL-1…3, 7, 8, 10…12, 14, 18; EVT-1, 3, 6, 7, 14; PIPE-41…45, 48, 49, 51, 53, 55, 57…61; PLUG-1, 3…10, 12…15, 17; TRUST-1, 2, 4, 6, 10 |
| S5 | ASYNC-1, 17, 22; SEAM-2, 11…14, 16; TRANSPORT-1, 3…5, 7, 9, 12, 20, 21, 23, 30; new TRANSPORT-31…38 |
| S6 | AUTH-1…9, 11, 26…37; BODY-4, 5, 17, 24, 26, 27, 29, 31, 34; HTTP-9; OBS-17, 18, 36, 37, 39, 42; PIPE-14, 37; REDIR-5, 8, 9, 14, 16…18, 20…22, 24, 28; RETRY-1, 2, 4…7, 12, 13, 15, 20…26, 30, 34…36, 38…42, 44, 45; XCUT-1…3, 5…7, 10, 12, 14, 16, 17, 19; moved RECOV-32, 33; new AUTH-39…45; BODY-38, 41; CALL-4…6, 9, 13, 15, 17; EVT-4, 5; NFR-19; OBS-44…46; PIPE-46, 47, 50, 52, 54; PLUG-2, 16; REDIR-29…31; RETRY-46…50; TRUST-3, 5, 7, 8 |
| S7 | OBS-20, 23, 25, 26, 30…32, 34; XCUT-20; new EVT-2, 8…13; PIPE-56; deleted OBS-28, 29, 33 |
| S8 | ASYNC-6, 10, 19, 21; NFR-8; PAGE-19, 23, 25, 28, 29, 33, 36; SEAM-17, 18, 24, 30; SSE-2, 12, 14, 16, 31, 39; new ASYNC-23…26; CALL-16; NFR-20; PAGE-37; PLUG-11; SSE-42; TRUST-9; deleted ASYNC-7, 12, 15, 16; SEAM-25 |
| S9 | ASYNC-9; BODY-25; CFG-14, 28, 37; OBS-41, 43; SEAM-28; deleted ASYNC-14, 18; AUTH-38; BODY-22, 23, 28, 36; CFG-13, 18; CTX-1…20; OBS-27; PIPE-1…9, 11…13, 15…36, 38…40; RECOV-1…31, 34; REDIR-11, 25; RETRY-14, 27, 28, 31…33, 37; TRANSPORT-8 |

Every non-`keep` row of the ledger appears once: the table holds the 168 `amend`, 117 `delete`, 2 `move` and 119 new
rows spec ledger §5 counts (HTTP-9 and RETRY-6, amended at `ccf8eb4`, are S6's Retry part's). When
the ledger changes, the rule is applied again to the changed rows (a changed conformance note can move a row: REDIR-14's
"on every transport" moved it from R1 to J3), and the table is checked against the ledger by row ID, its
ranges expanded: a table can miss a row the ledger adds while every count it once matched still reads true.

### 3.5 Which commit delivers each folded issue

Each slice's Goal names the issues its own decisions close. The issue ledger's other **Closes**, **Comment** and
**Not planned** rows are delivered here: the commit in parentheses writes the proof the ledger's Proof column names, and
its slice runs the issue's reproduction at `a204323` (§2.4); the S9 row names the commit that deletes the code an
issue's closing line ("deleted: …") or not-planned comment names. Applied to the issue ledger at `00581ff`; when it
changes, each changed row is placed the same way.

| Slice | Issues (commit) |
|---|---|
| S4 | #259 (8); #252, #285 (9); #281, #320 (12); #27, closed after merge by a comment (4) |
| S5 | #248, #276, #279, #297 (2); #487 (5) |
| S6 | #218, #245, #282 (R1); #222, #223, #236, #247, #249 (closed after merge by a comment), #265, #266, #283, #284, #314, #316, #317, #318, #405, #412 (T1); #220 (A1); #239 (A2); #262, #302, #312, #484 (L1); #107, #108, #254, #257, #341 (L2); #379 (F2); #219, #228, #235, #238, #244, #246, #331 (J3) |
| S7 | #263 (5) |
| S8 | #237, #268, #406, #414, #477, #514 (P1, the suite's last cells); #258, #260, #424 (E1); #234, #271 (D1); #271, #324 (D2); #270 (D3); #325 (D4) |
| S9, code deleted | #219, #247, #281, #285, #343 (1); #223, #225, #238, #265, #316, #317, #318, #320, #487 (2); #371, #488 (4); #252, #259, #279 (5); #294, #361 (6); #292, #356, #360 (7) |

### S1 — Baseline

**Goal.** SD-1 row S1: the allocation gate over `a204323`'s API (SD-5–SD-9); closes #525. **Entry.** P2–P9 done,
P1's answers as §1.1 times them.

| # | Subject (chars) | What it touches | Tests first; plants (design §10.6) | Spec rows | Dumps |
|---|---|---|---|---|---|
| 1 | `build(benchmarks): add a JMH module measuring today's call paths` (64) | `settings.gradle.kts` (include); root `build.gradle.kts` (`apiValidation.ignoredProjects += "sdk-benchmarks"`, no `kover(project(…))` line: SD-7; both in this one commit, SD-4); `gradle/libs.versions.toml` (`me.champeau.jmh` 0.7.4, JMH 1.37); `sdk-benchmarks/build.gradle.kts` per §6.17's sketch; `sdk-benchmarks/src/jmh/kotlin/org/dexpace/sdk/benchmarks/` (package decided here): the fake `HttpClient` of SD-5 (pre-built responses, each with a pre-built body) and one benchmark per scenario with a form at `a204323`: `bare`, `empty`, `redirectRetry`, `standard`, `apiKey`, `logHeaders`, `oneHook`, `timeout`, `async` | `./gradlew :sdk-benchmarks:jmh` prints `gc.alloc.rate.norm` for the nine | — | none (`./gradlew apiCheck` passes) |
| 2 | `build(benchmarks): gate allocations per call under check` (56) | `verifyAllocations` (SD-7's checks: values, scenario-id sets, `jdkVersion` major, the two `jvmArgs` flags), wired into the module's and the root `check`; `sdk-benchmarks/allocation-baseline.properties` in the format below; an `allocationHistogram` task outside `check` (below); `docs/product-spec.md` | SD-7's acceptance: passes on this tree, fails on a per-call `ByteArray(512)` planted in `HttpPipeline.execute`; plants: "The gate", "The gate fails on a benchmark that throws", "The gate reads every scenario", "The gate measures its launcher, with SD-8's flags", "The fake transport allocates nothing" | NFR-17; new NFR-18 | none |
| 3 | `docs(skills): document the allocation gate's skip and baseline` (62) | `CLAUDE.md` "Build & Run" (`-x :sdk-benchmarks:verifyAllocations` beside `r8Run`'s skip, and where the baseline-change procedure is written) and "Repository Layout" (`sdk-benchmarks` among the unpublished modules); P2 | Upkeep checks | — | none |
| 4 | `build(benchmarks): record the baseline values CI measures` (57), only if needed | the baseline file's values and its header note, when CI's printed values differ from commit 2's by more than 1 B (SD-8) | `verifyAllocations` passes in CI | — | none |

*Baseline file format* (decided here; SD-7 names the contents, not the shape): header comment lines carrying the
revision, JMH version, `java.vendor`, `java.version`, the JVM flags, the command, the margin's source (SD-6) and how a
value is changed on purpose (re-run on SD-8's launcher, commit what the gate prints, the reason in the header);
`margin.bytes=160`; `scenario.<id>.baseline=<B/op>` for each scenario with a form at `a204323` (SD-5's "one value
per scenario"); and `scenario.<id>.gate=<rules>`, SD-5's "Gated against" column as comma-separated rules: `baseline`
(at most the baseline plus the margin), `sameRun:<id>` (at most that scenario's value in the same run plus 1 B),
`max:1` (at most 1 B: `bare`, the bound design §10.6's row "The fake transport allocates nothing" relies on), or
`reference`. In S1, `empty` is `sameRun:bare` and the other seven `baseline`. A slice porting a scenario may add
the same-run rule SD-5 gives its new form (`standard` gains `sameRun:redirectRetry` in S6), and a scenario added
later (`transportDone`, `eventPath`, `monitorIdle`, `eventPathMonitorIdle`) gets its `gate` line in the commit that
adds its benchmark; no `baseline` line is added or changed after commit 2 (SD-5), commit 4 excepted.

*`allocationHistogram`* (decided here; SD-9 names the method, not the tool): a `JavaExec` task on the JMH runtime
classpath and the gate's JDK 21 launcher, with SD-8's flags and `-XX:+UnlockExperimentalVMOptions -XX:+UseEpsilonGC`,
running one scenario (`-Pscenario=<id>`) 1,000,000 times between two `gcClassHistogram -all` invocations of the
`com.sun.management:type=DiagnosticCommand` MBean, and printing each class's objects and bytes per call and their sum,
which must lie within 1 B of the gate's value (JMH's scores are not integers; SD-6's same-run rows allow the same
1 B). S4 and S6 read it once for `oneHook`, `async` and `redirectRetry` (§6.2.3), and SD-9 uses it when the gate
fails.

**Verify.** Commits 1 and 2 change build files: the commit gate runs `./gradlew build`; commit 4 its module form; commit
3 the Upkeep checks. Latency at S1's head, for #526 (SD-3, SD-6): `./gradlew :sdk-benchmarks:jmhJar`, then SD-6's
`java -jar sdk-benchmarks/build/libs/sdk-benchmarks-<version>-jmh.jar -wi 3 -w 1s -i 3 -r 1s -f 1` with JDK 21's
`java`, scores and error intervals kept. **Review.** Round 1 before the first push; then push, open the draft (§2.3);
round 2 reads CI's run, whose `verifyAllocations` output is compared with the committed values (commit 4 if any
differs by more than 1 B). **Exit.** The gate passes locally and in CI; each plant failed as its row says; the latency
scores and CI's `Build` step seconds (§3.2's command) are in the Test plan, and §4's 480 s trigger is watched from
here on.

### S2 — Build-wide shape

**Goal.** SD-1 row S2 (SD-74, SD-99–SD-101); #546 (flag), #469, #396, #418, #470 (part). **Entry.** S1's review
ended; P2 for commits 2 to 4 (§2.2). Each commit that changes a type S1's benchmarks name updates them in the same
commit, the baseline values unchanged.

| # | Subject (chars) | What it touches | Tests first; plants | Spec rows | Dumps |
|---|---|---|---|---|---|
| 1 | `build!: compile interfaces to JVM default methods only` (54) | root `KotlinCompile` block, `jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)` (SD-74); the body states the binary effect (§B.4) | the suite passes unchanged; plant "`apiCheck` reaches": change one public signature without `apiDump`, `apiCheck` fails | — | all; `git diff --stat HEAD~1 -- '*/api/*.api'` shows `sdk-core` and `sdk-io-okio3` shrinking (§2.2's sizes) |
| 2 | `docs(skills): record the jvm-default departure from the styleguide` (66) | `.claude/skills/java-sdk-checking-style/references/departures.md` (SD-74, SD-91); P2 | Upkeep checks | — | none |
| 3 | `refactor!: add an opt-in internal API tier` (42) | `InternalDexpaceApi`, package `org.dexpace.sdk.core.internal` with the helpers SD-99 moves, `Closeables.closeQuietly` replacing the JDK transport's copies (#396); root `apiValidation` (`nonPublicMarkers`, `ignoredPackages`); opt-in lines in `sdk-core`, both transports and `sdk-async-netty`; the skills' code spans naming a moved file (§2.2) | `CloseablesTest` (SD-99); plants "Internal tier stays opt-in" and "`closeQuietly` swallows what it promises" | — | all; `grep -c 'org/dexpace/sdk/core/internal/' */api/*.api` prints 0 for every file |
| 4 | `refactor!: dissolve the util and generics packages` (50) | `Clock` → `config`, `ProxyOptions` → `client`, `Builder<T>` → the root package, `Annotations.kt` and `kotlin-reflect` deleted (SD-100, #418); imports in every module; the skills' code spans naming a moved file (§2.2) | `git grep -n 'org\.dexpace\.sdk\.core\.\(util\|generics\)' -- 'sdk-*'` prints nothing; `./gradlew :sdk-core:dependencies --configuration runtimeClasspath` lists no `kotlin-reflect` | — | all |
| 5 | `refactor!: name builders X.Builder and keep one construction style` (66) | `Request.Builder`, `Response.Builder`, `Configuration.Builder`; `ProxyOptions` builder-only; `ClientLogger` without `KClass` constructors (SD-101); `sdk-core.pro`'s two builder rules renamed (SD-87) | the Java test in `sdk-core/src/test/java` naming each renamed builder (SD-101); `r8Run` where §1.5 allows | — | all |
| 6 | `refactor(core)!: turn growable data classes into final classes` (62) | `BearerToken`, `AuthenticateChallenge`, `AuthorizationHeader` (redacting `toString`), `CursorResult` (SD-101) | equality, hash and `toString` rows for each, the planted header value absent from `AuthorizationHeader.toString` | — | `sdk-core` |
| 7 | `refactor(core)!: take Java functional interfaces in fold` (56) | `Tristate.fold`, `JsonField.fold` (§6.18's shapes); `readServerSentEvents` `@JvmSynthetic` (SD-101) | the Java test calls both folds with lambdas; SD-101's `Lkotlin/` grep lists only lines of types a later slice deletes | — | `sdk-core` |

**Verify.** Commits 1, 3 and 4 change build scripts and commit 5 `sdk-core.pro`: the gate runs `./gradlew build` for
each, and `keep` (§2.4) holds commit 5's renamed rules. **Exit.** Read by class
(api-lessons.md#lost-signature-read-by-class), `git diff <S1 head>..HEAD -- '*/api/*.api'` holds only design §8.2's S2
rows (`$DefaultImpls`, `util`, `generics`, the builders, the data classes, `fold`); each value the gate prints in
CI's run is within 1 B of its baseline, the file's values being CI's (S1), where a passing gate allows the margin.

### S3 — Old runtime aside

**Goal.** SD-1 row S3, SD-11. **Entry.** S2's review ended.

| # | Subject (chars) | What it touches | Checks | Spec rows | Dumps |
|---|---|---|---|---|---|
| 1 | `refactor!: move the step pipeline to http.pipeline.legacy` (57) | `http/pipeline/*.kt` → `http/pipeline/legacy/`, `http/pipeline/steps/*.kt` → `http/pipeline/legacy/steps/`, their tests alike, the two Java tests under `sdk-core/src/test/java` included; every reference to the two packages in `sdk-core`, the three adapters, `sdk-example` and the benchmarks: imports, and the fully qualified names in code and KDoc links (26 lines at base: `git grep -nE 'org\.dexpace\.sdk\.core\.http\.pipeline' a204323 -- '*.kt' '*.java' \| grep -vE ':[0-9]+:(package\|import) '`); the skills' code spans naming a moved file (§2.2); nothing else | the move check below prints nothing; the old suites pass unchanged | — | `sdk-core` and the adapters' |

The move check: every line the commit adds to code or a dump, with `legacy` taken out of its package path, is a line
it removes. A filter dropping only `package` and `import` lines prints the qualified names a correct move rewrites and
reads no Java file or dump: on a throwaway clone of `a204323` moved this way, it printed 52 diff lines and this check
none; the move compiled, `ktlintCheck` and `detekt` passed, `apiDump` changed only package paths, and a constant
changed inside the move was printed.

```bash
f=$(mktemp); git diff -M HEAD~1 -- '*.kt' '*.java' '*/api/*.api' > "$f"
diff <(grep '^-' "$f" | grep -vE '^--- (a/|/dev/null)' | cut -c2- | sort) \
     <(grep '^+' "$f" | grep -vE '^\+\+\+ (b/|/dev/null)' | cut -c2- |
         sed -E 's#(http[./]pipeline)[./]legacy#\1#g' | sort)
```

**Exit.** The move check prints nothing; `./gradlew build` passes.

### S4 — Foundation

**Goal.** SD-1 row S4; #527, #528, #530–#533, #543, #443–#447, #471, #291, #230, #313, #515, #526 (answered). The
gate measures the new engine from this slice (SD-3, SD-5). **Entry.** S3's review ended; SD-3 before commit 1, SD-6's
first excess before commit 9, SD-47 before commit 10, SD-52 before commit 14, SD-6's margin before commit 15 (§1.1).

**Provisions for the parallel slices** (decided here; SD-4 makes S4 the owner of what S5 and S6 share and forbids them
new members): S4 adds, in the commit named, what later parts call: the slot-configuration methods
(`@JvmSynthetic internal`) and the stage interface for the four slots, and the call-span field Logging sets
(commit 8); `IDEMPOTENCY_KEY` and `X_SHOULD_RETRY` in `HttpHeaderName` (commit 3; `RETRY_AFTER_MS` and
`X_MS_RETRY_AFTER_MS` exist at `a204323`, `git grep -n 'RETRY_AFTER_MS' a204323 -- 'sdk-core/src/main/**'`); every
`CoreEvents` definition and payload, those S6 raises included (commit 11); the re-sendability predicate SD-55 shares
with Redirect's REDIR-6 check and the Auth replay, and the default `retryIf`'s rules 1 and 2, which
`TransportFailures.classify` shares (commit 6); the userinfo reader and the query-name comparison (commit 1) and
`SecretCheck.BUILT_IN_HEADERS` (commit 13); the binding of a call to its parent, which the Auth part's inline token
fetch reuses (SD-57; commit 14); the delivered `Response`'s internal abort-handle field (commit 9); the
`Call` internals the slots move (attempt and hop counters, the attempt deadline's start and stop, the replay flag;
commit 6).

| # | Subject (chars) | What it touches | Tests first; plants (design §10.6) | Spec rows | Dumps |
|---|---|---|---|---|---|
| 1 | `fix(core): redact two-@ userinfo and ;-joined query values` (58) | `UrlRedactor` (SD-70: #230, #313, OBS-15's sentinel, `redactUrlValue`), and the internal userinfo reader and query-name comparison SD-41 shares | `UrlCorpusTest` (design §10.5's URL corpus, its rows (b)–(d) here, (a) in commit 13, each spelling resolved by `URL(root, spelling)` until S6's R1 moves it onto SD-59's function; OkHttp joins `sdk-core`'s test dependencies only), which replaces the generated set #515 asks of `UrlRedactorTest`; `UrlRedactorTest` rows with #230's and #313's own inputs (design §10.5); reproductions at base (M19, quoted as §1.3 says); plants "Userinfo is the authority up to its last `@`", "`UrlRedactor` redacts an allow-listed value holding `;`", "`UrlRedactor` returns OBS-15's sentinel for an `http(s)` URL with no authority, and only for one" (its JDK-message row in S5 commit 3), "`redactUrlValue` reads a scheme-relative value as the `https` URL it denotes", "`UrlRedactor` keeps the path" | OBS-11, 12, 16 | none |
| 2 | `fix(core): keep the default when a configured duration overflows` (64) | `Configuration.parseDuration` (#291, SD-98) | `ConfigurationTest`'s #291 row; plant "Configuration never throws" | — | none |
| 3 | `feat(core): add the header names the built-in plugins use` (57) | `HttpHeaderName` (SD-4's row) | the constants' names and values | — | `sdk-core` |
| 4 | `feat(core): give RequestOptions per-call fields and attributes` (62) | `RequestOptions` v2 beside `tags` (SD-11, SD-16), `AttributeKey` (SD-17), `SecurityRequirement` (the type; selection in S6); its KDoc says the legacy runtime still reads `timeout` per attempt until S9 (decided here) | `RequestOptionsTest` (§6.1); plant "Per-field options merge" | HTTP-34 | `sdk-core` |
| 5 | `feat(core): read RequestOptions fields from Configuration keys` (62) | `timeoutFrom`, `attemptTimeoutFrom`, `maxRetriesFrom` (SD-98) | `RequestOptionsConfigurationTest` but its pipeline row (commit 8) | HTTP-35 | `sdk-core` |
| 6 | `feat(core): add the Call, its deadlines and the HttpTransport SPI` (65) | `Call` (§6.1; SD-19–SD-21), its waits (SD-50), `TimedWait`, `DeadlineExceededException` (SD-22), `HttpTransport` (SD-103, §6.3), `TransportFailures` (SD-29), `BlockingRegions` (SD-27); fixtures: `FakeHttpTransport` beside `FakeHttpClient`, `ManualScheduler` and `FixedClock` changed (§10.1), the shared close-counting body (SD-76) | `CallTest`, `WaitsTest`, `TransportFailuresTest`, `HttpTransportSpiTest` (design §6.3: the SPI's defaults, `canSend`'s included); the regions' and hook field's interleavings (§6.2); plants "Late `onAbort` runs at once", "`onAbort` hooks in one compare-and-set field" | CALL-2, 8 | `sdk-core` |
| 7 | `feat(core): add Response.buffered and Response.peek` (51) | `ResponseExtensions.buffered`, `.peek`, `PeekedResponse` (SD-28), the internal read function of SD-107's #476 rule | §6.13's rows; `ZeroReadBodyLoopTest`'s rows for these two loops; plant "Zero read is a violation" on each | BODY-39, 40 | `sdk-core` |
| 8 | `feat(core): run send through one suspend engine and its hooks` (61) | `Engine`, `Suspensions`, `SyncDriver`, `CallPlan`, `SdkTask` (§5.2, SD-24); `HttpPipeline` (SD-15: `send`, `newBuilder`, `asTransport`, `describe`'s first form) and `HttpPipeline.Builder` (handlers, `Order`, `defaults`, `clock`, `executor`, `scheduler`); hooks, `Interceptor`, `Chain`, `Position`, `Order` (SD-12, SD-37); `Sender` with its defaults and `Sender.of`; fast paths (SD-18); SD-33's interrupt check, written once where a blocking region ends so that every region ends through it (`execute` in the transport stage, an interceptor, commit 6's waits, a sync `delay`'s sleep, and the regions later commits and the Auth part add), and after fast path 1's bare call, which has no region (no transport checks it); response ownership; `FailureHook`'s fold (PLUG-16); SD-23 | `HttpTransportSpiTest`'s `asTransport()` row (its `canSend` answered as its transport answers, TRANSPORT-38); `EngineTest`'s sync rows (the sync-interrupt × awaiting-headers row over a fake blocking transport that ignores interrupts, on the empty pipeline and on a one-hook one with a CALL `FailureHook` mapping every `IOException`, so SD-33's three plants fail here, before S5 commit 2 adds OkHttp's wire row; the sync interrupt in a blocking interceptor with that `FailureHook`; the awaiting-headers row with a `timeout` whose transport fails at the call deadline, `DeadlineExceededException` with the flag set), `SenderTest`, `ChainTest`, `FailureHookTest`, `OrderResolverTest` for handlers, the Java caller test, `RequestOptionsConfigurationTest`'s pipeline row (commit 5's); plants "Re-proceed closes previous", "Abnormal exit closes", "Fast path 2 checks the deadline", "`sendAsync` without an executor throws at the call site", "Unchecked user exceptions skip `onFailure`", "`onFailure` scope (PLUG-16)", "Kahn with the smallest key", "An interrupt seen when a blocking `execute` returns aborts the call" (its first three plants, its fourth at a blocking interceptor's region, the sync backoff's in J3, and its fifth) | CFG-20, 21; PIPE-10, 43…45, 48, 51, 53, 60; PLUG-4, 6, 12; TRANSPORT-17; XCUT-4 | `sdk-core` |
| 9 | `feat(core): run sendAsync on the engine without holding threads` (63) | `AsyncDriver`, `CallFuture`, both leaves with a scheduler (SD-25), external completion and rejection unwinds (SD-26, SD-27), event-loop rejection (SD-53), awaiting `executeAsync` (SD-33) and `describe()`'s non-blocking line, with `HttpTransport`'s member keep rule in `sdk-core.pro` (SD-87); `testOnJdk21` in `sdk-core/build.gradle.kts` (M11), with one virtual-thread carrier (design §6.2's one-carrier row), filtered to the engine tests, `WaitsTest` and `UrlCorpusTest` here, each later commit adding the classes design §6.2.6 and §6.7 name as it writes them (`PropagationTest` in commit 10, `ForkTest` and `SidePipelineTest` in commit 14: #533's Done-when); `interleavingTest`, the task of its own design §10.9 gives `CallStateInterleavingTest`, with Lincheck 4.0 in `gradle/libs.versions.toml` | `EngineTest`'s async, virtual-thread and race rows, `WaitsTest`'s `sendAsync` rows (pool, direct, virtual thread), the dispatch test, the poisoning tests (§6.2), `CallStateInterleavingTest`'s rows but the fork row, over §10.9's scenarios but its two fork ones and its two over more than one call (their invocations as §2.4 sets them) and its ordered tests but the nested pipeline's and the side call's, each with its §10.9 plants but the bound-call ones and the entry into another call's region; plants "Leaf resumes once", "Dispatch rule", "External completion aborts", "Delivery and abort on one flags word", "A wait registers, then re-reads the flags", "Timer releases its leaf", "Rejected resumption unwinds", "Interrupt handshake" (both), "Delivered means found clear and set", "SD-21's blocking await is a region", "Foreign cancellation is a failure", "A cancel never interrupts the thread running it", "A thread whose region-exit compare-and-set fails leaves under the table's lock", "A driver awaiting a cancel's resumption yields its thread" (`testOnJdk21`) | ASYNC-2…4; CALL-1, 7, 18; PIPE-42, 57, 59; PLUG-3 | `sdk-core` |
| 10 | `feat(core): carry context across threads through propagators` (60) | `ContextPropagator`, `Restorer`, `ContextScope`, `CapturedContext` (SD-47), the MDC propagator (SD-48); the no-SLF4J `Test` task (§6.7) | `PropagationTest`; plants "Context save and restore", "An empty capture installs an empty context", "Propagator restore order", "MDC only when SLF4J loads" | CALL-10, 11; OBS-24; ASYNC-8, 11 | `sdk-core` |
| 11 | `feat(core): add the event API and raise the call events` (55) | `EventDefinition`, `EventSink`, `CoreEvents` with every payload and `CallPhase` (SD-70, §6.9), `emitIfObserved`, `Call.isObserved`/`emit`, `eventSink`; the runtime's call, attempt, deadline and cancel events, fast path 2's included | `EventsTest` (the rows reachable without slots), `EmitTest`, the dispatch test's event rows; plants "Unobserved event allocates no payload", "A sink receives only what it observes", "Fast path 2 shares the engine's call lifecycle", "Event headers default-deny", "An event's URL-valued header passes `redactUrlValue`" | EVT-1, 3, 6, 7, 14; PIPE-41, 58 | `sdk-core` |
| 12 | `feat(core): install plugins with requires, ordering and checks` (62) | `HttpPlugin`, `install`/`remove` entries, the install scope (SD-35), reserved ids (SD-36), `requires` order and `requiresSdk` (SD-38, SD-39), `build()`'s problem list, `describe()` whole, `propagate`; the deferred-features issue cited in `HttpPlugin`'s KDoc (§1.4) | `BuildValidationTest`, `InstallScopeTest`, `DescribeTest`, `OrderResolverTest`'s SD-38 inputs, the Java plugin test; plants "`install()` order", "`requiresSdk` by SemVer precedence" | PLUG-1, 5, 7…9, 13…15, 17; PIPE-49; XCUT-11 | `sdk-core` |
| 13 | `feat(core): strip registered secrets bound for untrusted origins` (64) | `Origin`, `SecretCheck` (SD-40, SD-41), `trustOrigin`, `secretHeader`, `secretQueryParameter`, `SecretStripped`; the call's trust root and nested trust (SD-45); fast paths standing down (SD-18); `RedactedToStringTest` with its tree check (SD-75) | `OriginTest`, `SecretCheckTest`, `UrlCorpusTest`'s (a) rows, the §10.5 cells needing no plugin (hook-added secrets, userinfo, caller-set headers, a CALL interceptor proceeding to B, an ATTEMPT hook rewriting to B, lookalike hosts, plugin widening trust), all on `FakeHttpTransport` recording each request, since no transport implements `HttpTransport` before S5 commit 2 (J3 reruns them on the wire); reproductions at base (M13, quoted as §1.3 says); plants "Lookalike hosts have no origin", "No origin for an authority outside RFC 3986" (`OriginTest`, `UrlCorpusTest`), "Secret query names matched decoded and case-insensitively", "Install scope", "Nested trust", "Origin normalisation" | TRUST-1, 2, 4, 6, 10 | `sdk-core` |
| 14 | `feat(core): add forks, side requests and the side pipeline` (58) | `call.fork` (SD-51), `call.send`, `call.sideSender` and the side pipeline built on first use with the secret check and rule (1) of SD-52; the binding of a call to its parent (the parent's deadlines, SD-21; the registration its cancel cascades through, SD-27), for `call.send` and for a nested pipeline's call under `asTransport()`, with the outer-attempt hook `asTransport()` registers for the response that call returns (SD-45) | `ForkTest`, `SidePipelineTest`'s trust and bound-deadline rows, `CallStateInterleavingTest`'s fork row with its §10.9 plants, over §10.9's two fork scenarios, its two over more than one call (an entry into a second call's region; a call bound two levels down, its region end and then its driver's wake) and its ordered nested-pipeline test, with the deadline row's bound-call plants (the cascade's and refused registration's, which `SidePipelineTest`'s parent-deadline rows fail, the region end's, the driver's and the parent-only walk's) and the prior-flag row's `lock()` for that entry; plants "Side calls inherit the parent's trust", "Fork and bound side-call registrations checked under the table lock", "Claim before parking", "A bound call takes its parent's deadlines" | CALL-3, 12, 14; PIPE-61 | `sdk-core` |
| 15 | `test(benchmarks): measure the base scenarios on the new engine` (62) | `bare`, `empty`, `oneHook`, `timeout`, `async` ported to the new API, each legacy form deleted in this commit (SD-5); the new fake (`checkBeforeSend`, one `remaining()`, one pre-built `onAbort` hook); the five `gate` lines unchanged | the gate; plants "Fast path 1", "`onAbort` storage and the abort handle cost no object", "The fake transport allocates nothing" (new fake) | PIPE-55; PLUG-10 | none |

**Verify.** Commits 1, 9, 10 and 14 change `sdk-core`'s build script: `./gradlew build`; the rest: the commit gate's
module form, with `verifyAllocations` (they touch `sdk-core/src/main` or, commit 15, `sdk-benchmarks`). After commit
9, and after commits 10 and 14, which widen its filter, `testOnJdk21` is checked as §2.4 says, and after commits 9
and 14 `interleavingTest`'s run as §2.4 counts one (its XML and the update grep) and its time. **Exit**, before S5 or
any S6 part starts:

- `verifyAllocations` passes on the five ported scenarios: each within its baseline plus the margin, `empty` within
  `bare` + 1 B in the same run, `bare` within 1 B. The design's budget prototype measured `oneHook` at 184 B against
  its 208 B limit with a sync driver able to park (SD-6, M23); a value the gate passes is still read by class below,
  since a passing sum can hide an unbudgeted object.
- `./gradlew :sdk-benchmarks:allocationHistogram -Pscenario=<id>` for `oneHook` and `async` sums to within 1 B of
  the gate's value for that scenario (else it measured another call) and names no class outside §6.2.3's table, or
  the review names each one (§6.2.3's last paragraph). If the gate fails, SD-9 runs here, inside S4
  (§4, second stop rule), and S5 waits.
- The latency runs (SD-6's `java -jar` run of the JMH jar) at S1's head and S4's head, each with JMH's error
  intervals, are in the Test plan with the gate's values and the class counts: these are #526's numbers (SD-3; posted
  after merge, §6).
- Every reproduction of an issue S4 closes (#230, #313, #515, #291) and of the leaks it fixes (M13, M19; quoted as
  §1.3 says) shows the defect at `a204323` and not at the head; the S4 review has ended.

### S5 — Transports

**Goal.** SD-1 row S5 (SD-29–SD-34, SD-103–SD-105); #529, #394, #401, #243, #397, #221, #390, #392, #455 (part), #458.
**Entry.** S4's review ended; SD-31 before commit 4. Built on the pull request branch, sequentially, while S6's parts
are built on theirs. The transports implement `HttpTransport` beside the old `HttpClient` and `AsyncHttpClient` until S9
(SD-103), each overriding `execute(Request)` once to call `execute(request, Call.NONE)`; OkHttp's hand-written async
path, the JDK transport's options overloads and their 19 async tests stay until S9 deletes `AsyncHttpClient` (decided
here: SD-30 names the deletion, SD-103 its timing). `HttpTransportContract` rows land with the commit that makes every
transport subclassing it at that point pass them (decided here, so each commit stays green).

| # | Subject (chars) | What it touches | Tests first; plants | Spec rows | Dumps |
|---|---|---|---|---|---|
| 1 | `refactor: write the transport header and proxy rules once` (57) | `internal.OutboundHeaderPolicy`, `internal.ResponseAssembly` (with its attach of a transport's abort hook to a response on `Call.NONE`, which commits 2 and 3 call), `ProxyOptions.toProxySelector()` (SD-105), both transports switched to them, their private copies and `NonProxyHostSelector`s deleted | `OutboundHeaderPolicyTest` replacing the two byte-identical tests (dispositions in its header); the `toProxySelector()` test (SD-105) | — | `sdk-core` (`toProxySelector`) |
| 2 | `feat!: implement HttpTransport on OkHttp with its contract` (58) | module `sdk-plugin-testing` (SD-76, SD-77: Java 8, unpublished, `apiValidation.ignoredProjects`, the Kover plugin applied in its script beside a root `kover(project(…))` line (the line alone is ignored: §2.4), `include`, all in this commit; the JUnit platform catalog entries); `HttpTransportContract` (§6.15's surface) with the rows OkHttp passes here; `OkHttpTransport.execute(request, call)` with the header watchdog (SD-30), which the old `execute(Request)` now runs through with `Call.NONE`, so a failure on an interrupted thread surfaces as `InterruptedIOException` whatever its type, where a `ClosedByInterruptException` or a `SocketTimeoutException` surfaced as a retryable `NetworkException` and the `InterruptedException` OkHttp's connect throws escaped as itself, the flag cleared (#297; SD-30, §1.4's issue it closes; design §8.3; the `!`, `behaviour-break-needs-bang`), while a response arriving after the interrupt still reaches that direct caller, the pipeline alone checking for it (SD-33); its contract subclass | §10.3's rows but the BYO, dropped-connection, proxy, read-timeout and JDK-only ones (commits 3–5), the Redirect row (J3) and the two SSE rows (E1); plants "OkHttp watchdog exits at headers", §10.3's "arm the `AsyncTimeout` with `remaining()` unrounded", "A watchdog that fired after `execute()` returned fails the attempt", "An interrupt seen when a blocking `execute` returns aborts the call" (its stage plant), "Flags before classification", "OkHttp's connect `InterruptedException` is classified", "Deadline before send", "Deadline named by the bound that fired" (contract row), "Interrupt flag before retryability" (the `FileRequestBody` row), "Nothing aborts after delivery", "A transport's `canSend` answers what its `execute` refuses" (its OkHttp plant) | — | `sdk-transport-okhttp` (the kit is ignored) |
| 3 | `feat!: implement HttpTransport on the JDK client over sendAsync` (63) | SD-32: both members over `sendAsync`, the bridge taking `call` (#401, #394), the JDK ≥ 16 native cancel and the late-response close (#243), the delivered body's abort handle, the URL adaptation of SD-29 (M16), `internal/TransportFailures.kt` deleted (its test's rows move to core's, dispositions in its header), #397's three KDoc corrections; its contract subclass; `testOnJdk21` filtered to that subclass (§10.3) | the contract's rows shared by both, the JDK 11 late-response row and the M18 pins in the subclass; plants "JDK ≥ 16 cancels natively", "The JDK `execute` classifies its `get()`'s `CancellationException`" (`testOnJdk21`, a kill rate), "On JDK 11 the late response is reached and closed" (both plants), "A transport failure quotes no URL", "`UrlRedactor` returns OBS-15's sentinel…" (§10.3's no-authority row), "Deadline before send, through both transport members" (its `executeAsync` plant), "`ProxyOptions.toProxySelector()` bypass reaches both transports", "A transport's `canSend` answers what its `execute` refuses" (its JDK plants) | SEAM-2, 11, 12, 13, 16; TRANSPORT-3…5, 7, 9, 12, 20, 21, 23; ASYNC-1, 17, 22; new TRANSPORT-31…34, 36, 38 | `sdk-transport-jdkhttp` |
| 4 | `feat!: stop BYO clients following redirects or retrying` (55) | SD-31 on both transports: builders lose `followRedirects`; OkHttp's derived BYO client; the `proxyAuthenticator` gate and the network interceptor that removes `Proxy-Authorization` from a request written inside a tunnel (managed and BYO; M17's two leaks); the JDK `create(client)` check, and a null response body read as an empty one (M18's `CONNECT` 407, §1.4's issue it closes); the `create` KDocs, the JDK's citing §1.4's open M18 issue | the contract's BYO, dropped-connection and proxy rows (in-tunnel 407, plain-proxy 407, caller-set `Proxy-Authorization`, `CONNECT` 407); reproductions at base (M17's two, quoted as §1.3 says; the `CONNECT` 407 issue); plants "OkHttp BYO origin authenticator off", "OkHttp proxy credentials answer only the proxy", "A proxy forwarding without a tunnel is still answered", "`Proxy-Authorization` crosses no tunnel to an origin", "A null JDK response body is an empty one", "OkHttp BYO retries off" | TRANSPORT-1, 30; new TRANSPORT-35 | both transports' |
| 5 | `feat!: bound the JDK transport's body reads by a timeout` (56) | SD-104: `Builder.readTimeout`, `create`'s appended parameter, `IdleTimeoutInputStream`, the per-transport watchdog executor | the contract's three read-timeout rows (both transports); the watchdog's thread, context-loader and after-`close()` tests; the `IdleTimeoutInputStream` interleavings (SD-104's *Test*); plants "JDK body read timeout", "The watchdog's task claims its read's deadline", "The watchdog's thread ends when idle", "The watchdog's thread holds the transport's class loader", "The read watchdog re-arms", "A read its buffer can serve arms nothing" | SEAM-14; new TRANSPORT-37 | `sdk-transport-jdkhttp` |

**Verify.** Commits 2 and 3 change build files: `./gradlew build`; the others: the module form. After commit 3,
`testOnJdk21` is checked as §2.4 says; the JDK transport's new lines are held to detekt as §2.4 says. **Exit.** The
contract passes on each transport's `test` task (OkHttp's module on its JDK 8 toolchain, the JDK transport on 11) and
in `sdk-transport-jdkhttp`'s `testOnJdk21`; every row has the plant its §10.6 line names; the reproductions of #221,
#243, the `CONNECT` 407 and connect-interrupt issues (§1.4), M16's leak and M17's two (quoted as §1.3 says) show the
defect at base and not at the head; S5's review has ended.

### S6 — Built-ins

**Goal.** SD-1 row S6; #534–#538 and their folds (§3.5), #448, #460, #463 (part). **Entry.** S4's review ended; SD-58
before the Logging part's L1 (§1.1). Parts are cut from S4's head and built in parallel with S5; the join waits for
S5's review.

| Part (branch) | Commits (subject, chars) | Builds | Tests first; plants | Spec rows |
|---|---|---|---|---|
| Redirect (`part/s6-redirect`) | R1 `feat(core): add the Redirect plugin` (35) | SD-59, SD-42, SD-46; `Redirect`, `RedirectContext`, `RedirectPredicate`, its stage | `RedirectTest` (§6.8), `UrlCorpusTest`'s spellings resolved by the function R1 writes (design §10.5), dispositions of `RedirectStepTest` in its header; reproductions at base (the raw `Location` record, quoted as §1.3 says); plants "Redirect hop from its own input" (the ATTEMPT-hook query row), "A relative `Location` resolves against Redirect's own input", "A relative `Location` resolves by RFC 3986 where `URL(base, ref)` follows RFC 2396" (its first and third plants), "A target `java.net.URI` or `URL(base, ref)` refuses, with an empty host or a port out of range, or that the transport refuses, is unresolvable" (its first, third, fourth, fifth, sixth, eighth and ninth plants), "Redirect logs an unresolvable `Location` redacted", "Only `http`/`https` redirect targets" | REDIR-5, 8, 9, 16…18, 20…22, 28; new REDIR-30, 31; PIPE-14; TRUST-7 |
| Retry (`part/s6-retry`) | T1 `feat(core): add the Retry plugin and one Retry-After parser` (59) | SD-54, SD-55 but its give-up at a bound call's parent's attempt deadline (J2); `Retry`, `RetryContext`, `RetryPredicate`, `RetryDelay`, `ServerOverrideRetryPredicate` in `plugins`, the internal `RetryAfter` and `MAX_PACING_DELAY`, ported from `pipeline.step.retry`, which stays untouched until S9 deletes it, so the head holds one copy (decided here); the KDoc cites §1.4's RETRY-5 issue | `RetryTest`, `RetryAfterTest`, dispositions of the retry tests in their headers; plants "Retry-safety" (three arms), "Close before backoff", "Retry judges waits by the call deadline" (its first plant), "`maxWait` gives up", "`Retry-After` single exit clamp", "Interrupt flag before retryability" (`RetryTest`) | HTTP-9; RETRY-1, 2, 4…7, 12, 15, 20…26, 30, 34…36, 38…42, 44, 45; new RETRY-47…49; CALL-4, 6; XCUT-1, 3, 5…7, 10; BODY-5 |
| Auth (`part/s6-auth`) | A1 `feat(core): add the Auth plugin with key and Basic authenticators` (65); A2 `feat(core): add the bearer authenticator and its token cache` (60) | SD-43, SD-56, SD-57; `Auth`, `Authenticator`, `ApiKeyAuthenticator`, `HttpBasicAuthenticator` (A1); `TokenCredential`, `TokenRequest`, `HttpBearerAuthenticator` and its cache (A2) | `AuthTest` (§6.8); plants "Auth order is registration order", "The check judges its own input's origin", "Auth judges trust through SD-40's one function" (A1); "Single-flight token fetch", "An inline fetch is bound to the caller running it", "A detached fetch outlives its starter while a caller waits", "The bearer cache reads the call's pipeline clock" (A2) | A1: AUTH-1…7, 26, 28…33; new AUTH-39, 40. A2: AUTH-8, 9, 11, 34…37; new AUTH-41…45; CALL-15; XCUT-12, 14 |
| Logging (`part/s6-logging`) | L1 `feat(core): add the Logging plugin with per-call levels and spans` (65); L2 `feat: record response bodies for logging as they are read` (57; it moves tests out of `sdk-io-okio3`) | SD-62, SD-64, `plugins.HttpLogLevel`, `Logging.LEVEL`, the call span through S4's field (L1); SD-63, `ObservedResponseBody` reading through S4's internal read function (SD-107), `LoggableRequestBody` internal (L2), so the eight `LoggableRequestBody` tests of `sdk-io-okio3`'s `OkioIoProviderTest`, which construct it from another module, move to `sdk-core`'s `LoggableRequestBodyTest`, their dispositions in its header (`git grep -c 'LoggableRequestBody(' a204323 -- sdk-io-okio3/src/test` → 8, one construction per test) | `LoggingTest`, `ObservedResponseBodyTest`; plants "Chain attribute only lowers the level", "A secret is never logged verbatim", "Logging at NONE keeps its stage for a per-call level", "Logs and events compare secret query names as the check does" (L1); "Responses logged as read", "The body line is logged once", "Zero read is a violation" on the observer (L2) | L1: OBS-17, 18; new OBS-46; TRUST-5. L2: BODY-17, 24, 26, 27, 29, 34; OBS-36, 37, 39, 42; new BODY-41 |
| Small four (`part/s6-small`) | F1 `feat(core): add the Idempotency and UserAgent plugins` (53); F2 `feat(core): add the SetDate and ThrowOnHttpError plugins` (56) | SD-65, SD-66 (F1); SD-67, SD-68 without #339's deletions, which S9 makes (F2; §8) | the four ports of §6.8 but their rows needing Retry (J3) | F1: moved RECOV-33. F2: BODY-31 |

Shared facts (SD-4 for S6):

| Fact | Owner | The others |
|---|---|---|
| The members S4's provisions list | S4, on the base | call them; a missing one stops the part (§3.3) |
| `sdk-core/api/sdk-core.api` | each part its own lines | the join regenerates the file (§3.3) |
| `docs/product-spec.md` | each part its own rows above; several parts amend rows of one section (§6, §7, §8, §10.2, §19) | the join takes each ID's line from its owner and keeps a line only one side adds, in ID order, in the body and in Appendix B, C and D (§3.3) |
| `RedactedToStringTest`'s class list (SD-75) | each part adds its own classes, one line each | the join keeps both sides' lines |
| The built-in plugin classes SD-36's reserved-id check accepts (S4 commit 12 starts the set empty, since no built-in exists yet; a `dexpace.` id outside it fails `build()`) | each part adds its own plugin classes, one line each | the join keeps both sides' lines; S7 commit 1 adds `Monitor` |
| Default installs, the side pipeline's composition, cross-slot tests | the join commits | none in a part |

Join, on the pull request branch after S5's review, merging Redirect, Retry, Auth, Logging, then the small four (§3.3),
then:

| # | Subject (chars) | What it touches | Tests first; plants | Spec rows | Dumps |
|---|---|---|---|---|---|
| J1 | `feat!: install Redirect and Retry in every new pipeline` (55; no scope: it edits the `oneHook` benchmark) | `HttpPipeline.builder` installs both (SD-13); `describe()` flags an `Idempotency` header that differs from Retry's (SD-54); the `oneHook` benchmark removes both defaults so it stays "empty + one hook", and so does each test written before J1 over `HttpPipeline.builder(t)` whose script answers a 3xx or a retryable outcome, unless the row is about the defaults: its input and asserted outcome are unchanged, `remove(Redirect.ID)`/`remove(Retry.ID)` its only edit (decided here; the tests the gate fails at J1 are the list) | `DescribeTest`'s golden texts; `EngineTest`'s shape row (design §10.8: PIPE-46, AUTH-27, REDIR-24); `verifyAllocations` | AUTH-27; REDIR-24; new PIPE-46, 47, 50 | `sdk-core` |
| J2 | `feat(core): compose the side pipeline from the built-in plugins` (63) | SD-52 (2) and (3); SD-55's give-up at a bound call's parent's attempt deadline, whose row needs the side pipeline's Retry | `SidePipelineTest`'s Logging cap, 307, retry (RETRY-13) and SD-21 bound-call rows; `RetryTest`'s bound-call row; plants "Side Logging cap", "The side Redirect re-sends no body to an untrusted origin", "Retry judges waits by the call deadline" (its second plant) | RETRY-13; new CALL-13, RETRY-46 | none |
| J3 | `test: run the engine and security suites across the slots` (57; no scope: it adds a contract row) | `EngineTest`'s slot columns (§6.2), §10.5's suite whole but the paginator cells (S8), in `sdk-core`'s tests against `mockwebserver3` A and B through OkHttp's `HttpTransport` (S5 commit 2), so `sdk-core/build.gradle.kts` gains `testImplementation(project(":sdk-transport-okhttp"))` and `libs.okhttp.mockwebserver.junit5` (at `a204323` a `sdk-core` test so built reached a `MockWebServer` through `OkHttpTransport`; S8's paginator cells and `\` row reuse them), §10.5's named rows for #228, #244, #246, and `RetryTest`'s #238 row (Auth + Idempotency across a retry); `EventsTest`'s slot rows; the parts' rows that need another part's plugin (the Idempotency, ThrowOnHttpError and Logging rows over a retried call, Auth's downgrade hop, Redirect's re-stamp) and REDIR-14's row on both reference transports, as a row of `HttpTransportContract` over a default pipeline, which each transport's subclass runs (`sdk-core`'s tests cannot reach the Java 11 transport, J4) | plants "Secret check strips untrusted", "Trust before HTTPS", "Rejected resumption cancels the call first", "`attempt` restarts per hop", "Deadline named by the bound that fired" (SD-21's replay input), "ThrowOnHttpError sees the final response", "Idempotency key once per call", "An interrupt seen when a blocking `execute` returns aborts the call" (its fourth plant at a sync backoff's region, `EngineTest`'s in-backoff row); reproductions at base for every issue S6 closes (§3.5) | BODY-4; PIPE-37; REDIR-14; XCUT-2, 16, 17, 19; moved RECOV-32; new BODY-38; CALL-5, 17; EVT-4, 5; OBS-44; PIPE-52, 54; PLUG-2, 16; TRUST-3, 8 (its side-call sentence waits on SD-52) | none |
| J4 | `test(transport-jdkhttp): show an async call holds no thread` (59) | §10.4's test (it needs S5's JDK transport and S6's Retry), in `sdk-transport-jdkhttp`'s tests: `sdk-core`'s cannot depend on that Java 11 module (with `testImplementation(project(":sdk-transport-jdkhttp"))` in `sdk-core` at `a204323`, `:sdk-core:compileTestKotlin` fails: "only compatible with JVM runtime version 11 or newer") | its two plants | new CALL-9; NFR-19 | none |
| J5 | `test(benchmarks): measure the plugin scenarios on the new engine` (64) | `redirectRetry`, `standard` (gaining `sameRun:redirectRetry`), `apiKey`, `logHeaders` ported, `transportDone` (`sameRun:redirectRetry`) and `eventPath` (`reference`) added (SD-5); the legacy fake deleted, its last scenario gone | the gate; `allocationHistogram` for `redirectRetry`, read by class (REDIR-29, RETRY-50); plants "Logging at NONE is skipped without a frame", "A completed transport stage returns at once" | new OBS-45; REDIR-29; RETRY-50 | none |

**Exit.** The gate passes: each ported scenario within its baseline plus the margin, `standard` and `transportDone`
within `redirectRetry` + 1 B in the same run; `allocationHistogram` for `redirectRetry` names no class outside
§6.2.3's table, or the review names each; SD-9 runs here if the gate fails. The S6 review has ended over
`git diff <S5's last commit>..<J5>`.

### S7 — Event consumers

**Goal.** SD-1 row S7; #544, #545, #365, #366, #468, #264, #376. **Entry.** S6's review ended; SD-69 before commit 2
(and its EVT-13 before commit 5), SD-58 before commit 3 (and before S6's L1).

| # | Subject (chars) | What it touches | Tests first; plants | Spec rows | Dumps |
|---|---|---|---|---|---|
| 1 | `feat(core): add the Monitor plugin` (34) | `Monitor`, `EventHandler`, `Subscription` (SD-71, SD-72); the KDoc cites the deferred-features issue | `MonitorTest`; plant "`Monitor` re-entrancy" | OBS-20; XCUT-20; new EVT-8…12 | `sdk-core` |
| 2 | `refactor(core)!: remove the metrics SPI from the core` (53) | `instrumentation.metrics`, `HttpInstrumentationOptions.meter`, the metric code of the legacy `InstrumentationEmitter` and its tests' metric rows (SD-69; dispositions in the commit body) | `LoggingTest` emits no metric; the dump lists no metrics type | OBS-31, 34; deleted OBS-33 | `sdk-core` |
| 3 | `refactor(core)!: delete the unused HTTP tracer family` (53) | `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer`, `NoopHttpTracerFactory`, `InstrumentationContext.httpTracerFactory` and its no-op override (SD-58); `HttpTracerTest` and `InstrumentationContextTracerTest`, whose every test exercises that family (`git grep -lE 'httpTracerFactory\|HttpTracer' a204323 -- sdk-core/src/test` lists these two), deleted here with their disposition lists, not with `InstrumentationContext` in S9, since neither compiles once the family is gone | the dump lists none | OBS-30; deleted OBS-28, 29 | `sdk-core` |
| 4 | `feat(core)!: expose span ids as strings Java can implement` (58) | `Span.traceId`/`spanId` replacing `Span.context`, `NoopSpan`, `makeCurrentWithLoggingContext` gated on the ids (SD-102); `Tracer.startSpan(name)` as an interface default, the companion helper `Tracer.startSpan(tracer, name)` deleted and `startSpan$default` gone (SD-75, #366; design §7.1). `InstrumentationContext`, the trace value classes and `TraceIdType` stay until S9: `http.context`'s types carry an `InstrumentationContext` until S9 deletes them (`git grep -l InstrumentationContext a204323 -- 'sdk-core/src/main/**'` lists the four context files; §8) | the Java `Tracer`/`Span` implementer and its `javap` check (SD-102) | OBS-25 | `sdk-core` |
| 5 | `build(instrumentation-otel): add an OpenTelemetry tracer bridge` (63) | module `sdk-instrumentation-otel` (SD-102: Java 8, unpublished, `include`, `ignoredProjects`, the Kover plugin with its root `kover` line, catalog entries, one commit) | `OpenTelemetryTracingTest` (SD-102's *Test*, the #262 plant included); `MonitorRecipeTest` (design §6.9: SD-69's metrics recipe, compiled verbatim as S10 commit 4 prints it in `README.md`; #545, #263) | OBS-23, 26, 32; new EVT-13 | none |
| 6 | `test(benchmarks): gate an idle Monitor on the event scenarios` (61) | `monitorIdle` (`sameRun:redirectRetry`) and `eventPathMonitorIdle` (`sameRun:eventPath`) added (SD-5) | the gate; plant "An idle `Monitor` costs nothing" | new EVT-2; PIPE-56 | none |

**Exit.** The gate passes, the two pairs within 1 B; S7's review has ended.

### S8 — Consumers

**Goal.** SD-1 row S8; #539–#541, #547 (built), #549 and their folds (§3.5), #442, #459 (part). **Entry.** S7's
review ended;
SD-80 and SD-82 before the adapters part's commits D1 and D2.

S8a, on the pull request branch first:

| # | Subject (chars) | What it touches | Tests first; plants | Spec rows | Dumps |
|---|---|---|---|---|---|
| K1 | `feat(plugin-testing): add the plugin contract and its harness` (61) | `HttpPluginContract`, `PluginHarness`, `Route` (§6.15), the known-bad sample plugins tagged and run through `EngineTestKit`, the `LauncherSessionListener`, the kit's `testOnJdk21` (SD-76, SD-78) | the kit's self-tests; plant "The plugin contract can fail" (each sample fails exactly its case) | — | none |
| K2 | `test(plugin-testing): run the contract on every built-in plugin` (63) | one subclass per built-in plugin, `Monitor` included (§10.2) | the contract on blocking, pool, direct and virtual-thread routes | new NFR-20; PLUG-11 | none |

Parts, cut from K2:

| Part (branch) | Commits (subject, chars) | Builds | Tests first; plants | Spec rows |
|---|---|---|---|---|
| Paginators (`part/s8-paginators`) | P1 `feat(core)!: send paginator pages through a Sender` (50) | SD-84, SD-44; PAGE-19's link resolved by the internal function R1 writes for a relative `Location` (SD-59) | the paginator ports (§6.10); §10.5's paginator cells and the `\` row on the JDK 8 task; reproductions at base (#268, #237; M15, quoted as §1.3 says); plants "Paginator anchor", "Paginator drops the built-in secret headers itself", "The paginator strips userinfo and judges origins through SD-40's and SD-41's functions", "Fast paths stand down under an anchor", "No origin for an authority outside RFC 3986" (the §10.5 lambda-`Sender` row's `é@` link), "`collectAllAsync` cancel reaches the walk", "A relative `Location` resolves by RFC 3986 where `URL(base, ref)` follows RFC 2396" (its second plant, the paginator's dot-segment row), "A target `java.net.URI` or `URL(base, ref)` refuses, with an empty host or a port out of range, or that the transport refuses, is unresolvable" (its second plant, its third, fourth and fifth on the paginator's `<http://h:x/p2>`, `<///h/p>` and port rows, and its seventh) | PAGE-19, 23, 25, 28, 29, 33, 36; new PAGE-37; TRUST-9 |
| SSE (`part/s8-sse`) | E1 `feat: parse server-sent events from pushed chunks` (49) | SD-83, the reader on the push parser, its chunk read through S4's internal read function (SD-107), the close handshake of #260; the two SSE rows added to `HttpTransportContract` (decided here: this part owns those two rows) | §6.11's rows; the contract's close-mid-read and stalled-close rows on both transports; plants "Push parser dispatches on CR", "SSE close from another thread leaves the buffer to its reader", "A delivered JDK body's abort handle closes the body stream", "A response a reference transport returns on `Call.NONE` carries its abort hook" | SSE-2, 12, 14, 16, 31; new SSE-42 |
| Adapters (`part/s8-adapters`) | D1 `feat(async-coroutines)!: rebuild the adapter on Sender.sendAsync` (64); D2 `feat(async-reactor)!: rebuild the adapter on Sender.sendAsync` (61); D3 `feat(async-netty)!: rebuild the adapter on Sender.sendAsync` (59); D4 `refactor!: delete the virtual-threads adapter module` (52) | SD-79–SD-82 (D1–D3, each suite subclassing `HttpPluginContract` on its route; MDC reaches the call through the pipeline's MDC propagator, SD-48, not `MdcSnapshot`, which Reactor's and Netty's main code call at `a204323` and S9 commit 11 makes internal, SD-49); SD-85 with its `include`, `kover` line, dump and the CI workflow's comment, and the comments naming the module in the two transports' and the shrink test's build scripts (D4; design §7.3's second command, run on `'*.kts' '*.yml'`, prints those three, the `include` and the `kover` line at `a204323`, and nothing after D4) | each adapter's rows (§6.12); plants "Coroutine cancel aborts the call", "A response the coroutine will not receive is closed" (D1); "A response the `Mono` discards is closed", "One call per Reactor subscription", "Event-loop executors rejected" (D2, D3) | D1: none (each row it reaches names another adapter). D2: ASYNC-10, 21; SSE-39; new ASYNC-26. D3: ASYNC-6, 19; SEAM-18, 24, 30; new ASYNC-23…25; CALL-16; deleted ASYNC-7. D4: SEAM-17; deleted ASYNC-12, 15, 16; SEAM-25 |
| Consumers (`part/s8-consumers`) | C1 `feat(example): show plugins, derived pipelines and call options` (63); C2 `test(shrink-test): exercise a third-party plugin under R8` (57) | SD-86 (C1); SD-87, `ShrinkSurvivalApp`'s `HttpClient.execute` moved to `HttpTransport`, and the shrink test's contract subclass on JDK 11 (C2) | `./gradlew :sdk-example:run`; `r8Run`; plant "A plugin-SPI keep rule" (a rule is added only if its deletion fails `r8Run`, in `sdk-core.pro` by a commit of its own, `fix(core): keep the plugin SPI through R8` (41), so C2 stays a `shrink-test` test commit: before C2 where `r8Run` runs on the build machine, else after the join as §1.5 says) | C2: NFR-8 |

Shared facts: `settings.gradle.kts` and the root build (D4 alone in S8); `sdk-shrink-test/build.gradle.kts` (C2,
but its detekt comment, which D4 rewrites); `HttpTransportContract` (S8a; the SSE part's two rows); `sdk-core.api`
(the paginators part); `docs/product-spec.md` (each part its rows); `RedactedToStringTest` (as in S6). Join in the
order paginators, SSE, adapters, consumers (§3.3). **Exit.** `r8Run` passes where §1.5 allows, `:sdk-example:run`
exits 0, every adapter and the shrink test pass the plugin contract, the kit's `testOnJdk21` passes, S8's review has
ended.

### S9 — Delete

**Goal.** SD-1 row S9; #542, #472, #374, #467, #346, #347, #353, #420, #476, #479, #453 (part), #339 (moved here,
§8). **Entry.** S8's review ended; SD-60 before commit 7, SD-98 before commit 10. Dependents are deleted before what
they depend on, so each commit compiles; each deleted test file without a successor has its disposition list in the
commit body, and `LC_ALL=C comm -23` of each deleted file's test names against its list prints nothing (§10.1). Each
commit also rewrites the comments and KDoc links of surviving files that name what it deletes, so the exit's sweep
holds commit by commit: at `a204323` design §7.3's first command finds such lines in surviving files no row below
otherwise touches (`HttpHeaderName.kt`, `Method.kt`, `Retryable.kt`, `Tracer.kt`, `NoopTracer.kt`, and `Futures.kt`
and `SdkInfo.kt`, which S2 moves to `internal`), and its `.pro` hits beside the rule commit 5 deletes are the
transports' rule comments, which commit 5 rewrites (§7.1).

| # | Subject (chars) | What it deletes or changes | Spec rows |
|---|---|---|---|
| 1 | `refactor!: delete the legacy step pipeline` (42) | `http.pipeline.legacy[.steps]`, sync and async, `CrossOriginRedirectMarker`, the legacy `HttpLogLevel` and `ServerOverrideRetryPredicate`, `LoggableResponseBody` (SD-63), their tests, the eleven of `sdk-io-okio3`'s `OkioIoProviderTest` that construct `LoggableResponseBody` among them (`git grep -c 'LoggableResponseBody(' a204323 -- sdk-io-okio3/src/test`; their *row*s in `ObservedResponseBody`'s test, §10.1); the skills' code spans naming a deleted file (§2.2) | REDIR-11, 25; RETRY-31…33; BODY-22, 23, 28; AUTH-38; PIPE-1…9, 11…13, 15…36, 38…40 (all deleted) |
| 2 | `refactor(core)!: delete the recovery layer` (42) | `pipeline`, `pipeline.step`, `pipeline.step.retry` and tests (`IdempotencyKeyStep` and `ClientIdentityStep` with them) | deleted RECOV-1…31, 34; RETRY-14, 27, 28, 37; OBS-43 |
| 3 | `refactor(core)!: decide error status with Status alone` (54) | #339: `HttpExceptionFactory`'s `SC_*` ints and `isErrorStatus`, whose last other caller commit 2 deleted (SD-68) | — |
| 4 | `refactor(core)!: delete the context chain and the trace value types` (67) | `http.context`, `OperationParams.toRequestContext` (SD-88), `InstrumentationContext`, `NoopInstrumentationContext`, `TraceId`, `SpanId`, `TraceFlags`, `TraceState`, `TraceIdType` (SD-102; §8); `LeakDetector.kt`'s `CTX-19` citation (design §7.3's hand sweep) | SEAM-28; deleted CTX-1…20, OBS-27 |
| 5 | `refactor!: delete AsyncHttpClient and the old transport SPI` (59) | `AsyncHttpClient`, the old `HttpClient`, both transports' old supertypes, OkHttp's async path (SD-30), the JDK options overloads, `interruptibleFuture` (SD-14), `FakeHttpClient`, the 19 async-path tests (dispositions, §10.1), `sdk-core.pro`'s `AsyncHttpClient` and `HttpClient` rules (SD-87); the surviving tests' `HttpClient { … }` literals move to `HttpTransport`, so `git grep -nwE 'HttpClient \{' -- '*.kt'` prints nothing after it (`-w`: without it the pattern also matches `OkHttpClient {`) | deleted TRANSPORT-8, ASYNC-14 |
| 6 | `refactor(core)!: delete the credential types authenticators replace` (67) | SD-61 | — |
| 7 | `refactor(core)!: delete the auth descriptor ladder` (50) | SD-60 | — |
| 8 | `refactor(core)!: remove RequestOptions.tags` (43) | SD-16, SD-11; the KDoc sentence commit 4 of S4 added | — |
| 9 | `refactor(core)!: delete the unprefixed configuration keys` (57) | `MAX_RETRY_ATTEMPTS`, `LOG_LEVEL` (SD-98) | CFG-14 |
| 10 | `refactor!: delete the process-wide configuration slot` (53) | the slot; `LeakDetector` and `ProxyOptions.fromEnvironment()` read `Configuration.builder().build()`; the tests §10.1 changes (SD-98), both transports' `proxyFromEnvironment*` tests among them, so no scope | CFG-28, 37; OBS-41; deleted CFG-13 |
| 11 | `refactor(core)!: make MdcSnapshot internal with save and restore` (64) | SD-49, #374 | ASYNC-9 |
| 12 | `refactor(core)!: delete FileRequestBody.toByteBuffer` (52) | SD-106, the KDoc and `docs/io.md` paragraph | deleted BODY-36 |
| 13 | `refactor(core)!: share one decode path and bound error buffering once` (69) | #346 (SD-107) | — |
| 14 | `fix(core): fail every body-read loop on a zero-byte read` (56) | #476's remaining loops (SD-107); `ZeroReadBodyLoopTest` whole; plant "Zero read is a violation" per loop | BODY-25 |
| 15 | `refactor(core): hash Request and ServerSentEvent with Objects.hash` (66) | #347 | — |
| 16 | `refactor(core): name the Digest nonce eviction for what it does` (63) | #353 | — |
| 17 | `refactor(core): use the shared helpers and delete Futures.delay` (63) | #420 item 4 | deleted CFG-18, ASYNC-18 |
| 18 | `test(core): drop the remaining short-code markers` (49) | #479 | — |

**Verify.** Every commit: the module form of the commit gate across the modules it touches (commit 5:
`./gradlew build`).
**Exit.** The code half of design §7.3's sweep is done: every command it lists, run with the pathspec `'sdk-*'` in
place of `. ':!docs/superpowers' …`, prints nothing (its `HttpTracer`/`AuthDescriptor`/metrics command without the
names of a refused SD-58, SD-60 or SD-69), and its hit-by-hit reads (`HttpClient`, and the deleted names no command
holds) find no deleted type over `'sdk-*'`; the dump diff against `main` holds design §8.2's rows and no other
removal (§5); the gate passes on every scenario (SD-9 runs "after S9" too); S9's review has ended.

### S10 — Docs

**Goal.** SD-1 row S10, SD-89–SD-91, SD-95; #548. **Entry.** S9's review ended; P2.

| # | Subject (chars) | What it touches |
|---|---|---|
| 1 | `docs: rewrite the product spec's front matter and appendices` (60) | spec ledger §1.2's prose not yet applied, the §1.3 glossary, Appendix C's count line, Appendix B's new sections' headings; then Appendix C's count line, `sed -n '/^## Appendix C/,/^## Appendix D/p' docs/product-spec.md \| grep -cE '^\| [A-Z]+-[0-9]+ \|'`, equals the count spec ledger §5 derives (a whole-file count adds Appendix D's rows) |
| 2 | `docs: rewrite the pipeline and architecture guides` (50) | `docs/pipelines.md` whole, `docs/architecture.md`'s sections (design §9.2), the verdicts design §9.3 overturns |
| 3 | `docs: update the HTTP, body-logging, I/O and codegen docs` (57) | `docs/http.md`, `docs/http-body-logging-and-concurrency.md`, `docs/io.md`, `docs/codegen/*` (the 12 lines SD-92 names) |
| 4 | `docs: rewrite the README for plugins and the new modules` (56) | `README.md` (design §9.2's list, Digest no longer advertised, the metrics recipe of SD-69, `readTimeout(Duration.ZERO)` for SSE) |
| 5 | `docs: date the historical documents to their base revision` (58) | one revision line each (SD-90) |
| 6 | `docs(skills): sweep CLAUDE.md and the skills for the new runtime` (64) | SD-91's list, design §7.3's skills part; Upkeep checks |

**Exit.** Design §7.3's sweep is done as §5 step 4 says; the skills lint passes; S10's review has ended.

---

## 4. Stop rules

1. **A decision wrong on real input.** Stop that part (the design's header;
   large-changes.md#decisions-made-before-the-build). Report the input, the observed and the expected result and the
   options to the maintainer. The answer is recorded in the design and the ledgers on `main` by a docs pull request,
   which the branch takes by merging `main`, and in the pull request body and #524's and #552's bodies at once
   (large-changes.md#changed-decision-updates-every-record); the part is then built on the new decision. Other parts
   continue unless the decision is a fact they share.
2. **A fallback trigger fires.** If `verifyAllocations` fails after S4, S6 or S7 ports a scenario, or after S9, SD-9
   runs inside that slice, before the next: `allocationHistogram` for the failing scenario attributes the excess by
   class; when the continuation classes' bytes per call exceed the excess by at least the shell frame's, commit
   `perf(core): run the engine's hot path as one state machine` (58) rewrites `runCall` and the stages as SD-9 says,
   still one implementation; otherwise each class over §6.2.3's budget is fixed where it is allocated. The numbers
   before and after go into the Test plan. The other triggers of design §11 act as its last column says: the CI
   `Build` step over 480 s on two consecutive runs, as §3.2's gate cell records it (`./gradlew build --profile`, trim
   the slowest it names, a real-clock row or each `interleavingTest` scenario's invocations down to twice the latest
   at which one of its own §10.9 plants fails, else raise `timeout-minutes` in a `ci:` commit); the poisoning test
   failing in its deterministic variant's 10 runs or its race variant's 100,000 races (stop, fix the handshake); a
   JDK 21 SSE suite idling past the read timeout (that suite sets `Duration.ZERO`, the docs say so); a pinned-thread
   trace, which fails a `testOnJdk21` task only through the kit's listener (design §10.2). The flag alone is no trigger:
   in a `Test` task on JDK 21.0.13 with `-Djdk.tracePinnedThreads=full` at `a204323`, a virtual thread sleeping inside
   `synchronized` passed, and its trace reached neither the task's output nor its JUnit XML, while a `System.out` the
   test installed itself caught `reason:MONITOR`. So no task watches for pinning before S8 K1; a trace K1's listener
   then finds in code an earlier slice wrote reopens that slice's review (design §11, "Review scale").
3. **The base moves.** Before each slice's review, `git fetch origin main` and, when `main` moved, re-run §1.6's loop
   against the last recorded base; re-check each finding it prints; merge `main` (merging-main.md#merge-main-first)
   with `./gradlew build` on the merge and the plants the merge can affect re-run; record the new base in the pull
   request body.
4. **A new issue in the family.** The §1.7 loop runs before each slice from S4 on. A new issue joins the design with a
   decision (stop rule 1's route) only when its fix changes this pull request's mechanism, which
   commits-and-prs.md#scope-settled-by-the-second-round holds from S1's second round, the pull request's second;
   otherwise it is named outside with the reason (large-changes.md#found-issue-goes-to-its-mechanism). A defect the
   build finds outside its task, a skill's flaw included (`skills: <statement>`, `CLAUDE.md`'s "Skills"), is filed by
   `CLAUDE.md`'s "Filing issues", or, when it is a credential leak, reported by §1.3's chosen channel, and named in
   the slice's review report with its number.

---

## 5. Finishing

In order, on the final head, after S10's review:

1. **Full build** with every gate: `./gradlew build` with `r8Run` (§1.5; where it cannot run, CI's run of the final
   head, named in the Test plan), the three `testOnJdk21` tasks (design §10.7) and `interleavingTest` (§2.4's checks
   of their runs: their XML, and `interleavingTest`'s update grep).
2. **Dumps against design §8.** Plant "`apiCheck` reaches" once more (design §10.6), then `./gradlew apiDump` and
   `git diff --exit-code -- '*/api/*.api'`. Read `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^-[^-]'`
   by class (api-lessons.md#lost-signature-read-by-class): every removed class and member is a row of design §8.2 or
   goes into it through stop rule 1, and every §8.2 row a confirmation kept shows among the removals (a §7.1 deletion
   no commit made shows as its absence); every added public type is one design §6 or SD-10 names, in SD-10's package.
   The `@Throws` grep of SD-93 is read the same way.
3. **Coverage per class** (design §10.7): `./gradlew koverHtmlReport koverXmlReport`; for every class the pull request
   adds or rewrites, in every module the root aggregate lists, its LINE counter from `build/reports/kover/report.xml`,
   each uncovered line reached by a test or deleted with its reason
   (tests-that-bite.md#unreachable-branch-deleted-not-covered); the list goes into the Test plan with the aggregate.
4. **Dangling references**: every command design §7.3 lists prints nothing (its `HttpTracer`/`AuthDescriptor`/metrics
   command without the names of a refused SD-58, SD-60 or SD-69), its hit-by-hit reads (`HttpClient`, and the deleted
   names that are English words or OpenTelemetry's types) find no deleted type, its hand-swept requirement ids are
   gone, and each historical document carries its revision line. No retired id is cited outside the spec and those
   documents: the skills lint reads an Appendix D row (`| PIPE-29 | … |`) as a definition and passes a skill citing
   `PIPE-29` (probed by adding such a row with the id's other definitions removed). So each hit of

   ```bash
   ids=$(sed -n '/^## Appendix D/,$p' docs/product-spec.md | grep -oE '^\| [A-Z]+-[0-9]+ \|' |
     grep -oE '[A-Z]+-[0-9]+' | paste -sd'|' -)
   git grep -nwE "$ids" -- .claude CLAUDE.md AGENTS.md docs ':!docs/product-spec.md' ':!docs/superpowers' \
     ':!docs/refs-comparison.md' ':!docs/openai-java-deep-dive.md' ':!docs/implementation-plan.md'
   ```

   is rewritten to the id's successor.
5. **Closing issues**: each issue the closing block will name is read whole
   (`closing-issues.md#closing-issue-read-whole`, its `updatedAt` recorded), held to its title and Direction at the head
   (`#closing-issue-met-at-its-site`), its reproduction rerun on `a204323` and the head
   (`#closing-issue-reproduction-reruns`), and the head searched for its number (SD-92's `git grep`).
6. **Whole-pull-request review** (`java-sdk-reviewing-prs`, report `<N>.md`): rounds 1 and 2 over the whole change,
   later rounds over what moved, `main` merged in before each, until a round finds no `issue:` or `nit:` and leaves
   no cell unreached (rounds.md#review-ends-with-nothing-left).
7. **The body's numbers, each re-derived on the final head**: the closing block against the issue ledger and GitHub's
   linked set (issue ledger §16's `diff`, its `B` the fetched body (§2.3), and `gh pr view …
   closingIssuesReferences`, which has no REST form: §2.4); the gate's values from CI's `verifyAllocations` output
   on the head's run; the Kover aggregate and per-class list; `git diff --stat origin/main...HEAD -- '*/api/*.api'`;
   Appendix C's count line (S10 commit 1) against spec ledger §5; each reproduction's two results; the CI run's id
   and its `Build` step duration. A number the body states that no command on the head produces is removed.
8. **Ready**: the closing block is re-derived (§2.3), each closing issue read again
   (`closing-issues.md#closing-issue-read-whole`), the push checklist and the body grep run, then
   `gh pr ready <N> -R dexpace/java-sdk` (§2.3 for where GraphQL is refused).

---

## 6. After merge

1. **Closing comments** for the issue ledger's **Comment** and **Not planned** rows, each issue read whole first:
   #27, #249, #448, #459 and #463 by a comment recording the declined part; #526 by a comment answering each of its
   three questions and "Done when" items: the gate's values, the class counts and the two latency runs of §3 S4 (the
   first); S6 J4's no-thread-held result (the second); the Java caller and plugin tests and `sdk-example` (S4 commits 8
   and 12, S8 C1; the third); SD-6's margin as confirmed; and SD-3's foundation slice in place of the discarded
   prototype, each revision named as `#<N>`'s `<sha>`, which `pull/<N>/head` keeps after the squash; as not planned,
   naming the deleted symbol, #225, #317 (recording SD-26's rule it asks to reverse),
   #343, #356 and #360 (if SD-60 was confirmed), #361, #371 and #488. A refused confirmation adds the comments issue
   ledger §15 names (#467, #468). Each closes with `state_reason` `completed` for a **Comment** row and `not_planned`
   for a **Not planned** one (§2.4's REST forms). Each issue a `Closes` line names then reads `closed`
   (`gh api repos/dexpace/java-sdk/issues/<N> --jq .state`); one still open, which only GitHub's linked set could have
   shown before merge (§2.4), is closed by a comment naming the merge commit. Under §1.3's alternative channel and
   route B, the maintainer records the merge commit in each advisory the pull request fixed as its fix and publishes
   it (SD-92).
2. **Tracking issues**, bodies edited in place from their live copies
   (large-changes.md#tracking-issue-state-in-its-body, commits-and-prs.md#edit-body-from-live-copy):
   #524 records the redesign as landed and stays open for #547's publication (after #457); #552 records what closed
   and stays open for #453, #455, #464 and #470 (and #460 if SD-60 was refused). Each lesson the build taught goes to
   the skills first (`java-sdk-curating-skills`, recorded-lessons.md#recorded-lesson-goes-to-the-skills).
3. **Remainders** the build found and did not file are filed, each with its probe (§4's fourth rule files them as
   found). A lesson's skill edit needs its own authorisation
   (§1.2's rule), as an issue or the maintainer's message.

---

## 7. Size and risk per slice

Sizes are **estimates** from the design's measurements at `a204323` (§2.1, §2.3) and the line counts quoted, not
commitments; the commit gate, not these, decides when a commit is done.

| Slice | Main code, added / deleted (estimate) | Tests, added / deleted (estimate) | Basis | Main risk | Mitigation (design) | Trigger the builder sees → response |
|---|---|---|---|---|---|---|
| S1 | ~450 / 0 in `sdk-benchmarks` (build script, nine benchmarks, the baseline file) | — | §6.17's sketch; §B.6's prototype task | CI measures other values than the local launcher | one JDK 21 launcher with both optimisations off; CI's values committed in S1 (SD-8, design §11 "Gate disagrees") | CI's `verifyAllocations` output differs from a committed value by more than 1 B → commit 4 records CI's values |
| S2 | ~300 / ~250 beyond moves of ~1,190 lines (`util` 1,132 and `generics` 60: `git show a204323:<file> \| wc -l` summed) | ~250 / ~50 | SD-99–SD-101; §2.2 | a rename breaks a keep rule silently | SD-87's renamed rules, `keep` and `r8Run` (§2.4); the dump read by class | `keep` prints a class → the rule is renamed or deleted in the same commit; `r8Run` fails, locally or in CI → the rule the shrunk app needs is restored |
| S3 | 0 net; 42 files, 5,764 lines moved (§2.1) | 0 net | §2.1 | a "move" hides a change | the move check of S3 | the check prints a line → that change leaves the commit for the slice that owns it |
| S4 | ~2,500–3,500 / ~0 | ~6,000–8,000 / ~0 | replaces the stage runtime's 1,445 lines (`http/pipeline/*.kt` but `steps`), `http.context`'s 396, `AsyncHttpClient`'s 188; design §10.7's 3,000–5,000 new lines in all | engine allocations over the margin; races in the lock-free call state | §6.2.3's budget, fast paths, gate from S4 (SD-5, SD-9); SD-25–SD-27's interleaving tests at the measured rates (§6.2); `CallStateInterleavingTest`'s model checking (§10.9) | `verifyAllocations` fails → §4's second stop rule (SD-9); an interleaving test fails in any of its runs or races, or `CallStateInterleavingTest` reports an interleaving (design §6.2, §10.9) → the invariant it holds is fixed before S5 or S6 starts; `interleavingTest`'s XML holds a `[WARN]` (§2.4) → Lincheck runs the class it names uninstrumented, so no row counts as checked until the warning is gone; a §10.9 plant survives its scenario's invocations (§2.4) → its row is not counted, and its scenario is cut to the actors that row needs until the plant fails; a race plant killed in fewer than all its runs → its test moves to a path more runs take (mutation.md#kill-rate-for-a-scheduled-detector) |
| S5 | ~700 / ~300 | ~1,500 / ~300 | transports' main code 3,148 lines (OkHttp 1,159, JDK 1,989); the two merged tests | OkHttp's watchdog was not prototyped; JDK 11 cannot abort | the contract's timing rows and the per-attempt scheduler fallback (SD-30); the late-response close (SD-32, design §11 "JDK 11 cannot abort") | the delayed-headers or trickled-body row fails on OkHttp → the per-attempt scheduler task replaces the watchdog (SD-30); the JDK 11 late-response row fails at the failsafe → the late-response close is fixed before S5's review ends |
| S6 | ~1,800–2,500 / ~0 | ~5,000–7,000 / ~0 | ports of the steps' 3,145 lines (§2.1) and of their 8,152 test lines (§2.3) | a secret reaching an untrusted origin through a new route | §10.5's suite computed from one rule; the secret check after Auth (SD-41); §10.6's plants | a §10.5 cell fails → the route is fixed in the part that owns it, before the join; a §10.6 plant survives → a test that kills it, in the same part |
| S7 | ~450 / ~500 | ~800 / ~700 | metrics 271 and tracer family 223 lines deleted; `Monitor` and the OTel bridge added | an idle `Monitor` costs allocations | the gate's two pairs (SD-73) | a pair over 1 B → `allocationHistogram` names the class, removed where it is allocated |
| S8 | ~1,000 / ~700, plus the kit's ~1,500 test-side | ~3,000 / ~1,000 | adapters 634 main lines at base, paginators 700, SSE reader 264 | R8 strips what the plugin SPI needs; virtual-thread pinning | the shrink test's third-party plugin (design §11 "R8 strips"); `testOnJdk21` with `jdk.tracePinnedThreads` (design §11 "Virtual-thread pinning") | `r8Run` fails → a keep rule, its deletion planted (§10.6); the kit's listener fails a `testOnJdk21` task on a pinned-thread trace (design §10.2) → the monitor the trace names becomes a `ReentrantLock` |
| S9 | ~0 / ~6,500–7,500 | ~0 / ~15,000–17,000 | §2.1: 5,611 lines in 44 files, OkHttp's 147, the ladder's 475, the credentials' 195, `LoggableResponseBody`'s 379, the context types' 240; §2.3: 6,995 + 8,152 test lines and parts of 2,100 and 478 | deleting the differential oracle loses a behaviour | §10.1's dispositions, each *row* planted in its successor (§10.6) | `comm -23` prints a name, or a *row*'s plant survives (§3.2) → the successor gains the row before the deleting commit |
| S10 | docs ±3,000 lines | — | `docs/pipelines.md` 662, `docs/architecture.md` 854, `docs/product-spec.md` 1,868, `README.md` 524 at base | stale citations of retired ids or deleted paths | §7.3's sweep; the skills lint (SD-89, SD-91) | a §7.3 command prints a line or the lint fails → fixed in that commit |

**CI time (estimate).** The `Build` step took 55–280 s, median 163 s, on the 73 green `main` runs up to `a204323` that
list one (design §6.17's commands, run on 2026-12-16; §3.2's command reads one run). With `org.gradle.parallel=true`
(`gradle.properties`) modules run side by side, but one module's tasks one after another (two 4 s tasks registered in
`sdk-core` at `a204323` took 9 s run together), so the step grows by at most what the longest module path gains,
`sdk-core`'s, whose added work runs in series: in `test`, the three 100,000-race rows of design §6.2, 1.8–5.1 s each
over the engine prototype aligned by a `CyclicBarrier`, Kover's agent attached as Gradle attaches it or not (0.2–0.6 s
spinning; design §B.18), the ten runs of the 1,000-race rows, the sync rows awaiting a stage against a 200 ms
system-clock deadline, and the URL corpus (under 1 s over design §B.13's prototype, JVM start included, JDK 8u514 and
21.0.13); `testOnJdk21`, a JVM of its own repeating the engine rows, §6.7's classes and the corpus; the no-SLF4J task's
JVM; and `interleavingTest`, design §10.9's twelve scenarios, which took 47–50 s at 200 invocations each over a
prototype of the per-call state, about 2 s more with the two-level one at its 350, one scenario over the engine
prototype 4.5–4.8 s (design §B.20), and 50–70 s in a Gradle task under load (§2.4). That is some 20–45 s before
`interleavingTest` and 50–70 s in it, so about 1 to 2 minutes: some 235–280 s at the base median and 350–395 s at its
slowest, under §4's 480 s trigger and the step's 10-minute limit. Beside that path run the gate's JMH run, about 14 s
(§6.17), which no cache skips; the transport contract's real-clock rows (§10.3, §10.8), whose holds and timeouts sum to
about 16 s a run, on OkHttp (JDK 8) and twice in series on the JDK transport (11 and 21); and `sdk-plugin-testing`'s two
test tasks. These are summed from the design's delays and from prototypes, not measured on the engine. Each slice's gate
cell records the measured seconds (§3.2), and §4's second stop rule holds its 480 s trigger against those, not this
estimate.

---

## 8. Decisions this plan makes, and the design corrections made with it

Decided here, where the design is silent (each also stated at its place above):

- The pull request opens as a draft after S1's first review round and is marked ready only after §5 (§2.3): CI runs
  only on pull requests, and SD-8 needs CI's measurement in S1.
- §1.3's two fix routes for the credential leaks, route A recommended, and the facts behind SD-94's public issues
  (draft advisories its alternative): the probes already public on the design's branch, `main` from P5's merge, and
  no release.
- The closing block in the body from the draft's opening (§2.3), as the issue ledger's check before opening and
  `scope-settled-by-the-second-round`'s comparison with the opening body need.
- The skills lint on every commit, and each skill's code span updated in the commit that moves or deletes its file or
  name (§2.2), since the push checklist runs the lint on every push; the retired-id grep §5 step 4 adds, which the lint
  cannot do; Appendix C's count read within Appendix C (S10).
- P5 through the draft #553, its body stating its branch name and over-long subjects as departures, its evidence
  folder deleted before merge, this plan on `main` with the design, and the one-pull-request scope recorded on #552
  for the body to cite (§1).
- The baseline file's format, the `bare` limit of 1 B, and the `allocationHistogram` task (§3 S1).
- The per-slice review report files and the part pre-join reviews (§3.2, §3.3).
- The rule placing each spec-ledger row in a slice, and its result (§3.4); the commit delivering each issue the
  slices' Goals do not name (§3.5).
- S5 built sequentially on the pull request branch, contract rows landing with the commit that makes every current
  subclass pass them, and the old async paths kept until S9 (§3 S5).
- S4's provisions for the parallel parts, the shared re-sendability predicate among them (§3 S4).
- The retry math ported into `plugins` while `pipeline.step.retry` stays untouched until S9 (§3 S6, Retry part), and
  Retry's give-up at a bound call's parent's attempt deadline built in J2, whose side pipeline its row needs (§3 S6).
- The `oneHook` benchmark, and each earlier test whose script a default would redirect or retry, removing the default
  plugins once J1 installs them (§3 S6).
- A member a part needs added on a provisions branch from the parts' base, not on the pull request branch (§3.3).
- The SSE part owning the two SSE rows of `HttpTransportContract` (§3 S8).
- Design changes during the build go to `main` by docs pull requests, never inside the build pull request (§4).
- What the commit gate runs beyond SD-2's list: `sdk-example`'s and `sdk-shrink-test`'s `check`, the full build for
  a keep-rule or service file, and the `keep` name check; where each check does not reach (detekt, with the
  `source.from` line for an unread source set, a bare Kover line, `testOnJdk21`'s skipped rows, `interleavingTest`'s
  `[WARN]` lines); the task's name, its per-scenario invocation counts (§2.4), and S4 commits 9 and 14 as the commits
  carrying design §10.9's rows; the plant log, `<N>` before the pull request exists, when plants run and are rerun,
  and CI's failed run on the S8 join's head as C2's plant where no machine reaches Google's Maven repository, the one
  head pushed red on purpose (§1.5, §2.4, §3 S4 and S8).
- §10.4's no-thread-held test lives in `sdk-transport-jdkhttp`'s tests (§3 S6, J4); §10.5's suite in `sdk-core`'s
  tests over OkHttp's transport from J3, its S4 cells on `FakeHttpTransport` until then, and REDIR-14's row in
  `HttpTransportContract` (§3 S4 commit 13, S6 J3).

Corrections made to the design with this plan, each a small edit at the named place:

- **SD-102's slice.** Deleting `InstrumentationContext`, `NoopInstrumentationContext`, the trace value classes and
  `TraceIdType` cannot land in S7: `CallContext` and the other `http.context` types hold an `InstrumentationContext`
  until S9 deletes them (`git grep -l InstrumentationContext a204323 -- 'sdk-core/src/main/**'`). SD-102's *Slice*
  now puts those deletions in S9.
- **#339's slice.** `isErrorStatus` has a main caller besides `throwOnError` until the recovery layer goes
  (`ThrowOnHttpErrorRecovery`: `git grep -n isErrorStatus a204323 -- 'sdk-*/src/main/**'`), so SD-1 now lists #339
  under S9, as SD-68's own reasoning implies.
- **SD-4's spec row.** It gave `docs/product-spec.md` to slices by section (§19 and §20 to S10, §15 to S6, …), while
  SD-2 amends a row in the slice that builds its behaviour; the two disagreed wherever a section's rows change in
  several slices (§19's XCUT-4 and 11 change in S4, §20's NFR-17 in S1, §7's CTX rows go in S9), and two S6 parts and
  a join commit amend §19. SD-4 now owns `product-spec.md` per row, as SD-2 does, and the joins merge rows (§3.3, §3.4).
- **§7.1's list.** It lacked deletions that decisions make and §8.2 lists: `RequestOptions.tags` (SD-16, S9 commit
  8), `HttpExceptionFactory`'s `SC_*` ints and `isErrorStatus` (SD-68, S9 commit 3) and
  `HttpInstrumentationOptions.meter` (SD-69, S7 commit 2); it now lists them.
- **SD-5's `bare` row.** It read "reference only", while design §10.6's row "The fake transport allocates nothing"
  needs a bound on `bare`; it now reads "≤ 1 B".
- **The leak channel.** SD-94, which every "filed before S1" in the design refers to, and the issue ledger's
  "Issues the design files before S1" now file the credential leaks as public issues, each with a row and an outcome
  like any defect, pending the maintainer's confirmation, with draft advisories the alternative (§1.3), which can
  coordinate a fix and a CVE identifier but keep no leak private, the design describing each publicly.
- **The skills lint and retired ids.** SD-89, §7.3 and Appendix A.1's row 42 said the lint reports a citation of a
  retired `PIPE` id; it reads an Appendix D row as a definition and reports none, so §7.3 now sends every retired id to
  the grep of §5 step 4. The spec ledger's Appendix C count line now counts within Appendix C, since a whole-file
  `grep -c` adds Appendix D's rows.
- **"Before the pull request opens."** SD-92 item 4 now reads "before the pull request is marked ready for review",
  as this plan opens it as a draft after S1.
- **§11's pinning trigger.** It read "`-Djdk.tracePinnedThreads=full` prints a stack in `testOnJdk21`"; in a Gradle
  `Test` task the trace reaches neither the output nor the JUnit XML (§4's second stop rule), so the row now names
  §10.2's listener as the trigger.
- **§10.7's task list.** It named what `./gradlew build` runs without §10.9's Lincheck task, which `check` runs and
  `:koverVerify` does not (§2.4); it now names it.
