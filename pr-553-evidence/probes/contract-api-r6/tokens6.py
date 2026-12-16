import re, pathlib, subprocess
added = ''.join(l[1:] for l in open('r5.diff') if l.startswith('+') and not l.startswith('+++'))
design = pathlib.Path('/home/user/java-sdk/docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read_text()
blocks = ''.join(re.findall(r'```kotlin\n(.*?)```', design, re.S))
probe = ''.join(p.read_text() for p in pathlib.Path('/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r4/proj').rglob('*.kt') if '/build/' not in str(p))
base = subprocess.run(['git','-C','/home/user/java-sdk','grep','-h','-oE','[A-Za-z_][A-Za-z0-9_]*','a204323','--','sdk-*/src/main/**','sdk-*/src/test/**','sdk-*/api/*.api','docs/product-spec.md','gradle/libs.versions.toml','*.kts'],capture_output=True,text=True).stdout
known = set(base.split()) | set(re.findall(r'[A-Za-z_][A-Za-z0-9_]*', blocks)) | set(re.findall(r'[A-Za-z_][A-Za-z0-9_]*', probe))
out = {}
for s in re.findall(r'`([^`\n]+)`', added):
    for t in re.findall(r'[A-Za-z_][A-Za-z0-9_]*', s):
        if len(t) < 3 or t in known: continue
        out.setdefault(t, set()).add(s)
for t, ss in sorted(out.items()):
    print(t, '|', ' || '.join(sorted(ss))[:170])
