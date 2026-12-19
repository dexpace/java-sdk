# How JVM HTTP clients and cloud SDKs decide whether credentials survive a redirect (incl. non-ASCII / IDN / lookalike hosts)

Scope: current releases as of 2026-12-19, versions pinned from Maven Central metadata: OkHttp 5.5.1, Apache HttpClient 5.7 (httpcore5 5.5.1), Apache HttpClient 4.5.14 (httpcore 4.4.16), azure-core 1.62.0, io.clientcore core 1.0.0-beta.11, google-http-client 2.2.1, gax-httpjson 2.94.0, AWS SDK for Java v2 2.61.4, OpenJDK `java.net.http` at mainline (feature 29) and release tags. Code citations are to the **sources jars on Maven Central at those exact versions** (authoritative and version-pinned; the GitHub API was unreachable from this environment), or to `raw.githubusercontent.com/openjdk/...` at named tags.

Findings marked **[probe]** were *executed*, not read. The probe was a single-file Java program run on OpenJDK 21.0.13.1 against the real jars. It made two kinds of check:

- **Unit checks:** `String.equalsIgnoreCase`, `IDN.toASCII`, `java.net.URI`/`URL`, OkHttp `HttpUrl`, HC5/HC4 `URIUtils.extractHost`/`HttpHost.equals`, and HC5 `DefaultRedirectStrategy.isRedirectAllowed`.
- **End-to-end runs:** a raw loopback socket server answered `GET /a` with `302` and a `Location` written as exact UTF-8 bytes, and logged the `Authorization`, `Cookie` and `Host` of the follow-up request. Each client was given a DNS hook that resolved every name to loopback and recorded the name asked for. The seed request always carried `Authorization: Bearer secret` and `Cookie: c=1`.

Probe source: `/tmp/claude-0/s/229871387436/scratchpad/probe/Probe.java` and `Seed.java`. This is session scratch space and may be cleared; the description above is enough to rebuild it.

## Q1. Per library: on same-host redirects are Authorization and Cookie kept, on cross-host redirects stripped, and what exactly counts as "same host"?

### Takeaway
No two peers agree:

- **JDK `HttpClient`** (since 25 / 21.0.8 / 17.0.16 / 11.0.28) keeps everything when the scheme and **byte-identical raw authority** match. Otherwise it drops Authorization, Cookie, Origin, Referer and Host.
- **OkHttp** drops only Authorization, and only when the canonical (IDNA→ASCII) host, port or scheme differ. It **keeps a user-set Cookie cross-host**.
- **Apache HC 5.5+** does not strip: it **refuses to follow** a cross-authority redirect when Authorization, Cookie or a header marked sensitive is present. Its "same authority" test uses **Unicode `String.equalsIgnoreCase`**.
- **HC 4.5.14** copies every original header to every redirect target, cross-host included.
- **Azure** (azure-core, clientcore) strips Authorization on **every** redirect with no host comparison, and keeps Cookie.
- **google-http-client 2.2.1** strips Authorization on every redirect. Cross-origin, it also strips Cookie, Proxy-Authorization, `x-goog-*` and `Metadata-Flavor`, and removes the credential interceptor. Its host test is also Unicode `equalsIgnoreCase`.
- **gax-httpjson and AWS SDK v2** do not follow HTTP redirects at all.

### Cited Findings

**OkHttp 5.5.1**
- `buildRedirectRequest` starts from `userResponse.request.newBuilder()`, which carries all of the caller's headers. Its only credential handling is this: "When redirecting across hosts, drop all authentication headers… `if (!userResponse.request.url.canReuseConnectionFor(url)) { requestBuilder.removeHeader("Authorization") }`" (`okhttp3/internal/http/RetryAndFollowUpInterceptor.kt` lines 296–334) — [okhttp-jvm 5.5.1 sources](https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp-jvm/5.5.1/okhttp-jvm-5.5.1-sources.jar)
- "Same host" means `host == other.host && port == other.port && scheme == other.scheme`, compared on `HttpUrl`'s already-canonicalised fields (`okhttp3/internal/-UtilJvm.kt` lines 143–146) — [okhttp-jvm 5.5.1 sources](https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp-jvm/5.5.1/okhttp-jvm-5.5.1-sources.jar)
- A redirect between `http` and `https` is refused entirely when `followSslRedirects` is false (`RetryAndFollowUpInterceptor.kt` lines 308–310) — [okhttp-jvm 5.5.1 sources](https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp-jvm/5.5.1/okhttp-jvm-5.5.1-sources.jar)
- **[probe]** Same host (`ibm.example` → `ibm.example/b`): Authorization and Cookie both arrived at `/b`.
- **[probe]** Cross host (`ibm.example` → `other.example`): Authorization was dropped, but **`Cookie: c=1` was delivered to `other.example`**.

