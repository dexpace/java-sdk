import re,sys
p=sys.argv[1]
lines=open(p).read().split('\n')
out=[]; i=0; incode=False
def is_special(l):
    return l.strip()=='' or l.startswith('|') or re.match(r'^#{1,6} ',l) or l.startswith('```') or l.startswith('---')
def wrap(text, width=120, fp='', cp=''):
    words=[w for w in text.split(' ') if w]
    res=[]; cur=fp
    for w in words:
        cand = cur + (' ' if cur.strip() else '') + w
        if len(cand) > width and cur.strip():
            res.append(cur); cur = cp + w
        else: cur = cand
    res.append(cur); return res
while i < len(lines):
    l=lines[i]
    if l.startswith('```'):
        incode = not incode; out.append(l); i+=1; continue
    if incode or is_special(l):
        out.append(l); i+=1; continue
    j=i; para=[]
    while j < len(lines) and not is_special(lines[j]) and not lines[j].startswith('```'):
        if j>i and re.match(r'^(\d+\.|-) ', lines[j]): break
        para.append(lines[j]); j+=1
    if any(len(x)>120 for x in para):
        m=re.match(r'^((\d+\.|-) )', para[0]); fp=m.group(1) if m else ''
        text=' '.join(x.strip() for x in para)
        if fp: text=text[len(fp):]
        out.extend(wrap(text,120,fp,' '*len(fp)))
    else: out.extend(para)
    i=j
open(p,'w').write('\n'.join(out))
incode=False; n=0
for k,l in enumerate(out,1):
    if l.startswith('```'): incode=not incode; continue
    if len(l)>120 and not l.startswith('|') and not incode: n+=1; print(k,len(l))
print('remaining',n,'lines',len(out))
