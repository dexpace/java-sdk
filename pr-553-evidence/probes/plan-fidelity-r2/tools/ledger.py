import re, sys
def rows(path):
    v = {}; new = {}
    for l in open(path):
        m = re.match(r'^\| ([A-Z]+-\d+) \| (keep|amend|delete|move) \| (.*?) \| (.*) \|$', l)
        if m:
            assert m.group(1) not in v, m.group(1)
            v[m.group(1)] = (m.group(2), m.group(3), m.group(4)); continue
        m = re.match(r'^\| ([A-Z]+-\d+) \| (\d+\.\d+) \| (\*\*.*) \| (.*?) \|$', l)
        if m:
            assert m.group(1) not in new, m.group(1)
            new[m.group(1)] = (m.group(2), m.group(3), m.group(4))
    return v, new
if __name__ == '__main__':
    v, new = rows(sys.argv[1])
    import collections
    print(collections.Counter(x[0] for x in v.values()), len(v), 'new', len(new))
    with open(sys.argv[2], 'w') as f:
        for i, (a, d, t) in v.items(): f.write(f'{i}\t{a}\t{d}\t{t}\n')
        for i, (s, t, d) in new.items(): f.write(f'{i}\tnew\t{d}\t{t}\t{s}\n')
