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

/**
 * One attempt's wait for response headers under its call's deadline, which ends [remaining] from now.
 *
 * It travels as a tag on the OkHttp request ([attachTo]). When [remaining] is longer than the client's
 * read timeout, [timeoutInterceptor] sends the request with it in place of that timeout, and puts the
 * read timeout back for the response's body, for that exchange alone (TRANSPORT-5, TRANSPORT-31,
 * TRANSPORT-37). It never shortens the read timeout: OkHttp also sets that on the HTTP/1.1 socket,
 * where it would go on to cut a quiet body, and the transport's watchdog ends a shorter wait. On
 * HTTP/2 such a wait therefore ends without OkHttp checking the connection, so retries can stay on a
 * dead one (#628).
 *
 * It runs beneath the caller's application interceptors, which therefore see the client's read timeout
 * and read bodies under it. One that replaces the request with a new one, tags not copied, keeps the
 * client's read timeout for the headers too.
 */
internal class HeaderWait(private val remaining: Duration) {
    private val startNanos: Long = System.nanoTime()

    @Volatile
    private var isReadTimeoutRaised: Boolean = false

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
        val timeoutInterceptor: Interceptor =
            Interceptor { chain ->
                val request = chain.request()
                val wait = request.tag(HeaderWait::class.java) ?: return@Interceptor chain.proceed(request)
                val bodyTimeoutMillis = chain.readTimeoutMillis()
                val headerTimeoutMillis = wait.readTimeoutMillis()
                // 0 is no timeout, in either.
                if (bodyTimeoutMillis == 0 || headerTimeoutMillis in 1..bodyTimeoutMillis) {
                    return@Interceptor chain.proceed(request)
                }
                wait.isReadTimeoutRaised = true
                val response = chain.withReadTimeout(headerTimeoutMillis, TimeUnit.MILLISECONDS).proceed(request)
                response.body.source().timeout().timeout(bodyTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
                response
            }

        /** A network interceptor that sets [endsByHttp2ReadTimeout] from the connection the request goes out on. */
        val protocolInterceptor: Interceptor =
            Interceptor { chain ->
                val protocol = chain.connection()?.protocol()
                val isHttp2 = protocol == Protocol.HTTP_2 || protocol == Protocol.H2_PRIOR_KNOWLEDGE
                chain.request().tag(HeaderWait::class.java)?.let {
                    it.endsByHttp2ReadTimeout = isHttp2 && it.isReadTimeoutRaised
                }
                chain.proceed(chain.request())
            }
    }
}
