# Proxy credentials and HTTPS CONNECT tunnels in non-JVM HTTP clients and cloud SDKs

Scope: two cases, checked against primary sources (source at a named tag, official docs, advisories) and, where a
runtime was available, against a local probe.

- **Case (a), in-tunnel 407.** The client reaches an HTTPS origin through an HTTP proxy using CONNECT. After the
  tunnel is up, the origin itself answers `407 Proxy Authentication Required`. Does the client then send the
  proxy's credentials to the origin on a retry?
- **Case (c), caller-set `Proxy-Authorization`.** What happens to a `Proxy-Authorization` header the caller set on
  a request that goes through a CONNECT tunnel to an HTTPS origin? And what happens on a plain-HTTP
  (non-tunnelled) proxy request, where the header legitimately goes to the proxy?

Versions current on 2026-12-19, from the package registries: Go 1.27.5, requests 2.34.2, urllib3 2.8.1, undici
8.14.1, curl 8.24.0 (released 2026-12-09), .NET 11.0.1, Azure.Core 1.65.1, azure-core (Python) 1.41.0,
@azure/core-rest-pipeline 1.25.1, azcore (Go) v1.24.1, google-auth (Python) 2.63.7, gaxios 8.4.0,
google-auth-library (Node) 11.4.1, google.golang.org/api v0.319.0.

## Case (a): can proxy credentials reach an origin that answers 407 inside a tunnel?

### Takeaway
No. None of the clients examined sends the proxy's credentials to an origin that answers 407 inside a CONNECT
tunnel. Every one attaches its configured proxy credentials only to the CONNECT request, or to absolute-form
requests sent to a plain forwarding proxy. Most do not retry on an in-tunnel 407 at all: they hand the 407 to
the caller (Go, requests/urllib3, undici `request()`, https-proxy-agent-based SDKs), or fail with a network error
(undici `fetch`, as the Fetch standard requires). curl before 8.23.0 did parse the in-tunnel challenge and resend
the request, but still without proxy credentials. curl 8.23.0 and later ignores a `Proxy-Authenticate` that does
not come from a forwarding proxy. .NET's `SocketsHttpHandler` runs proxy authentication only for the plain-proxy
and CONNECT connection kinds, never for requests inside a tunnel.

### Cited Findings

#### Probe method (local, 2026-12-19)
- A fake proxy (Python, 127.0.0.1) answered every `CONNECT` with `200`, then terminated TLS itself with a
  self-signed certificate for `origin.example`, posing as the origin. It answered every in-tunnel request with
  `407` and `Proxy-Authenticate: Basic realm="origin-pretending"`, and logged the `Proxy-Authorization` and
  `Authorization` headers of each CONNECT, in-tunnel and plain absolute-form request. Clients were set to skip TLS
  verification. Proxy URL credentials were `puser:ppass` (`Basic cHVzZXI6cHBhc3M=`), and the caller-set header was
  `Basic Y2FsbGVyOnNlY3JldA==` (`caller:secret`). These are local probe observations, not published sources. Each
  bullet below cites the code path the probe exercised.
- Probed versions: Go **1.24.7** (the local toolchain; the source was read at 1.27.5), requests 2.34.2 with
  urllib3 **2.8.0**, curl **8.5.0** (the system curl; the source was read at 8.24.0), Node 22.23.5 with undici
  8.14.1, https-proxy-agent 9.1.0 and http-proxy-agent 9.1.0, gaxios 8.4.0 (which pulls in https-proxy-agent
  7.0.6), and @azure/core-rest-pipeline 1.25.1 (which pulls in @typespec/ts-http-runtime 0.3.11 and
  https-proxy-agent 7.0.6).

#### Standards
- RFC 9110 §11.7.2: "Unlike Authorization, the Proxy-Authorization header field applies only to the next inbound
  proxy that demanded authentication using the Proxy-Authenticate header field. When multiple proxies are used in a
  chain, the Proxy-Authorization header field is consumed by the first inbound proxy that was expecting to receive
  credentials. A proxy MAY relay the credentials from the client request to the next proxy if that is the mechanism
  by which the proxies cooperatively authenticate a given request." — [RFC 9110 §11.7.2](https://www.rfc-editor.org/rfc/rfc9110#section-11.7.2)
