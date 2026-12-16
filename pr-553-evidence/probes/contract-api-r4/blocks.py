import sys,re
def blocks(path):
    out=[];cur=None;lang=None;start=0;heading=''
    for i,l in enumerate(open(path),1):
        if l.startswith('#') and cur is None: heading=l.strip()
        m=re.match(r'^(\s*)```(\w*)',l)
        if m:
            if cur is None: cur=[];lang=m.group(2);start=i
            else:
                out.append((heading,start,lang,''.join(cur)));cur=None
            continue
        if cur is not None: cur.append(l)
    return out
a=blocks(sys.argv[1]); b=blocks(sys.argv[2])
sa={x[3] for x in a}
for h,s,lang,t in b:
    if lang in ('kotlin','java','') and t not in sa and lang!='':
        print(f"CHANGED/NEW block at line {s} [{lang}] under {h}")
    elif lang=='' and t not in sa:
        print(f"changed plain block at {s} under {h}")
