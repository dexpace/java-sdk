import re, sys
spec = open(sys.argv[1]).read().splitlines()
ledger = open(sys.argv[2]).read().splitlines()
want = sys.argv[3]
bodylines=[]
for ln in spec:
    if ln.startswith('## Appendix'): break
    bodylines.append(ln)
index = {}
inapp=False
for ln in spec:
    if ln.startswith('## Appendix C'): inapp=True
    if inapp:
        m = re.match(r'\| ([A-Z]+-[0-9]+) \|', ln)
        if m: index[m.group(1)] = ln
for ln in ledger:
    m = re.match(r'\| ([A-Z]+-[0-9]+) \| ('+want+r') \| ([^|]*) \| (.*) \|$', ln)
    if m:
        i = m.group(1)
        print('='*100)
        print(f'{i} [{m.group(2)}] design: {m.group(3)}')
        print('LEDGER:', m.group(4))
        pat = re.compile(r'\*\*'+re.escape(i)+r'(?![0-9])')
        hits=[b for b in bodylines if b.startswith('- ') and pat.search(b[:160])]
        if hits:
            for h in hits: print('BODY:', h)
        else:
            print('INDEX:', index.get(i,'NONE'))
