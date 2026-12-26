# Agent Skills and Work Process Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Port dexpace/morphic's skills, skill lint, scripts and `CLAUDE.md` work process into
java-sdk, with rules seeded from java-sdk's own record, and ship them as one reviewed PR.

**Architecture:**
- Eight skills under `.claude/skills/java-sdk-*`. Each `SKILL.md` is an index of keyed
  Rule/Why/Probe rules held in `references/*.md`.
- Two Python 3.14 scripts, the skills lint and the subject check, ported from morphic with their
  unittest suites.
- `CLAUDE.md` gains morphic's process sections. `AGENTS.md` and `.agents/skills.json` point other
  agents at the same files.

**Tech Stack:** Markdown skills; Python 3.14 standard library (unittest); git, `gh`; Gradle 8 /
Kotlin build (only probed, never changed).

**Spec:** `/home/omar/Projects/java-sdk/docs/superpowers/specs/2026-12-14-agent-skills-design.md`.
It is uncommitted and lives only in the main checkout, so read it by that absolute path from the
worktree. Morphic's sources live at `/home/omar/Projects/morphic` and are read-only.

## Global Constraints

- **Skill limits:**
  - A `SKILL.md` body is at most 500 words.
  - A description is at most 500 characters, starts "Use when", and says when to load the skill,
    never what it does.
  - Frontmatter is `name` + `description` only.
- **Reference limits:** a reference file is at most 4,000 words. A rule is at most 150 words by
  `wc -w`, heading and key included.
- **Rule shape:** a `## <rule in one line>` heading, then `` `<stable-key>` ``, then
  `- **Rule.**`, `- **Why.**` and `- **Probe.**` bullets. The Probe may be omitted only if the Rule
  is itself a command.
- **Rule content:** no narrative, no dates, no first person, and no count that a command beside it
  doesn't derive.
- **Evidence (approach (a)):**
  - A Why cites `#N` for java-sdk, or `dexpace/morphic#N` for a carried-over process rule.
  - A carried-over rule must pass all three parts of the spec's §6 test.
  - A java-sdk instance counts only if it is closed by a fix, or reproduced at `941cb74`, or (for a
    design or tech-debt issue) shown by a command at `941cb74`.
- **Spec IDs:** a requirement is cited as `RETRY-7` next to `docs/product-spec.md`. The spec beats
  the code, except where an issue such as #338 records a contradiction.
- **Paths** start at the repository root and sit in code spans.
- **Scripts** are executable Python 3.14, standard library only, with a PEP 723 block and a
  `test_<name>.py` beside each.
- **Commits:**
  - Subject `chore(skills): <subject>`: imperative, no period, at most 72 characters.
  - The body ends with the harness's `Co-Authored-By:` and `Claude-Session:` lines. Attribution is
    allowed.
  - Never amend, rebase or force-push once pushed.
- **No change** to product code, Gradle files or CI. No issue is filed or commented on before
  Task 11's approval.
- **Base:** branch `chore/agent-skills` from `main` at `941cb74`, in the worktree
  `.claude/worktrees/chore+agent-skills`.

## Review Focus

1. **Kotlin declaration forms:** `fun <T> Foo.bar(`, `data class`, `sealed interface`,
   `fun interface`, `companion object Name`, `const val`, `typealias` and enum entries. The lint
   must find a name declared by any of these, and must not take a call site for a declaration.
   Tested in Task 2.
2. **Paths inside the `styleguide` submodule:** they aren't in the superproject's `git ls-files`.
   The lint must resolve them when the submodule is checked out, and say "not checked out" (not
   "missing") when it isn't. Tested in Task 2.
3. **Requirement IDs written two ways:** the spec defines both `**RETRY-7**` and
   `**XCUT-3 (MUST).**`. The lint must accept both and reject an ID the spec lacks. Tested in
   Task 2.
4. **Spec IDs beside sweep IDs:** the leak grep must flag sweep IDs (`G-A4`, `S-X9`) and session
   words. It must not flag spec IDs (`SSE-16`), the attribution trailers, `CLAUDE.md` or
   `.claude/` paths. Tested in Task 5.
