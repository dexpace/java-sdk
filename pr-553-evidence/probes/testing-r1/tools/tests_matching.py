import re, sys
pat = re.compile(sys.argv[1])
for path in sys.argv[2:]:
    src = open(path).read().split('\n')
    # find test annotations
    idx = [i for i, l in enumerate(src) if re.match(r'\s*@(Test|ParameterizedTest)\b', l)]
    hits = []
    for k, i in enumerate(idx):
        end = idx[k+1] if k+1 < len(idx) else len(src)
        body = '\n'.join(src[i:end])
        m = re.search(r'fun\s+`([^`]+)`|fun\s+([A-Za-z0-9_]+)\s*\(', body)
        name = (m.group(1) or m.group(2)) if m else '?'
        if pat.search(body):
            hits.append(name)
    print(f'== {path}: {len(hits)} of {len(idx)}')
    for h in hits: print('   ', h)
