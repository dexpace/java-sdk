import re, sys, collections
plan=open(sys.argv[1],encoding='utf-8').read()
led=open(sys.argv[2],encoding='utf-8').read()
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
tab={}
for line in table.strip().split("\n"):
    m=re.match(r"\| (S\d+) \| (.*) \|$", line)
    if m: tab[m.group(1)]=expand(m.group(2))
allt=collections.Counter(x for v in tab.values() for x in v)
# ledger: section 2 verdict rows and section 3 new rows
s2=led.split("## 2. Verdicts",1)[1].split("## 3. New requirements",1)[0]
s3=led.split("## 3. New requirements",1)[1].split("## 4. Contradictions",1)[0]
verd={}
for line in s2.split("\n"):
    m=re.match(r"\| ([A-Z]+-\d+) \| (keep|amend|delete|move)\b",line)
    if m: verd[m.group(1)]=m.group(2)
new=set()
for line in s3.split("\n"):
    m=re.match(r"\| ([A-Z]+-\d+) \| ",line)
    if m: new.add(m.group(1))
nonkeep={k for k,v in verd.items() if v!='keep'}|new
c=collections.Counter(verd.values())
print("verdicts",dict(c),"new",len(new),"nonkeep+new",len(nonkeep))
print("table ids",len(allt),"dups",[k for k,v in allt.items() if v>1])
print("missing from table",sorted(nonkeep-set(allt)))
print("extra in table",sorted(set(allt)-nonkeep))
# per-slice body check
for s in tab:
    sec = plan.split(f"### {s} — ",1)[1].split("\n### ",1)[0]
    got=[]; idx=None
    for line in sec.split("\n"):
        if line.startswith("| ") and "Spec rows" in line:
            idx=[c.strip() for c in line.split("|")[1:-1]].index("Spec rows"); continue
        if idx is not None and line.startswith("| ") and not line.startswith("|---"):
            cells=[c.strip() for c in line.replace("\\|","¦").split("|")[1:-1]]
            if len(cells)>idx: got+=expand(cells[idx])
    cc=collections.Counter(got)
    print(s, "missing:", sorted(set(tab[s])-set(got)), "extra:", sorted(set(got)-set(tab[s])), "dups:", [k for k,v in cc.items() if v>1])
