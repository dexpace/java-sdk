# Round 9 Review Report — Contract, Correctness, Conformance & Security

- **PR:** `dexpace/java-sdk` PR #553 (`docs: add the pipeline plugins system design and build plan`)
- **Reviewed tree:** detached HEAD `229f07a` (merges `origin/main` `d83be59` into PR #553 head `eb6fc0e`; `git diff --stat a204323..HEAD -- 'sdk-*/'` is empty)
- **Angles owned:** `contract`, `correctness`, `conformance`, `security`
- **Documents reviewed:**
  1. `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`
  2. `docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md`
  3. `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md`
  4. `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`

## Loaded Skills & Rules

- `CLAUDE.md`
- `.claude/skills/java-sdk-reviewing-prs/SKILL.md`
- `.claude/skills/java-sdk-reviewing-prs/references/contract.md`
- `.claude/skills/java-sdk-reviewing-prs/references/correctness.md`
- `.claude/skills/java-sdk-reviewing-prs/references/conformance.md`
- `.claude/skills/java-sdk-changing-the-public-api/SKILL.md`
- `.claude/skills/java-sdk-verifying-changes/SKILL.md`

*Skill feedback (`CLAUDE.md` §Skills):* The loaded skills helped structure the review around executable differential probes (Kotlin 2.4.0 + JDK 8 SAM verification, JDK 11/21 `HttpRequestBuilderImpl.checkURI` bytecode inspection, OkHttp 5.0.0 vs. `java.net.http.HttpClient` URL matrices, and multi-JDK `URL`/`URI` resolution probes) rather than reading prose claims in isolation. No factual errors or gaps were encountered in the loaded skills for this task.

---

## Finding Counts

- `issue:` **2**
- `nit:` **0**
- `question:` **0**
- `suggestion:` **1**

---

## Findings

### 1. `issue:` JDK `canSend(URL)` specification omits the `http`/`https` scheme check, violating `TRANSPORT-38` (MUST)

- **Angles:** `contract`, `correctness`, `conformance`
- **Files & lines:**
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`:
    - SD-29 lines 930–937 ("The JDK transport adapts the URL itself before handing it over: a URL `java.net.URI` rejects, or one it reads with no host (a non-ASCII host, two `@`), fails with `IllegalArgumentException` … the JDK transport's is the adaptation above succeeding with a port of at most 65535, which its client otherwise refuses at send (TRANSPORT-38).")
    - §6.3 line 2851 (`canSend` row: "the URL adaptation succeeds and the port is at most 65535 (SD-29)")
    - §10.3 line 4106 (`canSend` contract row omits any non-`http`/`https` scheme)
    - §10.6 line 4313 (`TRANSPORT-38` mutation plant omits a scheme-check plant)
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md`:
    - `TRANSPORT-38` line 961 (*Conformance:* clause omits a non-`http`/`https` scheme even though the MUST names "one whose scheme, host or port its native client cannot address")
- **Rule broken:**
  - `TRANSPORT-38` (MUST) in `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md:961`: *"A transport's `canSend(url)` MUST return `false` for a URL its `execute` would refuse before sending anything — one whose **scheme**, host or port its native client cannot address — and `true` for any other"*.
  - `CLAUDE.md` ("Correctness comes first", "Verify by executing") and `.claude/skills/java-sdk-reviewing-prs/references/conformance.md` (every case named by a requirement must be tested by its conformance clause).
- **Provenance commit:** `8d0cc1a` (`docs: ask the transport whether it can send a link target`).
- **Probe & output:**
  1. Disassembly of OpenJDK 11.0.33 and 21.0.13 `jdk.internal.net.http.HttpRequestBuilderImpl.checkURI(URI)` (`javap -c -p`):
     - Checks `uri.getScheme() != null` and `scheme.toLowerCase(Locale.US)` equals `"https"` or `"http"`, else throws `IllegalArgumentException("invalid URI scheme " + scheme)`.
     - Only then checks `uri.getHost() != null`, else throws `IllegalArgumentException("unsupported URI " + uri)`.
  2. Live differential probes (`ProbeTransportCanSend` and `ProbeEdgeUrls`, run on JDK 11.0.33 and JDK 21.0.13 against `okhttp-jvm-5.0.0.jar`, outputs in `probes/reader-c/probe_jdk11.txt`, `probe_jdk21.txt`, `edge_jdk11.txt`, `edge_jdk21.txt`):
     - `ftp://example.invalid/`:
       - `URL.toURI()` succeeds: `scheme=ftp host=example.invalid port=-1` (non-null host, port ≤ 65535 → SD-29/§6.3 JDK `canSend` returns **`true`**).
       - `HttpRequest.newBuilder().uri(uri).build()` throws **`IllegalArgumentException: invalid URI scheme ftp`**.
       - `OkHttp`: `HttpUrl.parse(ext)` returns `null` (`canSend == false`); `Request.Builder().url(ext)` throws `IllegalArgumentException: Expected URL scheme 'http' or 'https' but was 'ftp'`.
     - `file://localhost/etc/hosts`:
       - `URL.toURI()` succeeds: `scheme=file host=localhost port=-1` (non-null host, port ≤ 65535 → SD-29/§6.3 JDK `canSend` returns **`true`**).
       - `HttpRequest.newBuilder().uri(uri).build()` throws **`IllegalArgumentException: invalid URI scheme file`**.
       - `OkHttp`: `HttpUrl.parse(ext)` returns `null` (`canSend == false`).
     - `HTTP://LOCALHOST:80/`: both JDK `checkURI` and OkHttp accept uppercase `HTTP`/`HTTPS` case-insensitively.
- **Attempt to disprove:**
  - *Does `Request.Builder` reject non-`http`/`https` schemes so `execute` never receives them?* No — inspected `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/request/Request.kt:138-175`: `Request.Builder.url(...)` only wraps `URL(url)` / `uri.toURL()` and accepts `ftp://` and `file://`, and SD-29 line 938 explicitly defers `Request.url` validation to #256. Furthermore, `HttpTransport.canSend(url: URL)` is a public SPI method callable with any `java.net.URL`, and `TRANSPORT-38` explicitly includes scheme refusal in its MUST.
  - *Could "the URL adaptation succeeds" implicitly cover `HttpRequest.newBuilder().uri(uri)`?* No — SD-29 lines 930–933 explicitly define the JDK transport's own adaptation *before* handing the URI to `HttpRequest.newBuilder` as only catching `java.net.URI` rejection and `uri.host == null`, and §10.3 line 4106 / §10.6 line 4313 neither test a non-`http`/`https` scheme nor plant dropping the scheme check.
- **Smallest convergent fix:**
  1. In design SD-29 (lines 936–937) and §6.3 (line 2851), add the scheme check to the JDK transport's `canSend` (and URL adaptation): scheme `http` or `https` (ASCII case-insensitive), `url.toURI()` succeeds with non-null `host`, and `port <= 65535`.
  2. Add `ftp://example.invalid/` (or `file://localhost/etc/hosts`) to §10.3 line 4106 (`HttpTransportContract` `canSend` row), `TRANSPORT-38`'s *Conformance:* clause (spec ledger line 961), and §10.6 line 4313 (`TRANSPORT-38` JDK mutation plant: dropping the scheme check).

---

### 2. `issue:` Contradictory userinfo-stripping vs. origin-check order for paginator `rel="next"` links breaks either §10.5's two-`@` security cells or §10.5's `é@` lambda-`Sender` row and §10.6's mutation plant

- **Angles:** `correctness`, `conformance`, `security`
- **Files & lines:**
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`:
    - SD-44 lines 1259–1260 ("The paginator itself also builds a page whose origin (SD-40) differs from the initial request's, or that has none, without the `SecretCheck.BUILT_IN_HEADERS` headers and without userinfo (SD-41's reading of it)")
    - SD-59 lines 1586–1588 ("or when, once its userinfo is removed (REDIR-12; SD-44 for a next link), its `URL.host` is empty …")
    - §8.3 line 3878 ("and a two-`@` one reaches `api.example` as its own, trusted URL, Redirect and the paginator removing the userinfo first (REDIR-12, SD-44)")
    - §10.5 line 4168 ("while Redirect and the paginator send no request for the `\` one (`URI` refuses it, SD-59) and remove the two-`@` userinfo first (REDIR-12, SD-44), so that hop reaches the check as A's own URL, trusted"), paired with line 4172 ("a request to a trusted origin carries what the caller, Auth and the handlers put on it, on any scheme (TRUST-4)")
    - §10.5 line 4197 (`Paginator over a lambda Sender`: "a next link `https://é@<A>/p2` (no origin, SD-40): the request the lambda receives carries no `Authorization` (the paginator's own strip, which nothing behind a lambda backs)")
    - §10.6 line 4289 ("The paginator strips userinfo and judges origins through SD-40's and SD-41's functions | … compare its origin by `URL.host` | … the `é@` link's request carries `Authorization` (second)")
  - `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md`:
    - `PAGE-23` line 620 & `PAGE-37` line 935 ("except that a next URL whose origin differs from the initial request's (TRUST-1's comparison), or that has none, drops `Authorization`, `Proxy-Authorization`, `Cookie` and any userinfo")
  - `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`:
    - S8 P1 line 862 (`plant "No origin for an authority outside RFC 3986" (the §10.5 lambda-Sender row's é@ link)`)
- **Rule broken:**
  - `CLAUDE.md` ("Correctness comes first") and `.claude/skills/java-sdk-reviewing-prs/references/correctness.md`: two required behaviours of the paginator contradict each other so no implementation can pass both suites.
- **Provenance commit:** `ebe17d1` (`docs: revise the design, ledgers and plan during the sixth review`).
- **Probe & output:**
  - `ProbeEacute` run on JDK 8u514, JDK 11.0.33, and JDK 21.0.13 (identical on all three):
    ```text
    https://é@api.example/p2 -> URL.host='api.example' URL.userInfo='é' URL.auth='é@api.example' URI.host=api.example URI.userInfo=é
    https://u@x:S3CR3T@api.example/p2 -> URL.host='' URL.userInfo='null' URL.auth='u@x:S3CR3T@api.example' URI.host=null URI.userInfo=null
    https://u:S3CR3T@api.example/p2 -> URL.host='api.example' URL.userInfo='u:S3CR3T' URL.auth='u:S3CR3T@api.example' URI.host=api.example URI.userInfo=u:S3CR3T
    ```
  - For both `https://é@<A>/p2` and `https://u@x:S3CR3T@<A>/p2`, the *only* TRUST-1/SD-40 "no origin" condition lies in the userinfo prefix before the last `@`; stripping userinfo via SD-41 turns both into `https://<A>/p2`, whose origin is `<A>` (same-origin).
  - **Order A — strip userinfo before paginator origin check (per §8.3 line 3878, §10.5 line 4168, SD-59 line 1586):** `https://é@<A>/p2` is stripped to `https://<A>/p2` before SD-44 checks `Origin`. `Origin` sees same-origin `<A>` and preserves `Authorization` → §10.5 line 4197 (`Paginator over a lambda Sender`), §10.6 line 4289 (second plant), and plan S8 P1's plant `"No origin for an authority outside RFC 3986"` all **fail**.
  - **Order B — check `Origin` on the resolved link before stripping userinfo (per SD-44, PAGE-23, PAGE-37, §10.5 line 4197):** `https://é@<A>/p2` has no origin so the paginator drops `Authorization` and userinfo (§10.5 line 4197 passes). However, `https://u@x:S3CR3T@<A>/p2` *also* has no origin under TRUST-1, so the paginator drops `Authorization`, `Proxy-Authorization`, `Cookie`, and userinfo before sending `https://<A>/p2` to `HttpPipeline`. In the §10.5 parameterised security suite, cells `(caller-set Authorization | caller-set Cookie | caller-set Proxy-Authorization) × paginator rel="next" × two-@ on A` reach A *without* those caller-set headers, failing §10.5 line 4172 ("a request to a trusted origin carries what the caller, Auth and the handlers put on it") and contradicting §10.5 line 4168 and §8.3 line 3878.
- **Attempt to disprove:**
  - *Could the shared link resolver strip userinfo only for PAGE-19's empty-host/port/`canSend` check and return the unstripped URL to the paginator (while returning the stripped URL to Redirect per REDIR-12)?* That is Order B above: it preserves §10.5 line 4197, but still causes `Paginator` to drop caller-set `Authorization`/`Cookie`/`Proxy-Authorization` on a two-`@` link to A, contradicting §10.5 line 4168+4172 and §8.3 line 3878.
  - *Does TRUST-1 / SD-40 distinguish `é@` from two `@`?* No — both fail the single RFC 3986 authority / empty-host check and produce "no origin".
- **Smallest convergent fix:**
  - Keep **Order B** for the paginator (matching SD-44, PAGE-23, PAGE-37, §10.5 line 4197, and §10.6 line 4289): the shared resolver validates host/port/`canSend` after userinfo removal, Redirect strips userinfo before origin judgement (REDIR-12), while the paginator judges `Origin` on the resolved URL *before* stripping headers + userinfo (SD-44). Narrow §8.3 line 3878 and §10.5 line 4168 to state that Redirect removes two-`@` userinfo first so the hop stays trusted, whereas the paginator sees no origin on a two-`@` link, drops built-in secret headers + userinfo, and sends `https://A/p2` (which `HttpPipeline` then treats as trusted for Auth and other registered secrets, while caller-set built-in headers were dropped).
  - *(Alternative: adopt **Order A** — strip userinfo unconditionally on resolved next links as REDIR-12 does, update SD-44/PAGE-23/PAGE-37 accordingly, and replace `https://é@<A>/p2` in §10.5 line 4197, §10.6 line 4289, and plan S8 P1 with `https://ıbm.example/p2` on `https://ibm.example`, where the non-ASCII character is in the host rather than userinfo.)*

---

### 3. `suggestion:` Use `url.toExternalForm().toHttpUrl()` in `OkHttpTransport`'s `RequestAdapter.adapt` instead of `Request.Builder().url(String)`

- **Angle:** `contract`, `correctness`
- **File & line:** `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:935-936` (SD-29) and `sdk-transport-okhttp/.../RequestAdapter.kt:79`
- **Evidence:** `javap -c 'okhttp3.Request$Builder'` on `okhttp-jvm-5.0.0.jar` shows `Request.Builder.url(String)` invokes `canonicalUrl(String)` (which rewrites `ws:`/`wss:` to `http:`/`https:`) before `HttpUrl.Companion.get(String)`, whereas `toHttpUrlOrNull()` does not rewrite `ws:`/`wss:`. Stock `java.net.URL` rejects `ws:`/`wss:` (`MalformedURLException`), so this only diverges if a JVM registers a custom `URLStreamHandler` for `ws`/`wss`. Calling `toHttpUrl()` directly in `RequestAdapter.adapt` guarantees `canSend` (`toHttpUrlOrNull() != null`) and `execute` share the exact same parser even under custom handlers. (No defect on standard JDK handlers; suggestion only.)

---

## Verification Matrix

### Cell 1 — `HttpTransport.canSend(URL)` & `TRANSPORT-38` (Contract, Java 8/Kotlin 2.4.0, OkHttp 5.0.0 vs. JDK 11/21)

| Surface / Input class | Expected (`TRANSPORT-38`, SD-29, §6.3, §8.1–8.2) | Probe & result | Verdict |
|---|---|---|---|
| `public fun interface HttpTransport : AutoCloseable` (5 members: 1 abstract, 4 defaults) under Kotlin 2.4.0 (`-Xexplicit-api=strict -Werror -jvm-target 1.8 -jvm-default=no-compatibility`) + Java 8 caller | Compiles cleanly, `major version: 52`, no `$DefaultImpls`, SAM lambda in Kotlin & Java 8, `canSend` default `true` | `K2JVMCompiler` 2.4.0 exit 0; no `$DefaultImpls`; `javap -v` → `major version: 52`; JDK 8u514 `javac` + `java` `Java8CallerProbe` → `r1=true r2=true can=true async=null customHttps=true customHttp=false` | **PASS** |
| §8.1 / §8.2 API impact for `canSend(URL)` | Listed in `sdk-transport-okhttp`/`sdk-transport-jdkhttp` dump summary; default on new SPI `HttpTransport` adds no implementer break | Checked §8.1 line 3808, §8.2 line 3823, `sdk-core/api/sdk-core.api:271-280` | **PASS** |
| Non-`http`/`https` schemes (`ftp://example.invalid/`, `file://localhost/etc/hosts`) | `TRANSPORT-38`: `canSend == false` on both transports, matching `execute` throwing `IllegalArgumentException` | OkHttp: `toHttpUrlOrNull() == null` & `build` throws IAE. **JDK**: `url.toURI()` succeeds (`host != null`, `port == -1 <= 65535`), so SD-29/§6.3 `canSend` returns **`true`**, while `HttpRequestBuilderImpl.checkURI` throws `IllegalArgumentException: invalid URI scheme ftp`/`file` (JDK 11.0.33 & 21.0.13) | **ISSUE (#1)** |
| `http://my_host.invalid:80/`, `http://ex%61mple.invalid:80/`, `http://bücher.invalid:80/`, `http://a.1b:80/` | OkHttp `canSend=true` (reaches network); JDK `canSend=false` (`URI.host == null`, throws IAE) | Probed on OkHttp 5.0.0, JDK 11.0.33 & 21.0.13: exact match | **PASS** |
| `http://[fe80::1%25lo]:80/`, `http://[fe80::1%lo]:80/`, 64-char label `.invalid` | OkHttp `canSend=false` (`toHttpUrlOrNull() == null`, throws IAE); JDK `canSend=true` (reaches network, `ConnectException`) | Probed on OkHttp 5.0.0, JDK 11.0.33 & 21.0.13 (direct & proxy): exact match | **PASS** |
| Port 65535 vs 65536 (`http://localhost:65535/`, `http://localhost:65536/`, `http://[::1]:65536/`) | 65535: both `canSend=true` (`ConnectException`); 65536: both `canSend=false` (both throw IAE: OkHttp `Invalid URL port`, JDK `port out of range:65536`, direct & proxy) | Probed on OkHttp 5.0.0, JDK 11.0.33 & 21.0.13: exact match | **PASS** |
| Port 0 (`http://localhost:0/`, `https://localhost:0/`, `http://[::1]:0/`) | OkHttp `canSend=false` (IAE); JDK `canSend=true` (`ConnectException` → `NetworkException`, not IAE); SD-59 refuses port 0 independently | Probed on OkHttp 5.0.0, JDK 11.0.33 & 21.0.13: exact match | **PASS** |
| Query `[` `]` (`?page[number]=2`), non-ASCII path/query (`/café`, `?q=café`), path `[` `]` (`/a[b]`), spaces (`?q=a b`), bad `%ZZ`, empty host (`http:///path`), two-`@` (`http://u@x:planted@localhost:80/p`), no-authority (`http:/u:planted@localhost:80/p`) | `canSend` matches `execute` IAE on each transport | Probed on OkHttp 5.0.0, JDK 11.0.33 & 21.0.13: exact match on every case (`?page[number]=2` and `/café` accepted by both; `/a[b]`, `?q=a b`, `?q=%ZZ`, empty host, two-`@`, no-authority refused by JDK `toURI()`/`host==null` and accepted by OkHttp) | **PASS** |

### Cell 2 — Conformance & Security (`SD-59`, `REDIR-18`, `PAGE-19`, `TRUST-8`, `PIPE-59`, `SSE-31`, `SD-30`, `SD-92`, `SD-94`, `§8.2`, `§8.3`, `§10.3`, `§10.5`)

| Surface / Check | Expected | Probe / Verification | Verdict |
|---|---|---|---|
| M13 Lookalike host (`§10.5` line 4195: `https://ıbm.example`, `https://İbm.example`) | OkHttp `toHttpUrlOrNull()` non-null (`xn--bm-gpa.example`, `xn--ibm-8dc.example`); JDK `URI.host == null`; SD-40 untrusted (no origin), `SecretStripped` raised | Probed on OkHttp 5.0.0 & JDK 11/21 (`probe_jdk11.txt` lines 100–113): `HttpUrl.parse` returns `https://xn--bm-gpa.example/` and `https://xn--ibm-8dc.example/`; §10.5 row accurate | **PASS** |
| Paginator userinfo-strip vs. origin-check order (`SD-44`, `SD-59`, `PAGE-19`, `PAGE-23`, `PAGE-37`, `§8.3` line 3878, `§10.5` lines 4168 & 4197, `§10.6` line 4289, Plan S8 P1) | Consistent order across all specs & tests for `https://é@<A>/p2` and `https://u@x:S3CR3T@<A>/p2` | Probed `ProbeEacute` on JDK 8u514, 11.0.33, 21.0.13: both accepted by `URL`/`URI`; stripping userinfo first fails §10.5 line 4197 & §10.6 line 4289; checking origin first fails §10.5 line 4168+4172 & contradicts §8.3 line 3878 | **ISSUE (#2)** |
| Redirect & Paginator with `HttpPipeline`, `Sender.of`, `asTransport()`, delegating transport, non-`HttpPipeline` `Sender` | `Sender.of` builds `HttpPipeline`; `asTransport().canSend` delegates to inner transport; delegating transports pass `call` (SEAM-11) and `canSend` (TRANSPORT-38); non-`HttpPipeline` `Sender` not asked (SD-59) | Cross-checked design SD-15, SD-29, SD-45, SD-59, §6.3, spec ledger `SEAM-11`, `TRUST-8`, `PAGE-19`, `TRANSPORT-38` | **PASS** |
| 7 credential leaks (M13, M15, M16, M17×2, M19, raw `Location` record) & SD-30 OkHttp connect `InterruptedException` across all 4 docs | Consistent count (7 leaks, 4 in core), filing channel, Route A/B sites, `Closes` lines, and S5/S6 reproductions | Checked design SD-30, SD-92, SD-94, §8.3, §10.3; issue ledger lines 83–122, 658, 785–794, 817; spec ledger `REDIR-28` & contradiction 27; plan §1.3, §1.4, S5 commits 2–3 & exit, S6 R1; `rg` confirmed zero stale "five leak" / "three in core" counts; verified `OkHttpTransport.kt:113-118` at `229f07a` catches only `IOException` | **PASS** |
| `SSE-31`, `PIPE-59`, `TRUST-8`, `REDIR-18`, `PAGE-19` & Round 8 `§8.2`/`§8.3` rows against `a204323` | Accurate descriptions of `a204323` and consistent across design, spec ledger, and plan | Verified `git diff a204323..HEAD -- 'sdk-*/'` empty; verified `JdkHttpTransport.kt`, `OkHttpTransport.kt`, `RequestAdapter.kt`, `Request.kt`, and `docs/product-spec.md` rows against Round 8 diff (`b765263^..eb6fc0e`) | **PASS** |

---

## Probe Artifacts

All probe sources and raw outputs are saved under:
`/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/de6944ae-a2d1-483a-841e-5f27d7ad09cb/scratch/r9/probes/reader-c/`

- `HttpTransportProbe.kt`, `Java8CallerProbe.java`, `spi_out/` (Kotlin 2.4.0 + JDK 8u514 SPI/SAM verification)
- `ProbeTransportCanSend.java`, `probe_jdk11.txt`, `probe_jdk21.txt` (42-URL OkHttp 5.0.0 vs. JDK 11.0.33 / 21.0.13 differential probe)
- `ProbeEdgeUrls.java`, `edge_jdk11.txt`, `edge_jdk21.txt` (schemes, IPv6 zone IDs, brackets, ports direct & proxy)
- `ProbeEacute.java` (JDK 8u514 / 11.0.33 / 21.0.13 `URL`/`URI` probe for `é@`, two-`@`, single-`@`, `?page[number]=2`)
- `r8_docs_diff.patch` (full Round 8 diff across all four review documents)
