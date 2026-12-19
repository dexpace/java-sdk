# Credentials on redirect in non-JVM HTTP clients and cloud SDKs (non-ASCII, IDN and lookalike hosts)

Scope and method. Behaviour was established from source at a named tag, branch or published version, fetched
on 2026-12-19, and, where marked **(probe)**, by running the library against a fake transport or a local
HTTP server whose resolver maps every host name to 127.0.0.1. Each probe sent `Authorization`, `Cookie`,
`Proxy-Authorization` and a custom `X-Api-Key` header to a seed URL that answered `302` with the `Location`
under test. Every probe recorded which headers reached the second hop. Where a Location held raw non-ASCII
text, the probe sent it as UTF-8 bytes, as a server would. Probes ran outside the java-sdk repository. They
live in a scratch directory and have no public URL, so each probe-backed claim also cites the source that
explains it.

Probe cases used throughout ("lookalike" here means a host that Java's `String.equalsIgnoreCase` treats as
equal to an ASCII host; see the Java contrast under Question 2):

| Case | Seed | Location |
|---|---|---|
| same non-ASCII host, relative | `https://bücher.example/a` | `/b` |
| same non-ASCII host, absolute (byte-identical authority) | `https://bücher.example/a` | `https://bücher.example/b` |
| non-ASCII seed to its own punycode | `https://bücher.example/a` | `https://xn--bcher-kva.example/b` |
| dotless i U+0131 | `https://ibm.example/a` | `https://ıbm.example/b` |
| dotted I U+0130 | `https://ibm.example/a` | `https://İbm.example/b` |
| Kelvin sign U+212A | `https://kbm.example/a` | `https://Kbm.example/b` (Kelvin K) |
| long s U+017F | `https://stripe.example/a` | `https://ſtripe.example/b` |
| ASCII case change | `https://example.com/a` | `https://EXAMPLE.com/b` |
| scheme downgrade, port change, subdomain, cross host | `https://example.com/a` | `http://example.com/b`, `https://example.com:8443/b`, `https://api.example.com/b`, `https://evil.example/b` |

## Q1. Per library: on a same-host redirect are Authorization and Cookie kept, on a cross-host redirect stripped, and what counts as "same"?

### Takeaway
Every surveyed library keeps credentials on a same-host hop and strips at least `Authorization` on a cross-host
hop. They disagree on the edges. Go net/http, node-fetch and follow-redirects allow subdomains. Go and
node-fetch ignore port changes, and Go also ignores scheme changes. .NET HttpClient strips `Authorization` on
every redirect. Custom API-key headers are forwarded everywhere unless the caller opts in to stripping them.
Some cloud SDK stacks **re-stamp** the token on each hop because their auth step runs below the redirect loop:
azure-core Python, Azure .NET when redirects are enabled (inferred), and Go `x/oauth2` under net/http. Each
then needs its own origin check. Azure Python has a sticky cleanup policy keyed to the original domain, and
`x/oauth2` has no check at all. Azure JS instead runs auth above the loop, drops `Authorization` on every
followed hop and, since 2026, refuses cross-origin redirects by default. cloud.google.com/go/auth stopped
following redirects in December 2026.

### Cited Findings

