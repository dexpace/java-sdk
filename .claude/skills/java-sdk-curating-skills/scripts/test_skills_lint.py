#!/usr/bin/env python3.14
# /// script
# requires-python = ">=3.14"
# ///
"""Tests for skills_lint.

Run: python3.14 -m unittest discover -s .claude/skills/java-sdk-curating-skills/scripts
"""
import contextlib
import io
import os
import string
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import skills_lint

HERE = Path(__file__).resolve().parent

# A script's first line and the script block it declares Python 3.14 in, written out rather than
# read from the lint.
SHEBANG = "#!/usr/bin/env python3.14\n"
HEADER = '# /// script\n# requires-python = ">=3.14"\n# ///\n'
GOOD_SKILL = """---
name: java-sdk-good
description: Use when testing.
---

See `references/r.md`, `scripts/tool.py`, `core/A.kt`, core/A.kt,
product-spec §4.3, docs/http.md#known, `java-sdk-good` and [a link](references/r.md).
Run `./gradlew -p core test $(python3.14 scripts/tool.py)` or `./gradlew :core:test --tests '<C>'`
and `gh api repos/{owner}/{repo}`, by `references/r.md#do-the-thing` and
`.claude/skills/java-sdk-good/references/r.md#do-the-thing`; see `references/<file>.md#<key>`.
Name `tool.py`, `A.kt` and `SKILL.md` alone, and an extension such as `.kt`.
Hold `docs/http.md#known`, `docs/guide/models.md#the-flattening`, `core/A.kt:1` and `core/*.kt` up to the entry, line or glob.
Links to [a site](https://example.com/a/b) and [mail](mailto:x@example.com) leave the tree.
"""
RULE = ("## Do the thing\n`do-the-thing`\n\n- **Rule.** Do it, as `core/A.kt` does.\n"
        "- **Why.** It broke\n  once (#1).\n- **Probe.** product-spec §4.3.\n")
GOOD_REFERENCE = "# R\n\nWhat these rules are about.\n\n" + RULE


def write(root: Path, rel: str, text: str) -> Path:
    p = root / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(text)
    return p


def script(root: Path, rel: str, text: str) -> Path:
    """Write a script with the first line and the mode the lint requires."""
    p = write(root, rel, SHEBANG + text)
    p.chmod(0o755)
    return p


def fixture(root: Path) -> None:
    """Write a tree holding one clean skill and everything it names."""
    write(root, "docs/http.md", "")
    write(root, "docs/product-spec.md", "## 4. Types\n\n### 4.3 Unions\n\n"
                                        "- **RETRY-7** (**MUST**): x\n- **XCUT-3 (MUST).** y\n"
                                        "- **TRANSPORT-1 (MUST).** z\n\n"
                                        "Backing off follows **RETRY-8** in prose.\n")
    write(root, "docs/guide/models.md", "")
    write(root, "core/A.kt", "package core\n")
    write(root, "gradlew", "")
    skill = ".claude/skills/java-sdk-good/"
    write(root, skill + "SKILL.md", GOOD_SKILL)
    write(root, skill + "references/r.md", GOOD_REFERENCE)
    script(root, skill + "scripts/tool.py", HEADER + "import json\n")
    write(root, skill + "scripts/test_tool.py", "import unittest\nimport tool\n")
    write(root, skill + "scripts/__pycache__/tool.cpython-314.pyc", "")


class LintTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        # The repository sits one level down, so a test can put a file outside it.
        self.root = Path(self.dir.name) / "repo"
        # Files on disk that git ignores, which the tree a clone holds leaves out.
        self.ignored: set[str] = set()
        # The path of each submodule the index records.
        self.submodules: set[str] = set()
        fixture(self.root)

    def tearDown(self):
        self.dir.cleanup()

    def lint(self):
        files = [p for p in (self.root / ".claude" / "skills").rglob("*") if p.is_file()]
        top_level = {"docs", "core", "styleguide", ".claude"}
        on_disk = {p.relative_to(self.root).as_posix() for p in self.root.rglob("*") if p.is_file()}
        known = on_disk - self.ignored
        outside = [self.root / f for f in sorted(known) if skills_lint.cites_rules(f)]
        lint = skills_lint.Linter(self.root, top_level, known, files, outside, self.submodules)
        return lint.run(), lint.findings

    def test_a_clean_skill_has_no_finding(self):
        self.assertEqual(self.lint(), (1, []))

    def test_a_skill_without_its_file_or_whole_frontmatter_is_reported(self):
        (self.root / ".claude" / "skills" / "no-file").mkdir()
        write(self.root, ".claude/skills/no-open/SKILL.md", "name: no-open\n")
        write(self.root, ".claude/skills/no-close/SKILL.md", "---\nname: no-close\n")
        want = [".claude/skills/no-file: no SKILL.md",
                ".claude/skills/no-open/SKILL.md:1: frontmatter must open with ---",
                ".claude/skills/no-close/SKILL.md:1: frontmatter never closes"]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_each_planted_problem_is_reported(self):
        skill = ".claude/skills/Bad_Skill/"
        front = "---\nname: other\ndescription: For tests.\n---\n\n"
        body = ("Bad `core/Nope.kt`, prose core/Gone.kt, product-spec §99.1,\n"
                "`java-sdk-nope`, /U" "sers/someone.\n"
                "Run `python3 scripts/gone.py --flag` and `ls -d ./core/nope/x`, by `no-rule`.\n"
                "Cite `do-the-thing`, `references/r.md#gone` and "
                "`.claude/skills/java-sdk-good/references/r.md#gone`, and `gone.py` alone.\n")
        write(self.root, skill + "SKILL.md", front + "word " * 501 + "\n" + body)
        write(self.root, skill + "references/orphan.md", "word " * 4001)
        write(self.root, skill + "scripts/tool.sh", "echo\n")
        write(self.root, skill + "scripts/new.py", "def broken(:\n")
        n, got = self.lint()
        self.assertEqual(n, 2)
        bad = ".claude/skills/Bad_Skill/"
        want = [
            f"{bad}SKILL.md:1: name 'Bad_Skill' is not 1-64 lowercase letters and digits joined by "
            "single hyphens",
            f"{bad}SKILL.md:1: frontmatter name must be 'Bad_Skill'",
            f'{bad}SKILL.md:1: description must start "Use when"',
            f"{bad}SKILL.md: body is 527 words, over 500",
            f"{bad}references/orphan.md: 4001 words, over 4000",
            f"{bad}references/orphan.md: not named in {bad}SKILL.md",
            f"{bad}SKILL.md:7: core/Nope.kt does not exist",
            f"{bad}SKILL.md:7: core/Gone.kt does not exist",
            f"{bad}SKILL.md:7: docs/product-spec.md has no section 99.1",
            f"{bad}SKILL.md:8: no skill named java-sdk-nope",
            f"{bad}scripts/new.py: has no test_new.py beside it",
            f"{bad}scripts/new.py: not named in {bad}SKILL.md",
            f'{bad}scripts/new.py: declares no `requires-python = ">=3.14"` script block',
            f"{bad}scripts/new.py: has no `#!/usr/bin/env python3.14` first line",
            f"{bad}scripts/new.py: is not executable",
            f"{bad}scripts/tool.sh: scripts are Python files",
            f"{bad}SKILL.md:8: names one machine or a memory link",
            f"{bad}SKILL.md:9: scripts/gone.py does not exist",
            f"{bad}SKILL.md:9: ./core/nope/x does not exist",
            f"{bad}SKILL.md:10: cites rule do-the-thing without the file that holds it",
            # This skill has no r.md of its own; java-sdk-good's holds no such rule.
            f"{bad}SKILL.md:10: references/r.md does not exist",
            f"{bad}SKILL.md:10: .claude/skills/java-sdk-good/references/r.md holds no rule gone",
            f"{bad}SKILL.md:10: no file named gone.py",
        ]
        # The line a too-new construct is reported at depends on the interpreter's parser.
        version = [g for g in got if " is not Python 3.14: " in g]
        self.assertEqual(len(version), 1, "\n".join(got))
        self.assertStartsWith(version[0], f"{bad}scripts/new.py:", version[0])
        self.assertEqual(sorted(g for g in got if g not in version), sorted(want), "\n".join(got))

    def test_a_rule_cited_from_outside_the_skills_is_held(self):
        cited = ".claude/skills/java-sdk-good/references/r.md"
        missing = ".claude/skills/java-sdk-good/references/no.md"
        bad = f"`{cited}#gone`\n"
        # Written in reverse of the order the findings come in, which is the tree's sorted order.
        # CLAUDE.md, AGENTS.md and each file under docs/ or .claude/ are read, bar a binary one.
        (self.root / "docs" / "notes.txt").write_bytes(b"# \xe9 " + bad.encode())
        write(self.root, "docs/guide/notes.md", f"Per `{missing}#x`.\n")
        (self.root / "docs" / "bin.dat").write_bytes(b"\0" + bad.encode())
        write(self.root, "CLAUDE.md", f"See `{cited}#do-the-thing` and `{cited}#gone` on one "
                                      f"line, not `references/r.md#gone`.\nAnd `{cited}#gone` on "
                                      "the next.\n")
        write(self.root, "AGENTS.md", bad)
        write(self.root, ".claude/agents/a.md", bad)
        # No other file is: neither one that only resembles them, nor source, config or notes.
        for rel in ("README.md", "docsx/a.md", "core/docs/a.md", "core/CLAUDE.md", "core/B.kt",
                    ".github/workflows/ci.yml", "notes.txt", ".claudex/a.md"):
            write(self.root, rel, bad)
        self.assertEqual(self.lint()[1], [
            f".claude/agents/a.md:1: {cited} holds no rule gone",
            f"AGENTS.md:1: {cited} holds no rule gone",
            f"CLAUDE.md:1: {cited} holds no rule gone",
            f"CLAUDE.md:2: {cited} holds no rule gone",
            f"docs/guide/notes.md:1: {missing} does not exist",
            f"docs/notes.txt:1: {cited} holds no rule gone",
        ])

    def test_a_rule_citation_key_is_read_whole_including_uppercase(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # Trailing, leading and interior uppercase letters, underscores and in-span dots are all
        # read as part of the key, while sentence punctuation outside backticks ends the sentence.
        bad = ("Bad `references/r.md#do-the-thingX`, `references/r.md#Do-the-thing`,\n"
               "`references/r.md#do-the-Thing`, `references/r.md#do_the_thing` and "
               "`references/r.md#do-the-thing.`.\n"
               "Prose references/r.md#do-the-thing. and references/r.md#do-the-thingX. and "
               "references/r.md#Do-the-thing.\n")
        write(self.root, skill, GOOD_SKILL + bad)
        write(self.root, "CLAUDE.md",
              "See `.claude/skills/java-sdk-good/references/r.md#do-the-thingX`,\n"
              "`.claude/skills/java-sdk-good/references/r.md#Do-the-thing`, and\n"
              ".claude/skills/java-sdk-good/references/r.md#do-the-thing.\n")
        n = GOOD_SKILL.count("\n") + 1
        cited = ".claude/skills/java-sdk-good/references/r.md"
        want = [
            f"{skill}:{n}: references/r.md holds no rule do-the-thingX",
            f"{skill}:{n}: references/r.md holds no rule Do-the-thing",
            f"{skill}:{n + 1}: references/r.md holds no rule do-the-Thing",
            f"{skill}:{n + 1}: references/r.md holds no rule do_the_thing",
            f"{skill}:{n + 1}: references/r.md holds no rule do-the-thing.",
            f"{skill}:{n + 2}: references/r.md holds no rule do-the-thingX",
            f"{skill}:{n + 2}: references/r.md holds no rule Do-the-thing",
            f"CLAUDE.md:1: {cited} holds no rule do-the-thingX",
            f"CLAUDE.md:2: {cited} holds no rule Do-the-thing",
        ]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_rule_citation_key_in_a_span_runs_to_the_spans_end(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # In a span, punctuation after a key is the key's, wherever the citation stands in the
        # span, bar a quote or bracket closing one that opens the citation. In prose, punctuation
        # after a key ends its sentence, and a key of punctuation alone is reported.
        bad = ("`references/r.md#do-the-thing,` `references/r.md#do-the-thing;` "
               "`references/r.md#do-the-thing)`\n"
               "`references/r.md#do-the-thing]` `references/r.md#do-the-thing\"` "
               "`references/r.md#do-the-thing'`\n"
               "`see references/r.md#do-the-thing.` and `see references/r.md#do-the-thing: now`\n"
               "Prose with a key of punctuation alone, references/r.md#.\n")
        good = ("`grep -F 'references/r.md#do-the-thing' x`, "
                "`grep \"references/r.md#do-the-thing\" x`, `(references/r.md#do-the-thing)` and\n"
                "`f([references/r.md#do-the-thing], 'references/r.md#do-the-thing',)`.\n"
                "Prose references/r.md#do-the-thing: references/r.md#do-the-thing! "
                "references/r.md#do-the-thing? (references/r.md#do-the-thing), "
                "references/r.md#do-the-thing; \"references/r.md#do-the-thing\" "
                "'references/r.md#do-the-thing' [references/r.md#do-the-thing].\n")
        write(self.root, skill, GOOD_SKILL + bad + good)
        n = GOOD_SKILL.count("\n") + 1
        want = [f"{skill}:{n + line}: references/r.md holds no rule do-the-thing{end}"
                for line, end in ((0, ","), (0, ";"), (0, ")"), (1, "]"), (1, '"'), (1, "'"),
                                  (2, "."), (2, ":"))]
        want.append(f"{skill}:{n + 3}: references/r.md holds no rule .")
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_rule_citations_reads_every_punctuation_mark_as_documented(self):
        # The reading rule_citations documents, stated here rather than taken from its constants
        # so that a mark dropped from or added to them is seen. In prose, after a space or a span,
        # a key ends at its first mark of prose_ends, and then every sentence mark at its end is
        # stripped; in a span it runs to the span's end, cut at the first mark closing a quote or
        # bracket just before the citation. A key left empty is read as written. Each mark but the
        # backtick is tried alone, before a letter and before each such mark, as the steps compose.
        prose_ends, sentence = ",;)]\"'", ".:!?"
        closes = {"'": "'", '"': '"', "(": ")", "[": "]"}
        marks = [mark for mark in string.punctuation if mark != "`"]

        def in_prose(written: str) -> str:
            ends = [written.index(mark) for mark in prose_ends if mark in written]
            return written[:min(ends, default=len(written))].rstrip(sentence)

        def in_span(written: str, opener: str) -> str:
            closer = closes.get(opener)
            return written[:written.index(closer)] if closer and closer in written else written

        wrong = []
        for stem in ("do-the-thing", ""):
            cite = "references/r.md#" + stem
            for first in marks:
                for rest in ("", "s", *marks):
                    written = stem + first + rest
                    cases = [(f"See {cite}{first}{rest} more.", in_prose(written)),
                             (f"`a`{cite}{first}{rest} more.", in_prose(written))]
                    cases += [(f"`{opener}{cite}{first}{rest}`", in_span(written, opener))
                              for opener in ["", *marks]]
                    for line, key in cases:
                        read = list(skills_lint.rule_citations(line))
                        if read != [("references/r.md", key or written)]:
                            wrong.append((line, read, key or written))
        self.assertEqual(wrong[:10], [], f"{len(wrong)} lines read otherwise than documented")

    def test_a_path_under_a_host_name_is_not_a_tree_path(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # Paths under any host name pass; a relative ./ prefix, .., dotfiles and uppercase
        # filenames remain held to the tree.
        write(self.root, "CLAUDE.md", "# CLAUDE\n")
        good = ("Run `git grep -nF 'github.com/dexpace/styleguide' -- core/A.kt`, "
                "`curl -O repo.maven.apache.org/maven2/x.pom`, `git clone github.com/x/y`,\n"
                "`docs.gradle.org/current/userguide` and `kotlinlang.org/docs/x.html`.\n")
        # A first segment that is no host name, as a label a hyphen opens or closes, is held too.
        bad = ("Not `./github.com/speakeasy-api`, `../outside.md`, `.claude/gone/x.md`, "
               "`CLAUDE.md/x`, `gone/A.kt`, `a-.b/c` or `a.-b/c`.\n")
        write(self.root, skill, GOOD_SKILL + good + bad)
        n = GOOD_SKILL.count("\n") + 3
        want = [f"{skill}:{n}: {p} does not exist" for p in (
            "./github.com/speakeasy-api", "../outside.md", ".claude/gone/x.md",
            "CLAUDE.md/x", "gone/A.kt", "a-.b/c", "a.-b/c")]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_span_path_is_held_whatever_its_first_segment(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # Each span below names no repository path, by its form or by its first segment.
        elsewhere = ("`/components/schemas`, `-o=/dev/null`, `:(exclude)*/x.kt`, `+(a/b)`, "
                     "`[[:alnum:]]/x`, `http://h/x`, `<owner>/<repo>`, `origin/main`, "
                     "`repo.maven.apache.org/maven2`, `.git/info/exclude`, `.kt`.\n")
        # A misspelt or renamed first segment is held in a span and in a command, never in
        # prose, where words join with a slash.
        held = "See `gone/A.kt`, `./gone/b` and `ls ./gone/c`, but prose gone/D.kt.\n"
        write(self.root, skill, GOOD_SKILL + elsewhere + held)
        n = GOOD_SKILL.count("\n") + 2
        want = [f"{skill}:{n}: {p} does not exist" for p in ("gone/A.kt", "./gone/b", "./gone/c")]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_glob_or_a_path_below_a_module_is_held_to_what_it_matches(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        service = "META-INF/services/org.dexpace.sdk.core.io.IoProvider"
        for rel in ("sdk-core/build.gradle.kts", "sdk-core/api/sdk-core.api", "config/detekt.yml",
                    f"sdk-io-okio3/src/main/resources/{service}", "lib/core/missing.kt",
                    "sdk-core/src/main/kotlin/x/A.kt"):
            write(self.root, rel, "x\n")
        self.ignored = {"build/out.jar"}
        write(self.root, "build/out.jar", "x\n")
        # A glob passes when it matches a path in the tree: * and ? within a segment, ** across
        # them. A path below a module's root, as a resource's is, passes when a path ends with it.
        held = ("`sdk-*/build.gradle.kts`, `sdk-*/api/*.api`, `'*.kt'`, `config/*`, "
                "`sdk-cor?/build.gradle.kts`, `sdk-io-okio3/**/*.IoProvider`,\n"
                f"`{service}`, `ls sdk-*/api/*.api {service}`.\n"
                # git reads a pathspec's * across segments, as the shell does not.
                "`git ls-files '*/src/main/*.kt' | xargs -n1 dirname`.\n")
        # A glob matching nothing, or only what git ignores, is reported. So is a path below a
        # module that no path ends with, and one under a top-level entry, which is read from the
        # root alone: lib/core/missing.kt holds no core/missing.kt.
        missing = ("`sdk-*/nope.kts`, `sdk-*/*.api`, `build/*.jar`, `ls sdk-*/nope.kts`,\n"
                   "`META-INF/services/org.nope.Missing`, `sdk-core/missing.kt`, "
                   "`core/missing.kt`.\n"
                   "`git ls-files '*/src/main/*.nope'`, `ls */src/main/*.kt`.\n")
        write(self.root, skill, GOOD_SKILL + held + missing)
        n = GOOD_SKILL.count("\n") + 4
        want = [f"{skill}:{n}: sdk-*/nope.kts does not exist",
                f"{skill}:{n}: sdk-*/*.api does not exist",
                f"{skill}:{n}: build/*.jar is ignored by git, so no clone holds it",
                f"{skill}:{n}: sdk-*/nope.kts does not exist",
                f"{skill}:{n + 1}: META-INF/services/org.nope.Missing does not exist",
                f"{skill}:{n + 1}: sdk-core/missing.kt does not exist",
                f"{skill}:{n + 1}: core/missing.kt does not exist",
                f"{skill}:{n + 2}: */src/main/*.nope does not exist",
                f"{skill}:{n + 2}: */src/main/*.kt does not exist"]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_command_word_rules_its_own_simple_command_alone(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, "sdk-core/src/main/kotlin/x/A.kt", "x\n")
        self.ignored = {"build/a/out.jar"}
        write(self.root, "build/a/out.jar", "x\n")
        # git and gh rule the simple command they open, after any assignment and inside $( ).
        passing = ("`ls $(git ls-files '*/src/main/*.kt')`, "
                   "`echo $(gh pr list -R dexpace/java-sdk)`,\n"
                   "`GH_REPO=x gh issue list -R dexpace/java-sdk`, "
                   "`(cd x && git ls-files '*/src/main/*.kt')`, "
                   "`(git ls-files '*/src/main/*.kt')`.\n")
        # And no further: not past a separator, nor past the ) closing their $( ).
        leaking = ("`git fetch && ls sdk-*/src/main/*.kt`, `git status; ls sdk-*/src/main/*.kt`,\n"
                   "`git log -1 | cat sdk-*/src/main/*.kt`, `git fetch && ls src/main/*.kt`,\n"
                   "`gh pr list | cp -R nope/gone.md x`, "
                   "`ls $(git ls-files x) sdk-*/src/main/*.kt`.\n")
        # A pathspec matching only what git ignores is ignored, matched as git matches it.
        ignored = "`git ls-files 'build/*.jar'`.\n"
        write(self.root, skill, GOOD_SKILL + passing + leaking + ignored)
        n = GOOD_SKILL.count("\n") + 3
        nothing = "sdk-*/src/main/*.kt does not exist"
        want = [f"{skill}:{n}: {nothing}", f"{skill}:{n}: {nothing}",
                f"{skill}:{n + 1}: {nothing}", f"{skill}:{n + 1}: src/main/*.kt does not exist",
                f"{skill}:{n + 2}: nope/gone.md does not exist", f"{skill}:{n + 2}: {nothing}",
                f"{skill}:{n + 3}: build/*.jar is ignored by git, so no clone holds it"]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_command_word_is_read_past_assignments_keywords_and_openers(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, "sdk-core/src/main/kotlin/x/A.kt", "x\n")
        p = "'*/src/main/*.kt'"
        # An assignment is read as one before any substitution in it, an opener may stand
        # apart from the word after it, and a keyword is no command: each runs git or gh.
        passing = ["GH_TOKEN=$(cat tok) gh pr list -R dexpace/java-sdk",
                   f"X=$(pwd) git ls-files {p}", f"$( git ls-files {p} )", f"( git ls-files {p} )",
                   f"if git diff --quiet -- {p}; then git add -- {p}; else git rm -- {p}; fi",
                   f"if false; then :; elif git diff --quiet -- {p}; then :; fi",
                   f"while git diff --quiet -- {p}; do git add -- {p}; done",
                   f"until git diff --quiet -- {p}; do :; done", f"! git diff --quiet -- {p}",
                   f"time git ls-files {p}", f"{{ git ls-files {p}; }}",
                   f"diff <(git ls-files {p}) x"]
        # A word closing one substitution and opening the next hands the words after it to the
        # next one's command.
        glued = "`echo $(git ls-files 'a/*')$(ls sdk-*/src/main/*.kt)`.\n"
        write(self.root, skill, GOOD_SKILL + "".join(f"`{s}`\n" for s in passing) + glued)
        n = GOOD_SKILL.count("\n") + 1 + len(passing)
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: sdk-*/src/main/*.kt does not exist"])

    def test_a_glob_is_not_walked_for_into_a_nested_worktree(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # A nested worktree, which its .git marks, holds another branch's files, though its own
        # directory is matched; a build's output, which git ignores too, holds files of this
        # one, as a submodule's does though a .git marks the submodule too.
        self.ignored = {"wt/.git", "wt/sdk-x/src/main/B.kt", "nest/wt/.git", "build/a/out.jar",
                        "styleguide/.git", "styleguide/build/x.class"}
        self.submodules = {"styleguide"}
        for rel in self.ignored:
            write(self.root, rel, "x\n")
        write(self.root, skill, GOOD_SKILL + "`git ls-files '*/src/main/B.kt'`, "
                                             "`git ls-files 'build/*.jar'`, "
                                             "`ls s*/build/*.class n*/wt`.\n")
        n = GOOD_SKILL.count("\n") + 1
        self.assertEqual(sorted(self.lint()[1]), sorted([
            f"{skill}:{n}: */src/main/B.kt does not exist",
            f"{skill}:{n}: build/*.jar is ignored by git, so no clone holds it",
            f"{skill}:{n}: s*/build/*.class is ignored by git, so no clone holds it",
            f"{skill}:{n}: n*/wt is ignored by git, so no clone holds it"]))

    def test_a_quoted_bracket_or_separator_opens_and_splits_nothing(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, "sdk-core/src/main/kotlin/x/A.kt", "x\n")
        p = "'*/src/main/*.kt'"
        # Quoted or escaped, a bracket, a $( or a separator is text: each still runs git. Inside
        # double quotes a $( still opens a substitution, as the shell reads one.
        passing = [f"git grep -nF 'foo(' -- {p}", f'git grep -n "foo(" -- {p}',
                   f"git grep -nE '(foo|bar' -- {p}", f"git log --grep 'a | b' -- {p}",
                   f"git log --grep 'x; y' -- {p}", f"git log --grep 'a $(b' -- {p}",
                   f"git grep -n foo\\( -- {p}", f"echo \"$(git ls-files {p})\"",
                   f"X='a b' git ls-files {p}", f"$(git grep -n ')' -- {p})"]
        # A separator glued to the words around it still ends the command.
        glued = "`git fetch&&ls sdk-*/src/main/*.kt`.\n"
        write(self.root, skill, GOOD_SKILL + "".join(f"`{s}`\n" for s in passing) + glued)
        n = GOOD_SKILL.count("\n") + 1 + len(passing)
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: sdk-*/src/main/*.kt does not exist"])

    def test_a_glob_matching_an_ignored_directory_says_so(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # A glob matches a directory git ignores whole, and what it holds, as its path does.
        self.ignored = {"sdk-core/build/x.class", "core/build/libs/a.jar"}
        write(self.root, "sdk-core/build.gradle.kts", "x\n")
        for rel in self.ignored:
            write(self.root, rel, "x\n")
        write(self.root, skill, GOOD_SKILL + "`ls sdk-*/build sdk-core/build`,\n"
                                             "`ls c*/build/libs/*.jar core/build/libs/*.jar`.\n")
        n = GOOD_SKILL.count("\n") + 1
        why = "is ignored by git, so no clone holds it"
        self.assertEqual(self.lint()[1], [
            f"{skill}:{n}: sdk-*/build {why}", f"{skill}:{n}: sdk-core/build {why}",
            f"{skill}:{n + 1}: c*/build/libs/*.jar {why}",
            f"{skill}:{n + 1}: core/build/libs/*.jar {why}"])

    def test_a_github_api_repos_path_in_a_span_is_not_a_tree_path(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        line = ("Run `gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1'` and "
                "`repos/dexpace/java-sdk/pulls/1`, not `gone/A.kt`.\n")
        write(self.root, skill, GOOD_SKILL + line)
        n = GOOD_SKILL.count("\n") + 1
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: gone/A.kt does not exist"])

    def test_a_repository_gh_takes_by_flag_is_not_a_tree_path(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # gh's -R and --repo take OWNER/NAME; an API endpoint is a repos/ path, placeholders and
        # all. None is held to the tree.
        named = ('`gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "<x>"`,\n'
                 "`gh pr view N --repo dexpace/java-sdk`, `gh pr list --repo=dexpace/java-sdk`,\n"
                 "`gh api repos/dexpace/java-sdk/pulls/N/comments` and\n"
                 "`gh api 'repos/{owner}/{repo}/commits/<sha>/pulls'`.\n")
        # Only the word after the flag is a repository, and only for gh: cp's -R is recursive.
        held = "`gh issue list -R dexpace/java-sdk -F nope/missing.md`, `cp -R nope/gone.md x`.\n"
        write(self.root, skill, GOOD_SKILL + named + held)
        n = GOOD_SKILL.count("\n") + 5
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: nope/missing.md does not exist",
                                          f"{skill}:{n}: nope/gone.md does not exist"])

    def test_a_pattern_or_a_ref_in_a_span_names_no_path(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # Each holds a "/" in a form no repository path takes: a pattern, a ref, a refspec or a
        # formula.
        spans = ("`grep -E 'okhttp|jackson|org/junit'`, `sed 's/^a/b/'`, "
                 "`2 + 2/(log2(n) + 2)`, "
                 "`grep 'a\\/b'`, `refs/remotes/origin/main`, "
                 "`git fetch <url> main:refs/remotes/origin/main`, "
                 "`git restore --worktree :/`, `git grep -n x -- :(top)gone/D.kt`, "
                 "`curl localhost:8080/v1/x`, "
                 "`gone/A.kt:12`, `gone/B.kt:12:5`, `gone/C.kt:3-4`, `core/A.kt:1:2`, "
                 "`core/A.kt:1-2`.\n")
        write(self.root, skill, GOOD_SKILL + spans)
        n = GOOD_SKILL.count("\n") + 1
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: gone/A.kt:12 does not exist",
                                          f"{skill}:{n}: gone/B.kt:12:5 does not exist",
                                          f"{skill}:{n}: gone/C.kt:3-4 does not exist"])

    def test_a_rule_cited_by_its_key_alone_is_reported(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, skill,
              GOOD_SKILL + "Cite `#do-the-thing` or `#gate`, not `#N`, `#1234` or `#`; prose cites "
              "#in-prose and a command `see #in-a-command`, but not C#, issue #12, a/#path or "
              "[a heading](../../../docs/plan.md#a-heading).\n")
        write(self.root, "docs/plan.md", "# A heading\n")
        n = GOOD_SKILL.count("\n") + 1
        want = [f"{skill}:{n}: cites #{key} by its key alone: cite references/<file>.md#{key}"
                for key in ("do-the-thing", "gate", "in-prose", "in-a-command")]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_repository_script_is_found_beside_the_skills_own(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        script(self.root, "scripts/fuzz.sh", "true\n")
        # The skill and the repository both hold scripts/tool.py, which is no finding.
        script(self.root, "scripts/tool.py", "true\n")
        write(self.root, skill, GOOD_SKILL + "Run `scripts/fuzz.sh`, `./scripts/./fuzz.sh`, "
              "`scripts/tool.py`, `scripts/../scripts/test_tool.py` and `scripts/none.sh`.\n")
        n = GOOD_SKILL.count("\n") + 1
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: scripts/none.sh does not exist"])

    def test_a_quoted_one_word_span_is_read_as_a_commands_word_is(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        named = ("See `\"core/A.kt\"`, `'core/A.kt'`, `\"tool.py\"`, `'java-sdk-good'`, "
                 "`core/A.kt,`,\n`cat core/A.kt; true` and `cat \"core/A.kt\"`.\n")
        lost = "Not `\"core/gone.kt\"`, `'core/lost.kt'`, `\"gone.py\"` or `'java-sdk-gone'`.\n"
        write(self.root, skill, GOOD_SKILL + named + lost)
        n = GOOD_SKILL.count("\n") + 3
        want = [f"{skill}:{n}: \"core/gone.kt\" does not exist",
                f"{skill}:{n}: 'core/lost.kt' does not exist",
                f"{skill}:{n}: no file named gone.py",
                f"{skill}:{n}: no skill named java-sdk-gone"]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_word_opening_with_a_variable_names_no_path(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # Each expands to a place outside the tree, so none is held to it, and a $ ending a word
        # anchors a pattern; a word naming a path is held.
        spans = ("Then `ls \"$PWD/core\"`, `ls $PWD/gone`, `ls $D/core`, `cat $OUT/x.log`, "
                 "`ls \"$HOME/x\"`, `ls ${PWD}/core`, `ls '$TMP/y'`, `$WORK/z` and "
                 "`grep -l 'core/A.kt$' x`, but not `cat gone/x.kt`.\n")
        write(self.root, skill, GOOD_SKILL + spans)
        n = GOOD_SKILL.count("\n") + 1
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: gone/x.kt does not exist"])

    def test_a_path_git_ignores_is_held_as_no_clone_has_it(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        local = ("# L\n\nRules kept on one machine.\n\n## Local\n`local-rule`\n\n"
                 "- **Rule.** x.\n- **Why.** y (#1).\n")
        for rel, text in (("docs/plan.md", "a plan\n"),
                          ("core/build/Gen.kt", "package core\n"),
                          (".claude/skills/java-sdk-good/references/local.md", local)):
            write(self.root, rel, text)
            self.ignored.add(rel)
        # A file outside the repository is in no clone either, whatever is on disk.
        write(Path(self.dir.name), "outside.md", "x\n")
        write(self.root, skill, GOOD_SKILL
              + "Ignored: `docs/plan.md`, `cat ./core/build/Gen.kt`, prose docs/plan.md, "
                "`references/local.md#local-rule`, `references/local.md`,\n"
                "and outside: `../outside.md`, but `core/./A.kt` is in the tree.\n")
        n = GOOD_SKILL.count("\n") + 1
        lost = "is ignored by git, so no clone holds it"
        want = [f"{skill}:{n}: docs/plan.md {lost}", f"{skill}:{n}: ./core/build/Gen.kt {lost}",
                f"{skill}:{n}: docs/plan.md {lost}",
                f"{skill}:{n}: references/local.md {lost}",
                f"{skill}:{n}: references/local.md {lost}",
                f"{skill}:{n + 1}: ../outside.md does not exist"]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_code_span_broken_across_lines_is_reported_once(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # Each fence holds an odd backtick: tildes around backticks, an indented fence, a longer
        # fence around a shorter one, and a block around a line that, with an info string after
        # its run, cannot close it.
        fences = ("```markdown\n`odd\n```\n\n~~~\n```\n`odd\n~~~\n\n   ```\n`odd\n   ```\n\n"
                  "````\n```\n`odd\n````\n\n```\n```text\n`odd\n```\n\n")
        # A backtick run with a backtick in its info string opens no block, so the span after it
        # is read.
        text = (GOOD_SKILL + "Run `./gradlew\n--quiet` there.\n\n" + fences
                + "```a`b\nRun `./gradlew\n--quiet` too.\n")
        write(self.root, skill, text)
        lines = [GOOD_SKILL.count("\n") + 1, text.count("\n") - 1]
        want = [f"{skill}:{n}: a code span breaks onto the next line" for n in lines]
        self.assertEqual(self.lint()[1], want)

    def test_a_fence_closed_by_a_longer_run_ends_its_block(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        text = GOOD_SKILL + "```\n`odd\n````\n\nRun `./gradlew\n--quiet` after it.\n"
        write(self.root, skill, text)
        n = text.count("\n") - 1
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: a code span breaks onto the next line"])

    def test_a_double_backtick_span_holding_a_backtick_is_whole(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, skill, GOOD_SKILL + "Write `` a`b `` on one line.\n")
        self.assertEqual(self.lint()[1], [])

    def test_a_heading_inside_a_fenced_block_opens_no_rule(self):
        ref = ".claude/skills/java-sdk-good/references/r.md"
        write(self.root, ref, "# R\n\nAn issue reads:\n\n```markdown\n## Problem\n```\n\n" + RULE)
        self.assertEqual(self.lint()[1], [])

    def test_a_description_must_open_with_use_when_itself(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        body = GOOD_SKILL.split("---\n", 2)[2]
        front = "---\nname: java-sdk-good\ndescription: Use this skill when testing.\n---\n"
        write(self.root, skill, front + body)
        self.assertEqual(self.lint()[1], [f'{skill}:1: description must start "Use when"'])

    def test_a_key_a_file_only_mentions_in_prose_is_no_rule_of_it(self):
        ref = ".claude/skills/java-sdk-good/references/r.md"
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, ref, "# R\n\nThis names `do-the-thing` and `mentioned-only` in prose.\n\n" + RULE)
        write(self.root, skill, GOOD_SKILL + "Cite `references/r.md#mentioned-only`.\n")
        n = GOOD_SKILL.count("\n") + 1
        self.assertIn(f"{skill}:{n}: references/r.md holds no rule mentioned-only", self.lint()[1])

    def test_a_home_relative_path_names_one_machine(self):
        ref = ".claude/skills/java-sdk-good/references/r.md"
        write(self.root, ref, "# R\n\nKeep notes in ~" "/notes.\n\n" + RULE)
        self.assertEqual(self.lint()[1], [f"{ref}:3: names one machine or a memory link"])

    def test_a_section_wrapped_onto_the_next_line_is_checked_once(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, skill, GOOD_SKILL + "See product-spec\n§99.1 and product-spec §97.1, "
              "then product-spec §\n98.2, but product-spec §4.3 holds.\n")
        n = GOOD_SKILL.count("\n") + 1
        want = [f"{skill}:{n}: docs/product-spec.md has no section 99.1",
                f"{skill}:{n + 1}: docs/product-spec.md has no section 97.1",
                f"{skill}:{n + 1}: docs/product-spec.md has no section 98.2"]
        self.assertEqual(self.lint()[1], want)

    def test_a_section_naming_no_document_is_reported(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, skill, GOOD_SKILL + "See product-spec §4.3 and §4.3, RFC 3986 §5.2, or\n"
              "product-spec.md\n§4.3.\n")
        n = GOOD_SKILL.count("\n") + 1
        want = f"{skill}:{n}: a § names no document: name it first, as in product-spec §N"
        self.assertEqual(self.lint()[1], [want])

    def test_a_design_citation_naming_no_file_or_a_bare_section_is_reported(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, skill, GOOD_SKILL + "See `docs/guide/gone.md#x` and models §4.3.\n")
        n = GOOD_SKILL.count("\n") + 1
        want = [f"{skill}:{n}: a § names no document: name it first, as in product-spec §N",
                f"{skill}:{n}: docs/guide/gone.md#x does not exist"]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_a_scalar_is_read_as_yaml_reads_it(self):
        cases = {"Use when: plain": "Use when: plain", "'it''s'": "it's",
                 '"a \\"b\\" \\\\c"': 'a "b" \\c', "''": "", "": "",
                 '"x" # a comment': "x", "'x'\t# a comment": "x",
                 ">-": None, "|": None, "'open": None, '"open': None, '"ends in \\"': None,
                 "'it''": None, '"x" b': None, '"x"#c': None}
        for value, want in cases.items():
            with self.subTest(value=value):
                self.assertEqual(skills_lint.scalar(value), want)

    def test_a_quoted_value_is_read_as_yaml_reads_it_and_a_block_scalar_is_refused(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        body = GOOD_SKILL.split("---\n", 2)[2]
        spans = f"{skill}:1: description is not a one-line plain or quoted value; write it as one"
        cases = [
            ('name: "java-sdk-good"\ndescription: "Use when quoted: \\"as told\\"."\n', []),
            ("name: java-sdk-good\ndescription: 'Use when it''s quoted: once.'\n", []),
            ("name: java-sdk-good\ndescription: >-\n  Use when folded.\n", [spans]),
            ('name: java-sdk-good\ndescription: "Use when\n  never closed."\n', [spans]),
        ]
        for front, want in cases:
            with self.subTest(front=front):
                write(self.root, skill, f"---\n{front}---\n{body}")
                self.assertEqual(self.lint()[1], want)
        # A value the lint does not read leaves the body's limit checked.
        long = "word " * 501 + body
        write(self.root, skill, f"---\n{cases[2][0]}---\n{long}")
        words = len(long.split())
        self.assertEqual(self.lint()[1], [spans, f"{skill}: body is {words} words, over 500"])

    def test_a_name_is_held_to_the_specification(self):
        for name in ("double--hyphen", "-leading", "trailing-", "x" * 65):
            with self.subTest(name=name):
                skill = f".claude/skills/{name}/"
                write(self.root, skill + "SKILL.md",
                      f"---\nname: {name}\ndescription: Use when testing.\n---\n")
                _, got = self.lint()
                want = (f"{skill}SKILL.md:1: name {name!r} is not 1-64 lowercase letters and "
                        "digits joined by single hyphens")
                self.assertIn(want, got)
                (self.root / skill / "SKILL.md").unlink()
                (self.root / skill).rmdir()
        write(self.root, ".claude/skills/" + "x" * 64 + "/SKILL.md",
              "---\nname: " + "x" * 64 + "\ndescription: Use when testing.\n---\n")
        self.assertEqual(self.lint()[1], [], "64 characters is within the limit")

    def test_a_positional_placeholder_is_refused_in_a_body_and_kept_in_a_reference(self):
        skill = ".claude/skills/java-sdk-good/"
        awk = "Run `awk '{print c\":\"$0}'` and `awk '{print $(0)}'`.\n"
        write(self.root, skill + "SKILL.md", GOOD_SKILL + "```bash\nsed -n \"$1p\"\n```\n" + awk)
        write(self.root, skill + "references/r.md", "# R\n\n" + awk + "\n" + RULE)
        lines = len(GOOD_SKILL.split("\n"))
        message = ("a $ before a digit is replaced by the skill's arguments when it loads; "
                   "spell an awk field $(N) and a shell parameter ${N}")
        self.assertEqual(self.lint()[1], [f"{skill}SKILL.md:{lines + 1}: {message}",
                                          f"{skill}SKILL.md:{lines + 3}: {message}"])

    def test_a_description_is_held_to_500_characters(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        body = GOOD_SKILL.split("---\n", 2)[2]
        over = f"{skill}:1: description is 501 characters, over 500"
        for size, want in ((500, []), (501, [over])):
            with self.subTest(size=size):
                description = "Use when " + "x" * (size - len("Use when "))
                front = f"---\nname: java-sdk-good\ndescription: {description}\n---\n"
                write(self.root, skill, front + body)
                self.assertEqual(self.lint()[1], want)

    def test_frontmatter_holds_only_fields_once_and_values_yaml_reads_whole(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        write(self.root, skill, "---\nname: java-sdk-good\n"
              "description: Use when testing: a colon.\n"
              "descripton: typo\n"
              "license: MIT #note\n"
              "compatibility: Needs git:\n"
              "name: java-sdk-good\n"
              "metadata:\n  author: x\n"
              "allowed-tools: 'Bash(a: b) #ok'\n"
              "# a comment\n"
              "not a key\n"
              "---\n\n" + GOOD_SKILL.split("---\n", 2)[2])
        _, got = self.lint()
        want = [
            f"{skill}:3: description holds an unquoted ':', which YAML refuses: quote it",
            f"{skill}:4: descripton is not a frontmatter field (name, description, license, "
            "compatibility, metadata, allowed-tools)",
            f"{skill}:5: license holds ' #', which YAML reads as a comment that cuts the value: "
            "quote it",
            f"{skill}:6: compatibility holds an unquoted ':', which YAML refuses: quote it",
            f"{skill}:7: name is set twice, and YAML keeps only the last",
            f"{skill}:12: frontmatter line is no key: value",
        ]
        self.assertEqual(sorted(got), sorted(want), "\n".join(got))

    def test_a_memory_link_is_caught_and_a_bracket_class_is_not(self):
        write(self.root, ".claude/skills/java-sdk-good/references/r.md",
              "# R\n\nSee [" "[some-note]] and grep '[[:space:]]'.\n\n" + RULE)
        _, got = self.lint()
        want = ".claude/skills/java-sdk-good/references/r.md:3: names one machine or a memory link"
        self.assertEqual(got, [want])

    def test_each_rule_problem_is_reported(self):
        ref = ".claude/skills/java-sdk-good/references/r.md"
        bad = ("# R\n\n"
               "## No key\n\n- **Rule.** x.\n- **Why.** y (#1).\n\n"
               + RULE +
               "## Twice\n`do-the-thing`\n\n- **Rule.** x.\n- **Why.** y (#1).\n\n"
               "## Extra bullet\n`extra`\n\n- **Rule.** x.\n- **Also.** z.\n- **Why.** y (#1).\n\n"
               "## Seen\n`seen`\n\n- **Rule.** x.\n- **Why.** y (#1).\n- **Seen in #2** (a): q\n\n"
               "## No why\n`no-why`\n\n- **Rule.** x.\n- **Probe.** p.\n\n"
               "## Uncited\n`uncited`\n\n- **Rule.** x.\n- **Why.** It broke.\n\n"
               "## Long\n`long`\n\n- **Rule.** " + "word " * 150 + "\n- **Why.** y (#1).\n")
        write(self.root, ref, bad)
        _, got = self.lint()
        want = [
            f"{ref}:3: a rule's heading must be followed by its `key`",
            f"{ref}:16: key do-the-thing is also used at {ref}:9",
            f"{ref}:21: rule extra has Rule, Also, Why bullets, "
            "not Rule, Why and an optional Probe",
            f"{ref}:33: rule seen has a line that is no bullet of it",
            f"{ref}:35: rule no-why has Rule, Probe bullets, not Rule, Why and an optional Probe",
            f"{ref}:41: rule uncited cites no PR or issue in its Why",
            f"{ref}:47: rule long is 159 words, over 150",
        ]
        self.assertEqual(sorted(got), sorted(want), "\n".join(got))

    def test_an_import_outside_the_standard_library_is_reported(self):
        write(self.root, ".claude/skills/other-skill/SKILL.md",
              "---\nname: other-skill\ndescription: Use when testing.\n---\n\n"
              "Run `scripts/shared.py`.\n")
        script(self.root, ".claude/skills/other-skill/scripts/shared.py", HEADER + "x = 1\n")
        write(self.root, ".claude/skills/other-skill/scripts/test_shared.py", "import shared\n")
        script(self.root, ".claude/skills/java-sdk-good/scripts/tool.py",
               HEADER + "import json\nimport concurrent.futures\nfrom os import path\n"
               "import no_such_module_anywhere\nimport shared\n")
        _, got = self.lint()
        want = (".claude/skills/java-sdk-good/scripts/tool.py:8: "
                "imports no_such_module_anywhere, outside the standard library")
        self.assertEqual(got, [want])

    def test_a_script_declares_python_3_14_in_its_script_block(self):
        tool = ".claude/skills/java-sdk-good/scripts/tool.py"
        want = f'{tool}: declares no `requires-python = ">=3.14"` script block'
        for text in ("import json\n", HEADER.replace("3.14", "3.9") + "import json\n"):
            with self.subTest(text=text):
                script(self.root, tool, text)
                self.assertEqual(self.lint()[1], [want])

    def test_a_script_runs_on_its_own_under_python_3_14(self):
        tool = ".claude/skills/java-sdk-good/scripts/tool.py"
        first = f"{tool}: has no `#!/usr/bin/env python3.14` first line"
        cases = [(HEADER, 0o755, first), ("#!/usr/bin/env python3\n" + HEADER, 0o755, first),
                 ("\n" + SHEBANG + HEADER, 0o755, first),
                 (SHEBANG + HEADER, 0o644, f"{tool}: is not executable")]
        for text, mode, want in cases:
            with self.subTest(text=text, mode=oct(mode)):
                write(self.root, tool, text + "import json\n").chmod(mode)
                self.assertEqual(self.lint()[1], [want])

    def test_declares_kotlin(self):
        enum = ('enum class P(val s: String) {\n    /** HTTP/1.0; legacy (old. */\n'
                '    HTTP_1_0("a"),\n    @Deprecated("x") HTTP_1_1("b");\n    fun f() = s\n}\n')
        nested = ('enum class E(val f: () -> Int) {\n    A({ g() }),\n'
                  '    B { override fun toString() = "b" },\n    C;\n'
                  '    val other: Map<String, D> = emptyMap()\n}\n')
        bodiless = "enum class Empty\nfun main() {\n    Ghost.run()\n}\n"
        implementing = "enum class Empty : Named\nfun main() { Ghost() }\n"
        full = ("enum class E @Inject constructor(val f: () -> Int) :\n"
                "    Named, Comparable<Map<String, Int>>\n{\n    A({ 1 }), B\n}\n")
        cases = [
            ("fun foo()", "foo", True),
            ("fun <T> Foo.bar(x: T)", "bar", True),
            ("data class Foo(", "Foo", True),
            ("sealed interface Foo", "Foo", True),
            ("fun interface Foo", "Foo", True),
            ("companion object Factory", "Factory", True),
            ("const val MAX = 1", "MAX", True),
            ("typealias Foo = Bar", "Foo", True),
            ("enum class E { ALPHA, BETA }", "BETA", True),
            ("val x = foo()", "foo", False),
            ("class FooBar", "Foo", False),
            # A class literal opens no declaration.
            ("val pair = Foo::class to bar", "to", False),
            # A bounded type parameter, a generic or nullable receiver, a constructor property.
            ("fun <T : Comparable<T>> List<T>.top(): T", "top", True),
            ("val String?.size: Int get() = 0", "size", True),
            ("class Point(val x: Int, private var y: Int)", "y", True),
            # An extension's receiver is declared elsewhere, whatever its type arguments.
            ("fun <T> Foo.bar(x: T)", "Foo", False),
            ("val String?.size: Int get() = 0", "String", False),
            ("fun Headers.toMap()", "Headers", False),
            ("fun <T> List<T>.top()", "List", False),
            ("class Foo<T>", "Foo", True),
            # A comment declares nothing, and a comment marker inside a string opens none.
            ("// class Buried\n/** fun alsoBuried() */\n", "Buried", False),
            ("// class Buried\n/** fun alsoBuried() */\n", "alsoBuried", False),
            ('val accept = "*/*"\nfun after() = 1\n/* a comment */\n', "after", True),
            # A string declares nothing, and a bracket inside one or a raw one counts for none.
            ('val s = "class Ghost"', "Ghost", False),
            ('val s = """\n    class Ghost\n"""', "Ghost", False),
            ('enum class E { A("{"), B }', "B", True),
            ("enum class E { A('{'), B }", "B", True),
            # An entry after a comment holding a ";" or "(", or after an annotation.
            (enum, "HTTP_1_0", True),
            (enum, "HTTP_1_1", True),
            # An entry after one with arguments or a body; neither what they call nor a name
            # after the ";" closing the entries is one.
            (nested, "C", True),
            (nested, "g", False),
            (nested, "D", False),
            # An enum with no body has no entries: the next body is another declaration's.
            (bodiless, "Ghost", False),
            (implementing, "Ghost", False),
            # A body after a constructor and supertypes, on a line of its own.
            (full, "B", True),
            # A body after an interface delegated by an expression, or after an annotation with
            # arguments before the constructor.
            ("enum class E : Named by Impl { A, B }", "A", True),
            ("enum class E : Named by impl(1), Other { A, B }", "B", True),
            ('enum class E @Suppress("x") constructor(val x: Int) { A(1) }', "A", True),
        ]
        for source, name, want in cases:
            with self.subTest(source=source, name=name):
                self.assertEqual(skills_lint.declares(source, name), want)

    def test_kotlin_name_held_to_its_file(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        kt = "sdk-core/src/main/kotlin/x/Headers.kt"
        write(self.root, kt, "package x\n\n/** Not class Mentioned. */\n"
                             "public class Headers {\n    public fun get(): String = lookup()\n}\n")
        named = f"`Headers` in `{kt}` and `get` in `{kt}`.\n"
        lost = (f"`Nope` in `{kt}`, `lookup` in `{kt}`, `Mentioned` in `{kt}` and\n"
                "`Lost` in `sdk-core/src/main/kotlin/x/Gone.kt`.\n")
        wrapped = f"A wrapped `Headers` in\n  `{kt}` passes, and `Wrapt` in\n  `{kt}` does not.\n"
        write(self.root, skill, GOOD_SKILL + named + lost + wrapped)
        n = GOOD_SKILL.count("\n") + 2
        want = [f"{skill}:{n}: `Nope` is not declared in {kt}",
                f"{skill}:{n}: `lookup` is not declared in {kt}",
                f"{skill}:{n}: `Mentioned` is not declared in {kt}",
                f"{skill}:{n + 1}: sdk-core/src/main/kotlin/x/Gone.kt does not exist",
                f"{skill}:{n + 3}: `Wrapt` is not declared in {kt}"]
        self.assertEqual(sorted(self.lint()[1]), sorted(want))

    def test_requirement_ids(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # The fixture's docs/product-spec.md defines RETRY-7 and XCUT-3, one in each form the
        # specification writes an ID in. A sweep's finding ID, such as G-A4, is no requirement.
        write(self.root, skill, GOOD_SKILL + "Per `RETRY-7` and `XCUT-3` of "
              "`docs/product-spec.md`, not `RETRY-99` or `RETRY-70`; `G-A4` is no requirement.\n")
        n = GOOD_SKILL.count("\n") + 1
        want = [f"{skill}:{n}: requirement RETRY-99 is not defined in docs/product-spec.md",
                f"{skill}:{n}: requirement RETRY-70 is not defined in docs/product-spec.md"]
        self.assertEqual(self.lint()[1], want)
        cases = [("- **RETRY-7** (**MUST**): x", "RETRY-7", True),
                 ("- **XCUT-3 (MUST).** y", "XCUT-3", True),
                 ("- **RETRY-70** (**MUST**): x", "RETRY-7", False),
                 ("- RETRY-7 (MUST): x", "RETRY-7", False),
                 # Two IDs one bullet defines, in two bold spans or in one.
                 ("- **SEAM-29** / **HTTP-2** (**MUST**): x", "SEAM-29", True),
                 ("- **SEAM-29** / **HTTP-2** (**MUST**): x", "HTTP-2", True),
                 ("- **HTTP-36 / BODY-1** (**MUST**): x", "BODY-1", True),
                 ("  - **RETRY-7** (**MUST**): an indented bullet", "RETRY-7", True),
                 # A row of the specification's requirement index.
                 ("| RECOV-20 | MUST | Recovery | x |", "RECOV-20", True),
                 # A bold ID in a prose paragraph is a cross-reference.
                 ("Retries back off (**RETRY-7**), as\n**RETRY-7** says.\n", "RETRY-7", False),
                 ("| x | RETRY-7 | y |", "RETRY-7", False)]
        for spec, rid, want in cases:
            with self.subTest(spec=spec, rid=rid):
                self.assertEqual(skills_lint.defines_requirement(spec, rid), want)

    def test_a_requirement_with_no_spec_to_hold_it_to(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        ref = ".claude/skills/java-sdk-good/references/r.md"
        # With the spec gone no ID can be held to it: the first span spelling one says so, once,
        # whatever its prefix, and none after it does. Its sections are gone with it.
        (self.root / "docs" / "product-spec.md").unlink()
        write(self.root, skill, GOOD_SKILL + "Per `A-1` and `UTF-8`,\nnot `RETRY-99`.\n")
        n = GOOD_SKILL.count("\n") + 1
        probe = (self.root / ref).read_text()
        self.assertEqual(sorted(self.lint()[1]), sorted([
            f"{skill}:{n}: requirement A-1 cannot be checked: docs/product-spec.md does not exist",
            f"{skill}:{GOOD_SKILL[:GOOD_SKILL.index('§')].count(chr(10)) + 1}: "
            "docs/product-spec.md has no section 4.3",
            f"{ref}:{probe[:probe.index('§')].count(chr(10)) + 1}: "
            "docs/product-spec.md has no section 4.3"]))

    def test_a_requirement_bold_only_in_prose_is_not_defined(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # The fixture's docs/product-spec.md names RETRY-8 in bold only in a prose paragraph.
        write(self.root, skill, GOOD_SKILL + "Not `RETRY-8`.\n")
        n = GOOD_SKILL.count("\n") + 1
        self.assertEqual(self.lint()[1], [
            f"{skill}:{n}: requirement RETRY-8 is not defined in docs/product-spec.md"])

    def test_a_requirement_prefix_is_one_the_spec_defines_an_id_with(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        # UTF-8 and the rest have the shape of an ID, but the spec defines no ID with their prefix;
        # it does with TRANSPORT, however long that prefix is.
        write(self.root, skill, GOOD_SKILL + "Not IDs: `UTF-8`, `SHA-256`, `ISO-8601` and "
              "`RFC-7235`.\nIDs: `RETRY-99`, `TRANSPORT-1` and `TRANSPORT-99`.\n")
        n = GOOD_SKILL.count("\n") + 2
        self.assertEqual(self.lint()[1], [
            f"{skill}:{n}: requirement RETRY-99 is not defined in docs/product-spec.md",
            f"{skill}:{n}: requirement TRANSPORT-99 is not defined in docs/product-spec.md"])

    def test_submodule_path(self):
        skill = ".claude/skills/java-sdk-good/SKILL.md"
        chapter = "styleguide/kotlin/01-formatting-and-tooling.md"
        write(self.root, skill, GOOD_SKILL + f"Read `{chapter}`,\nprose {chapter},\n"
              "and `styleguide/kotlin/gone.md`.\n")
        self.submodules = {"styleguide"}
        n = GOOD_SKILL.count("\n") + 1
        # Not checked out, the submodule holds no file, so no path inside it can be held.
        unread = "styleguide is a submodule that is not checked out"
        self.assertEqual(self.lint()[1], [f"{skill}:{n}: {unread}", f"{skill}:{n + 1}: {unread}",
                                          f"{skill}:{n + 2}: {unread}"])
        # Checked out, its files are held as the tree's own.
        write(self.root, chapter, "# Formatting\n")
        self.assertEqual(self.lint()[1],
                         [f"{skill}:{n + 2}: styleguide/kotlin/gone.md does not exist"])

    def test_cross_repo_citation(self):
        ref = ".claude/skills/java-sdk-good/references/r.md"
        write(self.root, ref, GOOD_REFERENCE + "\n## Carried over\n`carried-over`\n\n"
              "- **Rule.** x.\n- **Why.** It broke there (dexpace/morphic#2379).\n")
        self.assertEqual(self.lint()[1], [])


class ArgumentsTest(unittest.TestCase):
    def test_an_argument_is_refused_before_anything_is_linted(self):
        for argv in (["--strict"], [".claude/skills/one-skill"]):
            with self.subTest(argv=argv):
                with mock.patch.object(skills_lint, "findings") as lint, \
                        contextlib.redirect_stderr(io.StringIO()), \
                        self.assertRaises(SystemExit) as e:
                    skills_lint.main(argv)
                self.assertEqual(e.exception.code, 2)
                lint.assert_not_called()

    def test_a_tree_with_no_repository_is_told_how_to_make_one(self):
        hint = "; in a copy git archive unpacked, run git init and git add -A first\n"
        # git's own reason leads, as a refusal inside a .git directory is no missing repository.
        cases = (("no repository",
                  "fatal: not a git repository (or any of the parent directories): .git\n",
                  "fatal: not a git repository (or any of the parent directories): .git"),
                 ("inside .git", "fatal: this operation must be run in a work tree\n",
                  "fatal: this operation must be run in a work tree"),
                 ("a reason over lines",
                  "fatal: detected dubious ownership in repository at '/r'\n"
                  "To add an exception for this directory, call:\n\n"
                  "\tgit config --global --add safe.directory /r\n",
                  "fatal: detected dubious ownership in repository at '/r'"),
                 ("git said nothing", "", "git rev-parse exited 128"))
        for name, stderr, said in cases:
            with self.subTest(name):
                err = io.StringIO()
                refused = subprocess.CalledProcessError(
                    128, ["git", "rev-parse", "--show-toplevel"], "", stderr)
                with mock.patch.object(skills_lint, "git", side_effect=refused), \
                        mock.patch.object(skills_lint, "findings") as lint, \
                        contextlib.redirect_stderr(err):
                    self.assertEqual(skills_lint.main([]), 2)
                self.assertEqual(err.getvalue(), f"skills_lint: {said}{hint}")
                lint.assert_not_called()

    def test_no_git_or_no_working_directory_is_one_line_not_a_traceback(self):
        with tempfile.TemporaryDirectory() as d:
            gone = Path(d) / "gone"
            gone.mkdir()
            cases = (("no git on PATH", d, str(gone), False),
                     ("a removed working directory", gone, os.environ["PATH"], True))
            for name, cwd, path, remove in cases:
                with self.subTest(name):
                    with contextlib.chdir(cwd), mock.patch.dict(os.environ, {"PATH": path}), \
                            mock.patch.object(skills_lint, "findings") as lint, \
                            contextlib.redirect_stderr(io.StringIO()) as err:
                        if remove:
                            gone.rmdir()
                        code = skills_lint.main([])
                    self.assertEqual(code, 2)
                    self.assertRegex(err.getvalue(), r"^skills_lint: \[Errno 2\] [^\n]*\n$")
                    lint.assert_not_called()

    def test_help_prints_the_usage_and_lints_nothing(self):
        out = io.StringIO()
        with mock.patch.object(skills_lint, "findings") as lint, \
                contextlib.redirect_stdout(out), self.assertRaises(SystemExit) as e:
            skills_lint.main(["--help"])
        self.assertEqual(e.exception.code, 0)
        self.assertIn("Hold the skills under .claude/skills", out.getvalue())
        lint.assert_not_called()


def git_env() -> dict[str, str]:
    """Return the environment a test commits in, with an identity of its own."""
    return {**os.environ, "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@t",
            "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@t"}


class LoadTreeTest(unittest.TestCase):
    def test_top_level_entries_and_every_file_path_are_read(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            env = git_env()
            git = ["git", "-C", d]
            subprocess.run(git + ["init", "-q"], check=True, env=env)
            write(root, "core/A.kt", "package core\n")
            write(root, "core/Gone.kt", "package core\n")
            # Names git would quote and escape, as it does one holding a non-ASCII letter.
            write(root, "données/B.kt", "package d\n")
            write(root, ".gitignore", "out/\n")
            subprocess.run(git + ["add", "-A"], check=True, env=env)
            subprocess.run(git + ["commit", "-qm", "x"], check=True, env=env)
            write(root, "scripts/new.py", "")
            write(root, "notes/café.md", "")
            write(root, "out/built.txt", "")
            # A tracked file deleted mid-change, as before a git rm.
            (root / "core" / "Gone.kt").unlink()
            top_level, known = skills_lint.load_tree(root)
        self.assertEqual(top_level, {".claude", ".gitignore", "core", "données"})
        self.assertEqual(known, {".gitignore", "core/A.kt", "données/B.kt", "scripts/new.py",
                                 "notes/café.md"},
                         "untracked files count, and ignored or deleted ones do not")


class FindingsTest(unittest.TestCase):
    def test_a_glob_is_not_walked_for_into_a_nested_worktree(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d) / "repo"
            fixture(root)
            # Another branch's worktree under an ignored wt/ holds no file the glob may be said
            # to match; a build's output under an ignored build/ does.
            write(root, ".gitignore", "wt/\nbuild/\n")
            write(root, "wt/x/.git", "gitdir: /elsewhere\n")
            write(root, "wt/x/src/main/B.kt", "x\n")
            write(root, "build/libs/a.jar", "x\n")
            skill = ".claude/skills/java-sdk-good/SKILL.md"
            write(root, skill, GOOD_SKILL + "`git ls-files '*/src/main/B.kt'`, "
                                            "`ls b*/libs/*.jar`.\n")
            subprocess.run(["git", "-C", str(root), "init", "-q"], check=True)
            subprocess.run(["git", "-C", str(root), "add", "-A"], check=True)
            n = GOOD_SKILL.count("\n") + 1
            self.assertEqual(skills_lint.findings(root), (1, [
                f"{skill}:{n}: */src/main/B.kt does not exist",
                f"{skill}:{n}: b*/libs/*.jar is ignored by git, so no clone holds it"]))

    def test_a_rule_cited_from_an_untracked_file_is_not_held(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d) / "repo"
            fixture(root)
            subprocess.run(["git", "-C", str(root), "init", "-q"], check=True)
            subprocess.run(["git", "-C", str(root), "add", "-A"], check=True)
            cited = ".claude/skills/java-sdk-good/references/r.md"
            # A local plan no clone holds, citing a rule a later change may add, and local
            # agent notes doing the same.
            write(root, "docs/plan.md", f"Per `{cited}#gone`.\n")
            write(root, ".claude/agents/plan.md", f"Per `{cited}#gone`.\n")
            self.assertEqual(skills_lint.findings(root), (1, []))
            subprocess.run(["git", "-C", str(root), "add", "docs/plan.md", ".claude/agents"],
                           check=True)
            self.assertEqual(skills_lint.findings(root),
                             (1, [f".claude/agents/plan.md:1: {cited} holds no rule gone",
                                  f"docs/plan.md:1: {cited} holds no rule gone"]))

    def test_a_submodule_path_is_held_once_checked_out(self):
        with tempfile.TemporaryDirectory() as d:
            env = git_env()
            guide = Path(d) / "guide"
            write(guide, "kotlin/README.md", "# Kotlin\n")
            for args in (["init", "-q"], ["add", "-A"], ["commit", "-qm", "x"]):
                subprocess.run(["git", "-C", str(guide), *args], check=True, env=env)
            root = Path(d) / "repo"
            fixture(root)
            skill = ".claude/skills/java-sdk-good/SKILL.md"
            write(root, skill, GOOD_SKILL + "Read `styleguide/kotlin/README.md`.\n")
            git = ["git", "-C", str(root)]
            subprocess.run(git + ["init", "-q"], check=True, env=env)
            # git refuses a local path as a submodule's URL unless the file protocol is allowed.
            subprocess.run(git + ["-c", "protocol.file.allow=always", "submodule", "add", "-q",
                                  str(guide), "styleguide"], check=True, env=env)
            subprocess.run(git + ["add", "-A"], check=True, env=env)
            self.assertEqual(skills_lint.submodules(root), {"styleguide"})
            self.assertEqual(skills_lint.findings(root), (1, []))
            # As in a clone that never ran git submodule update: the gitlink alone is left.
            subprocess.run(git + ["submodule", "deinit", "-q", "-f", "styleguide"], check=True,
                           env=env)
            n = GOOD_SKILL.count("\n") + 1
            self.assertEqual(skills_lint.findings(root), (1, [
                f"{skill}:{n}: styleguide is a submodule that is not checked out"]))


class MainTest(unittest.TestCase):
    def run_lint(self, cwd: Path) -> tuple[int, str]:
        out = io.StringIO()
        with contextlib.chdir(cwd), contextlib.redirect_stdout(out), \
                contextlib.redirect_stderr(out):
            return skills_lint.main([]), out.getvalue()

    def test_each_outcome_has_its_exit_status(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d) / "repo"
            fixture(root)
            subprocess.run(["git", "-C", str(root), "init", "-q"], check=True)
            subprocess.run(["git", "-C", str(root), "add", "-A"], check=True)
            code, out = self.run_lint(root)
            self.assertEqual((code, out), (0, "skills_lint: clean (1 skills)\n"))
            # Seen only in the skill files the lint lists from git, not by any rule check.
            skill = root / ".claude/skills/java-sdk-good/SKILL.md"
            skill.write_text(skill.read_text() + "Kept at /U" "sers/someone.\n")
            code, out = self.run_lint(root)
            self.assertEqual(code, 1, out)
            self.assertIn("names one machine or a memory link", out)
            outside = Path(d) / "outside"
            outside.mkdir()
            self.assertEqual(self.run_lint(outside)[0], 2, "a directory outside any repository")

    def test_a_tree_with_no_skill_is_no_pass(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            subprocess.run(["git", "-C", str(root), "init", "-q"], check=True)
            skills = root / ".claude/skills"
            for state in ("no skills directory", "an empty one", "one holding only a file"):
                with self.subTest(state=state):
                    code, out = self.run_lint(root)
                    self.assertEqual(code, 2, out)
                    self.assertIn("found no skill", out)
                    self.assertNotIn("clean", out)
                skills.mkdir(parents=True, exist_ok=True)
                if state == "an empty one":
                    (skills / "README.md").write_text("x\n")


class UnexpectedErrorTest(unittest.TestCase):
    def test_an_unexpected_error_exits_2_never_a_verdict(self):
        # Every command the script runs fails in a way no handler of its own expects.
        crash = ("import runpy, subprocess, sys\n"
                 "def broken(*args, **kwargs): raise ZeroDivisionError('planted')\n"
                 "subprocess.run = broken\n"
                 f"sys.argv = [{str(HERE / 'skills_lint.py')!r}]\n"
                 "runpy.run_path(sys.argv[0], run_name='__main__')\n")
        run = subprocess.run([sys.executable, "-c", crash], capture_output=True, text=True,
                             env={**os.environ, "PYTHONDONTWRITEBYTECODE": "1"})
        self.assertEqual(run.returncode, 2, run.stderr)
        self.assertIn("ZeroDivisionError: planted", run.stderr)


if __name__ == "__main__":
    unittest.main()
