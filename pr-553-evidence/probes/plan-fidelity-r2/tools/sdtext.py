import re, sys, json
def sds(text):
    start = text.index('## 4. Decisions'); end = text.index('## 5. Target architecture')
    body = text[start:end]
    pos = sorted((int(m.group(1)), m.start()) for m in re.finditer(r'\*\*SD-(\d+) —', body))
    pos.sort(key=lambda x: x[1])
    out = {}
    for k, (n, p) in enumerate(pos):
        q = pos[k+1][1] if k+1 < len(pos) else len(body)
        out[n] = body[p:q]
    return out
if __name__ == '__main__':
    a = sds(open(sys.argv[1]).read()); b = sds(open(sys.argv[2]).read())
    for n in sorted(set(a)|set(b)):
        if a.get(n) != b.get(n): print('SD-%d changed' % n, len(a.get(n,'')), '->', len(b.get(n,'')))
