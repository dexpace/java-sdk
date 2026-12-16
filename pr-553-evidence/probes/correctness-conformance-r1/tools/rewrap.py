import sys, textwrap
p = sys.argv[1]
anchors = sys.argv[2:]
s = open(p, encoding='utf-8').read()
lines = s.split('\n')
def para_bounds(idx):
    a = idx
    while a > 0 and lines[a-1].strip() != '': a -= 1
    b = idx
    while b + 1 < len(lines) and lines[b+1].strip() != '': b += 1
    return a, b
done = []
for anc in anchors:
    hits = [i for i, l in enumerate(lines) if anc in l]
    assert len(hits) == 1, (anc, len(hits))
    a, b = para_bounds(hits[0])
    block = lines[a:b+1]
    assert not any(l.startswith('|') or l.startswith('```') or __import__('re').match(r'#+ ', l) for l in block), anc
    text = ' '.join(l.strip() for l in block)
    new = textwrap.wrap(text, width=120, break_long_words=False, break_on_hyphens=False)
    lines[a:b+1] = new
    done.append((anc, b - a + 1, len(new)))
open(p, 'w', encoding='utf-8').write('\n'.join(lines))
print(done)
