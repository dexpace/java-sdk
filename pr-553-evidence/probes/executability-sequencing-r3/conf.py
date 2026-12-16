import re, sys
plan=open(sys.argv[1],encoding='utf-8').read()
led=open(sys.argv[2],encoding='utf-8').read()
slice_=sys.argv[3]
exec(open('rows.py').read().split("table = plan")[0].split("led=open")[1].split("\n",1)[1])
rowtext={}
for line in led.split("\n"):
    m=re.match(r"\| ([A-Z]+-\d+) \| ",line)
    if m: rowtext.setdefault(m.group(1),line)
sec = plan.split(f"### {slice_} — ",1)[1].split("\n### ",1)[0]
idx=None
for line in sec.split("\n"):
    if line.startswith("| ") and "Spec rows" in line:
        idx=[c.strip() for c in line.split("|")[1:-1]].index("Spec rows"); continue
    if idx is not None and line.startswith("| ") and not line.startswith("|---"):
        cells=[c.strip() for c in line.replace("\\|","¦").split("|")[1:-1]]
        if len(cells)>idx:
            print("=== commit", cells[0][:40])
            for rid in expand(cells[idx]):
                t=rowtext.get(rid,"??")
                m=re.search(r"\*Conformance[:\*]*\s*(.*?)(\||$)",t)
                print(" ",rid,":",(m.group(1)[:600] if m else t[:300]))
