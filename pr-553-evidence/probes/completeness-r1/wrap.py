import sys, textwrap
src = open(sys.argv[1]).read().split('\n\n')
out = []
for para in src:
    lines = para.split('\n')
    if para.startswith('### ') or para.startswith('|'):
        out.append(para); continue
    if all(l.startswith('- ') or l.startswith('  ') for l in lines) and lines[0].startswith('- '):
        items, cur = [], None
        for l in lines:
            if l.startswith('- '):
                if cur is not None: items.append(cur)
                cur = l[2:]
            else:
                cur += ' ' + l.strip()
        items.append(cur)
        w = []
        for it in items:
            w.append(textwrap.fill(it, width=120, initial_indent='- ', subsequent_indent='  ', break_long_words=False, break_on_hyphens=False))
        out.append('\n'.join(w)); continue
    text = ' '.join(l.strip() for l in lines)
    out.append(textwrap.fill(text, width=120, break_long_words=False, break_on_hyphens=False))
print('\n\n'.join(out))