- RFC 9110 §11.7.1: "Unlike WWW-Authenticate, the Proxy-Authenticate header field applies only to the next outbound
  client on the response chain. This is because only the client that chose a given proxy is likely to have the
  credentials necessary for authentication." A proxy MUST send at least one Proxy-Authenticate in each 407 it
  generates. — [RFC 9110 §11.7.1](https://www.rfc-editor.org/rfc/rfc9110#section-11.7.1)
- RFC 9110 §15.5.8: 407 "indicates that the client needs to authenticate itself in order to use a proxy for this
  request … The client MAY repeat the request with a new or replaced Proxy-Authorization header field." — [RFC 9110 §15.5.8](https://www.rfc-editor.org/rfc/rfc9110#section-15.5.8)
- Fetch standard, HTTP-network-or-cache fetch step 15: if the response status is 407 and the request's window is
  "no-window", return a network error. Otherwise prompt the user and store a proxy-authentication entry. — [Fetch standard](https://fetch.spec.whatwg.org/#http-network-or-cache-fetch)

#### Go net/http (source at go1.27.5)
- Proxy credentials come only from the proxy URL's userinfo. `connectMethod.proxyAuth()` returns
  `"Basic " + basicAuth(user, pass)`. — [transport.go L1061-L1073](https://github.com/golang/go/blob/go1.27.5/src/net/http/transport.go#L1061-L1073)
- For an `http` target through a proxy, the value is set as `Proxy-Authorization` on the forwarded request through
  `mutateHeaderFunc`. For an `https` target, it is set only on the header map of the `CONNECT` request, merged with
  `ProxyConnectHeader`/`GetProxyConnectHeader`. — [transport.go L1959-L1993](https://github.com/golang/go/blob/go1.27.5/src/net/http/transport.go#L1959-L1993)
- A non-200 CONNECT response becomes an error carrying the status text (for example "Proxy Authentication
  Required"). It is not retried. — [transport.go L2037-L2044](https://github.com/golang/go/blob/go1.27.5/src/net/http/transport.go#L2037-L2044)
- `grep -n 407` over `transport.go` and `client.go` at go1.27.5 finds no matches. The Transport and Client have no
  handling for 407: an in-tunnel 407 is returned to the caller as an ordinary response. — [transport.go](https://github.com/golang/go/blob/go1.27.5/src/net/http/transport.go), [client.go](https://github.com/golang/go/blob/go1.27.5/src/net/http/client.go)
- Probe (Go 1.24.7): the CONNECT carried `Basic cHVzZXI6cHBhc3M=`, the single in-tunnel `GET` carried no
  `Proxy-Authorization`, and `Client.Do` returned status 407 without retrying.

#### Python requests + urllib3 (requests 2.34.2, urllib3 2.8.1)
- `HTTPAdapter.proxy_headers()` builds `Proxy-Authorization` from the proxy URL userinfo and passes it to urllib3 as
  `proxy_headers`. The docstring says this "works with urllib3 magic to ensure that they are correctly sent to the
  proxy, rather than in a tunnelled request if CONNECT is being used." — [adapters.py L613-L631](https://github.com/psf/requests/blob/v2.34.2/src/requests/adapters.py#L613-L631)
- urllib3 sends `proxy_headers` on the CONNECT through `conn.set_tunnel(..., headers=self.proxy_headers)`. It adds
  them to request headers only when the connection is a forwarding (non-tunnel) proxy
  (`if self.proxy is not None and conn.proxy_is_forwarding: … outgoing_headers.update(self.proxy_headers)`). — [connectionpool.py L774-L781](https://github.com/urllib3/urllib3/blob/2.8.1/src/urllib3/connectionpool.py#L774-L781), [connectionpool.py L1051-L1063](https://github.com/urllib3/urllib3/blob/2.8.1/src/urllib3/connectionpool.py#L1051-L1063)
- urllib3 2.8.1 comments on this: "An HTTP redirect can reuse an HTTPS tunnel, so the URL alone doesn't tell us
  whether to add proxy headers. Keep them in a separate copy so redirects and retries don't inherit them." — [connectionpool.py L774-L781](https://github.com/urllib3/urllib3/blob/2.8.1/src/urllib3/connectionpool.py#L774-L781)
- `grep -n 407` over requests' `sessions.py` and `adapters.py` at v2.34.2 finds nothing. requests has no 407
  handling. — [sessions.py](https://github.com/psf/requests/blob/v2.34.2/src/requests/sessions.py)
- Probe (requests 2.34.2 / urllib3 2.8.0): the CONNECT carried the userinfo credentials, the in-tunnel `GET` carried
  none, and the response was 407 with no retry.

#### Node.js undici (v8.14.1)
- `ProxyAgent` takes proxy credentials from `opts.token`, the deprecated `opts.auth`, or the proxy URL userinfo, and
  stores them in its proxy headers. Those go on the CONNECT, or on forwarded requests when `proxyTunnel: false` is
  used for an `http:` origin. — [proxy-agent.js L137-L148](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L137-L148), [proxy-agent.js L41-L43](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L41-L43)
- The non-tunnel forwarding wrapper turns a 407 into `InvalidArgumentError('Proxy Authentication Required (407)')`. — [proxy-agent.js L66-L73](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L66-L73)
- undici's `fetch` implements Fetch step 15. On a 407 with window "no-window" (always the case in Node), it returns
  `makeNetworkError()`. The prompt and retry steps are left as `TODO` and end in
  `makeNetworkError('proxy authentication required')`. — [lib/web/fetch/index.js L1768-L1790](https://github.com/nodejs/undici/blob/v8.14.1/lib/web/fetch/index.js#L1768-L1790)
- Probe (undici 8.14.1): with `request()`, the CONNECT carried the credentials, the in-tunnel GET carried none, and
  the status was 407 with no retry. With `fetch()`, the request went out the same way and the call rejected with
  `TypeError: fetch failed`.

#### curl / libcurl (source at curl-8_24_0, probe 8.5.0)
- 8.24.0 adds the proxy auth header only to a CONNECT or to a request to a forwarding proxy: "Send proxy
  authentication header only with a forwarding proxy", `if(conn->bits.origin_is_proxy || is_connect)`. The request
  builder applies the same gate when it emits the header. — [http.c L772-L790](https://github.com/curl/curl/blob/curl-8_24_0/lib/http.c#L772-L790), [http.c L2764-L2768](https://github.com/curl/curl/blob/curl-8_24_0/lib/http.c#L2764-L2768)
- 8.24.0 ignores a 407 `Proxy-authenticate:` that does not come from a forwarding proxy:
  `if(!data->conn->bits.origin_is_proxy) /* this response is not from a forward proxy, not for us */ return CURLE_OK;`. — [http.c L3324-L3333](https://github.com/curl/curl/blob/curl-8_24_0/lib/http.c#L3324-L3333)
- That ignore check is absent at curl-8_22_0 and present at curl-8_23_0, by `grep -c 'not from a forward proxy'`
  over `lib/http.c` at each tag. Older versions gated only the sending side:
  `if(conn->bits.httpproxy && (conn->bits.tunnel_proxy == (bit)proxytunnel))`. They still fed any 407
  `Proxy-authenticate` into `Curl_http_input_auth(data, proxy=TRUE, …)`. — [curl-8_5_0 http.c L913-L917](https://github.com/curl/curl/blob/curl-8_5_0/lib/http.c#L913-L917), [curl-8_5_0 http.c L3722-L3729](https://github.com/curl/curl/blob/curl-8_5_0/lib/http.c#L3722-L3729), [curl-8_23_0 http.c](https://github.com/curl/curl/blob/curl-8_23_0/lib/http.c)
- Probe (curl 8.5.0, `-x http://puser:ppass@…`): the CONNECT carried Basic credentials and the single in-tunnel GET
  carried none, giving 407. With `--proxy-anyauth`, the CONNECT went out without credentials (the proxy accepted it).
  curl then **resent the in-tunnel GET once in reaction to the origin's 407**, and that retry still carried no
  `Proxy-Authorization`. This is the pre-8.23.0 behaviour described above. 8.24.0 was not probed.

#### .NET HttpClient / SocketsHttpHandler (source at v11.0.1, not probed: no .NET runtime was available)
- `DoProxyAuth => (_kind == HttpConnectionKind.Proxy || _kind == HttpConnectionKind.ProxyConnect)`.
  `SendWithProxyAuthAsync` runs `AuthenticationHelper.SendWithProxyAuthAsync(… ProxyCredentials …)` only when
  `DoProxyAuth` is true. Requests on a `SslProxyTunnel` or `ProxyTunnel` pool (in-tunnel requests) skip proxy auth. — [HttpConnectionPool.cs L307](https://github.com/dotnet/runtime/blob/v11.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/ConnectionPool/HttpConnectionPool.cs#L307), [HttpConnectionPool.cs L377](https://github.com/dotnet/runtime/blob/v11.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/ConnectionPool/HttpConnectionPool.cs#L377)
- The CONNECT is built as a new `HttpRequestMessage(HttpMethod.Connect, _proxyUri)` and sent through
  `SendProxyConnectAsync`, which uses the `ProxyConnect` kind where proxy auth applies. A non-200 throws
  `HttpRequestException(HttpRequestError.ProxyTunnelError, …)`. — [HttpConnectionPool.cs (v10.0.1) L770-L787](https://github.com/dotnet/runtime/blob/v10.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/ConnectionPool/HttpConnectionPool.cs#L770-L787)

#### Azure SDKs (all delegate to the language's HTTP stack)
- **Azure.Core (.NET) 1.65.1:** `HttpClientTransport.SetProxySettings` builds an `HttpEnvironmentProxy` and assigns
  it to `SocketsHttpHandler.Proxy` or `HttpClientHandler.Proxy`. Tunnel and proxy-auth behaviour is therefore
  `SocketsHttpHandler`'s. — [HttpClientTransport.cs L315-L332](https://github.com/Azure/azure-sdk-for-net/blob/Azure.Core_1.65.1/sdk/core/Azure.Core/src/Pipeline/HttpClientTransport.cs#L315-L332)
- **azure-core (Python) 1.41.0:** `ProxyPolicy.on_request` only copies `proxies` into the request context. The
  requests transport passes `proxies=proxies` with `allow_redirects=False` to requests, so the requests/urllib3
  behaviour above applies. — [_universal.py L784-L792](https://github.com/Azure/azure-sdk-for-python/blob/azure-core_1.41.0/sdk/core/azure-core/azure/core/pipeline/policies/_universal.py#L784-L792), [_requests_basic.py L390-L391](https://github.com/Azure/azure-sdk-for-python/blob/azure-core_1.41.0/sdk/core/azure-core/azure/core/pipeline/transport/_requests_basic.py#L390-L391)
- **@azure/core-rest-pipeline 1.25.1:** `proxyPolicy` re-exports `@typespec/ts-http-runtime`'s policy. In 0.3.11,
  that policy sets `request.agent` to `HttpProxyAgent` for non-https URLs and to `HttpsProxyAgent` (CONNECT) for
  https URLs. — [proxyPolicy.ts](https://github.com/Azure/azure-sdk-for-js/blob/%40azure/core-rest-pipeline_1.25.1/sdk/core/core-rest-pipeline/src/policies/proxyPolicy.ts), [ts-http-runtime 0.3.11 proxyPolicy.js L128-L150](https://unpkg.com/@typespec/ts-http-runtime@0.3.11/dist/commonjs/policies/proxyPolicy.js)
- `HttpsProxyAgent` puts `Proxy-Authorization` (from the proxy URL userinfo) only on the CONNECT payload. On a
  CONNECT 200 it hands back the raw socket, upgraded to TLS for secure endpoints. — [https-proxy-agent@9.1.0 index.ts L137-L190](https://github.com/TooTallNate/proxy-agents/blob/https-proxy-agent%409.1.0/packages/https-proxy-agent/src/index.ts#L137-L190)
- **azcore (Go) v1.24.1:** the pipeline's default transport is `azt.DefaultHTTPClient` from `sdk/internal`. In
  v1.13.1 that is an `http.Client` over `http.Transport{Proxy: http.ProxyFromEnvironment, …}`, so net/http's
  behaviour applies. — [azcore runtime/pipeline.go L94](https://github.com/Azure/azure-sdk-for-go/blob/sdk/azcore/v1.24.1/sdk/azcore/runtime/pipeline.go#L94), [sdk/internal v1.13.1 module zip, transport/transport.go L13-L18](https://proxy.golang.org/github.com/!azure/azure-sdk-for-go/sdk/internal/@v/v1.13.1.zip)
- Probe (@azure/core-rest-pipeline 1.25.1, `proxyPolicy({host, port, username, password})`): the CONNECT carried
  `Basic cHVzZXI6cHBhc3M=`, the in-tunnel GET carried none, and the pipeline returned 407 with no retry.

#### Google Cloud client libraries
- **google-auth (Python) 2.63.7:** `AuthorizedSession` subclasses `requests.Session` (`requests.py` L428), so the
  requests behaviour applies. `google.auth.transport.urllib3._make_default_http()` returns a plain
  `urllib3.PoolManager` (L157-L159), which uses no proxy unless the caller passes a `ProxyManager`. — [google-auth 2.63.7 on PyPI (wheel source)](https://pypi.org/project/google-auth/2.63.7/#files)
- **gaxios 8.4.0** (used by google-auth-library 11.4.1, which depends on `gaxios ^8.3.1`): for any URL not excluded
  by `noProxy`, gaxios sets `opts.agent = new HttpsProxyAgent(proxy, …)` when a proxy is configured
  (`opts.proxy` or `HTTPS_PROXY`/`https_proxy`/`HTTP_PROXY`/`http_proxy`). It depends on https-proxy-agent ^7.0.1
  and node-fetch ^3.3.2. — [gaxios 8.4.0 build/cjs/src/gaxios.js L409-L427](https://unpkg.com/gaxios@8.4.0/build/cjs/src/gaxios.js), [gaxios 8.4.0 package.json](https://unpkg.com/gaxios@8.4.0/package.json), [google-auth-library 11.4.1 package.json](https://unpkg.com/google-auth-library@11.4.1/package.json)
- Probe (gaxios 8.4.0): the CONNECT carried the userinfo credentials, the in-tunnel GET carried none, and the
  result was status 407 with no retry.
- **google.golang.org/api v0.319.0:** `transport/http` clones `http.DefaultTransport`, falling back to a
  `Transport{Proxy: http.ProxyFromEnvironment}`. net/http's `DefaultTransport` itself has
  `Proxy: ProxyFromEnvironment`, so net/http's behaviour applies. — [dial.go L265-L271](https://github.com/googleapis/google-api-go-client/blob/v0.319.0/transport/http/dial.go#L265-L271), [dial.go L304-L308](https://github.com/googleapis/google-api-go-client/blob/v0.319.0/transport/http/dial.go#L304-L308), [Go transport.go L47-L48](https://github.com/golang/go/blob/go1.27.5/src/net/http/transport.go#L47-L48)

### Inferences
- The common design is that proxy credentials are a **connection-level** property of the CONNECT (or of a
  forwarding-proxy request), held apart from per-request headers. None of the libraries puts its proxy credentials
  into the in-tunnel request's headers. A 407 from inside the tunnel therefore cannot cause a leak through the
  library's own credential store, because those credentials are never in scope for in-tunnel requests.
- Peer practice for the in-tunnel 407 splits two ways. One group passes it through to the caller: Go, requests,
  undici `request()`, https-proxy-agent, Azure and Google SDKs, and probably .NET (inferred from source only). The
  other treats it as a failure: undici `fetch`, as a network error per the Fetch standard. Only curl ever treated
  it as a challenge to answer (before 8.23.0, resending without credentials). curl now ignores it, which matches
  RFC 9110 §11.7.1: Proxy-Authenticate is for "the client that chose a given proxy", and the origin is not a proxy
  the client chose.
- No library examined re-establishes or re-authenticates the CONNECT in response to an in-tunnel 407. Doing so
  would be wrong anyway: the tunnel was already accepted.

### Gaps
- .NET was not probed, because no .NET runtime was available. The .NET findings come from reading v11.0.1 and
  v10.0.1 source only. In particular, I did not confirm by running it that `SocketsHttpHandler` returns the
  in-tunnel 407 to the caller unchanged, though the source shows no proxy-auth step for tunnel pools.
- Go was probed at 1.24.7, not 1.27.5. The relevant 1.27.5 code was read, but 1.24.7 and 1.27.5 were not diffed.
  The HTTP/2-inside-tunnel path was not inspected: `h2_bundle.go` is absent at go1.27.5, which suggests HTTP/2 moved
  elsewhere in the tree, and the probe server offered only `http/1.1` through ALPN.
- curl 8.24.0 was not probed. The local curl is 8.5.0. The 8.23.0+ "ignore non-proxy 407" behaviour comes from
  source reading only, and I did not find the commit or changelog entry that introduced it.
- google-auth Python and azure-core Python were not probed directly. They delegate to requests (by source), and
  requests was probed.

## Case (c): what happens to a caller-set Proxy-Authorization on a tunnelled request, and on a plain-proxy request?

### Takeaway
On a tunnelled (HTTPS) request, only undici refuses a caller-set `Proxy-Authorization`: `ProxyAgent.dispatch`
throws `InvalidArgumentError('Proxy-Authorization should be sent in ProxyAgent constructor')`. Go, requests,
urllib3, curl (with `-H`/`CURLOPT_HTTPHEADER`), https-proxy-agent and the SDKs built on these (Azure JS, Azure
Python, azcore Go, gaxios/google-auth-library, google-auth Python, google.golang.org/api) **forward it unchanged to
the origin inside the TLS tunnel**. None moves it onto the CONNECT. .NET shows no code that strips it, so it
probably forwards it too (not probed). curl is the only client with a supported way to target the CONNECT
(`CURLOPT_PROXYHEADER` / `--proxy-header`). Go offers `ProxyConnectHeader`/`GetProxyConnectHeader`, and urllib3
offers `proxy_headers`, both as separate configuration rather than per-request headers. On a plain-HTTP proxy
request, every client that accepts the header sends it to the proxy as intended. When the proxy URL also carries
credentials, the results differ: duplicate headers (Go, curl), the URL credentials win (requests/urllib3,
http-proxy-agent, Azure JS), or a refusal (undici).

### Cited Findings

#### Standards
- Fetch standard: a header is a forbidden request-header if its name, byte-lowercased, "starts with `proxy-` or
  `sec-`". Browsers therefore never let script set `Proxy-Authorization`. — [Fetch standard, forbidden request-header](https://fetch.spec.whatwg.org/#forbidden-request-header)
- undici deliberately does not apply this: "In browser environments, some headers are forbidden so the user agent
  remains in full control over them. In Undici, these constraints are removed to give more control to the user." — [undici README L658-L665](https://github.com/nodejs/undici/blob/v8.14.1/README.md#L658-L665)
- RFC 9110 §11.7.2 (quoted under case (a)) scopes `Proxy-Authorization` to "the next inbound proxy that demanded
  authentication". In a CONNECT tunnel, the next inbound hop for the in-tunnel request is the origin, not the
  proxy. — [RFC 9110 §11.7.2](https://www.rfc-editor.org/rfc/rfc9110#section-11.7.2)

#### Go net/http (go1.27.5 source; probe go1.24.7)
- `Request.write` writes all of `req.Header` except `reqWriteExcludeHeader` = {Host, User-Agent, Content-Length,
  Transfer-Encoding, Trailer}. `Proxy-Authorization` is not excluded. — [request.go L100-L106](https://github.com/golang/go/blob/go1.27.5/src/net/http/request.go#L100-L106), [request.go L728](https://github.com/golang/go/blob/go1.27.5/src/net/http/request.go#L728)
- The CONNECT request's headers come only from `ProxyConnectHeader`/`GetProxyConnectHeader` plus URL userinfo, never
  from `req.Header`. — [transport.go L1966-L1993](https://github.com/golang/go/blob/go1.27.5/src/net/http/transport.go#L1966-L1993)
- Probe: `https` target with the caller header and no userinfo: CONNECT had no auth header, and the **in-tunnel GET
  carried `Proxy-Authorization: Basic Y2FsbGVyOnNlY3JldA==`** (forwarded to the origin). The same happened with
  userinfo as well: CONNECT got the userinfo credentials and the origin got the caller header. `http` target (plain
  proxy) with the caller header: the proxy received it. Plain proxy with caller header **and** userinfo: the proxy
  received **two** `Proxy-Authorization` headers, the caller's and the userinfo's. `mutateHeaderFunc` sets it in
  `extraHeaders`, which is written after `req.Header` without deduplication. — [transport.go L3015-L3019](https://github.com/golang/go/blob/go1.27.5/src/net/http/transport.go#L3015-L3019), [request.go L733-L735](https://github.com/golang/go/blob/go1.27.5/src/net/http/request.go#L733-L735)
- On redirects, `Client` treats `Proxy-Authorization` and `Proxy-Authenticate` as sensitive and strips them when the
  redirect leaves the original domain (`shouldCopyHeaderOnRedirect`). — [client.go L822-L839](https://github.com/golang/go/blob/go1.27.5/src/net/http/client.go#L822-L839)

#### Python requests + urllib3
- `HTTPProxyAuth` simply sets `r.headers["Proxy-Authorization"]` on the request. — [auth.py L116-L121](https://github.com/psf/requests/blob/v2.34.2/src/requests/auth.py#L116-L121)
- `rebuild_proxies` deletes `Proxy-Authorization` and re-adds it from the proxy URL only when the new scheme is not
  https ("Avoid appending this to TLS tunneled requests where it may be leaked"). It is called only from
  `resolve_redirects`, so it does not touch the first request. — [sessions.py L334-L368](https://github.com/psf/requests/blob/v2.34.2/src/requests/sessions.py#L334-L368), [sessions.py L271-L273](https://github.com/psf/requests/blob/v2.34.2/src/requests/sessions.py#L271-L273)
- urllib3's `ProxyManager` adds Host/Accept to request headers only when no tunnel is needed. For tunnels, the CONNECT
  headers are `proxy_headers` only. — [poolmanager.py L664-L692](https://github.com/urllib3/urllib3/blob/2.8.1/src/urllib3/poolmanager.py#L664-L692), [util/proxy.py](https://github.com/urllib3/urllib3/blob/2.8.1/src/urllib3/util/proxy.py)
- Probe (requests 2.34.2): the caller header via `headers=` and via `HTTPProxyAuth`, to an https URL, was **sent
  inside the tunnel to the origin**, and the CONNECT had no auth. With userinfo as well, the CONNECT got the userinfo
  credentials and the origin got the caller header. Plain proxy with the caller header: the proxy received it. Plain
  proxy with caller header plus userinfo: the proxy received **only the userinfo credentials**, because urllib3's
  `outgoing_headers.update(self.proxy_headers)` overwrites the caller's value. — [connectionpool.py L774-L781](https://github.com/urllib3/urllib3/blob/2.8.1/src/urllib3/connectionpool.py#L774-L781)
- Probe (urllib3 2.8.0 direct, `ProxyManager(proxy_headers=make_headers(proxy_basic_auth=...))` plus a caller
  header): the CONNECT carried `proxy_headers` and the origin received the caller header.
- urllib3 strips `Proxy-Authorization` on cross-origin redirects by default:
  `DEFAULT_REMOVE_HEADERS_ON_REDIRECT = frozenset(["Cookie", "Authorization", "Proxy-Authorization"])`. — [util/retry.py L210-L213](https://github.com/urllib3/urllib3/blob/2.8.1/src/urllib3/util/retry.py#L210-L213)

#### Node.js undici 8.14.1
- `ProxyAgent.dispatch` calls `throwIfProxyAuthIsSent(headers)`. Any `proxy-authorization` key, in plain objects,
  flat arrays (fetch) or iterable `Map`/`Headers`, throws
  `InvalidArgumentError('Proxy-Authorization should be sent in ProxyAgent constructor')`. The doc comment says
  earlier ProxyAgent versions suggested putting Proxy-Authorization in request headers, and the check was added "to
  avoid a security vulnerability". — [proxy-agent.js L282-L285](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L282-L285), [proxy-agent.js L337-L421](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L337-L421)
- The Map/Headers materialisation in `buildHeaders` carries the comment that without it "the Proxy-Authorization
  guard is bypassed and proxy credentials can reach the origin server (GHSA-6cv7-626c-qhqw)". — [proxy-agent.js L355-L359](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L355-L359)
- Probe (undici 8.14.1): every caller-header case was rejected **before any connection was opened**: `request()` to
  https, `fetch()` to https (rejected with `TypeError: fetch failed`, cause "Proxy-Authorization should be sent in
  ProxyAgent constructor"), `request()` to http with the default tunnel, and `request()` to http with
  `proxyTunnel: false`. The proxy saw no traffic for these cases. The supported path, userinfo with
  `proxyTunnel: false` to an http origin, sent the credentials to the proxy on the absolute-form request.
- Caveat: the guard is in `ProxyAgent.dispatch`. A plain `Agent`/`Client` with no proxy does not block the header. I
  did not probe `EnvHttpProxyAgent` with a caller header, though `env-http-proxy-agent.js` delegates to
  `ProxyAgent`. — [env-http-proxy-agent.js](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/env-http-proxy-agent.js)

#### curl / libcurl
- `CURLOPT_HEADEROPT` defaults to `CURLHEADER_SEPARATE`, "changed in 7.42.1, used CURLHEADER_UNIFIED before then".
  Under SEPARATE, `CURLOPT_HTTPHEADER` headers go only to the server, and `CURLOPT_PROXYHEADER` headers go only to
  the proxy on CONNECT. "if a non-CONNECT request is sent to a proxy, libcurl sends both server headers and proxy
  headers." Under UNIFIED, `CURLOPT_HTTPHEADER` is used for both server and proxy. — [CURLOPT_HEADEROPT](https://curl.se/libcurl/c/CURLOPT_HEADEROPT.html), [CURLOPT_HEADEROPT.md @ curl-8_24_0](https://github.com/curl/curl/blob/curl-8_24_0/docs/libcurl/opts/CURLOPT_HEADEROPT.md)
- Code: the CONNECT uses `sep_headers ? proxyheaders : headers`. A non-CONNECT request adds `proxyheaders` only when
  `origin_is_proxy && sep_headers`. — [http_proxy.c L95-L105](https://github.com/curl/curl/blob/curl-8_24_0/lib/http_proxy.c#L95-L105), [http.c L1774-L1779](https://github.com/curl/curl/blob/curl-8_24_0/lib/http.c#L1774-L1779)
- A custom `Proxy-Authorization` in the proxy header list suppresses curl's own Basic proxy header.
  `Curl_checkProxyheaders` searches `proxyheaders` under SEPARATE and `headers` otherwise. — [http.c L135-L143](https://github.com/curl/curl/blob/curl-8_24_0/lib/http.c#L135-L143)
- Probe (curl 8.5.0, default SEPARATE):
  - `-H "Proxy-Authorization: …"` to https: CONNECT had no auth, and the **origin received the caller header inside
    the tunnel**.
  - `--proxy-header` to https: the CONNECT carried the caller header and the origin received none.
  - `--proxy-header` with userinfo: the CONNECT carried **only** the caller header (curl's own Basic was
    suppressed).
  - `-H` with userinfo to https: the CONNECT got the userinfo credentials and the origin got the caller header.
  - `-H` to plain http via the proxy: the proxy received it.
  - `-H` with userinfo to plain http: the proxy received **both** headers.
- Under UNIFIED (the default before 7.42.1), the same `CURLOPT_HTTPHEADER` list goes to the CONNECT and to the
  server. A custom `Proxy-Authorization:` set there would reach both. This is inferred from the docs and the
  `sep_headers` code; UNIFIED was not probed.

#### .NET SocketsHttpHandler (v11.0.1 / v10.0.1 source; not probed)
- `HttpConnection.cs` at v11.0.1 contains no reference to `ProxyAuthorization` (`grep -c` gives 0). No code was
  found that strips a caller-set `request.Headers.ProxyAuthorization` from in-tunnel requests. — [HttpConnection.cs @ v11.0.1](https://github.com/dotnet/runtime/blob/v11.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/HttpConnection.cs)
- The CONNECT is a fresh `HttpRequestMessage`. The only value copied from the user's request is `User-Agent`
  (`_connectTunnelUserAgent`), not `Proxy-Authorization`. — [HttpConnectionPool.cs (v10.0.1) L344-L351, L770-L781](https://github.com/dotnet/runtime/blob/v10.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/ConnectionPool/HttpConnectionPool.cs#L770-L781)
- When proxy auth runs (plain proxy or CONNECT), `AuthenticationHelper` sets
  `request.Headers.ProxyAuthorization = headerValue`, replacing any caller value on that message. — [AuthenticationHelper.cs L164-L169](https://github.com/dotnet/runtime/blob/v10.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/AuthenticationHelper.cs#L164-L169)
- In v11.0.1, `HttpConnectionPoolManager.SendAsyncMultiProxy` saves "the original ProxyAuthorization header value so
  we can restore it when retrying with a different proxy". The main branch's comment adds that this clears
  credentials set from the proxy credential cache for a failed proxy "while preserving any user-set credentials".
  The code is absent at v10.0.1. A caller-set `ProxyAuthorization` is thus an explicitly supported input in .NET. — [HttpConnectionPoolManager.cs @ v11.0.1 L466-L483](https://github.com/dotnet/runtime/blob/v11.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/HttpConnectionPoolManager.cs#L466-L483), [HttpConnectionPoolManager.cs @ main](https://github.com/dotnet/runtime/blob/main/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/HttpConnectionPoolManager.cs)
- Redirects: through v10.0.13 and v11.0.0, `RedirectHandler` clears only `request.Headers.Authorization`. **v11.0.1**
  also clears `request.Headers.ProxyAuthorization` (lines 53-54). The `release/10.0` branch has the change, but no
  10.0.x tag up to v10.0.13 does. Checked by `grep -c 'ProxyAuthorization = null'` on RedirectHandler.cs at each tag. — [RedirectHandler.cs @ v11.0.1 L53-L54](https://github.com/dotnet/runtime/blob/v11.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/RedirectHandler.cs#L53-L54), [RedirectHandler.cs @ v10.0.13](https://github.com/dotnet/runtime/blob/v10.0.13/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/RedirectHandler.cs)

#### Azure SDKs
- **@azure/core-rest-pipeline 1.25.1** (probe): a caller `Proxy-Authorization` to https gave a CONNECT with no auth,
  and the **origin received the caller header in the tunnel**. Plain http to the proxy (needs
  `allowInsecureConnection: true`): the proxy received it. With `ProxySettings` username/password plus the caller
  header on plain http, the proxy received **only** the settings credentials. Because `HttpProxyAgent` is built from
  a proxy URL with userinfo, its value wins. The policy wiring is in [ts-http-runtime 0.3.11 proxyPolicy.js](https://unpkg.com/@typespec/ts-http-runtime@0.3.11/dist/commonjs/policies/proxyPolicy.js).
- **https-proxy-agent 9.1.0 / http-proxy-agent 9.1.0** (probe): `HttpsProxyAgent` with a caller header sends it to
  the origin in the tunnel. `HttpProxyAgent` with a caller header sends it to the proxy. With userinfo as well, only
  the userinfo value reaches the proxy. The CONNECT headers come only from the agent's `headers` option and the URL
  userinfo. — [https-proxy-agent index.ts L137-L162](https://github.com/TooTallNate/proxy-agents/blob/https-proxy-agent%409.1.0/packages/https-proxy-agent/src/index.ts#L137-L162)
- **azure-core (Python) 1.41.0:** delegates to requests, as above. Its `RedirectPolicy` default removal set is only
  `REDIRECT_HEADERS_BLACKLIST = frozenset(["Authorization"])`, popped on every redirect, plus any
  `redirect_remove_headers`. requests' own redirect handling is disabled (`allow_redirects=False`). — [_redirect.py L79](https://github.com/Azure/azure-sdk-for-python/blob/azure-core_1.41.0/sdk/core/azure-core/azure/core/pipeline/policies/_redirect.py#L79), [_redirect.py L168-L169](https://github.com/Azure/azure-sdk-for-python/blob/azure-core_1.41.0/sdk/core/azure-core/azure/core/pipeline/policies/_redirect.py#L168-L169), [_requests_basic.py L390-L391](https://github.com/Azure/azure-sdk-for-python/blob/azure-core_1.41.0/sdk/core/azure-core/azure/core/pipeline/transport/_requests_basic.py#L390-L391)
- **Azure.Core (.NET)** and **azcore (Go)** delegate to SocketsHttpHandler and net/http respectively (citations under
  case (a)).

#### Google Cloud
- **gaxios 8.4.0** (probe): a caller header to https was forwarded **inside the tunnel to the origin**. gaxios uses
  `HttpsProxyAgent` **even for `http:` URLs**: an `http://origin.example/` request produced
  `CONNECT origin.example:80` with the userinfo credentials, and the caller header went inside that tunnel. gaxios
  therefore never makes a plain forwarding-proxy request. — [gaxios.js L409-L427](https://unpkg.com/gaxios@8.4.0/build/cjs/src/gaxios.js)
- **google-auth (Python)** and **google.golang.org/api (Go)** delegate to requests/urllib3 and net/http (citations
  under case (a)).

### Inferences
- Peers split three ways on a caller-set `Proxy-Authorization` on a tunnelled request:
  1. **Refuse:** undici only, across all of its request APIs that go through `ProxyAgent`.
  2. **Forward to the origin unchanged:** Go, requests/urllib3, curl `-H`, https-proxy-agent, and every Azure and
     Google SDK examined (by probe or by delegation). .NET probably does the same, by source.
  3. **Route to the CONNECT through a separate, explicit channel:** curl `CURLOPT_PROXYHEADER`, Go
     `ProxyConnectHeader`/`GetProxyConnectHeader`, urllib3 `proxy_headers`, https-proxy-agent's `headers` option,
     and undici's `headers`/`token` constructor options.
- No library silently **moves** a per-request `Proxy-Authorization` onto the CONNECT, and none silently **drops** it.
- Forwarding to the origin is literally consistent with RFC 9110 §11.7.2: the header is for "the next inbound proxy",
  and inside a tunnel there is no proxy on that hop, only the origin. But it is the exact leak pattern behind
  CVE-2023-32681 (requests) and CVE-2003-1605 (curl), where the leaked value was the library's own stored
  credential. Peers protect their **own** stored proxy credentials. With the exception of undici, they treat a
  caller-set header as the caller's responsibility.
- On a plain proxy where both a caller header and configured credentials exist, peers disagree:
  - **Duplicate headers:** Go and curl 8.5.0.
  - **Configured credentials override the caller's:** requests/urllib3, http-proxy-agent and Azure JS.
  - **Refusal:** undici.

  No standard rule settles this. RFC 9110 defines `Proxy-Authorization = credentials`, a singleton, so sending two is
  arguably malformed.
- Browser-derived semantics (the Fetch standard's `proxy-` prefix ban) are the strongest peer precedent for
  refusing. undici is the one non-browser client that applies a refusal, scoped to proxied dispatch.

### Gaps
- .NET was not probed, so whether a caller-set `ProxyAuthorization` actually reaches the origin through a tunnel
  rests on the absence of stripping code, not on an observed request.
- curl 8.24.0 was not probed. The plain-proxy duplicate-header behaviour was observed on 8.5.0 only. The 8.24.0 code
  (`Curl_checkProxyheaders` searching `proxyheaders` under SEPARATE) suggests duplicates still occur, but this is
  unverified.
- The GitHub advisory page for undici GHSA-6cv7-626c-qhqw could not be read: github.com returned 403 or 404 to
  unauthenticated fetches, and OSV had no record. Its affected and patched versions and CVE ID are unknown here.
  Only the source comment describes it.
- The Python Google and Azure SDKs were checked by source (delegation to requests) and not probed directly.
- gRPC-based Google Cloud transports (grpc-core's `http_proxy` handling) were out of scope and not examined.

## Advisories about leaking proxy credentials to origins (or related proxy-credential leaks)

### Takeaway
Leaking the **library's own** proxy credentials into a CONNECT tunnel, to the origin, is a recurring CVE class:
curl in 2003, requests in 2023 (on redirects to HTTPS), and curl again in 2026 (HTTP/3 origin through an HTTP/2
proxy). Redirect-time leaks of a `Proxy-Authorization` header, including a caller-set one, produced fixes in undici
(2024, twice), urllib3 (2024) and, by Dec 2026, .NET 11.0.1. The reverse direction is also treated as a
vulnerability: a proxy obtaining origin credentials, for example by answering CONNECT with 401 (curl CVE-2026-86414).

### Cited Findings
- **curl CVE-2003-1605, "Proxy Authentication Header Information Leakage":** "When curl connected to a site via an
  HTTP proxy with the CONNECT request, the user and password used for the proxy connection was also sent off to the
  remote server." Fixed in 7.10.7. — [curl CVE-2003-1605](https://curl.se/docs/CVE-2003-1605.html), [curl vuln.json](https://curl.se/docs/vuln.json)
- **curl CVE-2026-125701, "HTTP/2 proxy CONNECT leaks auth to HTTP/3 origin"** (published 2026-12-09): "A malicious
  HTTPS origin can unexpectedly receive the username and password a curl user has configured for their HTTPS
  proxy. This only happens when curl reaches that origin over HTTP/3 through an HTTP/2 proxy." vuln.json lists it as
  introduced in 8.21.0 and fixed in 8.24.0. — [curl CVE-2026-125701](https://curl.se/docs/CVE-2026-125701.html), [curl vuln.json](https://curl.se/docs/vuln.json)
- **curl CVE-2026-86414, "leaking host credentials to HTTP proxy"** (published 2026-10-14): "An HTTP proxy can trick
  libcurl into sending the origin's credentials … to the proxy itself, by answering the `CONNECT` tunnel request
  with 401 `WWW-Authenticate:` instead of the expected 407 `Proxy-Authenticate:`." This is the mirror image of
  case (a). — [curl CVE-2026-86414](https://curl.se/docs/CVE-2026-86414.html)
- **curl CVE-2015-3153, "sensitive HTTP server headers also sent to proxies":** under the then-default UNIFIED mode,
  `CURLOPT_HTTPHEADER` headers were also sent on the CONNECT. The fix changed the default to
  `CURLHEADER_SEPARATE` in 7.42.1. — [curl CVE-2015-3153](https://curl.se/docs/CVE-2015-3153.html)
- **curl CVE-2026-6253, "proxy credentials leak over redirect-to proxy":** credentials for a first proxy were passed
  to a second proxy after a cross-scheme redirect. Other 2026 curl proxy-credential CVEs listed in vuln.json:
  CVE-2026-9079 (stale proxy password leak), CVE-2026-8927 and CVE-2026-7168 (cross-proxy Digest state leaks),
  CVE-2026-6429 (netrc credential leak with a reused proxy connection), CVE-2026-3784 (wrong proxy connection reuse
  with credentials). — [curl CVE-2026-6253](https://curl.se/docs/CVE-2026-6253.html), [curl vuln.json](https://curl.se/docs/vuln.json)
- **requests CVE-2023-32681 (GHSA-j8r2-6x86-q33q):** from v2.3.0 to before 2.31.0, `rebuild_proxies` re-attached
  `Proxy-Authorization` (from proxy URL userinfo) on redirect. For HTTP→HTTPS and HTTPS→HTTPS redirects it was
  then sent inside the tunnel to the destination server. Quote: "when sent over HTTPS, the `Proxy-Authorization`
  header must be sent in the CONNECT request as the proxy has no visibility into further tunneled requests. This
  results in Requests forwarding the header to the destination server unintentionally." — [OSV GHSA-j8r2-6x86-q33q](https://osv.dev/vulnerability/GHSA-j8r2-6x86-q33q)
- The fix is visible in current code: `rebuild_proxies` deletes the header and re-adds it only for non-https
  schemes. — [sessions.py L355-L366](https://github.com/psf/requests/blob/v2.34.2/src/requests/sessions.py#L355-L366)
- **urllib3 CVE-2024-37891 (GHSA-34jh-p97f-mpxf):** a `Proxy-Authorization` header set **without** urllib3's proxy
  support was not stripped on cross-origin redirects. Fixed in 1.26.19 and 2.2.2 by adding it to the default
  `remove_headers_on_redirect`. The advisory says "When using urllib3's proxy support with `ProxyManager`, the
  `Proxy-Authorization` header is only sent to the configured proxy, as expected." — [OSV GHSA-34jh-p97f-mpxf](https://osv.dev/vulnerability/GHSA-34jh-p97f-mpxf)
- **undici CVE-2024-24758 (GHSA-3787-6prv-h9w3):** `fetch` cleared `Authorization` but not `Proxy-Authorization` on
  cross-origin redirects. Fixed in 5.28.3 and 6.6.1. — [OSV GHSA-3787-6prv-h9w3](https://osv.dev/vulnerability/GHSA-3787-6prv-h9w3)
- **undici CVE-2024-30260 (GHSA-m4v8-wqvr-p9f7):** the same issue for `undici.request()`, `stream`, `pipeline` and
  `dispatch`. Fixed in 5.28.4 and 6.11.1. — [OSV GHSA-m4v8-wqvr-p9f7](https://osv.dev/vulnerability/GHSA-m4v8-wqvr-p9f7)
- **undici CVE-2026-144348 (GHSA-qfv9-2fjm-5p4m)** (published 2026-12-05): `ProxyAgent` wrote the proxy credentials
  into the caller's `headers` option object instead of a copy. Another agent sharing the object, including
  `EnvHttpProxyAgent`'s HTTP_PROXY and HTTPS_PROXY agents, sent those credentials to a different proxy. Affected
  5.16.0–6.29.1, 7.0.0–7.30.3 and 8.0.0–8.14.0. The 8.14.1 code now copies (`this[kProxyHeaders] = { ...opts.headers }`). — [OSV CVE-2026-144348](https://osv.dev/vulnerability/CVE-2026-144348), [proxy-agent.js L131-L134](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L131-L134)
- **undici GHSA-6cv7-626c-qhqw:** referenced in the 8.14.1 source as the case where passing headers as a
  `Map`/`Headers` bypassed the Proxy-Authorization guard, so "proxy credentials can reach the origin server". — [proxy-agent.js L355-L359](https://github.com/nodejs/undici/blob/v8.14.1/lib/dispatcher/proxy-agent.js#L355-L359)
- **https-proxy-agent:** when a CONNECT returns a non-200 status other than a handled 407, the agent destroys the
  socket and returns a non-writable "fake" socket. The comment explains this is "so that the proxy doesn't get the
  HTTP request written to it (which may contain `Authorization` headers or other sensitive data). See:
  https://hackerone.com/reports/541502". — [https-proxy-agent index.ts L214-L235](https://github.com/TooTallNate/proxy-agents/blob/https-proxy-agent%409.1.0/packages/https-proxy-agent/src/index.ts#L214-L235)
- **.NET:** v11.0.1's `RedirectHandler` newly clears `ProxyAuthorization` along with `Authorization` on redirect.
  Earlier tags clear only `Authorization` (see case (c)). I found no CVE or advisory text tied to this change. — [RedirectHandler.cs @ v11.0.1](https://github.com/dotnet/runtime/blob/v11.0.1/src/libraries/System.Net.Http/src/System/Net/Http/SocketsHttpHandler/RedirectHandler.cs#L53-L54)
- **Go:** `Client` already lists `Proxy-Authorization` and `Proxy-Authenticate` among the sensitive headers it
  strips on redirects to a different domain. — [client.go L822-L839](https://github.com/golang/go/blob/go1.27.5/src/net/http/client.go#L822-L839)

### Inferences
- The recurring failure mode is a credential meant for the CONNECT ending up on an in-tunnel request (curl 2003,
  requests 2023, curl 2026). Clients that keep proxy credentials structurally on the connection or CONNECT path,
  never merged into request headers, are immune to case (a) by construction.
- By Dec 2026, stripping `Proxy-Authorization` on cross-origin redirects is near-universal among the peers: Go,
  urllib3, undici, and .NET 11.0.1. azure-core Python is the exception, since its default redirect removal set is
  only `Authorization`. That means a caller-set `Proxy-Authorization` survives azure-core Python's redirects and
  would then be tunnelled to the new origin. This is an inference from the code above and was not probed.
- The advisories treat even a **caller-set** `Proxy-Authorization` as sensitive material worth stripping on
  redirect (urllib3 CVE-2024-37891, undici CVE-2024-30260). Yet only undici refuses it on the first tunnelled
  request.

### Gaps
- Fixed-version data for curl CVE-2026-86414 and CVE-2026-125701 comes from the first range in `vuln.json`. I did
  not cross-check it against each CVE page's "Affected versions" text. CVE-2026-86414's first listed fix version,
  8.14.3, looks out of sequence with its 2026-10-14 date and should be checked on the CVE page.
- No Go, .NET, Azure SDK or Google SDK CVE specifically about proxy credentials reaching an origin was found. The
  searches were limited (OSV lookups by ID plus one web search), so absence is not established.
- The undici GHSA-6cv7-626c-qhqw advisory text was unavailable, as noted above.
