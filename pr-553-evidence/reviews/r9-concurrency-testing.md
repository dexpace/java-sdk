# Round 9 Review (design-r9 / plan-r6) — Concurrency, Robustness, Testing & Plan Verification-Risk

**PR:** `dexpace/java-sdk` #553 (`docs: add the pipeline plugins system design and build plan`)
**Merged tree reviewed:** `229f07a` (merges `origin/main` `d83be59` into PR #553 head `eb6fc0e`; Round 8 diff `4ade8be..eb6fc0e`)
**Angles owned:** `concurrency`, `robustness`, `testing`, `plan` (`verification-risk`)

## Loaded Skills

- `CLAUDE.md`
- `.claude/skills/java-sdk-reviewing-prs/SKILL.md`
- `.claude/skills/java-sdk-reviewing-prs/references/concurrency.md`
- `.claude/skills/java-sdk-reviewing-prs/references/robustness.md`
- `.claude/skills/java-sdk-reviewing-prs/references/testing.md`
- `.claude/skills/java-sdk-designing-code/SKILL.md`
- `.claude/skills/java-sdk-verifying-changes/SKILL.md`
- `.claude/skills/java-sdk-verifying-changes/references/mutation.md`
- `.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md`

**Skill feedback (`CLAUDE.md`):** The loaded skills were accurate and directly actionable for this round; no skill flaws observed.

---

## Findings Summary

- `issue:`: **2**
- `nit:`: **1**
- `question:`: **0**
- `suggestion:`: **0**

---

## Findings

### 1. `issue:` `Response.close()` does not specify clearing `Response`'s own internal abort-handle field — leaks the native call / body stream on `Call.NONE` and `Call` on pipeline responses

- **Angle:** `robustness` / `concurrency`
- **File & lines:**
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:853-865` (SD-27)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:2340-2344` (SD-105)
- **Rule broken:**
  - `.claude/skills/java-sdk-reviewing-prs/references/robustness.md` item 3 ("Close each resource the change opens ... on every path")
  - SD-27's own invariant ("the delivered attempt's [hooks stay live] until the caller closes the response")
- **Commit that added the text:** `0628735` (`docs: reach a returned nested call and a fast-path body on abort`) widened `Response`'s internal abort-handle field from `Call` alone (`53c7e6e`) to also hold the transport's hook directly on `Call.NONE`, without updating the `Response.close()` release sentence.
- **Evidence / trace:**
  - SD-27 lines 856–858: *"the engine attaches that handle as one internal field of the delivered `Response` referring to its `Call` (each engine its own, so the outermost call's once delivered; on `Call.NONE`, the transport's hook, SD-105)"*.
  - SD-27 lines 861–865: *"The call holds its current attempt's hooks in one field, changed only by compare-and-set ... or the next attempt's start or the caller's close of the delivered response swaps the field back to empty (never the call's marker)"*.
  - That release step only describes swapping **`Call`'s hooks field** back to empty — it does not clear **`Response`'s own internal abort-handle field**.
  - On `Call.NONE` (direct `OkHttpTransport.execute(request)`, direct `JdkHttpTransport.execute(request)`, or fast path 1), there is **no `Call` hooks field** to swap: `Response`'s internal field directly holds the transport's hook (`{ okCall.cancel() }` capturing `okhttp3.Call`, or JDK's hook capturing the `CompletableFuture<HttpResponse<InputStream>>`). When a caller runs `response.use { it.body?.string() }` and retains the closed `Response` (e.g., to inspect `status` or `headers`), `Response`'s un-cleared handle field pins `okhttp3.Call` / JDK `HttpResponse<InputStream>` until `Response` is GC'd (and on pipeline responses, pins `Call` along with `RequestOptions`, `CapturedContext`, and any parent `Call` chain).
- **Attempt to disprove:** Could an implementer infer that `Response.close()` clears `Response`'s handle field too? SD-27 is unusually explicit about exact field transitions (CAS on `Call`'s hooks field, "never the call's marker") precisely because `Call`'s lock-free state is built from SD-27 verbatim. An implementer writing `(abortHandle as? Call)?.clearDeliveredHooks()` follows SD-27 literally and leaks every `Call.NONE` hook (and every `Call`) on a retained closed `Response`. Conversely, clearing `Response`'s handle field on `Response.close()` costs 0 B and cannot race `SseStream.close()` because SD-83 fires the abort handle before the blocked read returns and only calls `response.close()` after the read finishes (or when no read is in progress, where no abort fire is needed).
- **Smallest convergent fix:** In SD-27 (`system-design.md:863-864`), state that `Response.close()` clears `Response`'s handle field too (e.g., *"the caller's close of the delivered response clears the response's handle field and, when it held a `Call`, swaps that call's hooks field back to empty (never the call's marker)"*).

---

### 2. `issue:` `SSE-31` and design §8.3 / SD-83 falsely claim "only" a third-party transport on `Call.NONE` returns a response whose blocked SSE read does not abort on cross-thread `close()`

- **Angle:** `concurrency` / `robustness` (conformance of normative spec)
- **File & lines:**
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md:644` (`SSE-31`)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:1930-1932` (`SD-83`)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:3872` (§8.3 Breaking behaviour table)
- **Rule broken:**
  - `CLAUDE.md` ("Correctness comes first", "The spec is in charge") — internal contradiction between normative `SSE-31` (**MUST**), `TRANSPORT-33` (**SHOULD**, `spec-ledger.md:957`), `SEAM-13` (**SHOULD**, `spec-ledger.md:294`), and `SSE-32` (`docs/product-spec.md:584`).
- **Commit that added the text:** `0628735` (`docs: reach a returned nested call and a fast-path body on abort`).
- **Evidence / probe:**
  - `spec-ledger.md:644` (`SSE-31`): *"a close while a read is blocked in-flight MUST abort the response's exchange through its abort handle, never closing the buffer the reader is inside (IO-37), and the read surfaces as a read failure (an I/O error). **A response with no abort handle, which only a third-party transport called on the shared empty call (CALL-3) returns**, ends a blocked read only when that read returns."*
  - `system-design.md:3872` (§8.3): *"the read ends when it returns (a byte, the end, the idle read timeout), then releases; **a reference transport's response, or any the engine delivers, ends at once** (SD-83, SD-105, SSE-31)"*.
  - Verified against `spec-ledger.md:957` (`TRANSPORT-33 (SHOULD)`), `spec-ledger.md:294` (`SEAM-13 (SHOULD)`), and `docs/product-spec.md:584` (`SSE-32`):
    1. A `Response` constructed directly via `Response.builder()...build()` and passed to `response.readServerSentEvents()` (`SSE-32`) has **no abort handle**.
    2. A third-party transport run through `HttpPipeline` (so the engine **does** deliver the response and attach `Call` as the abort handle) is only **SHOULD** (`TRANSPORT-33`, `SEAM-13`) to register an `onAbort` hook. When it does not, `Call`'s hooks field is empty, so firing the abort handle aborts nothing and a blocked read **does not end at once** — it ends only when the read returns, contradicting both `SSE-31`'s "which only ..." clause and §8.3's "or any the engine delivers, ends at once".
- **Attempt to disprove:** Could `SSE-31` be read as assuming every pipeline transport registers an `onAbort` hook? No — `TRANSPORT-33` and `SEAM-13` deliberately use **SHOULD** (not **MUST**), because some third-party HTTP libraries have no per-call cancel API; and `SSE-32` accepts any `Response` with a body, including caller-built ones. Leaving "only a third-party transport called on the shared empty call" in normative `SSE-31` introduces a new spec contradiction on landing.
- **Smallest convergent fix:** Reword all three sites (`spec-ledger.md:644`, `system-design.md:1930-1932`, `system-design.md:3872`) to state the exact condition: a response with no abort hook — one built directly, or returned by a third-party transport that registered no abort hook (`TRANSPORT-33`) or was called on `Call.NONE` (`CALL-3`) — ends a blocked read only when that read returns (and in §8.3: *"a reference transport's response, or any from a transport that registered an abort hook on a pipeline call, ends at once"*).

---

### 3. `nit:` Plan §7 S4 stop-trigger still hardcodes `200 invocations` after Round 8 raised the two-level bound-call scenario to `350`

- **Angle:** `plan` (`verification-risk`) / `testing`
- **File & line:** `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md:1058` (table row `S4`, column `Stop / re-plan trigger`)
- **Rule broken:** `CLAUDE.md` ("Zero nits, zero flaws", "Derive counts; never maintain them") — prose count out of sync with §2.4 and design §10.9.
- **Commit that added the text:** `89ee3e6` (`docs: build the nested-call binding and land #553 as the docs pull request`); left stale by `eb6fc0e` (`docs: test the port floor, the yielding wait and nested bound calls`).
- **Evidence / probe:**
  - `grep -nE '350|175|interleavingTest' docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`:
    - Line 413 (§2.4): *"twelve scenarios at 200 invocations each, the two-level bound-call one at 350 ... (each plant's run is repeated with half its scenario's count, 100 or 175)"*
    - Line 947 (§4): *"each `interleavingTest` scenario's invocations down to twice the latest at which one of its own §10.9 plants fails"*
    - Line 1076 (§7 prose): *"about 2 s more with the two-level one at its 350"*
    - **Line 1058 (§7 table, S4 row):** *"a §10.9 plant survives its scenario's **200** invocations → its row is not counted, and its scenario is cut to the actors that row needs until the plant fails"*
- **Attempt to disprove:** Could "200" be read as applying only to the 11 other scenarios? No — the sentence says *"a §10.9 plant survives **its scenario's** 200 invocations"*, which directly contradicts the 12th scenario running 350 invocations.
- **Smallest convergent fix:** Delete `200` on line 1058: *"a §10.9 plant survives its scenario's invocations (§2.4) → its row is not counted..."*.

---

## Verification Matrix

| Cell / Area | Item Checked | Probe / Evidence | Verdict |
|---|---|---|---|
| **Cell 1: Concurrency & Robustness** | SD-45 nested-pipeline `onAbort` hook: outer retry/fail before delivery, outer abort before delivery, 2-level nesting (`outer → middle → inner`), race between `inner` commit/unregister and `outer` cancel | Traced all interleavings against SD-21, SD-27, SD-45, §B.20: next-attempt swap clears outer hook; 503 `response.close()` clears `innerCall.hooks`; `outer` cancel fires `H_nested` once (`innerCall.hooks` CAS to marker); 2-level chain `outerCall → H_middle → middleCall → H_inner → innerCall → H_transport` works for both abort and SSE close; cancel-vs-commit race covered because `outerCall.onAbort` finding marker runs hook immediately. | Pass |
| **Cell 1: Concurrency & Robustness** | SD-27 / SD-105 `Response.close()` handle release (pipeline calls & `Call.NONE`) | Read SD-27 lines 853–865 and SD-105 lines 2340–2344: `Response.close()` only specifies swapping `Call`'s hooks field, never clearing `Response`'s own internal handle field (leaks transport hook on `Call.NONE`, and `Call` on pipeline responses). | **`issue:` #1** |
| **Cell 1: Concurrency & Robustness** | SD-18 / SD-30 / SD-32 / SD-105 fast path 1 & 2 abort-handle attachment & allocation impact | Verified SD-18 (606–617), SD-30 (947), SD-32 (1058–1065), SD-105 (2340–2344), §6.2.3 (2672): both reference transports already build one hook per attempt and pass it to `ResponseAssembly` (0 extra bytes); `FakeHttpTransport` skips `ResponseAssembly`, keeping `empty` vs `bare` at 0 B; fast path 2 shares engine finish and attaches `Call`. | Pass |
| **Cell 1: Concurrency & Robustness** | SSE-31 wording vs `docs/product-spec.md`, `TRANSPORT-33` (SHOULD), `SSE-32` (`Response.builder()`) | Grepped `spec-ledger.md:294,644,957`, `docs/product-spec.md:583-584`, `system-design.md:1930,3872`: "only a third-party transport called on `Call.NONE`" and "or any the engine delivers, ends at once" omit caller-built `Response`s and third-party transports without `onAbort` under `TRANSPORT-33` (SHOULD). | **`issue:` #2** |
| **Cell 1: Concurrency & Robustness** | SD-52 committed side response owned by handler vs `CALL-7`, `ASYNC-20`, `CALL-4`, `CALL-14` | Checked `system-design.md:1385-1391`, `spec-ledger.md:858,862,869`, `docs/product-spec.md:918`: consistent (`call.send` returns a delivered response owned by the handler per `ASYNC-20`; body read bounded by idle read timeout per `CALL-4`). | Pass |
| **Cell 1: Concurrency & Robustness** | SD-26 / SD-27 / PIPE-59: deadline abort before driver sees interrupt; refused bound-call registration abort kind (call deadline vs cancel vs attempt deadline vs 2-level cascade) | Traced all four abort kinds against SD-21, SD-26, SD-27, PIPE-59: call deadline → `DeadlineExceededException`; cancel / ended parent → `InterruptedIOException`; attempt deadline leaves parent un-aborted so child registers and fails `checkBeforeSend` with retryable `NetworkException`; 2-level cascade/refusal holds in both orders. | Pass |
| **Cell 1: Concurrency & Robustness** | `testOnJdk21` one-carrier config (`parallelism=1`, `maxPoolSize=1`) & yielding wait row | Probed on OpenJDK 21.0.13 (`OneCarrierProbe`, `OneCarrierNoLatch`, `VThreadProbe`): `-Djdk.virtualThreadScheduler.parallelism=1 -Djdk.virtualThreadScheduler.maxPoolSize=1` runs cleanly; yielding wait finishes in 136 ms; non-yielding plant hangs 10/10 runs even without an internal latch; 10k virtual-thread `CyclicBarrier` races take 776 ms on 1 carrier; other `testOnJdk21` classes (`ForkTest`, `SidePipelineTest`, `PropagationTest`, `WaitsTest`, `UrlCorpusTest`) hold no monitors across waits and are unaffected. | Pass |
| **Cell 2: Testing & Verification-Risk** | Two-level Lincheck scenario (350 / 175) & JDK 8 `java.specification.version == "1.8"` guard across §10.9, §B.20, plan §2.4, S4 c9/c14, §4, §7 | Probed `~/.gradle/jdks/temurin-8-amd64-linux.2/bin/java -XshowSettings:properties -version`: `java.specification.version = 1.8` (`1.8.0_514`). Timing arithmetic (47–50 s + ~2 s → 50–70 s) and half-count (175 ≥ 171) consistent. Plan §7 line 1058 still says `200 invocations`. | **`nit:` #3** |
| **Cell 2: Testing & Verification-Risk** | `interleavingTest` lambda-update `git grep` check (`plan §2.4:409`, S4 Verify, §5 step 1) | Probed via `javap` on all 9 JDK 8 `java.util.concurrent.atomic.Atomic*` classes (exactly the 4 methods in the grep) and `javap -c -p` on `kotlin-stdlib-2.4.0.jar`'s `AtomicsKt__Atomics_jvmKt`: Kotlin's `update`/`fetchAndUpdate`/`updateAndFetch` are `inline` functions compiling to `get()` + `compareAndSet()` loops, so Lincheck instruments them. | Pass |
| **Cell 2: Testing & Verification-Risk** | Round 8 plants: port-0 (`R1`/`P1`/`§6.8`/`§6.10`/`§10.6`), `canSend` (`§10.3`/`§10.6`), `Call.NONE` SSE abort hook, yielding wait, nested-handle, refused-registration | Probed `PortProbe` on JDK 11 (`http://localhost:0/` → `URL.port=0`, `ConnectException`; `http://localhost:65536/` → `URI.port=65536`, `HttpClient.send` throws `IllegalArgumentException`). Verified every Round 8 plant fails its named test row and none is an equivalent mutant (`P1` shares `R1`'s link-resolution function and pins port handling via `:65536/`, while `R1` pins the floor via `:0/`). | Pass |
| **Cell 2: Testing & Verification-Risk** | Issue ledger Round 8 defect reproductions (#292, #294, #317, #325, #488) & §B.19 seventh clone | Inspected `AuthDescriptor.kt`, `AuthRequirement.kt`, `BearerTokenProvider.kt`, `RetryRecovery.kt`, `VirtualThreads.kt`, `MdcAwareExecutor.kt`, `ContextStoreTest.kt` at `a204323`: all five mechanisms and §B.19's description match the code. | Pass |
| **Cell 3: `r8Run` Claims** | M12, design §2.5, SD-87, plan §1.5, §2.4, S2 c5, S8 C2 vs live `sdk-shrink-test` at `a204323` | Probed live: `curl -sI https://dl.google.com/.../r8/9.1.31/r8-9.1.31.pom` → HTTP 200; `./gradlew :sdk-shrink-test:r8Run --rerun` (with scratch init script overriding the VM's 403 Maven Central mirror) → `BUILD SUCCESSFUL`, `SHRINK-SURVIVAL-OK`; probed `keep()` (`[]` on clean build) and R8 9.1.31 with `Request$RequestBuilder` → `Request$Builder` in `sdk-core.pro` (R8 exited 0 with `Info: Proguard configuration rule does not match anything`, shrunk app printed `SHRINK-SURVIVAL-OK`, confirming `keep()` is required); probed R8 9.1.31 on `CallSim` (`AtomicIntegerFieldUpdater` + `AtomicReferenceFieldUpdater`) both with and without `-dontobfuscate` (`AFUP-OK:1:ok` in both; R8 rewrites field names automatically when obfuscating). Note: `app-rules.pro` sets `-dontobfuscate`, so `r8Run` guards dead-code elimination rather than renaming; SD-87 accurately disclaims proving `org.slf4j.MDC` survives R8. | Pass |
