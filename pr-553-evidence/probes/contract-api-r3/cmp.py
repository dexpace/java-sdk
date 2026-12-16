import re, sys, pathlib
doc = pathlib.Path(sys.argv[1]).read_text()
blocks = re.findall(r'```kotlin\n(.*?)```', doc, re.S)
src = ""
for p in pathlib.Path(sys.argv[2]).rglob('*.kt'):
    if '/build/' in str(p) or '/b4/' in str(p): continue
    src += p.read_text() + "\n"
def norm(s):
    s = re.sub(r'//[^\n]*', '', s)
    s = re.sub(r'/\*.*?\*/', '', s, flags=re.S)
    s = re.sub(r'\s+', ' ', s)
    s = s.replace('( ', '(').replace(' )', ')').replace(', )', ')').replace(',)', ')')
    return s.strip()
nsrc = norm(src)
miss = 0
for bi, b in enumerate(blocks, 1):
    # split into statements at line level: join continuation lines (lines not starting a decl)
    lines = b.split('\n')
    stmts = []
    for ln in lines:
        s = re.sub(r'//.*', '', ln).rstrip()
        if not s.strip(): continue
        if re.match(r'\s*(public|protected|internal|private|override|@|package|import|\)|[A-Z_]+,)', s) or not stmts:
            stmts.append(s)
        else:
            stmts[-1] += ' ' + s.strip()
    for st in stmts:
        n = norm(st)
        if n.startswith('package') or n in ('}', ')'): continue
        # cut at first '{' unless it's an annotation-only line
        key = n.split(' {')[0].rstrip(' {').strip()
        key = re.sub(r'\s*=\s*$', '', key)
        if not key or key == '}': continue
        if key not in nsrc:
            miss += 1
            print(f"block {bi}: MISSING: {key[:220]}")
print("missing", miss)
