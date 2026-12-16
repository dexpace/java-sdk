import re, sys, collections
plan = open(sys.argv[1]).read().splitlines()
where = collections.defaultdict(set)
sec = 'header'; slice_ = None
for l in plan:
    m = re.match(r'^## (\d+)\.', l)
    if m: sec = '§' + m.group(1); slice_ = None
    m = re.match(r'^### (S\d+)', l)
    if m: slice_ = m.group(1); continue
    m = re.match(r'^### (\d+\.\d+)', l)
    if m: sec = '§' + m.group(1); slice_ = None
    key = slice_ or sec
    if slice_ and l.startswith('**Goal'): key = slice_ + ':goal'
    # expand #a–#b ranges
    for a, b in re.findall(r'#(\d+)[–-]#(\d+)', l):
        for n in range(int(a), int(b) + 1): where[n].add(key)
    for n in re.findall(r'#(\d+)\b', l): where[int(n)].add(key)
rows = [l.rstrip('\n').split('\t') for l in open(sys.argv[2])]
missing = []
for n, tok, sec_, raw in rows:
    if tok in ('Closes', 'Comment', 'Not planned'):
        w = sorted(where.get(int(n), []))
        slicew = [x for x in w if x.startswith('S') or x == '§3.5' or x == '§6']
        print(f'{n}\t{tok}\t{",".join(w)}')
        if not slicew: missing.append((n, tok, sec_))
print('UNMAPPED', len(missing), missing, file=sys.stderr)
