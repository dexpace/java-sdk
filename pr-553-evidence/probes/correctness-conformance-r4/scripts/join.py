import re, sys
spec = open(sys.argv[1]).read().splitlines()
ledger = open(sys.argv[2]).read().splitlines()
want = sys.argv[3]  # keep or delete
# map ID -> bullet text from spec body (before Appendix)
body = {}
for ln in spec:
    if ln.startswith('## Appendix'): break
    if ln.startswith('- **'):
        ids = re.findall(r'\b([A-Z]+-[0-9]+)\b', ln[:200].split(')')[0] if False else ln[:120])
        # ids in the leading bold
        lead = re.match(r'- \*\*(.+?)(\*\* \(|\s\()', ln)
        m = re.match(r'- \*\*([A-Z]+-[0-9]+(?:\*\*)?(?: / \*\*?[A-Z]+-[0-9]+(?:\*\*)?)*)', ln)
        if m:
            for i in re.findall(r'[A-Z]+-[0-9]+', m.group(1)):
                body.setdefault(i, ln)
# appendix index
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
        print('SPEC:', body.get(i, 'NOT IN BODY; INDEX: '+index.get(i,'NONE')))
