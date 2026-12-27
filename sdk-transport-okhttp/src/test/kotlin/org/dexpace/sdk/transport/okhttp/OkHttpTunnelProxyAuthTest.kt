/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.net.InetSocketAddress
import java.net.Proxy
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * Proxy authentication through a `mockwebserver3` server acting as the proxy, and as the origin
 * behind it once a `CONNECT` is answered `inTunnel()`. The SDK-managed client's authenticator
 * answers only the proxy's own challenge; [OkHttpTransport.create] derives a client sharing the
 * caller's connection pool and `proxyAuthenticator`, with the headers a request carries reaching
 * OkHttp unchanged, as `OkHttpTransport.create` documents.
 */
class OkHttpTunnelProxyAuthTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    private val proxyCredential: String = Credentials.basic("proxy-user", "proxy-password")

    private fun localhostCerts(): Pair<HandshakeCertificates, HandshakeCertificates> {
        val held =
            HeldCertificate.Builder()
                .addSubjectAlternativeName("localhost")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(held).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()
        return serverCerts to clientCerts
    }

    private fun proxyOptions(
        proxy: MockWebServer,
        withCredentials: Boolean = true,
    ): ProxyOptions =
        ProxyOptions.builder()
            .type(ProxyOptions.Type.HTTP)
            .address(InetSocketAddress(proxy.hostName, proxy.port))
            .username(if (withCredentials) "proxy-user" else null)
            .password(if (withCredentials) "proxy-password" else null)
            .build()

    private fun httpProxy(proxy: MockWebServer): Proxy =
        Proxy(
            Proxy.Type.HTTP,
            InetSocketAddress(proxy.hostName, proxy.port),
        )

    /** Queues a tunnel, then the origin's 407 inside it, then the 200 a re-sent request would get. */
    private fun enqueueOrigin407InTunnel(proxy: MockWebServer) {
        proxy.enqueue(MockResponse.Builder().inTunnel().build())
        proxy.enqueue(
            MockResponse.Builder()
                .code(407)
                .addHeader("Proxy-Authenticate", "Basic realm=\"origin\"")
                .body("origin-407")
                .build(),
        )
        proxy.enqueue(MockResponse.Builder().code(200).body("leaked").build())
    }

    @Test
    fun `managed proxyAuthenticator still answers plain HTTP proxy 407`() {
        MockWebServer().use { proxy ->
            proxy.start()
            proxy.enqueue(
                MockResponse.Builder()
                    .code(407)
                    .addHeader("Proxy-Authenticate", "Basic realm=\"plain-proxy\"")
                    .build(),
            )
            proxy.enqueue(MockResponse.Builder().code(200).body("plain-ok").build())

            OkHttpTransport.builder().proxy(proxyOptions(proxy)).build().use { transport ->
                val req = Request.builder().method(Method.GET).url("http://origin.invalid/data").build()
                transport.execute(req).use { response ->
                    assertEquals(200, response.status.code)
                    assertEquals("plain-ok", response.body?.source()?.readUtf8())
                }
            }

            val first = proxy.takeRequest()
            assertNull(first.headers["Proxy-Authorization"])
            val second = proxy.takeRequest()
            assertEquals(
                proxyCredential,
                second.headers["Proxy-Authorization"],
                "plain HTTP proxy 407 must be answered with proxy credentials",
            )
        }
    }

    @Test
    fun `managed proxyAuthenticator does not answer origin 407 inside HTTPS tunnel`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()
            enqueueOrigin407InTunnel(proxy)

            val baseBuilder =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            OkHttpTransport.builder().proxy(proxyOptions(proxy)).buildWith(baseBuilder).use { transport ->
                val req = Request.builder().method(Method.GET).url("https://localhost:4443/secret").build()
                transport.execute(req).use { response ->
                    assertEquals(407, response.status.code, "origin 407 inside tunnel must be returned unanswered")
                }
            }

            assertEquals(2, proxy.requestCount, "expected only CONNECT and one in-tunnel GET")
            val connectReq = proxy.takeRequest()
            assertEquals("CONNECT", connectReq.method)
            assertEquals(
                proxyCredential,
                connectReq.headers["Proxy-Authorization"],
                "managed proxyAuthenticator must still authenticate the CONNECT tunnel",
            )
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(
                originReq.headers["Proxy-Authorization"],
                "origin inside tunnel must not receive managed proxy credentials",
            )
        }
    }

    @Test
    fun `managed proxyAuthenticator does not answer origin 407 to in-tunnel CONNECT request`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()
            enqueueOrigin407InTunnel(proxy)

            val baseBuilder =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            OkHttpTransport.builder().proxy(proxyOptions(proxy)).buildWith(baseBuilder).use { transport ->
                // A CONNECT sent through the tunnel, like the tunnel's own, but answered by the
                // origin over TLS.
                val req = Request.builder().method(Method.CONNECT).url("https://localhost:4443/secret").build()
                transport.execute(req).use { response ->
                    assertEquals(407, response.status.code, "origin 407 to in-tunnel CONNECT must be returned")
                }
            }

            assertEquals(2, proxy.requestCount, "expected only the proxy CONNECT and one in-tunnel CONNECT")
            val tunnelConnect = proxy.takeRequest()
            assertEquals("CONNECT", tunnelConnect.method)
            assertEquals(proxyCredential, tunnelConnect.headers["Proxy-Authorization"])
            val originConnect = proxy.takeRequest()
            assertEquals("CONNECT", originConnect.method)
            assertNull(
                originConnect.headers["Proxy-Authorization"],
                "origin inside tunnel must not receive Proxy-Authorization even on a CONNECT request",
            )
        }
    }

    @Test
    fun `managed proxyAuthenticator does not answer origin 407 to CONNECT inside an h2c tunnel`() {
        MockWebServer().use { proxy ->
            proxy.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
            proxy.start()
            // A cleartext HTTP/2 (prior knowledge) connection is tunnelled through the proxy too, but
            // carries no TLS handshake: only its protocol tells the origin's answer to an in-tunnel
            // CONNECT from the proxy's answer to the tunnel's own CONNECT. `Builder` sets no
            // protocols, so only this seam gives the managed client an h2c tunnel.
            enqueueOrigin407InTunnel(proxy)

            val baseBuilder = OkHttpClient.Builder().protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE))
            OkHttpTransport.builder().proxy(proxyOptions(proxy)).buildWith(baseBuilder).use { transport ->
                val req = Request.builder().method(Method.CONNECT).url("http://localhost:4443/secret").build()
                transport.execute(req).use { response ->
                    assertEquals(407, response.status.code, "origin 407 inside an h2c tunnel must be returned")
                }
            }

            assertEquals(2, proxy.requestCount, "expected only the proxy CONNECT and one in-tunnel CONNECT")
            val tunnelConnect = proxy.takeRequest()
            assertEquals("CONNECT", tunnelConnect.method)
            assertEquals(proxyCredential, tunnelConnect.headers["Proxy-Authorization"])
            val originConnect = proxy.takeRequest()
            assertEquals("CONNECT", originConnect.method)
            assertNull(
                originConnect.headers["Proxy-Authorization"],
                "origin inside an h2c tunnel must not receive Proxy-Authorization",
            )
        }
    }

    @Test
    fun `create derives a client that shares the caller's pooled connections and proxyAuthenticator`() {
        MockWebServer().use { proxy ->
            proxy.start()
            proxy.enqueue(MockResponse.Builder().code(200).body("direct").build())
            proxy.enqueue(MockResponse.Builder().code(200).body("transport").build())

            // A proxyAuthenticator other than Authenticator.NONE: OkHttp pools a connection under
            // an address that compares it, so a client derived with any other authenticator
            // would open a connection of its own.
            val byo =
                OkHttpClient.Builder()
                    .proxy(httpProxy(proxy))
                    .proxyAuthenticator(Authenticator { _, _ -> null })
                    .build()

            try {
                val direct =
                    byo.newCall(okhttp3.Request.Builder().url("http://origin.invalid/data").build()).execute().use {
                        it.body.string()
                    }
                val throughTransport =
                    OkHttpTransport.create(byo).use { transport ->
                        val derived = underlyingClient(transport)
                        assertSame(
                            byo.connectionPool,
                            derived.connectionPool,
                            "derived BYO client must share the caller's connection pool",
                        )
                        assertSame(
                            byo.proxyAuthenticator,
                            derived.proxyAuthenticator,
                            "derived BYO client must keep the caller's proxyAuthenticator",
                        )
                        val req = Request.builder().method(Method.GET).url("http://origin.invalid/data").build()
                        transport.execute(req).use { response -> response.body?.source()?.readUtf8() }
                    }
                assertEquals(listOf("direct", "transport"), listOf(direct, throughTransport))
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals(
                listOf(0, 0),
                List(2) { proxy.takeRequest().connectionIndex },
                "the transport's call must reuse the connection the caller's own call pooled",
            )
        }
    }

    @Test
    fun `create hands a caller's proxyAuthenticator the origin's 407 inside a tunnel, as its KDoc says`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()
            enqueueOrigin407InTunnel(proxy)

            // Answers every 407 it is asked about, the hazard create's KDoc names.
            val askedAbout = mutableListOf<String>()
            val byo =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(httpProxy(proxy))
                    .proxyAuthenticator(
                        Authenticator { _, response ->
                            askedAbout += response.request.method
                            response.request.newBuilder().header("Proxy-Authorization", proxyCredential).build()
                        },
                    )
                    .build()

            try {
                OkHttpTransport.create(byo).use { transport ->
                    val req = Request.builder().method(Method.GET).url("https://localhost:4443/secret").build()
                    transport.execute(req).use { response ->
                        assertEquals(200, response.status.code, "the caller's authenticator answered the origin")
                    }
                }
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals(listOf("CONNECT", "GET"), askedAbout, "asked about the CONNECT, then the origin's 407")
            assertEquals("CONNECT", proxy.takeRequest().method)
            assertNull(proxy.takeRequest().headers["Proxy-Authorization"], "the origin's first request")
            assertEquals(
                proxyCredential,
                proxy.takeRequest().headers["Proxy-Authorization"],
                "the re-sent in-tunnel request carries what the caller's authenticator answered",
            )
        }
    }

    @Test
    fun `a caller-set Proxy-Authorization reaches the origin inside a tunnel and not the CONNECT`() {
        val (serverCerts, clientCerts) = localhostCerts()
        val callerHeader = "Bearer caller-token"
        val transports: List<Pair<String, (MockWebServer) -> OkHttpTransport>> =
            listOf(
                "managed" to { proxy ->
                    OkHttpTransport.builder()
                        .proxy(proxyOptions(proxy, withCredentials = false))
                        .buildWith(
                            OkHttpClient.Builder()
                                .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager),
                        )
                },
                "create" to { proxy ->
                    OkHttpTransport.create(
                        OkHttpClient.Builder()
                            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                            .proxy(httpProxy(proxy))
                            .build(),
                    )
                },
            )
        for ((label, transportFor) in transports) {
            MockWebServer().use { proxy ->
                proxy.useHttps(serverCerts.sslSocketFactory())
                proxy.start()
                proxy.enqueue(MockResponse.Builder().inTunnel().build())
                proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

                transportFor(proxy).use { transport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url("https://localhost:4443/data")
                            .setHeader("Proxy-Authorization", callerHeader)
                            .build()
                    transport.execute(req).use { response -> assertEquals(200, response.status.code, label) }
                }

                val connect = proxy.takeRequest()
                assertEquals("CONNECT", connect.method, label)
                assertNull(connect.headers["Proxy-Authorization"], "$label: OkHttp builds the CONNECT from the route")
                assertEquals(
                    callerHeader,
                    proxy.takeRequest().headers["Proxy-Authorization"],
                    "$label: the caller's header is sent to the origin inside the tunnel",
                )
            }
        }
    }

    @Test
    fun `a caller-set Proxy-Authorization reaches direct http, direct https, and plain HTTP proxy routes`() {
        val (serverCerts, clientCerts) = localhostCerts()
        val callerHeader = "Bearer caller-token"
        assertDirectRouteCarriesCallerProxyAuth(callerHeader, useHttps = false, serverCerts, clientCerts)
        assertDirectRouteCarriesCallerProxyAuth(callerHeader, useHttps = true, serverCerts, clientCerts)
        assertPlainProxyRouteCarriesCallerProxyAuth(callerHeader)
    }

    private fun assertDirectRouteCarriesCallerProxyAuth(
        callerHeader: String,
        useHttps: Boolean,
        serverCerts: HandshakeCertificates,
        clientCerts: HandshakeCertificates,
    ) {
        MockWebServer().use { origin ->
            if (useHttps) {
                origin.useHttps(serverCerts.sslSocketFactory())
            }
            origin.start()
            val scheme = if (useHttps) "https" else "http"
            val transports =
                listOf(
                    "managed-$scheme" to {
                        val b = OkHttpClient.Builder()
                        if (useHttps) {
                            b.sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                        }
                        OkHttpTransport.builder().buildWith(b)
                    },
                    "create-$scheme" to {
                        val b = OkHttpClient.Builder()
                        if (useHttps) {
                            b.sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                        }
                        OkHttpTransport.create(b.build())
                    },
                )
            for ((label, factory) in transports) {
                origin.enqueue(MockResponse.Builder().code(200).body("ok").build())
                factory().use { transport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url(origin.url("/direct").toUrl())
                            .setHeader("Proxy-Authorization", callerHeader)
                            .build()
                    transport.execute(req).use { assertEquals(200, it.status.code, label) }
                }
                assertEquals(
                    callerHeader,
                    origin.takeRequest().headers["Proxy-Authorization"],
                    "$label: OkHttp sends caller Proxy-Authorization on direct $scheme requests",
                )
            }
        }
    }

    private fun assertPlainProxyRouteCarriesCallerProxyAuth(callerHeader: String) {
        MockWebServer().use { proxy ->
            proxy.start()
            val transports =
                listOf(
                    "managed-plain-proxy" to {
                        OkHttpTransport.builder().proxy(proxyOptions(proxy, withCredentials = false)).build()
                    },
                    "create-plain-proxy" to {
                        OkHttpTransport.create(OkHttpClient.Builder().proxy(httpProxy(proxy)).build())
                    },
                )
            for ((label, factory) in transports) {
                proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())
                factory().use { transport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url("http://origin.invalid/plain")
                            .setHeader("Proxy-Authorization", callerHeader)
                            .build()
                    transport.execute(req).use { assertEquals(200, it.status.code, label) }
                }
                assertEquals(
                    callerHeader,
                    proxy.takeRequest().headers["Proxy-Authorization"],
                    "$label: OkHttp sends caller Proxy-Authorization to a plain HTTP proxy",
                )
            }
        }
    }
}
