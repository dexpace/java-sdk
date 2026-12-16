import re,sys
d=open('docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read().split('\n')
out=[]
# paragraphs starting with **Tests or containing *Test:*
para=[];start=0
def flush():
    if para:
        t='\n'.join(para)
        if re.search(r'\*\*Tests?[.:]\*\*|\*Test:\*',t): out.append((start,t))
for i,l in enumerate(d,1):
    if l.strip()=='' :
        flush(); para=[]; start=i+1
    else:
        if not para: start=i
        para.append(l)
flush()
# also section 10 whole
s=[i for i,l in enumerate(d) if l.startswith('## 10.')][0]
e=[i for i,l in enumerate(d) if l.startswith('## 11.')][0]
with open(sys.argv[1],'w') as f:
    for st,t in out: f.write(f'@@{st}\n{t}\n\n')
    f.write('@@SEC10\n'+'\n'.join(d[s:e]))
