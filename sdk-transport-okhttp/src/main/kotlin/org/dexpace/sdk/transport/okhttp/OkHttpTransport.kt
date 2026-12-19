/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import okhttp3.Authenticator
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okio.AsyncTimeout
import org.dexpace.sdk.core.client.AsyncHttpClient
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.internal.ResponseAssembly
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.transport.okhttp.internal.RequestAdapter
import org.dexpace.sdk.transport.okhttp.internal.ResponseAdapter
import org.dexpace.sdk.transport.okhttp.internal.TunnelGatedProxyAuthenticator
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call as OkCall
import okhttp3.Response as OkResponse
import org.dexpace.sdk.core.Builder as SdkBuilder

/**
 * OkHttp 5.x implementation of [HttpTransport] (plus legacy [HttpClient] and [AsyncHttpClient]
 * during the redesign migration).
 *
 * Implements blocking [execute] only; [HttpTransport.executeAsync] stays `null` because OkHttp's
 * dispatcher imposes a per-host concurrency cap and spins up a second thread per call. For each
 * attempt, [execute] checks [TransportFailures.checkBeforeSend], registers `okCall.cancel()` on
 * [Call.onAbort], and arms a per-attempt [AsyncTimeout] watchdog when [Call.remaining] is
 * non-null that exits as soon as response headers arrive so body reads keep OkHttp's own read
 * timeout.
 *
 * **Interrupt behaviour.** Over HTTP/1.1, OkHttp's blocking socket reads ignore `Thread.interrupt()`
 * once connected, so a synchronous caller's interrupt aborts the exchange when `execute()` returns
 * (where the pipeline's check closes the response) or when a timeout or cross-thread `onAbort`
 * cancels the call. OkHttp 5's fast-fallback connect waits interruptibly and can throw a raw
 * [InterruptedException] with the interrupt flag cleared; this transport catches it and throws
 * [TransportFailures.interrupted], restoring the flag.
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
) : HttpTransport, HttpClient, AsyncHttpClient {
    private val requestAdapter: RequestAdapter = RequestAdapter(log, droppedHeaderLogging)
    private val responseAdapter: ResponseAdapter = ResponseAdapter(log)

    /**
     * Latches `true` on the first [close] so subsequent calls are no-ops. `AtomicBoolean`
     * keeps the latch lock-free and virtual-thread-friendly per the SDK's concurrency rules.
     */
    private val closed: AtomicBoolean = AtomicBoolean(false)

    /**
     * Synchronously executes [request] outside a pipeline using [Call.NONE].
     */
    @Throws(IOException::class)
    override fun execute(request: Request): Response = execute(request, Call.NONE)

    /**
     * Executes a single HTTP exchange for [request] under [call], bounding time-to-headers by
     * [Call.remaining] via an [AsyncTimeout] that exits as soon as headers arrive so body reads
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
                throw classifyWithWatchdog(e, call, timedOut)
            } catch (e: InterruptedException) {
                // OkHttp 5's fast-fallback connect throws a raw InterruptedException with the flag
                // cleared when interrupted before/during connect (#564).
                exited = true
                exitWatchdog(watchdog)
                throw TransportFailures.interrupted(e, call)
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
     * Returns `true` when OkHttp can parse and address [url] without rejecting it before dispatch
     * (TRANSPORT-38).
     */
    override fun canSend(url: URL): Boolean = url.toExternalForm().toHttpUrlOrNull() != null

    /**
     * Legacy [HttpClient] overload accepting per-call [RequestOptions]; kept until S9 retires
     * `HttpClient`.
     */
    @Throws(IOException::class)
    override fun execute(
        request: Request,
        options: RequestOptions,
    ): Response {
        val okRequest = requestAdapter.adapt(request)
        val okCall = client.newCall(okRequest)
        applyCallTimeout(okCall, options)
        val okResponse =
            try {
                okCall.execute()
            } catch (e: IOException) {
                throw TransportFailures.classify(e, Call.NONE)
            } catch (e: InterruptedException) {
                throw TransportFailures.interrupted(e, Call.NONE)
            }
        return responseAdapter.adapt(request, okResponse)
    }

    private fun armHeaderWatchdog(
        okCall: OkCall,
        call: Call,
    ): HeaderTimeout? {
        val remaining = call.remaining() ?: return null
        val watchdog = HeaderTimeout(okCall)
        watchdog.timeout(toWatchdogTimeoutMillis(remaining), TimeUnit.MILLISECONDS)
        watchdog.enter()
        return watchdog
    }

    private fun exitWatchdog(watchdog: HeaderTimeout?): Boolean {
        if (watchdog == null) {
            return false
        }
        val exitedTimedOut = watchdog.exit()
        return exitedTimedOut || watchdog.fired
    }

    private fun classifyWithWatchdog(
        error: IOException,
        call: Call,
        timedOut: Boolean,
    ): IOException {
        val effective =
            if (timedOut && error !is SocketTimeoutException) {
                SocketTimeoutException("Attempt deadline exceeded").apply { initCause(error) }
            } else {
                error
            }
        return TransportFailures.classify(effective, call)
    }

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
     * Asynchronously executes [request]. Returns a [CompletableFuture] that completes with
     * the [Response] on success or completes exceptionally with the transport failure on
     * error — including a request-adaptation failure, which runs on the calling thread but is
     * delivered through the future rather than thrown synchronously. Cancelling the future
     * cancels the underlying OkHttp [Call]. Delegates to the per-call overload with
     * [RequestOptions.EMPTY], so the configured client timeouts apply unchanged.
     */
    override fun executeAsync(request: Request): CompletableFuture<Response> =
        executeAsync(request, RequestOptions.EMPTY)

    /**
     * Asynchronously executes [request] with per-call [options]. When [RequestOptions.timeout] is
     * non-null it is applied as OkHttp's per-call timeout for this call only, overriding the
     * client's configured `callTimeout`; a null timeout leaves the client default in force.
     * Otherwise identical to [executeAsync]: the returned [CompletableFuture] completes with the
     * [Response] on success or exceptionally with the transport failure, and cancelling it cancels
     * the underlying OkHttp [Call].
     */
    override fun executeAsync(
        request: Request,
        options: RequestOptions,
    ): CompletableFuture<Response> {
        val okRequest =
            try {
                requestAdapter.adapt(request)
            } catch (e: Exception) {
                // The async contract is that errors arrive through the returned future. Request
                // adaptation runs on the caller's thread and can throw (e.g. a method/body
                // mismatch OkHttp rejects), so route the failure into a completed-exceptionally
                // future instead of throwing synchronously where a future-composing caller's
                // .exceptionally/.handle would never observe it. The breadth is intentional:
                // catching `Exception` (not `RuntimeException`) also funnels an unexpected adapter
                // bug such as an NPE through the future so the caller can observe it. Only `Error`
                // (OOM and other JVM-fatal conditions) is left to propagate up the caller's stack
                // rather than be packaged into a future that may never be awaited.
                return failedFuture(e)
            }
        // The post-adaptation dispatch needs no guard: `newCall(...)` does no throwing work, and a
        // dispatch failure (including a `RejectedExecutionException` from a shut-down dispatcher)
        // is delivered through `Callback.onFailure` below, so it already reaches the future.
        val call = client.newCall(okRequest)
        applyCallTimeout(call, options)
        val future = CompletableFuture<Response>()
        call.enqueue(
            object : Callback {
                override fun onResponse(
                    call: OkCall,
                    response: OkResponse,
                ) {
                    val adapted =
                        try {
                            responseAdapter.adapt(request, response)
                        } catch (t: Throwable) {
                            // ResponseAdapter.adapt already closed the response on failure; we only
                            // need to surface the error to the future.
                            future.completeExceptionally(t)
                            return
                        }
                    // The consumer may have cancelled `future` while the exchange was being
                    // adapted. In that race complete() returns false and nothing else will ever
                    // close `adapted` — a live connection — so close it here to release it.
                    if (!future.complete(adapted)) {
                        closeQuietly(adapted)
                    }
                }

                override fun onFailure(
                    call: OkCall,
                    e: IOException,
                ) {
                    if (call.isCanceled() && e !is InterruptedIOException) {
                        val cancelled = InterruptedIOException(e.message ?: "Canceled")
                        cancelled.initCause(e)
                        future.completeExceptionally(cancelled)
                    } else {
                        future.completeExceptionally(asNetworkException(e))
                    }
                }
            },
        )
        future.whenComplete { _, _ ->
            if (future.isCancelled) {
                call.cancel()
            }
        }
        return future
    }

    /**
     * A future already completed exceptionally with [t]. Routes a synchronous request-adaptation
     * failure through the async contract's single error channel rather than throwing on the
     * caller's thread. ([CompletableFuture.failedFuture] is JDK 9+; this module targets Java 8.)
     */
    private fun failedFuture(t: Throwable): CompletableFuture<Response> =
        CompletableFuture<Response>().apply { completeExceptionally(t) }

    /**
     * Applies [RequestOptions.timeout], when present, as the per-[call] timeout for this exchange.
     */
    private fun applyCallTimeout(
        call: OkCall,
        options: RequestOptions,
    ) {
        options.timeout?.let {
            call.timeout().timeout(maxOf(1L, it.toMillis()), TimeUnit.MILLISECONDS)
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
            log.atWarning()
                .event("okhttp.close.dispatcher.shutdown.denied")
                .cause(e)
                .log("OkHttp dispatcher executor refused shutdown")
        }
        try {
            client.connectionPool.evictAll()
        } catch (e: RuntimeException) {
            // evictAll iterates the pool under lock; any unexpected runtime failure must
            // not leak out of close() and prevent the cache.close() below.
            log.atWarning()
                .event("okhttp.close.connection-pool.evict.failed")
                .cause(e)
                .log("OkHttp connection-pool eviction failed")
        }
        try {
            client.cache?.close()
        } catch (e: IOException) {
            log.atWarning()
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
        private val log: ClientLogger = ClientLogger("org.dexpace.sdk.transport.okhttp.OkHttpTransport")

        /**
         * BYO factory: wrap a fully-configured [OkHttpClient]. The supplied client is used
         * verbatim — the SDK does not override `followRedirects`, timeouts, interceptors or
         * authenticators, and [close] will NOT shut down this client (the caller owns its
         * lifecycle).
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
         *   encode and therefore drops. Defaults to [DroppedHeaderLogging.ONCE_PER_HEADER].
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            client: OkHttpClient,
            droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.ONCE_PER_HEADER,
        ): OkHttpTransport = OkHttpTransport(client, owned = false, droppedHeaderLogging = droppedHeaderLogging)

        /** Returns a fresh [Builder] for SDK-managed [OkHttpClient] construction. */
        @JvmStatic
        public fun builder(): Builder = Builder()

        private const val NANOS_PER_MILLI: Int = 1_000_000

        /**
         * Rounds [remaining] up to at least 1 ms for Okio's [AsyncTimeout], which treats `0` as
         * "no timeout" and rejects negative durations (SD-30).
         */
        @JvmSynthetic
        internal fun toWatchdogTimeoutMillis(remaining: Duration): Long {
            if (remaining.isZero || remaining.isNegative) {
                return 1L
            }
            val millis =
                try {
                    remaining.toMillis()
                } catch (_: ArithmeticException) {
                    return Long.MAX_VALUE
                }
            val extraNanos = remaining.nano % NANOS_PER_MILLI
            return when {
                millis == 0L -> 1L
                extraNanos > 0 && millis < Long.MAX_VALUE -> millis + 1L
                else -> millis
            }
        }

        /**
         * Closes [response] and fails the attempt when the header watchdog fired after
         * `okCall.execute()` returned headers but before `watchdog.exit()` ran (SD-30).
         */
        @JvmSynthetic
        internal fun ensureNotTimedOutAfterHeaders(
            response: AutoCloseable,
            timedOut: Boolean,
            call: Call,
        ) {
            if (timedOut) {
                closeQuietly(response)
                throw TransportFailures.classify(
                    SocketTimeoutException("Headers timeout elapsed after execute returned"),
                    call,
                )
            }
        }
    }

    /**
     * Builder for [OkHttpTransport]. The knobs exposed here are the subset of OkHttp's own
     * configuration that the SDK pipeline understands; for anything else (custom
     * interceptors, dispatcher tuning, TLS configuration, connection pool sizing) construct
     * an [OkHttpClient] directly and pass it to [OkHttpTransport.create].
     *
     * Note: `followRedirects` defaults to `false` because the SDK has `DefaultRedirectStep`
     * — letting OkHttp follow redirects underneath would double-handle them.
     *
     * ## Timeout defaults differ from the JDK transport
     *
     * When no timeout is configured here, the underlying [OkHttpClient] keeps OkHttp's own
     * library defaults — notably a ~10 s socket read timeout. A default-built
     * `JdkHttpTransport`, by contrast, applies a 30 s per-request response timeout. The same
     * pipeline code therefore has a materially different response budget depending on which
     * transport backs it. If you rely on default construction, set [readTimeout] (and, if you
     * want a single overall budget, [callTimeout]) explicitly to get parity with the JDK
     * transport. Runtime defaults are intentionally left as OkHttp's; only this documentation
     * calls out the divergence.
     */
    public class Builder internal constructor() : SdkBuilder<OkHttpTransport> {
        private var connectTimeout: Duration? = null
        private var readTimeout: Duration? = null
        private var writeTimeout: Duration? = null
        private var callTimeout: Duration? = null
        private var proxy: ProxyOptions? = null
        private var followRedirects: Boolean = false
        private var droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.ONCE_PER_HEADER

        /** Sets the connect timeout (TCP handshake + TLS handshake). */
        public fun connectTimeout(d: Duration): Builder =
            apply {
                this.connectTimeout = d
            }

        /**
         * Sets the socket read timeout (longest gap between bytes arriving). Left unset, OkHttp's
         * ~10 s library default applies — shorter than the JDK transport's 30 s default response
         * timeout, so set this explicitly for a consistent response budget across transports (see
         * the [Builder] class KDoc).
         */
        public fun readTimeout(d: Duration): Builder =
            apply {
                this.readTimeout = d
            }

        /** Sets the socket write timeout (longest gap between bytes being acknowledged). */
        public fun writeTimeout(d: Duration): Builder =
            apply {
                this.writeTimeout = d
            }

        /**
         * Sets the total per-call timeout (connect + write + read + handshake). OkHttp-specific.
         */
        public fun callTimeout(d: Duration): Builder =
            apply {
                this.callTimeout = d
            }

        /** Configures the proxy. Pass `null` to clear a previously-set proxy. */
        public fun proxy(p: ProxyOptions?): Builder =
            apply {
                this.proxy = p
            }

        /**
         * Reads proxy settings from the process-wide environment via [ProxyOptions.fromEnvironment]
         * and applies the resolved proxy to the client being built. See that method for the exact
         * environment-variable / system-property resolution.
         *
         * Strictly opt-in: the environment is never consulted unless this is called, and the call
         * is a no-op when nothing there configures a proxy (or when `NO_PROXY=*` bypasses it). This
         * writes the same slot as [proxy], so whichever of the two runs last wins.
         */
        public fun proxyFromEnvironment(): Builder =
            apply {
                ProxyOptions.fromEnvironment()?.let { this.proxy = it }
            }

        /**
         * Whether OkHttp should follow 3xx redirects automatically. Defaults to `false`
         * because the SDK pipeline owns redirect handling via `DefaultRedirectStep`.
         */
        public fun followRedirects(enabled: Boolean): Builder =
            apply {
                this.followRedirects = enabled
            }

        /**
         * How the transport logs a model-valid header OkHttp cannot encode and therefore drops
         * (e.g. a name with an interior space). Defaults to [DroppedHeaderLogging.ONCE_PER_HEADER]
         * — one `WARN` the first time each such header is seen, the rest at verbose.
         */
        public fun droppedHeaderLogging(policy: DroppedHeaderLogging): Builder =
            apply {
                this.droppedHeaderLogging = policy
            }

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
            connectTimeout?.let { okBuilder.connectTimeout(it.toMillis(), TimeUnit.MILLISECONDS) }
            readTimeout?.let { okBuilder.readTimeout(it.toMillis(), TimeUnit.MILLISECONDS) }
            writeTimeout?.let { okBuilder.writeTimeout(it.toMillis(), TimeUnit.MILLISECONDS) }
            callTimeout?.let { okBuilder.callTimeout(it.toMillis(), TimeUnit.MILLISECONDS) }
            proxy?.let { applyProxy(okBuilder, it) }
            okBuilder.followRedirects(followRedirects)
            okBuilder.followSslRedirects(followRedirects)
            // The SDK pipeline is the single retry authority (DefaultRetryStep / RetryStep).
            // OkHttp's built-in connection-failure retry would re-attempt the call underneath
            // it — the same double-handling the followRedirects(false) decision avoids — and,
            // because it re-writes the request body, would trip a non-replayable body's
            // consume-guard. Disable it on SDK-managed clients only; BYO clients keep their
            // own configuration.
            okBuilder.retryOnConnectionFailure(false)
            return OkHttpTransport(okBuilder.build(), owned = true, droppedHeaderLogging = droppedHeaderLogging)
        }

        /**
         * Wires the SDK's [ProxyOptions] into OkHttp's builder. Three concerns:
         *  1. The proxy type maps onto [java.net.Proxy.Type] (HTTP / SOCKS).
         *  2. Non-proxy hosts are honoured via a [ProxySelector] that returns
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
                log.atWarning()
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
    }
}

/**
 * Maps an OkHttp transport-level [IOException] onto the SDK's [NetworkException] contract for the
 * async path. The failure arrives on OkHttp's dispatcher thread rather than the caller's, and every
 * failure OkHttp reports through `Callback.onFailure` — a connection/DNS/TLS error, a
 * [SocketTimeoutException] read/connect deadline, or the call-timeout watchdog's bare
 * `InterruptedIOException("timeout")` — is a transport failure that produced no response. All are
 * wrapped as a retryable [NetworkException] (itself an [IOException], so `catch (IOException)` sites
 * keep matching), so async timeouts retry exactly like the sync path and the JDK transport.
 *
 * There is no genuine-interrupt case to preserve here as there is on the sync path: the SDK never
 * interrupts OkHttp's dispatcher threads (`close()` uses `shutdown`, not `shutdownNow`). Two
 * cancellation shapes are handled by the `onFailure` caller before this function is reached:
 * consumer-driven future cancellation is delivered via `call.cancel()` — surfacing as a plain
 * `IOException("Canceled")` after the future is already cancelled, so the exception is discarded in
 * that race rather than observed by a caller — and an OkHttp-internal cancellation (`cancelAll()` or
 * an interceptor's `call.cancel()`, where the future is still live) is completed as a non-retryable
 * `InterruptedIOException` in `onFailure`. Only a genuine no-response failure reaches this function.
 */
private fun asNetworkException(e: IOException): IOException = NetworkException(e.message, e)
