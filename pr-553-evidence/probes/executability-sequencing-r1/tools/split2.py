import re, sys
plan = open(sys.argv[1]).read()
def expand(s):
    out=[]; prefix=None
    for tok in re.split(r";\s*|,\s*|\.\s+", s):
        tok=tok.strip().rstrip(".")
        tok=re.sub(r"^(?:[A-Z]\d+(?:–[A-Z]\d+)?:\s*)","",tok)
        tok=re.sub(r"^(new|deleted|moved)\s+","",tok)
        tok=re.sub(r"\s*\(.*$","",tok)
        m=re.match(r"([A-Z]+)-(\d+)(?:…(\d+))?$",tok)
        if m:
            prefix=m.group(1); a=int(m.group(2)); b=m.group(3)
            out+= [f"{prefix}-{i}" for i in range(a,int(b)+1)] if b else [f"{prefix}-{a}"]; continue
        m=re.match(r"(\d+)(?:…(\d+))?$",tok)
        if m and prefix:
            a=int(m.group(1)); b=m.group(2)
            out+= [f"{prefix}-{i}" for i in range(a,int(b)+1)] if b else [f"{prefix}-{a}"]
    return set(out)
table = plan.split("| Slice | Rows |",1)[1].split("\n\n",1)[0]
slices={}
for line in table.strip().split("\n"):
    m=re.match(r"\| (S\d+) \| (.*) \|$", line)
    if m: slices[m.group(1)]=expand(m.group(2))
for s,want in slices.items():
    sec = plan.split(f"### {s} — ",1)[1].split("\n### ",1)[0]
    got=set(); idx=None
    for line in sec.split("\n"):
        if line.startswith("| ") and "Spec rows" in line:
            idx=[c.strip() for c in line.split("|")[1:-1]].index("Spec rows"); continue
        if idx is not None and line.startswith("| ") and not line.startswith("|---"):
            cells=[c.strip() for c in line.replace("\\|","¦").split("|")[1:-1]]
            if len(cells)>idx: got|=expand(cells[idx])
        if not line.startswith("|"): pass
    print(s, "no commit:", sorted(want-got)[:20], "| extra:", sorted(got-want)[:20])
