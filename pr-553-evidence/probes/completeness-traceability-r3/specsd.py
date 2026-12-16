import re
D=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read()
S=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md').read().split('\n')
starts=[(m.start(),int(m.group(1))) for m in re.finditer(r'\*\*SD-(\d+) — ',D)]
sd={}
for i,(s,n) in enumerate(starts):
    e=starts[i+1][0] if i+1<len(starts) else len(D)
    h=re.search(r'\n#{2,4} ',D[s:e])
    if h: e=s+h.start()
    sd[n]=D[s:e]
def expand(col):
    out=set()
    for a,b in re.findall(r'SD-(\d+)[–…]SD-(\d+)',col):
        out|=set(range(int(a),int(b)+1))
    out|=set(int(x) for x in re.findall(r'SD-(\d+)',col))
    return out
tot=0;none=[]
for i,l in enumerate(S,1):
    m=re.match(r'^\| ([A-Z]+-[0-9]+) \| (keep|amend|delete|move) \| ([^|]*) \|',l)
    if m:
        rid=m.group(1); col=m.group(3)
    else:
        m=re.match(r'^\| ([A-Z]+-[0-9]+) \| ([0-9]+\.[0-9]+) \| .* \| ([^|]*) \|$',l)
        if not m: continue
        rid=m.group(1); col=m.group(3)
    tot+=1
    sds=expand(col)
    if not sds: none.append((i,rid,col)); continue
    pat=re.compile(re.escape(rid)+r'(?![0-9])')
    if not any(pat.search(sd[x]) for x in sds if x in sd):
        pass
print('rows',tot,'rows citing no SD:',len(none))
for x in none[:400]: print(x)
