# Round 9 Review (design-r9 / plan-r6) — Design, Reuse, Performance, Developer Experience, Consistency

- **PR:** `dexpace/java-sdk` #553 (`docs: add the pipeline plugins system design and build plan`)
- **Tree reviewed:** detached worktree at `229f07a` (merging `origin/main` `d83be59` into PR #553 head `eb6fc0e`), Round 8 diff `4ade8be..eb6fc0e -- docs/superpowers/` (4 files, +331/−206 lines; 1,168 diff lines read in full).
- **Angles owned:** `design`, `reuse`, `performance`, `developer-experience`, `consistency`.
- **Probes directory:** `/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/de6944ae-a2d1-483a-841e-5f27d7ad09cb/scratch/r9/probes/reader-d/`

## Loaded Skills & Guidance

- `CLAUDE.md`
- `.claude/skills/java-sdk-reviewing-prs/SKILL.md`
- `.claude/skills/java-sdk-reviewing-prs/references/design.md`
- `.claude/skills/java-sdk-reviewing-prs/references/reuse.md`
- `.claude/skills/java-sdk-reviewing-prs/references/performance.md`
- `.claude/skills/java-sdk-reviewing-prs/references/developer-experience.md`
- `.claude/skills/java-sdk-reviewing-prs/references/consistency.md`
- `.claude/skills/java-sdk-designing-code/SKILL.md`
- `.claude/skills/java-sdk-checking-style/SKILL.md` and `references/departures.md`
- `.claude/skills/java-sdk-verifying-changes/SKILL.md`

---

## Findings Summary

- **`issue:`** 2 (F1, F2)
- **`nit:`** 1 (F3)
- **`question:`** 0
- **`suggestion:`** 0

---

## Findings

### F1 — `issue:` (`design`, `consistency`): `JdkHttpTransport.canSend(url)` omits the scheme check required by `TRANSPORT-38`

- **Files & lines:**
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:936-937` (SD-29)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:2851` (§6.3 table)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:4106` (§10.3 `HttpTransportContract` row) and `:4313` (§10.6 plant)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md:961` (`TRANSPORT-38` conformance)
- **Rule broken:** `references/consistency.md` §2 (every statement of a rule across `docs/` must agree; a disagreement is an `issue:`) and `TRANSPORT-38` (`spec-ledger.md:961`), which requires `canSend(url)` to return `false` for "a URL its `execute` would refuse before sending anything — one whose **scheme**, host or port its native client cannot address — and `true` for any other."
- **Commit that added the text:** `0628735` (`docs: reach a returned nested call and a fast-path body on abort`, confirmed via `git log -S'with a port of at most 65535'`, `git log -S'the URL adaptation succeeds and the port is at most 65535'`, and `git log -S'TRANSPORT-38 (MUST)'`).
- **Probe & output:**
  Executed `CanSendProbe.java` on OpenJDK 21.0.13 (`/usr/bin/java`) and `OkHttpCanSendProbe.java` against OkHttp 5.0.0 (`okhttp-jvm-5.0.0.jar`), plus inspected `Request.kt:172-175` (which accepts any `java.net.URL` without scheme filtering):
  ```text
  # CanSendProbe (OpenJDK 21.0.13)
  ftp://example.com/p?api_key=SECRET
    URI(scheme=ftp, host=example.com, port=-1)
    JDK_BUILDER_ERR(IllegalArgumentException: invalid URI scheme ftp)
  file://localhost/etc/hosts?api_key=SECRET
    URI(scheme=file, host=localhost, port=-1)
    JDK_BUILDER_ERR(IllegalArgumentException: invalid URI scheme file)
  http://localhost:0/p
    URI(scheme=http, host=localhost, port=0)
    JDK_BUILDER_OK

  # OkHttpCanSendProbe (OkHttp 5.0.0)
  ftp://example.com/p => NULL
  file://localhost/etc/hosts => NULL
  http://localhost:0/p => NULL
  ```
  SD-29 (`:930-937`) defines the JDK URL adaptation as rejecting only "a URL `java.net.URI` rejects, or one it reads with no host", and defines `JdkHttpTransport.canSend` as "the adaptation above succeeding with a port of at most 65535" (§6.3 `:2851`: "the URL adaptation succeeds and the port is at most 65535"). For `ftp://example.com/p` and `file://localhost/etc/hosts`, `url.toURI()` succeeds with a non-null `host` and `port == -1 <= 65535`, so the specified `JdkHttpTransport.canSend` returns `true` — yet `HttpRequest.newBuilder().uri(uri)` throws `IllegalArgumentException: invalid URI scheme ftp` / `file` before sending anything, whereas `OkHttpTransport.canSend` (`toHttpUrlOrNull()`) returns `false`. Neither §10.3's `canSend` contract row (`:4106`) nor `TRANSPORT-38`'s conformance (`spec-ledger.md:961`) includes a non-HTTP scheme such as `ftp://example.invalid/`, so the contract would not catch this divergence.
- **Disproof attempted:**
  1. Checked whether SD-29's "adaptation above" already checks `http`/`https` — no; it guards only `URISyntaxException` and `uri.host == null` (because JDK's `"invalid URI scheme"` does not quote the query string for M16).
  2. Checked whether `Request.Builder.url(URL)` rejects non-HTTP schemes — no (`Request.kt:172-175` stores `url` as-is).
  3. Checked whether Redirect (REDIR-31) and Paginator (PAGE-19) checking `http`/`https` first renders this moot — no; `HttpTransport.canSend(url)` is a public SPI method whose normative contract (`TRANSPORT-38`) explicitly names `scheme, host or port`.
  4. Checked port `0` on JDK — `HttpRequest.newBuilder().uri(URI("http://localhost:0/p"))` succeeds and `execute` attempts to connect (`NetworkException`), so `port <= 65535` (allowing `0` and `-1`) correctly matches JDK's `execute`.
