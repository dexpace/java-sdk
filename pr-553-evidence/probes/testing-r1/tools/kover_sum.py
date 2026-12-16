import sys, re
import xml.etree.ElementTree as ET
tree = ET.parse(sys.argv[1])
root = tree.getroot()
rows = []
for pkg in root.findall('package'):
    pname = pkg.get('name')
    for sf in pkg.findall('sourcefile'):
        line = [c for c in sf.findall('counter') if c.get('type') == 'LINE']
        if not line: continue
        m, c = int(line[0].get('missed')), int(line[0].get('covered'))
        rows.append((pname + '/' + sf.get('name'), m, c))
tm = sum(r[1] for r in rows); tc = sum(r[2] for r in rows)
print(f'TOTAL covered {tc} missed {tm} total {tm+tc} pct {100*tc/(tm+tc):.2f}')
groups = {}
for spec in sys.argv[2:]:
    name, pat = spec.split('=', 1)
    rx = re.compile(pat)
    sel = [r for r in rows if rx.search(r[0])]
    m = sum(r[1] for r in sel); c = sum(r[2] for r in sel)
    groups[name] = (m, c, sel)
    print(f'{name}: files {len(sel)} covered {c} missed {m} total {m+c}')
import json
json.dump({k: (v[0], v[1], [r[0] for r in v[2]]) for k, v in groups.items()}, open('/tmp/claude-0/s/270675820248/scratchpad/probes/testing-r1/kover_groups.json', 'w'), indent=1)
