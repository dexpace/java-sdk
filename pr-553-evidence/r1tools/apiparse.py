"""Parse a binary-compatibility-validator .api dump into per-class records.

Usage: python3 apiparse.py <file.api> [mode]
mode = pkg      -> per-package: types, members (public+protected)
mode = classes  -> one line per class: name, members
"""
import re
import sys
from collections import defaultdict

path = sys.argv[1]
mode = sys.argv[2] if len(sys.argv) > 2 else "pkg"
classes = []
cur = None
with open(path) as f:
    for line in f:
        if re.match(r"^(public|protected)\b", line):
            m = re.search(r"\b(org/[\w/$]+)", line)
            name = m.group(1)
            cur = {"name": name, "decl": line.strip(), "members": []}
            classes.append(cur)
        elif re.match(r"^\s+(public|protected)\b", line):
            cur["members"].append(line.strip())

if mode == "pkg":
    agg = defaultdict(lambda: [0, 0])
    for c in classes:
        pkg = c["name"].rsplit("/", 1)[0].replace("/", ".")
        agg[pkg][0] += 1
        agg[pkg][1] += len(c["members"])
    for k in sorted(agg):
        print(f"{k}\t{agg[k][0]}\t{agg[k][1]}")
elif mode == "classes":
    for c in classes:
        print(f"{c['name'].replace('/', '.')}\t{len(c['members'])}\t{c['decl']}")
