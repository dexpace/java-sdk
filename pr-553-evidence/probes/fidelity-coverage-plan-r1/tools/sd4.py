import json, collections
m = json.load(open('map.json'))
t34 = m['t34']; com = m['commits']
sec = dict(l.rstrip('\n').split('\t') for l in open('idsec.tsv'))
for l in open('new.tsv'):
    i, _, s = l.rstrip('\n').split('\t')[:3]; sec[i] = s
def top(s): return int(s.split('.')[0])
def sd4(i):
    s = sec.get(i) or ("8" if i.startswith("RECOV") else None)
    if s is None: return "nosec"
    sec[i] = s; t = top(s)
    if i == 'SEAM-29': return 'S2'
    if t in (3, 7, 8): return 'S4'
    if t == 17: return 'S5'
    if t in (9, 10, 11, 15): return 'S6'
    if t in (12, 13, 18): return 'S8'
    if t == 16: return 'S9'
    if t in (19, 20): return 'S10'
    return 'none(§%s)' % s
bad = collections.defaultdict(list)
for i, sl in t34.items():
    want = sd4(i)
    if want == 'nosec': print('nosec', i); continue
    if sl[0] != want: bad[(sec[i].split('.')[0], want, sl[0])].append(i)
for k in sorted(bad, key=lambda k: (int(k[0]), k[2])): print('§%s SD-4=%s plan=%s: %s' % (k[0], k[1], k[2], ', '.join(bad[k])))
print(sum(len(v) for v in bad.values()), 'of', len(t34))