- **Smallest convergent fix:**
  1. In SD-29 (`system-design.md:936-937`) and §6.3 (`system-design.md:2851`), add the `http`/`https` scheme condition to the JDK transport's `canSend` definition (e.g., "the adaptation above succeeding with an `http` or `https` scheme and a port of at most 65535").
  2. Add `ftp://example.invalid/` (a non-HTTP scheme with a valid host) to the `canSend` list in §10.3 (`system-design.md:4106`), `TRANSPORT-38`'s conformance (`spec-ledger.md:961`), and §10.6's `canSend` plant (`system-design.md:4313`, noting the JDK scheme check alongside its port check).

---

### F2 — `issue:` (`performance`, `consistency`): SD-27 *Rejected* `"saved 152 B"` is arithmetically inconsistent with M24 (`552 B` vs `384 B`) after SD-45's 16 B hook

- **Files & lines:**
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:895-898` (SD-27 *Rejected*)
  - Cross-checked against `M24` (`:229`), `SD-6` (`:438-440`), `M22` (`:227`), `SD-27` (`:861-862`), and `§B.18` (`:5235-5238`).
- **Rule broken:** `references/performance.md` §5 ("Hold each cost the change states or weighs to a run on an input where it can occur") and `references/consistency.md` §2 (internal disagreement between M24/SD-6 and SD-27 *Rejected*).
- **Commits:** `4ade8be` (`docs: bound and yield the engine's two waits that keep a flag`) added `which saved 152 B` (when M24 was 536 B vs 384 B); `f05240d` (`docs: make the CI-trim fallback work per interleaving scenario`) raised M24's nested call to `552 B` (+16 B for SD-45's hook) and updated SD-6's excesses (`280→296 B`, `120→136 B`); `cd1633c` (`docs: revise the design and plan during their eighth review`) inserted `in place of its registration (SD-45's hook only fires the handle of a response the nested call returned)` into SD-27 *Rejected* without updating `152 B`.
- **Probe & arithmetic proof:**
  - Main design (M24 `:229`, SD-6 `:438-440`): base nested call `368 B` + region table `168 B` + SD-45 post-delivery `onAbort` hook `16 B` = **`552 B`** (`552 - (96 + 160) = 296 B`, `552 - (96 + 320) = 136 B` — both verified exact).
  - Pre-Round 8 difference: `536 - 384 = 152 B`.
  - Post-Round 8 difference against `552 B`:
    - **Case 1 (one combined `onAbort` hook, never removed — what M24's `384 B` measured in §B.18 `:5237-5238`):** `368 + 16 = 384 B`. If that single hook cancels an in-flight nested call and fires the delivered attempt's hooks once committed (replacing both the registration and SD-45's separate hook), the saving is `552 - 384 = 168 B` (the entire region table), not `152 B`.
    - **Case 2 (two hooks: in-flight cancel hook in place of registration, plus SD-45's separate post-delivery hook — what `cd1633c`'s parenthetical implies):** SD-27 (`:861-864`) has no single-hook removal on `Call`'s CAS hook field (`empty → first hook → copy-on-write Runnable[]`), and M22 (`:227`) measured that registering a second hook adds a `24 B` `Runnable[]`. Thus two hooks cost `368 + 16 + 16 + 24 = 424 B` (not M24's `384 B`), saving `552 - 424 = 128 B`, not `152 B`.
  - Under neither interpretation is the saving `152 B`.
- **Disproof attempted:**
  1. Checked whether the outer attempt could remove the first hook before registering SD-45's hook — no; SD-27 (`:861-864`) clears the hook field only on next attempt start or delivered response close, and §B.18 (`:5238`) specifies "never removed".
  2. Checked whether M24's `384 B` already included a second hook — no; `368 + 16 = 384 B` (one 16 B hook).
- **Smallest convergent fix:** Reword SD-27 *Rejected* (`system-design.md:895-898`) to reflect Case 1 (one combined `onAbort` hook on the outer attempt replacing both the registration and SD-45's separate hook, matching M24's existing `384 B` measurement without needing a new JMH run) and update `152 B` → `168 B` (`552 − 384 = 168 B`).

---

### F3 — `nit:` (`consistency`): Two stale `"200 invocations"` references remain in `implementation-plan.md` after raising the two-level bound-call scenario to `350`

- **Files & lines:**
  - `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md:1058` (§7 risk table, S4 row): `a §10.9 plant survives its scenario's 200 invocations → its row is not counted, and its scenario is cut to the actors that row needs until the plant fails`
  - `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md:1122` (§8 Decisions): `the task's name, its 200 invocations per scenario, and S4 commits 9 and 14 as the commits carrying design §10.9's rows`
- **Rule broken:** `references/consistency.md` §2 (every statement of a rule across `docs/` must agree; plan §2.4 `:413`, §7 `:1075-1076`, design §10.9 `:4518`, and design §11 `:4567` all state 200 for eleven scenarios and 350 for the two-level bound-call scenario).
- **Commits:** Added in `89ee3e6` (`docs: build the nested-call binding and land #553 as the docs pull request`); missed when `8d0cc1a` / `eb6fc0e` raised the two-level bound-call scenario to 350 invocations.
- **Probe & output:**
  `grep_checks.txt` (`200_invocations_twelve` sweep over all 4 docs):
  - `implementation-plan.md:413`: `twelve scenarios at 200 invocations each, the two-level bound-call one at 350`
  - `implementation-plan.md:1058`: `a §10.9 plant survives its scenario's 200 invocations` (stale)
  - `implementation-plan.md:1075-1076`: `twelve scenarios, which took 47–50 s at 200 invocations each ... about 2 s more with the two-level one at its 350`
  - `implementation-plan.md:1122`: `its 200 invocations per scenario` (stale)
- **Disproof attempted:** Checked whether §8 `:1122` is a historical changelog rather than current spec — no; §8's intro (`:1090`) states "Decided here, where the design is silent (each also stated at its place above)", and §7 `:1058` is an active S4 fallback trigger.
- **Smallest convergent fix:** Reword `:1058` `"its scenario's 200 invocations"` → `"its scenario's invocation budget"` and `:1122` `"its 200 invocations per scenario"` → `"its invocation budgets"` (avoiding duplicated numbers per `CLAUDE.md` "Derive counts; never maintain them").

---

## Checked & Cleared (Disproved Candidates)

1. **SD-45 16 B hook reference equivalence (M24 vs §B.18):** M24 (`:229`) notes the prototype held the nested response while SD-45 holds the nested call ("one reference either way"), and §B.18 (`:5236-5237`) accurately reports what the prototype held. Both are 1-reference lambdas (12 B header + 4 B compressed oop = 16 B). SD-6 excesses (`552 - 256 = 296 B`, `552 - 416 = 136 B`) are exact.
2. **M22 / SD-18 / SD-105 (`Call.NONE` abort hook on fast path 1):** On the gate's `FakeHttpTransport`, `bare` and `empty` use the fake's pre-built hook and neither calls `ResponseAssembly` (and writing into `Response`'s existing internal abort-handle field allocates 0 B), so `empty` remains `0 B` over `bare`. On real transports (`OkHttpTransport`, `JdkHttpTransport`), both `bare` (`execute(request)`) and `empty` (`pipeline.send(request)`) call `execute(request, Call.NONE)` and already allocate the transport's single `onAbort` hook (SD-30, SD-32), so fast path 1 still adds `0 B` beyond the transport's own (§6.2.3 table). No contradiction.
3. **CI time arithmetic & per-scenario trim fallback:** Prototype 47–50 s + ~2 s (`6.7–7.2 s` vs `4.8–4.9 s` in §B.20 `:5430`) = 49–52 s; Gradle task under load 50–70 s (`20 calls: 105.5 s @100, 175.6 s @1000` in §2.4 `:419-420` → ~56–68 s for 11×200 + 1×350); 20–45 s pre-`interleavingTest` + 50–70 s = 70–115 s ("about 1 to 2 minutes"); base median `163 + 70..115 = 233..278 s` ("some 235–280 s"); base slowest `280 + 70..115 = 350..395 s` ("350–395 s"), under 480 s trigger and 600 s limit. Per-scenario trim fallback matches across design §11 (`:4567`) and plan §4 (`:948`).
4. **Appendix B.20 `"the fifteen scenarios"` (`system-design.md:5414`):** Checked `pr-553-evidence/reviews/design-r8-concurrency-robustness.md:12` — the `lin8` prototype indeed ran 15 scenarios (`textrule-8.log`: 15 clean at 200). Not a typo.
5. **Wrapped line `0. Its eight ...` (`system-design.md:5083`, from `e32a1fe`):** Flagged by `moved-prose`'s regex, but under CommonMark/GFM §5.2 only an ordered list starting with `1.` can interrupt a paragraph; `0.` does not render as a list. Not a defect.
6. **Markdown tables & Round 8 prose hygiene:** Automated check across all 4 documents found 0 broken markdown tables (all pipe column counts match headers), 0 stale `"five credential/leak"` counts after `d31ad72`'s 5→7 update, and no new jargon or redundant bloat in Round 8 hunks.

---

## Review Matrix

| Angle / Cell | Subject | Check / Probe | Result |
|---|---|---|---|
| **Cell 1 (Diff read)** | `4ade8be..eb6fc0e -- docs/superpowers/` (1,168 lines, 4 docs) | Read every hunk in full + surrounding sections (`SD-6`, `SD-18`, `SD-27`, `SD-29`, `SD-30`, `SD-32`, `SD-45`, `SD-59`, `SD-105`, `§6.2.3`, `§6.3`, `§B.20`, plan `§2.4`, `§4`, `§7`, `§8`) | Complete |
| **Design** | `HttpTransport.canSend(url: URL): Boolean` vs alternatives (core-wide `URI.host` rejection, post-`execute` catch) | Weighed alternatives (`SD-59`, `TRANSPORT-38`); probed JDK 21 `HttpRequest.newBuilder().uri(...)` & OkHttp 5 `HttpUrl.parse(...)` | Mechanism is simplest correct choice, **except F1** (JDK `canSend` omits `http`/`https` scheme check) |
| **Design** | SD-45 post-delivery hook & SD-105 `Call.NONE` abort hook | Traced ownership across `SD-18`, `SD-27`, `SD-30`, `SD-32`, `SD-45`, `SD-105`, `SSE-31` | Clean, single-field attachment on `Response` with no body wrapping |
| **Reuse** | `HttpTransport.canSend`, `ResponseAssembly`, `OutboundHeaderPolicy` | Checked `sdk-transport-jdkhttp/internal/RequestAdapter.kt`, `sdk-transport-okhttp/internal/RequestAdapter.kt`, `OkHttpTransport.kt`; verified each transport reuses its own URL parse/adaptation | Good reuse (once F1's scheme check is in JDK's URL check / `canSend`) |
| **Performance** | M24 / SD-6 / SD-27 *Rejected* / §B.18 allocation math | Verified `552 − 256 = 296`, `552 − 416 = 136`, SD-45 16 B 1-ref hook; checked SD-27 *Rejected* `152 B` against `552 B` & M22's `24 B` `Runnable[]` | **F2** (`152 B` inconsistent under both 1-hook and 2-hook readings) |
| **Performance** | M22 / SD-18 / SD-105 fast path 1 (`Call.NONE`) + `canSend` off hot path | Traced `FakeHttpTransport` and real transports; verified `canSend` is only called on redirects and `rel="next"` links | Pass (0 B added on hot path / fast path 1) |
| **Performance** | CI time arithmetic & per-scenario trim fallback | Re-derived all sums (`47–50 + 2`, `50–70`, `235–280`, `350–395`, `480`) and grepped all `200`/`350`/`twelve` sites | Arithmetic clean; **F3** (2 stale `"200 invocations"` sites in plan) |
| **Developer Experience** | `canSend(url: URL): Boolean` naming, placement, default, KDoc; Round 8 prose clarity | Grepped boolean predicates in `sdk-core` (`canHandle`, `canLog`, `allowsAnonymous`, `shouldRedirect`, `shouldRetry`); checked `HttpClient.kt` & `AsyncHttpClient.kt`; ran markdown table & block-markup linter | Naming (`canSend`), placement (`HttpTransport`, default `true`), and prose quality pass; 0 broken tables or wrapped-list bugs |
| **Consistency** | Cross-doc agreement across design, issue ledger, spec ledger, implementation plan | Swept `canSend`, `TRANSPORT-38`, `152/552/536/384 B`, `200`/`350`/`twelve`, `Call.NONE`, `SD-45`, `SD-105`, `five (credential\|leak)` | Caught **F1**, **F2**, **F3** |

## Unreached Cells

- **Styleguide chapter files (`styleguide/kotlin/*.md`):** The `styleguide` git submodule is not initialized in this detached worktree; no Kotlin source files are modified by PR #553, so Kotlin style/DX review relied on `.claude/skills/java-sdk-checking-style/references/departures.md`, `CLAUDE.md`, and direct comparison against `sdk-core/src/main/kotlin`.
- **Live engine JMH & `r8Run`:** Unreachable in this docs-only PR (no engine code exists before S4; Google Maven is blocked offline).

## Skill Feedback (`CLAUDE.md` "Skills")

- `java-sdk-reviewing-prs` (`design.md`, `reuse.md`, `performance.md`, `developer-experience.md`, `consistency.md`), `java-sdk-designing-code`, `java-sdk-checking-style`, and `java-sdk-verifying-changes` all worked well and directly drove F1–F3.
- Minor note on `references/developer-experience.md#moved-prose`: its `awk` probe pattern `^ ? ? ?([-*] |[0-9]+\. |>|#+ |-+ *$|=+ *$)` matches `[0-9]+\. ` for any digit (including `0. `), whereas CommonMark/GFM only allows `1. ` to interrupt a paragraph, producing a false positive on `system-design.md:5083`.
