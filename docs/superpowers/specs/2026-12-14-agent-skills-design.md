# Agent skills and the morphic work process for java-sdk — design

Base: `main` at `941cb74`. Written 2026-12-14.

## Intent

Bring `dexpace/morphic`'s way of working into java-sdk: its standards and the machinery that
carries them.

- **Standards.** Correctness comes first. A PR opens with zero known nits. A claim is proved by
  running something that could disagree, not by reading. Review goes in rounds until nothing is left
  to find. Each lesson is kept once, in its strongest form, where the next person is when it applies.
- **Machinery.** The process sections of `CLAUDE.md`, repository skills under `.claude/skills`, and
  the scripts and lint that hold those skills to their format and to the tree.

**Why.** Agent sessions here should meet morphic's bar. The December sweep filed 248 issues
labelled `sweep-2026-12`. That count shows what the current process lets through to `main`.

## Goals

- An agent loads the right rules when they apply, by a skill's trigger, as in morphic.
- Format, limits and upkeep match morphic's, so one system serves both repos.
- Every rule rests on evidence an outsider can check: a java-sdk issue or PR. A rule that doesn't
  depend on the language may cite a `dexpace/morphic` one instead (see "Morphic rules carried
  over").
- Every rule's Probe runs in java-sdk.

## Non-goals

- Fixing any sweep issue. The mining reads them; it changes no product code.
- Porting morphic's domain skills (`morphic-changing-the-ir`, `morphic-openapi-compiler`) or its
  performance skill. java-sdk has no benchmark harness, so that skill has nothing to measure with.
- Installing the org's `dexpace/styleguide` plugin skills. Morphic reads the chapters directly,
  because the org digest contradicts the repo in places, and this design does the same.
- Changing CI.
- Moving or un-tracking the existing `docs/superpowers/specs/2026-05-14-transport-layer-design.md`.

## Anti-goals (failure even if it works)

- A rule that rests on a mistake java-sdk never made, imported for completeness.
- A rule whose Probe can't run here: one that names `go test`, `make gate` or a Go file.
- A description that summarises what a skill does instead of saying when to load it.
- One lesson written in two places.
- A skill that restates or contradicts `CLAUDE.md`, which would make two sources of truth.

## Constraints

- **Morphic's limits, verbatim** (`morphic-curating-skills`, "Limits" and
  `references/rule-format.md`):
  - A `SKILL.md` body is at most 500 words.
  - A description is at most 500 characters, starts "Use when", and says when to load the skill,
    never what it does.
  - Other frontmatter follows `https://agentskills.io/specification`.
  - A reference file is at most 4,000 words.
  - A rule is at most 150 words, counted by `wc -w`, heading and key included. It has a one-line
    heading, a backticked stable key, and **Rule**, **Why** and **Probe** bullets.
  - Rules carry no narrative, no dates, no first person, and no count that a command beside it
    doesn't derive.
- **Scripts** are executable Python 3.14, standard library only, with a PEP 723 block and a
  `test_<name>.py` beside each one.
- **Paths** start at the repository root and sit in code spans.
- **Merge settings match morphic's.** java-sdk's squash title is `COMMIT_OR_PR_TITLE` and its squash
  message is `COMMIT_MESSAGES` (`gh api repos/dexpace/java-sdk --jq .squash_merge_commit_title`).
  Morphic's rules on subjects, the appended ` (#N)` and branch rewriting therefore hold here
  unchanged.
- **Antigravity reads at most 24,000 bytes of a rule file.** `CLAUDE.md` is 11,506 bytes today. A
  faithful port of the sections below takes it past that limit, as morphic's 63 KB `CLAUDE.md`
  already is. `AGENTS.md` therefore points to `CLAUDE.md` instead of including it, and tells the
  agent to read it in full. The limit doesn't bind `CLAUDE.md`, so the sections port in full.

## Approaches (where the rules' evidence comes from)

- **(a) Earned here.** Port the whole framework, but seed rules only where java-sdk's own record
  shows the lesson. A process rule that doesn't depend on the language may cite morphic's evidence.
- **(b) Carried over.** Translate every morphic process rule to Kotlin and Gradle, citing
  `dexpace/morphic#N`.

**Picked by the maintainer: (a).** Option (b) would fill the skills with rules about mistakes this
repo never made. That works against morphic's own premise: a rule records a lesson its repository
learned, and the Why proves it.

## What gets built

### 1. `CLAUDE.md`

