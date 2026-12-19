# How peer SDKs and HTTP libraries version security-motivated behaviour changes

Scope: changes that (1) stop sending a proxy's credentials or a caller-set `Proxy-Authorization` header to a
server it used to reach, (2) stop re-sending `Authorization`/`Cookie` on some redirects, (3) refuse URLs or links
that were previously followed or accepted, and (4) throw a different exception type for invalid input. Sources
were read on 2026-12-19 from each project's `main`/`master` branch or official site, unless a date is given.
Changelog section names are quoted exactly. A "minor" or "patch" bump means the second or third number of the
version went up.

## Key question 1: Do written policies count behavioural changes (no signature change) as breaking, and do they carve out security fixes?

### Takeaway
The general specs (SemVer, Conventional Commits) and Google's library policy define "breaking" against a declared
public API or "backwards-compatibility" without exempting security. Only .NET (which Azure's .NET guidelines link
to), Google's AIP-180 (for service APIs) and Go spell out that behaviour-only changes, such as rejecting input
that was accepted or throwing a new exception, can be breaking. The only written security carve-outs found are
Go's ("We reserve the right to address such security issues", with GODEBUG opt-outs) and, indirectly, Azure's
changelog template, which files "any security fixes" under **Bugs Fixed** rather than **Breaking Changes**.

### Cited Findings

**Semantic Versioning 2.0.0**
- "Software using Semantic Versioning MUST declare a public API. This API could be declared in the code itself or
  exist strictly in documentation." So documented behaviour counts as part of the API. — [semver.org 2.0.0](https://semver.org/spec/v2.0.0.html)
- "Patch version Z ... MUST be incremented if only backward compatible bug fixes are introduced. A bug fix is
  defined as an internal change that fixes incorrect behavior." "Major version X ... MUST be incremented if any
  backward incompatible changes are introduced to the public API." — [semver.org 2.0.0](https://semver.org/spec/v2.0.0.html)
- FAQ, on an accidental break in a patch release: "Use your best judgment. If you have a huge audience that will be
  drastically impacted by changing the behavior back to what the public API intended, then it may be best to
  perform a major version release, even though the fix could strictly be considered a patch release." — [semver.org 2.0.0](https://semver.org/spec/v2.0.0.html)
