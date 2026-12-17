/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.dexpace.sdk.core.client.AsyncHttpClient
import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.util.ProxyOptions
import org.dexpace.sdk.transport.okhttp.internal.RequestAdapter
import org.dexpace.sdk.transport.okhttp.internal.ResponseAdapter
import org.dexpace.sdk.transport.okhttp.internal.TunnelGatedProxyAuthenticator
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Response as OkResponse
import org.dexpace.sdk.core.generics.Builder as SdkBuilder

/**
 * OkHttp 5.x implementation of [HttpClient] and [AsyncHttpClient].
 *
 * Synchronous calls dispatch on the caller's thread (`Call.execute`). Asynchronous calls
 * use OkHttp's `Call.enqueue` and complete the returned [CompletableFuture] from OkHttp's
 * dispatcher pool. Cancellation of that future propagates to the underlying `Call` via
 * `Call.cancel`.
 *
 * Construction:
 * - [create] — BYO factory: wrap a caller-configured [OkHttpClient] (interceptors, dispatcher,
 *   SSL, connection pool, etc. are the caller's concern). The transport derives a shallow copy
 *   (`client.newBuilder()`, sharing the dispatcher and connection pool) to apply the tunnel
 *   proxy-credential protections described below. The transport's [close] is a no-op — the caller
 *   owns the client's lifecycle.
 * - [builder] — SDK-managed config: only the knobs the SDK pipeline cares about
 *   (timeouts, proxy, followRedirects). Internally constructs an [OkHttpClient]. When the
 *   transport is built this way it owns the underlying client, so [close] shuts down its
 *   dispatcher executor, evicts its connection pool, and closes its cache (if any).
 *
 * Both [builder] and [create] keep a proxy's credentials from the origin at the far end of a
 * tunnel, whether the tunnel carries TLS or cleartext HTTP/2:
 * - A last network interceptor removes `Proxy-Authorization` from every request written on a
 *   route that tunnels (`route.requiresTunnel()`), whoever set it, so it never reaches the origin.
 *   OkHttp builds the tunnel's `CONNECT` from the route alone, so such a header authenticates no
 *   tunnel either: give a proxy credentials through [ProxyOptions] (with [builder]) or
 *   `OkHttpClient.Builder.proxyAuthenticator` (with [create]).
 * - The `proxyAuthenticator`, where there is one, answers only a proxy's challenge (to the
 *   tunnel's `CONNECT`, or on a non-tunnelling proxy route) and never an origin's 407 inside a
 *   tunnel.
 *
 * The default for `followRedirects` is `false` because the SDK pipeline already has
 * `DefaultRedirectStep`; letting OkHttp follow redirects underneath would double-handle
 * them. For the same reason an SDK-managed client disables OkHttp's
 * `retryOnConnectionFailure`, leaving the SDK pipeline as the single retry authority.
 *
 * Both transports are immutable after construction. The underlying [OkHttpClient] is
 * documented thread-safe.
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
) : HttpClient, AsyncHttpClient {
    private val requestAdapter: RequestAdapter = RequestAdapter(log, droppedHeaderLogging)
    private val responseAdapter: ResponseAdapter = ResponseAdapter(log)

    /**
     * Latches `true` on the first [close] so subsequent calls are no-ops. `AtomicBoolean`
     * keeps the latch lock-free and virtual-thread-friendly per the SDK's concurrency rules.
     */
    private val closed: AtomicBoolean = AtomicBoolean(false)

    /**
     * Synchronously executes [request] on the caller's thread. Delegates to the per-call overload
     * with [RequestOptions.EMPTY], so the configured client timeouts apply unchanged.
     */
    @Throws(IOException::class)
    override fun execute(request: Request): Response = execute(request, RequestOptions.EMPTY)

    /**
     * Synchronously executes [request] with per-call [options] on the caller's thread. When
     * [RequestOptions.timeout] is non-null it is applied as OkHttp's per-call timeout (connect +
     * write + read + handshake) for this call only, overriding the client's configured
     * `callTimeout`; a null timeout leaves the client default in force.
     *
     * OkHttp surfaces both a genuine thread interrupt and a plain timeout as an
     * `InterruptedIOException` (a `SocketTimeoutException` is one; the call-timeout path throws
     * `InterruptedIOException("timeout")`). The two are told apart by the caller thread's interrupt
     * flag: a genuine interrupt (flag set) re-asserts the flag and rethrows the
     * `InterruptedIOException` as a terminal cancellation, whereas a timeout (flag clear) surfaces
     * as a retryable [NetworkException] and does NOT set the interrupt flag.
     */
    @Throws(IOException::class)
    override fun execute(
        request: Request,
        options: RequestOptions,
    ): Response {
        val okRequest = requestAdapter.adapt(request)
        val call = client.newCall(okRequest)
        applyCallTimeout(call, options)
        val okResponse =
            try {
                call.execute()
            } catch (e: IOException) {
                throw classifyExecuteFailure(e)
            }
        // ResponseAdapter.adapt acquires the body source and constructs the SDK Response; if any
        // step throws (e.g. `Io.provider` not installed, an unparseable Content-Type) it closes
        // `okResponse` — and its live socket — before propagating, so no extra guard is needed here.
        return responseAdapter.adapt(request, okResponse)
    }

    /**
     * Maps a synchronous [execute] transport failure to the exception the caller should observe.
     *
     * OkHttp collapses a genuine thread interrupt and a plain timeout into the same exception type:
     * [SocketTimeoutException] extends [InterruptedIOException], and the call-timeout path throws
     * `InterruptedIOException("timeout")`. Message matching is fragile, so the two are told apart by
     * the caller thread's interrupt flag — a real interrupt leaves it set, whereas a timeout (a
     * per-call/read/connect deadline, or the call-timeout watchdog cancelling the call) does not, and
     * a [SocketTimeoutException] is unambiguously a timeout.
     *
     * A genuine interrupt re-asserts the flag and is surfaced as the terminal [InterruptedIOException]
     * (the retry classifier treats it as cancellation). Everything else — a timeout, or a non-interrupt
     * transport failure (connection refused, DNS failure, peer reset, TLS handshake failure) — produced
     * no response and is surfaced as the retryable [NetworkException] (itself an [IOException], so
     * existing `catch (IOException)` sites keep matching) without leaving a spurious interrupt flag,
     * matching how the JDK transport wraps its `HttpTimeoutException`.
     */
    private fun classifyExecuteFailure(e: IOException): IOException {
        if (e is InterruptedIOException && e !is SocketTimeoutException && Thread.currentThread().isInterrupted) {
            Thread.currentThread().interrupt()
            return e
        }
        return NetworkException(e.message, e)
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
                    call: Call,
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
                    call: Call,
                    e: IOException,
                ) {
                    // A cancellation that originates INSIDE OkHttp — dispatcher().cancelAll(), or an
                    // interceptor/EventListener calling call.cancel() — surfaces here as a bare
                    // IOException("Canceled") while the SDK future is still live. Wrapping that as a
                    // retryable NetworkException would have DefaultAsyncRetryStep re-send a
                    // deliberately cancelled request, so complete with a non-retryable cancellation
                    // instead: an InterruptedIOException (an IOException subtype, so catch(IOException)
                    // sites keep matching) that the retry step's interrupt carve-out treats as
                    // cancellation rather than a retryable failure. It is NOT wrapped as a
                    // NetworkException.
                    //
                    // The `!is InterruptedIOException` guard separates that genuine cancellation from a
                    // call-timeout: OkHttp's call-timeout watchdog ALSO cancels the call (so
                    // isCanceled() is true), but it wraps the failure via timeoutExit() into
                    // `InterruptedIOException("timeout")`, whereas an external cancel surfaces as a plain
                    // IOException. A timeout produced no response and must stay a retryable
                    // NetworkException — matching the sync path and the JDK transport — so it falls to
                    // the else branch along with every other no-response failure (connection/DNS/TLS
                    // error). Consumer-driven future cancellation is handled separately by call.cancel()
                    // below, after the future is already cancelled, so that exception is discarded in
                    // the race rather than observed.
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
     * `Call.timeout()` is OkHttp's per-call handle (an okio `Timeout`); setting it before dispatch
     * overrides the client's configured `callTimeout` for this call only and leaves the client
     * untouched, so a slow endpoint can widen (or a sensitive one tighten) its budget without a
     * second client. A null timeout is a no-op, keeping the client default in force.
     */
    private fun applyCallTimeout(
        call: Call,
        options: RequestOptions,
    ) {
        options.timeout?.let {
            // okio's Timeout treats 0 as "no timeout", so a positive sub-millisecond Duration would
            // truncate to 0ms via toMillis() and silently DISABLE the per-call timeout (also
            // overriding any client-configured callTimeout with infinity). Clamp to at least 1ms so
            // a sub-ms budget still yields a finite deadline. Zero/negative Durations are rejected
            // upstream at RequestOptions construction, so only the sub-ms-positive case needs
            // clamping here.
            call.timeout().timeout(maxOf(1L, it.toMillis()), TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Best-effort close on a discard path. Used when an adapted [Response] loses the race to a
     * cancelled future: the response is already being discarded, so a failure to close it has
     * nothing actionable to surface.
     */
    private fun closeQuietly(response: Response) {
        try {
            response.close()
        } catch (ignored: Throwable) {
            // Intentionally ignored: the response is already being discarded.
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
         * BYO factory: wrap a caller-configured [OkHttpClient]. The transport does not override
         * `followRedirects`, timeouts, or caller interceptors, and [close] will NOT shut down this
         * client (the caller owns its lifecycle). A shallow derived client (`client.newBuilder()`,
         * sharing the dispatcher and connection pool) appends a last network interceptor that
         * removes `Proxy-Authorization` from every request written on a route that tunnels
         * (`requiresTunnel()`), and if [client]'s `proxyAuthenticator` is not `Authenticator.NONE`,
         * gates it so it answers only a proxy's challenge (to the tunnel's `CONNECT`, or on a
         * non-tunnelling proxy route) and never an origin server's 407 inside a tunnel. Supply
         * proxy credentials via `OkHttpClient.Builder.proxyAuthenticator` (or [builder] with
         * [ProxyOptions]).
         *
         * OkHttp pools a connection under an address that compares the proxy authenticator but
         * holds no interceptor, so transports created from one [client] reuse each other's pooled
         * connections. With `Authenticator.NONE` they also reuse those of calls made on [client]
         * directly; with any other authenticator they do not, as the derived client's is the gated
         * one.
         *
         * @param droppedHeaderLogging how the transport logs a model-valid header OkHttp cannot
         *   encode and therefore drops. Defaults to [DroppedHeaderLogging.ONCE_PER_HEADER].
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            client: OkHttpClient,
            droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.ONCE_PER_HEADER,
        ): OkHttpTransport {
            val builder = client.newBuilder()
            if (client.proxyAuthenticator !== Authenticator.NONE) {
                builder.proxyAuthenticator(TunnelGatedProxyAuthenticator(client.proxyAuthenticator))
            }
            builder.addNetworkInterceptor(stripTunnelProxyAuthInterceptor)
            return OkHttpTransport(
                builder.build(),
                owned = false,
                droppedHeaderLogging = droppedHeaderLogging,
            )
        }

        /** Returns a fresh [Builder] for SDK-managed [OkHttpClient] construction. */
        @JvmStatic
        public fun builder(): Builder = Builder()

        /**
         * The last network interceptor of every client this transport builds or derives: removes
         * `Proxy-Authorization` from a request written on a route that tunnels
         * (`route.requiresTunnel()`: an HTTP proxy carrying TLS or cleartext HTTP/2), whoever set
         * it. The header applies only to the next inbound proxy (RFC 9110 §11.7.2), and inside a
         * tunnel that proxy reads only the `CONNECT`, which OkHttp writes without running
         * interceptors, so the header would reach the origin instead. On a route that does not
         * tunnel, the request reaches the party the header can address, the HTTP proxy forwarding
         * it or, with none on the route, the origin, and the header stays.
         */
        private val stripTunnelProxyAuthInterceptor: Interceptor =
            Interceptor { chain ->
                val request = chain.request()
                val tunnels = chain.connection()?.route()?.requiresTunnel() == true
                val outbound =
                    if (tunnels && request.header("Proxy-Authorization") != null) {
                        request.newBuilder().removeHeader("Proxy-Authorization").build()
                    } else {
                        request
                    }
                chain.proceed(outbound)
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
         * SDK-managed client settings this builder does not expose, such as TLS trust material
         * (`HandshakeCertificates`) or a proxy standing in for the one the JVM's default
         * `ProxySelector` names.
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
            okBuilder.addNetworkInterceptor(stripTunnelProxyAuthInterceptor)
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
            val javaType =
                when (options.type) {
                    ProxyOptions.Type.HTTP -> Proxy.Type.HTTP
                    ProxyOptions.Type.SOCKS4, ProxyOptions.Type.SOCKS5 -> Proxy.Type.SOCKS
                }
            val proxy = Proxy(javaType, options.address)
            if (options.nonProxyHosts.isEmpty() && !options.bypassAllHosts) {
                okBuilder.proxy(proxy)
            } else {
                okBuilder.proxySelector(
                    NonProxyHostSelector(options, proxy),
                )
            }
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

    /**
     * Wraps OkHttp's default [ProxySelector] semantics so non-proxy-host patterns from
     * [ProxyOptions] are honoured: hosts the [ProxyOptions] would bypass return
     * `Proxy.NO_PROXY`, everything else returns the configured proxy.
     *
     * Defined as a private nested class so the builder closure stays clean.
     */
    private class NonProxyHostSelector(
        private val options: ProxyOptions,
        private val proxy: Proxy,
    ) : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            val host = uri.host ?: return listOf(Proxy.NO_PROXY)
            return if (options.bypassesProxy(host)) {
                listOf(Proxy.NO_PROXY)
            } else {
                listOf(proxy)
            }
        }

        override fun connectFailed(
            uri: URI,
            sa: SocketAddress,
            ioe: IOException,
        ) {
            // No-op: the SDK doesn't track per-proxy failure backoff at the transport layer.
            // Connection retries are driven by the pipeline's retry step instead.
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
