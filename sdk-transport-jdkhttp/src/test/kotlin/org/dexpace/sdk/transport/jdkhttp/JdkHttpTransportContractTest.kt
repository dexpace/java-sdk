/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import org.dexpace.sdk.plugin.testing.HttpTransportContract
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.net.Authenticator
import java.net.CookieHandler
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.ProxySelector
import java.net.URL
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters

/**
 * Runs [HttpTransportContract] against [JdkHttpTransport] on JDK 11 (`test`) and JDK 21
 * (`testOnJdk21`), plus JDK-specific TRANSPORT-21, SD-31 (#563), and M18 authenticator pins (§10.3).
 *
 * Disposition of retired test removed in S5 Commit 4:
 * - `JdkHttpTransportTest.jdkFollowedRedirectReplaysOrRefusesTheBody` → deleted because
 *   `JdkHttpTransport.Builder.followRedirects(Boolean)` was removed and BYO redirecting clients
 *   are now rejected by [JdkHttpTransport.create] under SD-31 (`byoClientWithRedirectsIsRejected`
 *   below); `BodyPublishers` replay/one-shot refusal remains covered by the 407 proxy-auth tests
 *   in `JdkHttpTransportTest`.
 */
class JdkHttpTransportContractTest : HttpTransportContract() {
    @BeforeEach
    fun installIoProvider() {
        Io.installProvider(OkioIoProvider)
    }

    override val supportsNonBlockingAsync: Boolean = true

    override val rejectsNonUriUrls: Boolean = true

    override val supportsNativeAbortBeforeHeaders: Boolean = Runtime.version().feature() >= 16

    override fun managedTransport(readTimeout: Duration?): HttpTransport = JdkHttpTransport.builder().build()

    override fun byoTransport(): HttpTransport =
        JdkHttpTransport.create(
            HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(),
        )

    override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport =
        JdkHttpTransport.builder().proxy(proxy).build()

    override fun deliveriesOnDroppedConnection(method: Method): Int = if (method == Method.GET) 2 else 1

    override fun expectedRejectedProbeUrls(port: Int): Set<String> =
        setOf(
            "ftp://example.invalid/",
            "http://my_host.invalid:$port/",
            "http://ex%61mple.invalid:$port/",
            "http://bücher.invalid:$port/",
            "http://localhost:65536/",
        )

