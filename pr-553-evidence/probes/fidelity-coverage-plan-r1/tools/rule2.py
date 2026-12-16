import re, json, collections
S = '/tmp/claude-0/s/270675820248/scratchpad/probes/fidelity-coverage-plan-r1/'
m = json.load(open(S+'map.json')); t34 = m['t34']
# SD -> slice per SD-1 table + plan commit placement (implementation slice)
sdslice = {}
for line in open(S+'sdmap.tsv'):
    sd, w = line.rstrip('\n').split('\t') if '\t' in line else (line.strip(), '')
    n = int(sd[3:])
    sl = sorted({int(x.split('/')[0][1:]) for x in w.split(', ') if re.match(r'^S\d+/', x)})
    sdslice[n] = sl
rows = {}
for l in open(S+'verdicts.tsv'):
    i, v, d = l.rstrip('\n').split('\t'); rows[i] = (v, d)
for l in open(S+'newdesign.tsv'):
    i, s, d = l.rstrip('\n').split('\t'); rows[i] = ('new', d)
order = {'S%d' % k: k for k in range(1, 11)}
out = []
for i, (v, d) in rows.items():
    if v == 'keep' or v == 'delete': continue
    sds = [int(x) for x in re.findall(r'SD-(\d+)', d)]
    # expand SD-a–SD-b
    for a, b in re.findall(r'SD-(\d+)–SD-(\d+)', d): sds += range(int(a), int(b)+1)
    impl = [min(sdslice.get(n) or [0]) for n in sds]
    latest = max(impl) if impl else 0
    plan = order[t34[i][0]]
    if latest != plan: out.append((i, v, 'S%d' % latest, t34[i][0], d[:80]))
for o in sorted(out): print('\t'.join(o))
print(len(out))
