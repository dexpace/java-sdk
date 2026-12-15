#!/usr/bin/env python3.14
# /// script
# requires-python = ">=3.14"
# ///
"""Hold the skills under .claude/skills to their frontmatter, their limits and the tree they
describe, and each rule the tracked CLAUDE.md, AGENTS.md and files under docs/ and the rest of
.claude/ cite to the rule it names.

Usage: python3.14 .claude/skills/java-sdk-curating-skills/scripts/skills_lint.py

Prints one "path:line: problem" per finding, the line left out for one about a whole file, then a
summary line. Exit 0 when clean, 1 on a finding, 2 when it cannot run or finds no skill to check.
Each rule in a reference is held to the format java-sdk-curating-skills gives. Scripts are
executable Python 3.14, declared in their first line and a PEP 723 script block, with the standard
library only and a test_<name>.py beside each. A path inside a submodule is held to its files once
it is checked out, and reported as not checked out before. A Kotlin name spelled `Name` in
`path/to/File.kt`, on one line or wrapped onto the next, is held to what that file declares. A glob
is held to the paths it matches, and a path whose first segment is no top-level entry, such as a
resource's META-INF/services/x, passes when a path in the tree ends with it. A span spelling a
requirement ID, such as `RETRY-7`, is held to the IDs docs/product-spec.md defines when the spec
defines any ID with its prefix, so `UTF-8` is none; with no spec, the first such span says it cannot
be checked. A SKILL.md body spells no $ before a digit, which the skill loader replaces with an
argument.

A command span is read as a shell reads it, with its quotes, escapes, separators and substitutions,
so the command word that governs each word is known: git reads a glob as a pathspec, and gh's -R
names a repository. Its limits: the span is split into words at whitespace before that, so a
placeholder holding spaces, as M=<its absolute path> before git filter-branch, is read as several
words, and absolute is taken for the command word; a command run through another, as xargs git or
env git, is read as that other's, which holds its globs as the shell's; and a word holding an inner
parenthesis, as 'a/*')$(ls, is never held as a path, though one at its edge is stripped: 'a/*') is
held as a/*.
"""

import argparse
import ast
import fnmatch
import glob
import itertools
import os
import re
import subprocess
import sys
import traceback
from collections.abc import Callable, Iterator
from pathlib import Path

MAX_BODY_WORDS = 500
MAX_REFERENCE_WORDS = 4000
MAX_RULE_WORDS = 150
# Every session loads every description, so the curating skill holds one to half the
# specification's 1,024 characters.
MAX_DESCRIPTION_CHARS = 500
PYTHON_TARGET = (3, 14)
PYTHON = ".".join(map(str, PYTHON_TARGET))
# The block each script declares its interpreter in (PEP 723), which `uv run` and `pipx run` read.
REQUIRES = f'# /// script\n# requires-python = ">={PYTHON}"\n# ///\n'
# The first line, through which `./script.py` runs under the interpreter the block declares.
SHEBANG = f"#!/usr/bin/env python{PYTHON}\n"
RULE_KEY = re.compile(r"^`([a-z0-9]+(?:-[a-z0-9]+)*)`$")
BULLET = re.compile(r"^- \*\*([A-Za-z]+)\.\*\* \S")
RULE_BULLETS = (["Rule", "Why"], ["Rule", "Why", "Probe"])
CITATION = re.compile(r"#[0-9]+")
# A rule is cited by the file that holds it: references/<file>.md#<key> within its skill, or with
# the path from the repository root from another. The key is read to the end of its word, so a
# typo such as an uppercase letter or punctuation is reported rather than cut short or skipped;
# rule_citations says where a key in a code span and one in prose end.
RULE_CITE = re.compile(
    r"((?:\.claude/skills/[a-z0-9-]+/)?references/[A-Za-z0-9_.-]+\.md)#([^`\s]+)")
# What ends a key in prose, where the punctuation after a citation belongs to its sentence.
PROSE_KEY_END = re.compile(r"[),;\]\"']")
# A quote or bracket opening a citation in a code span, beside the one closing it.
CLOSER = {"'": "'", '"': '"', "(": ")", "[": "]"}
# A bare code span of lowercase words joined by hyphens, which may be a rule key written alone.
BARE_KEY = re.compile(r"`([a-z0-9]+(?:-[a-z0-9]+)+)`")
# A rule key cited by #key alone, which names no file to hold it to: a span of a # and a key with a
# letter in it, so an issue's #N stays apart.
BARE_CITE = re.compile(r"#([a-z0-9]*[a-z][a-z0-9]*(?:-[a-z0-9]+)*)")
# The same in prose, where a word, a path or a link's text runs into the # of what it names.
PROSE_CITE = re.compile(r"(?<![\w/.\][(&#])#[a-z0-9]*[a-z][a-z0-9]*(?:-[a-z0-9]+)*(?![\w-])")

# Split so this file does not match itself.
MACHINE = re.compile(
    "/U" "sers/|/h" "ome/[a-z]|/p" "rivate/|~" "/|"
    r"\[" r"\[[a-z0-9-]+\]\]|\$HOME/\.cl" "aude|scratch" "pad"
)
SPAN = re.compile(r"`([^` ]+)`")
ANY_SPAN = re.compile(r"`[^`]*`")
PROSE_PATH = re.compile(r"[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.*-]+)+")
LINK_TARGET = re.compile(r"\]\([^)]*\)")
# A Kotlin name placed in a file: `Name` in `path/to/File.kt`.
NAME_IN_FILE = re.compile(r"`([A-Za-z_]\w*)` in `([^`\s]+\.kt)`")
# A string literal, raw or not, a character literal, or a comment: bare_code empties the first two,
# so that nothing inside one reads as code, and blanks the last.
LITERAL_OR_COMMENT = re.compile(
    r'""".*?"""|"(?:[^"\\\n]|\\.)*"|\'(?:[^\'\\\n]|\\.)*\'|//[^\n]*|/\*.*?\*/', re.S)