    /**
     * `CONNECT` is refused by `execute` on the calling thread and returned as an already-failed
     * stage by `executeAsync` (TRANSPORT-21, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun connectRequestRejectedInSyncAndAsyncModes() {
        val req = Request.builder().method(Method.CONNECT).url(server.url("/connect").toUrl()).build()
        managedTransport().use { transport ->
            val syncFailure = catchFailure { transport.execute(req, Call.NONE).close() }
            assertInstanceOf(IllegalArgumentException::class.java, syncFailure)

            val stage = requireNotNull(transport.executeAsync(req, Call.NONE))
            val asyncFailure =
                catchFailure {
                    try {
                        stage.toCompletableFuture().get(5, TimeUnit.SECONDS).close()
                    } catch (e: ExecutionException) {
                        throw e.cause ?: e
                    }
                }
            assertInstanceOf(IllegalArgumentException::class.java, asyncFailure)
        }
    }

    /**
     * A native [HttpClient] whose `sendAsync` throws synchronously causes `execute` to throw on the
     * caller's thread and `executeAsync` to return an already-failed stage without throwing
     * (TRANSPORT-21, #134, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun throwingSendAsyncSurfacesSynchronouslyOnExecuteAndThroughStageOnExecuteAsync() {
        val boom = IllegalStateException("sendAsync refused synchronously")
        val throwingClient = ThrowingSendAsyncHttpClient(boom)
        val req = getRequest("/throw-send-async")
        JdkHttpTransport.create(throwingClient).use { transport ->
            val syncFailure = catchFailure { transport.execute(req, Call.NONE).close() }
            assertEquals(boom, syncFailure)

            val stage = requireNotNull(transport.executeAsync(req, Call.NONE))
            val asyncFailure =
                catchFailure {
                    try {
                        stage.toCompletableFuture().get(5, TimeUnit.SECONDS).close()
                    } catch (e: ExecutionException) {
                        throw e.cause ?: e
                    }
                }
            assertEquals(boom, asyncFailure)
        }
    }

    /**
     * Pins M18 across JDK 11 (`test`) and JDK 21 (`testOnJdk21`):
     * - a BYO client whose `Authenticator` answers every request re-sends with Basic auth and gets 200;
     * - a BYO client whose `Authenticator` answers only `PROXY` fails a Basic 401 with [NetworkException];
     * - a managed transport with proxy credentials and the server as a non-proxy host also fails a
     *   Basic 401 with [NetworkException];
     * - on JDK 17+, a client with any authenticator drops the request's own `Authorization` header
     *   (on JDK 11 it sends the caller's header) (SD-31, #562, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun jdkAuthenticatorBehaviourMatchesM18Pins() {
        val isJdk17OrNewer = Runtime.version().feature() >= 17
        val bearer = "Bearer caller-token"

        // 1. BYO answering every challenge (SERVER + PROXY)
        val answerAll =
            HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .authenticator(
                    object : Authenticator() {
                        override fun getPasswordAuthentication(): PasswordAuthentication =
                            PasswordAuthentication("u", "p".toCharArray())
                    },
                )
                .build()
        JdkHttpTransport.create(answerAll).use { transport ->
            // 1a. Caller Authorization on a fresh client (before any Basic cache entry): dropped on
            // JDK 17+, kept on JDK 11.
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            val withAuthReq =
                Request.builder()
                    .method(Method.GET)
                    .url(server.url("/m18-all-bearer").toUrl())
                    .addHeader("Authorization", bearer)
                    .build()
            transport.execute(withAuthReq, Call.NONE).close()
            val bearerRecorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            if (isJdk17OrNewer) {
                assertNull(
                    bearerRecorded.headers["Authorization"],
                    "JDK 17+ drops caller Authorization when authenticator is set",
                )
            } else {
                assertEquals(bearer, bearerRecorded.headers["Authorization"], "JDK 11 sends caller Authorization")
            }

            // 1b. No caller Authorization: authenticator answers 401 and re-sends with Basic on every JDK.
            server.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"r\"").build())
            server.enqueue(MockResponse.Builder().code(200).body("authed").build())
            val noAuthReq = Request.builder().method(Method.GET).url(server.url("/m18-all-basic").toUrl()).build()
            transport.execute(noAuthReq, Call.NONE).use { resp ->
                assertEquals(200, resp.status.code)
                assertEquals("authed", resp.body?.string())
            }
            val firstNoAuth = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val secondNoAuth = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertNull(firstNoAuth.headers["Authorization"])
            assertTrue(
                secondNoAuth.headers["Authorization"].orEmpty().startsWith("Basic "),
                "re-sent request must carry Basic credentials, got ${secondNoAuth.headers["Authorization"]}",
            )
        }

        // 2. BYO answering only PROXY
        server.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"r\"").build())
        val proxyOnly =
            HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .authenticator(
                    object : Authenticator() {
                        override fun getPasswordAuthentication(): PasswordAuthentication? =
                            if (requestorType == RequestorType.PROXY) {
                                PasswordAuthentication("pu", "pp".toCharArray())
                            } else {
                                null
                            }
                    },
                )
                .build()
        JdkHttpTransport.create(proxyOnly).use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(server.url("/m18-proxy-only").toUrl())
                    .addHeader("Authorization", bearer)
                    .build()
            val failure = catchFailure { transport.execute(req, Call.NONE).close() }
            assertInstanceOf(NetworkException::class.java, failure)
        }
        val firstProxyOnly = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        if (isJdk17OrNewer) {
            assertNull(firstProxyOnly.headers["Authorization"])
        } else {
            assertEquals(bearer, firstProxyOnly.headers["Authorization"])
        }

        // 3. Managed transport with proxy credentials and server bypassed
        server.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"r\"").build())
        val proxyOpts =
            ProxyOptions.builder()
                .type(ProxyOptions.Type.HTTP)
                .address(InetSocketAddress.createUnresolved("unused-proxy.invalid", 8080))
                .username("pu")
                .password("pp")
                .nonProxyHosts(listOf(server.hostName))
                .build()
        managedTransportWithProxy(proxyOpts).use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(server.url("/m18-managed").toUrl())
                    .addHeader("Authorization", bearer)
                    .build()
            val failure = catchFailure { transport.execute(req, Call.NONE).close() }
            assertInstanceOf(NetworkException::class.java, failure)
        }
        val firstManaged = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        if (isJdk17OrNewer) {
            assertNull(firstManaged.headers["Authorization"])
        } else {
            assertEquals(bearer, firstManaged.headers["Authorization"])
        }
    }

    /**
     * [JdkHttpTransport.create] rejects any BYO [HttpClient] whose redirect policy is not
     * [HttpClient.Redirect.NEVER] (TRANSPORT-35, SD-31, §10.3).
     */
    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    fun byoClientWithRedirectsIsRejected() {
        for (policy in listOf(HttpClient.Redirect.NORMAL, HttpClient.Redirect.ALWAYS)) {
            val redirecting = HttpClient.newBuilder().followRedirects(policy).build()
            val failure = catchFailure { JdkHttpTransport.create(redirecting) }
            assertInstanceOf(
                IllegalArgumentException::class.java,
                failure,
                "BYO HttpClient with Redirect.$policy must be rejected with IAE, got $failure",
            )
        }
    }

