import sys, re
sys.path.insert(0, '.claude/skills/java-sdk-curating-skills/scripts')
import skills_lint as L
from pathlib import Path
root = Path('.')
for f in sorted(Path('.claude/skills').rglob('*.md')):
    for i, line in enumerate(f.read_text().split('\n'), 1):
        for tok in L.SPAN.findall(line):
            t = L.path_word(tok)
            if L.BARE_FILE.fullmatch(t) or (L.names_a_path(t) and (t.startswith('sdk-') or '/' in t and t.split('/')[0].startswith('sdk-'))):
                print(f"{f}:{i}\t{t}")
        for m in L.NAME_IN_FILE.finditer(line):
            print(f"{f}:{i}\tNAME_IN_FILE {m.group(1)} in {m.group(2)}")
