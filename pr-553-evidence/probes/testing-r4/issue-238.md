# #238 [open] RetryRecovery retries skip the request chain (no auth header, no idempotency key on retried attempts)
**Kind:** Bug · **Severity:** High · **Area:** sdk-core (pipeline.step.retry)
**Verification:** Traced end-to-end by the sweep (confirmed); not yet re-verified by hand

- **Where:**
  - `pipeline/step/retry/RetryRecovery.kt:290` resends `stampAttempt(request, …)`, where `request` is the template captured at construction (`:113`).
  - `pipeline/RecoveryChain.kt:100-107` uses `transformedRequest` only for the first send.
- **Defect:** Every retry calls `httpClient.execute` directly on the untransformed template. It skips `RequestRecoveryChain`: no auth header, no `IdempotencyKeyStep` key, no `ClientIdentityStep` user agent.
- **Failure scenario:** This is exactly how `docs/pipelines.md:612, 627-636` wires it (`RetryRecovery(transport, settings, request)` plus `recover(request)` with `authStep` in the request chain).
  - A 503 on attempt 1 leads to an unauthenticated retry that gets a 401. 401 is not in `retryableStatuses`, so `classify` returns `Success(401)`, and `recover()` hands the caller a 401 response instead of the 503 error.
  - A POST with a replayable body plus `IdempotencyKeyStep`: attempt 1 carries key K, the retries carry no key, so the server can apply the side effect twice.
  - A request step that throws `NetworkException` (e.g. a token fetch) gets "retried" by sending the request with the auth step skipped entirely.
  - There is no `RecoveryChain` + `RetryRecovery` integration test.
- **Fix:** Make retries re-run the request chain (give `RetryRecovery` the chain and context, or a request supplier), or have `RecoveryChain` pass the transformed request through to recovery steps. Add an integration test.
- **Confidence:** confirmed.

**Related:** #472, #265

---
<sub>Filed from the December 2026 multi-agent repository sweep of `941cb74`; line numbers refer to that commit. Sweep ID: `G-G2`.</sub>

