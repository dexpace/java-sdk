/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okio.AsyncTimeout
import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.internal.ResponseAssembly
import org.dexpace.sdk.core.internal.UrlSyntax
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.internal.toPositiveMillis
import org.dexpace.sdk.transport.okhttp.internal.RequestAdapter
import org.dexpace.sdk.transport.okhttp.internal.ResponseAdapter
import org.dexpace.sdk.transport.okhttp.internal.RetryAfterMask
import org.dexpace.sdk.transport.okhttp.internal.TunnelGatedProxyAuthenticator
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call as OkCall

/**
 * OkHttp 5.x implementation of [HttpTransport].
 *
 * Implements blocking [execute] only; [HttpTransport.executeAsync] stays `null` because OkHttp's
 * dispatcher imposes a per-host concurrency cap and spins up a second thread per call. For each
 * attempt, [execute] checks [TransportFailures.checkBeforeSend], registers `okCall.cancel()` on
 * [Call.onAbort], and arms a per-attempt [AsyncTimeout] watchdog when [Call.remainingTime] is
 * non-null that exits as soon as response headers arrive so body reads keep OkHttp's own read
 * timeout.
 *
 * **Interrupt behaviour.** Over HTTP/1.1, OkHttp's blocking socket reads ignore `Thread.interrupt()`
 * once connected, so a synchronous caller's interrupt aborts the exchange when `execute()` returns
 * (where the pipeline's check closes the response) or when a timeout or cross-thread `onAbort`
 * cancels the call. OkHttp 5's fast-fallback connect waits interruptibly and can throw a raw
 * [InterruptedException] with the interrupt flag cleared; this transport catches it and throws
 * [TransportFailures.classifyInterrupted], restoring the flag.
 *
 * Construction:
 * - [create] — BYO factory: wrap a caller-supplied [OkHttpClient]. [close] is a no-op because the
 *   caller owns the client's lifecycle.
 * - [builder] — SDK-managed config: constructs and owns an [OkHttpClient], which [close] shuts
 *   down and evicts.
 *
 * Both transports are immutable after construction and thread-safe.
 */