- The SemVer text never uses the word "security" (`grep -ci security semver.md` → 0 on the source file), so it
  has no security carve-out. — [semver/semver semver.md](https://github.com/semver/semver/blob/master/semver.md)

**Conventional Commits 1.0.0**
- "a commit that has a footer `BREAKING CHANGE:`, or appends a `!` after the type/scope, introduces a breaking API
  change (correlating with `MAJOR` in Semantic Versioning)." — [conventionalcommits.org v1.0.0](https://www.conventionalcommits.org/en/v1.0.0/)
- "`fix` type commits should be translated to `PATCH` releases. `feat` type commits should be translated to
  `MINOR` releases. Commits with `BREAKING CHANGE` in the commits, regardless of type, should be translated to
  `MAJOR` releases." The spec does not define what counts as breaking beyond "breaking API change", and never
  mentions security (`grep -ci security` → 0). — [conventionalcommits.org v1.0.0](https://www.conventionalcommits.org/en/v1.0.0/)
- release-please, which Google's libraries release with: "`feat!:`, or `fix!:`, `refactor!:`, etc., which represent
  a breaking change (indicated by the `!`) and will result in a SemVer major." — [release-please README](https://github.com/googleapis/release-please#readme)

**Azure SDK (all languages)**
- Release policy: "The team makes every effort to follow SemVer ... Changes to the major digit (1.X.Y to 2.X.Y)
  indicate that breaking changes have been introduced. Breaking changes are exceptional and require review and
  approval by the architecture board." "Increments to the patch number (1.1.1 to 1.1.2) indicate a set of new
  compatible fixes." The recommended release cycle is "Avoiding breaking changes (major releases) under most
  circumstances". — [Azure SDK Releases policy](https://azure.github.io/azure-sdk/policies_releases.html) (source: [docs/policies/releases.md](https://github.com/Azure/azure-sdk/blob/main/docs/policies/releases.md))
- The mandated CHANGELOG template puts "Changed: for changes that break existing functionality" under
  `### Breaking Changes`, and "Security: for any security fixes" under `### Bugs Fixed`. — [Azure SDK Releases policy, Change Logs](https://azure.github.io/azure-sdk/policies_releases.html)
- Release-notes guidance: "*Breaking Changes* - For any changes that the will break the customer in some way, such
  as breaking existing functionality, soon-to-be removed features, or now removed features." "*Bugs Fixed* - For
  important bug fixes to be called out in release notes, including any security fixes. Include things that the
  customer would likely notice or need to react to in some way." — [Azure SDK Release Notes policy](https://azure.github.io/azure-sdk/policies_releasenotes.html) (source: [docs/policies/releasenotes.md](https://github.com/Azure/azure-sdk/blob/main/docs/policies/releasenotes.md))
- General guidelines: "Breaking changes are more harmful to a user's experience than most new features and
  improvements are beneficial." — [Azure SDK General Guidelines: Introduction](https://azure.github.io/azure-sdk/general_introduction.html)
- Java guidelines: "introduce a new library (with new library names, new package names, and new type names) if you
  must do an API breaking change." "Breaking changes should happen rarely, if ever. Register your intent to do a
  breaking change with [adparch]." Nothing in them addresses behaviour-only changes or security fixes. — [Azure SDK Java Guidelines](https://azure.github.io/azure-sdk/java_introduction.html) (source: [docs/java/introduction.md](https://github.com/Azure/azure-sdk/blob/main/docs/java/introduction.md))
- .NET guidelines, on the current `main` source: "In .NET, breaking changes are classified along two axes: **what
  changed** (API vs. behavioral) and **how it manifests** (binary vs. source)." API-breaking changes are "**never**
  permitted in any release of an existing package"; binary-breaking changes are not allowed "in a minor or patch
  release"; and "Non-API breaking changes (binary-breaking or source-breaking) are permitted **only in major
  releases**", with Architecture Board approval. For detailed rules the page links to the .NET runtime's Breaking
  Change Rules. — [Azure SDK .NET Guidelines source, docs/dotnet/introduction.md](https://github.com/Azure/azure-sdk/blob/main/docs/dotnet/introduction.md)
- None of the Azure policy or guideline pages read here (releases, release notes, general introduction, general
  implementation, Java and .NET introductions) carves out security fixes from the breaking-change rules. The only
  security wording is the changelog template line above. — sources as above

**.NET runtime rules (which Azure's .NET guidelines link to)**
- Disallowed behavioural changes include: "Decreasing the range of accepted values for a property or parameter,
  such as a change in parsing of input and throwing new errors (even if parsing behavior is not specified in the
  docs)" and "Changing the default value for a property, field or parameter". — [dotnet/runtime breaking-change-rules.md](https://github.com/dotnet/runtime/blob/main/docs/coding-guidelines/breaking-change-rules.md)
- Exceptions: allowed is "Throwing a more derived exception than an existing exception", e.g. `CultureNotFoundException`
  derives from `ArgumentException` "and therefore is an acceptable change". Disallowed: "Throwing a new exception in
  any other case not listed above". — [dotnet/runtime breaking-change-rules.md](https://github.com/dotnet/runtime/blob/main/docs/coding-guidelines/breaking-change-rules.md)
- Triage buckets: "Bucket 2: Reasonable Grey Area ... Throwing a new/different exception type in an existing common
  scenario ... decreasing the range of accepted values within a given parameter ... Change in parsing of input and
  throwing new errors". For buckets 2 and 3: "It doesn't matter if the old behavior is 'wrong', we still need to
  think through the implications." Outcomes are "**Accepted with compat switch** ... a compat switch that allows
  consumers to bring back the old behavior if necessary", "**Accepted**", or "**Rejected**". — [dotnet/runtime breaking-changes.md](https://github.com/dotnet/runtime/blob/main/docs/coding-guidelines/breaking-changes.md)
- Neither .NET document mentions security (`grep -ci security` → 0 for both). — sources as above

**Google Cloud**
- google-cloud-java: "This library follows Semantic Versioning, with some additional qualifications" (`@BetaApi`,
  `@InternalApi`, `@InternalExtensionOnly`). "Libraries defined at a Stable quality level are expected to be stable
  and all updates in the libraries are guaranteed to be backwards-compatible. Any backwards-incompatible changes will
  lead to the major version increment (1.x.y -> 2.0.0)." No behavioural or security clause. — [google-cloud-java README, Versioning](https://github.com/googleapis/google-cloud-java#versioning)
- AIP-180, which governs Google service APIs rather than client libraries, defines "Semantic compatibility: Code
  written against a previous version must continue to receive what most reasonable developers would expect." It
  adds that "APIs must not change visible behavior or semantics in ways that are likely to break reasonable user
  code", and that "If resource name formats become more restrictive, a request that would previously have succeeded
  will now fail." It has no security exception (`grep -ci security` → 0). — [AIP-180 Backwards compatibility](https://google.aip.dev/180)

**AWS SDK for Java v2**
- "`MINOR` - Medium risk changes. Upgrading SHOULD usually just work, but check the release notes. Example changes
  might include incrementing the minimum Java version, deprecating APIs, significant changes to core runtime
  components ... Changes to the `MINOR` version MAY contain backward-incompatible changes in certain scenarios."
  "`PATCH` - Zero to low risk changes. New features and bug fixes". "The AWS SDK for Java v2 does NOT follow strict
  semantic versioning." There is no security clause. — [aws-sdk-java-v2 VERSIONING.md](https://github.com/aws/aws-sdk-java-v2/blob/master/VERSIONING.md)

**Go**
- Go 1 compatibility: "Security. A security issue in the specification or implementation may come to light whose
  resolution requires breaking compatibility. We reserve the right to address such security issues." — [Go 1 and the Future of Go Programs](https://go.dev/doc/go1compat)
- GODEBUG: "If code depends on buggy (including insecure) behavior, then fixing the bug will break that code ...
  These kinds of changes are unavoidable and permitted by the Go 1 compatibility rules." "When preparing any change
  that is permitted by Go 1 compatibility but may nonetheless break some existing programs, we first engineer the
  change to keep as many existing programs working as possible. For the remaining programs, we define a new GODEBUG
  setting that allows individual programs to opt back in to the old behavior. A GODEBUG setting may not be added if
  doing so is infeasible, but that should be extremely rare." These settings are "maintained for a minimum of two
  years (four Go releases)". "As an exception, GODEBUGs introduced for security releases will have the new behavior
  apply to all versions", whatever Go version a module's `go.mod` declares. — [Go, Backwards Compatibility, and GODEBUG](https://go.dev/doc/godebug)
- Release policy: "We fix critical problems, including critical security problems, in supported releases as needed
  by issuing minor revisions (for example, Go 1.6.1, Go 1.6.2, and so on)." Go calls 1.N releases "major" (e.g.
  "Go 1.27.0 is a major release of Go"). — [Go Release History](https://go.dev/doc/devel/release)

**curl**
- "The main version number is bumped when *really* big, world colliding changes are made. The release number is
  bumped when changes are performed or things/features are added. The patch number is bumped when the changes are
  mere bugfixes." — [curl docs/VERSIONS.md](https://github.com/curl/curl/blob/master/docs/VERSIONS.md)

### Inferences
- Read literally, SemVer and Conventional Commits make any documented behaviour that consumers rely on part of the
  public API. They offer no security exemption, and the FAQ leaves the call to "best judgment".
- Among the policies read, .NET's rules most directly classify cases (3) and (4) as breaking. They put "decreasing
  the range of accepted values" and "a new/different exception type" in the grey-area bucket, which needs a
  risk-benefit review and is often shipped "with compat switch". A more-derived exception subtype is explicitly
  allowed.
- Go's model is the clearest precedent for "security changes may break, but ship them with an opt-out": the change
  is allowed, and a GODEBUG restores the old behaviour where feasible. For security releases, the new default
  applies regardless of the version `go.mod` declares.
- Azure's process puts security fixes under **Bugs Fixed** while its versioning rule reserves major versions for
  breaking changes. In effect, a security behaviour change that "breaks existing functionality" has no designated
  home. The practice below shows Azure resolving that case by case.

### Gaps
- I found no written versioning or breaking-change policy for OkHttp, Python requests or urllib3. Their practice is
  inferred from changelogs only.
- The curl paths I tried for an API-compatibility policy document (`docs/API-COMPAT.md`,
  `docs/internals/API-COMPAT.md`) returned 404. I did not find curl's written stance on behavioural breaks beyond
  VERSIONS.md and the advisories quoted below.
- The Azure .NET guideline text quoted is from the GitHub `main` source. I did not confirm that the rendered
  azure.github.io page shows the same revision.
- I could not find an Azure-wide document that defines "behavioral breaking change" for Java, Python or JS. Only
  the .NET guidelines classify behavioural changes, by delegating to the .NET runtime rules.

## Key question 2: In practice, how were concrete security behaviour changes versioned and labelled, and was an opt-out provided?

### Takeaway
In almost every concrete case found, peers shipped security behaviour changes of all four kinds as patch or minor
releases. They labelled them as fixes ("Fix:", "Bugfixes", "Bugs Fixed", "Security", `fix:` without `!`), not as
breaking changes. An opt-out was common but not universal: curl, urllib3, Go, the JDK and several Azure SDKs
provided one, while requests, undici, OkHttp and google-http-java-client did not. The two exceptions were Azure
.NET, which put "Cookies are no longer set on requests by default" (with an opt-out switch) and a log-sanitization
change under **Breaking Changes** in minor or beta releases, and OkHttp, whose auth-header drop on redirect landed
in its 2.0 major release.

### Cited Findings

#### Case 1: no longer sending proxy credentials or `Proxy-Authorization` to the origin server
- **OkHttp 2.6.0** (2015-11-22, minor) shipped this under "Fix:": "Don't use the request's `User-Agent` or
  `Proxy-Authorization` when connecting to an HTTPS server via an HTTP tunnel. The `Proxy-Authorization` header was
  being leaked to the origin server." No opt-out is mentioned. — [OkHttp changelog 2.x](https://github.com/square/okhttp/blob/master/docs/changelogs/changelog_2x.md)
- **Python requests 2.31.0** (2023-05-22, minor; the release contains only this change) has a **Security** section:
  "Versions of Requests between v2.3.0 and v2.30.0 are vulnerable to potential forwarding of `Proxy-Authorization`
  headers to destination servers when following HTTPS redirects ... it previously reattached the
  `Proxy-Authorization` header incorrectly". It tells users to upgrade "and rotate their proxy credentials", cites
  GHSA-j8r2-6x86-q33q and CVE-2023-32681, and offers no opt-out. — [requests HISTORY.md](https://github.com/psf/requests/blob/main/HISTORY.md)
- requests 2.27.0 (2022-01-03, minor), under **Bugfixes**: "Fixed regression in Requests 2.26.0 where
  `Proxy-Authorization` was incorrectly stripped from all requests sent with `Session.send`." This shows the
  opposite failure, over-stripping, also being treated as a bugfix. — [requests HISTORY.md](https://github.com/psf/requests/blob/main/HISTORY.md)
- **urllib3 1.26.19 and 2.2.2** (both 2024-06-17, patch), with no section header: "Added the `Proxy-Authorization`
  header to the list of headers to strip from requests when redirecting to a different host. As before, different
  headers can be set via `Retry.remove_headers_on_redirect`." That setting is configurable, so it serves as an
  opt-out. — [urllib3 CHANGES.rst](https://github.com/urllib3/urllib3/blob/main/CHANGES.rst)
- urllib3 2.7.0 (2026-05-07, minor), **Security**: "HTTP pools created using `ProxyManager.connection_from_url` did
  not strip sensitive headers specified in `Retry.remove_headers_on_redirect` when redirecting to a different host"
  (GHSA-qccp-gfcp-xxvc). urllib3 2.8.1 (2026-12-15, patch), **Security**: "Sensitive proxy headers disclosed through
  tunnels in low-level redirects" (High severity, GHSA-rhw4-jf8v-p749). — [urllib3 CHANGES.rst](https://github.com/urllib3/urllib3/blob/main/CHANGES.rst)
- **undici (Node.js)**, advisory "Proxy-Authorization header not cleared on cross-origin redirect in fetch"
  (CVE-2024-24758): fixed in the patch releases v5.28.3 and v6.6.1, severity Low (CVSS 3.9). The advisory says
  "There are no known workarounds" and mentions no opt-out. Undici "already cleared Authorization headers on
  cross-origin redirects". — [undici GHSA-3787-6prv-h9w3](https://github.com/nodejs/undici/security/advisories/GHSA-3787-6prv-h9w3)
- **google-http-java-client 2.2.1** (2026-12-10, patch), under **Bug Fixes**: "Harden HttpRequest.handleRedirect
  for 301/302 and cross-origin redirects (#2200)". The PR is titled `fix: harden HttpRequest.handleRedirect for
  301/302 and cross-origin redirects`, with no `!`. On cross-origin redirects it strips `Cookie`,
  `Proxy-Authorization`, `Metadata-Flavor` and `x-goog-*`. No opt-out or breaking-change note is mentioned. — [google-http-java-client CHANGELOG](https://github.com/googleapis/google-http-java-client/blob/main/CHANGELOG.md); [PR #2200](https://github.com/googleapis/google-http-java-client/pull/2200)
- **JDK 8u111** (Java SE 8 update release), "Disable Basic authentication for HTTPS tunneling": "the Basic
  authentication scheme has been deactivated, by default ... Now, proxies requiring Basic authentication when
  setting up a tunnel for HTTPS will no longer succeed by default. If required, this authentication scheme can be
  reactivated by removing Basic from the jdk.http.auth.tunneling.disabledSchemes networking property, or by setting
  a system property of the same name to "" ( empty )". This is a proxy-credential behaviour change shipped in an
  update release, with an opt-out. — [Oracle JDK 8u111 Release Notes](https://www.oracle.com/java/technologies/javase/8u111-relnotes.html)
- **Azure SDK for Java azure-core 1.62.0** (2026-12-02, minor) is a related proxy-routing change, not a credential
  change. Under **Features Added**: "Added the `AZURE_NON_PROXY_PARSER_VERSION` environment variable and system
  property to opt in to corrected `ProxyOptions` non-proxy host matching ... The default, `1`, keeps the current
  matching, and `2` will become the default in a future release." It is an opt-in first, with a default flip
  announced for later. — [azure-core (Java) CHANGELOG](https://github.com/Azure/azure-sdk-for-java/blob/main/sdk/core/azure-core/CHANGELOG.md)

#### Case 2: no longer re-sending `Authorization`/`Cookie` on certain redirects
- **Go net/http**, CVE-2023-45289 "Incorrect forwarding of sensitive headers and cookies on HTTP redirect": fixed in
  1.21.8 and 1.22.1. — [Go vuln GO-2024-2600](https://vuln.go.dev/ID/GO-2024-2600.json). Release notes describe
  go1.22.1 (2024-03-05) only as "includes security fixes to the crypto/x509, html/template, net/http,
  net/http/cookiejar, and net/mail packages". — [Go Release History](https://go.dev/doc/devel/release)
- **Go net/http**, CVE-2024-45336 "Sensitive headers incorrectly sent after cross-domain redirect": a later
  same-domain hop restored headers dropped on a cross-domain hop. Fixed in 1.22.11 and 1.23.5, both released
  2025-01-16 as "security fixes to the crypto/x509 and net/http packages". — [Go vuln GO-2025-3420](https://vuln.go.dev/ID/GO-2025-3420.json); [Go Release History](https://go.dev/doc/devel/release)
- The GODEBUG page lists no redirect-related setting (`grep -ci redirect` on its text → 0). So, as far as that page
  shows, neither redirect fix came with a GODEBUG opt-out. — [Go GODEBUG](https://go.dev/doc/godebug)
- **Python requests 2.20.0** (2018-10-18, minor), under **Bugfixes**: "Requests removes Authorization header from
  requests redirected from https to http on the same hostname. (CVE-2018-18074)". No opt-out. 2.20.1 (2018-11-08,
  patch), under **Bugfixes**: "Fixed bug with unintended Authorization header stripping for redirects using default
  ports (http/80, https/443)." — [requests HISTORY.md](https://github.com/psf/requests/blob/main/HISTORY.md)
- requests 2.6.0 (2015-03-14, minor), under **Bugfixes**: "CVE-2015-2296: Fix handling of cookies on redirect.
  Previously a cookie without a host value set would use the hostname for the redirected URL exposing requests
  users to session fixation attacks". — [requests HISTORY.md](https://github.com/psf/requests/blob/main/HISTORY.md)
- **urllib3** made these changes in patch releases, with header list configurable through
  `Retry.remove_headers_on_redirect`:
  - 1.24.2 (2019-04-17): "Remove Authorization header regardless of case when redirecting to cross-site."
  - 1.26.17 and 2.0.6 (2023-10-02): "Added the `Cookie` header to the list of headers to strip from requests when
    redirecting to a different host. As before, different headers can be set via
    `Retry.remove_headers_on_redirect`."

  — [urllib3 CHANGES.rst](https://github.com/urllib3/urllib3/blob/main/CHANGES.rst)
- **curl 7.58.0** (CVE-2018-1000007, 2018-01-24; a "release number" bump in curl's scheme): "custom Authorization:
  headers are limited ... they are only sent to the host used in the original URL unless curl is told that it is OK
  to pass on to others using the CURLOPT_UNRESTRICTED_AUTH option. NOTE: this solution creates a slight change in
  behavior. Users who actually want to pass on the header to other hosts now need to give curl that specific
  permission ... with --location-trusted". This is an explicit behaviour change with an opt-out. — [curl CVE-2018-1000007](https://curl.se/docs/CVE-2018-1000007.html)
- **curl 7.83.0** (2022-04-27), CVE-2022-27776: "the same-host check is extended to check the port number and
  protocol as well". The advisory adds that "curl and libcurl have options that allow users to opt out from this
  check, but that is not set by default." CVE-2022-27774 covers credentials leaking on cross-protocol or
  cross-port redirects and was fixed in the same release. — [curl CVE-2022-27776](https://curl.se/docs/CVE-2022-27776.html); [curl CVE-2022-27774](https://curl.se/docs/CVE-2022-27774.html)
- **OkHttp 2.0.0-RC1** (2014-05-23, a major release) lists "Drop authentication headers on redirect." under
  "Implementation changes". — [OkHttp changelog 2.x](https://github.com/square/okhttp/blob/master/docs/changelogs/changelog_2x.md)
- **Azure SDK for JS, @azure/core-rest-pipeline**:
  - 1.8.0 (2022-03-31, minor), **Bugs Fixed**: "Updated `redirectPolicy` to remove the `Authorization` header from
    redirected requests."
  - 1.26.0 (unreleased at time of reading), **Bugs Fixed**: "Skip bearer token authentication challenges after a
    redirect changes the request origin, preventing re-authorization of cross-origin redirect destinations."

  — [core-rest-pipeline CHANGELOG](https://github.com/Azure/azure-sdk-for-js/blob/main/sdk/core/core-rest-pipeline/CHANGELOG.md)
- **Azure SDK for .NET, Azure.Core**:
  - 1.59.0 (2026-06-09, minor), **Bugs Fixed**: "Fixed `BearerTokenAuthenticationPolicy` so that the
    `Authorization` header is no longer re-attached to a request that has been redirected to a different host."
    There is no switch. The entry tells callers who "depended on the bearer token being re-attached on cross-host
    redirects" to "construct a separate client targeting the redirect-target host".
  - 1.23.0 (2022-03-21, minor), **Breaking Changes**: "Cookies are no longer set on requests by default. Cookies
    can be re-enabled for `HttpClientTransport` by either setting an AppContext switch named
    "Azure.Core.Pipeline.HttpClientTransport.EnableCookies" to true or by setting the environment variable,
    "AZURE_CORE_HTTPCLIENT_ENABLE_COOKIES" to "true"". The entry does not state the motivation.

  — [Azure.Core CHANGELOG](https://github.com/Azure/azure-sdk-for-net/blob/main/sdk/core/Azure.Core/CHANGELOG.md)
- **Azure SDK for Python, azure-core**:
  - 1.28.0 (2023-07-06, minor), **Features Added**: "Added `SensitiveHeaderCleanupPolicy` that cleans up sensitive
    headers if a redirect happens and the new destination is in another domain." — [azure-core (Python) CHANGELOG](https://github.com/Azure/azure-sdk-for-python/blob/main/sdk/core/azure-core/CHANGELOG.md)
  - On current `main`, `PipelineClient` adds this policy by default whenever a redirect policy is configured. Its
    default headers are `Authorization` and `x-ms-authorization-auxiliary`, and it has an opt-out keyword
    (":keyword bool disable_redirect_cleanup: Opt out cleaning up sensitive headers when redirecting to another
    domain."). — [_pipeline_client.py](https://github.com/Azure/azure-sdk-for-python/blob/main/sdk/core/azure-core/azure/core/_pipeline_client.py); [_sensitive_header_cleanup_policy.py](https://github.com/Azure/azure-sdk-for-python/blob/main/sdk/core/azure-core/azure/core/pipeline/policies/_sensitive_header_cleanup_policy.py)
  - 1.38.3 (2026-03-12, patch), **Bugs Fixed**: "Fixed `SensitiveHeaderCleanupPolicy` to persist the
    `insecure_domain_change` flag across retries after a cross-domain redirect." — [azure-core (Python) CHANGELOG](https://github.com/Azure/azure-sdk-for-python/blob/main/sdk/core/azure-core/CHANGELOG.md)
- **google-http-java-client 2.2.1** (patch, `fix:`): strips `Cookie` and other credential-bearing headers on
  cross-origin redirects, and treats a same-host http→https redirect as cross-origin. Its PR notes that clearing
  the unsuccessful-response handler "also disables response-based retry/backoff on the redirected target". — [PR #2200](https://github.com/googleapis/google-http-java-client/pull/2200)

#### Case 3: refusing URLs or links that were previously followed or accepted
- **Azure SDK for JS, @azure/core-rest-pipeline 1.23.0** (2026-03-05, minor): under **Bugs Fixed**, "The redirect
  policy now only follows same-origin redirects by default. Set `allowCrossOriginRedirects` to `true` to restore the
  previous behavior." The opt-out is listed under **Features Added**: "Added `allowCrossOriginRedirects` option to
  `RedirectPolicyOptions`." — [core-rest-pipeline CHANGELOG](https://github.com/Azure/azure-sdk-for-js/blob/main/sdk/core/core-rest-pipeline/CHANGELOG.md)
- **Azure SDK for .NET, Azure.Core 1.33.0** (2023-06-16, minor), under **Other Changes**: "Client redirects are now
  disabled by default and can be enabled by setting providing a custom transport in `ClientOptions'. Client Authors
  can also enable redirects by setting `HttpPipelineTransportOptions.IsClientRedirectEnabled` to `true`". — [Azure.Core CHANGELOG](https://github.com/Azure/azure-sdk-for-net/blob/main/sdk/core/Azure.Core/CHANGELOG.md)
- **google-http-java-client 2.2.1** (patch, `fix:`, no `!`): refuses https→http downgrades and redirect targets
  that are not HTTP or HTTPS. On 301/302 it turns POST into a bodyless GET and refuses other body-carrying methods
  such as PUT. No opt-out is mentioned. — [PR #2200](https://github.com/googleapis/google-http-java-client/pull/2200)
- **curl 7.19.4** (2009-03-03, a patch-number bump), CVE-2009-0037: "libcurl 7.19.4 introduces a new option called
  CURLOPT_REDIR_PROTOCOLS, which applications can use to tell libcurl what target protocols automatic redirect
  followings are allowed to use. By default this excludes FILE and SCP URLs." Redirects that used to be followed
  are refused by default, and the new option reconfigures the list. — [curl CVE-2009-0037](https://curl.se/docs/CVE-2009-0037.html)
- **Go, URL and HTTP input**, all with a GODEBUG opt-out:
  - Go 1.26 (a major release in Go's numbering) added `urlstrictcolons`: "The default urlstrictcolons=1 rejects URLs
    such as http://localhost:1:2 or http://::1/."
  - Go 1.22 "made it an error for a request or response read by a net/http client or server to have an empty
    Content-Length header", controlled by `httplaxcontentlength`.
  - Go 1.26's `urlmaxqueryparams` and `httpcookiemaxnum` limits were, "To avoid denial of service attacks", backported
    with their defaults to point releases (1.25.6/1.24.12 and 1.25.2/1.24.8).
  - The `multipartmaxheaders` limit "was backported to Go 1.19.8+ and Go 1.20.3+".

  — [Go GODEBUG](https://go.dev/doc/godebug)
- **OkHttp**, under "Fix:" or "New:" entries:
  - 2.6.0 (minor): "Fix: Reject bad characters in the URL hostname."
  - 3.7.0 (minor): "Fix: Do not honor cookies set on a public domain."
  - 5.0.0-alpha.9 (pre-release of a major): "New: Enforce label length limits in URLs. `HttpUrl` now rejects URLs
    whose domains aren't valid."
  - 5.5.0 (minor): "Fix: Our default TLS hostname verifier now reject hosts that fail IP canonicalization."

  — [OkHttp changelog 2.x](https://github.com/square/okhttp/blob/master/docs/changelogs/changelog_2x.md); [OkHttp changelog 3.x](https://github.com/square/okhttp/blob/master/docs/changelogs/changelog_3x.md); [OkHttp CHANGELOG](https://github.com/square/okhttp/blob/master/CHANGELOG.md)
- **google-auth-library-java**:
  - 1.1.0 (2021-08-17, minor), **Bug Fixes**: "add validation for the token URL and service account impersonation
    URL for Workload Identity Federation".
  - 1.16.0 (2023-02-15, minor), **Bug Fixes**: "Removed url pattern validation for google urls in external account
    credential configurations".

  — [google-auth-library-java CHANGELOG](https://github.com/googleapis/google-auth-library-java/blob/main/CHANGELOG.md)
- **urllib3 2.8.1** (2026-12-15, patch), **Bugfixes**: "Tightened numeric validation of response framing fields ...
  chunk sizes such as `0x5` are now rejected when streaming chunked responses." — [urllib3 CHANGES.rst](https://github.com/urllib3/urllib3/blob/main/CHANGES.rst)

#### Case 4: throwing a different exception type, or a new one, for invalid input
- **.NET rules**: a more-derived exception is allowed, and any other new exception is disallowed. "Throwing a
  new/different exception type in an existing common scenario" is Bucket 2, which needs risk-benefit review and may
  be accepted "with compat switch". — [breaking-change-rules.md](https://github.com/dotnet/runtime/blob/main/docs/coding-guidelines/breaking-change-rules.md); [breaking-changes.md](https://github.com/dotnet/runtime/blob/main/docs/coding-guidelines/breaking-changes.md)
- **Azure SDK for .NET, Azure.Core 1.66.0-beta.1** (unreleased at time of reading), under **Bugs Fixed**: "Fixed
  `RequestHeaders.Add` and `RequestHeaders.SetValue` to reject header values containing carriage return (`\r`), line
  feed (`\n`), or NUL (`\0`) characters to prevent header injection. These methods now throw `ArgumentException` for
  such values." In the same entry, URL sanitization of redirect diagnostic events is filed under **Breaking
  Changes**, with an allow-list opt-out (`options.Diagnostics.LoggedQueryParameters.Add("paramName")`). — [Azure.Core CHANGELOG](https://github.com/Azure/azure-sdk-for-net/blob/main/sdk/core/Azure.Core/CHANGELOG.md)
- **Python requests 2.27.0** (2022-01-03, minor):
  - **Improvements**: "Added a `requests.exceptions.JSONDecodeError` ... This gets raised in the `response.json()`
    method, and is backwards compatible as it inherits from previously thrown exceptions."
  - **Bugfixes**: "Fixed urllib3 exception leak, wrapping `urllib3.exceptions.InvalidHeader` with
    `requests.exceptions.InvalidHeader`." The changelog does not say whether the new type inherits from the old one.
  - 2.20.0 (minor), **Bugfixes**: "Fixed exception leak where certain redirect urls would raise uncaught urllib3
    exceptions."

  — [requests HISTORY.md](https://github.com/psf/requests/blob/main/HISTORY.md)
- **Azure SDK for Java, azure-core 1.62.0** (minor), **Bugs Fixed**: "Fixed `ProxyOptions` throwing
  `StringIndexOutOfBoundsException` for non-proxy hosts such as `.*`." This removes an unchecked exception and is
  treated as a bug fix. — [azure-core (Java) CHANGELOG](https://github.com/Azure/azure-sdk-for-java/blob/main/sdk/core/azure-core/CHANGELOG.md)

#### Non-security comparator: what a "minor" can carry at AWS
- **AWS SDK for Java v2 2.30.0** changed a default. "Beginning with version 2.30.0 ... the SDK provides default
  integrity protections by automatically calculating a `CRC32` checksum for uploads", and "Along with the release
  of CRC32 checksum behavior with version 2.30.0, the SDK stopped calculating MD5 checksums on required
  operations." The opt-out is `request_checksum_calculation`/`response_checksum_validation = WHEN_REQUIRED`, set
  through the profile, the `AWS_REQUEST_CHECKSUM_CALCULATION`/`AWS_RESPONSE_CHECKSUM_VALIDATION` environment
  variables, the system property `aws.requestChecksumCalculation`, or the client builder. A `LegacyMd5Plugin`
  followed in 2.31.32. This is a data-integrity change, not a security fix, shipped as a minor with opt-outs. — [AWS SDK for Java 2.x, Data integrity protection with checksums](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/s3-checksums.html)

### Inferences
Summary matrix, synthesised from the findings above:

| Case | Shipped as breaking (major, **Breaking Changes**, or `!`) | Shipped as fix or security note (minor/patch) | Opt-out provided |
|---|---|---|---|
| 1. Stop sending proxy creds / `Proxy-Authorization` to origin | none found | OkHttp 2.6.0, requests 2.31.0, urllib3 1.26.19/2.2.2/2.7.0/2.8.1, undici 5.28.3/6.6.1, google-http-java-client 2.2.1, JDK 8u111 | urllib3 (header list config), JDK (system property). None in requests, undici, OkHttp or google-http-java-client. |
| 2. Stop re-sending `Authorization`/`Cookie` on redirects | OkHttp 2.0.0 (part of a major); Azure.Core 1.23.0 cookies under **Breaking Changes**, motivation unstated, in a minor | Go 1.21.8/1.22.1/1.22.11/1.23.5, requests 2.20.0/2.6.0, urllib3 1.24.2/1.26.17/2.0.6, curl 7.58.0/7.83.0, Azure JS 1.8.0, Azure.Core 1.59.0, azure-core Py 1.28.0 (as **Features Added**), google-http-java-client 2.2.1 | curl (`CURLOPT_UNRESTRICTED_AUTH`), urllib3, azure-core Py (`disable_redirect_cleanup`), Azure.Core cookies (AppContext switch). None in Go or requests. |
| 3. Refuse URLs or links previously followed | none found | Azure JS 1.23.0, Azure.Core 1.33.0 (**Other Changes**), google-http-java-client 2.2.1, curl 7.19.4, OkHttp 2.6.0/3.7.0/5.5.0, google-auth-library-java 1.1.0, urllib3 2.8.1 | Azure JS (`allowCrossOriginRedirects`), Azure.Core (re-enable redirects), curl (`CURLOPT_REDIR_PROTOCOLS`), Go (GODEBUG per setting). None in google-http-java-client. |
| 4. Different or new exception for invalid input | none found (.NET rules would classify it as Bucket 2) | Azure.Core 1.66.0-beta.1 (**Bugs Fixed**, new `ArgumentException`), requests 2.27.0/2.20.0, azure-core Java 1.62.0 | requests chose a subclass of the old types for compatibility (`JSONDecodeError`) |

- The dominant peer practice for security-motivated behaviour changes is: ship in the next patch or minor release,
  label as a fix or security entry, and describe the behaviour change in the note. curl's "this solution creates a
  slight change in behavior" and Azure.Core 1.59.0's migration advice are the most explicit examples.
- Opt-outs cluster around changes that refuse to follow something, or that strip a header a caller set on
  purpose: curl's `--location-trusted`, Azure JS `allowCrossOriginRedirects`, urllib3 `remove_headers_on_redirect`,
  azure-core Python `disable_redirect_cleanup`, the JDK system property and Go's GODEBUG. Pure leak fixes, where
  the old behaviour leaked a secret the caller never meant to send to that host, usually shipped with no opt-out:
  requests 2.31.0, undici, Go's redirect CVEs, OkHttp 2.6.0 and google-http-java-client 2.2.1.
- No peer found here marked a security leak fix with a Conventional Commits `!`. The one Conventional-Commits
  peer with a concrete example, google-http-java-client, used `fix:` for a patch release that stripped
  `Proxy-Authorization`/`Cookie` cross-origin and refused https→http downgrades. If release-please had seen `!`, it
  would have made that a major release.
- The closest thing to a peer labelling such a change "breaking" is Azure .NET. It filed a default change with an
  AppContext opt-out (cookies off, 1.23.0) and a logging change under **Breaking Changes**, but still shipped both
  in minor or beta versions, not majors. Its own guidelines reserve behavioural breaks for majors. The practice and
  the guideline therefore disagree, and the cookie entry does not say whether it was security-motivated.
- A team that follows SemVer literally and uses .NET-style rules would call cases (3) and (4) behaviourally
  breaking. The peers counter-argue the way Go's policy does: an insecure behaviour is a bug, and fixing it is
  allowed even though it breaks someone. The mitigation is an opt-out or a staged default flip, as in azure-core
  Java's `AZURE_NON_PROXY_PARSER_VERSION`: opt-in now, default later.

### Gaps
- **Google auth libraries**: I found no security behaviour change in google-auth-library-java or -python release
  notes that stopped sending a credential on redirect or to a proxy. The google-auth-library-python changelog was
  downloaded but not reviewed in depth.
- **AWS SDK for Java v2**: I found no security-motivated header-stripping or proxy-credential change. The root
  CHANGELOG.md holds only the latest release (2.61.0, 2026-12-14), and the per-minor changelog files were not
  searched.
- **Azure SDK for Java, redirects**: I found no azure-core changelog entry that changed redirect credential
  handling. A grep of `DefaultRedirectStrategy.java` on `main` found no `Authorization` removal, but I did not check
  whether stripping happens elsewhere in the pipeline, so I cannot say whether Java strips it.
- **Azure SDK for Python**: I verified that `SensitiveHeaderCleanupPolicy` is in the default pipeline on current
  `main`, not that it was on by default in the 1.28.0 release itself.
- **google-http-java-client #2200**: the PR's details (stripped headers, refused methods and schemes, no `!`, no
  opt-out) come from a summarising fetch of the PR page, not from reading the diff.
- **Motivation**: the Azure.Core 1.23.0 cookie change and the 1.33.0 redirect-disable change do not state whether
  they were security-motivated.
- **urllib3 2.8.1 CVE numbers**: the changelog lists CVE IDs in an unusually large range (e.g. `CVE-2026-141412`).
  I cite the GHSA IDs instead and did not verify the CVE records.
- **Go**: absence of a GODEBUG for the redirect CVEs is inferred from the GODEBUG page having no redirect setting.
  I did not read the Go CLs for those fixes.
- **Python requests CVE-2023-32681**: the GitHub advisory API returned 403 through this environment's proxy, so the
  advisory's own severity and wording were not read. The HISTORY.md entry is quoted instead.
