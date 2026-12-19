/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.Address
import okhttp3.Authenticator
import okhttp3.CertificatePinner
import okhttp3.CipherSuite
import okhttp3.ConnectionSpec
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import okhttp3.TlsVersion
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import javax.net.SocketFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Drives [TunnelGatedProxyAuthenticator] directly with each kind of `407` OkHttp hands a proxy
 * authenticator, and with two inputs no wire exchange produces: a response without a handshake
 * on a TLS tunnel route, and no route at all. Each condition of the gate decides at least one
 * row. `OkHttpTunnelProxyAuthTest` holds the same decisions against real OkHttp exchanges. The
 * check `OkHttpTransport.create`'s KDoc shows a caller is held to the same rows here, through
 * [documentedProxyAuthenticator], whose text is held to the KDoc's.
 */
class TunnelGatedProxyAuthenticatorTest {
    private val proxyAddress: InetSocketAddress = InetSocketAddress.createUnresolved("proxy.invalid", 3128)
    private val proxy: Proxy = Proxy(Proxy.Type.HTTP, proxyAddress)

    private fun route(
        https: Boolean,
        protocols: List<Protocol>,
    ): Route =
        Route(
            Address(
                uriHost = "origin.invalid",
                uriPort = if (https) 443 else 80,
                dns = Dns.SYSTEM,
                socketFactory = SocketFactory.getDefault(),
                sslSocketFactory = if (https) SSLSocketFactory.getDefault() as SSLSocketFactory else null,
                hostnameVerifier = if (https) HttpsURLConnection.getDefaultHostnameVerifier() else null,
                certificatePinner = if (https) CertificatePinner.DEFAULT else null,
                proxyAuthenticator = Authenticator.NONE,
                proxy = proxy,
                protocols = protocols,
                connectionSpecs = listOf(if (https) ConnectionSpec.MODERN_TLS else ConnectionSpec.CLEARTEXT),
                proxySelector = ProxySelector.getDefault(),
            ),
            proxy,
            proxyAddress,
        )

    private val tlsTunnel: Route = route(https = true, protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
    private val h2cTunnel: Route = route(https = false, protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE))
    private val forwardProxy: Route = route(https = false, protocols = listOf(Protocol.HTTP_1_1))

    private val tls: Handshake =
        Handshake.get(TlsVersion.TLS_1_3, CipherSuite.TLS_AES_128_GCM_SHA256, emptyList(), emptyList())

    private fun challenge(
        method: String,
        protocol: Protocol,
        handshake: Handshake?,
    ): Response =
        Response.Builder()
            .request(Request.Builder().url("https://origin.invalid/").method(method, null).build())
            .protocol(protocol)
            .code(407)
            .message("Proxy Authentication Required")
            .handshake(handshake)
            .header("Proxy-Authenticate", "Basic realm=\"proxy\"")
            .build()

    /** Records each challenge it is handed and answers every one with [answer]. */
    private class RecordingAuthenticator : Authenticator {
        val answer: Request =
            Request.Builder()
                .url("https://origin.invalid/")
                .header("Proxy-Authorization", "Basic cHJveHk6c2VjcmV0")
                .build()
        val seen: MutableList<Pair<Route?, Response>> = mutableListOf()

        override fun authenticate(
            route: Route?,
            response: Response,
        ): Request {
            seen += route to response
            return answer
        }
    }

    private data class Case(
        val name: String,
        val route: Route?,
        val method: String,
        val protocol: Protocol,
        val handshake: Handshake?,
        val passedOn: Boolean,
    )

