"""Raw vs code lines for files listed on stdin.

Code line = non-blank line that is not inside a /* */ block and does not start with //.
Usage: ... | python3 loc.py <repo-root>
"""
import os
import sys

root = sys.argv[1]
raw = code = 0
for rel in sys.stdin.read().split():
    inblock = False
    for line in open(os.path.join(root, rel), encoding="utf-8"):
        raw += 1
        s = line.strip()
        if inblock:
            if "*/" in s:
                inblock = False
            continue
        if not s or s.startswith("//"):
            continue
        if s.startswith("/*"):
            if "*/" not in s:
                inblock = True
            continue
        code += 1
print(f"raw={raw} code={code}")
