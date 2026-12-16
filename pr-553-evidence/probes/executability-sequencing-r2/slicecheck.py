import re, sys, collections
plan=open(sys.argv[1],encoding='utf-8').read()
def expand(s):
    out=[]; prefix=None
    for tok in re.split(r";\s*|,\s*|\.\s+", s):
        tok=tok.strip().rstrip(".")
        tok=re.sub(r"^(?:[A-Z]\d+:\s*)","",tok)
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
    return out
table = plan.split("| Slice | Rows |",1)[1].split("\n\n",1)[0]
rows={}
for line in table.strip().split("\n"):
    m=re.match(r"\| (S\d+) \| (.*) \|$", line)
    if m: rows[m.group(1)]=set(expand(m.group(2)))
for s in rows:
    sec = plan.split(f"### {s} — ",1)[1].split("\n### ",1)[0]
    got=[]; idx=None
    for line in sec.split("\n"):
        if line.startswith("| ") and "Spec rows" in line:
            idx=[c.strip() for c in line.split("|")[1:-1]].index("Spec rows"); continue
        if idx is not None and line.startswith("| ") and not line.startswith("|---"):
            cells=[c.strip() for c in line.replace("\\|","¦").split("|")[1:-1]]
            if len(cells)>idx: got+=expand(cells[idx])
    c=collections.Counter(got)
    print(s, "missing:", sorted(rows[s]-set(got)), "extra:", sorted(set(got)-rows[s]), "dups:", [k for k,v in c.items() if v>1])
