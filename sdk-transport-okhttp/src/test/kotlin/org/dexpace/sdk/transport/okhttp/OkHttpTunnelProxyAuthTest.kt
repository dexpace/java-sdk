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
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.util.ProxyOptions
import org.dexpace.sdk.io.OkioIoProvider
import java.net.InetSocketAddress
import java.net.Proxy
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class OkHttpTunnelProxyAuthTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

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

    @Test
    fun `BYO proxyAuthenticator does not answer origin 407 inside HTTPS tunnel`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            // CONNECT succeeds and establishes TLS tunnel; inside the tunnel, the origin answers
            // 407 Proxy Authentication Required. A leaked proxyAuthenticator would replay with
            // Proxy-Authorization and receive the 200 below.
            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(
                MockResponse.Builder()
                    .code(407)
                    .addHeader("Proxy-Authenticate", "Basic realm=\"origin\"")
                    .body("origin-407")
                    .build(),
            )
            proxy.enqueue(MockResponse.Builder().code(200).body("leaked").build())

            val authCallMethods = mutableListOf<String>()
            val byo =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .proxyAuthenticator(
                        Authenticator { _, response ->
                            authCallMethods += response.request.method
                            response.request.newBuilder()
                                .header("Proxy-Authorization", Credentials.basic("proxy-user", "proxy-password"))
                                .build()
                        },
                    )
                    .build()

            try {
                OkHttpTransport.create(byo).use { transport ->
                    val req = Request.builder().method(Method.GET).url("https://localhost:4443/secret").build()
                    transport.execute(req).use { response ->
                        assertEquals(407, response.status.code, "origin 407 inside tunnel must be returned unanswered")
                    }
                }
                assertFalse(
                    byo.dispatcher.executorService.isShutdown,
                    "closing a transport wrapping a derived BYO client must not shut down the caller's client",
                )
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals(
                listOf("CONNECT"),
                authCallMethods,
                "BYO proxyAuthenticator must only be invoked for CONNECT, got: $authCallMethods",
            )
            assertEquals(2, proxy.requestCount, "expected only CONNECT and one in-tunnel GET")
            val connectReq = proxy.takeRequest()
            assertEquals("CONNECT", connectReq.method)
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(
                originReq.headers["Proxy-Authorization"],
                "origin inside tunnel must not receive Proxy-Authorization",
            )
        }
    }

    @Test
    fun `BYO proxyAuthenticator does not answer origin 407 to in-tunnel CONNECT request`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(
                MockResponse.Builder()
                    .code(407)
                    .addHeader("Proxy-Authenticate", "Basic realm=\"origin\"")
                    .body("origin-407")
                    .build(),
            )
            proxy.enqueue(MockResponse.Builder().code(200).body("leaked").build())

            val authCallHandshakes = mutableListOf<Boolean>()
            val byo =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .proxyAuthenticator(
                        Authenticator { _, response ->
                            authCallHandshakes += (response.handshake != null)
                            response.request.newBuilder()
                                .header("Proxy-Authorization", Credentials.basic("proxy-user", "proxy-password"))
                                .build()
                        },
                    )
                    .build()

            try {
                OkHttpTransport.create(byo).use { transport ->
                    val req = Request.builder().method(Method.CONNECT).url("https://localhost:4443/secret").build()
                    transport.execute(req).use { response ->
                        assertEquals(
                            407,
                            response.status.code,
                            "origin 407 to in-tunnel CONNECT must be returned unanswered",
                        )
                    }
                }
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals(
                listOf(false),
                authCallHandshakes,
                "proxyAuthenticator must only run on the pre-TLS proxy CONNECT handshake",
            )
            assertEquals(2, proxy.requestCount, "expected only proxy CONNECT and one in-tunnel CONNECT")
            val tunnelConnect = proxy.takeRequest()
            assertEquals("CONNECT", tunnelConnect.method)
            val originConnect = proxy.takeRequest()
            assertEquals("CONNECT", originConnect.method)
            assertNull(
                originConnect.headers["Proxy-Authorization"],
                "origin inside tunnel must not receive Proxy-Authorization even on a CONNECT request",
            )
        }
    }

    @Test
    fun `BYO proxyAuthenticator does not answer origin 407 to CONNECT inside an h2c tunnel`() {
        MockWebServer().use { proxy ->
            proxy.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
            proxy.start()

            // A cleartext HTTP/2 (prior knowledge) connection is tunnelled through the proxy too, but
            // carries no TLS handshake: only its protocol tells the origin's answer to an in-tunnel
            // CONNECT from the proxy's answer to the tunnel's own CONNECT.
            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(
                MockResponse.Builder()
                    .code(407)
                    .addHeader("Proxy-Authenticate", "Basic realm=\"origin\"")
                    .body("origin-407")
                    .build(),
            )
            proxy.enqueue(MockResponse.Builder().code(200).body("leaked").build())

            val authCalls = mutableListOf<Pair<String, Protocol>>()
            val byo =
                OkHttpClient.Builder()
                    .protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE))
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .proxyAuthenticator(
                        Authenticator { _, response ->
                            authCalls += response.request.method to response.protocol
                            response.request.newBuilder()
                                .header("Proxy-Authorization", Credentials.basic("proxy-user", "proxy-password"))
                                .build()
                        },
                    )
                    .build()

            try {
                OkHttpTransport.create(byo).use { transport ->
                    val req = Request.builder().method(Method.CONNECT).url("http://localhost:4443/secret").build()
                    transport.execute(req).use { response ->
                        assertEquals(407, response.status.code, "origin 407 inside an h2c tunnel must be returned")
                    }
                }
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals(
                listOf("CONNECT" to Protocol.HTTP_1_1),
                authCalls,
                "proxyAuthenticator must only run on the proxy's HTTP/1.1 CONNECT exchange",
            )
            assertEquals(2, proxy.requestCount, "expected only the proxy CONNECT and one in-tunnel CONNECT")
            assertEquals("CONNECT", proxy.takeRequest().method)
            val originConnect = proxy.takeRequest()
            assertEquals("CONNECT", originConnect.method)
            assertNull(
                originConnect.headers["Proxy-Authorization"],
                "origin inside an h2c tunnel must not receive Proxy-Authorization",
            )
        }
    }

    @Test
    fun `BYO proxyAuthenticator still answers CONNECT 407 from the proxy`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(
                MockResponse.Builder()
                    .code(407)
                    .addHeader("Proxy-Authenticate", "Basic realm=\"proxy\"")
                    .inTunnel()
                    .build(),
            )
            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val byo =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .proxyAuthenticator(
                        Authenticator { _, response ->
                            // Skip OkHttp's synthetic preemptive challenge so the proxy's real
                            // 407 on CONNECT is exercised on the wire.
                            if (response.message == "Preemptive Authenticate") {
                                null
                            } else if (response.request.header("Proxy-Authorization") != null) {
                                null
                            } else {
                                response.request.newBuilder()
                                    .header("Proxy-Authorization", Credentials.basic("proxy-user", "proxy-password"))
                                    .build()
                            }
                        },
                    )
                    .build()

            try {
                OkHttpTransport.create(byo).use { transport ->
                    val req = Request.builder().method(Method.GET).url("https://localhost:4443/ok").build()
                    transport.execute(req).use { response ->
                        assertEquals(200, response.status.code)
                        assertEquals("ok", response.body?.source()?.readUtf8())
                    }
                }
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            val connect1 = proxy.takeRequest()
            assertEquals("CONNECT", connect1.method)
            assertNull(connect1.headers["Proxy-Authorization"])
            val connect2 = proxy.takeRequest()
            assertEquals("CONNECT", connect2.method)
            assertEquals(Credentials.basic("proxy-user", "proxy-password"), connect2.headers["Proxy-Authorization"])
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(originReq.headers["Proxy-Authorization"])
        }
    }

    @Test
    fun `BYO transports created from one client reuse each other's pooled connections`() {
        MockWebServer().use { proxy ->
            proxy.start()
            proxy.enqueue(MockResponse.Builder().code(200).body("first").build())
            proxy.enqueue(MockResponse.Builder().code(200).body("second").build())

            val byo =
                OkHttpClient.Builder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .proxyAuthenticator(Authenticator { _, _ -> null })
                    .build()

            try {
                val req = Request.builder().method(Method.GET).url("http://origin.invalid/data").build()
                val bodies =
                    List(2) {
                        OkHttpTransport.create(byo).use { transport ->
                            transport.execute(req).use { response -> response.body?.source()?.readUtf8() }
                        }
                    }
                assertEquals(listOf("first", "second"), bodies)
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals(2, proxy.requestCount, "expected one request per transport")
            val connectionIndexes = List(2) { proxy.takeRequest().connectionIndex }
            assertEquals(
                listOf(0, 0),
                connectionIndexes,
                "the second transport must reuse the first transport's pooled connection",
            )
        }
    }

    @Test
    fun `BYO transport without a proxyAuthenticator shares pooled connections with its client`() {
        MockWebServer().use { server ->
            server.start()
            repeat(3) { server.enqueue(MockResponse.Builder().code(200).body("body-$it").build()) }

            // The transport always derives a client (it adds a network interceptor), but with
            // Authenticator.NONE the derived client's address equals the caller's.
            val byo = OkHttpClient.Builder().build()
            try {
                byo.newCall(okhttp3.Request.Builder().url(server.url("/direct")).build()).execute().use {
                    assertEquals("body-0", it.body.string())
                }
                val req = Request.builder().method(Method.GET).url(server.url("/transport").toUrl()).build()
                val bodies =
                    List(2) {
                        OkHttpTransport.create(byo).use { transport ->
                            transport.execute(req).use { response -> response.body?.source()?.readUtf8() }
                        }
                    }
                assertEquals(listOf("body-1", "body-2"), bodies)
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals(3, server.requestCount, "expected one direct request and one per transport")
            val connectionIndexes = List(3) { server.takeRequest().connectionIndex }
            assertEquals(
                listOf(0, 0, 0),
                connectionIndexes,
                "both transports must reuse the connection the caller's own call pooled",
            )
        }
    }

    @Test
    fun `BYO transport with a proxyAuthenticator does not share its client's own pooled connections`() {
        MockWebServer().use { proxy ->
            proxy.start()
            repeat(2) { proxy.enqueue(MockResponse.Builder().code(200).body("body-$it").build()) }

            // A limitation create()'s KDoc states: the derived client gates the authenticator, and
            // OkHttp's pool key compares it, so the caller's own calls pool under another address.
            val byo =
                OkHttpClient.Builder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .proxyAuthenticator(Authenticator { _, _ -> null })
                    .build()
            try {
                byo.newCall(okhttp3.Request.Builder().url("http://origin.invalid/direct").build()).execute().use {
                    assertEquals("body-0", it.body.string())
                }
                OkHttpTransport.create(byo).use { transport ->
                    val req = Request.builder().method(Method.GET).url("http://origin.invalid/transport").build()
                    transport.execute(req).use { response ->
                        assertEquals("body-1", response.body?.source()?.readUtf8())
                    }
                }
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals(2, proxy.requestCount, "expected one direct request and one through the transport")
            assertEquals(
                listOf(0, 1),
                List(2) { proxy.takeRequest().connectionIndex },
                "the transport's call opens its own connection; update create()'s KDoc if this changes",
            )
        }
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

            val proxyOptions =
                ProxyOptions(
                    type = ProxyOptions.Type.HTTP,
                    address = InetSocketAddress(proxy.hostName, proxy.port),
                    username = "proxy-user",
                    password = "proxy-password",
                )
            OkHttpTransport.builder().proxy(proxyOptions).build().use { transport ->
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
                Credentials.basic("proxy-user", "proxy-password"),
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

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(
                MockResponse.Builder()
                    .code(407)
                    .addHeader("Proxy-Authenticate", "Basic realm=\"origin\"")
                    .body("origin-407")
                    .build(),
            )
            proxy.enqueue(MockResponse.Builder().code(200).body("leaked").build())

            val proxyOptions =
                ProxyOptions(
                    type = ProxyOptions.Type.HTTP,
                    address = InetSocketAddress(proxy.hostName, proxy.port),
                    username = "proxy-user",
                    password = "proxy-password",
                )
            val baseBuilder =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            OkHttpTransport.builder().proxy(proxyOptions).buildWith(baseBuilder).use { transport ->
                val req = Request.builder().method(Method.GET).url("https://localhost:4443/secret").build()
                transport.execute(req).use { response ->
                    assertEquals(407, response.status.code, "origin 407 inside tunnel must be returned unanswered")
                }
            }

            assertEquals(2, proxy.requestCount, "expected only CONNECT and one in-tunnel GET")
            val connectReq = proxy.takeRequest()
            assertEquals("CONNECT", connectReq.method)
            assertEquals(
                Credentials.basic("proxy-user", "proxy-password"),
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
}
