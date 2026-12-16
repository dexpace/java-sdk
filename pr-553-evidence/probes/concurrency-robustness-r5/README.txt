Round-5 concurrency-robustness models (JDK 21.0.13; single-file Java programs, no build).

  java -Xss8m -Xmx5g CallModel.java R4|TEXT|FIXED [PLANT ...]       # one call: 59 scenarios
  java -Xss8m -Xmx4g NestedCallModel.java TEXT|FIXED [PLANT ...]    # two calls (asTransport): 18 scenarios

R4 = design at e2bddca, TEXT = design at 344b327, FIXED = 344b327 + SD-33's concurrent cancel + this round's fixes.
Logs: R4.log TEXT.log FIXED.log nested-TEXT.log nested-FIXED.log plants/call-*.log plants/nested-*.log
Each plant run against FIXED must print a non-empty "rows failing" set (all 27 + 4 do).
