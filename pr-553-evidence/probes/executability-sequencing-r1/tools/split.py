import re, sys
plan = open(sys.argv[1]).read()
exec(open(sys.argv[2]).read().split("plan_ids=collections.Counter()")[0].split("def expand")[0])  # no-op
def expand(s):
    out=[]; prefix=None
    for tok in re.split(r";\s*|,\s*|\.\s+", s):
        tok=tok.strip().rstrip(".")
        tok=re.sub(r"^(?:[A-Z]\d+:\s*)","",tok)
        tok=re.sub(r"^(new|deleted|moved)\s+","",tok)
        m=re.match(r"([A-Z]+)-(\d+)(?:…(\d+))?$",tok)
        if m:
            prefix=m.group(1); a=int(m.group(2)); b=m.group(3)
            out+= [f"{prefix}-{i}" for i in range(a,int(b)+1)] if b else [f"{prefix}-{a}"]; continue
        m=re.match(r"(\d+)(?:…(\d+))?$",tok)
        if m and prefix:
            a=int(m.group(1)); b=m.group(2)
            out+= [f"{prefix}-{i}" for i in range(a,int(b)+1)] if b else [f"{prefix}-{a}"]
    return set(out)
slice_row = re.search(r"^\| S(\d+) \| (AUTH-1…9.*?) \|$", plan, re.M)
want = expand(slice_row.group(2))
s6 = plan.split("### S6 — Built-ins",1)[1].split("### S7",1)[0]
got=set()
for line in s6.split("\n"):
    if line.startswith("| ") and ("part/s6" in line or re.match(r"\| J\d", line)):
        cells=[c.strip() for c in line.split("|")[1:-1]]
        cell = cells[-1] if "part/s6" in line else cells[4]
        got |= expand(cell)
print("in S6 row, no commit:", sorted(want-got)); print("in a commit, not S6 row:", sorted(got-want))
