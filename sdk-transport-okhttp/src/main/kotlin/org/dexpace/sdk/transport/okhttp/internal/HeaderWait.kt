/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import org.dexpace.sdk.core.internal.toPositiveMillis
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory

/**
 * One attempt's wait for response headers under its call's deadline, which ends [remaining] from now.
 *
 * It travels as a tag on the request the OkHttp call is made with ([attachTo]). When [remaining] is longer
 * than the client's read timeout, [raiseInterceptor] sends the request with it in place of that timeout, for
 * that exchange alone (TRANSPORT-5, TRANSPORT-31). OkHttp uses one read timeout for more than that wait, so
 * the client's own is kept for the rest: [restoreInterceptor] puts it back for the response's body
 * (TRANSPORT-37), and [boundHandshakes] for a TLS handshake, or one that stalls would leave no time for the
 * host's next address. OkHttp itself keeps it for a proxy's answer to `CONNECT`.
 *
 * The read timeout is never shortened: OkHttp also sets it on the HTTP/1.1 socket, where it would go on to
 * cut a quiet body, and the transport's watchdog ends a shorter wait. On HTTP/2 such a wait therefore ends
 * without OkHttp checking the connection, so retries can stay on a dead one (#628).
 */
internal class HeaderWait(private val remaining: Duration) {
    private val startNanos: Long = System.nanoTime()

    /** The client's read timeout, while a longer one is in its place, or `0`. */
    @Volatile
    private var replacedTimeoutMillis: Int = 0

    /**
     * Whether the request reached an HTTP/2 connection with its read timeout raised to this wait. There the
     * read timeout should end the wait, not a cancel: only when it passes does OkHttp check that the
     * connection, which later calls share, is alive.
     */
    @Volatile
    var endsByHttp2ReadTimeout: Boolean = false
        private set

    fun attachTo(request: Request): Request = request.newBuilder().tag(HeaderWait::class.java, this).build()

    /** What is left, rounded up so that it never ends before the deadline; `0`, OkHttp's "none", past its maximum. */
    private fun readTimeoutMillis(): Int {
        val left = toPositiveMillis(remaining.minusNanos(System.nanoTime() - startNanos))
        return if (left > Int.MAX_VALUE) 0 else left.toInt()
    }

    companion object {
        /** The read timeout for a handshake on this thread, on which OkHttp makes it, while a longer one is set. */
        private val handshakeTimeoutMillis = ThreadLocal<Int>()

        /** An application interceptor, to be added after a caller's, which then see the client's read timeout. */
        val raiseInterceptor: Interceptor =
            Interceptor { chain ->
                val request = chain.request()
                val wait = of(chain) ?: return@Interceptor chain.proceed(request)
                val ownMillis = chain.readTimeoutMillis()
                val waitMillis = wait.readTimeoutMillis()
                // 0 is no timeout, in either.
                if (ownMillis == 0 || waitMillis in 1..ownMillis) {
                    wait.replacedTimeoutMillis = 0
                    return@Interceptor chain.proceed(request)
                }
                wait.replacedTimeoutMillis = ownMillis
                handshakeTimeoutMillis.set(ownMillis)
                try {
                    chain.withReadTimeout(waitMillis, TimeUnit.MILLISECONDS).proceed(request)
                } finally {
                    handshakeTimeoutMillis.remove()
                }
            }

        /**
         * A network interceptor, to be added after a caller's, so that one that reads or wraps the body does so
         * under the client's read timeout.
         */
        val restoreInterceptor: Interceptor =
            Interceptor { chain ->
                val wait = of(chain)
                val ownMillis = wait?.replacedTimeoutMillis ?: 0
                val protocol = chain.connection()?.protocol()
                val isHttp2 = protocol == Protocol.HTTP_2 || protocol == Protocol.H2_PRIOR_KNOWLEDGE
                wait?.endsByHttp2ReadTimeout = isHttp2 && ownMillis != 0
                val response = chain.proceed(chain.request())
                if (ownMillis != 0) {
                    response.body.source().timeout().timeout(ownMillis.toLong(), TimeUnit.MILLISECONDS)
                }
                response
            }

        /** [factory], with the client's read timeout on a handshake made while [raiseInterceptor] has a longer one. */
        fun boundHandshakes(factory: SSLSocketFactory): SSLSocketFactory =
            HandshakeBoundSocketFactory(factory) { handshakeTimeoutMillis.get() }

        /** From the call's own request, as an interceptor may have replaced the one it got, tags not copied. */
        private fun of(chain: Interceptor.Chain): HeaderWait? = chain.call().request().tag(HeaderWait::class.java)
    }
}