# A type parameter list, a bound in it nesting one more: <T>, <T : Comparable<T>>.
TYPE_PARAMETERS = r"<(?:[^<>]|<(?:[^<>]|<[^<>]*>)*>)*>"
# The keywords a Kotlin declaration opens with; a modifier before one (data, sealed, enum, fun
# before interface, companion, const) leaves the name after it where it was. The class of a class
# literal, Foo::class, opens none.
DECLARING = r"(?<!::)\b(?:fun|class|interface|object|val|var|typealias)\s+"
# What may stand between such a keyword and the name: a type parameter list, then a receiver of
# dotted segments, each with its own type arguments and a ? for a nullable one: <T> List<T>.name.
BEFORE_NAME = rf"(?:{TYPE_PARAMETERS}\s*)?(?:\w+(?:{TYPE_PARAMETERS})?\??\.)*"
# What ends the name: a word boundary that is no receiver's, so Foo in fun Foo.bar() is not taken
# for the name, nor List in fun <T> List<T>.top().
AFTER_NAME = rf"\b(?!(?:{TYPE_PARAMETERS})?\??\.)"
# An enum class, up to its name.
ENUM = re.compile(r"\benum\s+class\s+\w+")
# What may stand between an enum class's name and its primary constructor's parameters: any
# annotations, each with any arguments, and visibility, then the constructor keyword.
ENUM_CONSTRUCTOR = re.compile(
    r"\s*(?:@[\w.:]+(?:\s*\([^()]*\))?\s*)*(?:(?:public|protected|internal|private)\s+)?"
    r"(?:constructor\s*)?")
# A supertype: a dotted name with any type arguments, and any expression an interface is
# delegated to by.
SUPERTYPE = rf"[\w.]+(?:{TYPE_PARAMETERS})?(?:\s+by\s+[\w.]+(?:\([^()]*\))?)?"
# What may stand between an enum class's constructor, if any, and its body: its supertypes, then
# the brace opening the body. A word not after a colon or a comma starts another declaration.
ENUM_BODY = re.compile(rf"(?:\s*:\s*{SUPERTYPE}(?:\s*,\s*{SUPERTYPE})*)?\s*\{{")
# An entry's name: the first word of its item, after any annotation.
ENTRY = re.compile(r"\s*(?:@[\w.:]+\s*)*([A-Za-z_]\w*)")
# A requirement's ID, as docs/product-spec.md writes one: RETRY-7, XCUT-3, TRANSPORT-12.
REQUIREMENT_ID = r"[A-Z][A-Z0-9]*-[0-9]+"
REQUIREMENT = re.compile(REQUIREMENT_ID)
SPEC = "docs/product-spec.md"
# A bullet line of the spec, the only prose that defines a requirement, and the IDs it sets in
# bold, alone or joined by " / " in one span: - **RETRY-7** (**MUST**), - **SEAM-29** / **HTTP-2**,
# - **HTTP-36 / BODY-1**, - **XCUT-3 (MUST).**
BULLET_LINE = re.compile(r"^[ \t]*- \*\*.*$", re.M)
BOLD_IDS = re.compile(rf"\*\*({REQUIREMENT_ID}(?: / {REQUIREMENT_ID})*)(?![A-Za-z0-9])")
# A row of the spec's requirement index, which defines some IDs no bullet line holds:
# | RECOV-20 | MUST | ... |.
INDEX_ROW = re.compile(rf"^\| ({REQUIREMENT_ID}) \|", re.M)
SECTION = re.compile(r"(product-spec)(?:\.md)? ?§ ?([0-9]+(?:\.[0-9]+)*)")
# A § after the name of a document it can be in, a line break between them allowed: the product
# specification, whose sections SECTION holds to the tree, or an RFC. Any other names no document.
NAMED_SECTION = re.compile(r"(?:product-spec(?:\.md)?|RFC \d+)\s?§")
# A fenced block's opening or closing run, as CommonMark reads one: three or more backticks or
# tildes, indented by at most three spaces, then the info string.
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})(.*)$")
BACKTICKS = re.compile(r"`+")
# A placeholder the skill loader replaces with an argument's word in a SKILL.md body, so a
# command spelling awk's `$0` there reads the argument instead. References are read as files.
POSITIONAL = re.compile(r"\$[0-9]")
# A skill's name, as the Agent Skills specification gives it: 1 to MAX_NAME_CHARS lowercase
# letters and digits, joined by single hyphens.
NAME = re.compile(r"^[a-z0-9]+(?:-[a-z0-9]+)*$")
MAX_NAME_CHARS = 64
# The specification's frontmatter fields; any other key is a typo until a reason adds it here.
FIELDS = ("name", "description", "license", "compatibility", "metadata", "allowed-tools")
FRONT_KEY = re.compile(r"^([^\s#:][^:]*):(?: (.*))?$")
# A one-line quoted value, and the comment YAML lets follow it after a space: a double-quoted one
# closes at the first quote no backslash escapes, a single-quoted one at the first quote not
# doubled.
DOUBLE_QUOTED = re.compile(r'"((?:[^"\\]|\\.)*)"(?:[ \t]+#.*)?')
SINGLE_QUOTED = re.compile(r"'((?:[^']|'')*)'(?:[ \t]+#.*)?")
# What follows the colon of a suffix a path may carry: a line, a line and column, or a range.
LINE = r"[0-9]+(?::[0-9]+|-[0-9]+)?$"
LINE_SUFFIX = re.compile(":" + LINE)
# A code span holding a "/" names a repository path unless its form marks it as something else:
# a JSON pointer or device (/), a flag (-), a pattern (+, [, |, ^ or \), a shell variable's value
# ($), a placeholder (<spec>, {owner}), a formula or call (a parenthesis inside it, which no tracked
# path holds), or a colon before anything but a line suffix, as a URL, a refspec (main:refs/x) and a
# pathspec's magic (:/, :(top)) hold, which no path here does.
NOT_A_PATH = re.compile(r"^(?:/|-|\+|\$)|:(?!" + LINE + r")|[\[<>{}|^\\()]")
# A first segment that is a host name (dot-separated lowercase labels), as github.com and
# repo.maven.apache.org are, names a place on the web; no top-level directory in the tree holds an
# interior dot, and this rejects "..", ".claude" and uppercase file names such as CLAUDE.md.
WEB_HOST = re.compile(r"^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+$")
# The first segments of what a span names outside the tree. Any other first segment (bar a
# WEB_HOST) is held to the tree, so a misspelt or renamed directory is reported rather than
# passed.
ELSEWHERE = {
    ".git": "git's own files, which no listing holds and a worktree keeps elsewhere",
    "origin": "a remote's branch",
    "refs": "a git ref",
    "repos": "a GitHub REST API path",
}
# The flags with which gh takes a repository as OWNER/NAME in the word after them, which names no
# path. Written --repo=OWNER/NAME, it is one word a flag opens, which NOT_A_PATH passes.
REPO_FLAGS = {"-R", "--repo"}
# What ends one simple command of a span and starts the next, where no quote holds it.
SEPARATORS = ("&&", "||", "|&", "|", ";")
# An assignment a simple command may open with, before its command word: GH_REPO=x gh pr list.
ASSIGNMENT = re.compile(r"[A-Za-z_]\w*=")
# A shell keyword or reserved word that may stand before a command word: if git diff runs git.
KEYWORDS = {"!", "{", "if", "then", "elif", "else", "while", "until", "do", "time"}
# A glob's wildcards. A path holding one is held to the paths it matches, * and ? matching within
# one segment and ** across segments, bar a pathspec a span gives git, whose * matches across them;
# a [ marks a pattern NOT_A_PATH passes whole.
WILDCARD = re.compile(r"[*?]")
# A file named without its directory, such as `skills_lint.py`; an extension such as `.kt` is none.
BARE_FILE = re.compile(r"[A-Za-z0-9][\w.-]*\.(kt|kts|md|py|toml|yaml|yml|json|txt)")


