s = open("gen.py", encoding="utf-8").read()
def rep(o, n):
    global s
    assert o in s, o[:60]
    s = s.replace(o, n)
for line in [
    '    (230, "left open", R, "SD-62, SD-70", "—", "`UrlRedactor` is not rewritten; `Logging` and every event payload\'s URL field pass through it, so its leaks reach events too"),\n',
    '    (313, "left open", R, "SD-62, SD-70", "—", "As #230"),\n',
    '    (515, "left open", R, "SD-70", "—", "As #230"),\n']:
    rep(line, "")
rep('    (302, "fixed", C,', '''    (230, "fixed", C, "SD-70", "`UrlRedactorTest`: `redact(URL(\\"https://bob@corp.com:S3CR3T@api.example/v1/items\\"))` keeps no secret. At `a204323`: the URL is returned verbatim (M19)", "Fixed where `Logging`, every event payload and SD-29's messages carry URLs"),
    (313, "fixed", C, "SD-70", "`UrlRedactorTest`: an allow-listed `api-version=1;sig=S3CR3T` is redacted whole. At `a204323`: the secret is returned (M19)", "As #230"),
    (302, "fixed", C,''')
rep('    (514, "done", C, "§10.5", "§10.5\'s security suite, whose carrier list is checked against the tree", "—"),',
    '''    (514, "done", C, "§10.5", "§10.5's security suite, whose carrier list is checked against the tree", "—"),
    (515, "done", C, "SD-70", "`UrlRedactorTest`'s generated spellings, the sentinel in every slot (OBS-11…16); `redactUrlValue(\\"wss://u:S3CR3T@h/x\\")` keeps no secret. At `a204323`: it returns the secret (M19)", "—"),''')
rep('(333, "partly done", R, "SD-62, SD-69", "Carried: `Location` redaction, a throwing tracer, streaming bodies, async cancel (`LoggingTest`, `EngineTest`); the metric rows are moot", "The multi-`@` userinfo test stays, with #230"),',
    '(333, "partly done", R, "SD-62, SD-69, SD-70", "Carried: `Location` redaction, multi-`@` userinfo (#230\'s `UrlRedactorTest` row), a throwing tracer, streaming bodies, async cancel (`LoggingTest`, `EngineTest`); the metric rows are moot", "A `Content-Location` row through `Logging` stays (`LoggingTest` names `Location` only)"),')
rep('(476, "fixed", C, "SD-107", "`ZeroReadBodyLoopTest`, extended with `buffered` and `peek`, ends within 2 s on every site. At `941cb74`: all four tests time out", "—"),',
    '(476, "fixed", C, "SD-107", "`ZeroReadBodyLoopTest`\'s first three tests, extended with `buffered` and `peek`, end within the failsafe. At `a204323`: all four time out after 2 s", "Its fourth test spins inside the Okio adapter, which #476\'s Out of scope leaves to #323"),')
rep(' 256: "`Request` URL validation",', '')
rep(' 323: "Okio adapter",', '')
rep('    (298, "left open", R, "SD-106",', '''    (256, "left open", R, "SD-29", "—", "The JDK transport now fails a URL `java.net.URI` rejects with an `IllegalArgumentException` quoting no secret; OkHttp still encodes and sends it, and validating at `Request.url` is its own"),
    (323, "left open", R, "SD-107", "—", "#476's fourth test spins inside the Okio adapter's `peek`; the adapter's contract fixes are its own"),
    (298, "left open", R, "SD-106",''')
open("gen.py", "w", encoding="utf-8").write(s)
print("patched")
