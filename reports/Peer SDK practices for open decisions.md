# Peers endorse the fixes, rarely the labels

Peer evidence supports what all three pull requests change and departs from them in two places: how the changes are labelled, and option (A) on PR #575. On PR #571, **OkHttp is the only JVM client the researchers probed that hands an origin's in-tunnel 407 to the proxy's credentials**. Every project that closed that path in 2026 shipped it as an ordinary fix, not as a breaking change: Azure's azure-core-http-okhttp 1.14.0, fabric8 8.0.0 and 7.9.1, Apache HttpClient 5.7 and OpenAI Java 4.94.0. **Only OpenAI Java also guards a caller-supplied `OkHttpClient`.** It pays the same connection-sharing cost PR #571 documents; Azure pays a larger cost and does not document it. On PR #574, most clients forward a caller-set `Proxy-Authorization` to the origin inside the tunnel: OkHttp, Apache, Go, requests/urllib3 and curl, plus the Azure and Google SDKs built on them. **The JDK's two built-in clients never deliver it, OpenAI Java strips it, and undici refuses it with an error.** Stripping therefore has precedent, but it is a minority position. On PR #575, **no peer treats a non-ASCII authority as having no origin by policy. Option (B) is exactly the JDK `HttpClient`'s own rule since the CVE-2025-50059 fix.** Every peer that compares the canonical ASCII host it dials separates the true lookalikes (ı, İ) from characters IDNA maps to ASCII (Kelvin sign, long s) without any special case. For tests whose outcome depends on the JDK version, peers pin one exact outcome per version and never accept either outcome unconditionally. On the design question, java-sdk already offers both a verbatim bring-your-own client and an SDK-built one, as OpenAI Java does. Using the caller's client verbatim is the majority practice, but it inherits OkHttp's 407 routing, and **none of the SDKs that use a caller's client verbatim protects proxy credentials**.

**Sources and scope.** This report synthesises seven research notes written on 2026-12-19. The researchers read source at named commits and tags and ran local probes: fake proxies and origins, logging every header that arrived. A result marked **(probe)** was observed by running the named version. Everything else was read from source or documentation. Separately, facts about java-sdk's own branches come from reading the PR heads on the same day ([PR #571](https://github.com/dexpace/java-sdk/pull/571), [PR #574](https://github.com/dexpace/java-sdk/pull/574), [PR #575](https://github.com/dexpace/java-sdk/pull/575)). Each section gives findings first, then a "What this suggests" paragraph, which is inference.

## Six decisions and where peers stand on each

| # | Pending decision | What most peers do | Closest precedent for the PR as written | What the evidence suggests |
|---|---|---|---|---|
| 1a | Accept that wrapping a BYO client's `proxyAuthenticator` stops pool sharing with the caller's direct calls | Use the caller's client verbatim: no cost, no guard | OpenAI Java: wraps it and pays the same cost | Accept it; it is the price of any guard on OkHttp, and the PR already states it |
| 1b | Mark #571 with `!` | Ship as `fix`/"Fix" in a minor or patch release | Azure 1.14.0, Apache 5.7, fabric8 8.0.0 and 7.9.1 | Peers say no; java-sdk's stricter rule and #574's `!` argue for one consistent label |
| 2 | Strip a caller-set `Proxy-Authorization` inside tunnels | Forward it to the origin | JDK drops it, OpenAI strips it, undici throws | Precedent-backed minority; undici's loud refusal is the alternative to weigh |
| 3 | Options (A), (B) or (C) for non-ASCII authorities | Byte-identical or canonical-equal authority counts as same-origin | JDK `HttpClient`'s raw-authority rule, which is (B) | (B); (A) has no policy-level peer; (C) is unsafe with two parsers |
| 4 | JDK-dependent test rows | A version-conditional exact expectation | AWS, Azure, Netty, OkHttp, OpenJDK's own test | Conditional; never unconditional; defer only until a JDK 20+ test run exists |
| 5 | How to label security behaviour changes | Fix or security note in a patch or minor release; opt-out for deliberate caller input | Go GODEBUG, curl, urllib3, Azure JS | Label consistently, and give an opt-out where a caller's deliberate input is refused |
| 6 | BYO client: verbatim, derive and patch, builder, or options only | Verbatim | OpenAI Java (derive and guard) | Both ends have precedent; avoid Azure's undocumented middle path |

## Decision 1: OkHttp alone hands an origin's 407 to the proxy's credentials

### Four projects closed the same path between September and December 2026

