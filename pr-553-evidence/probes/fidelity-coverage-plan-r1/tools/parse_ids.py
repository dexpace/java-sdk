import re, sys
def expand(text):
    """Expand 'ASYNC-2…4, 8, 11; CFG-20, 21; new BODY-39' into a list of IDs, ignoring qualifiers."""
    ids = []
    prefix = None
    # tokens: PREFIX-n(…m)? or bare n(…m)?
    for m in re.finditer(r'([A-Z]+)-(\d+)(?:\s*(?:…|\.\.\.|–)\s*(\d+))?|(?<![A-Za-z0-9#-])(\d+)(?:\s*(?:…|–)\s*(\d+))?(?!\d)(?! B\b)', text):
        if m.group(1):
            prefix = m.group(1); a = int(m.group(2)); b = int(m.group(3)) if m.group(3) else a
        else:
            if prefix is None: continue
            a = int(m.group(4)); b = int(m.group(5)) if m.group(5) else a
        for n in range(a, b+1):
            ids.append(f"{prefix}-{n}")
    return ids
if __name__ == '__main__':
    print(expand(sys.argv[1]))
