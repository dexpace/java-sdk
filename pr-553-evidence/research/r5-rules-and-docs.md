# R5 — Rules and current-architecture constraints for the single #552/#524 pipeline-plugins PR

Base read: `a204323` (origin/main, 2026-12-16). Approved design: `docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md`
("Written against `941cb74`"). Styleguide submodule (`styleguide` @ `d83f04a`) is **not checked out** in the repo; read
from a scratch clone at that commit. Nothing in the repository was modified.

Path abbreviations (all under `.claude/skills/`):
PL=`java-sdk-planning-work/` · DC=`java-sdk-designing-code/` · API=`java-sdk-changing-the-public-api/` ·
VC=`java-sdk-verifying-changes/` · SH=`java-sdk-shipping-prs/` · RV=`java-sdk-reviewing-prs/` ·
ST=`java-sdk-checking-style/` · CS=`java-sdk-curating-skills/`. `r/` = `references/`.
Flags: **[CONFLICT]** = rule vs single-PR plan or vs design text; **[GAP]** = design text does not yet satisfy the
rule; **[UNVERIFIED]** = claim I could not probe here.

---

## 0. Facts derived during this research (each at `a204323`, with its command)

| Fact | Value | Command |
|---|---|---|
| Next issue/PR number | 553 if nothing is filed first → title budget 72 − len(" (#553)") = **65 chars** | `gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1' --jq '.[0].number'` → 552 |
| Squash settings | title `COMMIT_OR_PR_TITLE`; body `COMMIT_MESSAGES` (every branch commit body pasted) | `gh api repos/dexpace/java-sdk --jq '.squash_merge_commit_title, .squash_merge_commit_message'` |
| Other open PRs | none (so several-PR / trial-merge rules are trivially met today; re-check at push) | `gh api 'repos/dexpace/java-sdk/pulls?state=open&per_page=100'` |
| `$DefaultImpls` in dumps | 16 lines, all `sdk-core/api/sdk-core.api` (matches design's "16 shims") | `grep -c DefaultImpls */api/*.api` |
| Kotlin function types in published signatures | 9 lines sdk-core (`MdcSnapshot.withMdc`, `IdempotencyKeyStep.keyStrategy`/`DEFAULT_KEY_STRATEGY`, `Tristate.fold`, `JsonField/RawJson.fold`, a `getGenerate`), 2 sdk-async-coroutines | `grep -n 'Lkotlin/jvm/functions/Function[0-9]' */api/*.api` |
| Mangled value-class members | 16 lines | `grep -nE ' fun [^ (]+-[A-Za-z0-9_-]{7} \(' */api/*.api \| wc -l` |
| Dump class headers in packages the design deletes | `http.pipeline(.steps)` 52, `pipeline(.step,.retry)` 25, `http.context` 7, `AsyncHttpClient*` 4 | `grep -cE "^public .*org/dexpace/sdk/core/<pkg>" sdk-core/api/sdk-core.api` |
| Raw main lines (wc -l, KDoc included) | `http/pipeline`+`steps` 5,764 (13 async-named files: 1,849); recovery `pipeline/` 2,408; `http/context` 396; `AsyncHttpClient.kt` 188; `sdk-async-virtualthreads` main 208 | `cat … \| wc -l` per dir. Design's "~1.9k async / ~1.7k sync", "~4,400 lines" carry no command → re-derive (VC r/derive-never-maintain.md) |
| Test files to port | `RetryStepTest` 2,232; `DefaultAsyncRetryStepTest` 753 | `find sdk-core/src/test -name … \| xargs wc -l` |
| `main` since design base `941cb74` | 10 commits; main-code files changed: `InstrumentationEmitter.kt` (new, #144), `Default(Async)InstrumentationStep.kt`, `DefaultRedirectStep.kt`, `LoggableResponseBody.kt`, `ResponseBody.kt`, `SseStream.kt`, `LeakDetector.kt` (new, #151), `Configuration.kt`, JDK transport `BodyPublishers.kt`/`ResponseAdapter.kt`/`TransportFailures.kt`/`RestrictedHeaders.kt`/`JdkHttpTransport.kt` (#141), OkHttp `ResponseAdapter.kt` | `git diff --name-only 941cb74..a204323` |
| Kotlin `-jvm-default` in 2.4.0 | modes `enable` (default since LV 2.2: default methods **plus** `DefaultImpls`), `no-compatibility` (no `DefaultImpls`; ≡ old `-Xjvm-default=all`), `disable` | `strings` on `K2JVMCompilerArguments.class` in `kotlin-compiler-embeddable-2.4.0.jar` (Gradle cache) |
| Versions | Kotlin 2.4.0, okhttp 5.0.0, detekt 1.23.6, JUnit 5.10.2, BCV 0.16.3, kover 0.9.8 | `gradle/libs.versions.toml:2-23` |
| Build wiring the deletion touches | `settings.gradle.kts` includes `sdk-async-virtualthreads`; root Kover aggregate lists it (`build.gradle.kts:55`); `apiValidation.ignoredProjects` (`build.gradle.kts:96-99`) must gain any new unpublished module (`sdk-benchmarks`) | read |
| Skills/CLAUDE.md citing things the redesign deletes (lint-held, see A.b-CS) | paths: DC `SKILL.md:20,24` (`BearerTokenAuthStep.kt`, `SetDateStep.kt`), ST `r/departures.md:34`, VC `r/tests-that-bite.md:34,37,53` (`DefaultRedirectStep.kt`, `RetryPolicySupport.kt`, `SetDateStep.kt`); module `sdk-async-virtualthreads` in ST `r/departures.md` (×3), VC `r/toolchain.md`, `CLAUDE.md:21,47,134`; IDs `PIPE-29` (DC `SKILL.md:22`, ST `r/departures.md:106`), `PIPE-33` (DC `r/design-rules.md:279`) | `git grep -noE '\`[^\` ]*(http/pipeline\|core/pipeline\|…)[^\` ]*\`' -- .claude CLAUDE.md`; `git grep -ohE '\b(PIPE\|…)-[0-9]+' -- .claude CLAUDE.md` |
| Old-name sweep size (hits) | e.g. `AsyncHttpClient` docs 53/README 7/CLAUDE 3/skills 1; `RecoveryChain` docs 66; `ContextStore` docs 44; `DefaultRetryStep` docs 41/skills 7; `sdk-async-virtualthreads` docs 12/README 5/CLAUDE 3/skills 5 | `git grep -c -E '<name>' -- <dir>` per name |
| `gh` in this environment | GraphQL is refused (403): `gh issue/pr view`, `gh issue/pr list`, `closingIssuesReferences`, `gh api graphql` all fail. REST works: `gh api repos/dexpace/java-sdk/issues/N`, `gh api -X GET search/issues -f q='repo:dexpace/java-sdk is:issue <term>'` (needs `is:issue`/`is:pull-request`) | probed |

---

## A. Skills checklist

### A.a Rules that constrain the CONTENT of the design

- [ ] **CLAUDE.md "The spec is in charge"** — code disagreeing with a requirement is a defect; a change altering a
  requirement amends it in the same PR (`!` if breaking); cite `ID` in `docs/product-spec.md`; where an issue records a
  contradiction, the issue decides. → Design must name **every** ID per section design §11 rewrites (SEAM-16..18 §3.2–3.3,
  HTTP §4.5, CTX §7, PIPE/RECOV §8, RETRY §9 incl. RETRY-20/23/25/26/27/39, REDIR §10.2 incl. REDIR-5/7/9/11/18/22/28,
  AUTH §11 incl. AUTH-28/29, PAGE §12.9 + PAGE-23, SSE §13.7, OBS, ASYNC, TRANSPORT, XCUT-1/2, CFG-18, BODY §6.5–6.6)
  with amendment text; honour #338's recorded contradictions (RETRY-27/20, RETRY-2/XCUT-6, PIPE-40/REDIR-6, OBS-32,
  BODY-9, §8.3). Note **CFG-18 SHOULD** (async delay "without blocking a thread") and **RETRY-26 MUST** (inter-attempt wait
  interruptible, must not pin a carrier) vs design §7.2 "without a scheduler backoff blocks the engine thread" → each
  departure deliberate + documented or the requirement amended **[GAP]**.
- [ ] **CLAUDE.md "Correctness comes first"** — state the result a consumer should get on real input; premises measured,
  not assumed. → Each design decision carries the due result + the probe showing it.
- [ ] **PL `SKILL.md` "Any change that closes several issues"** — before designing: measure the family, sweep consumers ×
  mechanisms, follow tracker decisions, read the spec.
- [ ] **PL `r/large-changes.md#measure-the-family-first`** — measure the family whole; design quotes command + count at a
  named revision. → Measure: sync/async parity differential (design §1 claims: no async redirect, key-credential, date
  steps; async auth replay skips replayability — #471/#218/#220); credential carriers × every re-aiming path (#514);
  re-derive every count in design §1/§12 at the new base.
- [ ] **PL `r/large-changes.md#sweep-consumers-before-recommending`** — list every consumer × every mechanism, read each
  cell's doc, search closed issues, read `refs-comparison.md` + `openai-java-deep-dive.md` for a verdict (Part B); unread
  cells named beside the recommendation. → Consumers: blocking caller, `sendAsync`, coroutines, Reactor, Netty, sync +
  async paginators, SSE (sync stream, Flow, Flux), `sdk-example`, `sdk-shrink-test` (R8), `docs/codegen/*` generated
  services, third-party Java/Kotlin plugins, both transports, a BYO `HttpClient`. Mechanisms: ordering/`requires`, slots,
  secret check + trusted origins, cancellation, deadline, context propagation, events, body ownership/close, side
  requests, fork, derived pipelines.
- [ ] **PL `r/large-changes.md#design-against-its-base`** — record the commit; re-check every finding on files `main`
  changed since. → Design says `941cb74`; base is `a204323`; re-check findings touching the files in §0 (instrumentation
  emitter #144, leak detector #151, JDK transport #141, SSE/ResponseBody, redirect step).
- [ ] **PL `r/large-changes.md#re-search-the-tracker-before-the-build`** — rerun each search with `created:>=<date>`
  right before build. (Here: REST `search/issues … is:issue created:>=…`.)
- [ ] **PL `r/large-changes.md#decisions-made-before-the-build`** — every decision stated as made; a builder who finds one
  wrong stops that part and reports input/observed/expected/options; the design records the answer. → Design §16 "Left
  to the builder" (names, engine internals, payload fields, error wording, defaults calibration, Monitor async, Netty
  shape) and §15 spike-contingent engine shape (suspend vs hand-written state machine) must be decided **before** the
  build, or the plan must define the stop-and-report loop **[GAP]**. #526's spike has to run first.
- [ ] **PL `r/large-changes.md#order-or-choice-admits-one-result`** — every order/selection as a computable function with
  a total key + tie-break; acceptance = an input with >1 candidate the wording alone decides. → Applies to: §7.1 "stable
  topological sort … registration order breaks ties" (Kahn picking lowest registration index vs DFS post-order give
  different results on `A, B(after C), C`); what "registration order" is when `requires` reorders `install()` calls and
  when `install` of a same id "replaces in place"; interceptor nesting vs hook sequence ties; `RequestOptions` merge
  (client defaults → derived → call; per field); authenticator order (registration, not requirement-key order);
  alternative selection inside a `SecurityRequirement`; Retry delay precedence (RETRY-39 caller override → server pacing
  → fixed → exponential); whether an `onRequest`/interceptor throw reaches the same position's `onFailure` handlers;
  attempt/hop numbering across redirect × retry × auth replay. Each needs its two natural readings + a deciding input.
- [ ] **PL `r/large-changes.md#hand-off-points-at-the-design`** — briefs cite design sections, counts are caps; probe any
  returned "Breaking: none".
- [ ] **PL `r/large-changes.md#changed-decision-updates-every-record`** — a changed decision changes the design file, the
  tracking issue body, briefs, PR body at once (grep each for old wording). → Records here: design file, #524 body + its
  first comment (full design text), #552 body, every sub-issue footer ("Status: planned, not started", "Blocked by").
  #524 body already stale ("the file is not yet committed" — it was, by #550).
- [ ] **PL `r/large-changes.md#found-issue-goes-to-its-mechanism`** — each out-of-task defect gets an issue number or a
  reason, routed by the tracking issue's routing table. → #552 §§2–4 *is* that table.
- [ ] **PL `r/large-changes.md#deferred-finding-by-symbol`**, **`#tracking-issue-state-in-its-body`** — deferred items by
  symbol not line; #524/#552 state edited in body, not by comment.
- [ ] **DC `SKILL.md` table + "Before changing a layer an open decision or redesign may retire, read that issue"** — this
  PR settles #471/#472; #473 (SLF4J) and #474 (I/O) stay open and must not be settled as a side effect (also RV
  `r/design.md` "No decision settled as a side effect"). #549's push SSE parser is the one hedge; keep it a hedge.