**Findings.** OkHttp's `RetryAndFollowUpInterceptor` passes any 407 to `chain.proxyAuthenticator.authenticate(route, userResponse)`. Its only check is that the route's proxy is an HTTP proxy, so it does not distinguish the proxy's 407 from one the origin sends through the tunnel ([OkHttp RetryAndFollowUpInterceptor.kt](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/http/RetryAndFollowUpInterceptor.kt#L216-L222)). The `Authenticator` Javadoc gives no warning about this, and its example adds `Proxy-Authorization` whenever the header is absent ([OkHttp Authenticator.kt](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/Authenticator.kt#L77-L88)). OkHttp's built-in `JavaNetAuthenticator` asks `java.net.Authenticator` for PROXY credentials on any 407, with no CONNECT or route check ([JavaNetAuthenticator.kt](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/authenticator/JavaNetAuthenticator.kt#L45-L66)).

On OkHttp 5.5.1 **(probe)**, a naive authenticator sent the proxy's Basic credential to the origin inside the tunnel. The built-in `JAVA_NET_AUTHENTICATOR` sent it on 20 consecutive retries and then failed with `ProtocolException: Too many follow-up requests: 21`.

Azure found the same path by code review. It filed [#50799](https://github.com/Azure/azure-sdk-for-java/issues/50799) on 2026-10-14 and merged [#50828](https://github.com/Azure/azure-sdk-for-java/pull/50828) on 2026-10-20. The fix shipped in azure-core-http-okhttp **1.14.0 (2026-10-27)**: its authenticator now returns `null` for an HTTPS request whose method is not `CONNECT` ([Azure ProxyAuthenticator.java](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core-http-okhttp/src/main/java/com/azure/core/http/okhttp/implementation/ProxyAuthenticator.java#L86-L90); [CHANGELOG](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core-http-okhttp/CHANGELOG.md)). The researchers found no OkHttp issue, documentation or fix about origin 407s inside tunnels, but GitHub's search API failed for every `square/okhttp` query, so that search is incomplete.

| Client (version) | What an origin's in-tunnel 407 triggers | Proxy credential reaches origin? |
|---|---|---|
| OkHttp 5.5.1, naive or built-in authenticator | Authenticator answers; retried with credential | **Yes (probe)** |
| Azure azure-core-http-okhttp ≥ 1.14.0; fabric8 8.0.0 / 7.9.1; OpenAI Java ≥ 4.94.0 | SDK's guard declines; 407 returned | No (source) |
| JDK `java.net.http` 21.0.13.1 | Treated as proxy challenge; header filtered off the tunnel; `IOException: too many authentication attempts` | No (probe) |
| JDK `HttpURLConnection` 21.0.13.1 | 407 returned | No (probe) |
| Apache HttpClient 4.5.14 / 5.6.6 / **5.7** | Resent once without credential, then 407 / `IllegalStateException` / **407 returned, no lookup** | No (probe) |
| Go 1.24.7, requests 2.34.2, undici `request()` 8.14.1, gaxios 8.4.0, Azure JS 1.25.1 | 407 returned | No (probe) |
| undici `fetch` 8.14.1 | Network error, per the Fetch standard | No (probe) |
| curl 8.5.0; curl ≥ 8.23.0 | Resent once without credential; ignored | No (probe; source) |
| .NET `SocketsHttpHandler` 11.0.1 | No proxy auth on tunnel pools | No (source only) |

Sources for the less obvious rows: the JDK's tunnel header filter ([HttpConnection.java](https://github.com/openjdk/jdk/blob/d585b835cce15ea42910d0c61e31d067679eeb04/src/java.net.http/share/classes/jdk/internal/net/http/HttpConnection.java#L393-L416)); `HttpURLConnection`'s `tunnelState() != TUNNELING` check ([HttpURLConnection.java](https://github.com/openjdk/jdk/blob/d585b835cce15ea42910d0c61e31d067679eeb04/src/java.base/share/classes/sun/net/www/protocol/http/HttpURLConnection.java#L1429)); Apache 5.7's release note, "Do not treat a 407 received through a tunnel as a proxy challenge" ([RELEASE_NOTES @ rel/v5.7](https://github.com/apache/httpcomponents-client/blob/rel/v5.7/RELEASE_NOTES.txt)); curl 8.24.0's "not from a forward proxy, not for us" check ([curl http.c](https://github.com/curl/curl/blob/curl-8_24_0/lib/http.c#L3324-L3333)); and .NET's `DoProxyAuth` gate ([HttpConnectionPool.cs](https://github.com/dotnet/runtime/blob/v11.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/ConnectionPool/HttpConnectionPool.cs#L307)).

The non-JVM stacks never put their configured proxy credentials into an in-tunnel request at all. They attach them only to the CONNECT, or to absolute-form requests sent to a forwarding proxy ([Go transport.go](https://github.com/golang/go/blob/go1.27.5/src/net/http/transport.go#L1959-L1993); [urllib3 connectionpool.py](https://github.com/urllib3/urllib3/blob/2.8.1/src/urllib3/connectionpool.py#L774-L781)). One OkHttp-based SDK also checks the TLS handshake. OpenAI's guard returns `null` when `response.handshake != null`; its comment says this also covers an application's own CONNECT inside the tunnel ([openai-java OkHttpClient.kt](https://raw.githubusercontent.com/openai/openai-java/main/openai-java-http-okhttp/src/main/kotlin/com/openai/http/okhttp/OkHttpClient.kt)). PR #571's gate checks the handshake, HTTP/2 prior knowledge and `route.requiresTunnel()`.

### 1(a): wrapping the authenticator costs connection sharing, and every guarding peer pays it

**Findings.** OkHttp reuses a pooled connection only for an equal `Address`. `Address.equalsNonHost` compares, among other fields, `proxyAuthenticator` and `proxySelector` ([OkHttp Address.kt](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/Address.kt#L194-L204)). The `newBuilder()` documentation says only that the result "shares the same connection pool, thread pools, and configuration" ([OkHttpClient.kt](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/OkHttpClient.kt#L80-L84)).

The researchers probed this on OkHttp 5.5.1 **(probe)** with three clients behind one logging proxy. A client derived with only a new timeout reused the base client's tunnelled connection, while a client derived with only a new `proxyAuthenticator` opened a **second CONNECT and a separate connection**. Afterwards `connectionPool()` was still the same object for all three clients, and it held two connections. The cost is therefore duplicate connections within one shared pool, not a second pool.

Azure's `OkHttpAsyncHttpClientBuilder(OkHttpClient)` rebuilds the client from `newBuilder()`. When any proxy options exist, including ones discovered from environment or system configuration, it installs a new `OkHttpProxySelector` and, with a username, a new `ProxyAuthenticator` ([OkHttpAsyncHttpClientBuilder.java](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core-http-okhttp/src/main/java/com/azure/core/http/okhttp/OkHttpAsyncHttpClientBuilder.java#L390-L453)). A grep of its README for "connection pool", "share" and "newBuilder" found nothing ([README](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core-http-okhttp/README.md)).

OpenAI Java (4.94.0, 2026-10-27) derives `client.newBuilder()` and replaces the `proxyAuthenticator` with a guarded wrapper. It preserves `Authenticator.NONE`'s identity. Its README says the SDK "derives a client that shares the supplied dispatcher's executor, pool, and cache" ([openai-java README](https://raw.githubusercontent.com/openai/openai-java/main/README.md); [CHANGELOG](https://raw.githubusercontent.com/openai/openai-java/main/CHANGELOG.md)).

PR #571's branch wraps the caller's authenticator only when it is not `Authenticator.NONE`. The wrapper, `TunnelGatedProxyAuthenticator`, is a `data class` whose equality is its delegate's. The `create()` KDoc states the limitation: transports created from one client share connections with each other, but not with calls made on the caller's client directly. The PR's test plan says giving the gate identity equality reddens a connection-reuse test.

| SDK | What it changes on a caller's `OkHttpClient` | Shares connections with the caller's own calls? | Cost documented? |
|---|---|---|---|
| java-sdk PR #571 | Wraps `proxyAuthenticator` if not `NONE`; wrapper equals delegate | Only when the authenticator is `NONE`; derived transports share with each other | Yes (KDoc, PR body) |
| OpenAI Java ≥ 4.94.0 | Wraps `proxyAuthenticator` (keeps `NONE`), adds interceptors, disables connection retry | Only when `NONE` (inference) | Derivation documented; the pool split is not stated |
| Azure azure-core-http-okhttp 1.15.0, clientcore | New proxy selector and authenticator whenever a proxy is configured; overrides timeouts and `followRedirects` | No, under any proxy, even without credentials (inference) | No |
| Google, Retrofit, Spring, Kubernetes, Slack, Kiota | Nothing (verbatim) | Yes | n/a |
| AWS SDK v2 | Accepts no built native client | n/a | n/a |

**What this suggests.** The pool split is not a quirk of PR #571's design. OkHttp offers no way to guard a proxy authenticator without changing `Address`, so both SDKs that guard on OkHttp pay the cost. Azure pays more: by the researchers' reading, every proxied Azure client built from a caller's client, and every separate `build()`, gets distinct selector and authenticator instances. Accepting the cost is precedent-backed.

PR #571 already does the two things the evidence recommends. It keeps `NONE` untouched, so callers without proxy auth lose nothing. Its delegate-equal wrapper lets multiple transports share connections with each other; the researchers inferred this would help, and the PR implements it.

The remaining alternatives each give something up. Using the client verbatim keeps full sharing but restores the leak for any caller who wrote the authenticator OkHttp's Javadoc shows. Rejecting a client whose `proxyAuthenticator` is not `NONE` keeps sharing and fails loudly, but forbids proxy auth on BYO clients; OpenAI does this only for WebSockets. Patches that do not touch `Address` keep sharing intact, such as the network interceptor PR #574 adds; the researchers read this from `Address.kt` and did not probe it. Whether an interceptor alone could stop the authenticator being consulted was not examined.

### 1(b): no peer labelled the in-tunnel 407 fix as breaking

**Findings.** Every peer that closed the path did so in a minor or patch release, labelled as a fix:

| Project | Release (date) | Version step | How it was labelled | Opt-out |
|---|---|---|---|---|
| Azure azure-core-http-okhttp | 1.14.0 (2026-10-27) | Minor | Changelog line: "Prevented proxy authentication retries for HTTPS endpoint 407 responses…" | None recorded |
| Apache HttpClient | 5.7 (tag 2026-12-13) | Minor | Ordinary release-note line, not a security notice | None recorded |
| fabric8 kubernetes-client | 8.0.0 (2026-09-24), 7.9.1 (2026-12-14) | Major line and patch | "Fix #8134" | None recorded |
| OpenAI Java | 4.94.0 / 4.95.0 (2026-10-27 / 31) | Minor | Changelog lines for #1280 and #1297, no breaking note | n/a |
| curl | 8.23.0 | Minor ("release number") | Change found in source only; no changelog entry located | None recorded |

Sources: [Azure CHANGELOG](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core-http-okhttp/CHANGELOG.md), [Apache RELEASE_NOTES](https://github.com/apache/httpcomponents-client/blob/rel/v5.7/RELEASE_NOTES.txt), [fabric8 CHANGELOG](https://raw.githubusercontent.com/fabric8io/kubernetes-client/main/CHANGELOG.md), [openai-java CHANGELOG](https://raw.githubusercontent.com/openai/openai-java/main/CHANGELOG.md).

At least one of these changed what a caller saw. Apache 5.6.6 threw `IllegalStateException: AuthScheme is null`, while 5.7 returns the origin's 407 **(probe)**. Pre-fix Azure would have attached the cached proxy credential to the origin request; the researchers inferred this from the 1.13.0 code and did not run it. No CVE or GitHub security advisory is attached to any of these fixes.

On java-sdk's side, `gradle.properties` declares `0.0.1-alpha.1`, and the repository has no tags or GitHub releases. Its CLAUDE.md requires `!` on a change that breaks a requirement's behaviour. PR #574 already carries `fix!:` and is stacked on #571: its branch contains #571's commits.

**What this suggests.** Peer practice on this exact change is unanimous. It is a fix, because the 200 it removes was only reachable by handing the proxy's credential to the origin. The decision is therefore about java-sdk's own rule, which is stricter than any peer's practice. SemVer reserves `0.y.z` for initial development, where "anything MAY change at any time" ([semver.org](https://semver.org/spec/v2.0.0.html)), so at `0.0.1-alpha.1` the `!` is a label with no version consequence.

The stronger argument is consistency. #571 and #574 are two halves of one protection, stacked and landing as separate squash commits. Labelling one `fix!` and the other `fix` would describe the same kind of change, "a call that used to succeed by leaking now does not", two different ways. .NET's breaking-change rules, the strictest written policy found, would class it as a grey-area behavioural break (Decision 5).

## Decision 2: most clients forward a caller's Proxy-Authorization into the tunnel

**Findings.** Probes show three behaviours for a caller-set `Proxy-Authorization` on a request to an HTTPS origin through a CONNECT proxy, plus a fourth, refusal, in undici:

| Client (version) | Caller-set header on a tunnelled request | Evidence |
|---|---|---|
| OkHttp 5.5.1 | **Forwarded to the origin**; the CONNECT never carries it | probe |
| Apache HttpClient 4.5.14, 5.6.6, 5.7 | Forwarded to the origin | probe |
| Go 1.24.7 (source 1.27.5), requests 2.34.2 / urllib3 2.8.0, curl 8.5.0 `-H` | Forwarded to the origin | probe |
| https-proxy-agent 9.1.0, gaxios 8.4.0, @azure/core-rest-pipeline 1.25.1 | Forwarded to the origin | probe |
| .NET `SocketsHttpHandler` 11.0.1 | Probably forwarded; no stripping code found | source only |
| JDK `java.net.http` 21.0.13.1 | **Never to the origin.** Moved to the CONNECT if its scheme is allowed; dropped by default, since `Basic` is disabled for tunnelling | probe |
| JDK `HttpsURLConnection` 21.0.13.1 | Dropped (removed once the tunnel is up) | probe |
| OpenAI Java (main) | Stripped before requests inside TLS tunnels or sent direct | source |
| undici 8.14.1 `ProxyAgent` | **Refused**: throws before any connection opens | probe |

Sources for the JDK and undici rows: [JDK Http1Request.java](https://github.com/openjdk/jdk/blob/d585b835cce15ea42910d0c61e31d067679eeb04/src/java.net.http/share/classes/jdk/internal/net/http/Http1Request.java#L129-L132), whose comment reads "don't send any user-supplied proxy-* headers to the target server"; [net.properties](https://github.com/openjdk/jdk/blob/d585b835cce15ea42910d0c61e31d067679eeb04/src/java.base/share/conf/net.properties); [HttpURLConnection.java](https://github.com/openjdk/jdk/blob/d585b835cce15ea42910d0c61e31d067679eeb04/src/java.base/share/classes/sun/net/www/protocol/http/HttpURLConnection.java#L2010-L2013); and [undici proxy-agent.js](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L337-L421), which throws `InvalidArgumentError('Proxy-Authorization should be sent in ProxyAgent constructor')`. Its doc comment says the check exists "to avoid a security vulnerability". A later comment cites GHSA-6cv7-626c-qhqw, where passing headers as a `Map` bypassed the guard.

OkHttp and Apache both build the CONNECT from scratch, so a caller's header can never authenticate the tunnel ([OkHttp RealRoutePlanner.kt](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/connection/RealRoutePlanner.kt#L259-L294); [Apache MainClientExec.java](https://github.com/apache/httpcomponents-client/blob/ff736d55de6705cb62893ddadc93d0e2772f0a89/httpclient/src/main/java/org/apache/http/impl/execchain/MainClientExec.java#L454-L486)). OkHttp's 2.6.0 changelog called a `Proxy-Authorization` leak to the origin fixed ([changelog_2x.md](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/docs/changelogs/changelog_2x.md#L113-L115)), yet the 5.5.1 probe shows a caller-set header reaching the origin. The notes do not reconcile the two.

Where peers want a CONNECT-only header, they provide a separate channel rather than reading the per-request header. Examples are curl's `CURLOPT_PROXYHEADER` (default `CURLHEADER_SEPARATE` since 7.42.1, after CVE-2015-3153), Go's `ProxyConnectHeader`, urllib3's `proxy_headers` and undici's constructor `token` ([CURLOPT_HEADEROPT](https://curl.se/libcurl/c/CURLOPT_HEADEROPT.html)).

Two standards bear on the question. RFC 9110 scopes `Proxy-Authorization` to "the next inbound proxy that demanded authentication" ([RFC 9110 §11.7.2](https://www.rfc-editor.org/rfc/rfc9110#section-11.7.2)). The Fetch standard makes every `proxy-` header a forbidden request-header for browsers ([Fetch](https://fetch.spec.whatwg.org/#forbidden-request-header)).

The advisories treat the header as sensitive even when the caller set it. urllib3's [CVE-2024-37891](https://osv.dev/vulnerability/GHSA-34jh-p97f-mpxf) and undici's [CVE-2024-30260](https://osv.dev/vulnerability/GHSA-m4v8-wqvr-p9f7) added caller-set `Proxy-Authorization` to their cross-origin redirect strip lists. The tunnel-leak CVEs involve the library's own stored credential: requests' [CVE-2023-32681](https://osv.dev/vulnerability/GHSA-j8r2-6x86-q33q), curl's [CVE-2003-1605](https://curl.se/docs/CVE-2003-1605.html), and curl's [CVE-2026-125701](https://curl.se/docs/CVE-2026-125701.html) (2026-12-09), an HTTP/3 origin reached through an HTTP/2 proxy.

PR #574 strips the header on every route where `route.requiresTunnel()` is true, whoever set it, including cleartext HTTP/2 tunnels. It points callers to `ProxyOptions` or `proxyAuthenticator` instead.

**What this suggests.** Stripping has a JVM precedent. The JDK's own clients never let the header reach the origin, and OpenAI Java strips it on caller-supplied OkHttp clients. It runs against the defaults of the two libraries java-sdk's users are most likely to compare with, OkHttp and Apache, and against most non-JVM clients.

The majority position has a real steelman. Read literally, RFC 9110 lets the header travel to the next inbound hop, which inside a tunnel is the origin. A caller who sets it on an HTTPS request is therefore either mistaken or talking deliberately to an origin that reads it. On OkHttp, though, stripping takes away nothing that could reach the proxy, because the CONNECT never carries the caller's header.

The choice the evidence leaves open is how stripping is signalled. The JDK drops the header silently. undici refuses with an error that names the supported channel, which surfaces the mistake instead of hiding it. Peers that strip deliberate caller input usually offer an escape hatch: urllib3's configurable strip list, and the JDK's `jdk.http.auth.tunneling.disabledSchemes`. A log line or refusal, plus a documented channel for CONNECT credentials, would put PR #574 in the company of undici and the JDK rather than alone. That is an inference, not a peer rule. Already marking it `!` is stricter than every peer's labelling (Decision 5).

## Decision 3: no peer makes a non-ASCII authority originless by policy

**Findings.** The JDK `HttpClient` keeps credentials across a redirect only when the scheme matches case-insensitively and `getRawAuthority()` is **byte-equal**. That check is absent through `jdk-24+36` and present from `jdk-25+36`, `jdk-21.0.8-ga`, `jdk-17.0.16-ga` and `jdk-11.0.28-ga` ([HttpRequestImpl.java, master](https://raw.githubusercontent.com/openjdk/jdk/master/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestImpl.java); [jdk21u 21.0.8](https://raw.githubusercontent.com/openjdk/jdk21u/jdk-21.0.8-ga/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestImpl.java)). Those are exactly the first fixed versions of CVE-2025-50059, which Red Hat describes as the client retaining sensitive headers on cross-domain redirects ([NVD](https://nvd.nist.gov/vuln/detail/CVE-2025-50059); [Red Hat](https://access.redhat.com/security/cve/cve-2025-50059)). The same client refuses any raw non-ASCII host at request construction with `IllegalArgumentException: unsupported URI` ([HttpRequestBuilderImpl.java](https://raw.githubusercontent.com/openjdk/jdk/master/src/java.net.http/share/classes/jdk/internal/net/http/HttpRequestBuilderImpl.java)).

The researchers ran every redirect probe below with `Authorization` and `Cookie` on the seed:

| Library (version) | What "same origin" compares | Byte-identical non-ASCII seed and target | ı / İ lookalike of an ASCII seed |
|---|---|---|---|
| JDK `HttpClient` (25+, 21.0.8+, 17.0.16+, 11.0.28+) | Scheme plus raw authority bytes | Same, but the client cannot send a non-ASCII host | Different |
| OkHttp 5.5.1 | Its own UTS #46 canonical host, port and scheme | **Kept (probe)** | Authorization dropped (probe) |
| Apache HttpClient 5.7 | **Unicode `equalsIgnoreCase`** on host | Redirect refused, by accident (`?` mangling) (probe) | **Followed with Authorization and Cookie (probe)** |
| google-http-client 2.2.1 | Unicode `equalsIgnoreCase` on the raw host | Judged same origin (source) | **Judged same origin** (source, not run) |
| Go 1.27.5 | Byte-equal `Host` first, then punycode and ASCII lowercase | Kept (probe) | Stripped (probe) |
| undici `fetch` 8.14.1; Azure JS 1.25.1 | WHATWG URL origin | Kept; followed (probe) | Stripped; not followed (probe) |
| httpx 0.29.0; urllib3 2.8.1 | IDNA 2008 canonical host | Kept (probe) | Stripped (probe) |
| requests 2.34.2 | `urlparse` hostname | Relative `Location` kept; absolute stripped as a side effect (probe) | Stripped (probe) |
| azure-core Python 1.41.0 | Raw netloc, Unicode `str.lower()` | Relative kept; absolute refused by a parse error (probe) | not recorded |
| curl 8.24.0 | ACE name after IDN conversion (TR46) | Same (source) | Different (source) |

Sources: [OkHttp 5.5.1 sources](https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp-jvm/5.5.1/okhttp-jvm-5.5.1-sources.jar), [httpclient5 5.7 sources](https://repo1.maven.org/maven2/org/apache/httpcomponents/client5/httpclient5/5.7/httpclient5-5.7-sources.jar), [google-http-client 2.2.1 sources](https://repo1.maven.org/maven2/com/google/http-client/google-http-client/2.2.1/google-http-client-2.2.1-sources.jar), [Go client.go](https://raw.githubusercontent.com/golang/go/go1.27.5/src/net/http/client.go), [undici util.js](https://raw.githubusercontent.com/nodejs/undici/main/lib/web/fetch/util.js), [httpx _client.py](https://raw.githubusercontent.com/encode/httpx/master/httpx/_client.py), [curl peer.c](https://raw.githubusercontent.com/curl/curl/curl-8_24_0/lib/peer.c).

The four lookalikes split cleanly by comparison method ([UTS #46 mapping table](https://www.unicode.org/Public/idna/latest/IdnaMappingTable.txt); [URL Standard](https://url.spec.whatwg.org/)):

| Comparison | ı (U+0131) vs i | İ (U+0130) vs i | Kelvin K (U+212A) vs k | ſ (U+017F) vs s |
|---|---|---|---|---|
| Java `String.equalsIgnoreCase` (21.0.13, probe) | **equal** | **equal** | equal | equal |
| UTS #46 / WHATWG URL / OkHttp `HttpUrl` (probe) | `xn--bm-gpa`: different | `xn--ibm-8dc`: different | `k`: same | `s`: same |
| `java.net.IDN.toASCII`, IDNA 2003 (probe) | different | different | same | same |
| Go 1.27.5 redirect check (probe) | different | different | different | different |
| Go `strings.EqualFold`; Python `casefold` (probe) | different | different | equal | equal |

Apache 5.7 shows the hazard end to end. Its Unicode `equalsIgnoreCase` judged `ıbm.example` the same authority as `ibm.example`, and a percent-encoded `Location` was followed with `Authorization: Bearer secret` and `Cookie: c=1` attached. The probe used a custom resolver. Under HC5's default resolver, which applies `IDN.toASCII`, the researchers infer the request would go to `xn--bm-gpa.example`; that resolver was not run.

No CVE in any surveyed library concerns Unicode case folding in a redirect check. The nearest analogues all mismatch the string compared with the host dialled: in curl's [CVE-2016-8625](https://curl.se/docs/vuln.json), IDNA 2003 sent `straße.de` to `strasse.de`; in curl's CVE-2022-42916 and CVE-2022-43551, an HSTS check compared IDN-converted names with unconverted ones; and in Go's [CVE-2026-39821](https://vuln.go.dev/ID/GO-2026-5026.json), punycode that decodes to pure ASCII slipped past host checks. Each fix made the check and the connection use the same canonical name.

PR #575's own description notes the same IDNA divergence inside java-sdk: `java.net.IDN` maps `straße.example` to `strasse.example`, while OkHttp connects to `xn--strae-oqa.example`.

**What this suggests.**

*Option (B) is the peer consensus.* It is literally the JDK's post-CVE rule, Go's first check, and what OkHttp, undici, httpx, urllib3, curl and Azure JS reach through canonicalisation. It is safe against lookalikes because nothing is folded: a byte-identical authority reaches the same host under any deterministic parser. Its only cost is over-stripping ASCII-case and default-port variants, such as `Example.com` vs `example.com` or `h` vs `h:443`. The JDK accepts that cost; the researchers did not probe it.

*Option (A) has no policy-level peer.* Its matches are accidents with their own defects. HC5 refuses the redirect outright; requests and azure-core Python lose credentials only for absolute `Location` headers; and node-fetch and follow-redirects strip credentials but then connect to a mojibake host.

*Option (C) is safe only where the comparison uses the same parse as the connection, as in OkHttp.* java-sdk has two transports whose parsers disagree on hostile authorities. On `https://good.example\@evil.example/`, `java.net.URI` throws while OkHttp reads host `good.example`; on a double `@`, `java.net.URI` reports no host while OkHttp takes the last `@`. A single comparison in `sdk-core` without PR #575's authority check could not match both transports (inference).

*On lookalikes, peers do not special-case characters.* They compare the IDNA-canonical host they dial, which makes ı and İ different hosts and Kelvin K and ſ the same host, automatically. To keep K and ſ as same-origin, java-sdk would have to canonicalise with each transport's own algorithm, not `java.net.IDN`, which diverges from OkHttp on `ß`. Byte equality plus "anything else non-ASCII is cross-origin" is the minimum that is safe for both transports. Go 1.27 and azure-core Python pay the same over-stripping cost for that minimum.

## Decision 4: peers pin JDK-dependent outcomes per version and never accept either

**Findings.** The JDK history behind PR #575's rows runs as follows. JDK 8u121 stopped splitting an authority with several `@` ([URLStreamHandler @ jdk8u121-b13](https://github.com/openjdk/jdk8u/blob/jdk8u121-b13/jdk/src/share/classes/java/net/URLStreamHandler.java#L172-L183)). The July 2019 updates (8u222, 11.0.4, 13) added connect-time "Illegal character found in user-info/host" checks ([IPAddressUtil @ jdk8u222-b10](https://github.com/openjdk/jdk8u/blob/jdk8u222-b10/jdk/src/share/classes/sun/net/util/IPAddressUtil.java)). JDK 20 moved those checks into the `URL` constructors with wider masks ([JDK-8293590](https://bugs.openjdk.org/browse/JDK-8293590); [CSR JDK-8294592](https://bugs.openjdk.org/browse/JDK-8294592)). The opt-out `-Djdk.net.url.delayParsing` still exists at JDK 25 and master, but "may be removed in a future release" ([JDK-8295750](https://bugs.openjdk.org/browse/JDK-8295750)). JDK 20 also deprecated every public `URL` constructor ([JDK-8294241](https://bugs.openjdk.org/browse/JDK-8294241)).

The researchers probed Temurin 8u514, 11.0.33 and 17.0.21, OpenJDK 21.0.13 and Temurin 25.0.5. `new URL("http://a\\b@host/")` constructs on 8, 11 and 17 and throws `MalformedURLException` on 21 and 25 unless `delayParsing` is set. On 8–17, `connect()` throws the same message.

| Project | JDKs its CI tests on (Dec 2026) | How a JDK-dependent outcome is asserted |
|---|---|---|
| OkHttp | 8, 11, 17, 21; 24 in a separate job | Own `HttpUrl` parser; `PlatformRule.expectFailureFromJdkVersion`, which fails if an expected failure passes |
| Apache HttpClient 5 | 8, 11, 17, 21, 25 | No JDK gates; converts to `java.net.URL` only where a JDK API needs one, and tolerates failure |
| google-http-java-client | 8, 11, 17, 25; 21 as test runtime | Ternary on `java.version`; one `assumeTrue` skip with a TODO |
| Netty 4.2 | 8 (tests), 11, 17, 21, 24, 25, 26 | Catch the new exception, then `assertTrue(javaVersion() >= 15)` |
| Azure SDK for Java core | 8, 11, 17, 21, 25 | Complementary `@EnabledForJreRange` tests |
| AWS SDK for Java v2 | Not public | Complementary `@EnabledForJreRange` tests citing the JDK bug |
| OpenJDK `EarlyOrDelayedParsing` | Four parsing modes | Exactly one asserted outcome per mode |

Sources: [OkHttp PlatformRule.kt](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp-testing-support/src/main/kotlin/okhttp3/testing/PlatformRule.kt#L133-L143), [AWS SdkNumberTest.java](https://github.com/aws/aws-sdk-java-v2/blob/e3d45e5a20599f909e95268c6ccbe53852ffa789/core/sdk-core/src/test/java/software/amazon/awssdk/core/SdkNumberTest.java#L102-L118), [Netty SSLEngineTest.java](https://github.com/netty/netty/blob/12b80b9df0c8d75486d7d64df0e41616e56b7946/handler/src/test/java/io/netty/handler/ssl/SSLEngineTest.java#L1166-L1172), [google-http ApacheHttpTransportTest.java](https://github.com/googleapis/google-http-java-client/blob/c7b770de82a01c406f93ef5be57e1dc525457ac6/google-http-client-apache-v2/src/test/java/com/google/api/client/http/apache/v2/ApacheHttpTransportTest.java#L230-L233), [EarlyOrDelayedParsing.java](https://github.com/openjdk/jdk/blob/jdk-25%2B36/test/jdk/java/net/URL/EarlyOrDelayedParsing.java#L414-L440). None of the seven checkouts sets `jdk.net.url.delayParsing`, and none has a test pinning `java.net.URL`'s handling of malformed authority input.

**What this suggests.**

*Conditional is the peer-shaped answer.* Each row should expect acceptance on JDK ≤ 19, or when `delayParsing` is empty or `true`, and the `MalformedURLException` otherwise. The researchers sketched the gate so it mirrors `IPAddressUtil.MASKS`.

*Unconditional acceptance has no precedent.* It would also turn a future regression on JDK 8–19 into a silent pass.

*Deferring is free only while tests run on JDK 8 alone.* The probe table shows the rows fail deterministically on the first JDK 20+ run, so a fix cannot be deferred past the change that adds one.

*The longer-term direction is in the code, not the tests.* OkHttp parses with its own `HttpUrl`, Azure is migrating to `URI`, and HttpClient 5 tolerates a failed conversion. The JDK 20 refusal is not new semantics: JDK 8u222+, 11.0.4+ and 17 already refused these inputs at `connect()`, with byte-identical messages. A row asserting that JDK 8 accepts `a\b` as userinfo therefore pins a detail the `URL` Javadoc has disclaimed since JDK 20.

## Decision 5: security behaviour changes ship as fixes, with opt-outs for deliberate input

**Findings.** Written policies define "breaking" against a public API, and most give no security exemption:

| Policy | Does a behaviour-only change count as breaking? | Security carve-out |
|---|---|---|
| SemVer 2.0.0 | Yes, if the behaviour is documented, since the public API "could … exist strictly in documentation" | None |
| Conventional Commits 1.0.0 | `!` marks a "breaking API change", otherwise undefined | None |
| .NET runtime rules (linked from Azure's .NET guidelines) | Yes: narrowing accepted input, or a new exception type, is "Bucket 2"; often "Accepted with compat switch"; a more-derived exception is allowed | None |
| Go 1 compatibility and GODEBUG | Fixing insecure behaviour is permitted; a GODEBUG setting restores the old behaviour for at least two years | **Explicit** |
| Azure SDK release policy | Majors for breaking changes; the changelog files "any security fixes" under **Bugs Fixed** | Implicit |
| AWS SDK for Java v2 | A minor "MAY contain backward-incompatible changes" | None |

Sources: [SemVer](https://semver.org/spec/v2.0.0.html), [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/), [dotnet breaking-change-rules.md](https://github.com/dotnet/runtime/blob/main/docs/coding-guidelines/breaking-change-rules.md), [dotnet breaking-changes.md](https://github.com/dotnet/runtime/blob/main/docs/coding-guidelines/breaking-changes.md), [Go GODEBUG](https://go.dev/doc/godebug), [Azure release policy](https://azure.github.io/azure-sdk/policies_releases.html), [AWS VERSIONING.md](https://github.com/aws/aws-sdk-java-v2/blob/master/VERSIONING.md).

In practice, peers shipped all four kinds of change in patch or minor releases:

| Kind of change | Shipped as breaking | Shipped as a fix (examples) | Opt-out provided |
|---|---|---|---|
| 1. Stop sending proxy credentials or `Proxy-Authorization` to the origin | None found | OkHttp 2.6.0, requests 2.31.0, urllib3 1.26.19 / 2.2.2 / 2.8.1, undici 5.28.3 / 6.6.1, google-http-java-client 2.2.1, JDK 8u111 | urllib3 (configurable list), JDK (system property); none in requests, undici, OkHttp or google-http |
| 2. Stop re-sending `Authorization` or `Cookie` on redirects | OkHttp 2.0.0 (a major); Azure.Core 1.23.0 cookies under **Breaking Changes**, in a minor | Go 1.22.1 / 1.23.5, requests 2.20.0, urllib3 1.26.17, curl 7.58.0 / 7.83.0, Azure.Core 1.59.0, Azure JS 1.8.0 | curl `--location-trusted`, urllib3, azure-core Python `disable_redirect_cleanup`; none in Go or requests |
| 3. Refuse URLs or redirects previously followed | None found | Azure JS 1.23.0, Azure.Core 1.33.0, google-http-java-client 2.2.1, curl 7.19.4, OkHttp 2.6.0 / 5.5.0 | Azure JS `allowCrossOriginRedirects`, curl `CURLOPT_REDIR_PROTOCOLS`, Go GODEBUG |
| 4. New or different exception for invalid input | None found | Azure.Core 1.66.0-beta.1, requests 2.27.0, azure-core Java 1.62.0 | requests chose a subclass of the old exception types |

Sources: [requests HISTORY.md](https://github.com/psf/requests/blob/main/HISTORY.md), [urllib3 CHANGES.rst](https://github.com/urllib3/urllib3/blob/main/CHANGES.rst), [Azure.Core CHANGELOG](https://github.com/Azure/azure-sdk-for-net/blob/main/sdk/core/Azure.Core/CHANGELOG.md), [core-rest-pipeline CHANGELOG](https://github.com/Azure/azure-sdk-for-js/blob/main/sdk/core/core-rest-pipeline/CHANGELOG.md), [curl CVE-2018-1000007](https://curl.se/docs/CVE-2018-1000007.html), [JDK 8u111 release notes](https://www.oracle.com/java/technologies/javase/8u111-relnotes.html).

The one Conventional Commits peer with a concrete case is google-http-java-client 2.2.1 (patch, 2026-12-10). It landed as `fix:` without `!`, although it strips `Cookie` and `Proxy-Authorization` cross-origin and refuses https→http downgrades ([PR #2200](https://github.com/googleapis/google-http-java-client/pull/2200)). release-please would have made a `!` a major release.

The clearest worked examples of a behaviour change shipped with an escape hatch are curl 7.58.0, whose advisory says the fix "creates a slight change in behavior" and adds `--location-trusted` for callers who want the old one; Azure.Core 1.59.0, whose entry tells callers who depended on the old behaviour to build a separate client for the redirect target; and azure-core Java 1.62.0's staged `AZURE_NON_PROXY_PARSER_VERSION`, which is opt-in now with the default flip announced for later ([azure-core Java CHANGELOG](https://github.com/Azure/azure-sdk-for-java/blob/main/sdk/core/azure-core/CHANGELOG.md)).

**What this suggests.** The dominant peer practice is to ship the change as a fix, describe the behaviour change in the note, and add an opt-out when the change overrides something the caller set on purpose. Pure leaks of a secret the caller never meant to send there shipped with no opt-out: requests 2.31.0, undici, Go's redirect CVEs and OkHttp 2.6.0.

Mapped onto the three PRs, **#571** is a pure leak fix, the category where no peer gave an opt-out or a `!`. **#574** strips a header the caller set deliberately, the category where urllib3 and the JDK gave escape hatches. **#575** stops carrying credentials on hops some callers legitimately make, such as `https://bücher.example` to itself, the category where Azure JS and curl gave switches. Where a change throws a new exception, the .NET rule and requests' practice both point to throwing a subclass of the exception previously thrown, which avoids the break altogether. java-sdk's `!` rule is stricter than every peer's practice, so the only risk the evidence identifies is applying it unevenly across the stack.

## Decision 6: most SDKs use a caller's client verbatim, and only OpenAI Java guards it

**Findings.** All four supply models are in use, and several SDKs offer more than one:

| Model | SDKs | Guards proxy credentials on the caller's client? |
|---|---|---|
| Built client used verbatim | Google `ApacheHttpTransport`, gax `HttpTransport`, Retrofit, Spring (JDK and HttpComponents factories), Kubernetes `ApiClient`, Slack, Kiota / Microsoft Graph, Firebase, Elasticsearch Rest5 `setHttpClient`; java-sdk `create()` on `main` | **No** |
| Built client derived and patched | Azure OkHttp, clientcore and Netty builders; **OpenAI Java ≥ 4.94.0**; java-sdk PRs #571 and #574 | **OpenAI only**; Azure guards only its own `ProxyOptions` credentials |
| Native builder, finished by the SDK | Azure JDK `HttpClient`, Twilio | Azure scopes only its own `java.net.Authenticator` |
| Configuration callback, or a preconfigured builder handed to the caller | Elasticsearch, OpenSearch, fabric8, Microsoft Graph `GraphClientFactory`, Google `newDefaultHttpClientBuilder()` | fabric8 guards only its own `Config` proxy |
| SDK options plus an SPI | AWS SDK v2, Anthropic Java, Stripe | Not applicable. On their own paths: AWS scopes to the proxy; Anthropic and Stripe have no guard (inferred) |

Sources: [OpenAI's OkHttpClient.kt](https://raw.githubusercontent.com/openai/openai-java/main/openai-java-http-okhttp/src/main/kotlin/com/openai/http/okhttp/OkHttpClient.kt), [Google ApacheHttpTransport.java](https://raw.githubusercontent.com/googleapis/google-http-java-client/main/google-http-client-apache-v2/src/main/java/com/google/api/client/http/apache/v2/ApacheHttpTransport.java), [fabric8 OkHttpClientBuilderImpl.java](https://raw.githubusercontent.com/fabric8io/kubernetes-client/main/httpclient-okhttp/src/main/java/io/fabric8/kubernetes/client/okhttp/OkHttpClientBuilderImpl.java), [Azure JdkHttpClientBuilder.java](https://raw.githubusercontent.com/Azure/azure-sdk-for-java/main/sdk/core/azure-core-http-jdk-httpclient/src/main/java/com/azure/core/http/jdk/httpclient/JdkHttpClientBuilder.java), [Anthropic OkHttpClient.kt](https://raw.githubusercontent.com/anthropics/anthropic-sdk-java/main/anthropic-java-client-okhttp/src/main/kotlin/com/anthropic/client/okhttp/OkHttpClient.kt), [Stripe HttpURLConnectionClient.java](https://raw.githubusercontent.com/stripe/stripe-java/master/src/main/java/com/stripe/net/HttpURLConnectionClient.java).

**Google uses the caller's client verbatim and documents the caller's duties.** Its Javadoc says "in the previous version, we overrode several settings. However, we are no longer able to do so", and asks callers to disable redirects and retries themselves.

**OpenAI derives from the caller's client and documents every change.** It rejects SDK proxy, TLS, pool, dispatcher and redirect setters combined with a supplied client at `build()`. Its README calls caller interceptors and authenticators "trusted application code".

**Azure derives from the caller's client and overrides it silently.** It always re-applies timeouts and `followRedirects`, and replaces the proxy whenever one is configured, including from the environment. None of this appears in the constructor Javadoc.

**Microsoft Graph's official Java proxy sample installs an `Authenticator` that unconditionally adds `Proxy-Authorization`** ([Microsoft Learn](https://learn.microsoft.com/en-us/graph/sdks/customize-client?tabs=java)). That is the pattern OkHttp routes origin 407s into.

In autumn 2026, fabric8 (8.0.0, Sep 24), Azure (1.14.0, Oct 27) and OpenAI (4.94.0 / 4.95.0, Oct 27 / 31) all fixed proxy credentials leaking into tunnels. All three fixed the SDK's own path. Only OpenAI extended the fix to caller-supplied clients.

On java-sdk's `main`, both transports already offer two routes. `create()` takes a built client and "does not clone or rebuild" it. `builder()` builds the client from `ProxyOptions` or `proxyFromEnvironment()`. The OkHttp builder warns that it ignores a custom challenge handler and tells Digest users to "pass a pre-configured OkHttpClient with your own proxyAuthenticator to create()" (`OkHttpTransport.kt` on `main`). In `docs/product-spec.md`, TRANSPORT-30 says proxy credentials "MUST NOT be answered to an origin-server (401) challenge", and it is worded around "the SDK's proxy configuration".

**Why the transport handles proxies at all, and why verbatim does not avoid the problem (inference).** There are three reasons.

*The SDK-built route needs somewhere to put proxy settings.* Every SDK that builds its own client exposes them on its transport or HTTP-client builder: AWS `ProxyConfiguration`, Azure `ProxyOptions`, Anthropic's `proxy` and `proxyAuthenticator`, Slack's `SlackConfig`, fabric8's `Config`. Several also read `HTTPS_PROXY` (Azure under `java.net.useSystemProxies`, gaxios, Go's `ProxyFromEnvironment`).

*Reading "whatever config the caller has" cannot inspect the part that matters.* OkHttp exposes the proxy authenticator only as code, an `authenticate(route, response)` callback ([Authenticator.kt](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/Authenticator.kt#L77-L88)). An SDK can trust it, wrap it or refuse it, but cannot read the credential out of it.

*Verbatim relocates the leak rather than removing it.* OkHttp delivers the origin's 407 to whatever authenticator the caller installed. OkHttp's own example and its built-in `JAVA_NET_AUTHENTICATOR` both answer it, and java-sdk's builder steers Digest users to exactly that route. The hazard is OkHttp-specific. The JDK clients filter `proxy-*` headers off tunnels, and the Go, Python and Node stacks keep proxy credentials on the connection, so they are immune by construction.

**What this suggests.** Two coherent positions have precedent.

*Verbatim plus documentation (Google's model).* This is simplest and keeps full connection sharing. It leaves TRANSPORT-30's guarantee to the caller on BYO clients, and the spec's wording around "the SDK's proxy configuration" arguably permits that.

*Derive, guard and document (OpenAI's model, which #571 and #574 follow).* This keeps the guarantee everywhere, at the pool cost in Decision 1(a).

Accepting a builder instead of a client changes nothing material. The authenticator still ends up in a client the SDK must trust or wrap, and the two builder-model SDKs found (Azure JDK, Twilio) overwrite caller settings. The position the evidence argues against is Azure's middle path, which derives from the caller's client, overrides settings silently, and guards only credentials the SDK itself configured. Real SDKs do take a caller's `OkHttpClient` routinely: Azure, OpenAI, Kubernetes, Retrofit, Slack and Kiota/Graph. Only one of them also protects the proxy credentials inside it.

## What the researchers could not verify

**Proxy behaviour.** No Azure, AWS or Google Java client was run; their rows combine code reading with probes of the underlying libraries, and Azure Vert.x, the AWS CRT client and reactor-netty pool keying were not verified at all. Every JVM proxy probe ran over HTTP/1.1, so no library was probed with HTTP/2 inside a tunnel. The GitHub search of OkHttp's tracker failed, and no NVD or GHSA search was run for OkHttp, Apache or the JDK, so an existing report or CVE cannot be ruled out. The link between JDK 8u111's Basic-tunnelling default and CVE-2016-5597 is unverified because Oracle's pages returned 403. On the non-JVM side, .NET was read and never run for lack of a runtime; for the proxy cases Go was probed at 1.24.7 but read at 1.27.5; curl was probed at 8.5.0, and its 8.23.0 change was found only in source, with no commit or changelog entry located. The text of undici's GHSA-6cv7-626c-qhqw was unreadable, curl CVE-2026-86414's first listed fix version (8.14.3) looks out of sequence with its date, and gRPC transports were out of scope.

**Bring-your-own client models.** Every finding in Decision 6 comes from code read at default branches without commit SHAs, because the GitHub API was blocked, and none was probed against a live proxy. The Anthropic and Stripe leak paths are inferences from code, and AWS's service-client builder signatures come from its documentation rather than its source.

**Redirects.** google-http-client 2.2.1 was not run end to end, the JDK `HttpClient` was not run with a non-ASCII `Location`, and its JDK 25+ rows come from source (the 21.0.13.1 run shows the backported check working). HC5's default resolver was not run, so the dotless-i request reaching `xn--bm-gpa.example` is inferred. Azure .NET's token re-stamping is inferred from pipeline order, and curl's IDN handling and .NET's `Uri` treatment of the lookalikes were not probed. The link between CVE-2025-50059 and the raw-authority check rests on matching version numbers and Red Hat's description, not a public bug ID. Advisories for Vert.x and a2a-java-sdk surfaced in search results but were not fetched.

**JDK-version tests.** AWS's CI matrix is private, JDK 18, 19, 22–24, 26 and 27 were not probed, and the bug IDs behind the 8u121 and July 2019 changes are not public. No peer has a test of exactly this class, so the recommendation extrapolates from how peers treat other JDK-dependent outcomes. Whether java-sdk's own production code hands raw input to `java.net.URL` was not examined.

**Breaking-change policies.** OkHttp, requests and urllib3 have no written policy, so their positions come from changelogs. The Azure.Core 1.23.0 cookie change states no motivation, and the details of google-http PR #2200 come from a summarising fetch rather than the diff. One apparent gap closes across notes: the policy researcher could not tell whether Azure Java strips `Authorization` on redirects, but the redirect researcher's reading of azure-core 1.62.0's `RedirectPolicy` shows it does, on every hop, with no host comparison ([azure-core 1.62.0 sources](https://repo1.maven.org/maven2/com/azure/azure-core/1.62.0/azure-core-1.62.0-sources.jar)).

## Conclusion

Across the three PRs, the evidence shows where credential safety usually lives: in the HTTP library, not the SDK. The JDK filters `proxy-*` headers off tunnels, Apache 5.7 and curl 8.23 stopped treating an origin's 407 as a proxy challenge, and the Go, Python and Node stacks keep proxy credentials on the connection. OkHttp is the gap. java-sdk's transport compensates for it, as Azure, fabric8 and OpenAI Java all did within the same six weeks of 2026. Read that way, the pool cost and the derive-and-patch shape are consequences of OkHttp's API, not discretionary design. A report to OkHttp, of which the researchers found none, would be the peer-shaped complement to the wrapper rather than a replacement for it.

Two points of departure remain. On labels, java-sdk's rule is stricter than any peer's practice. At `0.0.1-alpha.1` the strict label is almost free, so the real risk is inconsistency between the stacked #571 and #574. On #575, the evidence moves the question from how strict to be to what to compare. No peer bans non-ASCII hosts. The ones that resist lookalikes simply never use Unicode case folding, and they compare what they dial. Option (B) is therefore the minimum that matches the JDK's own post-CVE rule, and comparing the canonical host each transport actually dials is the later upgrade that would also restore Kelvin-sign and long-s hosts as same-origin.