5. **Probes that don't run here:** a ported Probe that names a Go tool, a morphic path or a Gradle
   task the module lacks. Each skill task executes every Probe it writes (step "Run every Probe").

---

### Task 1: Framework files and `CLAUDE.md` process sections

**Files:**
- Modify: `.gitignore`, `CLAUDE.md`
- Create: `AGENTS.md`, `.agents/skills.json`, `.claude/skills/.gitignore`

**Interfaces:**
- Produces:
  - the section headings later skills cite: `CLAUDE.md` "The spec is in charge", "Correctness
    comes first", "Commits & pull requests" (with "Verify by executing" inside it), "Filing
    issues", "Repository rules", "Skills";
  - the ignore rule that keeps `.claude/*` local except `.claude/skills/`.

- [ ] **Step 1: Create the worktree.** Use superpowers:using-git-worktrees:
  `git worktree add .claude/worktrees/chore+agent-skills -b chore/agent-skills 941cb74`. Then
  `git -C .claude/worktrees/chore+agent-skills submodule update --init styleguide`.
- [ ] **Step 2: `.gitignore`.** Replace the `.claude/worktrees/` line and its comment with
  morphic's block, verbatim from `/home/omar/Projects/morphic/.gitignore`: the four comment lines,
  then `.claude/*` and `!.claude/skills/`. Write `.claude/skills/.gitignore` as `__pycache__/`.
- [ ] **Step 3: Verify the ignore rules.** Run
  `git check-ignore -q .claude/worktrees/x; echo $?; git check-ignore -q .claude/skills/a/SKILL.md; echo $?`.
  Expected: `0` then `1`.
- [ ] **Step 4: `AGENTS.md` and `.agents/skills.json`.**
  - `AGENTS.md` is morphic's text, with the repository name adapted. Its 24,000-byte paragraph
    stays.
  - `.agents/skills.json` is exactly `{"entries":[{"path":".claude/skills"}]}`, as morphic's.
  - Verify with `python3.14 -c 'import json;print(json.load(open(".agents/skills.json")))'`.
- [ ] **Step 5: Add the `CLAUDE.md` sections** listed in spec §1, adapted from
  `/home/omar/Projects/morphic/CLAUDE.md` lines 22–101 and 585–830.
  - **Order:**
    1. "The spec is in charge" and "Correctness comes first" go after "Repository Layout".
    2. "Repository rules", "Commits & pull requests", "Filing issues" and "Skills" go after
       "Things That Will Bite You".
    3. The "Commit style" bullet under Conventions is deleted.
    4. The `docs/` paragraph lists `product-spec.md` first.
  - **Style order:** read it from `styleguide/kotlin/README.md` and copy it.
  - **"Commits & pull requests":**
    - One line saying AI attribution trailers are allowed, a departure from morphic.
    - No `merge:` type.
    - Scope is the module directory without `sdk-`, optional.
    - Accepted types: `feat|fix|refactor|docs|test|build|chore|ci|perf`.
  - **"Filing issues":** severity on defects only, no priority tiers. Every command passes
    `-R dexpace/java-sdk --limit 1000`.
  - **Examples:** each morphic incident is replaced by a java-sdk one, verified with
    `gh issue view` or `git show`, or its example is dropped and the principle kept.
- [ ] **Step 6: Verify `CLAUDE.md`.** Run `grep -n '^## ' CLAUDE.md`. Expected: the six new
  headings, present once each. Run
  `grep -nE 'morphic|#1[0-9]{3}|#2[0-9]{3}|IRVersion|go test|make ' CLAUDE.md`. Expected: only the
  deliberate `dexpace/morphic` mentions (the attribution departure, and the citation form in
  "Skills").
- [ ] **Step 7: Commit.** `chore(skills): add the work process to CLAUDE.md and AGENTS.md`.

### Task 2: Port the skills lint

**Files:**
- Create: `.claude/skills/java-sdk-curating-skills/scripts/skills_lint.py` (from morphic's
  `morphic-curating-skills/scripts/skills_lint.py`)
