import re, sys, collections
L = open(sys.argv[1]).read().splitlines()
hdr = None; sec = None; out = []
for l in L:
    m = re.match(r'^(#{2,3}) (.*)', l)
    if m: sec = m.group(2); hdr = None; continue
    if not l.startswith('|'): hdr = None if not l.strip() == '' else hdr; continue
    cells = [c.strip() for c in l.strip().strip('|').split(' | ')]
    if cells and cells[0] == '#': hdr = cells; continue
    if hdr is None or set(l) <= set('|- '): continue
    mm = re.match(r'^#(\d+)$', cells[0])
    if not mm: continue
    col = next((k for k, h in enumerate(hdr) if 'close' in h.lower()), None)
    tok = cells[col] if col is not None and col < len(cells) else '?'
    out.append((int(mm.group(1)), tok, sec))
c = collections.Counter()
for n, tok, sec in out:
    t = re.findall(r'\*\*(Closes|Comment|Not planned|Referenced|Untouched|Closed already)\*\*', tok)
    k = '/'.join(t) if t else tok[:30]
    c[k] += 1
    print(f'{n}\t{k}\t{sec}\t{tok[:150]}')
print(c, file=sys.stderr)
