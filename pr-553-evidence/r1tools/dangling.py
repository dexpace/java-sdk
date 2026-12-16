"""Find references to deleted (D) / ported-away (P) sdk-core symbols in places that survive.

Usage: python3 dangling.py <repo-root> <classes.tsv> <names.tsv> <mode>
mode code  -> surviving source files (sdk-core main S/R files, all non-core module files, core tests of
              surviving code are NOT scanned here): comment references, as KDoc links `[...Name...]`,
              `@see`, `{@link`, or backticked `Name`; plus code references (should be none for core S).
mode docs  -> tracked *.md (excluding .claude/ and docs/superpowers/), and *.pro keep-rule files:
              whole-word, case-sensitive mentions of each name (only names >= 8 chars or containing an
              uppercase letter after the first char, to avoid prose words like "stage").
Names excluded from docs mode because they are common words or survive under the same name:
HttpPipeline, HttpPipelineBuilder (names kept by the design), Stage (prose word) is matched only as `Stage`.
"""
import os
import re
import subprocess
import sys
from collections import defaultdict

root, classes_path, names_path, mode = sys.argv[1:5]
cls = {}
for l in open(classes_path):
    c, f = l.rstrip("\n").split("\t")
    cls[f] = c
names = []
for l in open(names_path):
    c, pkg, name, rel = l.rstrip("\n").split("\t")
    if name in ("HttpPipeline", "HttpPipelineBuilder"):
        continue
    names.append((c, pkg, name))
# JVM facade names
names += [("D", "org.dexpace.sdk.core.http.pipeline", "HttpPipelineBridges"),
          ("D", "org.dexpace.sdk.core.http.pipeline", "AsyncResponseHandlers"),
          ("D", "org.dexpace.sdk.core.client", "AsyncHttpClients")]
ls = lambda *p: subprocess.run(["git", "-C", root, "ls-files", *p], capture_output=True, text=True,
                               check=True).stdout.split()

if mode == "code":
    COMMENT = re.compile(r"/\*.*?\*/|//[^\n]*", re.S)
    files = [f for f in ls("*.kt", "*.java", "*.kts")
             if (f in cls and cls[f] in "SR") or (not f.startswith("sdk-core/"))]
    for f in files:
        text = open(os.path.join(root, f), encoding="utf-8").read()
        comments = " ".join(COMMENT.findall(text))
        hits = defaultdict(int)
        for c, pkg, name in names:
            pat = (r"\[(?:[\w.]+\.)?" + name + r"(?:\.[\w]+)*\]|@see\s+(?:[\w.]+\.)?" + name +
                   r"\b|\{@link\s+(?:[\w.#]+\.)?" + name + r"\b|`(?:[\w.]+\.)?" + name + r"(?:[.#(][^`]*)?`")
            n = len(re.findall(pat, comments))
            if n:
                hits[f"{c}:{name}"] += n
        if hits:
            print(f"{f}\t{sum(hits.values())}\t" + ", ".join(f"{k}x{v}" for k, v in sorted(hits.items())))
elif mode == "docs":
    files = [f for f in ls("*.md", "*.pro")
             if not f.startswith(".claude/") and not f.startswith("docs/superpowers/")]
    for f in files:
        text = open(os.path.join(root, f), encoding="utf-8").read()
        hits = {}
        for c, pkg, name in names:
            if name == "Stage":
                n = len(re.findall(r"`Stage\b|\bStage\.[A-Z_]+", text))
            elif name in ("BEARER_SCHEME", "failureOf", "toNanosSaturating", "InsertPosition"):
                n = len(re.findall(r"\b" + name + r"\b", text))
            else:
                n = len(re.findall(r"\b" + name + r"\b", text))
            if n:
                hits[f"{c}:{name}"] = n
        if hits:
            print(f"{f}\t{sum(hits.values())}\t{len(hits)}\t" + ", ".join(f"{k}x{v}" for k, v in sorted(hits.items(), key=lambda kv: -kv[1])))