def git(root: Path, *args: str) -> str:
    done = subprocess.run(["git", "-C", str(root), *args], check=True, capture_output=True,
                          text=True, errors="replace")
    return done.stdout


def listing(root: Path, *args: str) -> list[str]:
    """Return the paths git ls-files lists, each as it is on disk: without -z, git quotes and
    escapes a name holding a non-ASCII letter."""
    return [f for f in git(root, "ls-files", "-z", *args).split("\0") if f]


def load_tree(root: Path) -> tuple[set[str], set[str]]:
    """Return the first segment of every tracked path and the path of every file the tree holds:
    each one git lists, a checked-out submodule's included, untracked ones included and ignored
    ones not, that is on disk. git recurses into a submodule only for the files it tracks, so the
    untracked ones are listed apart."""
    tracked = listing(root, "--cached", "--recurse-submodules")
    top_level = {".claude"} | {f.split("/", 1)[0] for f in tracked}
    listed = tracked + listing(root, "--others", "--exclude-standard")
    return top_level, {f for f in listed if (root / f).is_file()}


def submodules(root: Path) -> set[str]:
    """Return the path of each submodule the index records: a gitlink, which git ls-files --stage
    lists with mode 160000."""
    staged = git(root, "ls-files", "--stage", "-z").split("\0")
    return {entry.split("\t", 1)[1] for entry in staged if entry.startswith("160000 ")}


def cites_rules(rel: str) -> bool:
    """Report whether rel, a path from the repository root, names a file outside the skills that
    is read for the rules it cites: CLAUDE.md, AGENTS.md, or one under docs/ or under .claude/ but
    not .claude/skills/."""
    return (rel in ("CLAUDE.md", "AGENTS.md") or rel.startswith("docs/")
            or rel.startswith(".claude/") and not rel.startswith(".claude/skills/"))


def path_word(word: str) -> str:
    """Return what a word of a code span spells, for the checks a one-word span and a command's
    words share. A double quote is no part of a path wherever it is written; a single quote, a
    shell's punctuation around the word and a $ ending it, as a pattern's anchor does, are none
    either. A variable keeps its $, which NOT_A_PATH reads: $PWD/core names no path in the tree."""
    word = word.replace('"', "").strip("'();,")
    return word if word.startswith("$") else word.rstrip("$")


def bare_code(source: str) -> str:
    """Return Kotlin source with each string and character literal emptied and each comment
    blanked, read as the compiler reads them: a // or /* inside a literal opens no comment, and
    a word or a bracket inside one is no code."""
    return LITERAL_OR_COMMENT.sub(lambda m: m[0][0] * 2 if m[0][0] in "\"'" else " ", source)


def enum_body(code: str, at: int) -> int | None:
    """Return where the body of the enum class whose name ends at index at opens, just after its
    brace, or None when it has none: its constructor and supertypes may stand before the body,
    and nothing else, so the body of a declaration after a bodiless enum is not taken for one."""
    at = ENUM_CONSTRUCTOR.match(code, at).end()
    if code.startswith("(", at):
        depth = 0
        for at in range(at, len(code)):
            depth += {"(": 1, ")": -1}.get(code[at], 0)
            if depth == 0:
                break
        at += 1
    body = ENUM_BODY.match(code, at)
    return body.end() if body else None


def enum_entries(code: str) -> set[str]:
    """Return the name of each entry the enum classes in code declare: the first word of each
    comma-separated item opening an enum's body, up to the ";" or "}" closing that list. Brackets
    are counted, so an entry's arguments or body hold no entry of their own."""
    names = set()
    for m in ENUM.finditer(code):
        if (start := enum_body(code, m.end())) is None:
            continue
        depth, item = 0, ""
        for c in code[start:]:
            if c in "([{":
                depth += 1
            elif c in ")]}" and depth:
                depth -= 1
            elif depth == 0 and c in ",;}":
                if entry := ENTRY.match(item):
                    names.add(entry[1])
                item = ""
                if c != ",":
                    break
            elif depth == 0:
                item += c
    return names


