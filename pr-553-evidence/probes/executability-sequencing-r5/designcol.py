import re, sys
exec(open('rows.py').read().split("# ledger:")[0])  # expand(), tab
led=open(sys.argv[2],encoding='utf-8').read().split('\n')
col={}
for l in led:
    m=re.match(r'^\| ([A-Z]+-[0-9]+) \| (keep|amend|delete|move) \| ([^|]*) \|',l)
    if m: col[m.group(1)]=m.group(3); continue
    m=re.match(r'^\| ([A-Z]+-[0-9]+) \| ([0-9]+\.[0-9]+) \| .* \| ([^|]*) \|$',l)
    if m: col[m.group(1)]=m.group(3)
def sds(c):
    out=set()
    for a,b in re.findall(r'SD-(\d+)[–…]SD-(\d+)',c): out|=set(range(int(a),int(b)+1))
    out|=set(int(x) for x in re.findall(r'SD-(\d+)',c)); return out
late={**{n:'S6' for n in range(54,69)}, **{n:'S7' for n in (69,70,71,72,73)}, **{n:'S8' for n in range(79,88)}}
late.update({n:'S5' for n in (30,31,32,104,105)}); late.update({n:'S9' for n in (88,106)}); late.pop(70,None)
late[59]='S6'; late[42]='S6'; late[46]='S6'; late[44]='S8'
order=['S1','S2','S3','S4','S5','S6','S7','S8','S9','S10']
for s,ids in tab.items():
    for r in ids:
        c=col.get(r,'')
        for n in sds(c):
            if n in late and order.index(late[n])>order.index(s):
                print(s, r, 'cites SD-%d (%s):'%(n,late[n]), c[:120])
