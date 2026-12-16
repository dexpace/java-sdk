import re, sys, collections
rules = [l.split(' | ') for l in open(sys.argv[1]) if l.startswith('| ') and not l.startswith('| Rule')]
def norm(s): return re.sub(r'\s+', ' ', s.replace('`','').replace('"','').replace('“','').replace('”','')).strip().lower()
lines = open(sys.argv[2]).read().splitlines()
units = []  # (key, text)
slice_ = None; sec = None
for l in lines:
    m = re.match(r'## (\d+)\.', l)
    if m: sec = '§'+m.group(1); slice_ = None
    m = re.match(r'### (S\d+)', l)
    if m: slice_ = m.group(1)
    elif re.match(r'### \d', l): sec = '§'+l.split()[1]
    key = slice_ or sec
    if slice_ and l.startswith('| '):
        c0 = l.split(' | ')[0].strip('| ')
        if re.match(r'^(\d+|[A-Z]\d+)$', c0): key = f'{slice_}/{c0}'
        else:
            cs = re.findall(r'\b([A-Z]\d)\s+`', l)
            if cs: key = f'{slice_}/' + '+'.join(cs)
    units.append((key, norm(l)))
for r in rules:
    rule = r[0].strip('| ').strip(); test = r[2].strip(' |\n') if len(r) > 2 else ''
    k = norm(rule); kb = norm(re.sub(r'\s*\(.*$', '', rule))
    hits = list(dict.fromkeys(key for key, t in units if (k in t or (len(kb) > 12 and kb in t))))
    print(f'{rule}\t{",".join(hits) or "MISSING"}\t{test[:120]}')