def declares(source: str, name: str) -> bool:
    """Report whether Kotlin source declares name: by fun, class, interface, object, val, var or
    typealias, after any type parameters and receiver, or as an enum entry. A comment declares
    nothing, and a call or an extension's receiver is no declaration, so a name a file only
    mentions, calls or extends does not pass."""
    code = bare_code(source)
    if re.search(DECLARING + BEFORE_NAME + re.escape(name) + AFTER_NAME, code):
        return True
    return name in enum_entries(code)


def requirements(spec: str) -> set[str]:
    """Return the ID of each requirement spec defines: one in bold on a bullet line, or one heading
    a row of its index. A bold ID in a prose paragraph is a cross-reference and defines none."""
    bold = {rid for line in BULLET_LINE.findall(spec) for ids in BOLD_IDS.findall(line)
            for rid in ids.split(" / ")}
    return bold | set(INDEX_ROW.findall(spec))


def defines_requirement(spec: str, rid: str) -> bool:
    """Report whether spec defines the requirement rid, as requirements reads a definition."""
    return rid in requirements(spec)


def starting_on(pattern: re.Pattern[str], line: str, following: str) -> Iterator[re.Match[str]]:
    """Return each match of pattern that starts on line, read on into following, the next line,
    as a Kotlin name placed in a file and a section citation wrap at their spaces. A match
    starting on following is that line's to report."""
    joined = line + " " + following.lstrip()
    return itertools.takewhile(lambda m: m.start() < len(line), pattern.finditer(joined))


def cites_alone(key: str) -> str:
    """Say that a span or prose cites a rule by its #key alone, naming no file to hold it to."""
    return f"cites {key} by its key alone: cite references/<file>.md{key}"


def rule_citations(line: str) -> Iterator[tuple[str, str]]:
    """Return each (path, key) rule citation on line. In a code span the key runs to a space or
    the span's end, short of a quote or bracket closing one just before the citation, so any other
    character there is the key's. In prose a closing bracket, a quote, a comma or a semicolon
    ends the key, and so does sentence punctuation after it."""
    spans = [m.span() for m in ANY_SPAN.finditer(line)]
    for m in RULE_CITE.finditer(line):
        path, key = m.groups()
        if any(start < m.start() < end for start, end in spans):
            if closer := CLOSER.get(line[m.start() - 1]):
                key = key.split(closer, 1)[0] or key
        else:
            key = PROSE_KEY_END.split(key, 1)[0].rstrip(".:!?") or key
        yield path, key


def command_words(words: list[str]) -> list[str]:
    """Return, for each word of a span's command line, the command word of the simple command it
    is in, or "" before that has one: the first word it reads that is no assignment and no keyword
    (KEYWORDS). A simple command starts the span, follows a separator (SEPARATORS, glued to its
    words or not), and follows the $(, <( or ( opening a substitution or a subshell, whose )
    returns to the command around it: ls $(git ls-files x) a/* runs ls on a/*. The line is read
    as the shell reads it: a backslash escapes the next character, nothing inside single quotes
    and only $( inside double quotes is more than text, and an assignment is read before the
    substitution in its value is opened: GH_TOKEN=$(cat t) gh runs gh."""
    frames = [["", ""]]  # each open command's command word and open quote, the innermost last
    found: list[str] = []
    # Text read since the last opener, closer or separator, and whether it starts a word, where a
    # command word stands: a word a quote runs on into does not.
    text, starts = "", True

    def settle() -> None:
        if starts and text and not frames[-1][0] and not (
                ASSIGNMENT.match(text) or text in KEYWORDS):
            frames[-1][0] = text

    for word in words:
        found.append(frames[-1][0])
        text, starts, i = "", not frames[-1][1], 0
        while i < len(word):
            quote, c, two = frames[-1][1], word[i], word[i:i + 2]
            separator = next((sep for sep in SEPARATORS if word.startswith(sep, i)), "")
            # Quoted, all is text bar the closing quote, and in double quotes a backslash or a $(.
            if (quote == "'" and c != "'") or (quote == '"' and c not in '"\\$'):
                text, i = text + c, i + 1
            elif c == "\\":
                text, i = text + word[i + 1:i + 2], i + 2
            elif c in "'\"":
                frames[-1][1], i = ("" if quote else c), i + 1
            elif two == "$(" or c == "(":
                settle()
                frames.append(["", ""])
                text, starts, i = "", True, i + (1 if c == "(" else 2)
            elif c == ")":
                settle()
                del frames[max(1, len(frames) - 1):]
                text, starts, i = "", False, i + 1
            elif separator:
                settle()
                frames[-1][0] = ""
                text, starts, i = "", True, i + len(separator)
            else:
                text, i = text + c, i + 1
        settle()
    return found


def matcher(rel: str, pathspec: bool) -> Callable[[str], re.Match[str] | None]:
    """Return what matches a path from the repository root against rel, a glob: as git matches a
    pathspec, * crossing a /, or as the shell does, * and ? within one segment and ** across."""
    pattern = (fnmatch.translate(rel) if pathspec
               else glob.translate(rel, recursive=True, include_hidden=True))
    return re.compile(pattern).match


def names_a_path(tok: str) -> bool:
    """Report whether a span's token names a repository path: it holds a "/", and neither its
    form nor its first segment marks it as something else."""
    if "/" not in tok or NOT_A_PATH.search(tok):
        return False
    if WEB_HOST.fullmatch(tok.split("/", 1)[0]):
        return False
    return tok.removeprefix("./").split("/", 1)[0] not in ELSEWHERE


def scalar(value: str) -> str | None:
    """Return what YAML reads from a one-line plain or quoted value, a comment after the quote
    allowed, or None for any other: a block scalar, which this lint does not read, or a quote that
    does not close on its line or has text after it, which YAML refuses."""
    if m := SINGLE_QUOTED.fullmatch(value):
        return m.group(1).replace("''", "'")
    if m := DOUBLE_QUOTED.fullmatch(value):
        return re.sub(r'\\(["\\])', r"\1", m.group(1))
    return None if value[:1] in ("'", '"', "|", ">") else value


