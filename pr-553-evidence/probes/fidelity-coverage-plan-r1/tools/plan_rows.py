import re, sys, collections
sys.path.insert(0, sys.argv[0].rsplit('/',1)[0])
from parse_ids import expand
plan = open(sys.argv[1]).read().splitlines()
verd = {}
for line in open(sys.argv[2]):
    i, v, d = line.rstrip('\n').split('\t')[:3]; verd[i] = (v, d)
for line in open(sys.argv[3]):
    i, v, s = line.rstrip('\n').split('\t')[:3]; verd[i] = ('new', s)
need = {i for i,(v,_) in verd.items() if v != 'keep'}
# §3.4 table
t34 = collections.defaultdict(list)
in34 = False
for l in plan:
    if l.startswith('### 3.4'): in34 = True; continue
    if in34 and l.startswith('### S1'): break
    if in34:
        m = re.match(r'\| (S\d+) \| (.*) \|$', l)
        if m:
            for i in expand(m.group(2)): t34[i].append(m.group(1))
# commit tables: find slice headings and table rows; spec rows column by header name
slice_ = None; header = None; commits = collections.defaultdict(list)
for l in plan:
    m = re.match(r'### (S\d+)', l)
    if m: slice_ = m.group(1); header = None; continue
    if l.startswith('## 4.'): slice_ = None
    if not slice_ or not l.startswith('|'): continue
    cells = [c.strip() for c in l.strip().strip('|').split(' | ')]
    if 'Spec rows' in cells: header = cells; continue
    if header is None or set(l) <= set('|- '): continue
    if len(cells) != len(header): 
        print('WARN cell count', slice_, len(cells), len(header), l[:80]); continue
    if cells[0] in ('Fact',): continue
    spec = cells[header.index('Spec rows')]
    key = cells[0]
    # per-commit qualifiers like "A1: ...; A2: ..." or "D1–D3: ... D4: ..."
    parts = re.split(r'(?:(?<=^)|(?<=\. ))((?:[A-Z]\d(?:–[A-Z]\d)?)): ', spec)
    if len(parts) > 1:
        it = iter(parts[1:])
        for c, t in zip(it, it):
            for i in expand(t): commits[i].append(f'{slice_}/{c}')
    else:
        for i in expand(spec): commits[i].append(f'{slice_}/{key}')
missing34 = sorted(need - set(t34)); extra34 = sorted(set(t34) - need)
dup34 = {i: s for i, s in t34.items() if len(s) > 1}
print('need', len(need), '§3.4 ids', len(t34))
print('missing from §3.4:', missing34); print('in §3.4 but keep/unknown:', [(i, verd.get(i, ('?',))[0]) for i in extra34]); print('dup in §3.4:', dup34)
missc = sorted(need - set(commits)); extrac = sorted(set(commits) - need)
dupc = {i: s for i, s in commits.items() if len(s) > 1}
print('commit ids', len(commits))
print('missing from commits:', missc); print('in commits but keep/unknown:', [(i, verd.get(i,('?',))[0]) for i in extrac]); print('dup in commits:', dupc)
mism = [(i, t34[i], commits[i]) for i in need & set(t34) & set(commits) if {c.split('/')[0] for c in commits[i]} != set(t34[i])]
print('slice mismatch §3.4 vs commit:', sorted(mism))
import json
json.dump({'t34': t34, 'commits': commits}, open(sys.argv[4], 'w'))