public class OkHttpTransport private constructor(
    private val client: OkHttpClient,
    /**
     * `true` when the SDK created the underlying [OkHttpClient] via [Builder.build]; `false`
     * when the caller handed in their own client via [create]. Drives the close-or-no-op
     * decision in [close] per the SDK's ownership-aware lifecycle contract.
     */
    private val owned: Boolean,
    droppedHeaderLogging: DroppedHeaderLogging,
) : HttpTransport {
    private val requestAdapter = RequestAdapter(log, droppedHeaderLogging, sendIdentityAcceptEncoding = owned)
    private val responseAdapter = ResponseAdapter(log)

    /**
     * Latches `true` on the first [close] so subsequent calls are no-ops. `AtomicBoolean`
     * keeps the latch lock-free and virtual-thread-friendly per the SDK's concurrency rules.
     */
    private val closed = AtomicBoolean(false)

    /**
     * Executes a single HTTP exchange for [request] under [call], bounding time-to-headers by
     * [Call.remainingTime] via an [AsyncTimeout] that exits as soon as headers arrive so body reads
     * keep OkHttp's read timeout (SD-30).
     */
    @Throws(IOException::class)
    override fun execute(
        request: Request,
        call: Call,
    ): Response {
        TransportFailures.checkBeforeSend(call)
        val okRequest = requestAdapter.adapt(request)
        val okCall = client.newCall(okRequest)
        val abortHook = Runnable { okCall.cancel() }
        call.onAbort(abortHook)
        val watchdog = armHeaderWatchdog(okCall, call)
        var exited = false
        var timedOut = false
        val okResponse =
            try {
                okCall.execute()
            } catch (e: IOException) {
                exited = true
                timedOut = exitWatchdog(watchdog)
                if (!okCall.isCanceled() && isStaleOrResetConnection(e)) {
                    // OkHttp checks no pooled connection before a GET, and a server closes its idle ones together,
                    // so each retry would otherwise pick the next dead one.
                    client.connectionPool.evictAll()
                }
                throw classifyWithWatchdog(e, call, timedOut)
            } catch (e: InterruptedException) {
                // OkHttp 5's fast-fallback connect throws a raw InterruptedException with the flag
                // cleared when interrupted before/during connect (#564).
                exited = true
                exitWatchdog(watchdog)
                throw TransportFailures.classifyInterrupted(e, call)
            } finally {
                if (!exited) {
                    timedOut = exitWatchdog(watchdog)
                }
            }
        ensureNotTimedOutAfterHeaders(okResponse, timedOut, call)
        val adapted = responseAdapter.adapt(request, okResponse)
        return ResponseAssembly.attachAbortHook(adapted, call, abortHook)
    }

    /**
     * Returns `false` because this transport executes blocking calls only and does not override
     * [executeAsync].
     */
    override fun isNonBlocking(): Boolean = false

    /**
     * Returns `true` when [url] has a valid authority/path boundary and OkHttp can parse and
     * address it without rejecting it before dispatch (TRANSPORT-38). A URL with no authority has
     * no host, a URL with an authority whose non-empty path does not start with `'/'` fuses
     * authority and path on serialization, and an authority holding `'?'`, `'#'`, `'/'`, or `'\\'`
     * splits or terminates the authority early; all three are refused before parsing so OkHttp
     * cannot misread path or authority text as another host or userinfo.
     */
    override fun canSend(url: URL): Boolean =
        !UrlSyntax.hasMalformedAuthorityOrPath(url) && url.toExternalForm().toHttpUrlOrNull() != null

    private fun armHeaderWatchdog(
        okCall: OkCall,
        call: Call,
    ): HeaderTimeout? {
        val remaining = call.remainingTime() ?: return null
        return HeaderTimeout(okCall).apply {
            // Okio's AsyncTimeout reads 0 as "no timeout" and rejects a negative one (SD-30).
            timeout(toPositiveMillis(remaining), TimeUnit.MILLISECONDS)
            enter()
        }
    }

    // `fired` is what cancelled the call. Okio 3.17's `exit()` already reports a timeout that fired, so
    // no input tells the two apart today; reading both keeps the classification tied to the cancel
    // whatever order a later Okio marks and fires a timeout in.
    private fun exitWatchdog(watchdog: HeaderTimeout?): Boolean =
        watchdog != null && (watchdog.exit() || watchdog.fired)

    private fun classifyWithWatchdog(
        error: IOException,
        call: Call,
        timedOut: Boolean,
    ): IOException {
        val effective =
            if (timedOut && error !is SocketTimeoutException) {
                SocketTimeoutException("Deadline exceeded before response headers arrived").apply { initCause(error) }
            } else {
                error
            }
        return TransportFailures.classify(effective, call)
    }

    /**
     * Whether [error] says the connection ended under the request, as a pooled one the server has closed
     * does: an end of stream, or a reset or a broken pipe, for which the JDK throws [SocketException] itself.
     * A timeout, an unknown host, a refused connection (a subclass) and a bad certificate do not say so.
     */
    private fun isStaleOrResetConnection(error: IOException): Boolean =
        error !is InterruptedIOException &&
            generateSequence<Throwable>(error) { it.cause }
                .any { it is EOFException || it.javaClass == SocketException::class.java }

    /** Per-attempt Okio watchdog that cancels [okCall] if response headers do not arrive in time. */
    private class HeaderTimeout(
        private val okCall: OkCall,
    ) : AsyncTimeout() {
        @Volatile
        var fired: Boolean = false
            private set

        override fun timedOut() {
            fired = true
            okCall.cancel()
        }
    }

    /**
     * Releases SDK-owned OkHttp resources. When this transport was built via [builder] the
     * underlying [OkHttpClient] is closed by:
     *
     *  1. `dispatcher().executorService().shutdown()` — graceful shutdown of OkHttp's
     *     dispatcher pool; in-flight calls finish before threads exit.
     *  2. `connectionPool().evictAll()` — closes idle keep-alive connections so their
     *     sockets are returned to the OS promptly.
     *  3. `cache()?.close()` — closes the response cache (if one is configured) so its
     *     file descriptors are released.
     *
     * When the caller supplied the [OkHttpClient] via [create] this method is a no-op: the
     * caller owns the client's lifecycle and may continue using it after the transport is
     * closed.
     *
     * Idempotent — repeated calls latch on the first invocation. Interrupt-safe — the
     * shutdown calls don't block waiting for executor termination, so `Thread.interrupt()`
     * is preserved as-is for callers' subsequent operations.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        if (!owned) {
            return
        }
        // `shutdown()` is non-blocking — it stops accepting new tasks and lets in-flight
        // ones finish. We deliberately do NOT call `awaitTermination` here because the
        // SDK's close() contract is non-blocking; callers who need to wait can schedule
        // shutdown via their own coordinator. `shutdownNow()` is also avoided to honour
        // OkHttp's documented graceful-drain semantics.
        try {
            client.dispatcher.executorService.shutdown()
        } catch (e: SecurityException) {
            log.atWarn()
                .event("okhttp.close.dispatcher.shutdown.denied")
                .cause(e)
                .log("OkHttp dispatcher executor refused shutdown")
        }
        try {
            client.connectionPool.evictAll()
        } catch (e: RuntimeException) {
            // evictAll iterates the pool under lock; any unexpected runtime failure must
            // not leak out of close() and prevent the cache.close() below.
            log.atWarn()
                .event("okhttp.close.connection-pool.evict.failed")
                .cause(e)
                .log("OkHttp connection-pool eviction failed")
        }
        try {
            client.cache?.close()
        } catch (e: IOException) {
            log.atWarn()
                .event("okhttp.close.cache.close.failed")
                .cause(e)
                .log("OkHttp response cache close failed")
        }
    }

    public companion object {
        /**
         * Logger shared by the transport and its [Builder]. A single instance is intentional:
         * both call sites log under the same fully-qualified category, so one [ClientLogger]
         * is the single source of truth for that category. `ClientLogger` wraps a thread-safe
         * SLF4J `Logger` and carries no caller-specific state, so sharing it across the
         * transport instance and every `Builder` is safe.
         */
        private val log = ClientLogger("org.dexpace.sdk.transport.okhttp.OkHttpTransport")

        /**
         * BYO factory: wrap a caller-supplied [OkHttpClient].
         *
         * Derives a client via `client.newBuilder()` sharing the caller's connection pool,
         * dispatcher, interceptors, TLS configuration, proxy selector, and `proxyAuthenticator`,
         * with `followRedirects(false)`, `followSslRedirects(false)`,
         * `retryOnConnectionFailure(false)`, and `authenticator(Authenticator.NONE)` so the SDK
         * pipeline's Redirect, Retry, and Auth slots and its secret check see every hop
         * (TRANSPORT-1, TRANSPORT-35). [close] will NOT shut down the caller's client (the caller
         * owns its lifecycle).
         *
         * **Stale pooled connections.** Without `retryOnConnectionFailure`, OkHttp does not send a
         * request again when the pooled connection it picked turns out to have been closed by the
         * server, and the attempt fails with a `NetworkException`. Whenever a connection breaks under a
         * request, the transport evicts the idle connections of [client]'s pool, as a server closes its
         * idle ones together, so the Retry slot's next send opens a new one. A request Retry may not
         * send again, such as a `POST` with no body or a one-shot one, fails after an idle gap longer
         * than the server keeps connections. Give [client] a pool that drops them sooner, such as
         * `ConnectionPool(5, 4, TimeUnit.SECONDS)` for a server that keeps them 5 s.
         *
         * Interceptors installed on [client] run beneath the SDK's secret check on every request
         * the pipeline sends. OkHttp's own follow-up on a `503` response carrying `Retry-After: 0`
         * is suppressed while leaving caller interceptors and the SDK response observing the real
         * `Retry-After` header.
         *
         * **Proxy authentication stays the caller's.** OkHttp hands the client's
         * `proxyAuthenticator` every 407 a call receives on a route through an HTTP proxy, a 407
         * the origin server returns inside a `CONNECT` tunnel included, so an authenticator that
         * adds the proxy's credentials whenever it is asked sends them to that origin. Have it
         * answer only the proxy's own challenge, as the one [Builder.proxy] installs does:
         *
         * ```kotlin
         * .proxyAuthenticator { route, response ->
         *     val request = response.request
         *     // The proxy reads a request on a route that does not tunnel, and the tunnel's own
         *     // CONNECT, which OkHttp sends before any TLS handshake and not over HTTP/2 prior
         *     // knowledge. Any other 407 comes from the origin, through the tunnel.
         *     val fromProxy = route?.requiresTunnel() == false ||
         *         (request.method == "CONNECT" && response.handshake == null &&
         *             response.protocol != Protocol.H2_PRIOR_KNOWLEDGE)
         *     if (!fromProxy || request.header("Proxy-Authorization") != null) {
         *         null
         *     } else {
         *         request.newBuilder().header("Proxy-Authorization", Credentials.basic(user, password)).build()
         *     }
         * }
         * ```
         *
         * A `Proxy-Authorization` header set on a request reaches OkHttp unaltered, and OkHttp
         * sends it to the origin inside a tunnel and never on the `CONNECT`, which it builds from
         * the route alone: such a header authenticates no tunnel. Give the proxy its credentials
         * through the client's `proxyAuthenticator` instead, or, on a transport [builder] makes,
         * through [Builder.proxy]. (The JDK transport's `java.net.http` client sends that header
         * to no origin.)
         *
         * @param droppedHeaderLogging how the transport logs a model-valid header OkHttp cannot
         *   encode and therefore drops. Defaults to [DroppedHeaderLogging.WARN_ONCE_PER_HEADER].
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            client: OkHttpClient,
            droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER,
        ): OkHttpTransport {
            val derived = client.newBuilder().disableNativeFollowUps().build()
            return OkHttpTransport(derived, owned = false, droppedHeaderLogging = droppedHeaderLogging)
        }

        /** Returns a fresh [Builder] for SDK-managed [OkHttpClient] construction. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()

        /**
         * Turns off OkHttp's own redirect following, connection-failure retries, origin
         * authentication, and `503` + `Retry-After: 0` follow-ups so the SDK pipeline's Redirect,
         * Retry and Auth slots and its secret check see every hop (TRANSPORT-1, TRANSPORT-2,
         * TRANSPORT-35).
         */
        private fun OkHttpClient.Builder.disableNativeFollowUps(): OkHttpClient.Builder =
            apply {
                followRedirects(false)
                followSslRedirects(false)
                retryOnConnectionFailure(false)
                authenticator(Authenticator.NONE)
                networkInterceptors().add(0, RetryAfterMask.maskInterceptor)
                interceptors().add(RetryAfterMask.restoreInterceptor)
            }

        /**
         * Closes [response] and fails the attempt when the header watchdog fired after
         * `okCall.execute()` returned headers but before `watchdog.exit()` ran (SD-30, PIPE-57).
         */
        @JvmSynthetic
        internal fun ensureNotTimedOutAfterHeaders(
            response: AutoCloseable,
            timedOut: Boolean,
            call: Call,
        ) {
            if (timedOut) {
                val failure =
                    TransportFailures.classify(
                        SocketTimeoutException("Headers timeout elapsed after execute returned"),
                        call,
                    )
                throw closeSuppressing(response, failure)
            }
        }
    }

    /**
     * Builder for [OkHttpTransport]. The knobs exposed here are the subset of OkHttp's own
     * configuration that the SDK pipeline understands; for anything else (custom
     * interceptors, dispatcher tuning, TLS configuration, connection pool sizing) construct
     * an [OkHttpClient] directly and pass it to [OkHttpTransport.create].
     *
     * Native redirect following, connection-failure retries, and origin authentication are always
     * disabled so the SDK pipeline owns Redirect, Retry, and Auth (TRANSPORT-1, TRANSPORT-2).
     */
    public class Builder private constructor() : SdkBuilder<OkHttpTransport> {
        private var connectTimeout: Duration? = null
        private var readTimeout: Duration? = null
        private var writeTimeout: Duration? = null
        private var callTimeout: Duration? = null
        private var proxy: ProxyOptions? = null
        private var droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER

        /** Sets the connect timeout (TCP handshake + TLS handshake). */
        public fun connectTimeout(timeout: Duration): Builder = apply { connectTimeout = timeout }

        /**
         * Sets the socket read timeout (longest gap between bytes arriving). Defaults to OkHttp's
         * 10 s idle read timeout; `Duration.ZERO` disables the read timeout for quiet streams.
         */
        public fun readTimeout(timeout: Duration): Builder = apply { readTimeout = timeout }

        /** Sets the socket write timeout (longest gap between bytes being acknowledged). */
        public fun writeTimeout(timeout: Duration): Builder = apply { writeTimeout = timeout }

        /**
         * Sets OkHttp's call timeout (connect + write + read + handshake), which bounds one attempt
         * of an SDK call, as each attempt is one OkHttp call. OkHttp-specific. To bound a whole SDK
         * call, its retries and redirects included, use `RequestOptions.timeout`.
         */
        public fun callTimeout(timeout: Duration): Builder = apply { callTimeout = timeout }

        /** Configures the proxy. Pass `null` to clear a previously-set proxy. */
        public fun proxy(proxy: ProxyOptions?): Builder = apply { this.proxy = proxy }

        /**
         * Reads proxy settings from the process-wide environment via [ProxyOptions.fromEnvironment]
         * and applies the resolved proxy to the client being built. See that method for the exact
         * environment-variable / system-property resolution.
         *
         * Strictly opt-in: the environment is never consulted unless this is called, and the call
         * is a no-op when nothing there configures a proxy (or when `NO_PROXY=*` bypasses it). This
         * writes the same slot as [proxy], so whichever of the two runs last wins.
         */
        public fun proxyFromEnvironment(): Builder = apply { ProxyOptions.fromEnvironment()?.let { proxy = it } }

        /**
         * How the transport logs a model-valid header OkHttp cannot encode and therefore drops
         * (e.g. a name with an interior space). Defaults to [DroppedHeaderLogging.WARN_ONCE_PER_HEADER]
         * — one `WARN` the first time each such header is seen, the rest at DEBUG.
         */
        public fun droppedHeaderLogging(policy: DroppedHeaderLogging): Builder = apply { droppedHeaderLogging = policy }

        /**
         * Builds an [OkHttpTransport]. The underlying [OkHttpClient] is created with the
         * knobs configured above; unconfigured knobs fall through to OkHttp's library
         * defaults. The transport owns the resulting client, so [OkHttpTransport.close]
         * will shut down its dispatcher executor and evict its connection pool.
         */
        override fun build(): OkHttpTransport = buildWith(OkHttpClient.Builder())

        /**
         * Builds the transport on [okBuilder] instead of a fresh `OkHttpClient.Builder`, applying
         * the same settings [build] does. A test seam: it lets same-module tests give the
         * SDK-managed client TLS trust material (such as `HandshakeCertificates`) this builder does
         * not expose.
         */
        @JvmSynthetic
        internal fun buildWith(okBuilder: OkHttpClient.Builder): OkHttpTransport {
            connectTimeout?.let { okBuilder.connectTimeout(it) }
            readTimeout?.let { okBuilder.readTimeout(it) }
            writeTimeout?.let { okBuilder.writeTimeout(it) }
            callTimeout?.let { okBuilder.callTimeout(it) }
            proxy?.let { applyProxy(okBuilder, it) }
            val client = okBuilder.disableNativeFollowUps().build()
            return OkHttpTransport(client, owned = true, droppedHeaderLogging = droppedHeaderLogging)
        }

        /**
         * Wires the SDK's [ProxyOptions] into OkHttp's builder. Three concerns:
         *  1. The proxy type maps onto [java.net.Proxy.Type] (HTTP / SOCKS).
         *  2. Non-proxy hosts are honoured via a [java.net.ProxySelector] that returns
         *     `Proxy.NO_PROXY` for matching hosts and the configured proxy otherwise.
         *  3. Credentials (when present) are wired through [Authenticator] —
         *     a `Proxy-Authorization: Basic …` is added on a proxy's 407 challenge (to the
         *     tunnel's `CONNECT`, or on a non-tunnelling proxy route), never on an origin's.
         *
         * This transport does **not** honour [ProxyOptions.challengeHandler]: a custom proxy
         * challenge handler (e.g. Digest) is not wired into OkHttp's `proxyAuthenticator`, which
         * only ever emits Basic auth from [ProxyOptions.username] / [ProxyOptions.password]. A
         * caller who configured a `challengeHandler` gets a loud WARNING here so the limitation is
         * discoverable rather than surfacing as unexplained `407 Proxy Authentication Required`
         * responses.
         *
         * Credentials are deliberately never logged; only the proxy host/port appears in
         * the DEBUG log.
         */
        private fun applyProxy(
            okBuilder: OkHttpClient.Builder,
            options: ProxyOptions,
        ) {
            if (options.challengeHandler != null) {
                log.atWarn()
                    .event("proxy.auth.challenge_handler.unsupported")
                    .log(
                        "The OkHttp transport does not honour ProxyOptions.challengeHandler; it is " +
                            "ignored. Proxy authentication falls back to Basic auth derived from " +
                            "ProxyOptions.username / ProxyOptions.password. Supply those credentials, " +
                            "or for Digest proxy auth pass a pre-configured OkHttpClient with your own " +
                            "proxyAuthenticator to create().",
                    )
            }
            okBuilder.proxySelector(options.toProxySelector())
            val user = options.username
            val pass = options.password
            if (user != null && pass != null) {
                okBuilder.proxyAuthenticator(
                    TunnelGatedProxyAuthenticator(
                        Authenticator { _, response ->
                            // Basic auth challenge handler. Returns null when the credential
                            // has already been supplied (avoids an infinite retry loop on a
                            // wrong password) — the response itself carries the prior request.
                            val priorRequest = response.request
                            if (priorRequest.header("Proxy-Authorization") != null) {
                                null
                            } else {
                                val credential = Credentials.basic(user, pass)
                                priorRequest.newBuilder()
                                    .header("Proxy-Authorization", credential)
                                    .build()
                            }
                        },
                    ),
                )
            }
        }

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()
        }
    }
}
