"""List top-level (column-0) declarations of every sdk-core main Kotlin file.

Usage: python3 decls.py <repo-root>
Prints: relpath \t package \t visibility \t kind \t name
"""
import os
import re
import sys

root = sys.argv[1]
base = os.path.join(root, "sdk-core/src/main/kotlin")
decl = re.compile(
    r"^(?:@\w+(?:\([^)]*\))?\s+)*"
    r"(?P<vis>public|internal|private)?\s*"
    r"(?P<mods>(?:(?:abstract|open|final|sealed|data|value|enum|annotation|inline|operator|infix|const|fun)\s+)*)"
    r"(?P<kind>class|interface|object|fun|val|var|typealias)\s+"
    r"(?:<[^>]*>\s*)?"
    r"(?:(?P<recv>[\w.<>?, *]+)\.)?(?P<name>`?\w+`?)"
)
for dp, _, fs in os.walk(base):
    for f in sorted(fs):
        if not f.endswith(".kt"):
            continue
        p = os.path.join(dp, f)
        rel = os.path.relpath(p, root)
        pkg = ""
        with open(p) as fh:
            for line in fh:
                if line.startswith("package "):
                    pkg = line.split()[1].strip()
                    continue
                m = decl.match(line)
                if m and not line.startswith(" "):
                    kind = (m.group("mods") or "").strip()
                    kind = (kind + " " + m.group("kind")).strip()
                    vis = m.group("vis") or "public(default)"
                    print(f"{rel}\t{pkg}\t{vis}\t{kind}\t{m.group('name')}")
