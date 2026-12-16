import re
D=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read().split('\n')
L=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md').read().split('\n')
# SD paragraphs: split text by occurrences of **SD-n —
text='\n'.join(D)
starts=[(m.start(),int(m.group(1))) for m in re.finditer(r'\*\*SD-(\d+) — ',text)]
sd={}
for i,(s,n) in enumerate(starts):
    e=starts[i+1][0] if i+1<len(starts) else len(text)
    # stop at next heading
    h=re.search(r'\n#{2,4} ',text[s:e])
    if h: e=s+h.start()
    sd[n]=text[s:e]
# sections
secs={}
cur=None;buf=[]
for l in D:
    m=re.match(r'^(#{2,4}) (?:Appendix )?([A-Z0-9][0-9.]*)[ .]',l)
    if m:
        if cur: secs[cur]='\n'.join(buf)
        cur=m.group(2).rstrip('.');buf=[]
    buf.append(l)
secs[cur]='\n'.join(buf)
def expand(col):
    out=set()
    for a,b in re.findall(r'SD-(\d+)[–…]SD-(\d+)',col):
        out|=set(range(int(a),int(b)+1))
    out|=set(int(x) for x in re.findall(r'SD-(\d+)',col))
    return out
miss=[]
for l in L:
    m=re.match(r'^\| #(\d+) \| (.*?) \| (.*?) \| (.*?) \| (.*?) \| (.*?) \| (.*?) \|$',l)
    if not m: continue
    n=m.group(1); col=m.group(5)
    sds=expand(col)
    ss=re.findall(r'§([0-9A-Z][0-9.]*[0-9])',col)
    pat=re.compile(r'#'+n+r'(?![0-9])')
    found=[x for x in sds if x in sd and pat.search(sd[x])]
    fs=[x for x in ss if x in secs and pat.search(secs[x])]
    bad=[x for x in sds if x not in sd]+[x for x in ss if x not in secs]
    if bad: print('UNRESOLVED',n,bad)
    if (sds or ss) and not found and not fs:
        miss.append((n,m.group(3),col))
for x in miss: print('NOMENTION #%s | %s | %s'%x)
