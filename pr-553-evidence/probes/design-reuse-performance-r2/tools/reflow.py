# Reflow, at 120 columns, the lines of one plain paragraph from its first over-long line to its end.
import sys, textwrap
path, anchor = sys.argv[1], sys.argv[2]
lines = open(path, encoding='utf-8').read().split('\n')
idx = [i for i, l in enumerate(lines) if anchor in l]
if len(idx) != 1:
    sys.exit(f"anchor matches {len(idx)} lines")
i = idx[0]
s = i
while s > 0 and lines[s - 1].strip() and not lines[s - 1].startswith(('|', '#', '```', '- ', '1.')):
    s -= 1
e = i
while e + 1 < len(lines) and lines[e + 1].strip() and not lines[e + 1].startswith(('|', '#', '```')):
    e += 1
para = lines[s:e + 1]
if any(l.startswith(('|', '```')) for l in para):
    sys.exit("not a plain paragraph")
long_ = [k for k, l in enumerate(para) if len(l) > 120]
if not long_:
    print("nothing to do"); sys.exit(0)
k = long_[0]
words = ' '.join(para[k:]).split(' ')
out = textwrap.wrap(' '.join(w for w in words if w), width=120, break_long_words=False, break_on_hyphens=False)
lines[s + k:e + 1] = out
open(path, 'w', encoding='utf-8').write('\n'.join(lines))
print(f"reflowed lines {s+k+1}-{e+1} into {len(out)}")