def fenced(lines: list[str]) -> list[bool]:
    """Return, for each line, whether it opens, holds or closes a fenced code block. A run of three
    or more backticks or tildes, indented at most three spaces, opens one, bar a backtick run with a
    backtick after it; a bare run of the opening character, as long or longer, closes it."""
    fence, out = "", []
    for line in lines:
        run, info = m.groups() if (m := FENCE.match(line)) else ("", "")
        if not fence and run and not (run[0] == "`" and "`" in info):
            fence = run
            out.append(True)
        elif fence:
            if run[:1] == fence[0] and len(run) >= len(fence) and not info.strip():
                fence = ""
            out.append(True)
        else:
            out.append(False)
    return out


def unmatched_backtick_runs(line: str) -> int:
    """Return how many backtick runs on line no run of the same length closes later on it: a
    span opens on a run and closes on the next run as long, whatever shorter runs it holds."""
    runs, count, i = [m.group() for m in BACKTICKS.finditer(line)], 0, 0
    while i < len(runs):
        closer = next((j for j in range(i + 1, len(runs)) if runs[j] == runs[i]), None)
        if closer is None:
            count, i = count + 1, i + 1
        else:
            i = closer + 1
    return count


def rule_blocks(text: str) -> list[tuple[int, list[str]]]:
    """Return each rule a reference holds as the line number of its heading and its lines, from
    that "## " heading to the next. A heading inside a fenced block is the block's text."""
    lines = text.split("\n")
    starts = [i for i, (line, code) in enumerate(zip(lines, fenced(lines)))
              if line.startswith("## ") and not code]
    bounds = itertools.pairwise([*starts, len(lines)])
    return [(start + 1, lines[start:end]) for start, end in bounds]


def rule_bullets(block: list[str]) -> tuple[list[list[str]], list[int]]:
    """Return a rule's bullets as [name, text] with each continuation line joined to its text, and
    the index in block of each line that belongs to no bullet."""
    bullets: list[list[str]] = []
    stray = []
    for i, text in enumerate(block[2:], 2):
        m = BULLET.match(text)
        if m:
            bullets.append([m.group(1), text])
        elif text.startswith("  ") and bullets:
            bullets[-1][1] += " " + text.strip()
        elif text.strip():
            stray.append(i)
    return bullets, stray