**Apache HttpClient 5.7**
- The redirect request is built with `ClassicRequestBuilder.copy(currentScope.originalRequest)`, which carries all user headers. The exceptions are 301/302 after POST and 303 after a non-GET/HEAD: these use a bare `ClassicRequestBuilder.get()`, so the original headers are not carried (`impl/classic/RedirectExec.java` lines 144–165) — [httpclient5 5.7 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/client5/httpclient5/5.7/httpclient5-5.7-sources.jar)
- `if (!redirectStrategy.isRedirectAllowed(currentHost, newTarget, redirect, context)) { … "cannot redirect due to safety restrictions"; return response; }`: the 3xx goes back to the caller unfollowed (`RedirectExec.java` lines 170–175). The async exec has the same check (`impl/async/AsyncRedirectExec.java` line 179) — [httpclient5 5.7 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/client5/httpclient5/5.7/httpclient5-5.7-sources.jar)
- `DefaultRedirectStrategy.isRedirectAllowed` reads: "If the origin (scheme, host and effective port) differs, disallow automatic redirect" when any header `isSensitive()` or is named `Authorization` or `Cookie` (lines 89–108).
  - `isSameAuthority` compares the scheme with `equalsIgnoreCase`, the host as **`host1.equalsIgnoreCase(host2)`** on `HttpHost.getHostName()`, and the port via `SchemePortResolver` (lines 110–125).
  - Source: [httpclient5 5.7 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/client5/httpclient5/5.7/httpclient5-5.7-sources.jar)
