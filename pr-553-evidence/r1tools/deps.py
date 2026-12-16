"""File-level dependency edges among sdk-core main files and from every other source file.

Usage: python3 deps.py <repo-root> <decls.tsv>
Prints: from-file \t to-file  (to-file is an sdk-core main file whose public/internal top-level
symbol the from-file imports, names by FQN, or names by simple name from the same package; comments
and string literals stripped first).
"""
import os
import re
import subprocess
import sys
from collections import defaultdict

root, decls_path = sys.argv[1], sys.argv[2]
file_syms = defaultdict(list)
for line in open(decls_path):
    rel, pkg, vis, kind, name = line.rstrip("\n").split("\t")
    if vis == "private":
        continue
    file_syms[rel].append((pkg, name.strip("`")))
file_syms["sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/AsyncPipelineBridges.kt"].append(
    ("org.dexpace.sdk.core.http.pipeline", "HttpPipelineBridges"))
file_syms["sdk-core/src/main/kotlin/org/dexpace/sdk/core/client/AsyncHttpClient.kt"].append(
    ("org.dexpace.sdk.core.client", "AsyncHttpClients"))

src = subprocess.run(["git", "-C", root, "ls-files", "*.kt", "*.java", "*.kts"], capture_output=True,
                     text=True, check=True).stdout.split()
COMMENT = re.compile(r"/\*.*?\*/|//[^\n]*", re.S)
STRING = re.compile(r'"""(?:.|\n)*?"""|"(?:\\.|[^"\\\n])*"')
for rel in src:
    text = open(os.path.join(root, rel), encoding="utf-8").read()
    pkgm = re.search(r"^package\s+([\w.]+)", text, re.M)
    pkg = pkgm.group(1).rstrip(";") if pkgm else ""
    imports = set(re.findall(r"^import\s+(?:static\s+)?([\w.]+)", text, re.M))
    code = STRING.sub('""', COMMENT.sub(" ", text))
    code_noimp = re.sub(r"^import .*$", "", code, flags=re.M)
    for target, syms in file_syms.items():
        if target == rel:
            continue
        hit = None
        for spkg, name in syms:
            fqn = spkg + "." + name
            if fqn in imports or any(i.startswith(fqn + ".") for i in imports):
                hit = name
            elif pkg == spkg and re.search(r"\b" + re.escape(name) + r"\b", code):
                hit = name
            elif re.search(re.escape(fqn) + r"\b", code_noimp):
                hit = name
            if hit:
                break
        if hit:
            print(f"{rel}\t{target}\t{hit}")