class Linter:
    def __init__(self, root: Path, top_level: set[str], known: set[str], files: list[Path],
                 outside: list[Path], submodules: set[str]):
        self.root, self.top_level, self.files = root, top_level, files
        # The files outside the skills whose rule citations are held, as cites_rules picks them.
        self.outside = outside
        # The path of each submodule, whose files the tree holds only once it is checked out.
        self.submodules = submodules
        # The requirements the specification defines, which a span is held to when the spec
        # defines any with its prefix. With no spec, no span spelling an ID can be held, and the
        # first one says so.
        spec = root / SPEC
        self.has_spec, self.told_no_spec = spec.is_file(), False
        self.requirements = requirements(spec.read_text() if self.has_spec else "")
        self.prefixes = {rid.rsplit("-", 1)[0] for rid in self.requirements}
        # The tree a clone holds, as load_tree lists it, with each directory above a file: a path
        # on disk that git ignores, such as a local plan or a built binary, is in no clone.
        self.names = {f.rsplit("/", 1)[-1] for f in known}
        self.paths = set(known)
        for f in known:
            parts = f.split("/")
            self.paths.update("/".join(parts[:i]) for i in range(1, len(parts)))
        self.findings: list[str] = []
        self.keys: dict[str, str] = {}
        self.citations: list[tuple[Path, int, str]] = []

    def report(self, path: Path, line: int, message: str) -> None:
        where = path.relative_to(self.root).as_posix()
        self.findings.append(f"{where}:{line}: {message}" if line else f"{where}: {message}")

    def run(self) -> int:
        """Check every skill, then every file under the skills for what names one machine.
        Return how many skills were read."""
        skills = sorted(d for d in (self.root / ".claude" / "skills").iterdir() if d.is_dir())
        for d in skills:
            self.check_skill(d)
        for f, line, key in self.citations:
            if key in self.keys:
                self.report(f, line, f"cites rule {key} without the file that holds it")
        self.check_cited_from_outside()
        for f in self.files:
            for i, line in enumerate(f.read_text(errors="replace").split("\n"), 1):
                if MACHINE.search(line):
                    self.report(f, i, "names one machine or a memory link")
        return len(skills)

    def check_skill(self, d: Path) -> None:
        skill = d / "SKILL.md"
        if not skill.is_file():
            self.report(d, 0, "no SKILL.md")
            return
        text = skill.read_text()
        self.check_frontmatter(d.name, skill, text)
        refs = sorted((d / "references").glob("*.md"))
        for ref in refs:
            words = len(ref.read_text().split())
            if words > MAX_REFERENCE_WORDS:
                self.report(ref, 0, f"{words} words, over {MAX_REFERENCE_WORDS}")
            if f"references/{ref.name}" not in text:
                self.report(ref, 0, f"not named in {skill.relative_to(self.root).as_posix()}")
            self.check_rules(ref)
        for f in [skill, *refs]:
            self.check_split_spans(f)
            self.check_names(d, f)
        self.check_scripts(d, text)

    def check_frontmatter(self, name: str, skill: Path, text: str) -> None:
        if not NAME.match(name) or len(name) > MAX_NAME_CHARS:
            self.report(skill, 1, f"name {name!r} is not 1-{MAX_NAME_CHARS} lowercase letters "
                                  "and digits joined by single hyphens")
        lines = text.split("\n")
        if lines[0] != "---":
            self.report(skill, 1, "frontmatter must open with ---")
            return
        if "---" not in lines[1:]:
            self.report(skill, 1, "frontmatter never closes")
            return
        end = lines.index("---", 1)
        front = lines[1:end]
        self.check_front_keys(skill, front)
        values = {m.group(1): scalar((m.group(2) or "").strip())
                  for m in map(FRONT_KEY.match, front) if m}
        for key in ("name", "description"):
            if key in values and values[key] is None:
                self.report(skill, 1, f"{key} is not a one-line plain or quoted value; write it "
                                      "as one")
        if values.get("name", "") not in (name, None):
            self.report(skill, 1, f"frontmatter name must be {name!r}")
        desc = values.get("description", "")
        if desc is not None and not desc.startswith("Use when "):
            self.report(skill, 1, 'description must start "Use when"')
        if desc is not None and len(desc) > MAX_DESCRIPTION_CHARS:
            self.report(skill, 1, f"description is {len(desc)} characters, "
                                  f"over {MAX_DESCRIPTION_CHARS}")
        words = len("\n".join(lines[end + 1:]).split())
        if words > MAX_BODY_WORDS:
            self.report(skill, 0, f"body is {words} words, over {MAX_BODY_WORDS}")
        for i, line in enumerate(lines[end + 1:], end + 2):
            if POSITIONAL.search(line):
                self.report(skill, i, "a $ before a digit is replaced by the skill's arguments "
                                      "when it loads; spell an awk field $(N) and a shell "
                                      "parameter ${N}")

    def check_front_keys(self, skill: Path, front: list[str]) -> None:
        """Hold each frontmatter key to the specification's fields, once each, and each plain
        value to what a YAML parser reads: an unquoted ": " or trailing ":" does not parse, and
        " #" starts a comment that cuts the value there."""
        seen = set()
        for i, line in enumerate(front, 2):
            if not line.strip() or line.startswith((" ", "\t", "#")):
                continue  # a nested value, such as metadata's, or a comment
            m = FRONT_KEY.match(line)
            if not m:
                self.report(skill, i, "frontmatter line is no key: value")
                continue
            key, value = m.group(1), (m.group(2) or "").strip()
            if key not in FIELDS:
                self.report(skill, i, f"{key} is not a frontmatter field ({', '.join(FIELDS)})")
            if key in seen:
                self.report(skill, i, f"{key} is set twice, and YAML keeps only the last")
            seen.add(key)
            if value[:1] in ("'", '"', "|", ">"):
                continue  # quoted or a block scalar: YAML reads it whole
            if ": " in value or value.endswith(":"):
                self.report(skill, i, f"{key} holds an unquoted ':', which YAML refuses: quote it")
            if " #" in value:
                self.report(skill, i, f"{key} holds ' #', which YAML reads as a comment that cuts "
                                      "the value: quote it")

    def check_rules(self, ref: Path) -> None:
        """Hold each rule a reference holds, from its heading to the next, to the rule format."""
        for line, block in rule_blocks(ref.read_text()):
            self.check_rule(ref, line, block)

    def check_rule(self, ref: Path, line: int, block: list[str]) -> None:
        """Check one rule: its key is unique across the skills, its bullets are Rule, Why and an
        optional Probe, its Why cites a PR or issue, and it stays under the word cap."""
        key = RULE_KEY.match(block[1]) if len(block) > 1 else None
        if not key:
            self.report(ref, line, "a rule's heading must be followed by its `key`")
            return
        name = key.group(1)
        where = f"{ref.relative_to(self.root).as_posix()}:{line + 1}"
        if name in self.keys:
            self.report(ref, line + 1, f"key {name} is also used at {self.keys[name]}")
        self.keys.setdefault(name, where)
        bullets, stray = rule_bullets(block)
        for i in stray:
            self.report(ref, line + i, f"rule {name} has a line that is no bullet of it")
        names = [b[0] for b in bullets]
        if names not in RULE_BULLETS:
            self.report(ref, line, f"rule {name} has {', '.join(names) or 'no'} bullets, "
                                   "not Rule, Why and an optional Probe")
        why = next((b[1] for b in bullets if b[0] == "Why"), "")
        if why and not CITATION.search(why):
            self.report(ref, line, f"rule {name} cites no PR or issue in its Why")
        words = len(" ".join(block).split())
        if words > MAX_RULE_WORDS:
            self.report(ref, line, f"rule {name} is {words} words, over {MAX_RULE_WORDS}")

    def check_split_spans(self, f: Path) -> None:
        """Report a code span a line break splits, once, at its first line: the checks read one
        line at a time, so a split span escapes them, and later backticks on its line pair
        wrongly."""
        inside = False
        lines = f.read_text().split("\n")
        for i, (line, code) in enumerate(zip(lines, fenced(lines)), 1):
            if not code and unmatched_backtick_runs(line) % 2:
                if not inside:
                    self.report(f, i, "a code span breaks onto the next line")
                inside = not inside

    def check_names(self, d: Path, f: Path) -> None:
        """Hold every path, skill, Kotlin name, requirement, section and rule a file names to the
        tree, and record each bare span that may be a rule key, which run judges once every key is
        known. A link's target is left unread."""
        text = f.read_text()
        named = {m.end() - 1 for m in NAMED_SECTION.finditer(text)}
        for m in re.finditer("§", text):
            if m.start() not in named:
                line = text.count("\n", 0, m.start()) + 1
                self.report(f, line, "a § names no document: name it first, as in product-spec §N")
        lines = text.split("\n")
        # A SKILL.md's frontmatter is YAML, where `#` opens a comment, not prose.
        prose_from = lines.index("---", 1) + 1 if lines[0] == "---" and "---" in lines[1:] else 0
        for i, line in enumerate(lines, 1):
            for tok in SPAN.findall(line):
                self.check_span(d, f, i, tok)
            if not RULE_KEY.match(line):
                self.citations += [(f, i, k) for k in BARE_KEY.findall(line)]
            for path, key in rule_citations(line):
                held = d / path if path.startswith("references/") else self.root / path
                self.check_cite(f, i, path, held, key)
            for command in (s for s in ANY_SPAN.findall(line) if " " in s):
                words = command.strip("`").split()
                for j, (word, runs) in enumerate(zip(words, command_words(words))):
                    if j and words[j - 1] in REPO_FLAGS and runs == "gh":
                        continue  # gh's repository, where another command's -R is recursive
                    word = path_word(word)
                    if BARE_CITE.fullmatch(word):
                        self.report(f, i, cites_alone(word))
                    elif names_a_path(word) and (
                            why := self.missing(d, word, pathspec=runs == "git")):
                        self.report(f, i, why)
            # Prose joins words with a slash (I/O, kept/dropped), so a path there is held only
            # when its first segment is a tracked entry; one in a span is held whatever it starts
            # with. Prose leaves out the spans checked above and each link's target.
            prose = LINK_TARGET.sub("]", ANY_SPAN.sub("", line))
            for p in PROSE_PATH.findall(prose):
                p = p.rstrip(".,;:)")
                if self.first_is_tracked(p) and (why := self.missing(d, p)):
                    self.report(f, i, why)
            for key in PROSE_CITE.findall(prose) if i > prose_from else ():
                self.report(f, i, cites_alone(key))
            following = lines[i] if i < len(lines) else ""
            for m in starting_on(NAME_IN_FILE, line, following):
                name, path = m.groups()
                held = self.root / path
                if held.is_file() and not declares(held.read_text(errors="replace"), name):
                    self.report(f, i, f"`{name}` is not declared in {path}")
            for m in starting_on(SECTION, line, following):
                doc, num = m.groups()
                if not self.has(doc, r"^#{2,6} +" + re.escape(num) + r"([. ]|$)"):
                    self.report(f, i, f"docs/{doc}.md has no section {num}")

    def check_span(self, d: Path, f: Path, line: int, tok: str) -> None:
        shown, tok = tok, path_word(tok)
        if RULE_CITE.fullmatch(tok):
            return  # check_names holds a rule citation to its file, and reports it once
        if BARE_CITE.fullmatch(tok):
            self.report(f, line, cites_alone(tok))
            return
        if tok.startswith("java-sdk-") and "/" not in tok:
            if f".claude/skills/{tok}" not in self.paths:
                self.report(f, line, f"no skill named {tok}")
        elif BARE_FILE.fullmatch(tok):
            if tok not in self.names:
                self.report(f, line, f"no file named {tok}")
        elif REQUIREMENT.fullmatch(tok) and not self.has_spec:
            if not self.told_no_spec:
                self.told_no_spec = True
                self.report(f, line, f"requirement {tok} cannot be checked: {SPEC} does not exist")
        elif REQUIREMENT.fullmatch(tok) and tok.rsplit("-", 1)[0] in self.prefixes:
            if tok not in self.requirements:
                self.report(f, line, f"requirement {tok} is not defined in {SPEC}")
        elif names_a_path(tok) and (why := self.missing(d, tok, shown)):
            self.report(f, line, why)

    def first_is_tracked(self, p: str) -> bool:
        first = p.removeprefix("./").split("/", 1)[0]
        return first in self.top_level or first in ("references", "scripts")

    def missing(self, d: Path, p: str, shown: str = "", pathspec: bool = False) -> str | None:
        """Say why a path a skill names is not in the tree, or None when it is: relative to the
        skill for its own references/ and scripts/, then to the repository, which holds a scripts/
        of its own, giving the skill's reason when neither holds it, and to the repository
        otherwise. A path is held up to a #entry or a line suffix, and a glob to the paths it
        matches. One whose first segment is no top-level entry may be read below a module's root,
        as a resource's META-INF/services/x is, and passes when a path in the tree ends with it.
        The reason names shown, the path as a span wrote it, where p has been read out of that
        spelling, and a pathspec is a glob given to git."""
        rel = LINE_SUFFIX.sub("", p.removeprefix("./").split("#", 1)[0]).rstrip("/")
        if not rel:
            return None
        if rel.split("/", 1)[0] in ("references", "scripts"):
            own = os.path.normpath((d / rel).relative_to(self.root).as_posix())
            why = self.absent(shown or p, own)
            if why is None or self.absent(shown or p, os.path.normpath(rel)) is None:
                return None
            return why
        rel = os.path.normpath(rel)
        why = self.absent(shown or p, rel, pathspec)
        if why and not self.first_is_tracked(rel) and self.holds("**/" + rel, pathspec):
            return None
        return why

    def check_cite(self, f: Path, line: int, path: str, held: Path, key: str) -> None:
        """Report a citation of rule key by path, at line of f, unless held holds that rule."""
        why = self.absent(path, held.relative_to(self.root).as_posix())
        if why or f"\n`{key}`\n" not in "\n" + held.read_text():
            self.report(f, line, why or f"{path} holds no rule {key}")

    def check_cited_from_outside(self) -> None:
        """Hold each rule a file outside the skills cites by its full path, as CLAUDE.md does, to
        the rule its file holds: no other check reads those citations. Each file of outside is
        read bar a binary one, and one never naming a skill's path has its lines left unscanned,
        for speed alone."""
        for f in self.outside:
            data = f.read_bytes() if f.is_file() else b""
            if b"\0" in data or b".claude/skills/" not in data:
                continue
            for i, line in enumerate(data.decode(errors="replace").split("\n"), 1):
                for path, key in rule_citations(line):
                    if path.startswith(".claude/skills/"):
                        self.check_cite(f, i, path, self.root / path, key)

    def absent(self, shown: str, rel: str, pathspec: bool = False) -> str | None:
        """Say why rel, a path from the repository root, is not in the tree a clone holds, naming
        it as shown, or None when it is. Inside a submodule not checked out, the tree holds no file
        to say it of, so the reason names the submodule. A glob is said of when it matches no
        path in the tree, and is ignored when it matches one on disk, matched as in the tree."""
        if self.holds(rel, pathspec):
            return None
        for module in sorted(self.submodules):
            if (rel == module or rel.startswith(module + "/")) and module not in self.paths:
                return f"{module} is a submodule that is not checked out"
        if rel.split("/", 1)[0] != ".." and self.on_disk(rel, pathspec):
            return f"{shown} is ignored by git, so no clone holds it"
        return f"{shown} does not exist"

    def holds(self, rel: str, pathspec: bool = False) -> bool:
        """Report whether the tree holds rel, a path from the repository root, or, for a glob, a
        path it matches: as git matches a pathspec, * crossing a /, or as the shell does."""
        if not WILDCARD.search(rel):
            return rel in self.paths
        return any(map(matcher(rel, pathspec), self.paths))

    def on_disk(self, rel: str, pathspec: bool) -> bool:
        """Report whether a file or directory on disk, ignored or not, is rel or, for a glob, one
        it matches as holds matches the tree. A glob is walked for from the directory its segments
        before the first wildcard name, into what git ignores too, as a build's output, but not
        into .git or another repository below its start bar a submodule: a nested worktree holds
        another branch's files, which the tree may well lack. Each directory is matched itself."""
        if not WILDCARD.search(rel):
            return (self.root / rel).exists()
        match = matcher(rel, pathspec)
        start = rel[:WILDCARD.search(rel).start()].rpartition("/")[0]
        for top, dirs, files in os.walk(self.root / start):
            here = Path(top).relative_to(self.root).as_posix()
            within = "" if here == "." else here + "/"
            if any(match(within + name) for name in dirs + files):
                return True
            dirs[:] = [name for name in dirs if name != ".git" and (
                within + name in self.submodules or not (Path(top) / name / ".git").exists())]
        return False

    def has(self, doc: str, pattern: str) -> bool:
        path = self.root / "docs" / f"{doc}.md"
        return path.is_file() and re.search(pattern, path.read_text(), re.M) is not None

    def check_scripts(self, d: Path, text: str) -> None:
        """Hold each script to Python, and each one other than a test to check_tool."""
        scripts = d / "scripts"
        if not scripts.is_dir():
            return
        # A script may import any skill's script, as each test imports the script it tests.
        siblings = {p.stem for p in (self.root / ".claude" / "skills").glob("*/scripts/*.py")}
        for s in sorted(scripts.iterdir()):
            if s.name == "__pycache__":
                continue
            if s.suffix != ".py":
                self.report(s, 0, "scripts are Python files")
                continue
            if not s.name.startswith("test_"):
                self.check_tool(d, s, text)
            self.check_python(s, siblings)

    def check_tool(self, d: Path, s: Path, text: str) -> None:
        """Hold a script to a test beside it, its interpreter declared in its first line and its
        script block, an executable mode, and a mention in SKILL.md, where a reader finds it."""
        source = s.read_text()
        if not (s.parent / f"test_{s.name}").is_file():
            self.report(s, 0, f"has no test_{s.name} beside it")
        if REQUIRES not in source:
            self.report(s, 0, f'declares no `requires-python = ">={PYTHON}"` script block')
        if not source.startswith(SHEBANG):
            self.report(s, 0, f"has no `{SHEBANG.strip()}` first line")
        if not os.access(s, os.X_OK):
            self.report(s, 0, "is not executable")
        if f"scripts/{s.name}" not in text:
            skill = (d / "SKILL.md").relative_to(self.root).as_posix()
            self.report(s, 0, f"not named in {skill}")

    def check_python(self, s: Path, siblings: set[str]) -> None:
        try:
            tree = ast.parse(s.read_text(), str(s), feature_version=PYTHON_TARGET)
        except SyntaxError as e:
            self.report(s, e.lineno or 0, f"is not Python {PYTHON}: {e.msg}")
            return
        for node in ast.walk(tree):
            names = []
            if isinstance(node, ast.Import):
                names = [a.name for a in node.names]
            elif isinstance(node, ast.ImportFrom) and node.module and not node.level:
                names = [node.module]
            for n in names:
                top = n.split(".", 1)[0]
                if top in siblings or top in sys.stdlib_module_names:
                    continue
                self.report(s, node.lineno, f"imports {top}, outside the standard library")