    private val cases: List<Case> =
        listOf(
            Case("proxy's 407 to a TLS tunnel's CONNECT", tlsTunnel, "CONNECT", Protocol.HTTP_1_1, null, true),
            Case("HTTP/1.0 proxy's 407 to a CONNECT", tlsTunnel, "CONNECT", Protocol.HTTP_1_0, null, true),
            Case("proxy's 407 to an h2c tunnel's CONNECT", h2cTunnel, "CONNECT", Protocol.HTTP_1_1, null, true),
            Case("forward proxy's 407 to a GET", forwardProxy, "GET", Protocol.HTTP_1_1, null, true),
            Case("407 to a CONNECT with no route", null, "CONNECT", Protocol.HTTP_1_1, null, true),
            Case("origin's 407 to a GET in a TLS tunnel", tlsTunnel, "GET", Protocol.HTTP_2, tls, false),
            Case("origin's 407 to a CONNECT in a TLS tunnel", tlsTunnel, "CONNECT", Protocol.HTTP_1_1, tls, false),
            Case("origin's 407 to a GET in an h2c tunnel", h2cTunnel, "GET", Protocol.H2_PRIOR_KNOWLEDGE, null, false),
            Case(
                "origin's 407 to a CONNECT in an h2c tunnel",
                h2cTunnel,
                "CONNECT",
                Protocol.H2_PRIOR_KNOWLEDGE,
                null,
                false,
            ),
            Case("handshake-less 407 to a GET on a TLS tunnel", tlsTunnel, "GET", Protocol.HTTP_1_1, null, false),
            Case("407 to a GET with no route", null, "GET", Protocol.HTTP_1_1, null, false),
        )

    @Test
    fun `each route tunnels as its name says`() {
        assertTrue(tlsTunnel.requiresTunnel(), "an https address through an HTTP proxy tunnels")
        assertTrue(h2cTunnel.requiresTunnel(), "an HTTP/2 prior-knowledge address through an HTTP proxy tunnels")
        assertFalse(forwardProxy.requiresTunnel(), "an http address through an HTTP proxy is forwarded")
    }

    @Test
    fun `each 407 reaches the delegate only when a proxy sent it`() {
        for (case in cases) {
            val delegate = RecordingAuthenticator()
            val response = challenge(case.method, case.protocol, case.handshake)

            val answer = TunnelGatedProxyAuthenticator(delegate).authenticate(case.route, response)

            if (case.passedOn) {
                assertSame(delegate.answer, answer, "${case.name}: the delegate's answer is returned")
                assertEquals(listOf(case.route to response), delegate.seen, "${case.name}: passed on unchanged")
            } else {
                assertNull(answer, "${case.name}: answered with null, so OkHttp returns the 407")
                assertEquals(emptyList(), delegate.seen, "${case.name}: the delegate is never asked")
            }
        }
    }

    private val documentedCheck: Authenticator = documentedProxyAuthenticator("proxy-user", "proxy-password")

    @Test
    fun `the check create's KDoc shows answers exactly the 407s the gate passes on`() {
        for (case in cases) {
            val answer = documentedCheck.authenticate(case.route, challenge(case.method, case.protocol, case.handshake))

            if (case.passedOn) {
                assertEquals(
                    Credentials.basic("proxy-user", "proxy-password"),
                    answer?.header("Proxy-Authorization"),
                    "${case.name}: answered with the proxy credentials",
                )
            } else {
                assertNull(answer, "${case.name}: declined")
            }
        }
    }

    /**
     * The lambda that opens with `{ route, response ->` in [text], from its arrow to its closing
     * brace, with all whitespace removed. Neither the KDoc's check nor its copy holds a brace in a
     * string or a comment, so counting braces finds the lambda's end.
     */
    private fun lambdaBody(text: String): String {
        val open = text.indexOf("{ route, response ->")
        assertTrue(open >= 0, "no `{ route, response ->` lambda in:\n$text")
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> depth--
            }
            if (depth == 0) {
                return text.substring(open, i + 1).substringAfter("->").filterNot(Char::isWhitespace)
            }
        }
        fail("the lambda at index $open never closes in:\n$text")
    }

    @Test
    fun `the check create's KDoc shows is the one these tests run`() {
        // The test task runs in the module's directory.
        val transportSource = File("src/main/kotlin/org/dexpace/sdk/transport/okhttp/OkHttpTransport.kt").readText()
        val kdocBlock =
            transportSource.substringAfter("```kotlin", missingDelimiterValue = "")
                .substringBefore("```")
                .lines()
                .joinToString("\n") { it.trimStart().removePrefix("*") }
        val copy =
            File("src/test/kotlin/org/dexpace/sdk/transport/okhttp/internal/DocumentedProxyAuthenticator.kt")
                .readText()

        assertEquals(
            lambdaBody(kdocBlock),
            lambdaBody(copy),
            "documentedProxyAuthenticator must be the check create's KDoc shows, whitespace aside",
        )
    }
}
