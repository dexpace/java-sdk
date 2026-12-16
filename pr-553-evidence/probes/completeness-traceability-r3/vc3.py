import re,sys
S=open('/home/user/java-sdk/docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md').read()
import re as _r
raw=open('/home/user/java-sdk/docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read()
D=[p.replace('\n',' ') for p in _r.split(r'\n\s*\n',raw)]
verd=dict(re.findall(r'^\| ([A-Z]+-\d+) \| (keep|amend|delete|move) \|',S,re.M))
new=dict(re.findall(r'^\| ([A-Z]+-\d+) \| (\d+\.\d+) \|',S,re.M))
tok=re.compile(r'(?P<rng>\b([A-Z]+)-(\d+)\s*(?:…|–)\s*(?:[A-Z]+-)?(\d+)\b)|(?P<slash>\b([A-Z]+)-(\d+(?:/\d+)+)\b)|(?P<id>\b([A-Z]+)-(\d+)\b)|(?P<cont>(?:,| and) -(\d+)\b)|(?P<cmp>\bkept, amended or deleted\b|\bkept or amended\b|\bamended or deleted\b|\bkept in substance\b)|(?P<kw>\bamended\b|\bdeleted\b|\bkept\b|\bmoved\b|\bretire[sd]?\b)|(?P<sep>[;:().|]|\bwith\b|\bthen\b|\bso\b|\bwhich\b|\bwhose\b|\bwhere\b|\bby\b)')
pre=set("SEAM HTTP IO BODY CTX PIPE RECOV RETRY REDIR AUTH PAGE SSE SERDE OBS CFG TRANSPORT ASYNC XCUT NFR PLUG CALL TRUST EVT".split())
for ln,l in enumerate(D,1):
    pend=[]; lastp=None
    for m in tok.finditer(l):
        if m.group('rng'):
            p=m.group(2); 
            if p in pre: pend+= [f"{p}-{i}" for i in range(int(m.group(3)),int(m.group(4))+1)]; lastp=p
        elif m.group('slash'):
            p=m.group(6)
            if p in pre: pend+= [f"{p}-{n}" for n in m.group(7).split('/')]; lastp=p
        elif m.group('id'):
            p=m.group(9)
            if p in pre: pend.append(f"{p}-{m.group(10)}"); lastp=p
        elif m.group('cont'):
            if lastp: pend.append(f"{lastp}-{m.group(12)}")
        elif m.group('sep') or m.group('cmp'):
            pend=[]
        elif m.group('kw'):
            k=m.group('kw')
            want={'amended':('amend','move'),'deleted':('delete',),'retire':('delete',),'retires':('delete',),'retired':('delete',),'kept':('keep',),'moved':('move',)}[k]
            for i in pend:
                v=verd.get(i)
                if i in new: continue
                if v is None: print(ln,i,'says',k,'NO ROW'); continue
                if v not in want: print(ln,i,'says',k,'ledger',v,'|',l[max(0,m.start()-100):m.end()+10])
            pend=[]
