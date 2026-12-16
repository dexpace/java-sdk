"""Consumer analysis for the sdk-core inventory.

Usage: python3 consumers.py <repo-root> <decls.tsv> <mode>

A source file F "uses" a mechanism M when F is not one of M's defining files and either
  * F imports a symbol of M (`import org.dexpace.sdk.core.<pkg>.<Name>`), or
  * F is in the same package as a symbol of M and its simple name appears as a whole word in F's
    code (comments and string literals stripped), or
  * F's code (comments and strings stripped) names the symbol's fully qualified name.
Detection is lexical: it does not resolve overloads or members.

modes:
  matrix  -> TSV: mechanism, column, count, files
  files   -> TSV: mechanism, consumer-file
"""
import os
import re
import subprocess
import sys
from collections import defaultdict

root, decls_path, mode = sys.argv[1], sys.argv[2], sys.argv[3]
CORE = "sdk-core/src/main/kotlin/org/dexpace/sdk/core/"

# ---- declarations (public + internal top-level) of sdk-core main --------------------------------
file_syms = defaultdict(list)  # relpath -> [(pkg, name)]
for line in open(decls_path):
    rel, pkg, vis, kind, name = line.rstrip("\n").split("\t")
    if vis == "private":
        continue
    file_syms[rel].append((pkg, name.strip("`")))


def files(*names):
    return [CORE + n for n in names]


def pkgfiles(pkgdir):
    return sorted(r for r in file_syms if r.startswith(CORE + pkgdir + "/") and "/" not in r[len(CORE + pkgdir) + 1:])


M = {}  # mechanism -> defining files
P = "http/pipeline/"
S = "http/pipeline/steps/"
M["stage-pipeline-sync"] = files(*(P + x + ".kt" for x in [
    "Stage", "StagedSteps", "HttpStep", "PipelineNext", "PipelineCallState", "HttpPipeline", "HttpPipelineBuilder"]))
M["async-pipeline"] = files(*(P + x + ".kt" for x in [
    "AsyncHttpPipeline", "AsyncHttpPipelineBuilder", "AsyncHttpStep", "AsyncPipelineNext",
    "AsyncPipelineCallState", "AsyncPipelineBridges", "AsyncResponseHandlers"]))
M["async-steps"] = files(*(S + x + ".kt" for x in [
    "AsyncAuthStep", "AsyncBearerTokenAuthStep", "AsyncRetryStep", "AsyncThrowOnHttpErrorStep",
    "DefaultAsyncInstrumentationStep", "DefaultAsyncRetryStep"]))
M["recovery-layer"] = pkgfiles("pipeline") + pkgfiles("pipeline/step") + files("pipeline/step/retry/RetryRecovery.kt")
M["context-chain"] = pkgfiles("http/context")
M["transport-spi-sync"] = files("client/HttpClient.kt")
M["transport-spi-async+bridges"] = files("client/AsyncHttpClient.kt")
M["retry-math"] = files("pipeline/step/retry/BackoffCalculator.kt", "pipeline/step/retry/RetryAfterParser.kt",
                        "pipeline/step/retry/RetrySettings.kt", "util/RetryUtils.kt")
M["retry-steps(sync)"] = files(*(S + x + ".kt" for x in [
    "RetryStep", "DefaultRetryStep", "HttpRetryOptions", "HttpRetryCondition", "ServerOverrideRetryPredicate",
    "RetryPolicySupport"]))
M["redirect"] = files(*(S + x + ".kt" for x in [
    "RedirectStep", "DefaultRedirectStep", "HttpRedirectOptions", "HttpRedirectCondition", "CrossOriginRedirectMarker"]))
M["auth-steps(sync)"] = files(*(S + x + ".kt" for x in ["AuthStep", "BearerTokenAuthStep", "KeyCredentialAuthStep"]))
M["auth-package"] = pkgfiles("auth")
M["instrumentation-steps(sync)"] = files(*(S + x + ".kt" for x in [
    "InstrumentationStep", "DefaultInstrumentationStep", "InstrumentationEmitter", "HttpInstrumentationOptions",
    "HttpLogLevel", "BodyPreview"]))
