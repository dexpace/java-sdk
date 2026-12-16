import re, sys
FORM = re.compile(r"(feat|fix|refactor|docs|test|build|chore|ci|perf)(\([^()]+\))?!?: [^ ]")
text = open(sys.argv[1]).read()
for m in re.finditer(r"`((?:feat|fix|refactor|docs|test|build|chore|ci|perf)[^`]*?)` \((\d+)[;)]", text):
    s, n = m.group(1), int(m.group(2))
    line = text.count("\n", 0, m.start()) + 1
    ok = FORM.match(s) and not s.endswith(".")
    flag = "" if len(s) == n else f"  MISMATCH stated {n}"
    print(f"{line}\t{len(s)}\t{'ok' if ok else 'FORM'}\t{s}{flag}")
