# How peer Java SDKs and HTTP libraries test JDK-version-dependent URL parsing

Scope note: peer repositories were shallow-cloned on 2026-12-19 and read at the commits named in each link.
These are OkHttp `square/okhttp@1929742`, Apache HttpClient 5 `apache/httpcomponents-client@6995beb` (master),
google-http-java-client `@c7b770d`, Netty `netty/netty@12b80b9` (branch 4.2), Azure SDK for Java `@9db17d5`
(sparse: `sdk/core`, `eng/pipelines`), AWS SDK for Java v2 `@e3d45e5` (sparse: `core`, `http-clients`, `utils`,
`test`, `.github`, `buildspecs`) and google-cloud-java `@ed83c25` (sparse: `.github`, `sdk-platform-java`, which
now holds gax-java). JDK behaviour was checked two ways: in OpenJDK sources at named tags, and by running a probe
program on Temurin 8u514 (`1.8.0_514`), Temurin 11.0.33.1, Temurin 17.0.21.1, OpenJDK 21.0.13.1 and Temurin
25.0.5.1. The probe code is reproduced under Q3.

## Q1. Which JDK versions do these projects test on in CI?

### Takeaway
Every peer checked that still supports Java 8 runs its unit tests on JDK 8 and on at least one JDK of 21 or later.
The JDKs in their matrices as of December 2026:
- OkHttp: 8, 11, 17, 21 and 24.
- HttpClient 5: 8, 11, 17, 21 and 25.
- google-http-java-client: 8, 11, 17, 21 and 25.
- gax / google-cloud-java: 8, 11, 17, 21, 25 and 27.
- Netty 4.2: 8, 11, 17, 21, 24, 25 and 26.
- Azure core: 8, 11, 17, 21 and 25.
- AWS SDK v2: its CI matrix is not public.

Several of them build once and run the tests on a different JDK. That is the same shape as the change java-sdk plans.

