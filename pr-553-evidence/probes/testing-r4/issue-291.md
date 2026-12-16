# #291 [open] Configuration.getDuration can throw ArithmeticException, violating CFG-5's never-throw rule
**Kind:** Bug · **Severity:** Low · **Area:** sdk-core (config)
**Verification:** Traced end-to-end by the sweep (confirmed); not yet re-verified by hand

- **Category:** exception handling
- **Where:** `config/Configuration.kt:229-231`
- **Defect:** `Duration.ofMinutes`, `ofHours` and `ofDays` use `multiplyExact` and throw `ArithmeticException`, which `parseDuration` doesn't catch.
- **Failure scenario:** A value such as `"200000000000000d"` (still a valid `Long`) makes `getDuration` throw instead of returning the default.
- **Suggested fix:** Wrap the `when` in a try/catch for `ArithmeticException` and return null.
- **Confidence:** confirmed.

---
<sub>Filed from the December 2026 multi-agent repository sweep of `941cb74`; line numbers refer to that commit. Sweep ID: `G-A11`.</sub>

