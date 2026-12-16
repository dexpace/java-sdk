import re
D=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read()
L=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md').read()
starts=[(m.start(),int(m.group(1))) for m in re.finditer(r'\*\*SD-(\d+) — ',D)]
sd={}
for i,(s,n) in enumerate(starts):
    e=starts[i+1][0] if i+1<len(starts) else len(D)
    h=re.search(r'\n#{2,4} ',D[s:e]); 
    if h: e=s+h.start()
    sd[n]=D[s:e]
blk=L[L.index('```text'):]
for l in blk.split('\n'):
    m=re.match(r'^Closes #(\d+) — (.*)$',l)
    if not m: continue
    n=m.group(1); note=m.group(2)
    for x in re.findall(r'SD-(\d+)',note):
        terms=re.findall(r'`([^`]+)`',note)
        ok=[t for t in terms if t.split('(')[0] in sd[int(x)]]
        print(n,'SD-'+x,'terms',terms,'found',ok, '' if ok or not terms else '<<<')
    for t in re.findall(r'deleted: `([^`]+)`',note):
        print(n,'deleted',t,'in design:',t.split('.')[-1] in D)
