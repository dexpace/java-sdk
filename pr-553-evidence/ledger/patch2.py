s = open("render.py", encoding="utf-8").read()
old = '''Closed issues appear only where the design follows or departs from their decision (section 14), or where #552
closed them as moot (section 10); the other closed search results record no decision this pull request meets.
"""'''
new = '''Closed issues appear only where the design follows or departs from their decision (section 14), or where #552
closed them as moot (section 10); the other closed search results record no decision this pull request meets.

## Issues the design files before S1

Not in the tracker on 2026-12-16, so without a row; each gets one when SD-94's re-search finds it, with the outcome
named here:

- SD-40's two trusted-origin leaks live at `a204323`, the lookalike host (M13) and the backslash spelling a paginator
  follows (M15): filed with their probes; **Closes**.
- SD-31's OkHttp `proxyAuthenticator` answering an origin's 407 inside a tunnel (M17): filed with its probe;
  **Closes**.
- §1.4's JDK client `authenticator()` behaviour (M18): filed; **Referenced**, left open.
- SD-55's contradiction between RETRY-5 and RFC 9110 §9.2.2, filed against `docs/product-spec.md`: **Referenced**.
- The deferred features: the approved design §13's list, `Monitor` async delivery (SD-72), the Reactor `Context` mapping
  (SD-82) and #543's transport connection events, carried there from #540, #543 and #544 (SD-92): **Referenced**.
- SD-91's precondition, where it comes as an issue rather than the maintainer's own message: **Closes** (S10 meets it).
"""'''
assert old in s
s = s.replace(old, new)
open("render.py", "w", encoding="utf-8").write(s)
print("ok")
