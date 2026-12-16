import re, sys, collections
plan = open(sys.argv[1]).read(); led = open(sys.argv[2]).read()
sec = plan.split("| Slice | Rows |",1)[1].split("\n\n",1)[0]
def expand(s):
    out=[]; prefix=None
    for tok in re.split(r";\s*|,\s*", s):
        tok=tok.strip()
        tok=re.sub(r"^(new|deleted|moved)\s+","",tok)
        m=re.match(r"([A-Z]+)-(\d+)(?:…(\d+))?$",tok)
        if m:
            prefix=m.group(1); a=int(m.group(2)); b=m.group(3)
            out+= [f"{prefix}-{i}" for i in range(a,int(b)+1)] if b else [f"{prefix}-{a}"]; continue
        m=re.match(r"(\d+)(?:…(\d+))?$",tok)
        if m and prefix:
            a=int(m.group(1)); b=m.group(2)
            out+= [f"{prefix}-{i}" for i in range(a,int(b)+1)] if b else [f"{prefix}-{a}"]; continue
        if tok: print("UNPARSED", repr(tok))
    return out
plan_ids=collections.Counter(); where={}
for line in sec.strip().split("\n"):
    if not line.startswith("| S"): continue
    sl, rows = line.split("|")[1].strip(), line.split("|")[2]
    for i in expand(rows): plan_ids[i]+=1; where.setdefault(i,[]).append(sl)
verd = dict(re.findall(r"^\| ([A-Z]+-\d+) \| (keep|amend|delete|move) \|", led, re.M))
new = set(re.findall(r"^\| ([A-Z]+-\d+) \| \d+\.\d+ \| \*\*", led, re.M))
want = {i for i,v in verd.items() if v!="keep"} | new
got=set(plan_ids)
print("plan ids", len(got), "dups", [ (i,where[i]) for i,c in plan_ids.items() if c>1][:10])
print("missing from plan", sorted(want-got)[:40], len(want-got))
print("extra in plan", sorted(got-want)[:40], len(got-want))
print("keep rows placed", sorted(i for i in got if verd.get(i)=="keep"))
c=collections.Counter(verd[i] if i in verd else "new" for i in want); print(c)
