/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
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
import kotlin.test.assertNull

class OkHttpTunnelProxyAuthHeaderTest {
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
    fun `managed client strips caller-set Proxy-Authorization inside HTTPS tunnel`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val proxyOptions =
                ProxyOptions(
                    type = ProxyOptions.Type.HTTP,
                    address = InetSocketAddress(proxy.hostName, proxy.port),
                )
            val baseBuilder =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            OkHttpTransport.builder().proxy(proxyOptions).buildWith(baseBuilder).use { transport ->
                val req =
                    Request.builder()
                        .method(Method.GET)
                        .url("https://localhost:4443/x")
                        .addHeader("Proxy-Authorization", "Bearer secret-proxy-token")
                        .build()
                transport.execute(req).use { response ->
                    assertEquals(200, response.status.code)
                }
            }

            val connectReq = proxy.takeRequest()
            assertEquals("CONNECT", connectReq.method)
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(
                originReq.headers["Proxy-Authorization"],
                "caller-set Proxy-Authorization must not reach origin inside HTTPS tunnel",
            )
        }
    }

    @Test
    fun `BYO client strips caller-set Proxy-Authorization inside HTTPS tunnel`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val byo =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .build()
            try {
                OkHttpTransport.create(byo).use { transport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url("https://localhost:4443/x")
                            .addHeader("Proxy-Authorization", "Bearer secret-proxy-token")
                            .build()
                    transport.execute(req).use { response ->
                        assertEquals(200, response.status.code)
                    }
                }
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            val connectReq = proxy.takeRequest()
            assertEquals("CONNECT", connectReq.method)
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(
                originReq.headers["Proxy-Authorization"],
                "BYO client must strip caller-set Proxy-Authorization inside HTTPS tunnel",
            )
        }
    }

    @Test
    fun `BYO client strips Proxy-Authorization added by caller network interceptor inside HTTPS tunnel`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val byo =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .addNetworkInterceptor(
                        Interceptor { chain ->
                            val stamped =
                                chain.request().newBuilder()
                                    .header("Proxy-Authorization", "Bearer interceptor-secret")
                                    .build()
                            chain.proceed(stamped)
                        },
                    )
                    .build()
            try {
                OkHttpTransport.create(byo).use { transport ->
                    val req = Request.builder().method(Method.GET).url("https://localhost:4443/x").build()
                    transport.execute(req).use { response ->
                        assertEquals(200, response.status.code)
                    }
                }
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            val connectReq = proxy.takeRequest()
            assertEquals("CONNECT", connectReq.method)
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(
                originReq.headers["Proxy-Authorization"],
                "final network interceptor must strip Proxy-Authorization added by caller network interceptors",
            )
        }
    }

    @Test
    fun `plain HTTP proxy route preserves caller-set Proxy-Authorization`() {
        MockWebServer().use { proxy ->
            proxy.start()
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val proxyOptions =
                ProxyOptions(
                    type = ProxyOptions.Type.HTTP,
                    address = InetSocketAddress(proxy.hostName, proxy.port),
                )
            OkHttpTransport.builder().proxy(proxyOptions).build().use { transport ->
                val req =
                    Request.builder()
                        .method(Method.GET)
                        .url("http://origin.invalid/x")
                        .addHeader("Proxy-Authorization", "Bearer secret-proxy-token")
                        .build()
                transport.execute(req).use { response ->
                    assertEquals(200, response.status.code)
                }
            }

            val forwarded = proxy.takeRequest()
            assertEquals("Bearer secret-proxy-token", forwarded.headers["Proxy-Authorization"])
        }
    }

    @Test
    fun `direct HTTP route preserves caller-set Proxy-Authorization`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())

            OkHttpTransport.builder().build().use { transport ->
                val req =
                    Request.builder()
                        .method(Method.GET)
                        .url(server.url("/x").toUrl())
                        .addHeader("Proxy-Authorization", "Bearer secret-proxy-token")
                        .build()
                transport.execute(req).use { response ->
                    assertEquals(200, response.status.code)
                }
            }

            val direct = server.takeRequest()
            assertEquals("Bearer secret-proxy-token", direct.headers["Proxy-Authorization"])
        }
    }

    @Test
    fun `direct HTTPS route preserves caller-set Proxy-Authorization`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { server ->
            server.useHttps(serverCerts.sslSocketFactory())
            server.start()
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val baseBuilder =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            OkHttpTransport.builder().buildWith(baseBuilder).use { transport ->
                val req =
                    Request.builder()
                        .method(Method.GET)
                        .url(server.url("/x").toUrl())
                        .addHeader("Proxy-Authorization", "Bearer secret-proxy-token")
                        .build()
                transport.execute(req).use { response ->
                    assertEquals(200, response.status.code)
                }
            }

            val direct = server.takeRequest()
            assertEquals("Bearer secret-proxy-token", direct.headers["Proxy-Authorization"])
        }
    }
}
