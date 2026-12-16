"""Line-level comment mentions of deleted (D) / ported-away (P) names in surviving source files.
Usage: python3 dangling_lines.py <classes.tsv> <names.tsv>   (run from repo root)
A line counts when it is inside a comment (// or /* */ or KDoc) and names the symbol as a whole word
(CamelCase names; `Stage` only as Stage.X, [Stage or `Stage).
"""
import re, subprocess, sys
cls = {l.split("\t")[1].strip(): l.split("\t")[0] for l in open(sys.argv[1])}
names = [l.rstrip("\n").split("\t") for l in open(sys.argv[2])]
names = [(c, n) for c, p, n, r in names if n not in ("HttpPipeline", "HttpPipelineBuilder") and re.match(r"[A-Za-z]+[A-Z]", n) and len(n) > 6]
names += [("D", "HttpPipelineBridges"), ("D", "AsyncResponseHandlers"), ("D", "AsyncHttpClients")]
files = [f for f in subprocess.run(["git", "ls-files", "*.kt", "*.java", "*.kts"], capture_output=True, text=True).stdout.split()
         if cls.get(f) in ("S", "R") or not f.startswith("sdk-core/")]
for f in files:
    inblock = False
    for i, line in enumerate(open(f), 1):
        s = line.strip()
        com = ""
        if inblock:
            com = line
            if "*/" in s: inblock = False
        elif s.startswith("/*"):
            com = line
            inblock = "*/" not in s
        elif "//" in line:
            com = line[line.index("//"):]
        if not com: continue
        hit = [f"{c}:{n}" for c, n in names if re.search(r"\b" + n + r"\b", com)]
        if re.search(r"\bStage\.[A-Z_]+|\[Stage\b|`Stage", com): hit.append("D:Stage")
        if hit:
            print(f"{f}:{i}\t{','.join(hit)}")
