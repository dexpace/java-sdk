import sys, textwrap, re
p=sys.argv[1]; targets=[int(x) for x in sys.argv[2:]]
lines=open(p,encoding='utf-8').read().split('\n')
# compute code-block mask
inb=False; mask=[]
for l in lines:
    if l.startswith('```'): mask.append(True); inb=not inb; continue
    mask.append(inb)
done=set()
for t in sorted(targets, reverse=True):
    i=t-1
    if mask[i] or lines[i].startswith('|'): print('skip',t); continue
    # paragraph bounds
    a=i
    while a>0 and lines[a-1].strip() and not lines[a-1].startswith('|') and not mask[a-1] and not re.match(r'^(\d+\.|-) ', lines[a]) : a-=1
    b=i
    while b+1<len(lines) and lines[b+1].strip() and not lines[b+1].startswith('|') and not mask[b+1] and not re.match(r'^(\d+\.|-) ', lines[b+1]): b+=1
    first=lines[a]
    m=re.match(r'^((\d+\.|-) )', first)
    if m:
        ind=' '*len(m.group(1)); init=m.group(1); text=' '.join([first[len(init):].strip()]+[l.strip() for l in lines[a+1:b+1]])
        new=textwrap.fill(text,width=120,initial_indent=init,subsequent_indent=ind,break_long_words=False,break_on_hyphens=False).split('\n')
    else:
        text=' '.join(l.strip() for l in lines[a:b+1])
        new=textwrap.fill(text,width=120,break_long_words=False,break_on_hyphens=False).split('\n')
    lines[a:b+1]=new
    print('rewrapped',t,'->',a+1,b+1)
open(p,'w',encoding='utf-8').write('\n'.join(lines))
