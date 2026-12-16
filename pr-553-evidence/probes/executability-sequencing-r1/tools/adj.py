import re, sys
spec = open(sys.argv[1]).read().split("\n")
def expand(s):
    out = []
    for tok in re.split(r";\s*|,\s*", s):
        tok = tok.strip()
        m = re.match(r"([A-Z]+)-(\d+)(?:…(\d+))?$", tok)
        if m:
            p, a, b = m.group(1), int(m.group(2)), m.group(3)
            prev = p
            out += [f"{p}-{i}" for i in range(a, int(b)+1)] if b else [f"{p}-{a}"]
            continue
        m = re.match(r"(\d+)(?:…(\d+))?$", tok)
        if m and out:
            p = out[-1].rsplit("-",1)[0]
            a, b = int(m.group(1)), m.group(2)
            out += [f"{p}-{i}" for i in range(a, int(b)+1)] if b else [f"{p}-{a}"]
    return out
owners = {}
for arg in sys.argv[2:]:
    name, ids = arg.split("=", 1)
    for i in expand(ids):
        owners.setdefault(i, set()).add(name)
lines = {}
for n, l in enumerate(spec, 1):
    for i in set(re.findall(r"\b([A-Z]+-\d+)\b", l)):
        if i in owners and (l.startswith("- **") or l.startswith("| ") or l.startswith("- [ ]")):
            # only the defining bullet, index row, or checklist item
            if l.startswith("- **") and not re.match(r"- \*\*" + re.escape(i) + r"\b", l): continue
            if l.startswith("| ") and not l.startswith(f"| {i} |"): continue
            lines.setdefault(n, set()).update(owners[i])
hits = set()
for n, o in sorted(lines.items()):
    if len(o) > 1: hits.add((n, n, tuple(sorted(o))))
    for m in (n+1,):
        if m in lines and lines[m] != o and not (lines[m] <= o and o <= lines[m]):
            if (lines[m] | o) != o or (lines[m] | o) != lines[m]:
                hits.add((n, m, tuple(sorted(o | lines[m]))))
for h in sorted(hits): print(h, "|", spec[h[0]-1][:70], "||", spec[h[1]-1][:70] if h[1]!=h[0] else "")
