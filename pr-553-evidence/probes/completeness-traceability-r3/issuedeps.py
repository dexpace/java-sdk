import re
L=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md').read().split('\n')
conf={3,6,31,47,52,58,60,69,80,82,98}
def expand(col):
    out=set()
    for a,b in re.findall(r'SD-(\d+)[–…]SD-(\d+)',col):
        out|=set(range(int(a),int(b)+1))
    out|=set(int(x) for x in re.findall(r'SD-(\d+)',col))
    return out
for i,l in enumerate(L,1):
    m=re.match(r'^\| #(\d+) \| (.*?) \| (.*?) \| (.*?) \| (.*?) \| (.*?) \| (.*?) \|$',l)
    if not m: continue
    sds=expand(l)&conf
    if not sds: continue
    mark='confirm' in l or 'refused' in l or re.search(r'if SD-\d+',l)
    print(i,'#'+m.group(1),m.group(3),m.group(4)[:30],sorted(sds),'MARKED' if mark else '-')