- Test: `.claude/skills/java-sdk-curating-skills/scripts/test_skills_lint.py` (from morphic's
  `test_skills_lint.py`)

**Interfaces:**
- Produces: the CLI `python3.14 .claude/skills/java-sdk-curating-skills/scripts/skills_lint.py`,
  which prints `path:line: problem` per finding and a summary line. It exits 0 when clean, 1 on a
  finding, and 2 when it can't run or finds no skill. Every later task gates on it.
- Kotlin replacement for Go's `declares(source: str, name: str) -> bool`, same signature.
- New `defines_requirement(spec: str, rid: str) -> bool`.

- [ ] **Step 1: Copy both files from morphic, then prune.**
  - Rewrite `morphic-` skill paths to `java-sdk-`.
  - Delete `declared_codes`, `go_sources`, `in_toolchain` and the `toolchain` parameter, plus their
    tests (`GoSourcesTest`, and the diagnostic-code span tests).
  - Outside-file citations are read from `CLAUDE.md`, `AGENTS.md` and `docs/`.
  - Tree listing uses `git ls-files --recurse-submodules`.
  - Run `python3.14 -m unittest discover -s .claude/skills/java-sdk-curating-skills/scripts`.
    Expected: the surviving tests pass.
- [ ] **Step 2: Write the failing tests.**
  - `test_declares_kotlin`: a table of `(source, name, expected)` cases:
    - `fun foo()`/`foo` → True.
    - `fun <T> Foo.bar(x: T)`/`bar` → True.
    - `data class Foo(`/`Foo` → True.
    - `sealed interface Foo`/`Foo` → True.
    - `fun interface Foo`/`Foo` → True.
    - `companion object Factory`/`Factory` → True.
    - `const val MAX = 1`/`MAX` → True.
    - `typealias Foo = Bar`/`Foo` → True.
    - `enum class E { ALPHA, BETA }`/`BETA` → True.
    - `val x = foo()`/`foo` → False.
    - `class FooBar`/`Foo` → False.
  - `test_kt_name_held_to_its_file`: a skill line spelling `` `Headers` in
    `sdk-core/src/main/kotlin/x/Headers.kt` `` passes when the fixture file declares
    `class Headers`. Spelling `` `Nope` `` reports `` `Nope` is not declared in
    sdk-core/src/main/kotlin/x/Headers.kt ``.
  - `test_requirement_ids`: the fixture `docs/product-spec.md` holds
    `- **RETRY-7** (**MUST**): x` and `- **XCUT-3 (MUST).** y`. Spans `` `RETRY-7` `` and
    `` `XCUT-3` `` pass; `` `RETRY-99` `` reports
    `requirement RETRY-99 is not defined in docs/product-spec.md`. The span `` `G-A4` `` is no
    requirement ID and is not checked as one.
  - `test_submodule_path`: with a gitlink `styleguide` that isn't checked out, a span
    `` `styleguide/kotlin/01-formatting-and-tooling.md` `` reports
    `styleguide is a submodule that is not checked out` rather than a missing path. Checked out,
    it passes.
  - `test_cross_repo_citation`: a Why citing `(dexpace/morphic#2379)` passes.
- [ ] **Step 3: Run them.** Run
  `python3.14 -m unittest discover -s .claude/skills/java-sdk-curating-skills/scripts -k kotlin -k requirement -k submodule -k cross_repo`.
  Expected: FAIL.
