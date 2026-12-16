import json, re, sys, collections
m = json.load(open('map.json'))['commits']
moves = dict(l.split() for l in open(sys.argv[1]) if l.strip()) if len(sys.argv) > 1 else {}
kind = {}
for l in open('ledger-now.tsv'):
    f = l.rstrip('\n').split('\t'); kind[f[0]] = f[1]
def fmt(ids):
    by = collections.OrderedDict()
    for i in sorted(ids, key=lambda x: (x.split('-')[0], int(x.split('-')[1]))):
        p, n = i.split('-'); by.setdefault(p, []).append(int(n))
    out = []
    for p, ns in by.items():
        parts = []; k = 0
        while k < len(ns):
            j = k
            while j + 1 < len(ns) and ns[j+1] == ns[j] + 1: j += 1
            if j - k >= 2: parts.append(f'{ns[k]}…{ns[j]}')
            else: parts += [str(x) for x in ns[k:j+1]]
            k = j + 1
        out.append(f'{p}-' + ', '.join(parts))
    return '; '.join(out)
sl = collections.defaultdict(lambda: collections.defaultdict(list))
for i, c in m.items():
    if i not in kind: continue
    c = moves.get(i, c[0]); s = c.split('/')[0]
    sl[s][kind[i]].append(i)
for s in sorted(sl, key=lambda x: int(x[1:])):
    d = sl[s]; segs = []
    if d['amend']: segs.append(fmt(d['amend']))
    if d['move']: segs.append('moved ' + fmt(d['move']))
    if d['new']: segs.append('new ' + fmt(d['new']))
    if d['delete']: segs.append('deleted ' + fmt(d['delete']))
    print(f'| {s} | ' + '; '.join(segs) + ' |')
