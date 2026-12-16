import re, sys, collections
lines = open(sys.argv[1]).read().splitlines()
def sds(l):
    out = []
    for m in re.finditer(r'SD-(\d+)(?:\s*(?:–|…)\s*SD-(\d+))?', l):
        a = int(m.group(1)); b = int(m.group(2)) if m.group(2) else a
        out += range(a, b+1)
    return out
where = collections.defaultdict(list)
sec = None; slice_ = None
for l in lines:
    m = re.match(r'## (\d+)\.', l)
    if m: sec = '§'+m.group(1); slice_ = None
    m = re.match(r'### (S\d+)', l)
    if m: slice_ = m.group(1)
    m = re.match(r'### (\d+\.\d+)', l)
    if m: sec = '§'+m.group(1)
    if slice_:
        key = slice_
        if l.startswith('| '):
            c0 = l.split(' | ')[0].strip('| ').strip()
            if re.match(r'^(\d+|[A-Z]\d+)$', c0): key = f'{slice_}/{c0}'
            elif c0.startswith(('Redirect','Retry','Auth','Logging','Small','Paginators','SSE','Adapters','Consumers')):
                cs = re.findall(r'\b([A-Z]\d)\s+`', l)
                key = f'{slice_}/' + '+'.join(cs) if cs else f'{slice_}/{c0}'
        else:
            key = slice_ + '(prose)'
    else:
        key = sec or 'header'
    for n in sds(l): where[n].append(key)
for n in range(1, 108):
    v = list(dict.fromkeys(where.get(n, [])))
    print(f'SD-{n}\t' + ', '.join(v))
