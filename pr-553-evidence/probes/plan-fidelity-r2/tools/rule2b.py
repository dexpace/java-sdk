import re, json, collections
m = json.load(open('map.json')); t34 = m['t34']; com = m['commits']
sdslice = {}
for line in open('sdmap.tsv'):
    sd, w = line.rstrip('\n').split('\t')
    n = int(sd[3:])
    sl = sorted({int(x.split('/')[0][1:]) for x in w.split(', ') if re.match(r'^S\d+/', x)})
    sdslice[n] = sl
rows = {}
for l in open('ledger-now.tsv'):
    f = l.rstrip('\n').split('\t'); rows[f[0]] = (f[1], f[2])
out = []
for i, (v, d) in rows.items():
    if v in ('keep', 'delete'): continue
    sds = [int(x) for x in re.findall(r'SD-(\d+)', d)]
    for a, b in re.findall(r'SD-(\d+)\s*(?:–|…)\s*SD-(\d+)', d): sds += range(int(a), int(b)+1)
    impl = {n: (min(sdslice.get(n) or [0])) for n in sds}
    latest = max(impl.values()) if impl else 0
    plan = int(t34[i][0][1:])
    if latest != plan:
        out.append((i, v, 'S%d' % latest, t34[i][0], ','.join(com[i]), ' '.join(f'SD-{n}:S{s}' for n, s in impl.items())))
for o in sorted(out, key=lambda o: (o[3], o[0])): print('\t'.join(o))
print(len(out))