#### WHATWG Fetch Standard and Node undici
- On a redirect, Fetch removes only the "CORS non-wildcard request-header name" headers, and that set is
  exactly `Authorization`. The step reads: "If request's current URL's origin is not same origin with
  locationURL's origin, then for each headerName of CORS non-wildcard request-header name, delete headerName
  from request's header list. I.e., the moment another origin is seen after the initial request, the
  `Authorization` header is removed." The spec text was "Living Standard — Last Updated 17 December 2026" —
  [Fetch, HTTP-redirect fetch](https://fetch.spec.whatwg.org/#http-redirect-fetch);
  [CORS non-wildcard request-header name](https://fetch.spec.whatwg.org/#cors-non-wildcard-request-header-name)
- "Same origin" in Fetch is the URL origin tuple, compared after URL parsing: scheme, host and port. In undici
  this is `A.protocol === B.protocol && A.hostname === B.hostname && A.port === B.port` on WHATWG `URL`
  objects — [undici lib/web/fetch/util.js `sameOrigin` (main, 8.14.1)](https://raw.githubusercontent.com/nodejs/undici/main/lib/web/fetch/util.js)
- undici's `fetch` deletes more than the spec does on a cross-origin hop: `authorization`,
  `proxy-authorization`, `cookie` and `host`. The source comments that "Cookie" and "Host" are forbidden
  request-headers, which undici does not implement —
  [undici lib/web/fetch/index.js (main, 8.14.1)](https://raw.githubusercontent.com/nodejs/undici/main/lib/web/fetch/index.js)
- undici's non-fetch redirect handler (`interceptors.redirect`, `request`, `stream`) strips `authorization`,
  `cookie` and `proxy-authorization`, plus any configured `stripHeadersOnCrossOriginRedirect`, when
  `new URL(requestOrigin).origin !== origin` —
  [undici lib/handler/redirect-handler.js (main)](https://raw.githubusercontent.com/nodejs/undici/main/lib/handler/redirect-handler.js)
  (read, not probed)
- **(probe, undici 8.14.1 fetch)** Same host and ASCII case change: all four headers kept. Port change,
  subdomain and cross host: only `x-api-key` survives —
  [undici fetch index.js](https://raw.githubusercontent.com/nodejs/undici/main/lib/web/fetch/index.js)

#### Go net/http (go1.27.5, the current release per go.dev/VERSION on 2026-12-19)
- The redirect loop strips sensitive headers only when `reqs[0].URL.Host != req.URL.Host` **and**
  `shouldCopyHeaderOnRedirect` returns false. Once set, `stripSensitiveHeaders` stays true for the rest of the
  chain. The comparison is always against the **first** request, `reqs[0]` —
  [go1.27.5 src/net/http/client.go](https://raw.githubusercontent.com/golang/go/go1.27.5/src/net/http/client.go)
- The sensitive set is `Authorization`, `Www-Authenticate`, `Cookie`, `Cookie2`, `Proxy-Authorization` and
  `Proxy-Authenticate` — [go1.27.5 client.go](https://raw.githubusercontent.com/golang/go/go1.27.5/src/net/http/client.go).
  `Proxy-Authorization` and `Proxy-Authenticate` were added by the CVE-2025-4673 fix (Go 1.23.10 and
  1.24.4); the set in go1.24.0 lacks them —
  [GO-2025-3751](https://vuln.go.dev/ID/GO-2025-3751.json);
  [go1.24.0 client.go](https://raw.githubusercontent.com/golang/go/go1.24.0/src/net/http/client.go)
- "Same" means the destination is the same host or a subdomain of it (`isDomainOrSubdomain`). The check uses
  `Hostname()`, so **port is ignored**, and it never looks at the scheme, so **https to http on the same host
  keeps credentials** — [go1.27.5 client.go](https://raw.githubusercontent.com/golang/go/go1.27.5/src/net/http/client.go).
  **(probe go1.27.5 and go1.24.7)** https to http, port change and subdomain all kept `Authorization`,
  `Cookie` and `Proxy-Authorization`. Cross host kept only `X-Api-Key`.
- An explicit `Cookie` header is treated as scoped to `*.domain`. Code comment: "for outgoing requests with the
  Cookie header set directly, we don't know their scope, so we assume it's for *.domain.com". Jar cookies
  follow their own Set-Cookie scope — [go1.27.5 client.go](https://raw.githubusercontent.com/golang/go/go1.27.5/src/net/http/client.go)
- `GODEBUG` has no setting that affects redirect header copying in go1.27.5. The `net/http` entries are
  `http2client`, `http2debug`, `http2server`, `httpcookiemaxnum`, `httplaxcontentlength`, `httpmuxgo121`,
  `httpservecontentkeepheaders` and `httpservecontentmaxranges` —
  [go1.27.5 internal/godebugs/table.go](https://raw.githubusercontent.com/golang/go/go1.27.5/src/internal/godebugs/table.go)

#### Python requests (main, `__version__` 2.34.2; PyPI 2.34.2 probed)
- `rebuild_auth` deletes `Authorization` when `should_strip_auth(original_url, url)` is true.
  `should_strip_auth` compares `urlparse(...).hostname` of the **previous hop** (`response.request.url`) with
  the new URL. It strips on any hostname change, on a scheme change other than http to https on default
  ports, and on a port change other than between the scheme's default and an omitted port. It then re-adds
  `.netrc` credentials for the new host when `trust_env` is set —
  [requests src/requests/sessions.py (main)](https://raw.githubusercontent.com/psf/requests/main/src/requests/sessions.py)
- `resolve_redirects` always pops an explicit `Cookie` header on every hop and rebuilds it from the cookie jar.
  `rebuild_proxies` always deletes `Proxy-Authorization` and re-derives it from the proxy URL —
  [sessions.py](https://raw.githubusercontent.com/psf/requests/main/src/requests/sessions.py)
- **(probe 2.34.2)** Same host: `Authorization`, `Cookie` (jar-derived) and `X-Api-Key` kept, and the explicit
  `Cookie` header and `Proxy-Authorization` dropped. Cross host, subdomain and port change: `Authorization`
  stripped, `X-Api-Key` kept. A cookie passed per request via `cookies={"jar": "1"}` **was sent to
  `evil.example` on the cross-host hop**, because it is put in the jar with no domain. ASCII case change
  (`example.com` to `EXAMPLE.com`): `Authorization` kept, because `urlparse().hostname` lowercases.

#### Python httpx (master, 0.29.0; PyPI 0.29.0 probed)
- `_redirect_headers` pops `Authorization` unless `_same_origin(url, request.url)`, with one exception: a
  direct http to https upgrade on default ports keeps it. `_same_origin` compares scheme, `url.host` and the
  port with defaults applied. `Cookie` is **always** popped on every hop ("We should use the client cookie
  store to determine any cookie header"). `Proxy-Authorization` is not touched —
  [httpx/_client.py (master)](https://raw.githubusercontent.com/encode/httpx/master/httpx/_client.py)
- **(probe 0.29.0)** Same host and ASCII case: `Authorization` kept. Port, subdomain, cross host and https to
  http: `Authorization` stripped. A caller-set `Proxy-Authorization` and `X-Api-Key` were forwarded to
  `evil.example`.

#### Python urllib3 (main; PyPI 2.8.1, released 2026-12-15, probed)
- `PoolManager.urlopen` removes `Retry.remove_headers_on_redirect`, plus `host`, when
  `_is_same_host(redirect_location, scheme, _normalize_host(u.host), u.port)` is false. The comparison is
  `(url_scheme, url_host, url_port) == (scheme, host, port)` with default ports filled in —
  [urllib3 poolmanager.py (main)](https://raw.githubusercontent.com/urllib3/urllib3/main/src/urllib3/poolmanager.py);
  [connectionpool.py `_is_same_host`](https://raw.githubusercontent.com/urllib3/urllib3/main/src/urllib3/connectionpool.py)
- The default list is `frozenset(["Cookie", "Authorization", "Proxy-Authorization"])` —
  [urllib3 util/retry.py](https://raw.githubusercontent.com/urllib3/urllib3/main/src/urllib3/util/retry.py).
  `Cookie` was added in 2.0.6 and 1.26.17, and `Proxy-Authorization` in 2.2.2 and 1.26.19 —
  [urllib3 CHANGES.rst](https://raw.githubusercontent.com/urllib3/urllib3/main/CHANGES.rst)
- 2.8.1 fixed `PoolManager.urlopen()` "using the proxy's origin to decide when to apply
  `remove_headers_on_redirect`" (#5126). It also fixed "Sensitive proxy headers disclosed through tunnels in
  low-level redirects" (GHSA-rhw4-jf8v-p749, listed there as CVE-2026-141412) —
  [CHANGES.rst](https://raw.githubusercontent.com/urllib3/urllib3/main/CHANGES.rst)
- **(probe 2.8.1, `_is_same_host` on the arguments PoolManager passes)** Scheme, port and subdomain changes all
  count as a different host. An ASCII case change counts as the same host.

#### curl / libcurl (tag curl-8_24_0, the latest on curl.se/download.html on 2026-12-19)
- `Curl_auth_allowed_to_host` returns `allow_auth_to_other_hosts` (`CURLOPT_UNRESTRICTED_AUTH`,
  `--location-trusted`) or `Curl_peer_equal(initial_origin, origin)`. `Curl_peer_equal` requires the same
  scheme, the same port, the same hostname and the same IPv6 zone/scope —
  [lib/vauth/vauth.c](https://raw.githubusercontent.com/curl/curl/curl-8_24_0/lib/vauth/vauth.c);
  [lib/peer.c](https://raw.githubusercontent.com/curl/curl/curl-8_24_0/lib/peer.c)
- Custom `Authorization:` and `Cookie:` headers set with `CURLOPT_HTTPHEADER` are skipped when
  `!Curl_auth_allowed_to_host`. No other custom header name is checked, so a custom API-key header goes to
  every host — [lib/http.c](https://raw.githubusercontent.com/curl/curl/curl-8_24_0/lib/http.c)
- The comparison is against `initial_origin`, set once for the transfer, not hop-to-hop —
  [lib/url.c](https://raw.githubusercontent.com/curl/curl/curl-8_24_0/lib/url.c)

#### .NET HttpClient (dotnet/runtime)
- `RedirectHandler` sets `request.Headers.Authorization = null` on **every** redirect, with no host
  comparison. It refuses https to http redirects. This is so at tags v6.0.0, v8.0.0, v10.0.0 and v11.0.0 —
  [RedirectHandler.cs v11.0.0](https://raw.githubusercontent.com/dotnet/runtime/v11.0.0/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/RedirectHandler.cs);
  [v6.0.0](https://raw.githubusercontent.com/dotnet/runtime/v6.0.0/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/RedirectHandler.cs)
- On `main` (post-11.0.0) it also sets `request.Headers.ProxyAuthorization = null` on every redirect —
  [RedirectHandler.cs (main)](https://raw.githubusercontent.com/dotnet/runtime/main/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/RedirectHandler.cs)
- Handler-driven authentication from `Credentials` is disabled on redirects unless the credential is a
  `CredentialCache`. Source comment: "for security reasons, we do not support authentication on redirects if
  the credential is anything other than a CredentialCache. We allow credentials in a CredentialCache since
  they are specifically tied to URIs" —
  [SocketsHttpHandler.cs (main)](https://raw.githubusercontent.com/dotnet/runtime/main/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/SocketsHttpHandler.cs)
- `RedirectHandler` does not touch an explicit `Cookie` request header. CookieContainer cookies are scoped by
  URI — [RedirectHandler.cs (main)](https://raw.githubusercontent.com/dotnet/runtime/main/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/RedirectHandler.cs)
  (read, not probed: no .NET SDK in the environment)

#### Azure SDK for Python (azure-core main 1.42.0; PyPI 1.41.0 probed)
- `RedirectPolicyBase.REDIRECT_HEADERS_BLACKLIST = frozenset(["Authorization"])`: `increment()` pops
  `Authorization` on **every** redirect. `RedirectPolicy.send` records `original_domain = get_domain(seed)`
  once. When `domain_changed(original_domain, new_url)` it sets the sticky context flag
  `insecure_domain_change` —
  [azure-core pipeline/policies/_redirect.py (main)](https://raw.githubusercontent.com/Azure/azure-sdk-for-python/main/sdk/core/azure-core/azure/core/pipeline/policies/_redirect.py)
- `PipelineClient` orders policies as redirect, retry, **authentication**, …, then `SensitiveHeaderCleanupPolicy`.
  The auth policy sits below the redirect loop, so it **re-stamps** the bearer token on every hop. The cleanup
  policy then removes `Authorization` and `x-ms-authorization-auxiliary` (its `DEFAULT_SENSITIVE_HEADERS`)
  when the flag is set —
  [_pipeline_client.py (main)](https://raw.githubusercontent.com/Azure/azure-sdk-for-python/main/sdk/core/azure-core/azure/core/_pipeline_client.py);
  [_sensitive_header_cleanup_policy.py (main)](https://raw.githubusercontent.com/Azure/azure-sdk-for-python/main/sdk/core/azure-core/azure/core/pipeline/policies/_sensitive_header_cleanup_policy.py)
- `get_domain(url)` is `str(urlparse(url).netloc).lower()`. That is the **raw netloc, port included,
  lowercased with Python's Unicode-aware `str.lower()`** —
  [azure-core 1.41.0 `pipeline/policies/_utils.py`, read from the installed wheel](https://pypi.org/project/azure-core/1.41.0/)
- **(probe 1.41.0, policies Redirect → BearerTokenCredentialPolicy → SensitiveHeaderCleanupPolicy over a
  mocked requests transport)** Same host and ASCII case: token re-stamped. Port change, subdomain and cross
  host: `Authorization` absent. `Cookie` and `X-Api-Key` (set by a `HeadersPolicy`) **were sent to
  `evil.example`**. https to http raised "Bearer token authentication is not permitted for non-TLS protected
  (non-https) URLs."

#### Azure SDK for .NET (Azure.Core, main)
- `RedirectPolicy` follows redirects only when `allowAutoRedirect` is true. The shared instance and the builder
  default use `IsClientRedirectEnabled ?? false`, so **Azure .NET clients do not follow redirects by default** —
  [Azure.Core Pipeline/RedirectPolicy.cs (main)](https://raw.githubusercontent.com/Azure/azure-sdk-for-net/main/sdk/core/Azure.Core/src/Pipeline/RedirectPolicy.cs);
  [HttpPipelineBuilder.cs (main)](https://raw.githubusercontent.com/Azure/azure-sdk-for-net/main/sdk/core/Azure.Core/src/Pipeline/HttpPipelineBuilder.cs)
- When enabled, it calls `request.Headers.Remove(HttpHeader.Names.Authorization)` on every hop, with no host
  comparison, and blocks https to non-https redirects —
  [RedirectPolicy.cs](https://raw.githubusercontent.com/Azure/azure-sdk-for-net/main/sdk/core/Azure.Core/src/Pipeline/RedirectPolicy.cs)
- The builder adds `RedirectPolicy` immediately after `RetryPolicy` and **before** the per-retry policies.
  `Build(ClientOptions, params HttpPipelinePolicy[] perRetryPolicies)` is where clients pass their auth
  policy, and `RedirectPolicy` re-sends each hop through the remaining pipeline —
  [HttpPipelineBuilder.cs](https://raw.githubusercontent.com/Azure/azure-sdk-for-net/main/sdk/core/Azure.Core/src/Pipeline/HttpPipelineBuilder.cs)

#### Azure SDK for JavaScript (@azure/core-rest-pipeline; logic in @typespec/ts-http-runtime)
- The redirect policy follows only **same-origin** redirects by default (`url.origin !== originalUrl.origin`
  returns the 3xx response unfollowed). It deletes `Authorization` on every followed hop —
  [ts-http-runtime src/policies/redirectPolicy.ts (main)](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/ts-http-runtime/src/policies/redirectPolicy.ts)
- The same-origin default and the `allowCrossOriginRedirects` opt-out arrived in core-rest-pipeline 1.23.0
  (2026-03-05) and ts-http-runtime 0.3.4. Removal of `Authorization` from redirected requests dates from
  1.8.0 (2022-03-31) —
  [core-rest-pipeline CHANGELOG.md](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/core-rest-pipeline/CHANGELOG.md);
  [ts-http-runtime CHANGELOG.md](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/ts-http-runtime/CHANGELOG.md)
- `redirectPolicy` is added `afterPhase: "Retry"`. `createClientPipeline` adds `bearerTokenAuthenticationPolicy`
  with no phase. Phases run in the order Serialize, None, Deserialize, Retry, Sign, so the bearer policy runs
  **once, above** the redirect loop —
  [createPipelineFromOptions.ts](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/core-rest-pipeline/src/createPipelineFromOptions.ts);
  [core-client pipeline.ts](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/core-client/src/pipeline.ts);
  [ts-http-runtime pipeline.ts `orderedPhases`](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/ts-http-runtime/src/pipeline.ts).
  **(probe 1.25.1, `createPipelineFromOptions` plus `addPolicy(bearerTokenAuthenticationPolicy(...))` as
  core-client does)** The ordered policies were
  `… setClientRequestIdPolicy > bearerTokenAuthenticationPolicy > multipartPolicy > defaultRetryPolicy >
  tracingPolicy > redirectPolicy > logPolicy`. Hop 1 carried `Bearer tok`. A followed hop, same-origin or (with
  the opt-in) `evil.example`, carried **no** `Authorization`. So in a real Azure JS client, a redirect drops
  the token even on the same origin and does not re-stamp it.
- The unreleased 1.26.0 adds "Skip bearer token authentication challenges after a redirect changes the request
  origin, preventing re-authorization of cross-origin redirect destinations" (#41026). In source, this gates
  the bearer policy's **challenge** handling, which runs after `next()` returns from the redirect loop and then
  re-sends to `request.url`, on `new URL(request.url).origin === requestOrigin` —
  [CHANGELOG.md](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/core-rest-pipeline/CHANGELOG.md);
  [bearerTokenAuthenticationPolicy.ts (main)](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/core-rest-pipeline/src/policies/bearerTokenAuthenticationPolicy.ts)
- **(probe 1.25.1, fake HttpClient)** Default settings: same-origin hops were followed and `Cookie` and
  `X-Api-Key` kept. Port change, subdomain and cross host were **not followed** (302 returned to the caller).
  With `allowCrossOriginRedirects: true`, `Cookie` and `X-Api-Key` **were sent to `https://evil.example/b`**.
  A first probe that placed the bearer policy *below* `redirectPolicy` re-stamped the token on every hop,
  including `evil.example`. That ordering is not the one `createClientPipeline` produces, as shown above.

#### Azure SDK for Go (azcore v1.24.1, sdk/internal v1.13.1, read from the Go module proxy)
- azcore has no redirect policy. The default transport is `azt.DefaultHTTPClient`, an
  `&http.Client{Transport: defaultTransport}` with no `CheckRedirect`. Redirects are therefore followed inside
  net/http **below** the bearer-token policy, and net/http's `shouldCopyHeaderOnRedirect` rules apply to the
  token: subdomains allowed, port and scheme ignored —
  [azcore v1.24.1 runtime (pkg.go.dev)](https://pkg.go.dev/github.com/Azure/azure-sdk-for-go/sdk/azcore@v1.24.1/runtime);
  [sdk/internal v1.13.1 transport (pkg.go.dev)](https://pkg.go.dev/github.com/Azure/azure-sdk-for-go/sdk/internal@v1.13.1/transport)
  (read, not probed)

#### Google auth transports
- **Python google-auth 2.63.7**: `AuthorizedSession` subclasses `requests.Session` and adds the token in
  `request()` via `credentials.before_request` before calling into requests. It has no redirect override, so
  requests' `rebuild_auth` applies —
  [google/auth/transport/requests.py (main)](https://raw.githubusercontent.com/googleapis/google-auth-library-python/main/google/auth/transport/requests.py).
  **(probe)** Same host: `Bearer tok` kept. Cross host and port change: `Authorization` absent.
- **Node gaxios 8.4.0** (used by google-auth-library 11.4.1): in Node it dynamically imports `node-fetch` v3
  unless a fetch implementation is supplied. It uses `window.fetch` in browsers and `globalThis.fetch` only
  under Bun —
  [gaxios 8.4.0 on npm](https://www.npmjs.com/package/gaxios/v/8.4.0) (read from `build/cjs/src/gaxios.js`).
  node-fetch v3 strips `authorization`, `www-authenticate`, `cookie` and `cookie2` when the Location is not
  the same host or a subdomain of it, or the protocol differs. The port is not compared —
  [node-fetch src/index.js (main)](https://raw.githubusercontent.com/node-fetch/node-fetch/main/src/index.js);
  [src/utils/is.js](https://raw.githubusercontent.com/node-fetch/node-fetch/main/src/utils/is.js).
  **(probe node-fetch 3.3.2)** Port change and subdomain: all credentials kept. Cross host: `Authorization`
  and `Cookie` stripped, but `Proxy-Authorization` and `X-Api-Key` forwarded.
- **Go golang.org/x/oauth2 v0.38.0**: `oauth2.Transport` is a `RoundTripper`. It sets the token on every
  request it carries, and net/http's redirect loop calls the transport once per hop, so **the token is
  re-stamped on cross-host hops**. **(probe)** Seed `https://example.com/a` to `https://evil.example/b`:
  hop 2 carried `Authorization: Bearer tok`, while net/http had stripped the explicit `Cookie`. The same held
  for `ıbm.example` — [oauth2 transport.go](https://raw.githubusercontent.com/golang/oauth2/master/transport.go);
  [pkg.go.dev oauth2 v0.38.0](https://pkg.go.dev/golang.org/x/oauth2@v0.38.0)
- **Go cloud.google.com/go/auth v0.24.8**: `httptransport.NewClient` returns an `http.Client` with
  `CheckRedirect: internal.DisableRedirects`, which returns `http.ErrUseLastResponse`. The change landed in
  v0.24.6 (2026-12-10): "Disable redirection by default for created http clients (#21102)".
  `authTransport.RoundTrip` otherwise sets the token on every request, unconditionally.
  **(probe)** The 302 was returned and no second hop occurred —
  [cloud.google.com/go/auth v0.24.8 (pkg.go.dev)](https://pkg.go.dev/cloud.google.com/go/auth@v0.24.8/httptransport);
  [google-cloud-go auth CHANGES.md](https://github.com/googleapis/google-cloud-go/blob/main/auth/CHANGES.md)

#### Other Node clients
- **follow-redirects 1.16.3** (axios's redirect dependency) strips `Authorization`, `Proxy-Authorization`,
  `Cookie` and any caller-supplied `sensitiveHeaders` when the protocol changes (except to https) or when
  `redirectUrl.host` (host:port) is neither equal to nor a subdomain of the current host —
  [follow-redirects index.js (main)](https://raw.githubusercontent.com/follow-redirects/follow-redirects/main/index.js).
  **(probe)** Same host, ASCII case and subdomain: kept. Port change and cross host: stripped, and
  `X-Api-Key` was forwarded. A first probe run that reused one header object across requests showed that
  object losing its credentials after a cross-host hop. This suggests follow-redirects deletes from the
  caller's own headers object; the mechanism was not traced further.

### Inferences
- Four distinct "same" rules are in use:
  - **(a)** the exact origin tuple (scheme, host, port): Fetch/undici, httpx, urllib3, curl ≥ 7.83.0, Azure JS
    and Azure Python by netloc;
  - **(b)** host or subdomain, ignoring port, plus a protocol check: node-fetch and Go. Go has no scheme check
    at all;
  - **(c)** host plus port, or subdomain: follow-redirects;
  - **(d)** strip `Authorization` on every redirect: .NET HttpClient, Azure.Core .NET, and the azure-core
    Python and Azure JS redirect policies. In azure-core Python, and in Azure.Core .NET by inference, the auth
    policy below then re-stamps the token. In Azure JS it does not, because auth sits above the loop.
- The re-stamping design that the Java SDK uses has direct peers: azure-core Python, Azure .NET (when
  redirects are enabled, inferred from pipeline order) and Go `x/oauth2`. cloud.google.com/go/auth also set
  the token per hop until it disabled redirects in v0.24.6. azure-core Python pairs re-stamping with a separate
  origin gate: the sticky `insecure_domain_change` flag, compared with the *original* domain. `x/oauth2` used
  directly with an `http.Client` has no gate at all, per the probe. Azure JS avoids the problem structurally:
  auth runs once above the redirect loop, and the loop drops `Authorization` on every followed hop.
- Custom API-key headers (`X-Api-Key`) are forwarded cross-host by every surveyed library by default. Only
  follow-redirects (via `sensitiveHeaders`) and undici's redirect interceptor (via
  `stripHeadersOnCrossOriginRedirect`) offer a list, and curl only checks `Authorization` and `Cookie`.

### Gaps
- Azure .NET re-stamping on enabled redirects is inferred from pipeline order. It was not executed, because
  no .NET SDK was available. Whether `BearerTokenAuthenticationPolicy` itself declines cross-host hops was not
  read.
- .NET's `ProxyAuthorization = null` exists on `main` but not at the v11.0.0 tag. I did not find which release
  or servicing update ships it.
- google-api-go-client (`google.golang.org/api/transport/http`) and the Google Cloud Python and Node product
  clients beyond the auth transports were not examined. Nor were AWS SDKs.
- The `x/oauth2` claim rests on the probe and the package's RoundTripper design. The exact source lines of
  `transport.go` at v0.38.0 were not quoted.

## Q2. How are non-ASCII and lookalike hosts handled (refused, converted to punycode, compared raw)? Would a byte-identical non-ASCII seed and target count as same-origin?

### Takeaway
No surveyed library treats a non-ASCII authority as having "no origin". Every library that follows such a
redirect treats a byte-identical non-ASCII seed and target as same-origin and keeps credentials. Most get there
by converting both sides to ASCII (punycode/UTS46) first. Go short-circuits on byte-equal `Host` strings before
any conversion. The libraries that resist dotless-i, Kelvin-sign and long-s lookalikes do so because they
compare the canonical ASCII host, the one they also connect to, with ASCII-only case folding. Unicode case
folding is the hazard. Java's `equalsIgnoreCase` equates all four lookalikes with their ASCII forms. Python's
`str.lower` equates only Kelvin, and `casefold` adds long s. Go's `strings.EqualFold` equates Kelvin and long
s. None of these libraries uses such a comparison on hosts for the redirect decision.

### Cited Findings

#### Standards
- WHATWG URL's domain parser runs UTS #46 ToASCII with `CheckHyphens = beStrict`, `CheckBidi = true`,
  `CheckJoiners = true`, `UseSTD3ASCIIRules = beStrict`, `Transitional_Processing = false`,
  `VerifyDnsLength = beStrict` and `IgnoreInvalidPunycode = false`. The host parser calls it with
  beStrict = false. "This document and the web platform at large use Unicode IDNA Compatibility Processing and
  not IDNA2008." (Living Standard, last updated 8 December 2026) — [URL Standard](https://url.spec.whatwg.org/)
- The UTS #46 mapping table (dated 2026-06-29) has these entries:
  - `0130 ; mapped ; 0069 0307` (İ becomes i plus combining dot above);
  - `0131 ; valid` (ı stays ı);
  - `017F ; mapped ; 0073` (ſ becomes s);
  - `212A ; mapped ; 006B` (Kelvin sign becomes k);
  - `0049 ; mapped ; 0069` (I becomes i).

  [IdnaMappingTable.txt](https://www.unicode.org/Public/idna/latest/IdnaMappingTable.txt)
- **(probe, Node v22.23.5 WHATWG `URL`)**

  | Host | WHATWG `URL` host |
  |---|---|
  | `bücher.example` | `xn--bcher-kva.example` |
  | `ıbm.example` | `xn--bm-gpa.example` |
  | `İbm.example` | `xn--ibm-8dc.example` |
  | `Kbm.example` (Kelvin) | `kbm.example` |
  | `ſtripe.example` | `stripe.example` |
  | `EXAMPLE.com` | `example.com` |

  So under WHATWG parsing the Kelvin and long-s hosts **are** the ASCII hosts, for comparison and for
  connection alike, while ı and İ become distinct punycode hosts —
  [URL Standard](https://url.spec.whatwg.org/)

#### Node undici fetch (8.14.1)
- **(probe)** Byte-identical non-ASCII seed and target (relative or absolute Location), and seed to its own
  punycode: all credentials kept, and hop 2's Host header was `xn--bcher-kva.example`. ı and İ: credentials
  stripped. Kelvin and long s: kept, and the connection went to `kbm.example` and `stripe.example`, the same
  host as the seed. Comparison and connection use the same WHATWG host —
  [undici fetch util.js `sameOrigin`](https://raw.githubusercontent.com/nodejs/undici/main/lib/web/fetch/util.js)

#### Go net/http
- go1.27.0 through go1.27.5 canonicalise each host with `httpguts.PunycodeHostPort(Hostname())`, which is
  `idna.ToASCII` (the raw *Punycode* profile, with no UTS #46 mapping) and returns ASCII input unchanged.
  They then apply `ascii.ToLower`, and fail closed (strip) on any error —
  [go1.27.5 client.go](https://raw.githubusercontent.com/golang/go/go1.27.5/src/net/http/client.go);
  [x/net http/httpguts/httplex.go (master)](https://raw.githubusercontent.com/golang/net/master/http/httpguts/httplex.go)
- go1.26.12 and earlier use `idnaASCIIFromURL`, that is `idnaASCII`, which is `idna.Lookup.ToASCII` (UTS #46
  mapping) with an ASCII fast path that returns ASCII input unchanged and does not lowercase it. On error,
  `idnaASCIIFromURL` falls back to the raw host —
  [go1.26.12 client.go](https://raw.githubusercontent.com/golang/go/go1.26.12/src/net/http/client.go);
  [go1.24.0 request.go `idnaASCII`](https://raw.githubusercontent.com/golang/go/go1.24.0/src/net/http/request.go)
- In every version the check runs only when `reqs[0].URL.Host != req.URL.Host`. A **byte-identical** Host
  string, non-ASCII included, never reaches the IDNA comparison and keeps credentials —
  [go1.27.5 client.go](https://raw.githubusercontent.com/golang/go/go1.27.5/src/net/http/client.go)
- **(probe go1.27.5 vs go1.24.7)**

  | Case | go1.27.5 | go1.24.7 |
  |---|---|---|
  | Byte-identical non-ASCII (relative and absolute) | kept | kept |
  | Non-ASCII seed to its punycode | kept | kept |
  | ı and İ | stripped | stripped |
  | Kelvin and long s | **stripped** (raw punycode differs) | **kept** (UTS #46 maps them to k and s) |
  | ASCII case change `example.com` to `EXAMPLE.com` | **kept** | **stripped** (ASCII fast path, no lowercasing) |

- No Go 1.27 release-note entry mentions this change; a search of the notes for "redirect", "punycode" and
  "idna" found nothing — [Go 1.27 release notes](https://go.dev/doc/go1.27)

#### Python requests 2.34.2
- `prepare_url` converts a non-ASCII host with `idna.encode(host, uts46=True)`. An invalid label raises
  `InvalidURL("URL has an invalid label.")` —
  [requests src/requests/models.py (main)](https://raw.githubusercontent.com/psf/requests/main/src/requests/models.py)
- A redirect Location is not re-prepared through IDNA. `resolve_redirects` re-encodes the header from latin-1
  to UTF-8 and calls `requote_uri`, which percent-encodes non-ASCII host bytes —
  [sessions.py](https://raw.githubusercontent.com/psf/requests/main/src/requests/sessions.py)
- **(probe)** Relative Location on a non-ASCII seed: `Authorization` kept, since both hops are
  `xn--bcher-kva.example`. Seed to its own punycode: kept. **Byte-identical absolute non-ASCII Location:
  `Authorization` stripped**, because hop 2 became `https://b%C3%BCcher.example/b`, which is a different
  hostname to `urlparse` and not a resolvable host. The ı, İ, Kelvin and long-s Locations all became
  percent-encoded hosts and were stripped.

#### Python httpx 0.29.0 and urllib3 2.8.1
- httpx `encode_host`: an ASCII host is lowercased. Otherwise `idna.encode(host.lower())` (IDNA 2008, no UTS
  #46 mapping) runs, and failure raises `InvalidURL("Invalid IDNA hostname")`. `URL.host` decodes `xn--`
  labels back to Unicode, and `_same_origin` compares those —
  [httpx/_urlparse.py](https://raw.githubusercontent.com/encode/httpx/master/httpx/_urlparse.py);
  [httpx/_urls.py](https://raw.githubusercontent.com/encode/httpx/master/httpx/_urls.py)
- urllib3 `_idna_encode` runs `idna.encode(name.lower(), strict=True, std3_rules=True)` for non-ASCII labels
  and raises `LocationParseError` otherwise —
  [urllib3 util/url.py](https://raw.githubusercontent.com/urllib3/urllib3/main/src/urllib3/util/url.py)
- **(probe)** For both libraries, byte-identical non-ASCII and seed-to-punycode count as the same origin and
  keep credentials. ı and İ are different (stripped). Kelvin is the same: Python's `str.lower()` maps U+212A to
  `k` before IDNA, so the comparison and the connection both use `kbm.example`. **Long s is refused**: httpx
  raised `RemoteProtocolError: Invalid URL in location header: Invalid IDNA hostname: 'ſtripe.example'` and
  urllib3 raised `LocationParseError`, because U+017F is not lowercased by `str.lower()` and is invalid under
  IDNA 2008. The `idna` 3.22 module maps it to `stripe.example` only with `uts46=True`.

#### curl 8.24.0
- `peer_parse_host` converts a non-ASCII host with `Curl_idn_decode`, then rejects the result if
  `Curl_hostname_check` fails. With libidn2 the conversion is `IDN2_NFC_INPUT | IDN2_NONTRANSITIONAL` (TR46
  non-transitional), falling back to `IDN2_TRANSITIONAL`. Other backends are WinIDN and Apple ICU
  (`UIDNA_NONTRANSITIONAL_TO_ASCII`). The converted ACE name is what `peer_same_hostname` compares: `strcmp`
  first, then `curl_strequal` —
  [lib/peer.c](https://raw.githubusercontent.com/curl/curl/curl-8_24_0/lib/peer.c);
  [lib/idn.c](https://raw.githubusercontent.com/curl/curl/curl-8_24_0/lib/idn.c)
- This implies that a byte-identical non-ASCII seed and target produce the same ACE name and so count as the
  same origin. Kelvin and long s map to ASCII under TR46, as in WHATWG. (Read, not probed: the probe
  environment's curl IDN build was not checked.)

#### .NET HttpClient
- `Authorization` is dropped on every redirect regardless of host, so host canonicalisation does not affect it.
  Connection pooling keys use `Uri.IdnHost` —
  [RedirectHandler.cs](https://raw.githubusercontent.com/dotnet/runtime/main/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/RedirectHandler.cs);
  [HttpConnectionPoolManager.cs](https://raw.githubusercontent.com/dotnet/runtime/main/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/HttpConnectionPoolManager.cs)

#### Azure SDKs
- **Azure Python (azure-core 1.41.0)**: `get_domain` compares the raw netloc after `str.lower()`, with no IDNA
  — [azure-core 1.41.0](https://pypi.org/project/azure-core/1.41.0/). **(probe)**
  - Relative Location on a non-ASCII seed: token re-stamped, because the domains are equal.
  - **Seed to its own punycode: token stripped**, because `bücher.example` and `xn--bcher-kva.example` differ
    as raw text. This over-strips.
  - Any absolute non-ASCII Location: `ServiceResponseError: Failed to parse: Name 'bÃ¼cher' is not a valid
    IDNA label`. azure-core passes the latin-1-decoded header to requests, which cannot IDNA-encode it, so the
    redirect is refused.
- **Azure JS (@azure/core-rest-pipeline 1.25.1)**: compares WHATWG `URL.origin`. **(probe)** Byte-identical
  non-ASCII, seed-to-punycode, Kelvin and long s were treated as the same origin and followed. In the real
  policy order the followed hop carries no `Authorization` (see Q1). ı and İ: not followed by default —
  [ts-http-runtime redirectPolicy.ts](https://raw.githubusercontent.com/Azure/azure-sdk-for-js/main/sdk/core/ts-http-runtime/src/policies/redirectPolicy.ts)
- **Azure Go**: inherits net/http behaviour (above) —
  [sdk/internal v1.13.1 transport](https://pkg.go.dev/github.com/Azure/azure-sdk-for-go/sdk/internal@v1.13.1/transport)

#### node-fetch 3.3.2 and follow-redirects 1.16.3
- **(probe)** A raw UTF-8 `Location` is read by Node's HTTP parser as latin-1, so `bücher` became the host
  `xn--b14cher-xwa2143e.example`. Credentials were stripped because the host differs, but the client then
  **connected to that mojibake host**. A Kelvin-sign Location was rejected outright: node-fetch reported "uri
  requested responds with an invalid redirect URL", and follow-redirects `ERR_INVALID_URL`. Relative Locations
  and punycode Locations on a non-ASCII seed kept credentials —
  [node-fetch src/index.js](https://raw.githubusercontent.com/node-fetch/node-fetch/main/src/index.js);
  [follow-redirects index.js](https://raw.githubusercontent.com/follow-redirects/follow-redirects/main/index.js)

#### Contrast: case-folding functions (probes)
- Go 1.24.7 `strings.EqualFold` compared with the ASCII host:

  | Lookalike | Equal? |
  |---|---|
  | ı | false |
  | İ | false |
  | Kelvin K | true |
  | ſ | true |

  [Go strings.EqualFold](https://pkg.go.dev/strings#EqualFold)
- Python 3.13: `str.lower()` equal only for Kelvin. `str.casefold()` equal for Kelvin and ſ, not for ı or İ —
  [Python str.casefold](https://docs.python.org/3/library/stdtypes.html#str.casefold)
- Java 21.0.13 `String.equalsIgnoreCase` returned **true for all four** (ı, İ, Kelvin K and ſ against `ibm`,
  `ibm`, `kbm` and `stripe`). `java.net.IDN.toASCII` gave `xn--bm-gpa`, `xn--ibm-8dc`, `kbm` and `stripe`.
  `new URI("https://ıbm.example/").getHost()` returned `null` for all four —
  [Java String.equalsIgnoreCase](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/String.html#equalsIgnoreCase(java.lang.String))

### Inferences
- Option (B), treating a byte-identical scheme and authority as same-origin, matches every surveyed library
  that follows such a redirect. Go literally short-circuits on byte-equal `URL.Host`. undici, httpx, urllib3,
  curl and Azure JS reach the same answer through canonicalisation, and requests and azure-core Python do for
  relative Locations. No peer was found that adopts option (A), "non-ASCII authority has no origin". The
  libraries that lose credentials on a non-ASCII redirect (requests with an absolute Location; azure-core
  Python; node-fetch and follow-redirects) do so as a side effect of how they decode the Location header,
  not by policy. In node-fetch and follow-redirects that side effect also sends the request to a wrong host.
- Byte equality is a safe "same" test for the lookalike attack, because a byte-identical authority connects to
  the same place. The attack needs a comparison that equates *different* strings. A comparison that is safe
  against ı, İ, Kelvin and ſ is either one of these:
  - **(i)** exact or ASCII-case-insensitive comparison of the raw authority, which over-strips when
    canonicalisation would have equated the hosts (Go 1.27, azure-core Python);
  - **(ii)** comparison of the same canonical ASCII host the transport connects to (WHATWG and UTS #46 in
    undici and Azure JS, IDNA in httpx, urllib3 and curl).

  Unicode case-insensitive comparison (Java `equalsIgnoreCase`, Kotlin `equals(ignoreCase = true)`) is the
  only pattern here that equates ı and İ with `i`. No surveyed library uses it for hosts.
- If the Java SDK compares canonical hosts, Kelvin and long s are a real "same host" under UTS #46. undici
  connects to `kbm.example` and `stripe.example`, so keeping credentials there is consistent with connecting
  there. Under IDNA 2008 or raw punycode they become distinct hosts or are refused. Which is correct depends
  on what the SDK's transports actually dial: JDK `IDN.toASCII` maps them to ASCII, as shown above.

### Gaps
- curl's handling was read, not probed. Whether `curl_strequal` is strictly ASCII-only was taken from curl's
  stated behaviour and not re-checked in `lib/curlx`.
- I found no source explaining why Go 1.27.0 switched from `idnaASCIIFromURL` to `PunycodeHostPort` plus
  `ascii.ToLower`. Gerrit history needed sign-in, and the GitHub API was unreachable. GO-2026-7051 (below)
  lists `shouldCopyHeaderOnRedirect` among its affected symbols, but that fix landed in 1.27.5, after the
  switch.
- .NET's `Uri` handling of the lookalikes in `Location` (IdnHost of ı, İ, K and ſ) was not probed.

## Q3. Known CVEs about lookalike hosts, case folding or authority parsing in redirect credential checks, and how they were fixed

### Takeaway
I found no CVE in these libraries specifically about Unicode case-folded lookalike hosts in a redirect
credential check. The redirect CVEs are about **which headers** are stripped (`Proxy-Authorization`, `Cookie`,
custom headers), **which fields** define "same" (port, scheme, a redirect chain returning to the first host),
and **authority parsing and decoding** (IPv6 zone IDs, `url.parse` confusion, punycode that decodes to ASCII,
IDN-converted names compared with unconverted ones). The nearest analogues to the lookalike attack are in curl:
CVE-2016-8625, where IDNA 2003 sent `straße.de` to `strasse.de`, and CVE-2022-42916 and CVE-2022-43551, where
an HSTS check compared IDN-converted and unconverted names. Each fix makes the check and the connection use
the same canonical name.

### Cited Findings

#### Go
- **CVE-2023-45289** (GO-2024-2600, fixed in 1.21.8 and 1.22.1): "incorrect forwarding of sensitive headers
  and cookies on HTTP redirect". The fix in `isDomainOrSubdomain`: "If sub contains a :, it's probably an IPv6
  address … Don't check the suffix in this case, to avoid matching the contents of a IPv6 zone. For example,
  `::1%.www.example.com` is not a subdomain of `www.example.com`" —
  [GO-2024-2600](https://vuln.go.dev/ID/GO-2024-2600.json);
  [go1.22.11 client.go](https://raw.githubusercontent.com/golang/go/go1.22.11/src/net/http/client.go)
- **CVE-2024-45336** (GO-2025-3420, fixed in 1.22.11, 1.23.5 and 1.24.0-rc.2): a chain `a.com/` to `b.com/1` to
  `b.com/2` restored the `Authorization` header at `b.com/2`. Fix: the sticky `stripSensitiveHeaders` flag,
  with comparison against `reqs[0]` —
  [GO-2025-3420](https://vuln.go.dev/ID/GO-2025-3420.json)
- **CVE-2025-4673** (GO-2025-3751, fixed in 1.23.10 and 1.24.4): `Proxy-Authorization` and
  `Proxy-Authenticate` persisted on cross-origin redirects. Both were added to the sensitive set —
  [GO-2025-3751](https://vuln.go.dev/ID/GO-2025-3751.json)
- **CVE-2026-39821** (GO-2026-5026, stdlib fixed in 1.25.13, 1.26.6 and 1.27.0-rc.3; x/net 0.57.0):
  `idna.ToASCII` and `ToUnicode` accepted punycode labels that decode to ASCII only. For example,
  `ToUnicode("xn--example-.com")` returned `example.com`, "which can lead to privilege escalation … a program
  which performs privilege checks on the ASCII hostname may reject 'example.com' but permit
  'xn--example-.com'". Affected symbols include net/http `idnaASCII` and `Client.Do` —
  [GO-2026-5026](https://vuln.go.dev/ID/GO-2026-5026.json)
- **CVE-2026-97044** (GO-2026-7051, published 2026-12-08, fixed in 1.26.12, 1.27.5 and x/net 0.64.0): IDNA
  conversion did not bound label length, causing excessive CPU. Affected symbols include
  `shouldCopyHeaderOnRedirect` and `idnaASCII` — [GO-2026-7051](https://vuln.go.dev/ID/GO-2026-7051.json)

#### curl (all from curl's vulnerability feed)
- **CVE-2018-1000007** (fixed in 7.58.0): custom `Authorization` headers were sent to the redirect target host.
- **CVE-2022-27774** (fixed in 7.83.0): the "same host check has been flawed all since it was introduced. It
  does not work on cross protocol redirects and it does not consider different port numbers to be separate
  hosts".
- **CVE-2022-27776** (fixed in 7.83.0): custom `Authorization` and `Cookie` headers were sent to the same host
  on another port or scheme.
- **CVE-2024-11053** (fixed in 8.11.1), **CVE-2025-0167** (8.12.0) and **CVE-2026-3783** (8.19.0): `.netrc`
  credentials leaked across a redirect.
- **CVE-2025-14524** (fixed in 8.18.0): a bearer token leaked on a cross-protocol redirect to
  IMAP/LDAP/POP3/SMTP.
- **CVE-2026-6253** (fixed in 8.20.0): proxy credentials leaked over a redirect to a proxy.
- **CVE-2026-86413** and **CVE-2026-94265** (introduced in 8.21.0, fixed in 8.23.0): Negotiate credentials
  sent to a redirected or foreign origin, including through a redirect URL carrying userinfo.

[curl vuln.json](https://curl.se/docs/vuln.json)
- IDN-related curl CVEs:
  - **CVE-2016-8625** (fixed in 7.51.0): libidn's IDNA 2003 "translated `straße.de` into `strasse.de` …
    leading to users potentially and unknowingly issuing network transfer requests to the wrong host". This
    led to the move to libidn2 and TR46.
  - **CVE-2022-42916** (fixed in 7.86.0) and **CVE-2022-43551** (fixed in 7.87.0): HSTS bypass via IDN
    characters that convert to ASCII, such as `curl。se`, because the state was stored IDN-encoded and looked
    up IDN-decoded.
  - **CVE-2023-46218** (fixed in 8.5.0): a mixed-case PSL check (`domain=co.UK`).
  - **CVE-2023-28321** (fixed in 8.1.0): IDN wildcard matching in certificate checks.

  [curl vuln.json](https://curl.se/docs/vuln.json)

#### Python
- requests:
  - **CVE-2018-18074** (fixed in 2.20.0): `Authorization` was kept on an https to http redirect; the
    `should_strip_auth` scheme and port rules came from this fix.
  - **CVE-2023-32681** (fixed in 2.31.0): unintended `Proxy-Authorization` leak.
  - **CVE-2024-47081** (fixed in 2.32.4): ".netrc credentials leak via malicious URLs" "due to a URL parsing
    issue". This is an authority-parsing bug in credential selection.
  - **CVE-2014-1829** and **CVE-2014-1830** (fixed in 2.3.0).

  [OSV GHSA-x84v-xcm2-53pg](https://osv.dev/vulnerability/GHSA-x84v-xcm2-53pg);
  [OSV GHSA-j8r2-6x86-q33q](https://osv.dev/vulnerability/GHSA-j8r2-6x86-q33q);
  [OSV GHSA-9hjg-9r4m-mvj7](https://osv.dev/vulnerability/GHSA-9hjg-9r4m-mvj7)
- urllib3:
  - **CVE-2018-20060** (fixed in 1.23) and **CVE-2018-25091** (fixed in 1.24.2): `Authorization` forwarded on
    redirect.
  - **CVE-2023-43804** (fixed in 1.26.17 and 2.0.6): `Cookie` was not stripped cross-origin.
  - **CVE-2024-37891** (fixed in 1.26.19 and 2.2.2): `Proxy-Authorization` was not stripped.
  - **CVE-2026-44431** (fixed in 2.7.0): "Sensitive headers forwarded across origins in proxied low-level
    redirects".

  [OSV GHSA-v845-jxx5-vc9f](https://osv.dev/vulnerability/GHSA-v845-jxx5-vc9f);
  [OSV GHSA-34jh-p97f-mpxf](https://osv.dev/vulnerability/GHSA-34jh-p97f-mpxf);
  [OSV GHSA-qccp-gfcp-xxvc](https://osv.dev/vulnerability/GHSA-qccp-gfcp-xxvc)

#### Node
- undici:
  - **CVE-2022-31151** (fixed in 5.8.0): cookies were not cleared on a cross-origin redirect.
  - **CVE-2023-45143** (fixed in 5.26.2): the fetch `Cookie` header was not cleared.
  - **CVE-2024-24758** (fixed in 5.28.3 and 6.6.1): fetch `Proxy-Authorization` was not cleared.
  - **CVE-2024-30260** (fixed in 5.28.4 and 6.11.1): the same for `request`, `stream` and `pipeline`.
  - **CVE-2026-109829** (fixed in 7.30.1 and 8.12.2): with `compose(redirect(), cache())`, the cache key was
    built before a cross-origin redirect, allowing cache poisoning.

  [OSV GHSA-wqq4-5wpv-mx2g](https://osv.dev/vulnerability/GHSA-wqq4-5wpv-mx2g);
  [OSV GHSA-3787-6prv-h9w3](https://osv.dev/vulnerability/GHSA-3787-6prv-h9w3);
  [OSV GHSA-4w7w-5xrc-9h26](https://osv.dev/vulnerability/GHSA-4w7w-5xrc-9h26)
- follow-redirects:
  - **CVE-2022-0155** (fixed in 1.14.7) and **CVE-2022-0536** (fixed in 1.14.8): cookie and authorization
    leaks.
  - **CVE-2023-26159** (fixed in 1.15.4): "improper handling of URLs by the url.parse() function. When new
    URL() throws an error, it can be manipulated to misinterpret the hostname" (authority parsing).
  - **CVE-2024-28849** (fixed in 1.15.6): `Proxy-Authorization` was kept across hosts.
  - **CVE-2026-40895** (fixed in 1.16.0): custom auth headers (`X-API-Key`, `X-Auth-Token`) were forwarded
    cross-domain.
  - **CVE-2026-111755** and **CVE-2026-111756** (fixed in 1.16.1): `sensitiveHeaders` regex escaping, and
    array-form headers bypassing the stripping.
  - **CVE-2026-116689** (fixed in 1.16.2): cross-realm `sensitiveHeaders` arrays were discarded.

  [OSV GHSA-jchw-25xp-jwwc](https://osv.dev/vulnerability/GHSA-jchw-25xp-jwwc);
  [OSV GHSA-r4q5-vmmm-2653](https://osv.dev/vulnerability/GHSA-r4q5-vmmm-2653);
  [OSV GHSA-q3jh-wrc6-jgq8](https://osv.dev/vulnerability/GHSA-q3jh-wrc6-jgq8)
- node-fetch: **CVE-2022-0235** (fixed in 2.6.7 and 3.1.1), "forwards secure headers to untrusted sites" —
  [OSV GHSA-r683-j2x4-v87g](https://osv.dev/vulnerability/GHSA-r683-j2x4-v87g)

#### .NET
- **CVE-2018-8292** (System.Net.Http 4.3.4): "authentication information is inadvertently exposed in a
  redirect" in .NET Core 1.0, 1.1 and 2.1 —
  [OSV GHSA-7jgj-8wvc-jh57](https://osv.dev/vulnerability/GHSA-7jgj-8wvc-jh57)

### Inferences
- The recurring failure is a mismatch between the string the credential check compares and the string the
  transport connects to. Examples are curl's IDNA 2003 vs IDNA 2008 mismatch, its HSTS state stored encoded but
  looked up decoded, follow-redirects' `url.parse` vs `new URL`, and Go's punycode that decodes to ASCII. The
  Java SDK's `ıbm.example` case is the same class: a Unicode case-insensitive comparison equates strings that
  the transport resolves differently. Peers' fixes all converge on comparing what is dialled, or failing
  closed.
- The ecosystem's direction of travel is toward a narrower "same": curl added port and scheme in 7.83.0, Go
  made the decision sticky and relative to the first request, and Azure JS and cloud.google.com/go/auth stopped
  following cross-origin redirects at all in 2026. More headers are stripped too (`Proxy-Authorization`
  everywhere, custom headers in follow-redirects). No peer has narrowed "same" by declaring internationalised
  hosts originless.

### Gaps
- The searches covered the OSV database (PyPI, npm, Go, NuGet) for the named packages, the Go vulnerability
  database for stdlib, and curl's vuln.json, filtered for "redirect" together with auth, cookie, header or
  token, and separately for punycode, IDNA, Unicode, homograph and case-insensitive. A lookalike redirect CVE
  outside these packages, such as in a browser or in Ruby, PHP or Rust clients, was not searched.
- urllib3's CVE-2026-141412 (GHSA-rhw4-jf8v-p749) is cited from urllib3's own CHANGES.rst. The OSV query did
  not return it at the time of research.