M["metrics"] = pkgfiles("instrumentation/metrics")
M["tracing(Tracer,Span,HttpTracer*)"] = files(*("instrumentation/" + x + ".kt" for x in [
    "Tracer", "Span", "HttpTracer", "HttpTracerFactory", "NoopHttpTracer", "NoopTracer", "NoopSpan", "TracingScope",
    "InstrumentationContext", "NoopInstrumentationContext", "SpanLoggingExtensions", "TraceIdType"]))
M["date/throw steps(sync)"] = files(S + "SetDateStep.kt", S + "ThrowOnHttpErrorStep.kt")
M["pagination"] = pkgfiles("pagination")
M["sse"] = pkgfiles("http/sse")
M["mdc(MdcSnapshot)"] = files("instrumentation/MdcSnapshot.kt")
M["RequestOptions"] = files("http/request/RequestOptions.kt")
M["OperationParams"] = files("operation/OperationParams.kt")
M["Futures/interruptibleFuture"] = files("util/Futures.kt")
M["Clock"] = files("util/Clock.kt")
M["Closeables"] = files("util/Closeables.kt")
M["UrlRedactor"] = files("instrumentation/UrlRedactor.kt")
M["Loggable*Body"] = files("http/request/LoggableRequestBody.kt", "http/response/LoggableResponseBody.kt")
M["HttpExceptionFactory"] = files("http/response/exception/HttpExceptionFactory.kt")

for k, v in M.items():
    for f in v:
        assert f in file_syms, (k, f)

msyms = {k: [s for f in v for s in file_syms[f]] for k, v in M.items()}
# Nested/JVM facade names reachable from Java or by FQN
extra = {
    "async-pipeline": [("org.dexpace.sdk.core.http.pipeline", "HttpPipelineBridges"),
                       ("org.dexpace.sdk.core.http.pipeline", "AsyncResponseHandlers")],
    "transport-spi-async+bridges": [("org.dexpace.sdk.core.client", "AsyncHttpClients")],
}
for k, v in extra.items():
    msyms[k] += v

# ---- source files -----------------------------------------------------------------------------
src = subprocess.run(["git", "-C", root, "ls-files", "*.kt", "*.java", "*.kts"], capture_output=True,
                     text=True, check=True).stdout.split()

COMMENT = re.compile(r"/\*.*?\*/|//[^\n]*", re.S)
STRING = re.compile(r'"""(?:.|\n)*?"""|"(?:\\.|[^"\\\n])*"')


def column(rel):
    parts = rel.split("/")
    mod = parts[0]
    if mod == "sdk-core":
        ss = parts[2]
        if ss == "main":
            pkg = "/".join(parts[8:-1]).replace("/", ".")
            return "core:" + pkg
        return "core-" + ss
    if len(parts) > 2 and parts[1] == "src":
        return f"{mod}:{parts[2]}"
    return mod


info = {}
for rel in src:
    text = open(os.path.join(root, rel), encoding="utf-8").read()
    pkgm = re.search(r"^package\s+([\w.]+)", text, re.M)
    pkg = pkgm.group(1).rstrip(";") if pkgm else ""
    imports = set(re.findall(r"^import\s+(?:static\s+)?([\w.]+)", text, re.M))
    code = STRING.sub('""', COMMENT.sub(" ", text))
    info[rel] = (pkg, imports, code)


def uses(rel, mech):
    pkg, imports, code = info[rel]
    for spkg, name in msyms[mech]:
        fqn = spkg + "." + name
        if fqn in imports:
            return True
        if any(i.startswith(fqn + ".") for i in imports):
            return True
        if pkg == spkg and re.search(r"\b" + re.escape(name) + r"\b", code):
            return True
        if re.search(re.escape(fqn) + r"\b", code.replace("import " + fqn, "")):
            return True
    return False


result = defaultdict(lambda: defaultdict(list))
for mech, defs in M.items():
    for rel in src:
        if rel in defs:
            continue
        if uses(rel, mech):
            result[mech][column(rel)].append(rel)

if mode == "matrix":
    for mech in M:
        for col in sorted(result[mech]):
            fl = result[mech][col]
            print(f"{mech}\t{col}\t{len(fl)}\t" + ",".join(os.path.basename(f) for f in sorted(fl)))
elif mode == "files":
    for mech in M:
        for col in sorted(result[mech]):
            for f in sorted(result[mech][col]):
                print(f"{mech}\t{f}")