- [ ] **Step 4: Implement.**
  - `declares`: one regex over the declaration keywords, allowing an optional type-parameter list
    and receiver before the name, plus an enum-body scan.
  - A Kotlin name is held to its file the way morphic holds a Go name to a `.go` file (same "on one
    line or wrapped onto the next" reading).
  - `defines_requirement(spec, rid)` is true when `**` + `rid` is followed by a non-alphanumeric
    character.
  - A requirement span is a span matching exactly `[A-Z][A-Z0-9]{1,5}-[0-9]+`.
  - Submodule gitlinks come from `git ls-files -s` mode `160000`.
- [ ] **Step 5: Run the whole suite.** Expected: all pass. Then run
  `chmod +x` on both files and `head -4` them, to confirm the shebang and PEP 723 block.
- [ ] **Step 6: Commit.** `chore(skills): port the skills lint to Kotlin and the product spec`.

### Task 3: `java-sdk-curating-skills`

**Files:**
- Create: `.claude/skills/java-sdk-curating-skills/SKILL.md`, `references/rule-format.md`,
  `references/recorded-lessons.md`

**Interfaces:**
- Consumes: Task 2's lint.
- Produces: the rule keys `rule-format.md#pin-a-revision-where-it-stays`,
  `#heading-matches-the-rule`, `#each-rule-is-routed` and
  `recorded-lessons.md#recorded-lesson-goes-to-the-skills`.

- [ ] **Step 1: Write `SKILL.md`** from morphic's, with these changes:
  - "A check" names detekt, ktlint, a test or a Gradle check.
  - Upkeep runs the lint, plus `python3.14 -m unittest discover -s .claude/skills/<skill>/scripts`
    for each skill holding `scripts/`.
  - Morphic's `go test … TestDocuments_*` line is dropped.
  - The authorization rule and `chore(skills):` stay.
  - It adds the citation forms: `#N` is java-sdk, `dexpace/morphic#N` is morphic, and spec
    requirements are cited by ID.
- [ ] **Step 2: Carry over morphic's four rules** into the two references.
  - Each Why's `#N` becomes `dexpace/morphic#N`.
  - Each Probe is rewritten to run here; drop morphic-only examples such as `67bbcf87a`.
- [ ] **Step 3: Run every Probe** in both files and confirm each prints what it says.
- [ ] **Step 4: Run the lint.** Expected: exit 0, "1 skill".
- [ ] **Step 5: Commit.** `chore(skills): add the curating skill`.

### Task 4: Port `subjects.py`

**Files:**
- Create: `.claude/skills/java-sdk-shipping-prs/scripts/subjects.py`, `test_subjects.py` (from
  morphic's)

**Interfaces:**
- Produces: the CLI
  `python3.14 .claude/skills/java-sdk-shipping-prs/scripts/subjects.py [--base REF]... [--pushed REF] NUMBER TITLE`.
  It exits 0 clean, 1 on a finding, 2 when it can't run.
- Consumes: the rule key `.claude/skills/java-sdk-reviewing-prs/references/rounds.md#review-without-origin`,
  which Task 7 creates, as `NO_ORIGIN_RULE`.

- [ ] **Step 1: Copy both files.** Rewrite the paths and `NO_ORIGIN_RULE`. `FORM` keeps the
  accepted types listed in Task 1.
- [ ] **Step 2: Add failing tests.**
  - `test_merge_prefix_refused`: `check(300, "merge: x", [])` contains
    `title: not type(scope): subject: merge: x`.
  - `test_scoped_module_subject`: `check(300, "fix(transport-okhttp): close the body", [])` returns
    `[]`.
- [ ] **Step 3: Run them.** Run
  `python3.14 -m unittest discover -s .claude/skills/java-sdk-shipping-prs/scripts`. Expected: PASS.
  Both new tests pin behaviour that `FORM` already has, so a failure means the copy changed it.
- [ ] **Step 4: Commit.** `chore(skills): port the PR subject check`.

### Task 5: `java-sdk-shipping-prs`

**Files:**
- Create: `.claude/skills/java-sdk-shipping-prs/SKILL.md`, `references/commits-and-prs.md`,
  `references/closing-issues.md`, `references/merging-main.md`

**Interfaces:**
- Consumes: Task 4's CLI, and Task 3's Upkeep commands.
- Produces: the pre-push command block, and the rule keys later skills cite, including
  `commits-and-prs.md#gate-by-exit-status`, `#commit-only-what-you-meant`,
  `#body-states-the-head`, `#limitation-stated-where-it-lives` and
  `closing-issues.md#closing-issue-read-whole`.

- [ ] **Step 1: Write `SKILL.md`** with morphic's section order.
  - The "breaking" bullet becomes: a removed or changed public or protected declaration in a
    published module, or an abstract member added to a public interface or open class, makes the
    change breaking. Cite `java-sdk-changing-the-public-api`.
  - **The pre-push block keeps morphic's shape**, with these changes:
    - **Strip the attribution lines first.** Remove lines whose content, after the `<sha>:` or `+`
      prefix, is a `Co-Authored-By:` naming Claude/Anthropic, a `Claude-Session:` trailer, a
      `🤖 Generated with [Claude Code](https://claude.com/claude-code)` line, or a bare
      `https://claude.ai/code/session_…` line.
    - **Drop morphic's three attribution alternatives** from `pat`.
    - **Derive the sweep-ID patterns** from the sweep's issue bodies:
      `gh issue list -R dexpace/java-sdk --label sweep-2026-12 --state all --limit 1000 --json body --jq '.[].body'`.
    - **Replace morphic's gate with a scoped one:** `./gradlew` `ktlintCheck`, `detekt` and
      `apiCheck` for each touched module. Confirm each task exists with
      `./gradlew :<module>:tasks --all`; detekt is absent on `sdk-transport-jdkhttp` and
      `sdk-async-virtualthreads`. Then the Upkeep commands, then `subjects.py`, then `git push`.
- [ ] **Step 2: Test the leak grep.** Write a fixture of sample lines (in the scratchpad, not the
  repo) and run the grep pair over it.
  - **Must flag:** `see G-A4`, `S-X9 covers it`, `the scratchpad`, `a subagent found`,
    `/home/omar/x`, `audit sweep`, `remediation plan`, `Claude found this`.
  - **Must not flag:** `SSE-16`, `NFR-2`, `RETRY-7`, `CLAUDE.md`, `.claude/skills/x/SKILL.md`,
    `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`,
    `Claude-Session: https://claude.ai/code/session_01ABC`,
    `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
  - **Expected:** exactly the first group printed.
- [ ] **Step 3: Carry over rules** from morphic's `commits-and-prs.md`, `closing-issues.md` and
  `merging-main.md`, using the §6 test. Include `pr-takes-no-labels` only if `gh pr list -R
  dexpace/java-sdk --state merged --limit 50 --json labels` shows no labels.
- [ ] **Step 4: Run every Probe, then the lint.** Expected: lint exit 0.
- [ ] **Step 5: Commit.** `chore(skills): add the shipping skill`.

### Task 6: `java-sdk-verifying-changes`

**Files:**
- Create: `.claude/skills/java-sdk-verifying-changes/SKILL.md`, `references/claims.md`,
  `tests-that-bite.md`, `mutation.md`, `sweep-every-site.md`, `derive-never-maintain.md`,
  `toolchain.md`

**Interfaces:**
- Produces: the keys `mutation.md#plant-in-a-throwaway-worktree`,
  `claims.md#pr-claims-match-evidence`, `sweep-every-site.md#fix-at-the-invariants-owner`,
  `toolchain.md#build-before-done`.

- [ ] **Step 1: Write `SKILL.md`.** It holds the claim → probe table from spec §3, verbatim
  claims. Its Habits section says:
  - iterate with `./gradlew :<module>:test --tests '<FQCN>'`;
  - before finishing, run `./gradlew build`, which needs JDK 11 provisioning and Google Maven for
    `:sdk-shrink-test:r8Run`;
  - Kover's floor is aggregate, so check the changed classes in `koverHtmlReport`.
- [ ] **Step 2: Carry over rules** from morphic's matching files, using the §6 test. Add
  `toolchain.md#build-before-done`, with its Why from the java-sdk record. Find the evidence first:
  `gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "foojay OR toolchain OR r8Run"`.
- [ ] **Step 3: Run every Probe**, including one real mutation: plant a defect in a throwaway
  worktree and see a named test go red. Then run the lint. Expected: exit 0.
- [ ] **Step 4: Commit.** `chore(skills): add the verifying skill`.

### Task 7: `java-sdk-reviewing-prs`

**Files:**
- Create: `.claude/skills/java-sdk-reviewing-prs/SKILL.md`; under `references/`, one file per
  angle (`correctness.md`, `conformance.md`, `concurrency.md`, `robustness.md`, `contract.md`,
  `design.md`, `reuse.md`, `testing.md`, `performance.md`, `developer-experience.md`,
  `consistency.md`, `claims-and-process.md`) plus `rounds.md`, `later-rounds.md` and `readers.md`

**Interfaces:**
- Consumes: Tasks 3, 5 and 6's keys.
- Produces: `rounds.md#review-without-origin` (Task 4), `rounds.md#review-ends-with-nothing-left`
  and `rounds.md#rank-by-what-was-shown`.

- [ ] **Step 1: Write `SKILL.md`** with morphic's shape and the twelve-row angle table.
  `conformance` attacks spec requirements by ID and the RFCs they cite. `concurrency` attacks
  locks, interrupts, cancellation both ways, and ordering. `contract` attacks the public API,
  binary compatibility, Java callers, SPIs and JVM targets. "Loads" names the java-sdk skills.
- [ ] **Step 2: Open each angle file** with what it attacks and how to fill its matrix. That part
  is framework and has no Why. Then carry over the rules that pass §6 from morphic's
  `rounds.md`, `later-rounds.md`, `readers.md`, `claims-and-process.md` and the angle files.
- [ ] **Step 3: Run every Probe, then the lint.** Expected: exit 0. Then run Task 4's suite again;
  `NO_ORIGIN_RULE` now resolves.
- [ ] **Step 4: Commit.** `chore(skills): add the reviewing skill`.

### Task 8: `java-sdk-planning-work`

**Files:**
- Create: `.claude/skills/java-sdk-planning-work/SKILL.md`, `references/large-changes.md`

- [ ] **Step 1: Write `SKILL.md`.** It mirrors morphic's sections, with the `IRVersion` row
  dropped. Then write `large-changes.md` from the morphic rules that pass §6. Evidence for
  java-sdk-specific rules is tracker #475 and decisions #471–#474.
- [ ] **Step 2: Run every Probe, then the lint.** Expected: exit 0.
- [ ] **Step 3: Commit.** `chore(skills): add the planning skill`.

### Task 9: `java-sdk-checking-style`, `java-sdk-designing-code`, `java-sdk-changing-the-public-api`

**Files:**
- Create: the three `SKILL.md` files; `java-sdk-checking-style/references/departures.md`;
  `java-sdk-changing-the-public-api/references/api-lessons.md`

**Interfaces:**
- Produces: the trigger points that Task 10's mined rules land under.
- `designing-code` ships with its "Before writing" table pointing at `CLAUDE.md`'s conventions and
  at real example declarations. Verify each with `grep -rn '<decl>' <file>`. Its `references/`
  arrive in Task 10.

- [ ] **Step 1: `checking-style`.**
  - The chapter table maps what a change adds to the chapters in `styleguide/kotlin/` (01–15) and
    `styleguide/kotlin-jvm/` (01–08).
  - `departures.md` records each place `config/detekt.yml`, `.editorconfig` or `CLAUDE.md`
    departs from a chapter rule. Each departure's Why cites the PR that set it
    (`git log -S '<setting>' --format='%h %s' -- config/detekt.yml .editorconfig`).
- [ ] **Step 2: `changing-the-public-api`.**
  - The body covers `apiCheck`/`apiDump`, `!` with Breaking, Java-caller checks, binary versus
    source compatibility, `ServiceLoader` SPI, and the three-part JVM-target override.
  - `api-lessons.md` rules are earned from `git log --format='%h %s' | grep -E '^[0-9a-f]+ [a-z]+(\(.+\))?!:'`
    and those PRs' bodies.
- [ ] **Step 3: Run every Probe, then the lint.** Expected: exit 0.
- [ ] **Step 4: Commit.** `chore(skills): add the style, design and public API skills`.

### Task 10: Mine java-sdk's record (parallel)

**Files:**
- Modify: the `references/` of the eight skills. Create `java-sdk-designing-code/references/design-rules.md`
  (and `deciding-once.md` if earned).
- Local only, ignored by `.claude/*`: `.claude/check-issue-drafts.md` and
  `.claude/held-lessons.md`.

**Interfaces:**
- Consumes: every skill's trigger and reference topics (Tasks 3–9).

- [ ] **Step 1: Fan out five read-only mining agents.** Each gets the spec's §5, the Global
  Constraints and one partition:
  1. HTTP models, headers, auth, and the spec's `HTTP`/`AUTH` requirements.
  2. Pipeline, retry, redirect and recovery.
  3. Transports, async adapters, cancellation and concurrency.
  4. I/O, SSE, serde and pagination.
  5. Build, tests, docs and process, plus `AUDIT.md`, every closed non-sweep issue, and every
     `fix:`/`fix!:` commit on `main`.

  Each returns, per proposed rule:
  - the target file;
  - the full rule text;
  - its evidence instances, each with the reproduction or closing-fix command and output;
  - whether it is held under #471–#474.

  Each also returns its proposed check issues as Problem/Cause/Direction/Out of scope drafts.
- [ ] **Step 2: Merge in the main session.**
  - Dedupe rules by defect class across partitions.
  - Apply the bar (two shown instances, or one at `severity: high`, `severity: critical` or
    `security`).
  - Write the rules into their references.
  - Write held lessons to `.claude/held-lessons.md`, and check-issue drafts to
    `.claude/check-issue-drafts.md`. A rule citing a draft uses the placeholder `#DRAFT-<n>`.
- [ ] **Step 3: Update each touched `SKILL.md`'s References topic lines**
  (`rule-format.md#each-rule-is-routed`). If a domain's rules have no trigger, add a ninth skill
  per spec §3.
- [ ] **Step 4: Run every new Probe, then the lint.** Expected: lint findings only for the
  `#DRAFT-<n>` placeholders.
- [ ] **Step 5: Commit.** `chore(skills): seed the rules from the issue record`.

### Task 11: Maintainer approves the check issues (pause)

- [ ] **Step 1: Hand over the drafts.** Show the maintainer `.claude/check-issue-drafts.md`, each
  draft's title, and its labels (`build` or `tests`, no severity). Wait for their approval.
- [ ] **Step 2: File and backfill.** File the approved drafts with
  `gh issue create -R dexpace/java-sdk --title … --body-file … --label …`. Replace each
  `#DRAFT-<n>` with its real number. A rejected draft's rule is deleted or reworded to stand
  without it.
- [ ] **Step 3: Run the lint.** Expected: exit 0. Then commit
  `chore(skills): cite the filed check issues`.

### Task 12: Round one, push, open the PR

- [ ] **Step 1: Review round one with agents.** Use the new `java-sdk-reviewing-prs`: twelve angles
  over `git diff 941cb74...HEAD`, split across readers by `readers.md`. Fix every `issue:` and
  `nit:` as new commits. Verify each fix with its Probe.
- [ ] **Step 2: Run the pre-push block** from Task 5's `SKILL.md`. `N` is
  `gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1' --jq '.[0].number'` + 1.
  Choose a title such as `chore(skills): add the repository skills and work process` that
  `subjects.py` passes. Push.
- [ ] **Step 3: Open the PR.** `gh pr create -R dexpace/java-sdk --base main --head chore/agent-skills`.
  The body has Summary, Test plan (each check run, with its result), the check issues filed, any
  ninth skill, and the held lessons list. It
  ends with the harness's attribution lines.

### Task 13: Review-and-fix rounds until no major issue

- [ ] **Step 1: Run a round with fresh agents** on the PR's head (twelve angles, readers per
  `readers.md`). Each finding names its angle, rule, file, line, run and output. A second agent
  tries to disprove it before it counts.
- [ ] **Step 2: Fix, verify and push.** Fix every surviving finding as new commits, verify each
  with its Probe, rerun the pre-push block, and push.
- [ ] **Step 3: Repeat or stop.** Repeat from Step 1 on the new head. Stop when a round's
  surviving findings hold no `issue:` (the maintainer's bar for this run). Its nits are fixed
  before stopping.