- Route and auth state use a different equality. `HttpHost.equals` compares `Host.lcName`, which is `TextUtils.toLowerCase(name)` (Locale.ROOT lower-casing, not a case fold), plus port, scheme and address. When the hosts are unequal, `RedirectExec` resets the target `AuthExchange`, the client-managed auth, but leaves user headers alone (`core5/net/Host.java` lines 79, 176–185; `core5/http/HttpHost.java` lines 342–353; `RedirectExec.java` lines 180–199) — [httpcore5 5.5.1 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/core5/httpcore5/5.5.1/httpcore5-5.5.1-sources.jar)
- Release-note history:
  - 5.5: "As of this release, HttpClient does not automatically execute redirects if the original request manually added headers that are considered sensitive" and "Disallow automatic request redirection if the original request contains potentially sensitive headers."
  - 5.6-alpha1: "HTTPCLIENT-2383: Bypass sensitive-header check in LaxRedirectStrategy."
  - 5.7-alpha1: "Include the URI scheme component in redirect same-authority check." So 5.5 and 5.6 did not compare the scheme.
  - Source: [HttpClient RELEASE_NOTES.txt](https://raw.githubusercontent.com/apache/httpcomponents-client/master/RELEASE_NOTES.txt)
- **[probe]** Same host: Authorization and Cookie arrived at `/b`.
- **[probe]** Cross host (`other.example`): the client returned **302 unfollowed**, and only one DNS lookup was made.

**Apache HttpClient 4.5.14**
- `getRedirect` returns a fresh `HttpGet`/`HttpHead` (or `RequestBuilder.copy` for 307/308 non-GET). Then `RedirectExec` does `if (!redirect.headerIterator().hasNext()) { redirect.setHeaders(original.getAllHeaders()); }`, so all original headers are copied whatever the target. A host change only resets `targetAuthState` and the connection-based `proxyAuthState` (`impl/execchain/RedirectExec.java`; `impl/client/DefaultRedirectStrategy.java` lines 219–235) — [httpclient 4.5.14 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/httpclient/4.5.14/httpclient-4.5.14-sources.jar)
- `HttpHost` equality is `lcHostname = hostname.toLowerCase(Locale.ROOT)` plus port, scheme and address (`HttpHost.java` lines 81, 308) — [httpcore 4.4.16 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/httpcore/4.4.16/httpcore-4.4.16-sources.jar)
- **[probe]** Cross host `ibm.example` → `other.example`: **both `Authorization: Bearer secret` and `Cookie: c=1` were delivered to `other.example`**.

**JDK `java.net.http.HttpClient`**
- Mainline (feature version 29): `newInstanceForRedirection` keeps all headers only if `uri.getScheme().equalsIgnoreCase(other.uri.getScheme()) && uri.getRawAuthority().equals(other.uri.getRawAuthority())`. Otherwise it applies `Utils.ALLOWED_REDIRECT_HEADERS` (`HttpRequestImpl.java` lines 157–166) — [openjdk/jdk master HttpRequestImpl.java](https://raw.githubusercontent.com/openjdk/jdk/master/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestImpl.java)
- The disallowed set is `"Authorization", "Cookie", "Origin", "Referer", "Host"`, held in a `TreeSet` with `String.CASE_INSENSITIVE_ORDER` (`common/Utils.java` lines 218–228) — [openjdk/jdk master Utils.java](https://raw.githubusercontent.com/openjdk/jdk/master/src/java.net.http/share/classes/jdk/internal/net/http/common/Utils.java)
- The redirect target is `uri.resolve(URI.create(Location))` (`RedirectFilter.java` lines 123–135) — [openjdk/jdk master RedirectFilter.java](https://raw.githubusercontent.com/openjdk/jdk/master/src/java.net.http/share/classes/jdk/internal/net/http/RedirectFilter.java)
- Release history of the raw-authority check:
  - Absent at `jdk-11+28`, `jdk-17+35`, `jdk-21+35` and `jdk-22+36` through `jdk-24+36`. Present at `jdk-25+36`, `jdk-26+35` and `jdk-27+35`.
  - Backported to jdk21u at `jdk-21.0.8-ga` (absent at 21.0.7-ga), to jdk17u at `jdk-17.0.16-ga` (absent at 17.0.15-ga), and to jdk11u at `jdk-11.0.28-ga` (absent at 11.0.27-ga).
  - Sources: e.g. [jdk-24+36](https://raw.githubusercontent.com/openjdk/jdk/jdk-24+36/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestImpl.java) vs [jdk-25+36](https://raw.githubusercontent.com/openjdk/jdk/jdk-25+36/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestImpl.java); [jdk21u jdk-21.0.8-ga](https://raw.githubusercontent.com/openjdk/jdk21u/jdk-21.0.8-ga/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestImpl.java)
- Before those releases, `newInstanceForRedirection` was just `new HttpRequestImpl(uri, method, other, mayHaveBody)`, which copied all user headers, at `jdk-21+35` — [openjdk/jdk jdk-21+35](https://raw.githubusercontent.com/openjdk/jdk/jdk-21+35/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestImpl.java)
- **[probe]** On JDK 21.0.13.1:
  - Seed `http://127.0.0.1:P/a` → `Location: http://localhost:P/b`: **Authorization and Cookie were both absent** at `/b`. The machine is the same; the authority string is different.
  - `127.0.0.1` → `127.0.0.1`: both headers were kept.

**Azure SDK for Java**
- azure-core 1.62.0 `RedirectPolicy.createRedirectRequest`: "Clear the authorization header to avoid the client to be redirected to an untrusted third party server causing it to leak your authorization token to." It then calls `redirectResponse.getRequest().getHeaders().remove(HttpHeaderName.AUTHORIZATION)`.
  - This happens on every redirect, and the policy compares no hosts at all.
  - `DefaultRedirectStrategy.createRedirectRequest` is just `httpResponse.getRequest().setUrl(location)`, so Cookie and all other headers are kept (`RedirectPolicy.java` lines 120–124; `DefaultRedirectStrategy.java` lines 151–152).
  - Source: [azure-core 1.62.0 sources](https://repo1.maven.org/maven2/com/azure/azure-core/1.62.0/azure-core-1.62.0-sources.jar)
- Each redirect is dispatched through `next.clone().process()` / `next.clone().processSync()`, which re-runs every policy placed after `RedirectPolicy` (`RedirectPolicy.java` lines 90, 110) — [azure-core 1.62.0 sources](https://repo1.maven.org/maven2/com/azure/azure-core/1.62.0/azure-core-1.62.0-sources.jar)
- In azure-core 1.62.0, no class other than `RedirectPolicy` and `DefaultRedirectStrategy` themselves constructs `RedirectPolicy` (grep for `new RedirectPolicy`). So redirect following is opt-in at the azure-core level — [azure-core 1.62.0 sources](https://repo1.maven.org/maven2/com/azure/azure-core/1.62.0/azure-core-1.62.0-sources.jar)
- azure-core-http-okhttp 1.15.0 passes its own `followRedirects` field to OkHttp (`httpClientBuilder.followRedirects(this.followRedirects)`, line 449). The field is an uninitialised `boolean`, so it defaults to false (line 135) — [azure-core-http-okhttp 1.15.0 sources](https://repo1.maven.org/maven2/com/azure/azure-core-http-okhttp/1.15.0/azure-core-http-okhttp-1.15.0-sources.jar)
- io.clientcore core 1.0.0-beta.11 `HttpRedirectPolicy.createRedirectRequest` has the identical comment and code: it removes `AUTHORIZATION` and then `setUri(location)` on every redirect. The redirect is dispatched via `next.copy().process()` (`HttpRedirectPolicy.java` lines 108, 174–178) — [io.clientcore core 1.0.0-beta.11 sources](https://repo1.maven.org/maven2/io/clientcore/core/1.0.0-beta.11/core-1.0.0-beta.11-sources.jar)

**Google**
- google-http-client 2.2.1 `HttpRequest.handleRedirect`:
  - It returns false, so the redirect is not followed, unless the target scheme is http/https and the change is not an https→http downgrade (`isAllowedRedirectScheme`, lines 1285–1293).
  - It always calls `stripRedirectHeaders(crossOrigin)`, which nulls `Authorization` and `If-Match`/`If-None-Match`/`If-Modified-Since`/`If-Unmodified-Since`/`If-Range` on every redirect.
  - When cross-origin, it also strips every header whose lower-cased name starts with `x-goog-`, or is `metadata-flavor`, `proxy-authorization` or `cookie`. It then runs `setInterceptor(null); setUnsuccessfulResponseHandler(null)`, with the comment "Prevent interceptors or 401 refresh handlers from re-injecting credentials cross-origin" (lines 1187–1215, 1247–1282).
  - Source: [google-http-client 2.2.1 sources](https://repo1.maven.org/maven2/com/google/http-client/google-http-client/2.2.1/google-http-client-2.2.1-sources.jar)
- `isSameOrigin` compares the scheme with `equalsIgnoreCase`, **`firstHost.equalsIgnoreCase(secondHost)`**, and the effective port (443/80 defaults) (lines 1295–1320) — [google-http-client 2.2.1 sources](https://repo1.maven.org/maven2/com/google/http-client/google-http-client/2.2.1/google-http-client-2.2.1-sources.jar)
- The execute interceptor runs inside the retry/redirect `do { … } while (retryRequest)` loop (`executeInterceptor.intercept(this)` at line 883, loop lines 871–1105). So on a same-origin redirect, a credential interceptor re-stamps `Authorization` for the new URL — [google-http-client 2.2.1 sources](https://repo1.maven.org/maven2/com/google/http-client/google-http-client/2.2.1/google-http-client-2.2.1-sources.jar)
- The cross-origin hardening is new in 2.2.1 (released 2026-12-10): "Harden HttpRequest.handleRedirect for 301/302 and cross-origin redirects (#2200) … refs #2181" — [google-http-java-client CHANGELOG](https://raw.githubusercontent.com/googleapis/google-http-java-client/main/CHANGELOG.md)
- Issue #2181 (opened 2026-07-31), "Core: Authorization and Cookie headers leaked to cross-origin servers on HTTP redirect", describes the older behaviour:
  - Cookie was not stripped on cross-origin redirects.
  - Interceptor-set Authorization (e.g. `BasicAuthentication`) was "reapplied on later redirect iterations regardless of the destination".
  - Source: [googleapis/google-http-java-client#2181](https://github.com/googleapis/google-http-java-client/issues/2181)
- gax-httpjson 2.94.0 turns redirects off for Google Cloud REST transport calls: `httpRequest.setFollowRedirects(false);` (`HttpRequestRunnable.java` line 246) — [gax-httpjson 2.94.0 sources](https://repo1.maven.org/maven2/com/google/api/gax-httpjson/2.94.0/gax-httpjson-2.94.0-sources.jar)

**AWS SDK for Java v2 (2.61.4)**
- The SDK's own HTTP clients turn redirect following off:
  - `ApacheHttpClient`: `.disableRedirectHandling()` (line 170) — [apache-client 2.61.4 sources](https://repo1.maven.org/maven2/software/amazon/awssdk/apache-client/2.61.4/apache-client-2.61.4-sources.jar)
  - `Apache5HttpClient`: `.disableRedirectHandling()` (line 194) — [apache5-client 2.61.4 sources](https://repo1.maven.org/maven2/software/amazon/awssdk/apache5-client/2.61.4/apache5-client-2.61.4-sources.jar)
  - `UrlConnectionHttpClient`: "Disable following redirects since it breaks SDK error handling and matches Apache." `connection.setInstanceFollowRedirects(false)` (lines 173–175) — [url-connection-client 2.61.4 sources](https://repo1.maven.org/maven2/software/amazon/awssdk/url-connection-client/2.61.4/url-connection-client-2.61.4-sources.jar)
  - netty-nio-client: a grep for "redirect" found no redirect handling — [netty-nio-client 2.61.4 sources](https://repo1.maven.org/maven2/software/amazon/awssdk/netty-nio-client/2.61.4/netty-nio-client-2.61.4-sources.jar)
- S3 cross-region does not follow a `Location`. `S3CrossRegionSyncClient` catches an `S3Exception` whose status is 301 or 307 (`REDIRECT_STATUS_CODES`), reads the `x-amz-bucket-region` header, and re-invokes the operation via `requestWithDecoratedEndpointProvider(...)` for that region (`S3CrossRegionSyncClient.java` lines 58–96; `CrossRegionUtils.java` lines 37–64) — [s3 2.61.4 sources](https://repo1.maven.org/maven2/software/amazon/awssdk/s3/2.61.4/s3-2.61.4-sources.jar)

### Inferences
- Summary matrix (user-set headers; "kept" means sent to the redirect target). Where a cell is executed it says **[probe]**; the rest is from source.

| Library (version) | Same-origin redirect | Cross-origin redirect | "Same" means |
|---|---|---|---|
| JDK HttpClient (25+, 21.0.8+, 17.0.16+, 11.0.28+) | all kept **[probe]** | Authorization, Cookie, Origin, Referer, Host dropped **[probe]** | scheme case-insensitive + `getRawAuthority()` **byte-equal** (userinfo and explicit port included) |
| JDK HttpClient (≤24, ≤21.0.7, ≤17.0.15, ≤11.0.27) | all kept | **all kept** (CVE-2025-50059) | n/a |
| OkHttp 5.5.1 | all kept **[probe]** | Authorization dropped; **Cookie kept** **[probe]** | canonical host (UTS #46 → punycode, lowercase) + port + scheme, exact equality |
| Apache HC 5.5–5.7 | all kept **[probe]** | **not followed** (3xx returned) if Authorization/Cookie/sensitive header present **[probe]** | scheme (5.7+) + `hostName.equalsIgnoreCase` (**Unicode**) + effective port |
| Apache HC 4.5.14 | all kept **[probe]** | **all kept** **[probe]** | n/a for headers |
| azure-core 1.62 / clientcore beta.11 | Authorization dropped, Cookie kept | Authorization dropped, Cookie kept | no host comparison |
| google-http-client 2.2.1 | Authorization dropped, then re-stamped by the credential interceptor; Cookie kept | Authorization, Cookie, Proxy-Authorization, `x-goog-*`, `Metadata-Flavor` dropped; interceptor removed | scheme + host `equalsIgnoreCase` (**Unicode**) + effective port |
| gax-httpjson 2.94 / AWS SDK v2 2.61 | redirects not followed | redirects not followed | n/a |

- The JDK's rule is the strictest about what counts as "same": raw-authority byte equality. Under it, `Example.com` vs `example.com`, or `h` vs `h:443`, count as cross-origin and lose credentials. This follows from `getRawAuthority().equals` and was not probed.
- **Azure** strips Authorization on every hop, so its protection does not depend on any host comparison. Whether Authorization reappears depends on pipeline order. A credential policy placed after `RedirectPolicy` re-runs via `next.clone()` and would stamp any host; one placed before it would not. This is inferred from the dispatch code and not executed.
- **AWS** sidesteps the question entirely. The S3 region retry is a new SDK operation, not a followed `Location`, so it is presumably re-signed for the discovered region by the normal pipeline. This is inferred from `requestWithDecoratedEndpointProvider` re-invoking the delegate client; the signing path was not traced.

### Gaps
- I did not trace whether Azure service client libraries (outside azure-core) add `RedirectPolicy` to their default pipelines, or where it sits relative to `BearerTokenAuthenticationPolicy`. Some service libraries may differ.
- io.clientcore's latest artifact on Maven Central under `io/clientcore/core` is 1.0.0-beta.11 (metadata lastUpdated 2025-07-21). I did not check whether a GA clientcore exists under another coordinate.
- I did not read OkHttp's `BridgeInterceptor`/`CookieJar` path. So I have not verified how cookies from a `CookieJar`, as opposed to a user-set `Cookie` header, are re-selected per redirect URL.
- I did not check the AWS CRT-based HTTP clients.
- I did not check pre-2.2.1 google-http-client source directly. The older behaviour is as described in issue #2181.

## Q2. Per library: what happens with a non-ASCII or lookalike host (refused, punycode-converted, compared raw), and would a byte-identical non-ASCII seed and target count as same-origin?

### Takeaway
- **OkHttp** converts every host to ASCII with its own UTS #46 implementation before comparing. So it compares exactly the host it connects to, and lookalikes behave correctly:
  - `ıbm`/`İbm` become distinct punycode hosts, so Authorization is dropped.
  - Kelvin-sign `K` and `ſ` really map to ASCII `k`/`s`, so they count as the same host, and the connection also goes to that ASCII host.
  - A non-ASCII seed with a relative or byte-identical redirect keeps its credentials.
- **The JDK** sidesteps the problem: `HttpClient` rejects any URI whose host `java.net.URI` cannot parse, i.e. every raw non-ASCII host.
- **Apache HC 5.7** has the exact weakness the team is guarding against. Its Unicode `equalsIgnoreCase` treats `ıbm.example` as the same authority as `ibm.example`. A percent-encoded lookalike `Location` was followed with Authorization and Cookie attached. Conversely, a non-ASCII seed with a same-host relative redirect is **refused**. That is accidentally like option (A): `extractHost` mangles non-ASCII to `?`.
- **google-http-client 2.2.1** uses the same Unicode `equalsIgnoreCase` on raw hosts (from source; not executed).

### Cited Findings

**JDK primitives** (all **[probe]** on 21.0.13.1)
- `String.equalsIgnoreCase` against the ASCII peer:
  - true: `ıbm.example`/`ibm.example` (U+0131), `İbm.example`/`ibm.example` (U+0130), `Key.example` with Kelvin sign U+212A vs `key.example`, `ſtorage.example`/`storage.example` (U+017F), `BÜCHER.example`/`bücher.example`
  - false: `bücher.example`/`bucher.example`
- `toLowerCase(Locale.ROOT)`:
  - `ı` stays `ı`
  - `İ` becomes `i` + U+0307
  - Kelvin `K` becomes `k`
  - `ſ` stays `ſ`
- `java.net.IDN.toASCII` (IDNA2003):
  - `ıbm.example` → `xn--bm-gpa.example`
  - `İbm.example` → `xn--ibm-8dc.example`
  - Kelvin `Key.example` → `key.example`
  - `ſtorage.example` → `storage.example`
  - `bücher.example` and `BÜCHER.example` → `xn--bcher-kva.example`
- `new URI("https://<non-ASCII host>/a")` gives `getHost() == null`, with `getRawAuthority()` equal to the raw Unicode authority (registry-based). `resolve("/b")` preserves that raw authority for all six hosts.
- The multi-argument `new URI("https", host, "/a", null)` throws `URISyntaxException: Illegal character in hostname`.
- `URL.getHost()` returns the raw Unicode string.
- `java.net.http.HttpRequest.newBuilder(uri)` throws `IllegalArgumentException: unsupported URI https://ıbm.example/a`, and the same for all six non-ASCII hosts.
- The rejection is coded as `if (uri.getHost() == null) throw new IllegalArgumentException(… "unsupported URI %s" …)` in `HttpRequestBuilderImpl.checkURI` (lines 88–100) — [openjdk/jdk master HttpRequestBuilderImpl.java](https://raw.githubusercontent.com/openjdk/jdk/master/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestBuilderImpl.java)

**OkHttp 5.5.1**
- Host canonicalisation is `toCanonicalHost()`, which calls `idnToAscii(host)`. That function:
  1. maps each code point through OkHttp's bundled `IDNA_MAPPING_TABLE`;
  2. normalises the result with `normalizeNfc`;
  3. Punycode-decodes and validates each label;
  4. then rejects invalid ASCII codes and label lengths.

  This is OkHttp's own implementation, not `java.net.IDN` (`okhttp3/internal/-HostnamesCommon.kt` lines 285–330; `okhttp3/internal/idn/IdnaMappingTable.kt`, `Punycode.kt`) — [okhttp-jvm 5.5.1 sources](https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp-jvm/5.5.1/okhttp-jvm-5.5.1-sources.jar)
- **[probe]** `HttpUrl.host()`: `ıbm.example` → `xn--bm-gpa.example`; `İbm.example` → `xn--ibm-8dc.example`; Kelvin `Key.example` → `key.example`; `ſtorage.example` → `storage.example`; `bücher.example` and `BÜCHER.example` → `xn--bcher-kva.example`.
- **[probe]** End to end, seed `ibm.example`:
  - `Location` with raw UTF-8 `ıbm.example`, percent-encoded `%C4%B1bm.example`, or raw `İbm.example`: OkHttp connected to `xn--bm-gpa.example` / `xn--ibm-8dc.example`. **Authorization was dropped, Cookie still sent.**
- **[probe]** Seed `key.example` → Kelvin-sign `Key.example`, and seed `storage.example` → `ſtorage.example`: the DNS lookup and Host header were the ASCII name, and Authorization and Cookie were kept. It is genuinely the same host.
- **[probe]** Seed `bücher.example` (canonicalised to `xn--bcher-kva.example`) with `Location: /b`, or with the byte-identical absolute `http://bücher.example:P/b`: **Authorization and Cookie kept**.

**Apache HttpClient 5.7**
- **[probe]** `DefaultRedirectStrategy.isRedirectAllowed(seed=HttpHost("https","ibm.example",443), target=HttpHost("https","ıbm.example",443), request with Authorization)` returns **true**. It is also true for `İbm`, Kelvin `Key`/`key`, `ſtorage`/`storage` and `BÜCHER`/`bücher`, and false for `bücher`/`bucher`.
- **[probe]** `HttpHost.equals` for the same pairs: `ı` false, `İ` false, Kelvin true, `ſ` false, `BÜCHER`/`bücher` true. So for `ıbm.example`, `RedirectExec` judges the authority "same" (headers carried) while the route counts as "different" (new connection).
- **[probe]** End to end, seed `ibm.example` with Authorization and Cookie, `Location: http://%C4%B1bm.example:P/b`: HC5 **followed** the redirect.
  - The DNS resolver was asked for `ıbm.example`.
  - The request carried `Host: %C4%B1bm.example`, **`Authorization: Bearer secret` and `Cookie: c=1`**.
  - This happened with both the default and a UTF-8 `CharCodingConfig`.
- HC5's default `SystemDefaultDnsResolver.resolve` sends any non-ASCII host through `IDN.toASCII(host)` before `InetAddress.getAllByName` (lines 48–60) — [httpclient5 5.7 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/client5/httpclient5/5.7/httpclient5-5.7-sources.jar)
- **[probe]** A raw UTF-8 `Location` for `ıbm`, `İbm`, Kelvin `Key` or `ſtorage` was **not followed** (302 returned). The default config threw `ClientProtocolException: Invalid redirect URI` for the Kelvin case. HC4 decoded the same raw header bytes as Latin-1 mojibake (e.g. `Ä±bm.example`); HC5 was not instrumented to show this, and the cause of its refusals was not isolated.
- **[probe]** Non-ASCII seed `http://bücher.example:P/a` with Authorization:
  - The first request was sent with `Host: xn--bcher-kva.example`.
  - Both the relative `Location: /b` and the byte-identical absolute `http://bücher.example:P/b` were **refused** (302 returned).
  - Isolated cause: `RoutingSupport.determineHost(request).getHostName()` = `bücher.example`, but `URIUtils.extractHost(uri.resolve("/b")).getHostName()` = `b?cher.example` (a literal `?`), so `isRedirectAllowed` is false.
- `URIUtils.extractHost` builds the host through `new URIBuilder(uri)` (`utils/URIUtils.java` lines 238–253) — [httpclient5 5.7 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/client5/httpclient5/5.7/httpclient5-5.7-sources.jar)

**Apache HttpClient 4.5.14**
- **[probe]** `URIUtils.extractHost` keeps raw Unicode (`https://ıbm.example`).
- **[probe]** End to end, every lookalike `Location` (raw UTF-8 decoded as mojibake such as `Ä±bm.example`, or percent-encoded, which was decoded to `ıbm.example` for DNS) received Authorization and Cookie. This is consistent with HC4 copying all headers unconditionally.

**Google google-http-client 2.2.1** (source only)
- `GenericUrl(String)` parses with `new URL(encodedUrl)`, and the redirect target is `new GenericUrl(currentUrl.toURL(redirectLocation), useRawRedirectUrls)`. The host comes from `URL.getHost()` (`GenericUrl.java` lines 124–126, 175–182, 675–681; `HttpRequest.java` line 1197). This means hosts are compared **raw** via `equalsIgnoreCase` in `isSameOrigin` — [google-http-client 2.2.1 sources](https://repo1.maven.org/maven2/com/google/http-client/google-http-client/2.2.1/google-http-client-2.2.1-sources.jar)

**Authority-parsing tricks** (relevant to option C) — **[probe]**
- `https://good.example\@evil.example/`:
  - `java.net.URI` throws `Illegal character in authority`, so HC5 and HC4 `extractHost` throw too.
  - OkHttp parses the host as `good.example`, treating `\` as `/`.
- `https://a@evil.example@good.example/`:
  - `java.net.URI` gives a registry-based authority with host `null`.
  - OkHttp's host is `good.example` (last `@`).
  - HC5 and HC4 `extractHost` return an `HttpHost` that prints as `https://evil.example@good.example`.
- `https://good.example:443@evil.example/`: the host is `evil.example` in `java.net.URI`, OkHttp, HC5 and HC4 alike.

### Inferences
- **The failure mode depends on the fold, and only some characters trigger it.** A comparison leaks only when its idea of "same" differs from the transport's connect host:
  - Unicode `equalsIgnoreCase` folds `ı`→`I` and `İ`→`i`, but IDNA maps them to *different* punycode labels (`xn--bm-gpa`, `xn--ibm-8dc`). So the comparison and the connection disagree.
  - For Kelvin `K` and `ſ`, `equalsIgnoreCase` and IDNA *agree*: both reach ASCII `k`/`s`. OkHttp's run shows the transport really connects to `key.example`/`storage.example`. So these two are not exploitable lookalikes for a transport that applies IDNA; they are genuinely the same host.
  - The dotless/dotted-I pair is the real hazard.
- **HC 5.7 shows the hazard end to end in a shipping JVM client.** Its `isSameAuthority` uses Unicode `equalsIgnoreCase`, while the default resolver applies `IDN.toASCII`. So under HC5's default resolver, the run above (S4 in the probe) would send the user's Authorization and Cookie to `xn--bm-gpa.example`. That is a different, registrable name.
  - This combines the probe (custom resolver) with HC5's resolver source and the `IDN.toASCII` probe. The default resolver itself was not run.
  - I found no advisory for it.
- google-http-client 2.2.1 has the same comparison, and on a "same-origin" verdict it *keeps* the credential interceptor. If a Unicode lookalike host reaches `GenericUrl`, the interceptor would re-stamp Authorization for it. Whether such a host can arrive through a real `Location` header with the default `NetHttpTransport` was not tested; see Gaps.
- **Peer positions on the team's three options:**
  - **(B) "byte-identical scheme+authority is same-origin" is what the JDK does.** It is immune to case-fold lookalikes because nothing is folded: `ıbm.example` and `ibm.example` are different bytes. A byte-identical non-ASCII seed and target can only reach a different host if the transport's connect host is not a deterministic function of the authority, which no client examined does.
    - OkHttp also treats a byte-identical non-ASCII seed and target as same-origin, after canonicalisation **[probe]**.
    - google-http-client would too (raw `equalsIgnoreCase`).
    - The JDK itself never gets there, because its `HttpClient` refuses non-ASCII hosts outright.
  - **(A) "non-ASCII authority has no origin"** matches only HC 5.7's *observed* behaviour, and there it is an accident (`?` mangling), with the redirect refused rather than credentials stripped. No peer documents it as intended.
  - **(C) dropping the authority check** is safe in OkHttp only because OkHttp compares the *same parsed host it connects to*. For `\` and double-`@` inputs it parses them WHATWG-style and the comparison follows the same parse. Clients that compare one parse and connect with another (HC5: `java.net.URI`/`URIBuilder` for comparison, IDNA in the resolver) are exactly where the dotless-i leak appeared.

### Gaps
- I did not run google-http-client 2.2.1 end to end. It is unverified whether a lookalike Unicode host can reach `GenericUrl` through a `Location` header given `HttpURLConnection` header decoding, and what `HttpURLConnection` connects to for a raw Unicode host.
- I did not run the JDK `HttpClient` with a non-ASCII `Location` from an ASCII seed. Source suggests the raw-authority check fails (cross-origin, headers stripped) and the resulting null-host URI then cannot be dispatched, but this was not executed.
- I did not isolate why HC5 refused the raw-UTF-8 lookalike `Location` even with a UTF-8 `CharCodingConfig`. The configuration may not reach response-header decoding.
- The probe ran on OpenJDK 21.0.13.1, so JDK HttpClient behaviour on 25+ is from source, not execution. The 21.0.13.1 run does show the backported check working.

## Q3. CVEs or advisories in these libraries about redirect credential leaks, lookalike hosts, case folding or authority parsing

### Takeaway
There are recent credential-on-redirect CVEs for the JDK HTTP client, `HttpURLConnection`, Microsoft Kiota Java (OkHttp-based) and async-http-client, plus an older Apache HC authority-parsing CVE. I found **no** advisory in any of these libraries about Unicode case folding or IDN lookalike hosts in redirect credential checks, including for HC 5.7's `equalsIgnoreCase` behaviour shown in Q2.

### Cited Findings
- **CVE-2025-50059** (published 2025-07-15, Oracle CPU July 2025, component "Networking"):
  - Affected versions: Oracle Java SE 8u451-perf, 11.0.27, 17.0.15, 21.0.7, 24.0.1 — [NVD CVE-2025-50059](https://nvd.nist.gov/vuln/detail/CVE-2025-50059)
  - Red Hat: "When the HTTP client follows a redirect to a different domain, it improperly retains sensitive request headers… A remote attacker operating a malicious server can exploit this flaw by issuing a cross-domain redirect to capture forwarded headers". Its Bugzilla title is "openjdk: Improve HTTP client header handling (Oracle CPU 2025-07)"; CVSS 8.6 — [Red Hat CVE-2025-50059](https://access.redhat.com/security/cve/cve-2025-50059)
- The fixed versions line up exactly with the first update releases that carry the `getRawAuthority().equals` check: 11.0.28, 17.0.16, 21.0.8 and 25 (see Q1) — [jdk21u jdk-21.0.8-ga HttpRequestImpl.java](https://raw.githubusercontent.com/openjdk/jdk21u/jdk-21.0.8-ga/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestImpl.java)
- **JDK-8232625**, "HttpClient redirect policy should be more conservative":
  - Fixed in JDK 14 (2019): "should be improved to better follow well established practices. In particular it should drop the body when the request method is changed."
  - Labelled `CPU25_07-critical-approved` and `jdk11u-fix-yes`.
  - Its 2025 backports are JDK-8356591 (11.0.28), JDK-8355993 (11.0.28-oracle), JDK-8355043 (11.0.29-oracle) and JDK-8355188 (8-pool).
  - Sources: [JBS REST JDK-8232625](https://bugs.openjdk.org/rest/api/2/issue/JDK-8232625), [JBS REST JDK-8356591](https://bugs.openjdk.org/rest/api/2/issue/JDK-8356591)
- **CVE-2026-61308** (published 2026-08-18, "OpenJDK: Enhance HTTP Connections (2026-08 Security Update)"):
  - "The java.net.HttpURLConnection class does not strip Proxy-Authorization headers for cross-host redirects."
  - Affected: Oracle Java SE 8u501, 11.0.32, 17.0.20, 21.0.12, 25.0.4, 26.0.2.
  - Red Hat lists fixes in OpenJDK ELS 11.0.32.1 and Temurin 25.0.4.1.
  - Sources: [Red Hat Bugzilla 2513037](https://bugzilla.redhat.com/show_bug.cgi?id=2513037), [NVD CVE-2026-61308](https://nvd.nist.gov/vuln/detail/CVE-2026-61308)
- **CVE-2026-44503** (published 2026-05-14), Microsoft Kiota:
  - "The RedirectHandler middleware in microsoft/kiota-java (com.microsoft.kiota:microsoft-kiota-http-okHttp v1.9.0) and other Kiota libraries fails to strip sensitive HTTP headers when following 3xx redirects to a different host or scheme. Only the Authorization header is removed; Cookie, Proxy-Authorization, and all custom headers are forwarded" — [NVD CVE-2026-44503](https://nvd.nist.gov/vuln/detail/CVE-2026-44503)
  - The vulnerable check was `locationUrl.host().toString().equalsIgnoreCase(requestUrl.host().toString())`. OkHttp's own redirect handler was disabled in `KiotaClientFactory`. Fixed in microsoft-kiota-abstractions 1.9.1 (Java) and corresponding Go/.NET/Python/TypeScript releases — [Corgea advisory page](https://corgea.com/advisories/vulnerabilities/CVE-2026-44503)
- **CVE-2026-45300** (published 2026-06-05), async-http-client:
  - Versions before 2.15.0 (2.x) and 3.0.10 (3.x) "leak `Cookie` headers to cross-origin redirect targets… `propagatedHeaders()` in `Redirect30xInterceptor.java` strips `Authorization` and `Proxy-Authorization` headers but does not strip the `Cookie` header" — [NVD CVE-2026-45300](https://nvd.nist.gov/vuln/detail/CVE-2026-45300)
  - The origin check is `request.getUri().isSameBase(newUri)` — [Docker Scout CVE-2026-45300](https://scout.docker.com/vulnerabilities/id/CVE-2026-45300)
- **CVE-2020-13956**, Apache HttpClient authority parsing: "versions prior to version 4.5.13 and 5.0.3 can misinterpret malformed authority component in request URIs passed to the library as java.net.URI object and pick the wrong target host for request execution" — [NVD CVE-2020-13956](https://nvd.nist.gov/vuln/detail/CVE-2020-13956)
- google-http-java-client issue #2181 (2026-07-31), "Authorization and Cookie headers leaked to cross-origin servers on HTTP redirect", was fixed in 2.2.1 per the changelog. I saw no CVE identifier on the issue page — [issue #2181](https://github.com/googleapis/google-http-java-client/issues/2181); [CHANGELOG](https://raw.githubusercontent.com/googleapis/google-http-java-client/main/CHANGELOG.md)
- Apache HC 5.5 changed behaviour (redirects with manually added sensitive headers are no longer followed) as a release-note item, not an advisory — [HttpClient RELEASE_NOTES.txt](https://raw.githubusercontent.com/apache/httpcomponents-client/master/RELEASE_NOTES.txt)

### Inferences
- The recurring defect across 2025–2026 advisories is an **incomplete strip list**, not a wrong host comparison:
  - Kiota stripped only Authorization.
  - async-http-client missed Cookie.
  - `HttpURLConnection` missed Proxy-Authorization.
  - google-http-client missed Cookie and re-stamped via interceptor.

  OkHttp 5.5.1 still forwards a user-set `Cookie` cross-host **[probe]**, the same class of defect CVE-2026-45300 assigned to async-http-client. I found no OkHttp advisory for it.
- No advisory addresses Unicode case folding in the host comparison. Yet two current clients (HC 5.7 and google-http-client 2.2.1) and one patched one (Kiota's pre-fix check used `equalsIgnoreCase`, though on OkHttp's already-ASCII hosts) use `String.equalsIgnoreCase` for the origin test. A guard against non-ASCII or folded comparisons is therefore not peer practice, but HC 5.7 shows it is not hypothetical either.

### Gaps
- JBS pages for JDK-8232625's backports are readable only through the REST API; the web UI returned 403. The confidential bug behind CVE-2025-50059 is not public. The link between the raw-authority check and CVE-2025-50059 rests on matching affected and fixed versions plus Red Hat's description, not on a published bug ID.
- Search results also mentioned two advisories I did not fetch, so neither is verified:
  - a Vert.x HttpClient advisory, "Credential headers forwarded on cross-origin HTTP redirect" (Eclipse GitLab cve-assignment item 161);
  - an a2a-java-sdk entry, CVE-2026-130626 on the Debian tracker, said to involve the JDK client forwarding custom credential headers.
- HTTPCLIENT-1973 (Apache, about Authorization/Proxy-Authorization/Cookie leaking on redirects) appeared only as a mailing-list search snippet ([dev@hc.apache.org archive](https://go.mail-archive.com/dev@hc.apache.org/msg22549.html)). Its resolution was not checked.
- I did not search the OkHttp tracker exhaustively for a Cookie-on-cross-host-redirect report. One web search found none.
