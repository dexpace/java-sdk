/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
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
import kotlin.test.assertSame
import okhttp3.Request as OkRequest

class OkHttpTunnelProxyAuthHeaderTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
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
            assertNull(
                connectReq.headers["Proxy-Authorization"],
                "OkHttp builds the CONNECT from the route, so caller-set Proxy-Authorization authenticates no tunnel",
            )
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(
                originReq.headers["Proxy-Authorization"],
                "caller-set Proxy-Authorization must not reach origin inside HTTPS tunnel",
            )
        }
    }

    @Test
    fun `managed client strips Proxy-Authorization in a tunnel through a proxy it was not given`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            // With no ProxyOptions, a managed client still tunnels through whatever proxy the
            // JVM's default ProxySelector names (`https.proxyHost`). The native builder's proxy
            // stands in for it, as replacing the JVM-wide selector would reach every other test.
            val baseBuilder =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
            OkHttpTransport.builder().buildWith(baseBuilder).use { transport ->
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

            assertEquals("CONNECT", proxy.takeRequest().method)
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(
                originReq.headers["Proxy-Authorization"],
                "a managed client must strip Proxy-Authorization in a tunnel whatever named its proxy",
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
            assertNull(
                connectReq.headers["Proxy-Authorization"],
                "OkHttp builds the CONNECT from the route, so caller-set Proxy-Authorization authenticates no tunnel",
            )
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
    fun `BYO client strips every Proxy-Authorization value and spelling inside HTTPS tunnel`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            // Added on OkHttp's request, which keeps each value under the spelling it was given.
            val byo =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .addNetworkInterceptor(
                        Interceptor { chain ->
                            val stamped =
                                chain.request().newBuilder()
                                    .addHeader("proxy-authorization", "Bearer first-token")
                                    .addHeader("PROXY-AUTHORIZATION", "Bearer second-token")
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

            assertEquals("CONNECT", proxy.takeRequest().method)
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertEquals(
                emptyList(),
                originReq.headers.values("Proxy-Authorization"),
                "no Proxy-Authorization value, in any spelling, may reach origin inside HTTPS tunnel",
            )
        }
    }

    @Test
    fun `BYO client strips caller-set Proxy-Authorization inside an h2c tunnel`() {
        MockWebServer().use { proxy ->
            // OkHttp tunnels cleartext HTTP/2 (prior knowledge) through an HTTP proxy too, so the
            // origin, not the proxy, reads every request after the CONNECT.
            proxy.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val byo =
                OkHttpClient.Builder()
                    .protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE))
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .build()
            try {
                OkHttpTransport.create(byo).use { transport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url("http://localhost:4443/x")
                            .addHeader("Proxy-Authorization", "Bearer secret-proxy-token")
                            .build()
                    transport.execute(req).use { response ->
                        assertEquals(200, response.status.code)
                    }
                }
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            assertEquals("CONNECT", proxy.takeRequest().method)
            val originReq = proxy.takeRequest()
            assertEquals("GET", originReq.method)
            assertNull(
                originReq.headers["Proxy-Authorization"],
                "caller-set Proxy-Authorization must not reach origin inside an h2c tunnel",
            )
        }
    }

    @Test
    fun `tunnelled request without Proxy-Authorization reaches the wire uncopied`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            // The caller's network interceptor runs just before the transport's; the event
            // listener sees the request OkHttp writes after both.
            val handedOn = mutableListOf<OkRequest>()
            val written = mutableListOf<OkRequest>()
            val byo =
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .addNetworkInterceptor(
                        Interceptor { chain ->
                            handedOn += chain.request()
                            chain.proceed(chain.request())
                        },
                    )
                    .eventListener(
                        object : EventListener() {
                            override fun requestHeadersEnd(
                                call: Call,
                                request: OkRequest,
                            ) {
                                written += request
                            }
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

            assertSame(
                handedOn.single(),
                written.single(),
                "a tunnelled request with no Proxy-Authorization must pass the interceptor unchanged",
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
    fun `BYO client preserves caller-set Proxy-Authorization on a plain HTTP proxy route`() {
        MockWebServer().use { proxy ->
            proxy.start()
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val byo =
                OkHttpClient.Builder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                    .build()
            try {
                OkHttpTransport.create(byo).use { transport ->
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
            } finally {
                byo.dispatcher.executorService.shutdown()
            }

            val forwarded = proxy.takeRequest()
            assertEquals("Bearer secret-proxy-token", forwarded.headers["Proxy-Authorization"])
        }
    }

    @Test
    fun `SOCKS proxy route preserves caller-set Proxy-Authorization`() {
        MockWebServer().use { origin ->
            origin.start()
            origin.enqueue(MockResponse.Builder().code(200).body("ok").build())

            // A SOCKS proxy relays bytes without reading HTTP, so the request reaches the origin.
            Socks5Relay(InetSocketAddress(origin.hostName, origin.port)).use { socks ->
                val proxyOptions = ProxyOptions(type = ProxyOptions.Type.SOCKS5, address = socks.address)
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
            }

            val received = origin.takeRequest()
            assertEquals("Bearer secret-proxy-token", received.headers["Proxy-Authorization"])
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
