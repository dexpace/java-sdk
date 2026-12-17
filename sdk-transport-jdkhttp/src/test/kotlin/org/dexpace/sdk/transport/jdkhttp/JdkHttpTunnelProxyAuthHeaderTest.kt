/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.util.ProxyOptions
import org.dexpace.sdk.io.OkioIoProvider
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.http.HttpClient
import javax.net.ssl.SSLContext
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A `Proxy-Authorization` header set on a request addresses the proxy, so none may reach the
 * origin at the far end of a `CONNECT` tunnel (`TRANSPORT-30` in `docs/product-spec.md`). The
 * `java.net.http` client keeps it off the request it writes inside a tunnel on its own; these
 * cases pin that, beside `OkHttpTunnelProxyAuthHeaderTest`'s for the OkHttp transport. The client
 * puts the header on the `CONNECT` instead, unless the JVM's
 * `jdk.http.auth.tunneling.disabledSchemes` names its scheme, so only the origin's request is
 * asserted.
 */
class JdkHttpTunnelProxyAuthHeaderTest {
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

    private fun tunnelledRequest(): Request =
        Request.builder()
            .method(Method.GET)
            .url("https://localhost:4443/x")
            .addHeader("Proxy-Authorization", "Bearer secret-proxy-token")
            .build()

    private fun assertOriginGotNoProxyAuthorization(proxy: MockWebServer) {
        assertEquals("CONNECT", proxy.takeRequest().method)
        val originReq = proxy.takeRequest()
        assertEquals("GET", originReq.method)
        assertNull(
            originReq.headers["Proxy-Authorization"],
            "caller-set Proxy-Authorization must not reach origin inside HTTPS tunnel",
        )
    }

    @Test
    fun `managed client keeps caller-set Proxy-Authorization out of HTTPS tunnel`() {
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
            // The managed builder exposes no SSLContext; the JDK client takes the default one when
            // it is built, so trust the test certificate for that build only.
            val previous = SSLContext.getDefault()
            SSLContext.setDefault(clientCerts.sslContext())
            val transport =
                try {
                    JdkHttpTransport.builder().proxy(proxyOptions).build()
                } finally {
                    SSLContext.setDefault(previous)
                }
            transport.use {
                it.execute(tunnelledRequest()).use { response ->
                    assertEquals(200, response.status.code)
                }
            }

            assertOriginGotNoProxyAuthorization(proxy)
        }
    }

    @Test
    fun `BYO client keeps caller-set Proxy-Authorization out of HTTPS tunnel`() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()

            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())

            val byo =
                HttpClient.newBuilder()
                    .sslContext(clientCerts.sslContext())
                    .proxy(ProxySelector.of(InetSocketAddress(proxy.hostName, proxy.port)))
                    .build()
            JdkHttpTransport.create(byo).use { transport ->
                transport.execute(tunnelledRequest()).use { response ->
                    assertEquals(200, response.status.code)
                }
            }

            assertOriginGotNoProxyAuthorization(proxy)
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
            JdkHttpTransport.builder().proxy(proxyOptions).build().use { transport ->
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
}
