import re, sys, collections, subprocess
root = '/home/user/java-sdk/'
D = root + 'docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md'
I = root + 'docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md'
S = root + 'docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md'
P = root + 'docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md'
docs = {'design': D, 'issue': I, 'spec': S, 'plan': P}
txt = {k: open(v, encoding='utf-8').read() for k, v in docs.items()}
d = txt['design']
sd_def = collections.Counter(re.findall(r'^\*\*SD-(\d+) —', d, re.M))
print('SD defined', len(sd_def), 'min', min(map(int, sd_def)), 'max', max(map(int, sd_def)), 'dups', [k for k, c in sd_def.items() if c > 1])
missing = [n for n in range(1, max(map(int, sd_def)) + 1) if str(n) not in sd_def]
print('SD gaps', missing)
m_def = set(re.findall(r'^\| (M\d+) \|', d, re.M))
print('M defined', sorted(m_def, key=lambda s: int(s[1:])))
b_def = set(re.findall(r'^\*\*(B\.\d+) ', d, re.M))
print('B defined', len(b_def), sorted(b_def, key=lambda s: int(s[2:])))
heads = re.findall(r'^#{2,4} (\S+)', d, re.M)
hset = set(h.rstrip('.') for h in heads)
for k, t in txt.items():
    for n in set(re.findall(r'\bSD-(\d+)\b', t)):
        if n not in sd_def: print(k, 'undefined SD-' + n)
    for ref in set(re.findall(r'\b(M\d+)\b', t)):
        if ref not in m_def and not re.match(r'M\d+$', ref) is None:
            # exclude things like M1 in other contexts? print all
            print(k, 'undefined', ref)
    for ref in set(re.findall(r'§(B\.\d+)', t)):
        if ref not in b_def: print(k, 'undefined §' + ref)
    # design § refs
    pat = r'§(\d+(?:\.\d+)*)' if k == 'design' else r'design (?:§|section )(\d+(?:\.\d+)*)'
    for ref in set(re.findall(pat, t)):
        if ref not in hset: print(k, 'design §' + ref, 'no heading')
