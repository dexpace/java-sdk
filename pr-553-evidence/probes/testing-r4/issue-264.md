# #264 [open] Java cannot implement InstrumentationContext or use the value-class NOOP constants (mangled names)
**Kind:** Bug · **Severity:** Medium · **Area:** sdk-core (instrumentation)
**Verification:** Traced end-to-end by the sweep (confirmed); not yet re-verified by hand

- **Category:** Java interop / public API
- **Where:** `sdk-core/api/sdk-core.api:2049-2058,2223,2183`; `InstrumentationContext.kt:75,96` KDoc
- **Defect:** Properties typed as value classes compile to mangled abstract methods such as `getTraceId-Ku1tdqU` and `getSpanId-ozr2qno`, and `TraceId.getNOOP-Ku1tdqU()`. The KDoc claim "Java callers use `TraceId.getNOOP()`" is false.
- **Failure scenario:** `class OtelCtx implements InstrumentationContext` in Java fails to compile because it cannot implement `getTraceId-Ku1tdqU()`. `ctx.getTraceId()` from Java fails with "cannot find symbol". This blocks Java tracing adapters (spec CTX-14 / OBS-26).
- **Suggested fix:** Add `@JvmName` plain-`String` accessors, or expose the ids as `String`.
- **Confidence:** Confirmed (from the `.api` dump).

<details><summary>Also reported independently by the simplification sweep: instrumentation (finding 4)</summary>

- **File:lines:** `instrumentation/InstrumentationContext.kt:71-79, 91-100, 111-119, 131-139`
- **What:** `sdk-core.api` lists them as `getNOOP-Ku1tdqU`, `getNOOP-ozr2qno`, `getNOOP-DG3hc0k` and `getNOOP-0Ay6N4s`. A hyphen isn't legal in a Java identifier, so the KDoc line "Java callers use `TraceId.getNOOP()`" is false. The annotation does nothing useful.
- **Proposed change:** drop the `@JvmStatic` and the 5-line "`@JvmStatic`, not `@JvmField`…" paragraph from each of the four companions.
- **Est. lines removed:** about 24.
- **Risk:** low. Kotlin access to `TraceId.NOOP` is unchanged, and no Java caller can exist.
- **API impact:** PUBLIC in name only: four entries leave the `.api` file, all uncallable today.
- **Related, not proposed:** the same name mangling makes `InstrumentationContext`'s abstract getters (`getTraceId-Ku1tdqU` etc.) impossible to implement from Java.

</details>

**Related:** #468

---
<sub>Filed from the December 2026 multi-agent repository sweep of `941cb74`; line numbers refer to that commit. Sweep ID: `G-I7`.</sub>

