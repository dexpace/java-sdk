import re, sys, pathlib, subprocess
# identifiers in backtick spans on added lines of the round-3 diff, checked against the design's code blocks,
# the probe sources, and a204323's main sources, dumps and product spec
added = ''.join(l[1:] for f in ['design.diff','issue.diff','spec.diff'] for l in open(f) if l.startswith('+') and not l.startswith('+++'))
design = pathlib.Path('/home/user/java-sdk/docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read_text()
blocks = ''.join(re.findall(r'```kotlin\n(.*?)```', design, re.S))
probe = ''.join(p.read_text() for p in pathlib.Path('proj').rglob('*.kt') if '/build/' not in str(p))
base = subprocess.run(['git','-C','/home/user/java-sdk','grep','-h','-oE','[A-Za-z_][A-Za-z0-9_]*','a204323','--','sdk-*/src/main/**','sdk-*/src/test/**','sdk-*/api/*.api','docs/product-spec.md'],capture_output=True,text=True).stdout
known = set(base.split()) | set(re.findall(r'[A-Za-z_][A-Za-z0-9_]*', blocks)) | set(re.findall(r'[A-Za-z_][A-Za-z0-9_]*', probe))
out = {}
for s in re.findall(r'`([^`\n]+)`', added):
    for t in re.findall(r'[A-Za-z_][A-Za-z0-9_]*', s):
        if len(t) < 3 or t in known: continue
        out.setdefault(t, set()).add(s)
for t, ss in sorted(out.items()):
    print(t, '|', ' || '.join(sorted(ss))[:160])