- [ ] **DC `r/deciding-once.md#decide-each-policy-once`** — one definition per policy/limit/constant, called from every
  twin. → One Retry policy: status set (408 stance), `IDEMPOTENT_METHODS`, backoff formula + symmetric jitter, defaults
  (pipelines.md says both stacks share 200 ms/8 s/2.0/0.2 and `BackoffCalculator`; deep-dive A18/§5:630 says
  `HttpRetryOptions.baseDelay` 800 ms and two formulas — conflicting docs, check at source `a204323`), `Retry-After`
  parsing (#405) and clamps (#412) fixed once before porting (#552 §4).
- [ ] **DC `r/deciding-once.md#one-precedence-for-merged-keys`** — Logging slot + events merging MDC/global/per-event keys
  (OBS-4/5).
- [ ] **DC `r/deciding-once.md#model-rejects-what-the-spec-rejects`** — every path into `Request` (handlers, Authenticators,
  secret check rebuilds) keeps XCUT-18/HTTP-7/17/47 rejections.
- [ ] **DC `r/deciding-once.md#native-defaults-pinned`** — per transport, decide SDK-vs-native owner of retries, follow-ups,
  decompression, what a timeout bounds; set each the contract contradicts (TRANSPORT-2/5). → SPI v2: transports bound time
  to headers by `call.remaining()` (design §7.4); native redirects/retries off (slots own them).
- [ ] **DC `r/deciding-once.md#shared-transport-logic-in-core`** — logic identical in both transports bar the native call
  lives once in `sdk-core`. → Deadline→native-timeout mapping, abort wiring via `call.onAbort`, cancellation-flag-first
  failure classification, `DeadlineExceededException` before send — write once in core (#455 conformance, #458).
- [ ] **DC `r/deciding-once.md#redirect-safety-at-the-choke-point`** — no `X-Dexpace-Internal-*` on the wire, only
  http/https followed, 303 → body-less GET, held where every request passes; test with default config and a
  `shouldRedirect = { true }` predicate (REDIR-5/11/18). → Marker deleted; secret check is the credential choke point.
- [ ] **DC `r/design-rules.md#builder-rejects-unusable-settings`** — `build()` rejects zero/negative timeouts, negative
  counts; drop nothing silently (WARN). → `RequestOptions`/`HttpPipelineBuilder.build()`; design §7.1 "unmatched
  constraint ignored, listed by `describe()`" is a silent drop **[CONFLICT]** — decide WARN or build failure.
- [ ] **DC `r/design-rules.md#charset-from-the-media-type`** — Logging previews decode with `mediaType?.charset`.
- [ ] **DC `r/design-rules.md#outside-numbers-cannot-overflow`** — deadline arithmetic (`nanoTime` + huge `Duration`),
  `Retry-After`, `maxWait` saturate.
- [ ] **DC `r/design-rules.md#failures-surface-as-the-declared-type`** — every SPI failure is a type its `@Throws`/KDoc/spec
  names. → `DeadlineExceededException` must be an `IOException` subtype under each `@Throws(IOException)` path; a handler's
  `RuntimeException` path decided.
- [ ] **DC `r/design-rules.md#body-write-failure-aborts`** — transports' pumps fail the send on `writeTo` throw (TRANSPORT-18).
- [ ] **DC `r/design-rules.md#close-what-you-abandon`** — at every exit holding a `Response`, close what is dropped, keep
  the returned one open; one guard per region; a test per exit counts closes (SEAM-30, REDIR-22). → design §7.3 engine
  rules.
- [ ] **DC `r/design-rules.md#views-release-on-every-exit`** — paginators, SSE `Flow`/`Flux`, `byPage()`.
- [ ] **DC `r/design-rules.md#close-once-guard-in-finally`** — `Call`/response close guards (BODY-27).
- [ ] **DC `r/design-rules.md#pump-rejects-zero-read`**, **`#no-read-ahead-on-a-live-source`** — record-as-read logging
  (#448) and the push SSE parser (#549, SSE-2) must not read past the unit asked for.
- [ ] **DC `r/design-rules.md#one-shot-body-written-once`** — any path that may resend writes again only if
  `isReplayable()`, else declines; never `toReplayable()` buffering (BODY-4, TRANSPORT-17/18, XCUT-10). → Design §7.3
  "re-sending relies on the body's consume-once guard, which throws" is not "declines" for SDK paths **[GAP]**: Retry,
  Redirect (307/308), Auth replay, side pipeline must check first; decide once what an interceptor's second `proceed`
  with a one-shot body does (#13: the guard's `IllegalStateException` masked the 503).
- [ ] **DC `r/design-rules.md#java-null-inside-the-release-scope`** — Kotlin calling a Java-implementable SPI while holding
  a response checks declared-non-null returns inside the releasing scope. → Every handler/`Interceptor`/`Authenticator`/
  `HttpClient.execute`/`ContextPropagator`/`Restorer`/`EventSink`/`ResponseHandler` return.
- [ ] **DC `r/design-rules.md#secondary-failure-keeps-the-original`** — cleanup/close/retry-trail failures attached as
  suppressed; `t.addSuppressed(x)`, never `t::addSuppressed` (#508); RETRY-25 trail.
- [ ] **DC `r/design-rules.md#interrupt-or-timeout-by-flag`** — cancellation decided by the interrupt flag or a flag the
  cancel path set, never by type (XCUT-1/2). → Design §7.4 `Call` flags: consistent; `SocketTimeoutException` stays a
  retryable timeout unless the call is cancelled/deadline-aborted.
- [ ] **DC `r/design-rules.md#interrupt-flag-only-restored`** — `interrupt()` only to restore a caught one; clear only on a
  thread you interrupted; `catch (Throwable)` around user code restores before completing a future; retry checks the flag
  before every resend, zero-delay included (RETRY-23). → Design §7.4 "cancel interrupts any thread running blocking plugin
  or transport code": the engine must clear only on its own interrupted worker threads, never on a caller's.
- [ ] **DC `r/design-rules.md#cancel-reaches-the-work`** — a returned `CompletableFuture` is the one the cancel hook watches
  (PIPE-33, CFG-18). → `sendAsync` (both overloads incl. `ResponseHandler<T>`), adapters, async paginators.
- [ ] **DC `r/design-rules.md#bound-maps-keyed-by-remote-input`** — hard-capped maps (XCUT-14). → token cache keys, Monitor
  per-call ordering state, any per-host/per-origin map.
- [ ] **DC `r/design-rules.md#bound-what-callers-and-servers-size`** — hop limit, `maxRetries`, `Retry-After` clamp,
  `maxWait`, preview cap, page cap, `buffered(maxBytes)`.
- [ ] **DC `r/design-rules.md#credentials-stay-with-the-seed-origin`** — a request re-aimed by a response (Location, `Link
  rel=next`, 401 replay) leaving the seed origin or dropping to http carries no credential (AUTH-29; REDIR-7/9 and PAGE-23
  amended; #514 tests). → **[GAP]** Design §7.5 trusts "the origin of the request passed to `send()`"; paginators
  (#539) call `Sender.send(nextRequest)` with a server-supplied `Link` URL → that origin becomes "trusted" and Auth applies
  credentials cross-origin — exactly #268 (open, severity medium). The design must carry the seed origin across pages
  (or the paginator must not use a fresh trust root).
- [ ] **DC `r/design-rules.md#secrets-leave-only-through-a-redactor`**, **`#redactor-masks-what-it-cannot-parse`** — event
  payloads, `describe()`, exception messages, `SecretStripped` (names only) through `UrlRedactor`/secret registry
  (XCUT-19, TRANSPORT-30, OBS-11..14).
- [ ] **DC `r/design-rules.md#no-declaration-without-a-production-caller`** — each added member has a `src/main` caller or
  an issue/requirement asking for it. → `requiresSdk`, `version`, `awaitUntil`, `fork`, `sideSender`, Monitor
  `asyncExecutor`, optional OkHttp connection events: each named by #527–#547 or cut. refs-comparison "What to Avoid" #19
  (dead seams) agrees.

### A.b Rules that constrain the STRUCTURE of one large PR built in slices

- [ ] **CLAUDE.md "Commits & pull requests"** — one logical change; every hunk traces to the request or a site of its
  mechanism; unrelated cleanups filed. **[CONFLICT, resolved below in A.h]**.
- [ ] **PL `SKILL.md` + `r/large-changes.md#review-each-slice-as-it-lands`** — a large PR is built in slices held to **one
  mechanism family**; each slice reviewed by `java-sdk-reviewing-prs` when built, the foundation slice before anything is
  built on it; the PR's own review still reads the whole change. Probe: each `git log --first-parent` slice has a review
  report naming it.
- [ ] **PL `r/large-changes.md#parts-settle-what-they-share`** — if slices are built in parallel, the design names one owner
  per name/option/file two parts touch; each join diffs the meeting points (`git diff --name-only <base>...<part>`).
  → Shared facts: `Call`, `RequestOptions`, `AttributeKey`s, event definitions, `sdk-core.api`, `docs/product-spec.md`,
  `build.gradle.kts`, `settings.gradle.kts`, README, CLAUDE.md, transport conformance tests.
- [ ] **PL `#one-owner-per-shared-fact` / `#review-together-what-touches-one-fact` / `#another-contributors-pull-request`**
  — only if split into several PRs or others open PRs; none open at `a204323`; re-check at push.
- [ ] **SH `SKILL.md` before each commit** — own worktree, `git branch --show-current`; gate by exit status
  (`SH r/commits-and-prs.md#gate-by-exit-status`); `git status --untracked-files=all` (`#commit-only-what-you-meant`);
  decide breaking by API skill.
- [ ] **SH `r/commits-and-prs.md#split-into-tested-commits`** — each commit built from whole file states, each commit tree
  passes `./gradlew :<module>:check` for touched modules (+ Upkeep for skills). → Design §14 "each phase keeps the build
  green (apiDump, Kover ≥ 80%)" maps onto slice commits.
- [ ] **SH `SKILL.md` "Before the first push"** — run review round 1 yourself in full; `#limitation-stated-where-it-lives`;
  read every closing issue whole.
- [ ] **SH `SKILL.md` push checklist** — leak grep (`scratchpad|subagent|the brief|remediation|audit sweep|/home/|/Users/`)
  over commit bodies + added lines + PR text; `merge-tree` conflicts vs main/base; touched modules' `ktlintCheck detekt
  apiCheck` (any `*.gradle.kts`/`gradle*`/`config/*` change → all modules); Upkeep checks; `subjects.py --base … --pushed …
  N "<title>"`.
- [ ] **CLAUDE.md commit/title rules** — types `feat|fix|refactor|docs|test|build|chore|ci|perf`; scope = module dir minus
  `sdk-` or `skills`, omitted when spanning modules (this PR spans → no scope); imperative, no period; `!` for breaking with
  the break explained in the commit body; ≤72 chars **including** the appended ` (#N)` on the title (multi-commit squash
  lands the title) → ≤65 chars before suffix at #553; branch commit subjects ≤72 without the number; `subjects.py` counts
  characters (FORM regex accepts `feat!:`). Commit bodies are pasted by `COMMIT_MESSAGES` → write bodies that stand on
  `main`; squash body set at merge (`SH r/commits-and-prs.md#body-lands-at-merge`).
- [ ] **SH `r/commits-and-prs.md#own-commits-against-the-base`, `#pushed-subject-is-disclosed`** — a pushed over-cap
  subject is disclosed, never rewritten.
- [ ] **CLAUDE.md "Never rewrite a pushed PR branch"** — fixes as new commits; merge `main` in (no rebase/force-push);
  merges titled per `SH r/merging-main.md#merge-titled-for-the-branch`; `#merge-main-first` (rerun build + plants after
  each merge), `#merged-code-meets-a-changed-type`, `#recorded-base`, `#merge-commit-has-two-parents`.
- [ ] **SH `r/commits-and-prs.md#body-states-the-head`, `#earlier-tree-names-its-commit`** — body describes the head; no
  round log.
- [ ] **SH `r/commits-and-prs.md#edit-body-from-live-copy`, `#send-only-what-the-fetch-produced`,
  `#grep-an-edited-body-before-its-send`** — fetch live body, `test -s`, check `grep -c '^Closes #'` equals the intended
  count, leak-grep, send via `gh api -X PATCH … -F body=@f`. (Fetch must be REST here: `gh api repos/…/pulls/N --jq .body`
  — the skill's `gh pr view --template` is GraphQL → 403.)
- [ ] **SH `r/commits-and-prs.md#pr-takes-no-labels`** — no `--label` on the PR.
- [ ] **SH `r/commits-and-prs.md#scope-settled-by-the-second-round`** — from round 2 an issue joins only if its fix changes
  the PR's mechanism.
- [ ] **SH `r/commits-and-prs.md#follow-recorded-decisions`, `#forced-reversal-stays-in-the-change`** — search the tracker
  for each file/symbol/test control; follow or state the departure in code + body; a reversal the change's own new check
  forces stays in the change.
- [ ] **SH `r/commits-and-prs.md#limitation-stated-where-it-lives`, `#limitation-searched-on-what-it-names`,
  `#limitation-names-a-filed-issue`** — each out-of-scope limit is a comment at the code + a body line, naming a filed
  `#N`. → #474 body model, #473 SLF4J, §13 deferrals (hedging, suspend interceptor, version ranges, plugin background
  tasks, transport connection events), OkHttp having no `executeAsync`, Digest kept (#464 undecided), #457 support matrix,
  OkHttp 5-per-host async limit gone.
- [ ] **SH `r/commits-and-prs.md#diff-contains-only-in-scope-files`** — Probe `git diff --name-only --diff-filter=A
  origin/main...HEAD -- docs | grep -iE 'plan|notes|rewrite|superpowers'` → **[CONFLICT]** committing the new system
  design / implementation plan under `docs/superpowers/` trips it; session plans must stay out of the tree.
- [ ] **SH `r/closing-issues.md`** (read closely):
  - `#closing-keywords` — one `Closes #N` line per **finished** issue (a list after one keyword closes only the first);
    narrate other work with other verbs; a sidebar link also closes.
  - `#negated-keyword-still-closes` — "not closed: #N" still closes; use "left open"/"related".
  - `#closing-sidebar-link` — partly addressed issues get no keyword **and** no sidebar link.
  - `#closing-issue-read-whole` — read each closing issue's state, stateReason, body, comments, updatedAt at open and again
    before reporting; Out-of-scope items go to open issues.
  - `#closing-issue-open-questions` — each question an issue leaves ("whether", "separate", "later", "alternative") is
    carried to an open issue or the PR text.
  - `#closing-issue-met-at-its-site` — title's site read at head; each Direction step matched to a line.
  - `#closing-issue-cited-in-the-tree` — `git grep -nE '(#|issues/)(<N>|…)([^0-9]|$)'` and each reproduction's input; rewrite
    sentences calling the issue open.
  - `#closing-issue-reproduction-reruns` — rerun each reproduction on base and head; quote both outputs.
  - `#closing-issue-fixed-upstream` — close only what this PR's own diff fixes.
  → Application to #552/#524 (decide each row once in the plan):
    - **Close (finished by the diff):** #525 (baseline committed + gate), #527–#549 except #526; settled #443, #444, #445,
      #446, #447, #459, #467, #471, #472; fixes #228 (critical), #324; #552 §4 folds #405, #412, #341, #343, #379, #394,
      #401, #406, #414, #424; #442 via #541.
    - **Not by keyword:** #526 ("prototype discarded, not merged", findings posted on the issue — not in the diff).
    - **Moot (#218, #220, #222, #223, #235, #247):** #542 says "closed with a link here"; decide `Closes` line vs closing
      comment (`#closing-keywords` wants one line per finished issue; `#closing-issue-fixed-upstream` wants the diff to
      hold the fix — deletion of the code does).
    - **Partial → referenced, never closed, sidebar-unlinked:** #460 ("mostly"), #468 (metrics part), #469 (`$DefaultImpls`
      part), #448, #453, #455, #458, #463, #464, #470; trimmed #339, #346, #347, #353, #361, #365, #366, #396, #420, #479
      (each: verify whether the remainder is done); kept open #374.
    - **Tracking issues:** #524 closes only if every listed item closes (#526 must close first; #457 prerequisite);
      #552 lists partials, so it likely stays open with its body updated; #475 stays open.
    - Count ≈ 45 `Closes` lines → derive the list from one table, check `grep -c '^Closes #'`.
    - **[CONFLICT/env]** the sidebar probe uses `closingIssuesReferences` (GraphQL) — unavailable here; REST timeline
      `connected`/`cross-referenced` events are the nearest substitute **[UNVERIFIED as equivalent]**.
- [ ] **RV `SKILL.md` + CLAUDE.md "Review a PR as soon as it opens"** — rounds until one has no `issue:`/`nit:` and no
  unreached/reopened cell (`RV r/rounds.md#review-ends-with-nothing-left`); round 1 fills every angle's matrix
  (`#first-round-finds-everything`); round 2 by a fresh unanchored reader (`RV r/readers.md#fresh-reader-for-the-second-round`);
  `#ci-is-the-gate` (read CI's `build` job; never rerun it whole in review); `#gate-run-needs-a-full-sha`;
  `#unfinished-run-leaves-its-cell-unreached`; `#decide-on-evidence`; `#disprove-each-finding`; `#oddity-needs-a-comment`;
  `#rank-by-what-was-shown`; `#design-the-fix-first` (≥2 candidates, fail/pass/fail runs); `#review-own-fixes`;
  `#recheck-against-final-tree`; `#recheck-reads-mains-added-lines`; `RV r/later-rounds.md#keep-each-rounds-report` (in
  `$(git rev-parse --git-common-dir)/java-sdk-review/<N>.md`), `#compact-at-a-round-boundary`,
  `#author-pass-before-hand-off`, `#mechanism-found-twice-gets-a-sweep`.
- [ ] **RV `r/readers.md#no-split-by-file`** — no round divides files between readers → **[CONFLICT, size]** every reader
  of this PR holds the whole diff; `#brief-a-reader-to-its-cells` (per-cell budgets), `#start-readers-at-xhigh`,
  `#reader-owns-its-directory`, `#reader-batches-its-calls`, `#reader-bounds-its-commands`,
  `#split-whole-reads-from-what-moved` (closing issues read whole by a second reader), `#round-names-loaded-skills`,
  `#audit-what-a-reader-cleared`.
- [ ] **RV `r/claims-and-process.md#added-complexity-removed-or-blocked`** — a copy/wrapper/seam added is removed in the
  change or names its blocker. → Design §14's "copy (not move) backoff math", parallel old/new packages, old SPI beside new
  must all be gone at the final head.
- [ ] **RV `r/claims-and-process.md#normative-sentence-probed`** — each added/edited `product-spec.md` sentence probed in
  round 1 with `main` as control → every rewritten requirement needs a *Conformance:* clause a test runs.
- [ ] **RV `r/claims-and-process.md#tracker-on-what-a-rule-settles`, `#tracker-on-what-cites-a-closing-issue`,
  `#open-prs-citing-the-change`, `#open-issue-against-open-prs`, `#sweep-each-claim-class`, `#citation-per-case`,
  `#gate-claim-without-a-run`** — for each closing issue and the PR number search `#N in:body` (REST search here).
- [ ] **CS `SKILL.md` "Upkeep"** — an edit to `CLAUDE.md`, `AGENTS.md`, `.agents/` or any skill needs the maintainer's own
  message, or an open issue filed **before the work began** (or named in such a message); "an issue's text authorizes only
  the change that closes it". After each edit run `git submodule update --init styleguide`, `skills_lint.py`, and the
  scripts' unittests. → **[CONFLICT]** see A.h-7.
- [ ] **CLAUDE.md "Write self-contained, human-framed titles and descriptions"** — no session artifacts, no internal
  finding IDs, no "audit"/"remediation"; attribution lines allowed.

### A.c Verification rules

- [ ] **CLAUDE.md "Verify by executing"** (probe don't read; check a fact where it happens; break what a test claims to
  catch; a regeneration that changes nothing looks broken; a check that runs is not a check that reaches; scope results
  narrowly, defects widely; derive counts).
- [ ] **VC `SKILL.md` claim→probe table** — test catches D ⇒ plant D in a throwaway worktree; guard matters ⇒ force each
  side; no regression ⇒ each new test fails on `origin/main`; Java 8 ⇒ `javap -v … major version: 52`; coverage ⇒ per class;
  cancellation ⇒ interrupt/cancel and assert; thread-safe ⇒ concurrent test failing with lock removed at a measured rate;
  counts derived.
- [ ] **VC `r/mutation.md`**: `#plant-in-a-throwaway-worktree` (or `#plant-in-an-unpacked-copy`), `#one-mutant-per-verdict`,
  `#one-copy-per-concurrent-plant` (parallel slice builders!), `#read-the-kill-in-the-output`, `#kill-reaches-the-plant`,
  `#kill-rate-for-a-scheduled-detector` (≥10 `--rerun` runs: engine thread hand-off, cancel races, token single-flight,
  Monitor delivery), `#rebuild-lost-plants`, `#verdict-outlives-unchanged-files`, `#mutation-controls` (clean baseline +
  no-op control), `#mutation-survivor-scope` (`./gradlew test --continue`), `#a-survivor-needs-a-plant-that-fires`,
  `#equivalent-means-every-input`, `#mutation-crash-kill`, `#mutation-per-arm` (secret check: untrusted-origin arm vs
  plaintext arm; retry: method arm vs replayable arm vs idempotency-header arm), `#plants-stop-at-a-held-grid`,
  `#split-guard-per-site` (moving the HTTPS/credential guard from `AuthStep` inheritance into the slot = keep a choke
  point), `#table-entry-before-tidying` (status sets, event tables), `#mismatched-pair-after-widening`
  (`Authorization` → `secretHeaders` set), `#plant-a-bypass-in-each-caller` (secret registry used by both secret check
  and redaction; deadline helper used by both transports).
- [ ] **VC `r/tests-that-bite.md`**: `#failure-path-tests-count-closes` (every failure/cancel/race path in the engine and
  adapters); `#each-axis-the-change-reads` (Retry/Redirect port: body absent/replayable/one-shot × idempotent/non; host
  name/IPv4/[IPv6] ± userinfo/port; 301/302/303/307/308; target schemes); `#unreachable-branch-deleted-not-covered`
  (#379 fold); `#transport-test-at-the-wire` (SPI v2 on both managed builders, past native defaults, `MockWebServer`
  request counts/framing); `#adapter-tested-on-every-library-route` (coroutines/Reactor/Netty routes);
  `#header-grammar-every-spelling` (Auth challenge parsing); `#bounded-test-waits` (30 s failsafe, latches, no sleeps;
  #513 not landed).
- [ ] **VC `r/claims.md`**: `#universal-claims-enumerate-every-site` (design's "never runs plugin code on transport or
  scheduler threads", "holds no thread", "costs nothing unless configured", "no per-thread current-call state anywhere"),
  `#set-claims-diff-the-set` (Breaking list, Closes list, built-in plugin list), `#probe-behaviour-claims-by-running-the-input`,
  `#external-claims-checked-at-source` (Kotlin `-jvm-default` modes — verified §0; OkHttp `RealCall.AsyncCall.run`;
  "`Thread.sleep` pins a virtual-thread carrier" **[UNVERIFIED]**; JDK `HttpClient` cancel/timeout), `#verify-the-stated-reason`,
  `#probe-the-real-external-tool` (JMH GC-profiler output parsing, R8), `#doc-names-every-outcome`, `#doc-agrees-with-itself`,
  `#tooling-claims-match-the-gate`, `#doc-verbs-match-the-body`, `#comment-references-resolve`, `#doc-code-obeys-own-rules`
  (Java and Kotlin plugin samples in docs compile; Java blocks under `src/test/java`), `#prove-safety-arguments-in-every-direction`
  (behaviour-neutral ports of Retry/Redirect/Auth: same inputs at base and head, diff results/exceptions/requests),
  `#claims-that-two-things-agree` (sync driver vs async driver), `#pr-claims-match-evidence`, `#figure-names-its-conditions`
  (allocation baselines: revision, method, machine, cores, load), `#cite-a-plant-by-its-edit`, `#comment-claims-held-by-test`
  (a benchmark claim needs a CI step that runs it).
- [ ] **VC `r/sweep-every-site.md`**: `#sweep-every-site-of-the-mechanism`, `#fix-at-the-invariants-owner`,
  `#sweep-old-name-after-rename-or-delete` (every KDoc, test name, docs page, keep rule, service file, skill naming deleted
  symbols — sizes in §0), `#old-name-grepped-as-a-substring` (`-F`, qualified spellings), `#sweep-a-design-stated-move`
  (design §14 "new runtime in a new package; classes take final names" is a design-stated move),
  `#sweep-comments-a-behaviour-change-falsifies`, `#sweep-prose-a-meaning-change-falsifies` (**`RequestOptions.timeout`
  changes meaning**: per attempt → whole call to headers), `#update-normative-docs-in-same-change`,
  `#widened-reach-sweeps-the-docs` (credential hygiene widened from a fixed header list to the secret registry).
- [ ] **VC `r/derive-never-maintain.md`**: `#no-maintained-counts-or-state-in-prose` (no "two positions", "four slots",
  "~20 contract tests", "16 shims" in KDoc/docs unless derived or revision-pinned; issue states not in prose),
  `#derive-lists-from-their-source` (Breaking list from the api diff; event list from code), `#derive-inventories-from-the-tree`
  (module tables in CLAUDE.md/README/architecture.md after deleting one module and adding `sdk-benchmarks`/`sdk-plugin-testing`),
  `#single-source-no-restatement`.
- [ ] **VC `r/toolchain.md`**: `#build-before-done` (full `./gradlew build` incl. `:sdk-shrink-test:r8Run` + root
  `:koverVerify`; needs JDK 11 + Google Maven; Test plan names what was skipped); `#jdk-gated-branch-runs-in-a-test`
  (virtual-thread paths in the contract kit and `JdkHttpTransport.close()` on 21 — until #503/#523 land, run on a second
  launcher by hand and say so); `#gate-off-only-where-it-breaks` (new modules keep detekt/ktlint/apiCheck reachable from
  `check`; the allocation gate must be reachable from `check` or be a step of the one CI job).

### A.d Public-API change rules (API `SKILL.md`, `r/api-lessons.md`)

- [ ] **API `SKILL.md` "Before writing it"** — find the recorded decision; classify binary/source/behaviour break; write for
  Java (`@JvmOverloads`, `@JvmStatic`, `@JvmName`, `@JvmSynthetic internal`; no value class or Kotlin function type).
- [ ] **`#dump-removals-listed-as-breaking`** — the Breaking section names **each** lost JVM signature with what a caller
  writes instead (#208 was faulted for "the notable ones"). → ~88 class headers in deleted packages + members +
  `sdk-async-virtualthreads` dump + 16 `$DefaultImpls` + transports' old SPI members: derive the list mechanically from
  `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^-[^-]'`, grouped by class, each with its replacement.
- [ ] **`#lost-signature-read-by-class`** — a removed line is lost unless the class re-adds same name+descriptor (only
  dropping final/abstract, widening protected, adding supertypes) or a supertype still implements it.
- [ ] **`#added-parameter-moves-default-stub`** — adding a parameter to a defaulted published function moves its `$default`
  stub (binary break) → `HttpClient.execute(request)` → `execute(request, call)`; `Sender`/`HttpPipeline.send(options=…)`.
- [ ] **`#abstract-member-breaks-implementers`** — `HttpClient`'s new abstract `execute(request, call)` breaks every
  third-party transport (source + `AbstractMethodError`) → Breaking; every later SPI addition gets a body (design §10.3).
- [ ] **`#behaviour-break-needs-bang`** — newly rejecting/throwing/failing = `!` + Breaking entry. → `RequestOptions.timeout`
  meaning; Redirect + Retry installed by default; `cancel(false)` now aborts (pipelines.md:457 said it doesn't);
  `sendAsync` without executor fails fast; secret stripping on untrusted origins; OkHttp per-host async limit gone; metrics
  need a subscriber; `HttpPipeline` no longer an `HttpClient` (#447).
- [ ] **`#throws-change-breaks-java-source`** — every `@Throws` added/dropped listed (dump shows none).
- [ ] **`#no-value-class-in-published-signatures`** — `Call`, `Order`, `RequestOptions`, `AttributeKey`,
  `EventDefinition` are plain final classes; 16 mangled members exist today (#264/#507).
- [ ] **`#java-spelling-in-the-dump`** — companion members Java calls are `public static` (`HttpPipeline.builder`,
  `Sender.of`, `Order.before/after`, plugin `ID`s, `Order.NONE`, `RequestOptions.EMPTY`, `Call.NONE`); defaulted params carry
  `@JvmOverloads` arities; a type whose Java caller sets one later field takes a `Builder`.
- [ ] **`#fun-interface-for-java-functions`** — Java-implemented parameters are `fun interface`s, never `FunctionN`. →
  Retry `retryIf`/`delay`, `TimedWait`, Idempotency key strategy (today `Function0` in the dump), event subscribers.
- [ ] **`#returned-collections-leave-the-owner-unchanged`** — `requires`, `secretHeaders`, `scopes`, `describe()` data,
  `RequestOptions` attributes: unmodifiable copies (HTTP-5, XCUT-15); test by downcast-and-mutate until #506.
- [ ] **`#dependency-scope-follows-the-abi`** — a library whose types appear in a published signature is `api(...)`. →
  `sdk-plugin-testing` exposes JUnit 5 (`HttpPluginContract` extends/annotates JUnit types) → `api(junit)`; adapters
  exposing `Flow`/`Mono`/Netty `Future` keep those `api` (#510 not landed; check by hand).
- [ ] **`#one-public-name`** — no second verb/alias (#447 `execute` vs `send`; adapters' `sendMono`/`executeMono`). →
  `HttpPipeline` keeps `send` only; `asTransport()` is the one view.
- [ ] **`#java-short-form-by-kind`** — interface short forms = overloads with bodies (default methods); class members =
  one function with defaults + `@JvmOverloads`; never companion helpers or hand-written pairs. → Kotlin forbids default
  values on overrides, so `Sender`'s short forms must be default-method overloads on the interface, which
  `HttpPipeline` inherits.
- [ ] **API `SKILL.md` "What changes with it"** — dump diff read; ServiceLoader registrations + keep rules
  (`META-INF/services`, `META-INF/proguard/*.pro`) follow any rename; JVM target changes take `!`; new published module
  `sdk-plugin-testing` applies `id("dexpace.published-module")`; unpublished `sdk-benchmarks` joins
  `apiValidation.ignoredProjects` (and stays out of the Kover aggregate).
- [ ] **CLAUDE.md "Never run `apiDump` to silence an unintentional break"** + "a regeneration that changes nothing" — plant
  a deliberate signature change and see `apiCheck` redden before trusting an unchanged dump.

### A.e Concurrency, locks, blocking, interrupts, secrets (DC rules above, plus)

- [ ] **CLAUDE.md Conventions** — `ReentrantLock` + `withLock`, never `synchronized`; blocking calls honour
  `Thread.interrupt()` (catch IE, restore flag, throw `InterruptedIOException` or add as suppressed); Java 8 bytecode.
- [ ] **ST `r/departures.md#no-synchronized-block`, `#lazy-without-a-monitor`** — no `synchronized`/`@Synchronized`; `lazy`
  only with `PUBLICATION`/`NONE` (#512). → The threadless-executor park/resume in the sync driver must use
  `LockSupport`/`ReentrantLock`/`Condition`, never monitors.
- [ ] **RV `r/concurrency.md` steps 1–6** — list every shared state with its guard (plugin instance state shared across
  calls/derived pipelines; token cache; Monitor copy-on-write lists; engine continuation hand-off); grep each new
  lock/monitor/lazy; interrupt each blocking call (`call.sleep/await/awaitUntil`, blocking backoff, transport
  `execute`, sync driver park) and assert flag + `InterruptedIOException` + non-retryable; every user-bounded loop checks
  `isInterrupted` at the top (architecture.md "Cancellation"); cancel each async call from the caller side (future,
  `Mono`/`Flux`, coroutine, Netty) **and** the native side at each stage (queued, sending, awaiting headers, streaming);
  race close vs read, double completion, callback after cancel, retry wait vs cancel; follow MDC/thread-locals across
  every new hop (design: `ContextPropagator`, save-and-restore).
- [ ] **RV `r/robustness.md` steps 1–6** — limit at N and N+1 per loop/hop/queue/retry; bound every server- or
  caller-controlled input; close every resource on success/exception/cancel/abandon, SDK's own only; throw each callee's
  exception and read what the caller gets; carry a credential through every path and read logs, `toString`, messages,
  metrics/events, redirected requests; reach each guard from every route.
- [ ] **RV `r/robustness.md#new-route-open-bugs`** — when X "works as Y does", rewrite Y's open repros into X's spelling and
  run both trees. → Paginators → `Sender` (#268, #319, #321, #237), adapters → `sendAsync` (#324, #270), side pipeline,
  `asTransport()` nesting.
- [ ] **RV `r/robustness.md#boundary-guard-read-whole`** — the trusted-origin/secret-check guard is read whole after its
  last design change, decided by a table of every order of askers × every route (redirects, retries, auth replay,
  paginator next page, side requests, `asTransport()` nesting, `trustOrigin`), each row run in both orders.
- [ ] **RV `r/correctness.md` step 4** — drive every changed behaviour through every path: sync, async, each transport, each
  adapter, a Java caller.

### A.f Style rules (ST `SKILL.md`, `r/departures.md`)

- [ ] **ST `SKILL.md` "Check a change"** — check out `styleguide`, take chapters per construct (any Kotlin: README, 01–05,
  07, 08, 14, kotlin-jvm README; classes: 06; public API/interfaces: 10 + kotlin-jvm 01; locks/executors/futures: 09 +
  kotlin-jvm 02; tests: 11; packages/modules: 12; closeables: 13; hot path: 15 + kotlin-jvm 07; log/MDC: kotlin-jvm 06;
  build/JVM target: kotlin-jvm 08); a departure is followed, not reported.
- [ ] **ST `r/departures.md#builder-or-factory-at-any-size`** — models via private ctor + `Builder` + `newBuilder()`; value
  types via factories (`RequestOptions` builder; `Order`, `AttributeKey`, `EventDefinition` factories).
- [ ] **`#java-8-modules-on-jdk-8`** — new modules (`sdk-plugin-testing`, `sdk-benchmarks`) compile Java 8 on a JDK 8
  toolchain unless they need otherwise (then CLAUDE.md's three overrides + detekt-skip discussion).
- [ ] **`#detekt-skipped-modules-reviewed`** — list changes (virtualthreads deleted); lines in `sdk-transport-jdkhttp` held to
  detekt in review.
- [ ] **`#function-length-sixty-in-review`** — engine/slot functions ≤60 lines in review (detekt allows 80).
- [ ] **`#generic-catch-in-review`** — a `catch (Throwable/Exception)` only where a requirement asks for it; today's
  justification `PIPE-29` is in a section the PR deletes → the new spec must carry the requirement that licenses the
  engine's catch-all around user code **[GAP]**.
- [ ] **`#kdoc-in-review`**, **`#kdoc-links-resolved-in-review`** — every public SPI symbol has KDoc; every `[Name]`
  resolves (no Dokka; #509).
- [ ] **`#backticked-names-in-review`**, **`#detekt-rules-off-in-review`** (`!!`, `else` on exhaustive `when`, platform
  types…), **`#wildcard-backstop-off`**.

### A.g Notable environment/tooling constraints on executing the skills here

- GraphQL refused: every `gh issue view`, `gh pr view`, `gh issue list`, `gh pr list`, `gh api graphql` command in the
  skills (closing-issue reads, sidebar probe, tracker searches, tracking-issue-state probe, scope-settled probe) needs a
  REST equivalent in this environment. This is a skill flaw worth filing per CLAUDE.md "Skills" (`skills:` title,
  `enhancement`/`documentation`) — not filed by me.
- `styleguide` submodule not initialized; the lint and the style procedure need `git submodule update --init styleguide`.

### A.h Rules that seem to conflict with "all #552 work in one PR", and how the rules resolve them

1. **One logical change / one mechanism family** (CLAUDE.md; PL `#review-each-slice-as-it-lands`). Resolution in the rules
   themselves: PL `SKILL.md` explicitly allows "one pull request, built in slices when large"; "every hunk traces to the
   change's request" — the maintainer's request is the whole #524/#552 redesign; #552 §4 ("Do these inside the named issue
   rather than as separate PRs") is a recorded decision (SH `#follow-recorded-decisions`). Residual risk: #549 (SSE parser),
   #525/#547 (build/test infrastructure) and #457 are arguably separate mechanisms — the design should justify each as a
   site of the pipeline mechanism or route it out.
2. **"File an adjacent bug; don't fix it inline"** (CLAUDE.md Filing issues) — resolved by
   PL `#found-issue-goes-to-its-mechanism` + #552's routing table; after round 2, SH `#scope-settled-by-the-second-round`.
3. **Design §14 "main never loses sync or async between phases; each phase green"** — in one PR, phases are slices, not
   merges to main. SH `#split-into-tested-commits` still wants each slice commit green; RV
   `#added-complexity-removed-or-blocked` forbids leftover copies/parallel packages at the final head.
4. **#526 spike** — "prototype discarded, not merged; findings posted on the issue" → cannot be closed by the PR's diff
   (`#closing-issue-fixed-upstream`); must run before the design is final (PL `#decisions-made-before-the-build`).
5. **#525 baseline "on today's pipeline before any refactor"** — first slice adds JMH over old code; baseline measured at
   `a204323` and committed with its conditions (VC `#figure-names-its-conditions`). #525's "gate runs on PRs that touch
   sdk-core or the transports" vs CLAUDE.md "CI is one workflow with one `build` job… add a check as a task `check` runs
   or as a step" → path-conditional step inside the one job, or always-on `check` task. JMH under `./gradlew build` cost
   needs deciding.
6. **#547 depends on #457** ("the published kit makes its JDK and JUnit majors public API"; #524: "Prerequisite: #457
   before the test kit is published") → either settle #457's matrix part in this PR (scope growth, and #457 also covers
   BOM + dependency scopes) or do not publish the kit and leave #547 open. Must be decided.
7. **CLAUDE.md/skills edits** — deleting `sdk-async-virtualthreads` and the `http.pipeline` files makes `CLAUDE.md` false
   (module table, detekt-skip list, Java-8 exceptions, package list, Architecture §5) and makes `skills_lint.py` fail (it
   holds one-word code-span paths and `Name` in `path.kt` to the tree, and requirement IDs such as `PIPE-29`/`PIPE-33` to
   `product-spec.md`). CS Upkeep: such edits need the maintainer's message or an issue filed before the work; #548 names
   only `product-spec.md`, `pipelines.md`, `architecture.md`, README package map. → Get the maintainer's explicit
   go-ahead or file a `skills: retarget skills and CLAUDE.md to the plugin model` issue **before** building; commits on
   those files take scope `skills`; run Upkeep checks; RV `#edited-rule-against-its-neighbours`, `#cut-against-mains-words`,
   `#run-prescribed-commands`, `#probe-output-holds-its-fact` then apply to the review. Also RV `r/performance.md` says
   "The repository has no benchmark harness" — false once `sdk-benchmarks` lands.
8. **Exhaustive Breaking section** (A.d) — size forces mechanical derivation.
9. **~45 closing keywords** with partial/moot/tracking distinctions (A.b closing-issues) and GraphQL-free probes.
10. **Review scale** — `#no-split-by-file`, round-1 full matrices, fresh round-2 reader, slice reviews: budget plan needed.
11. **Historical research docs** (`refs-comparison.md`, `openai-java-deep-dive.md`, `implementation-plan.md`,
    `docs/superpowers/specs/2026-05-14-transport-layer-design.md`) name deleted symbols; VC
    `#sweep-old-name-after-rename-or-delete` demands rewriting "every docs/ page", while CLAUDE.md "Derive counts… name the
    revision it was true at" offers revision-pinning → decide per doc (rewrite vs pin) once.

---

## B. Current-architecture docs: facts and verdicts the redesign must respect or explicitly overturn

Legend: **RESPECT** = design keeps it; **OVERTURN** = design reverses it and the rewrite must say so with reasons;
**AMEND** = keep the intent, change the wording/mechanism; **DECIDE** = design text does not settle it.

### B.1 `docs/pipelines.md`

| # | Heading (lines) | Fact / verdict | Status |
|---|---|---|---|
| 1 | Orientation (6–10) | Two layers: recovery `pipeline` + stage `http.pipeline` | OVERTURN (both deleted; doc rewritten, #548) |
| 2 | Context Flow (131–153) | `DispatchContext → RequestContext → ExchangeContext` promotion | OVERTURN (`Call`, #444) |
| 3 | RecoveryChain "Key correctness invariant" (359–366) | Every exception from a request step, transport or response step reaches recovery; a pre-transport throw never bypasses it (Airbyte defect fixed) | DECIDE: does an `onRequest`/interceptor throw reach the same position's `onFailure`? Preserve the property or overturn explicitly (also refs-comparison:132) |
| 4 | Close ownership (241–262) | A step that discards a `Success` response owns closing it; pipeline closes only on throw | RESPECT (design §7.3; plus engine closes superseded responses on re-send) |
| 5 | Retry (371–408) | Eligibility: with body ⇒ replayable; body-less ⇒ method ∈ retryable methods; body-less POST never resent (396–403). Waits use `ScheduledExecutorService` + `CompletableFuture.get`, "never `Thread.sleep`, so virtual-thread carriers can unmount" (405–408); interrupt ⇒ restore, cancel scheduled future, `InterruptedIOException` | AMEND/DECIDE: design "retry-safety by method or by replayable body, and a request carrying the configured idempotency header counts as idempotent" widens eligibility (body-less POST + idempotency key now retried) → spec amendment + `!`; no-scheduler blocking wait must satisfy RETRY-26 |
| 6 | RetrySettings (410–439) | Defaults 30 s/200 ms/×2.0/8 s/3 attempts/0.2 jitter; statuses {408,429,500,502,503,504}; methods {GET,HEAD,OPTIONS,PUT,DELETE}; one `BackoffCalculator`; `maxRetries`=2 ≡ `maxAttempts`=3; only difference: stage step has no `totalTimeout` | DECIDE once in Retry plugin (`maxRetries` name kept, design §6.1); deep-dive A18 claims divergences — check at source |
| 7 | Async Dispatch (441–464) | `toAsync`: `cancel(true)` interrupts worker; `cancel(false)` does **not** interrupt | OVERTURN (design §7.4: any external completion aborts the call) → behaviour break |
| 8 | Functional Interfaces (468–488); Immutable Pipeline State (490–503) | `fun interface` steps; immutable requests/pipelines shareable across threads | RESPECT |
| 9 | Step Ordering (505–522) | "No automatic dependency resolution or topological sorting" | OVERTURN (hapi before/after + `requires`, topo sort in `build()`) |
| 10 | Why ordered stages, not nested decorators (524–581) | Verdict for stages: deterministic inspectable order (538–550), pillar exactly-one (551–560), sync/async share ordering (561–566); cost: `next.copy()` re-drive contract (568–581) | OVERTURN in part: interceptors nest, `Chain.proceed` re-callable (#443 removes the cost); KEEP exactly-one as runtime-owned slots; inspectability → `describe()`; mirroring → one engine |

### B.2 `docs/architecture.md`

| # | Heading (lines) | Fact / verdict | Status |
|---|---|---|---|
| 1 | Design Philosophy #1, #3 (41–67; 53–55) | Zero-dep core; "concurrency-model agnostic… No coroutines or reactive types leak into the core API" | RESPECT: `suspend` engine stays internal (stdlib intrinsics only); no `Continuation` in any `sdk-core` dump signature — a probe-able claim |
| 2 | Module Structure (69–132) | Lists `sdk-async-virtualthreads` (21), `http/context`, `pipeline` | AMEND (derive from `settings.gradle.kts`) |
| 3 | Context System (231–251) | `callKey`, `ContextStore` | OVERTURN (#444) |
| 4 | Pipeline Architecture (253–320) | stage runtime + recovery layer | OVERTURN |
| 5 | Client Interface (322–350) | `fun interface HttpClient : AutoCloseable { execute(Request) }`, no-op `close()`; transports implement `HttpClient`+`AsyncHttpClient`; BYO never closed | AMEND (SPI v2 `execute(request, call)` + optional `executeAsync`); RESPECT `AutoCloseable` + ownership |
| 6 | Pagination (352–371) | `Paginator` over `HttpClient`, `AsyncPaginator` over `AsyncHttpClient`; `forEachPageAsync` page valid only in callback; `maxPages` | AMEND (`Sender`, #539); RESPECT caps/close rules |
| 7 | Instrumentation (415–433); Log correlation (435–437) | `Meter`/`LongCounter`/`DoubleHistogram` + Noop in core; MDC per-thread, propagate explicitly | DECIDE whether metric interfaces stay in core after #545 (affects #366); AMEND MDC via `ContextPropagator` |
| 8 | Zero Dependencies (510–529) | "No coroutines: the core exposes blocking calls…" | AMEND wording (internal stdlib coroutine intrinsics; still no kotlinx) |
| 9 | Cross-Compile Toolchain Discipline (541–591) | Non-8 modules override `jvmToolchain`, `java {}` block and `jvmTarget` together; root sets `JVM_1_8`; `--release` guard only if toolchains unify | RESPECT for any new module; AMEND module list (virtualthreads gone) |
| 10 | Virtual Thread Safety (636–647); Internal Visibility (649–661) | `ReentrantLock`; adapters expose one public entry point | RESPECT (engine park/resume monitor-free; adapter entry points stay single) |
| 11 | Cancellation (663–696) | Uniform convention: catch IE, restore, `InterruptedIOException`, non-retryable; user-bounded loops check `isInterrupted`. Claim (689–691): coroutine callers in `withContext(Dispatchers.IO)` get cancellation "for free — Job cancellation interrupts the blocked thread" | RESPECT convention; claim likely false (kotlinx cancellation does not interrupt threads without `runInterruptible`; styleguide kotlin-jvm 2.8 says so) **[UNVERIFIED]** → rewrite; design §7.4 `Call` cancellation (flags → `onAbort` → interrupt → resume) supersedes |
| 12 | Lifecycle (698–746) | Transport `close()` idempotent (CAS), ownership-aware, interrupt-safe, best-effort | RESPECT; pipeline itself owns nothing/no `close()` (design §6.1) |
| 13 | Leak Detection (748–818) | Mentions `ContextStore` holding request/response strongly (CTX-19, 807) and a "process-wide retry scheduler… never shut down" (783–784) | AMEND (both disappear with the redesign) |

### B.3 `docs/http-body-logging-and-concurrency.md`

| # | Heading (lines) | Fact / verdict | Status |
|---|---|---|---|
| 1 | RequestBody (58–90) | One-shot bodies throw `IllegalStateException` on second `writeTo`; call `toReplayable()` before `writeTo` when retries may be needed | RESPECT guard; but SDK resend paths must decline first (DC `#one-shot-body-written-once`) |
| 2 | LoggableRequestBody tee-write (140–178) + TeeSink `tapLimit` (305–323) | Tee on write, bounded tap, wire body never truncated; `FileRequestBody` streams zero-copy | RESPECT; DECIDE how BODY-level request logging coexists with design §7.3 "requests are not wrapped, so the FileRequestBody fast path survives" (#453 partial) |
| 3 | LoggableResponseBody bounded capture (180–242); "Why bound the capture rather than always drain?" (219–238) | Verdict: tee-read rejected because an unread body logs nothing; drain a bounded prefix eagerly | OVERTURN (design §7.3 / #448: record as the caller reads; read-ahead preview opt-in, BODY level, known bounded size only, never `text/event-stream`/unknown length) → BODY §6.6 amended |
| 4 | Logged body size (244–281) | Async step skips capture for `contentLength() < 0`; sync step drains unknown-length too (279) | OVERTURN (one engine, one rule) |
| 5 | Concurrency Design (337–456) | `ReentrantLock` + double-checked volatile; "Why not coroutine Mutex — kotlinx in core would force it on Java consumers" (442–456) | RESPECT (no kotlinx in core); AMEND mention of `sdk-async-virtualthreads` (454) |

### B.4 `docs/refs-comparison.md`

| # | Heading (lines) | Verdict | Status |
|---|---|---|---|
| 1 | HTTP Transport SPI (75–90) | `execute(Request): Response` "Right shape"; twin sync/async SPIs = duplicated hierarchies; reject `ServiceLoader` transport discovery (89) | AMEND (one SPI kept, widened with `Call`); RESPECT one-SPI and no ServiceLoader for transports/plugins |
| 2 | Pipeline / Middleware (109–132) | Airbyte hook taxonomy mapped; **"No `chain.proceed(...)` looping"** (131); **"All exceptions funnel through one path"** (132) | OVERTURN 131 (re-callable `Chain.proceed`, #443); DECIDE 132 (see B.1-3) |
| 3 | Retry & Backoff rules (150–155) | (1) idempotency-aware eligibility; (2) "`ScheduledExecutorService` for delay, never `Thread.sleep`… pins virtual thread carriers" (153); (3) restore interrupt; (4) retry as a pipeline step, not a transport interceptor (155) | RESPECT 1,3,4; 2 AMEND: no default scheduler ⇒ blocking wait must still be interruptible and non-pinning (RETRY-26); the "Thread.sleep pins" premise **[UNVERIFIED]** (JDK 21 virtual-thread sleep parks) |
| 4 | Auth (157–183) | `synchronized` around network calls is an anti-pattern; `ReentrantLock` + coalescing future (175); per-call auth override worth adding (183) | RESPECT (single-flight, refresh-ahead); adopted via `RequestOptions.security` |
| 5 | Idempotency (185–194) | Key for POST/PUT/PATCH; caller header wins; pluggable key strategy | RESPECT behaviour; strategy becomes a `fun interface` (today `Function0`) → Breaking |
| 6 | Instrumentation (264–283) | gax-style named event vocabulary is the gold standard; `HttpTracer` events + `Meter` seam ship | DECIDE relation of `HttpTracer` events vs new `EventDefinition`s (one vocabulary, API `#one-public-name`) |
| 7 | Async Adapters (285–290) | Never invent a future type; one core + per-flavour adapters; Expedia's twin SPIs = 90 % duplication | RESPECT (CompletableFuture pivot; `AsyncHttpClient` deleted) |
| 8 | Configuration & Lifecycle (292–301) | Distinguish user-supplied vs SDK-owned resources | RESPECT (pipeline owns nothing) |
| 9 | Where We Already Lead #6 (320) | Response logging "eager-buffer-then-peek… preserves streaming semantics" | OVERTURN (#448) |
| 10 | Feature Backlog Remaining #1 (349) | OAuth2 coalesced refresh + 401 eviction; per-call auth override "via `RequestContext`" | AMEND (token credential #463 partial; per-call via `RequestOptions`/`Call`) |
| 11 | What to Avoid (432–460) | #8 `Thread.sleep` in retry loops; #9 `synchronized` around network calls; #12 inventing a future type; #16 ServiceLoader transport discovery; #18 eager-buffering request bodies when logging; #19 shipping seams not implemented end-to-end; #24 duplicate sync/async hierarchies | RESPECT all; #19 constrains optional seams (connection events, Monitor async, `requiresSdk`) |

### B.5 `docs/openai-java-deep-dive.md`

| # | Section (line) | Verdict | Status |
|---|---|---|---|
| 1 | Exec summary #5 (23) | "Per-call options channel on the context chain — **never on the transport SPI**; keep `HttpClient`/`AsyncHttpClient` single-method fun interfaces" | OVERTURN (`execute(request, call)`; the transport reads `call.remaining()`); state why (#458 partial, #455) |
| 2 | Appendix §3 (451) | Per-call options: "lead with option (1): `RequestOptions` carried inside `Request`… preserves the 1-arg transport SPI… Do not widen the transport SPI" | OVERTURN explicitly |
| 3 | Exec #10 (28); §4 Do-not-adopt #3 (137); Theme C (44–47) | Don't mirror the frozen decorator stack; our stage pipeline with exactly-one is "strictly better"; don't move concerns into pre-wrapped clients | OVERTURN in part (interceptors + `asTransport()` nesting) while keeping exactly-one slots — say so |
| 4 | A7 (80); §9 (925–928) | Per-call options on `RequestContext`; per-field null-coalescing `applyDefaults` with nested overlay; per-concern config, reject god-object `ClientOptions` | AMEND (home = `RequestOptions`/`Call`; keep per-field merge; per-concern plugins) |
| 5 | A11 (84); §5 (627, 615) | Async retry reusing the `dexpace-retry-scheduler`; iterative re-arm, not `thenCompose` recursion; async time seam | OVERTURN (one engine; scheduler optional, caller-supplied); KEEP "no unbounded recursion" for the engine |
| 6 | §5 (633) | "Process-wide daemon scheduler… validates our design; document it" | OVERTURN (no default pool; SEAM-18 kept) |
| 7 | A12 (85); §13 (1196–1199) | Async bearer auth, background (refresh-ahead) refresh, single-flight compare-and-clear, reuse `Futures.unwrap`; 401 eviction via in-step hook preferred over throw-retryable (non-idempotent POST) | RESPECT (`authenticateAsync`, refresh-ahead, `onChallenge` single replay gated by replayability) |
| 8 | A14 (87); §11 (1061, 1073) | Async pagination iterative, keep `maxPages` + per-page close; one pagination stack | RESPECT (paginators over `Sender`) |
| 9 | A15 (88); §7 (793–802) | `SseStream : AutoCloseable`; dependency-free async push contract; real backpressure in Reactor | AMEND (push parser #549, pull-based `Flux.generate` #324, `Flow` in coroutines) |
| 10 | A18 (91); §5 (630) | Unify divergent retry defaults/backoff; pick one 408 stance | DECIDE once in Retry plugin |
| 11 | A21 (94); §5 (624); §16 (1413–1416) | Per-phase `Timeout` value type orthogonal to retry; per-request timeout needs an SPI decision; OkHttp: do not rebuild the client per call unless an override is present | AMEND (call/attempt timeouts to headers; transports' idle timeouts govern bodies); transports must bound per call without per-call client rebuilds when nothing is configured (perf rule §10.2) |
| 12 | §3 appendix (442) vs §5 ahead (193) | "`DefaultRetryStep` uses `Thread.sleep` and pins Loom carriers" vs "Loom-correct waiting… `DefaultRetryStep.kt:509`" — the doc contradicts itself; RETRY-26 reference says the stage stack "performs an interruptible sleep that unmounts a virtual-thread carrier" | **[UNVERIFIED]** probe on JDK 21 before relying on either |
| 13 | §4 Do-not-adopt #5 (141), #8–#11 (147–153); §5 ahead (191–193) | No `Thread.sleep`/`Timer` retry; symmetric jitter; clamp `Retry-After` (365 days + deadline); catch `DateTimeException`; method-aware eligibility; total-timeout with per-attempt shrinking; suppressed-exception trail | RESPECT (copy the retry math, RETRY-20/25/27) |
| 14 | A24 (97) | Optional neutral retry-count header | Not in design (state as out of scope or drop) |

---

## C. Style guide (`styleguide` @ `d83f04a`)

- **Priorities** (`kotlin/README.md` §"Style Priorities", 9–17): Clarity > Simplicity > Concision > Maintainability >
  Consistency; consistency is a tiebreaker, never an override. Design goals (47–49): correctness > performance > DX.
  Philosophy (51–69): bound everything (#9), 60-line functions (#7), assert aggressively (#8), no global mutable state
  (#4), `internal` aggressively, `@RequiresOptIn` for experimental (#15). "Applying Style Changes" (88–90): never mix two
  styles in one package — relevant to the old/new runtime coexisting in slices.
- **10.1** `internal` default; **10.2** small interfaces sized to the consumer, no anticipatory methods (tension with the
  large `Call` surface — each member needs a consumer); **10.3** `fun interface` for single-method interfaces consumed as
  lambdas, plain `interface` when part of a richer contract (`HttpPlugin`, `Authenticator`, `HttpClient` with defaults);
  Java sees a plain SAM; **10.6** defaults < builders < overload chains (repo departs: builders for models);
  **10.7** `@RequiresOptIn` for experimental/delicate API (candidate for anything not yet stable in the SPI);
  **10.8** explicit return types; **10.9** stable identifiers / deprecate renames (pre-1.0 removal allowed by design §3);
  **10.10** composed transformations as steps + fold, not `open` hooks on abstract bases (design removes the six pillar
  bases and `protected open` retry hooks — aligned); **10.11** `suspend`/`Flow` in a public API commits to coroutine
  callers; provide `CompletableFuture` for Java (core exposes none; adapters do); **10.12** no mutable types in public API.
- **kotlin-jvm 01 Java interop**: **1.1** `@JvmStatic` on companion factories Java uses; **1.2** `@JvmOverloads` on
  default-arg functions Java calls (verify with `javap -p`; overrides cannot declare defaults); **1.3** `@JvmField` only
  where Java needs a real field (constants like `Order.NONE`, plugin `ID`s are the legitimate case); **1.4** `@JvmName` for
  clashes; **1.5** `@file:JvmName` for files with public top-level functions Java calls (adapter extension functions);
  **1.6** pin platform types at the boundary; **1.8** `@Throws` on functions designed for Java to catch (every SPI method
  that throws `IOException`); **1.9** never make Java reach `internal` by mangled name; **1.10** interface default methods:
  `-Xjvm-default=all` for new modules, **`all-compatibility` for published libraries** → design §10.3 picks the
  no-`DefaultImpls` mode (`-jvm-default=no-compatibility` in Kotlin 2.4, §0) for published modules: a departure from 1.10's
  library advice, to be argued in the PR (RV `r/consistency.md#match-the-codebase`) and listed as a binary break.
- **kotlin/07 7.14** prefer `fun interface` for SAM conversion; **kotlin/05 5.8** `vararg` only when call sites vary
  (`Order.before(vararg ids)` fits; never varargs of lambdas per design §10.3).
- **kotlin/09 & kotlin-jvm/02**: 9.4 cancellation cooperative; 9.9 `Mutex`/atomics (repo departs: `ReentrantLock`); 9.12
  bound producers; kotlin-jvm 2.5 `CompletableFuture` bridges for Java with an owning scope (no `GlobalScope.future`);
  2.7 MDC explicit propagation; 2.8 cancellation does not cross thread boundaries (`runInterruptible` for blocking work in
  the coroutines adapter).
- **kotlin/13**: 13.1 `use {}`; 13.4 bound pools; 13.7 document `Closeable` lifecycle; 13.8 bounded critical sections (never
  hold a lock across a token fetch).
- **kotlin/14**: 14.1 KDoc on every public symbol; 14.6 `@throws`; 14.9 links (no Dokka here); 14.11 `@Deprecated` with
  `ReplaceWith`.
- **kotlin/08**: 8.3/8.4/8.5/8.7/8.8 — exceptions for external faults, `require`/`check`/`error`, wrap at module
  boundaries, `runCatching` only at adapter boundaries, messages with context.
- **kotlin/11**: table-driven tests (design §15 retry tests), injected time (`PluginHarness` fake clock), no `Thread.sleep`.
- **kotlin/15**: 15.6 know allocations; 15.9 profile before optimizing; 15.11 coroutine overhead cheap, not free (design's
  accepted sync-path margin).

---

## D. Most likely violations by a naive single-PR plan (ranked)

1. CLAUDE.md/skills edited without authorization; skills lint red on deleted paths/IDs (A.h-7).
2. Breaking section listing "notable" removals instead of every lost signature, `@Throws` and behaviour change (A.d).
3. Closing partial/tracking/spike issues by keyword, or one keyword for a list; sidebar links left (A.b closing-issues).
4. Title over 65 chars at #553; scope on a multi-module title; commit bodies not standing on `main`.
5. Design decisions left to the builder (§16) and order rules with two readings (A.a PL rules).
6. Trusted origin = `send()` argument re-opens #268 through `Sender` paginators (A.a credentials rule).
7. One-shot body resend relying on the consume-once guard (A.a).
8. Spec rewritten without per-sentence probes; CFG-18/RETRY-26 vs blocking backoff unaddressed.
9. Prose counts copied from the design (`~4,400`, `16`, `~20`) instead of derived at `a204323`.
10. Plans/designs committed under `docs/superpowers/` tripping the scope probe.
