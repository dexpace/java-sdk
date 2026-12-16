import re, sys
lines = open(sys.argv[1], encoding='utf-8').read().split('\n')
sec = None
defs = {}
ID = r'[A-Z]+-[0-9]+'
pat = re.compile(r'\*\*(' + ID + r'(?:(?!\(\*\*|\((?:MUST|SHOULD|MAY))[^()\n])*?)\s*(?:\(restated[^)]*\)\s*)?\((?:\*\*)?(MUST|SHOULD|MAY)')
for l in lines:
    if l.startswith('## Appendix'):
        break
    m = re.match(r'^(#{2,3}) (\d+(?:\.\d+)?)\.? ', l)
    if m:
        sec = m.group(2); continue
    for g, lvl in pat.findall(l):
        ids = re.findall(r'\b' + ID + r'\b', g)
        rng = re.search(r'(' + ID + r')\*\*[–-]\*\*(' + ID + r')', g)
        if rng:
            a, b = rng.groups(); p = a.split('-')[0]
            ids = [f'{p}-{n}' for n in range(int(a.split('-')[1]), int(b.split('-')[1]) + 1)]
        for x in ids:
            if x.split('-')[0] in ('ISO','RFC','SHA','UTF'): continue
            defs.setdefault(x, sec)
for k in sorted(defs, key=lambda s: (s.split('-')[0], int(s.split('-')[1]))):
    print(k, defs[k])
