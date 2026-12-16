import re, sys
D = open('/home/user/java-sdk/docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md').read()
start = D.index('## 4. Decisions'); end = D.index('## 5. Target architecture')
body = D[start:end]
pos = [(int(m.group(1)), m.start()) for m in re.finditer(r'\*\*SD-(\d+) —', body)]
pos.sort(key=lambda x: x[1])
out = {}
for k, (n, p) in enumerate(pos):
    q = pos[k+1][1] if k+1 < len(pos) else len(body)
    out[n] = body[p:q]
for a in sys.argv[1:]:
    print(out[int(a)].strip()); print('-----')
