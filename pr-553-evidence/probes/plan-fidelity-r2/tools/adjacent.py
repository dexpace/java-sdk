import re, json, sys
m = json.load(open('map.json'))['commits']
moves = dict(l.split() for l in open(sys.argv[1]) if l.strip()) if len(sys.argv) > 1 else {}
def part(c):
    c = c.replace('S6/Retry (`part/s6-retry`)','S6/T1').replace('S6/Redirect (`part/s6-redirect`)','S6/R1')
    p = {'S6/R1':'Redirect','S6/T1':'Retry','S6/A1':'Auth','S6/A2':'Auth','S6/L1':'Logging','S6/L2':'Logging','S6/F1':'Small','S6/F2':'Small'}
    return p.get(c)
own = {}
for i, c in m.items():
    c = moves.get(i, c[0]); own[i] = part(c)
lines = open('spec-a204323.md').read().splitlines()
prev = None
for n, l in enumerate(lines, 1):
    ids = re.findall(r'^- \*\*([A-Z]+-\d+)\b|^\| ([A-Z]+-\d+) \|', l)
    ids = [a or b for a, b in ids]
    if not ids: prev = None; continue
    cur = [own.get(i) for i in ids]
    if prev:
        for a in prev[1]:
            for b in zip(ids, cur):
                if a[1] and b[1] and a[1] != b[1]:
                    print(f'{prev[0]}-{n}: {a[0]} ({a[1]}) next to {b[0]} ({b[1]})')
    prev = (n, list(zip(ids, cur)))
