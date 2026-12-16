import re,sys
S=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md').read().split('\n')
conf={3,6,31,47,52,58,60,69,80,82,98}
sec=None
for i,l in enumerate(S,1):
    if l.startswith('## '): sec=l
    m=re.match(r'^\| ([A-Z]+-[0-9]+) \| (keep|amend|delete|move) \| ([^|]*) \|',l)
    if m:
        sds=set(int(x) for x in re.findall(r'SD-(\d+)',l))
        hit=sds&conf
        waits=set(int(x) for x in re.findall(r'[Ww]aits on SD-(\d+)',l))
        if hit or waits:
            print(i,m.group(1),m.group(2),'cites',sorted(hit),'waits',sorted(waits),'| col3:',m.group(3)[:80])
        continue
    m=re.match(r'^\| ([A-Z]+-[0-9]+) \| ([0-9]+\.[0-9]+) \| (.*) \| ([^|]*) \|$',l)
    if m:
        sds=set(int(x) for x in re.findall(r'SD-(\d+)',l))
        hit=sds&conf
        waits=set(int(x) for x in re.findall(r'[Ww]aits on SD-(\d+)',l))
        if hit or waits:
            print(i,m.group(1),'NEW','cites',sorted(hit),'waits',sorted(waits),'| design col:',m.group(4)[:100])
