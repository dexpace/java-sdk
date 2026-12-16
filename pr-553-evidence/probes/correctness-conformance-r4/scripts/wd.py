import re,sys
txt=open(sys.argv[1]).read().splitlines()
for ln in txt:
    if ln.startswith('@@'):
        print(ln[:90]); continue
    if ln.startswith(('diff','index','---','+++')): continue
    # find change markers
    spans=[m.span() for m in re.finditer(r'\[-.*?-\]|\{\+.*?\+\}', ln)]
    if not spans: continue
    # merge spans with context
    out=[]; 
    ctx=120
    segs=[]
    for s,e in spans:
        a=max(0,s-ctx); b=min(len(ln),e+ctx)
        if segs and a<=segs[-1][1]: segs[-1][1]=max(segs[-1][1],b)
        else: segs.append([a,b])
    print('  ' + ' ... '.join(ln[a:b] for a,b in segs))