def findings(root: Path) -> tuple[int, list[str]]:
    """Lint the skills of the repository at root; return how many skills there are and every
    finding. A tree with no skill is an error, since a pass over nothing would print clean."""
    skills = root / ".claude" / "skills"
    if not skills.is_dir() or not any(d.is_dir() for d in skills.iterdir()):
        raise RuntimeError(f"found no skill under {skills}, so nothing was checked")
    top_level, known = load_tree(root)
    files = [root / f for f in sorted(known) if f.startswith(".claude/skills/")]
    # Only what git tracks: a local plan under docs/, which no clone holds, cites rules no one
    # else can see.
    outside = [root / f for f in listing(root) if cites_rules(f)]
    lint = Linter(root, top_level, known, files, outside, submodules(root))
    return lint.run(), lint.findings


def main(argv: list[str] | None = None) -> int:
    # It takes no argument, so --help prints the usage and any other argument is refused, rather
    # than read as an option a clean result would then seem to have honoured.
    argparse.ArgumentParser(description=__doc__.split("\n\n")[0].replace("\n", " ")).parse_args(
        sys.argv[1:] if argv is None else argv)
    try:
        root = Path(git(Path.cwd(), "rev-parse", "--show-toplevel").strip())
    except subprocess.CalledProcessError as e:
        # git says why it found no work tree. An unpacked copy has none, and the tree is what git
        # lists, so the hint says how to make one there; other causes keep git's own words.
        said = next((line.strip() for line in e.stderr.splitlines() if line.strip()),
                    f"git rev-parse exited {e.returncode}")
        print(f"skills_lint: {said}; in a copy git archive unpacked, run git init and git add -A "
              "first", file=sys.stderr)
        return 2
    except OSError as e:  # no git on PATH, or a working directory since removed
        print(f"skills_lint: {e}", file=sys.stderr)
        return 2
    try:
        n, found = findings(root)
    except (subprocess.CalledProcessError, RuntimeError, OSError) as e:
        print(f"skills_lint: {e}", file=sys.stderr)
        return 2
    for finding in found:
        print(finding)
    if found:
        print(f"skills_lint: {len(found)} finding(s)")
        return 1
    print(f"skills_lint: clean ({n} skills)")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception:  # a crash is no verdict: exit 2, never a code that means one
        traceback.print_exc()
        sys.exit(2)
