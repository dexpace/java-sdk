# #234 [open] asAsyncCoroutines: one transport failure cancels the caller's scope and permanently breaks the client
**Kind:** Bug · **Severity:** High · **Area:** sdk-async-coroutines
**Verification:** ✔ Re-verified by hand against the source, in addition to the sweep's own trace

- Category: async adapter / cancellation.
- Location: `sdk-async-coroutines/src/main/kotlin/org/dexpace/sdk/async/coroutines/Coroutines.kt:132` (`scope.future(MDCContext()) {…}`). `completableFutureOf` (around line 91) has the same root cause.
- Defect: each call is a child coroutine of the caller's `scope`. In kotlinx, a failed child cancels its parent unless the parent is a `SupervisorJob`. The KDoc never says a supervisor scope is required.
- Failure scenario: a user writes `syncClient.asAsyncCoroutines(CoroutineScope(Dispatchers.IO))`, which creates a plain `Job()`. One call hits a connection-refused `IOException`, so the scope is cancelled.
  - Every in-flight sibling call is interrupted through `runInterruptible`.
  - Every later `executeAsync` returns a future that fails immediately with `JobCancellationException`. The client stays broken until restart.
  - I checked the tests: they all use `SupervisorJob()`, except line 90, which passes the `runBlocking` scope, but with a transport that never fails.
- Suggested fix: keep failures out of the parent's job. Either catch inside the block and complete a hand-made `CompletableFuture`, or require and validate a supervisor scope. Add a test with a throwing transport.
- Confidence: confirmed (traced through `CompletableFutureCoroutine` and the kotlinx parent-cancellation path).

---
<sub>Filed from the December 2026 multi-agent repository sweep of `941cb74`; line numbers refer to that commit. Sweep ID: `G-C1`.</sub>