Add these sections, adapted from morphic's `CLAUDE.md` with Kotlin and Gradle wording. Where
morphic illustrates a rule with a morphic incident, use a java-sdk incident in its place, or keep
the principle with no example.

- **The spec is in charge** (adapted from morphic's "The documents are the spec — read them
  first"). `docs/product-spec.md` is normative for java-sdk's behaviour:
  - Code that disagrees with a requirement is a defect in the code.
  - The exception is a contradiction an issue records (#338 lists the current ones). There the
    issue decides until the spec is fixed.
  - A change that alters a requirement's behaviour amends that requirement in the same PR, and
    takes `!` when it breaks.
  - Rules, reviews and issues cite a requirement by its ID (`RETRY-7`) with the file
    (`docs/product-spec.md`).
  - `CLAUDE.md`'s list of `docs/` gains the spec, first.
- **Correctness comes first.** Correctness outranks every other quality. "The result a consumer
  should get" is the spec's requirement where one exists. Style concerns resolve in the order of
  the Kotlin styleguide's README; the builder checks that order in `styleguide/kotlin/README.md`.
- **Commits & pull requests.**
  - Zero nits, zero flaws.
  - Review the final state, not an intermediate one.
  - State a deliberate limitation where the next reader will reach it.
  - Search the tracker for a recorded decision before settling one as a side effect.
  - Verify by executing, with all of morphic's sub-rules: probe, don't read; check a fact where it
    happens; break what a test claims to catch; a regeneration that changes nothing looks like a
    broken update; a check that runs isn't a check that reaches; scope a result narrowly and a
    defect widely; derive counts, never maintain them.
  - Conventional Commits, with a budget for the appended ` (#N)`.
  - Never rewrite a pushed branch.
  - The PR body has Summary, Test plan, and Breaking when the change breaks.
  - Review a PR as soon as it opens.
  - Titles and bodies are human-framed.
- **Filing issues.** Port morphic's section: search first, then a Problem / Cause / Direction /
  Out of scope body, and labels set by hand. Map it to java-sdk's existing label set
  (`gh label list -R dexpace/java-sdk --limit 100`) and invent no labels.
  - Morphic's Priority subsection isn't ported: its tiers are measured against a golden spec that
    java-sdk lacks.
  - In its place, a defect carries one `severity:` label, defined by the label's description and
    ranked by what a consumer of the SDK sees.
  - A non-defect (enhancement, design, tech-debt, tests, build) carries no severity.
- **Repository rules.**
  - Branches are named `type/short-desc`.
  - CI is one workflow with one `build` job (`.github/workflows/ci.yml`); a new check is a step of
    that job.
- **Skills.** Say where the skills live and how to list them
  (`grep '^description:' .claude/skills/*/SKILL.md`). Name no skill list, since a list in prose
  drifts from the directory.
- **Replace** the existing one-line "Commit style" convention with the section above.

**Consequences of adopting morphic's standards, written in as such:**

- **AI attribution stays allowed** (the maintainer's decision, departing from morphic).
  - Commits and PRs may carry the attribution lines a tool adds: a `Co-Authored-By:` trailer naming
    the model, a `Claude-Session:` trailer, and a "Generated with Claude Code" footer with its
    session link.
  - Morphic's other "human-framed" rules still hold: no scratch or session artifacts in prose ("the
    brief", "subagent", "scratchpad"), no personal paths, no internal finding IDs, and no
    "remediation" or "audit sweep" framing.
  - `CLAUDE.md` states the departure in one line, so a later port from morphic doesn't reimport
    the ban.
- **No `merge:` prefix.** Merging `main` into a branch is a plain merge commit, which the subject
  check skips. java-sdk's history has 8 `merge:` subjects; they stay.
- **Commit scope** is the Gradle module directory with `sdk-` dropped (`core`, `transport-okhttp`,
  `serde-jackson`), or omitted when the change spans modules. It is optional, as in morphic.
  java-sdk's history has no scoped subjects, so nothing conflicts.

### 2. `AGENTS.md`, `.agents/skills.json`, `.gitignore`

- **`AGENTS.md`** (new): morphic's text, adapted. It points to `CLAUDE.md` and says where skills
  live.
- **`.agents/skills.json`** (new): `{"entries":[{"path":".claude/skills"}]}`, so Antigravity reads
  the same skills in place.
- **`.gitignore`**: replace `.claude/worktrees/` with `.claude/*` and `!.claude/skills/`, keeping
  morphic's comment explaining the exception. Add `.claude/skills/.gitignore` holding
  `__pycache__/`.

### 3. The eight skills

Skills are named `java-sdk-<gerund phrase>`. Each `SKILL.md` is an index: its trigger, the steps
or tables that point at keyed rules, and a References list whose topic lines cover every rule in
each file. Each skill mirrors its morphic counterpart's structure, with every morphic-specific row
removed or replaced.

| Skill | Fires when | Morphic counterpart | References |
|---|---|---|---|
| `java-sdk-curating-skills` | work taught a lesson; editing `CLAUDE.md`, `AGENTS.md` or `.claude/skills` | `morphic-curating-skills` | `rule-format.md`, `recorded-lessons.md` |
| `java-sdk-planning-work` | scoping a change that closes several issues; a tracker, design or handoff; parallel parts | `morphic-planning-work` | `large-changes.md` |
| `java-sdk-shipping-prs` | committing; writing a commit message or PR text; opening or updating a PR; merging `main` in | `morphic-shipping-prs` | `commits-and-prs.md`, `closing-issues.md`, `merging-main.md` |
| `java-sdk-reviewing-prs` | reviewing a PR, branch or range; before a first push; right after opening a PR | `morphic-reviewing-prs` | one file per angle, plus `rounds.md`, `later-rounds.md`, `readers.md` |
| `java-sdk-verifying-changes` | writing or changing a test; fixing a defect; claiming a test catches something; stating a count or an every/never claim; before calling done | `morphic-verifying-changes` | `claims.md`, `tests-that-bite.md`, `mutation.md`, `sweep-every-site.md`, `derive-never-maintain.md`, `toolchain.md` |
| `java-sdk-designing-code` | writing or restructuring production Kotlin: a type, builder, step, SPI, lock, limit, or blocking call | `morphic-designing-code` | `design-rules.md`, `deciding-once.md` if earned |
| `java-sdk-checking-style` | checking Kotlin against the org styleguide; a review's developer-experience or consistency angle | `morphic-checking-style` | `departures.md` |
| `java-sdk-changing-the-public-api` | changing a public or protected declaration in a published module, `api/*.api`, an `@Jvm*` annotation, an SPI interface, or a module's JVM target | `morphic-changing-the-ir` (the ABI role) | `api-lessons.md` |

The skills differ from their morphic counterparts in these ways:

- **`java-sdk-shipping-prs`**:
  - *Before push*, it gates by exit status, in one command:
    - the leak grep (below);
    - `ktlintCheck`, `detekt` and `apiCheck` on the touched modules;
    - the curating skill's upkeep checks;
    - `subjects.py`;
    - then `git push`.
  - The full `./gradlew build` belongs to "before calling done" in the verifying skill, as morphic
    puts `make gate` there.
  - The leak grep keeps morphic's AI, session and personal-path patterns. It adds one for internal
    finding IDs: the sweep used IDs such as `G-A4` in issue cross-links.
- **`java-sdk-reviewing-prs`** keeps morphic's twelve-angle shape and swaps two angles for
  java-sdk's risks:
  - **Fidelity becomes `conformance`.** Each touched behaviour is checked against the
    `docs/product-spec.md` requirements it falls under, by ID, at every position and spelling. Where
    the spec defers to an external text (RFC 9110/7235, WHATWG SSE, RFC 7578 multipart), it is
    also checked against that text. The correctness angle's "due result" is likewise the spec's
    requirement.
  - **Determinism becomes `concurrency`.** Thread-safety, `ReentrantLock` use, honouring
    `Thread.interrupt()`, cancellation in both directions across the async adapters, and ordering.
  - **`contract`** attacks the public API, binary compatibility, Java callers, the SPIs, and the
    JVM target per module.
  - The rest keep morphic's names: correctness, robustness, design, reuse, testing, performance,
    developer-experience, consistency, claims-and-process.
  - Each angle file opens with what the angle attacks and how to fill its matrix. That part is
    framework and needs no Why. It then holds the rules earned for that angle.
- **`java-sdk-verifying-changes`**' claim → probe table is rewritten for Gradle:
  - *test T catches defect D*: plant D in a throwaway worktree and run
    `./gradlew :<module>:test --tests '<FQCN>'`.
  - *this guard matters*: force each side of the condition.
  - *no regression against main*: each new test fails on `main`.
  - *Java 8 bytecode*: `javap -v` shows major version 52 on a Java-8 module's classes.
  - *coverage*: Kover per class, not the aggregate.
  - *cancellation or interrupt honoured*: a test interrupts the blocked call.
  - *thread-safe*: a concurrent test that fails with the lock removed.
  - *a count*: derived by a command that names its revision.
  - Morphic's `sweep.py` isn't ported, since java-sdk has no spec corpus to sweep.
- **`java-sdk-checking-style`** reads the chapters from the `styleguide` submodule
  (`styleguide/kotlin/`, `styleguide/kotlin-jvm/`; `git submodule update --init styleguide`), not
  over the API. Its chapter table maps what a change adds to the Kotlin chapter numbers.
  `departures.md` records where `config/detekt.yml`, `.editorconfig` and `CLAUDE.md` depart from
  the guide, and which rules the tools leave to review.
- **`java-sdk-changing-the-public-api`** gathers:
  - the `apiCheck`/`apiDump` discipline;
  - `!` in the subject and a Breaking section in the PR;
  - checking a change from a Java caller (`@JvmOverloads`, `@JvmStatic`, `@JvmSynthetic`);
  - binary versus source compatibility, including a method added to an interface that Java code
    implements;
  - `ServiceLoader` SPI registration;
  - the three-part JVM-target override.

  Its rules are earned from java-sdk's breaking PRs (`git log --format=%s | grep -E '^[a-z]+!:'`).

**A ninth skill** is added only when mined rules of one domain (transports, SSE, pagination) have no
trigger among the eight. The PR body then names the skill and the rules that forced it.

### 4. Scripts

- **`java-sdk-curating-skills/scripts/skills_lint.py`**, ported from morphic's along with its tests.
  - *Keeps:* frontmatter shape, the word and character caps, the "Use when" description form, rule
    shape and the 150-word cap, every `references/<file>.md#<key>` citation naming a rule that
    exists (in `.claude`, `CLAUDE.md`, `AGENTS.md` and `docs`), every path in a code span existing
    in the tree, no `$` before a digit in a `SKILL.md` body, and script shape (shebang, PEP 723
    block, a test beside each).
  - *Drops:* the Go declaration checks, diagnostic-code matching and Go-toolchain source lookup.
  - *Replaces* the Go-name check with a Kotlin one: a name spelled `Name` in `path/to/File.kt` must
    be declared in that file by `fun`, `class`, `interface`, `object`, `val`, `var`, `typealias`
    or an enum entry.
- **`java-sdk-shipping-prs/scripts/subjects.py`**, ported from morphic's along with its tests. Its
  accepted types are the ones `CLAUDE.md` lists, and it hard-codes no repository name.
- **The lint also checks requirement IDs.** Every ID a skill cites (`PREFIX-N` next to
  `docs/product-spec.md`) must be defined in the spec.
- **The leak grep** stays inline in the shipping `SKILL.md`, as in morphic.
  - It drops morphic's attribution patterns (`co-authored-by: … claude`, `generated with … claude`,
    `claude.ai/` and `claude.com/` links). Before that, it removes the attribution lines themselves
    (the `Co-Authored-By:` and `Claude-Session:` trailers, and the "Generated with Claude Code"
    footer with its session link), so a session link inside them isn't flagged.
  - It keeps every other morphic pattern.
  - Its internal-ID pattern
  must flag the sweep's IDs (`G-A4`, `S-X9`, `B0`) without flagging the spec's requirement IDs
  (`SSE-16`, `NFR-2`), which both appear in issue bodies. The builder checks both cases against
  real issue text.
- **No gate runs the scripts or the lint**, as in morphic. The curating skill's upkeep and the
  shipping pre-push run them.

### 5. Mining java-sdk's record

**Sources:**
- every issue in any state (`gh issue list -R dexpace/java-sdk --state all --limit 1000`), the
  `sweep-2026-12` ones included;
- decision issues #471–#474 and tracker #475;
- the tracked `AUDIT.md`;
- every merged PR's body, and every `fix:` and `fix!:` commit on `main` with its body.

The repo has almost no PR review comments, so they aren't a source. The closed issues and the
`fix:` commits are the record of defects that shipped and were fixed. They weigh most.

**Question per item:** what rule or check would have stopped this before merge? Route the answer by
the curating skill's "Where a lesson goes":
1. **A check a tool can hold** (a detekt or ktlint rule, a test, a Gradle check): draft an issue
   for it (label `build` or `tests`, no severity), and add a rule naming that issue until the check
   lands. Filing waits on the maintainer (see "Filing during the build").
2. **A script**, only for what morphic's criteria allow.
3. **A rule** in the reference of the narrowest skill whose trigger fires when the lesson applies.
4. **Nothing**, for a one-off that teaches no class.

**Bar for a rule.** The class of defect recurs in two or more issues or PRs, or one instance is
labelled `severity: high`, `severity: critical` or `security`, and no check could hold it instead.
That gives one rule per class, citing up to three instances. An open issue number is a durable pin
for a Why.

**Evidence is shown, not taken as filed.** Most sweep issues are marked "traced by the sweep, not
yet re-verified". An instance a Why cites must meet one of these:
- it is closed by a merged fix PR or `fix:` commit;
- its defect is reproduced at the base (`941cb74`) in a throwaway worktree, by a failing test or
  the command output the issue predicts;
- for a `design` or `tech-debt` issue, a command at the base shows the structure it describes.

An instance that can't be shown doesn't count toward the bar.

**Lessons in code a pending decision may retire.** Decisions #471–#474 may retire or redesign
whole layers:
- the recovery chain (`org.dexpace.sdk.core.pipeline`);
- the context chain;
- the I/O seam;
- the SLF4J dependency;
- the async strategy.

A rule must not settle one of these as a side effect. How a lesson in that code is handled:
- **Its class also occurs outside the pending code:** the rule is written, with its paths and Probe
  on the code outside.
- **Its class lives only inside the pending code:** it is held. The PR body lists it under its
  decision's number, for routing once the decision closes.

**Filing during the build.** No issue is filed and no issue is commented on during the build. Each
check issue is drafted in the session. At the end of slice 5 the maintainer reviews the drafts;
the approved ones are filed, and the rules citing them get the real numbers before the lint runs
for the push.

### 6. Morphic rules carried over

A morphic rule carries over only when all three hold:
1. Its mechanism exists here identically: git, `gh`, GitHub's squash settings, the review process,
   the agent process, or the tracker.
2. Its Rule names no Go tool and no morphic code.
3. Its Probe can be rewritten to run in java-sdk.

Its Why then cites `dexpace/morphic#N` as morphic's cites `#N`. A rule failing any part stays out.

The candidates sit in morphic's `rule-format.md`, `recorded-lessons.md`, `commits-and-prs.md`,
`merging-main.md`, `closing-issues.md`, `rounds.md`, `later-rounds.md`, `readers.md`,
`claims-and-process.md`, `large-changes.md`, `claims.md`, `mutation.md`,
`derive-never-maintain.md` and `sweep-every-site.md`.

### 7. Delivery

- **Workspace:** a worktree under `.claude/worktrees/`, on branch `chore/agent-skills` from `main` at
  `941cb74`.
- **Slices**, each reviewed as it lands, foundation first:
  1. `CLAUDE.md`, `AGENTS.md`, `.agents/`, `.gitignore`, and the curating skill with its lint.
  2. The shipping skill and `subjects.py`.
  3. The verifying and reviewing skills.
  4. The designing, checking-style and public-API skills.
  5. The mined rules, plus the check issues the mining files.

  The carried-over morphic rules land with their skills in slices 1–4.
- **One PR**, titled `chore(skills): <subject>`, measured by `subjects.py` with the appended
  ` (#N)`. The body lists the check issues filed and any ninth skill.
- **Review:** round one, every angle, before the first push. Round two right after opening. Then
  rounds until one finds nothing.
- **No push and no PR** until the maintainer says so.

## Decided

- **By the maintainer:**
  - evidence approach (a);
  - `docs/product-spec.md` wins over the code, except where an issue records a contradiction;
  - AI attribution lines stay allowed in commits and PRs; morphic's other human-framed-text rules
    hold.
- **Calls made in this design, to check:**
  - a change to a requirement's behaviour amends the spec in the same PR;
  - an instance counts as evidence only once it's closed by a fix or reproduced at the base;
  - lessons only in code a pending decision (#471–#474) may retire are held;
  - check issues are drafted, then filed only after the maintainer approves them;
  - severity replaces morphic's priority tiers, for defects only;
  - the `merge:` prefix dropped;
  - commit scope is the module name without `sdk-`;
  - no performance skill;
  - the lint and scripts stay out of CI;
  - the style skill reads the submodule;
  - the two swapped review angles;
  - the bar for a mined rule.

## Left to the builder

- The exact wording of every section, skill and rule, within the limits above.
- Which mined lessons pass the bar, and which morphic rules pass the carry-over test.
- The lint's internals.
- Each angle file's procedure text.
- The exact Gradle task names for the pre-push gate.