    /**
     * An unanswered `CONNECT` 407 from an HTTPS-tunnelling proxy returns `407` with an empty body
     * and its `Proxy-Authenticate` header intact instead of throwing `NullPointerException`
     * (#563, SD-31, M18, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun unansweredConnect407ReturnsEmptyBodyResponse() {
        MockWebServer().use { proxy ->
            proxy.start()
            val proxyAddr = InetSocketAddress(proxy.hostName, proxy.port)
            val transports =
                listOf(
                    "managed without credentials" to {
                        managedTransportWithProxy(
                            ProxyOptions.builder()
                                .type(ProxyOptions.Type.HTTP)
                                .address(proxyAddr)
                                .build(),
                        )
                    },
                    "managed with credentials under default disabled Basic tunneling" to {
                        managedTransportWithProxy(
                            ProxyOptions.builder()
                                .type(ProxyOptions.Type.HTTP)
                                .address(proxyAddr)
                                .username("proxy-user")
                                .password("proxy-pass")
                                .build(),
                        )
                    },
                    "BYO without authenticator" to {
                        JdkHttpTransport.create(
                            HttpClient.newBuilder()
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .proxy(ProxySelector.of(proxyAddr))
                                .build(),
                        )
                    },
                )
            for ((label, factory) in transports) {
                proxy.enqueue(
                    MockResponse.Builder()
                        .code(407)
                        .addHeader("Proxy-Authenticate", "Basic realm=\"proxy\"")
                        .build(),
                )
                factory().use { transport ->
                    val req = Request.builder().method(Method.GET).url(URL("https://origin.invalid/secret")).build()
                    transport.execute(req, Call.NONE).use { resp ->
                        assertEquals(407, resp.status.code, label)
                        assertEquals("", resp.body?.string(), "$label: body must be empty, not NPE")
                        assertEquals("Basic realm=\"proxy\"", resp.headers.get("Proxy-Authenticate"), label)
                    }
                }
            }
        }
    }

    private class ThrowingSendAsyncHttpClient(
        private val failure: RuntimeException,
    ) : HttpClient() {
        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()

        override fun connectTimeout(): Optional<Duration> = Optional.empty()

        override fun followRedirects(): Redirect = Redirect.NEVER

        override fun proxy(): Optional<ProxySelector> = Optional.empty()

        override fun sslContext(): SSLContext = SSLContext.getDefault()

        override fun sslParameters(): SSLParameters = SSLParameters()

        override fun authenticator(): Optional<Authenticator> = Optional.empty()

        override fun version(): Version = Version.HTTP_1_1

        override fun executor(): Optional<Executor> = Optional.empty()

        override fun <T : Any?> send(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): HttpResponse<T> = throw failure

        override fun <T : Any?> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> = throw failure

        override fun <T : Any?> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>?,
        ): CompletableFuture<HttpResponse<T>> = throw failure
    }
}
