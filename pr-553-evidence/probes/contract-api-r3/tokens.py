import re, sys, pathlib, subprocess
led = pathlib.Path(sys.argv[1]).read_text()
design = pathlib.Path(sys.argv[2]).read_text()
spans = re.findall(r'`([^`\n]+)`', led)
probe = ""
for p in pathlib.Path('proj').rglob('*.kt'):
    if '/build/' in str(p) or '/b4/' in str(p): continue
    probe += p.read_text()
base = subprocess.run(['git','-C','/home/user/java-sdk','grep','-h','-oE','[A-Za-z_][A-Za-z0-9_]*','a204323','--','sdk-*/src/main/**','sdk-*/api/*.api','docs/product-spec.md'],capture_output=True,text=True).stdout
baseset = set(base.split())
dtoks = set(re.findall(r'[A-Za-z_][A-Za-z0-9_]*', design))
ptoks = set(re.findall(r'[A-Za-z_][A-Za-z0-9_]*', probe))
out = {}
for s in spans:
    for t in re.findall(r'[A-Za-z_][A-Za-z0-9_]*', s):
        if len(t) < 3: continue
        if t in dtoks or t in ptoks or t in baseset: continue
        out.setdefault(t, []).append(s)
for t, ss in sorted(out.items()):
    print(t, '|', ' || '.join(sorted(set(ss))[:3])[:200])