### Cited Findings
- **OkHttp.**
  - The `jvm` job's matrix is `java-version: [8, 11, 17, 21]`. It runs
    `./gradlew test allTests -Ptest.java.version=${{ matrix.java-version }}`, which means Gradle builds on JDK 21 and
    runs the tests on the matrix JDK — [build.yml L85-L117](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/.github/workflows/build.yml#L85-L117).
  - When the property is unset, the test JVM defaults to 21:
    `findProperty("test.java.version")?.toString()?.toInt() ?: 21` — [OkHttpBuildUtils.kt L24](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/build-logic/src/main/kotlin/okhttp3/buildsupport/OkHttpBuildUtils.kt#L24).
  - The `openjdklatest` job runs the tests with `-Ptest.java.version=24`.
  - The `openjdkearlyaccess` job (25-ea) is disabled with `if: false` — [build.yml L193-L230](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/.github/workflows/build.yml#L193-L230).
  - The workflow's `github.repository ==` conditions name `lysine-dev/okhttp`, although the clone came from
    `square/okhttp`. I did not check whether the project has moved.
- **Apache HttpClient 5.**
  - The matrix is `os: [ubuntu-latest, macos-latest]` × `java: [ 11, 17, 21, 25 ]`, plus `java: 8` on Ubuntu. The
    comment above it reads "All LTS versions plus the current version".
  - Maven runs on JDK 17, and the matrix JDK is passed as a Maven toolchain with `-DjavaVersion=...` — [maven.yml L31-L103](https://github.com/apache/httpcomponents-client/blob/6995beb3fc25593ae6dff284b3fa730d3be54dd9/.github/workflows/maven.yml#L31-L103).
- **google-http-java-client.**
  - The `units` matrix is `java: [8, 11, 17, 25]`.
  - A separate `units-java21` job is commented "Building using Java 8 and run the tests with Java 21 runtime". It sets
    `SUREFIRE_JVM_OPT=-Djvm=${JAVA_HOME}/bin/java` to the JDK 21 path, then builds on JDK 8 — [ci.yaml L23-L37, L92-L115](https://github.com/googleapis/google-http-java-client/blob/c7b770de82a01c406f93ef5be57e1dc525457ac6/.github/workflows/ci.yaml#L23-L115).
- **gax-java / sdk-platform-java, now part of google-cloud-java.**
  - The old repository's README says: "THIS REPOSITORY IS DEPRECATED. ALL OF ITS CONTENT AND HISTORY HAS BEEN MOVED TO
    GOOGLE-CLOUD-JAVA" — [sdk-platform-java README](https://github.com/googleapis/sdk-platform-java/blob/febe86f1ea4f0b5e6d8454024ed499adb7dc9328/README.md).
  - In the monorepo, the `units` matrix is `java: [ 11, 17, 21, 25, 27 ]`.
  - The `sdk-platform-java-8` job is commented "Java 8 tests uses JDK 17 to compile and JDK 8 to run tests". It runs
    `mvn verify ... -Djvm="${JAVA8_HOME}/bin/java"` — [sdk-platform-java-ci.yaml L30-L160](https://github.com/googleapis/google-cloud-java/blob/ed83c25ecf00aa0f4947ca6289a4723fefc26628/.github/workflows/sdk-platform-java-ci.yaml#L30-L160).
  - The monorepo-wide `ci.yaml` has the same `units` matrix [11, 17, 21, 25, 27] and a `units-8-runtime` job — [ci.yaml L73-L122](https://github.com/googleapis/google-cloud-java/blob/ed83c25ecf00aa0f4947ca6289a4723fefc26628/.github/workflows/ci.yaml#L73-L122).
- **Netty 4.2.**
  - The PR build has these setups: `linux-x86_64-java11`, `-java17`, `-java21`, `-java21-graal`, `-java24`,
    `-java25` and `-java26`.
  - There is also `linux-x86_64-java11-boringssl-jdk8-tests` — [ci-pr.yml L334-L365](https://github.com/netty/netty/blob/12b80b9df0c8d75486d7d64df0e41616e56b7946/.github/workflows/ci-pr.yml#L334-L365).
  - That setup's command is `-Pboringssl,jdk8-tests ... -DtestJavaHome=/usr/lib/jvm/java-1.8.0-openjdk`, so it builds
    on 11 and tests on 8 — [docker-compose.yaml L122-L124](https://github.com/netty/netty/blob/12b80b9df0c8d75486d7d64df0e41616e56b7946/docker/docker-compose.yaml#L122-L124).
  - Surefire's `<jvm>` is `${testJvm}`, which defaults to `${testJavaHome}/bin/java` — [pom.xml L835-L836, L1786](https://github.com/netty/netty/blob/12b80b9df0c8d75486d7d64df0e41616e56b7946/pom.xml#L835-L836).
  - Netty 4.2 compiles with `<maven.compiler.release>8</maven.compiler.release>` — [pom.xml L217-L219](https://github.com/netty/netty/blob/12b80b9df0c8d75486d7d64df0e41616e56b7946/pom.xml#L217-L219).
- **Azure SDK for Java.**
  - The platform matrix's base axis is `"JavaTestVersion": [ "1.8", "1.25" ]` across Ubuntu, Windows and macOS. Linux
    is excluded from 1.25 in the base axis.
  - Ubuntu-only includes add `1.11`, `1.17` and `1.21` with Netty, and `1.21` with the JDK HttpClient and Vert.x
    providers — [platform-matrix.json](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/eng/pipelines/templates/stages/platform-matrix.json).
  - Two includes run `1.25` with `-DskipCompile=true -DskipTestCompile=true`, which re-runs already-built artifacts on
    the newer JDK (same file).
- **AWS SDK for Java v2.**
  - The PR workflow downloads its build script from a private S3 bucket
    (`aws s3 cp s3://aws-sdk-builds-github-assets-prod-us-west-2/...`), so the JDK matrix is not visible — [pull-request-build.yml L31-L49](https://github.com/aws/aws-sdk-java-v2/blob/e3d45e5a20599f909e95268c6ccbe53852ffa789/.github/workflows/pull-request-build.yml#L31-L49).
  - The README says: "We maintain full support on Long-Term Support(LTS) releases: Java 8, Java 11, Java 17, and
    Java 21" — [README.md L152-L153](https://github.com/aws/aws-sdk-java-v2/blob/e3d45e5a20599f909e95268c6ccbe53852ffa789/README.md#L152-L153).
  - The test sources carry `@EnabledForJreRange(min = JRE.JAVA_19)` (see Q2), which suggests the tests do run on newer
    JDKs.

### Inferences
- "Compile once for Java 8, run the same test classes on 8 and on 21 or later" is the mainstream setup among these
  peers. OkHttp, google-http, gax, Netty and HttpClient 5 each wire it explicitly, through the Gradle test toolchain,
  Surefire `-Djvm`, or Maven toolchains.
- Any Java-8-target test that depends on how `java.net.URL` parses input meets JDK 21 or later in these peers' CI.

### Gaps
- I could not see AWS SDK v2's actual CI JDK matrix, because the PR build script lives in a private S3 bucket.
- I did not check Azure's newer `sdk/clientcore` tree, which was outside the sparse checkout.
- I did not determine why OkHttp's workflow conditions name `lysine-dev/okhttp`.

## Q2. How do their test suites handle JDK-version-dependent behaviour, especially URL/URI parsing?

### Takeaway
- None of the peers checked has a test that pins how `java.net.URL` parses malformed authority input (a backslash or
  `[` in the userinfo, or `@` or `\` in a host). They avoid that territory:
  - OkHttp parses with its own `HttpUrl`, and percent-encodes userinfo before converting to `java.net.URL`.
  - google-http and Azure wrap `java.net.URL` but only test well-formed inputs.
  - Nobody sets `jdk.net.url.delayParsing`.
- Where behaviour really does differ across JDKs, every peer pins the expected outcome to the JDK version. None
  accepts "either outcome" regardless of version. The mechanisms are:
  - complementary `@EnabledForJreRange` tests (AWS, Azure);
  - a ternary on the Java version (google-http);
  - catch the new exception, then assert the JDK is one that throws it (Netty);
  - an expected-failure rule that also fails when the code unexpectedly passes (OkHttp).
- OpenJDK's own regression test for the URL change does the same: it asserts exactly one outcome per parsing mode.

### Cited Findings
**OkHttp: its own URL parser, so java.net.URL quirks never reach the tests.**
- The `HttpUrl` KDoc section "Why another URL model?" says `java.net.URL` equality does DNS lookups and that
  `java.net.URI` is too strict — [HttpUrl.kt L210-L232](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/HttpUrl.kt#L210-L232).
- `HttpUrl.toUrl()` is `try { return URL(url) } catch (e: MalformedURLException) { throw RuntimeException(e) // Unexpected! }`.
  It is only ever fed OkHttp's canonical, percent-encoded form — [HttpUrl.kt L387-L393](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/HttpUrl.kt#L387-L393).
- The test `usernameCharacters()` expects `[`, `]`, `{`, `}`, `|`, `^`, `'`, `;`, `=` and `@` to be percent-encoded
  in the username, and `\` to be skipped — [HttpUrlTest.kt L425-L450](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/jvmTest/kotlin/okhttp3/HttpUrlTest.kt#L425-L450).
  For each code point, `UrlComponentEncodingTesterJvm.testToUrl` builds a `java.net.URL` from the canonical
  `HttpUrl` — [UrlComponentEncodingTesterJvm.kt L136-L147](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/jvmTest/kotlin/okhttp3/UrlComponentEncodingTesterJvm.kt#L136-L147).
  So the backslash and bracket inputs never reach `java.net.URL` raw, and the test passes unchanged on 8 through 24.
- Multiple `@` signs follow OkHttp's own rule, independent of the JDK. The test asserts that
  `parse("http://foo@bar@baz/path")` gives username `"foo@bar"` — [HttpUrlTest.kt L382-L387](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/jvmTest/kotlin/okhttp3/HttpUrlTest.kt#L382-L387).
  `java.net.URL` gives a different answer for that input on every JDK since 8u121 (see Q3).
- OkHttp's JDK-dependent behaviour elsewhere goes through `PlatformRule`:
  - `expectFailureFromJdkVersion(majorVersion)` and `expectFailureOnJdkVersion(majorVersion)` register expected
    failures for a version range — [PlatformRule.kt L133-L143](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp-testing-support/src/main/kotlin/okhttp3/testing/PlatformRule.kt#L133-L143).
    `failIfExpected()` then fails the test if a version expected to fail passes, so the expectation is two-sided.
  - `assumeJdkVersion(n)` skips the test unless the JDK is version n (`assumeTrue(PlatformVersion.majorVersion == majorVersion)`) — [PlatformRule.kt L327-L331](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp-testing-support/src/main/kotlin/okhttp3/testing/PlatformRule.kt#L327-L331).
  - Examples of use: `platform.expectFailureOnJdkVersion(12)` — [HttpOverHttp2Test.kt L1527](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/jvmTest/kotlin/okhttp3/internal/http2/HttpOverHttp2Test.kt#L1527),
    and `when { majorVersion > 11 -> ...; == 11 -> ...; == 8 -> ... }` per-version expectations — [JSSETest.kt L103-L119](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/jvmTest/kotlin/okhttp3/JSSETest.kt#L103-L119).
  - None of these targets URL parsing.

**AWS SDK v2: complementary JRE-range tests with exact expectations, each citing the JDK bug.**
- `// JDK 19+ changes the float formatting: https://bugs.openjdk.org/browse/JDK-8300869` heads two tests:
  - `@EnabledForJreRange(max = JRE.JAVA_18) floatSdkNumber_lt_jdk19()` asserts `"-1.23456792E8"`;
  - `@EnabledForJreRange(min = JRE.JAVA_19) floatSdkNumber_gt_jdk19()` asserts `"-1.2345679E8"`.
  
  Source: [SdkNumberTest.java L102-L118](https://github.com/aws/aws-sdk-java-v2/blob/e3d45e5a20599f909e95268c6ccbe53852ffa789/core/sdk-core/src/test/java/software/amazon/awssdk/core/SdkNumberTest.java#L102-L118).
- Removed-feature tests are range-capped. For example, `@EnabledForJreRange(max = JRE.JAVA_17)` caps the
  SecurityManager tests — [ApacheSecurityManagerHttpCallTest.java L23](https://github.com/aws/aws-sdk-java-v2/blob/e3d45e5a20599f909e95268c6ccbe53852ffa789/http-clients/apache-client/src/test/java/software/amazon/awssdk/http/apache/ApacheSecurityManagerHttpCallTest.java#L23).
- No `new URL(` call appears in the test sources of the sparse modules (grep count 0).

**Azure SDK for Java: JUnit 5 JRE conditions for platform features.**
- `@EnabledForJreRange(min = JRE.JAVA_8, max = JRE.JAVA_23, disabledReason = "Security manager was removed in Java 24")` — [JacksonAdapterSecurityIT.java L30](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core/src/test/java/com/azure/core/util/serializer/JacksonAdapterSecurityIT.java#L30).
- `@EnabledForJreRange(max = JRE.JAVA_8)` and `@EnabledForJreRange(min = JRE.JAVA_9)` sit on sibling tests — [ReflectionUtilsTests.java L28-L34](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core/src/test/java/com/azure/core/implementation/ReflectionUtilsTests.java#L28-L34).
- `@DisabledForJreRange(max = JRE.JAVA_11)` — [JdkHttpClientHttp2Tests.java L31](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core-http-jdk-httpclient/src/test/java/com/azure/core/http/jdk/httpclient/JdkHttpClientHttp2Tests.java#L31).
- In URL handling, azure-core has its own `UrlBuilder` parser. `UrlBuilder.toUrl()` still calls `new URL(HTTP, toString())`,
  with the comment "URI either cannot accept certain characters in the path or escapes '/'" — [UrlBuilder.java L345-L361](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core/src/main/java/com/azure/core/util/UrlBuilder.java#L345-L361).
- `ImplUtils.createUrl` is documented as "a temporary method that will be removed once all usages of URL#URL(String)
  are migrated to URI-based methods given the deprecation of the URL methods in Java 20". It carries
  `@SuppressWarnings("deprecation")` — [ImplUtils.java L365-L378](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core/src/main/java/com/azure/core/implementation/ImplUtils.java#L365-L378).
- No `new URL(` call appears in the `sdk/core` test sources (grep count 0).

**google-http-java-client: string-compared `java.version` gates, either branching the expectation or skipping.**
- Branching the expectation: `System.getProperty("java.version").compareTo("16") >= 0 ? EXPECED_ZIPPED : EXPECED_ZIPPED_BELOW_JAVA_16`,
  with the comment `// TODO: remove when no longer using Java < 16.` — [GZipEncodingTest.java L50-L56](https://github.com/googleapis/google-http-java-client/blob/c7b770de82a01c406f93ef5be57e1dc525457ac6/google-http-client/src/test/java/com/google/api/client/http/GZipEncodingTest.java#L50-L56).
- Skipping: `// TODO(chanseok): Java 17 returns an IOException ... Figure out a way to verify connection timeout works on Java 17+.`
  followed by `assumeTrue(System.getProperty("java.version").compareTo("17") < 0);` — [ApacheHttpTransportTest.java L230-L233](https://github.com/googleapis/google-http-java-client/blob/c7b770de82a01c406f93ef5be57e1dc525457ac6/google-http-client-apache-v2/src/test/java/com/google/api/client/http/apache/v2/ApacheHttpTransportTest.java#L230-L233).
- `GenericUrl(String)` parses with `java.net.URL` ("starting in version 1.18 this parses the encodedUrl using new
  URL(encodedUrl). In previous versions it used new URI(encodedUrl)"), and wraps `MalformedURLException` in
  `IllegalArgumentException` — [GenericUrl.java L92-L106](https://github.com/googleapis/google-http-java-client/blob/c7b770de82a01c406f93ef5be57e1dc525457ac6/google-http-client/src/main/java/com/google/api/client/http/GenericUrl.java#L92-L106).
  Its tests use only well-formed URLs. The nearest edge case is `setUserInfo("first.last:pa@@")` through the builder,
  not through parsing — [GenericUrlTest.java L415-L419](https://github.com/googleapis/google-http-java-client/blob/c7b770de82a01c406f93ef5be57e1dc525457ac6/google-http-client/src/test/java/com/google/api/client/http/GenericUrlTest.java#L415-L419).

**Netty 4.2: catch the new exception, then assert it is legitimate on this JDK.**
- The test asserts the old behaviour, and in the catch block asserts that the JDK is one where the new behaviour is
  expected:
  ```java
  try { assertEquals(1, session.getPeerCertificateChain().length); ... }
  catch (UnsupportedOperationException e) {
      // See https://bugs.openjdk.java.net/browse/JDK-8241039
      assertTrue(PlatformDependent.javaVersion() >= 15);
  }
  ```
  Source: [SSLEngineTest.java L1166-L1172](https://github.com/netty/netty/blob/12b80b9df0c8d75486d7d64df0e41616e56b7946/handler/src/test/java/io/netty/handler/ssl/SSLEngineTest.java#L1166-L1172).
- `@DisabledForJreRange(max = JRE.JAVA_17) // This test is much too slow on older Java versions.` — [HttpHeaderValidationUtilTest.java L392](https://github.com/netty/netty/blob/12b80b9df0c8d75486d7d64df0e41616e56b7946/codec-http/src/test/java/io/netty/handler/codec/http/HttpHeaderValidationUtilTest.java#L392).
- No `new URL(` call appears in Netty's test sources (grep count 0).

**Apache HttpClient 5: no JDK-version gates in tests.**
- The only version check is an HttpCore-version check in `UdsAsyncIntegrationTests`. HttpClient 5 does convert to
  `java.net.URL`, but only where a JDK API demands one: `SystemDefaultCredentialsProvider` calls
  `request.getUri().toURL()` and catches `URISyntaxException | MalformedURLException`, falling back to `null` — [SystemDefaultCredentialsProvider.java L80-L86](https://github.com/apache/httpcomponents-client/blob/6995beb3fc25593ae6dff284b3fa730d3be54dd9/httpclient5/src/main/java/org/apache/hc/client5/http/impl/auth/SystemDefaultCredentialsProvider.java#L80-L86).
- Its test builds the URL with the 4-arg constructor from ordinary values: `new URL(TARGET_SCHEME1, TARGET_HOST1, TARGET_PORT1, "/")` — [TestSystemDefaultCredentialsProvider.java L98](https://github.com/apache/httpcomponents-client/blob/6995beb3fc25593ae6dff284b3fa730d3be54dd9/httpclient5/src/test/java/org/apache/hc/client5/http/impl/auth/TestSystemDefaultCredentialsProvider.java#L98).

**OpenJDK's own regression test for the change pins one outcome per mode.**
- `EarlyOrDelayedParsing` runs four times: `@run junit`, then `-Djdk.net.url.delayParsing`,
  `-Djdk.net.url.delayParsing=true` and `-Djdk.net.url.delayParsing=false`.
- In early mode it asserts `assertThrows(MalformedURLException.class, () -> new URL(url))`.
- Otherwise it constructs the URL and asserts `assertThrows(IOException.class, () -> u.openConnection().connect())`.

Source: [EarlyOrDelayedParsing.java L25-L36, L414-L440 (jdk-25+36)](https://github.com/openjdk/jdk/blob/jdk-25%2B36/test/jdk/java/net/URL/EarlyOrDelayedParsing.java#L25-L36).

**Nobody sets the opt-out property.**
- A grep for `delayParsing` or `jdk.net.url` across all seven checkouts found no match.

### Inferences
- The peer pattern for an outcome that changed between JDK versions is a version-conditional exact expectation. Under
  it, each JDK asserts the one outcome it should produce, and the test also catches the new outcome showing up on an
  old JDK. The closest peer to "accept either" is Netty's catch block, and even that ties the accepted exception to
  `javaVersion() >= 15`. Applied to java-sdk, that means rows that expect acceptance on JDK ≤ 19 (or with
  `jdk.net.url.delayParsing` set) and the `MalformedURLException` messages on JDK ≥ 20, rather than a disjunction.
- An unconditional "accept that the parser refuses it" would turn a regression on JDK 8–19 into a silent pass, for
  example a code change that starts rejecting these inputs there. No peer leaves that hole for this class of
  difference.
- The structurally preferred peer approach is to stop depending on `java.net.URL` parsing of raw input. OkHttp
  validates and canonicalises first; HttpClient 5 tolerates conversion failure; Azure is migrating to `URI`. That
  matters if java-sdk's code under test, not only its tests, hands raw user strings to `java.net.URL`. Whether it
  does was not examined here; the brief excluded the java-sdk tree.
- Skipping on newer JDKs (google-http's `assumeTrue(... < "17")` with a TODO) is the peer pattern for "defer". It is
  marked as debt and loses coverage on the JDK consumers increasingly run.
- google-http's string comparison of `java.version` is fragile: `"9".compareTo("17") > 0`. JUnit's `JRE` conditions
  or a parsed major version, as OkHttp, Netty and Azure use, avoid that.

### Gaps
- I did not search httpcore5, where HttpClient 5's URI and authority parsing helpers live, or Spring and Jetty. They
  might hold a direct example of a test that pins `java.net.URL` acceptance of malformed authority input.
- A web search for the exact error strings turned up no public peer issue or PR about tests breaking on them. That
  is not proof none exists.
- Which JUnit 5 version first ships `JRE.JAVA_20` (needed for `@EnabledForJreRange(min = JAVA_20)`) was not
  verified. A parsed major version or a Kotlin helper avoids the question.

## Q3. What changed in java.net.URL / java.net.URI parsing across JDK versions?

### Takeaway
The changes, in order:
- **JDK 8u121.** An authority with more than one `@` stopped being split into userinfo and host. Since then,
  `java.net.URL` gives `host=""` and `userInfo=null` for `http://a@b@host/`.
- **July 2019 security updates** (present by 8u222 and 11.0.4, and in JDK 13 GA). The built-in http handler began
  rejecting illegal characters in user-info and host, with the messages "Illegal character found in user-info" and
  "Illegal character found in host", but only when a connection is opened.
- **JDK 20** (JDK-8293590, CSR JDK-8294592, release note JDK-8295750). Those checks moved into the `URL`
  constructors, with stricter masks. `-Djdk.net.url.delayParsing[=true]` restores the old timing and masks.
- **Also JDK 20** (JDK-8294241). All public `URL` constructors were deprecated in favour of `URI.toURL()` and the new
  `URL.of(URI, URLStreamHandler)`.

So on JDK 8–19 these inputs were never valid HTTP URLs. Construction succeeded, and `openConnection().connect()`
threw the same `MalformedURLException`. On JDK 20 and later, construction throws. The opt-out still exists in JDK 25
and in openjdk/jdk master as fetched on 2026-12-19.

### Cited Findings
**8u121: multiple `@` in the authority.**
- `URLStreamHandler.parseURL` at `jdk8u121-b13` adds:
  ```java
  if (ind != authority.lastIndexOf('@')) {
      // more than one '@' in authority. This is not server based
      userInfo = null; host = null;
  }
  ```
  Source: [URLStreamHandler.java L172-L183 @ jdk8u121-b13](https://github.com/openjdk/jdk8u/blob/jdk8u121-b13/jdk/src/share/classes/java/net/URLStreamHandler.java#L172-L183).
- At `jdk8u112-b15`, the same code split at the first `@` (`userInfo = authority.substring(0, ind); host = authority.substring(ind+1);`) — [URLStreamHandler.java @ jdk8u112-b15](https://github.com/openjdk/jdk8u/blob/jdk8u112-b15/jdk/src/share/classes/java/net/URLStreamHandler.java#L170-L176).
  So before 8u121, `http://a@b@host/` gave userInfo `a` and host `b@host`.
- The 8u121 release notes do not describe the change. Ten of their entries are marked "(not public)" — [8u121 release notes](https://www.oracle.com/java/technologies/javase/8u121-relnotes.html).
- Probe result on 8u514, 11.0.33, 17.0.21, 21.0.13 and 25.0.5: `new URL("http://a@b@host/")` gives
  `host= userInfo=null authority=a@b@host`. `new URI("http://a@b@host/")` gives `host=null userInfo=null`, a
  registry-based authority, on every one of them. Probe code is below.

**July 2019 updates: connect-time character checks.**
- `sun.net.util.IPAddressUtil` with the "Illegal character found in ..." messages is absent at `jdk8u212-b04` and
  present at `jdk8u222-b10`. It is absent at `jdk-11.0.3+7` and present at `jdk-11.0.4+11`. It is present at
  `jdk-13+33` and in `jdk-17+35` — [IPAddressUtil.java @ jdk8u222-b10](https://github.com/openjdk/jdk8u/blob/jdk8u222-b10/jdk/src/share/classes/sun/net/util/IPAddressUtil.java),
  [@ jdk-11.0.4+11](https://github.com/openjdk/jdk11u/blob/jdk-11.0.4%2B11/src/java.base/share/classes/sun/net/util/IPAddressUtil.java),
  [@ jdk-17+35](https://github.com/openjdk/jdk/blob/jdk-17%2B35/src/java.base/share/classes/sun/net/util/IPAddressUtil.java).
  I could not find the bug ID behind this; it looks like a non-public security fix.
- In JDK 17, the 4-arg constructor already calls `IPAddressUtil.checkExternalForm(this)`, but in that mode it only
  rejects non-printable characters and `/`. That is why `URL("http", "a@b", 80, "/x")` constructs fine on 8–17 — [URL.java L476-L488 @ jdk-17+35](https://github.com/openjdk/jdk/blob/jdk-17%2B35/src/java.base/share/classes/java/net/URL.java#L476-L488).
- Probe on JDK 8u514, 11.0.33 and 17.0.21, with `openConnection(Proxy.NO_PROXY).connect()` against `127.0.0.1:9`:
  - `http://a\b@127.0.0.1:9/` → `MalformedURLException: Illegal character found in user-info: '\'`
  - `http://a[b@127.0.0.1:9/` → `MalformedURLException: Illegal character found in user-info: '['`
  - `URL("http","a@127.0.0.1",9,"/")` → `MalformedURLException: Illegal character found in host: '@'`
  - Control `http://ok@127.0.0.1:9/` → `ConnectException: Connection refused`

**JDK 20: early parsing (JDK-8293590) and the `jdk.net.url.delayParsing` opt-out.**
- The bug "Some syntax checks performed by URL.openConnection() could be performed earlier, at URL construction" was
  fixed in 20 — [JDK-8293590](https://bugs.openjdk.org/browse/JDK-8293590).
- The CSR reads: "Throw MalformedURLException earlier, at java.net.URL construction time ... the new behavior will
  only affect built-in protocol URLStreamHandler subclasses ... A new JDK specific system property
  `-Djdk.net.url.delayParsing` or `-Djdk.net.url.delayParsing=true` can be specified ... to revert to the previous
  behavior ... may be removed in a future release" — [CSR JDK-8294592](https://bugs.openjdk.org/browse/JDK-8294592).
- The JDK 20 release note is titled "URL Constructors Called with Malformed Input May Throw MalformedURLException for
  Cases where It Was Not Thrown Previously". It says "This change only affects URL instances that delegate to JDK
  built-in stream handler implementations" and "This new property is provided for backward compatibility and may be
  removed in a future release" — [JDK-8295750](https://bugs.openjdk.org/browse/JDK-8295750).
- Oracle's Quality Outreach heads-up, "JDK 20: java.net.URL parsing fix & behavior change" (2022-11-22), says
  "Starting JDK 20, some of these parsing/validations are now performed early, i.e. within URL constructors" and "We
  suggest testing your codebase against this change" — [inside.java](https://inside.java/2022/11/22/heads-up/).
- Mechanism in JDK 21 source:
  - `IPAddressUtil.MASKS` reads `jdk.net.url.delayParsing`. An empty value or `true` selects delayed mode. In early
    mode the hostname mask adds the "unwise" characters `{}|\^[]`` ` and the excluded delimiters `<>" ` (space).
  - The user-info mask is `L_EXCLUDE & ~L_COLON`, which includes `[`, `\`, `]` and `@` — [IPAddressUtil.java L407-L436, L872-L897, L496-L531 @ jdk-21+35](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/sun/net/util/IPAddressUtil.java#L872-L897).
  - `checkExternalForm` calls `checkUserInfo` only `if (earlyURLParsing)`. `checkHostString` uses the full
    `checkHost` (`L_EXCLUDE | L_HOSTNAME_MASK`, which includes `@`) in early mode — same file, L579-L623.
  - `URLStreamHandler.setURL` adds `if (userInfo != null && isBuiltInHandler && earlyURLParsing)` checks — [URLStreamHandler.java L517-L531 @ jdk-21+35](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/net/URLStreamHandler.java#L517-L531).
  - The property is still read at [jdk-25+36](https://github.com/openjdk/jdk/blob/jdk-25%2B36/src/java.base/share/classes/sun/net/util/IPAddressUtil.java)
    and on master (`DELAY_URL_PARSING_SP = "jdk.net.url.delayParsing"`, fetched 2026-12-19).
- Since JDK 20, the URL javadoc says: "The URL constructors are specified to throw MalformedURLException but the
  actual parsing/validation that is performed is implementation dependent. Some parsing/validation may be delayed ...
  Being able to construct an instance of URL doesn't provide any guarantee about its conformance to the URL syntax
  specification" — [URL.java @ jdk-21+35](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/net/URL.java#L133-L160).
  The sentence is absent from `jdk-17+35`'s URL.java (grep count 0).
- Follow-ups to the test:
  - [JDK-8359364](https://bugs.openjdk.org/browse/JDK-8359364): "java/net/URL/EarlyOrDelayedParsing test fails
    intermittently", fixed in 26 and backported to 25 as JDK-8359464. On macOS a proxy could be picked; the fix
    forces `NO_PROXY`.
  - [JDK-8374369](https://bugs.openjdk.org/browse/JDK-8374369): "java/net/URL/EarlyOrDelayedParsing.java take 37
    minutes to complete", unresolved, fix version "tbd".
  - Neither changes parsing behaviour.

**JDK 20: deprecation of the URL constructors (JDK-8294241).**
- Fixed in 20 — [JDK-8294241](https://bugs.openjdk.org/browse/JDK-8294241).
- The CSR says it "proposes to deprecate all public constructors of java.net.URL ... using URI::toURL should be
  preferred ... a new factory method URL::of(java.net.URI, java.net.URLStreamHandler) is provided" — [CSR JDK-8295949](https://bugs.openjdk.org/browse/JDK-8295949).
- JDK 21's URL.java has six `@Deprecated(since = "20")` constructors and `public static URL of(URI uri, URLStreamHandler handler)` — [URL.java L414-L859 @ jdk-21+35](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/net/URL.java#L414).
- For a Kotlin build with `allWarningsAsErrors` that compiles on JDK 20 or later, calling these constructors raises
  deprecation warnings. This is an inference from the annotation; I did not build it.

**Probe results for construction across JDKs.** Columns: 8u514 / 11.0.33 / 17.0.21 / 21.0.13 / 25.0.5, then 21 and 25
with `-Djdk.net.url.delayParsing`.

| Input | 8, 11, 17 | 21, 25 (default) | 21, 25 + delayParsing |
|---|---|---|---|
| `new URL("http://a\\b@host/")` | OK, userInfo `a\b` | `MalformedURLException: Illegal character found in user-info: '\'` | OK |
| `new URL("http://a[b@host/")` | OK, userInfo `a[b` | `... user-info: '['` | OK |
| `new URL("http","a@b",80,"/x")` | OK, host `a@b` | `MalformedURLException: Illegal character found in host: '@'` | OK |
| `new URL("http","h\\x",80,"/x")` | OK, host `h\x` | `... host: '\'` | OK |
| `new URL("http://ho st/")` | OK, host `ho st` | `... host: ' '` | OK |
| `new URL("http://[::1/")` | `MalformedURLException: Invalid authority field: [::1` | same | same |
| `new URL("http://a\\b@host/").toURI()` | `URISyntaxException: Illegal character in authority at index 7` | `MalformedURLException` (from the constructor) | `URISyntaxException ... at index 8` |
| `new URI("http://a\\b@host/")` | `URISyntaxException ... authority at index 7` | `URISyntaxException ... authority at index 8` | index 8 |
| `new URI("http://a[b@host/")` | `URISyntaxException: Illegal character in user info at index 8` | same | same |

The probe program (compiled with JDK 8 `javac`, run on each JDK with `JAVA_TOOL_OPTIONS` and `_JAVA_OPTIONS`
unset) prints `OK <host/userInfo/authority>` or `ERR <exception class>: <message>` for each of:
```java
new URL("http://a\\b@host/"); new URL("http://a[b@host/"); new URL("http://a@b@host/");
new URL("http", "a@b", 80, "/x"); new URL("http", "h\\x", 80, "/x"); new URL("http://ho st/");
new URL("http://[::1/"); new URL("http://a\\b@host/").toURI();
new URI("http://a\\b@host/"); new URI("http://a@b@host/"); new URI("http://a[b@host/");
```

### Inferences
- The JDK-20 refusal is not a new semantic. On JDK 8u222+/11.0.4+/17, the JDK's own http handler already refused
  these inputs at `connect()` with byte-identical messages. JDK 20 moved the refusal earlier and widened the masks for
  the constructor path. A row that asserts "JDK 8–17 accepts `a\b` as userinfo" is therefore asserting an
  implementation detail the URL javadoc now explicitly disclaims.
- `java.net.URI` is the stable reference across versions. It rejected `\` and `[` in userinfo on every JDK probed.
  The only difference seen was the reported index for the backslash case (7 on JDK ≤ 17, 8 on 21/25). Tests that
  assert full `URISyntaxException` messages would also be JDK-sensitive.
- A version-conditional row would look like this (an inference, matching peers):
  ```kotlin
  val earlyParsing = javaMajor >= 20 && System.getProperty("jdk.net.url.delayParsing").let { it == null || (it.isNotEmpty() && !it.toBoolean()) }
  if (earlyParsing) assertFailsWith<MalformedURLException> { ... } else { /* JDK 8–19 expectation */ }
  ```
  The property logic mirrors `IPAddressUtil.MASKS`: an empty value or `true` means delayed.

### Gaps
- I could not identify the public JDK bug IDs behind the 8u121 multiple-`@` change and the July 2019 connect-time
  checks. They are not in the public tracker or the 8u121 release notes, and the GitHub commits API was not reachable
  from this environment. The versions are pinned only by source tags.
- Oracle's JDK 20 release-notes page returned HTTP 403. The release-note text was taken from its JBS issue,
  JDK-8295750.
- JDK 18, 19, 22–24, 26 and 27 were not probed. Their classification is inferred from source and from the 20 fix
  version.
- I did not identify which JDK change moved the `URISyntaxException` index from 7 to 8.
- Older 8u builds before 8u222 would accept these inputs even at connect. The probe used only current update
  releases.

## Q4. What peer practice implies for the two options (accept "refused" as passing now, or defer)

### Takeaway
No peer uses an unconditional accept-either rule for a JDK-dependent outcome. The weight of peer practice favours a
third shape: a version-conditional expectation added before or with the change that first runs the suite on newer
JDKs. Deferring is viable only if it lands with that change. Peers that deferred left `assumeTrue`-skip TODOs.

### Cited Findings
- Version-pinned exact expectations:
  - AWS `floatSdkNumber_lt_jdk19` / `_gt_jdk19` — [SdkNumberTest.java L102-L118](https://github.com/aws/aws-sdk-java-v2/blob/e3d45e5a20599f909e95268c6ccbe53852ffa789/core/sdk-core/src/test/java/software/amazon/awssdk/core/SdkNumberTest.java#L102-L118).
  - google-http's `compareTo("16") >= 0 ? ... : ...` — [GZipEncodingTest.java L50-L56](https://github.com/googleapis/google-http-java-client/blob/c7b770de82a01c406f93ef5be57e1dc525457ac6/google-http-client/src/test/java/com/google/api/client/http/GZipEncodingTest.java#L50-L56).
  - OpenJDK's `if (EARLY_PARSING || test.early(c)) assertThrows(MalformedURLException...) else ... assertThrows(IOException...)` — [EarlyOrDelayedParsing.java L414-L440](https://github.com/openjdk/jdk/blob/jdk-25%2B36/test/jdk/java/net/URL/EarlyOrDelayedParsing.java#L414-L440).
- Accepting the new outcome only on the JDKs that produce it: Netty's
  `catch (UnsupportedOperationException e) { assertTrue(PlatformDependent.javaVersion() >= 15); }` — [SSLEngineTest.java L1166-L1172](https://github.com/netty/netty/blob/12b80b9df0c8d75486d7d64df0e41616e56b7946/handler/src/test/java/io/netty/handler/ssl/SSLEngineTest.java#L1166-L1172).
- Two-sided expected failure: OkHttp's `expectFailureFromJdkVersion`, plus `failIfExpected` — [PlatformRule.kt L133-L143](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp-testing-support/src/main/kotlin/okhttp3/testing/PlatformRule.kt#L133-L143).
- Deferral as a skip with a TODO: google-http's `assumeTrue(System.getProperty("java.version").compareTo("17") < 0)` — [ApacheHttpTransportTest.java L230-L233](https://github.com/googleapis/google-http-java-client/blob/c7b770de82a01c406f93ef5be57e1dc525457ac6/google-http-client-apache-v2/src/test/java/com/google/api/client/http/apache/v2/ApacheHttpTransportTest.java#L230-L233).
- Avoiding `java.net.URL` parsing of raw input:
  - OkHttp's `HttpUrl` — [HttpUrl.kt L210](https://github.com/square/okhttp/blob/19297429430b2e9e323e1c841ee17eada76a6190/okhttp/src/commonJvmAndroid/kotlin/okhttp3/HttpUrl.kt#L210).
  - Azure's planned URI migration — [ImplUtils.java L365-L378](https://github.com/Azure/azure-sdk-for-java/blob/9db17d532b2386ffb5809a8805509a699db9e583/sdk/core/azure-core/src/main/java/com/azure/core/implementation/ImplUtils.java#L365-L378).

### Inferences
- **"Accept refused as passing now"** is safe and peer-aligned only if "refused" is accepted when the JDK is 20 or
  later with early parsing on, and is a failure otherwise. In an unconditional form it has no peer precedent, and it
  weakens the JDK 8 rows today.
- **"Defer"** costs nothing while CI is JDK-8-only. But the rows fail deterministically on the first JDK 20+ run
  (proven by the probe table), so the fix cannot be deferred past the change that adds a newer test JVM.
- **Running the newer-JDK leg with `-Djdk.net.url.delayParsing=true`** would make the rows pass unchanged. No peer
  does this. OpenJDK says the property "may be removed in a future release". It would also test a configuration
  consumers on JDK 20+ do not run by default.
- If the code under test builds `java.net.URL`s from user input, the peer-preferred long-term fix is in the code:
  validate or canonicalise first, or go through `URI` and `URI.toURL()`. Changing only the test expectations is not
  that fix. This note does not evaluate java-sdk's code.

### Gaps
- No peer in scope had a test of exactly this class (malformed userinfo or host passed to `java.net.URL`), so the
  recommendation extrapolates from peers' handling of other JDK-dependent outcomes.
