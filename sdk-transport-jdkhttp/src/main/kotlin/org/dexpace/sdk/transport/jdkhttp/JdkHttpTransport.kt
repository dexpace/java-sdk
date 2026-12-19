/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import org.dexpace.sdk.core.client.AsyncHttpClient
import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.util.ProxyOptions
import org.dexpace.sdk.transport.jdkhttp.internal.RequestAdapter
import org.dexpace.sdk.transport.jdkhttp.internal.ResponseAdapter
import org.dexpace.sdk.transport.jdkhttp.internal.bridgeAsyncResponse
import org.dexpace.sdk.transport.jdkhttp.internal.mapTransportFailure
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import org.dexpace.sdk.core.generics.Builder as SdkBuilder

/**
 * `java.net.http.HttpClient` implementation of [HttpClient] and [AsyncHttpClient].
 *
 * Synchronous calls dispatch via `HttpClient.send`. Asynchronous calls use
 * `HttpClient.sendAsync` — the returned [CompletableFuture] already propagates
 * `cancel(true)` to the underlying exchange in JDK 11+, so this adapter does not need
 * an additional cancellation hook (unlike the OkHttp adapter, which has to wire
 * `future.whenComplete { call.cancel() }` manually).
 *
 * Construction:
 * - [create] — BYO factory: hand the transport a fully-configured
 *   [java.net.http.HttpClient]. The SDK does not clone or rebuild the supplied client.
 *   `responseTimeout` is captured separately because the JDK applies the per-request
 *   timeout on [java.net.http.HttpRequest.Builder.timeout], not on the client itself.
 *   The transport's [close] is a no-op for BYO-supplied clients — the caller owns the
 *   client's lifecycle.
 * - [builder] — SDK-managed config: only the knobs the SDK pipeline cares about
 *   (connect/response timeout, proxy, follow-redirects, HTTP version). Internally
 *   constructs a [java.net.http.HttpClient]. The transport owns the resulting client and
 *   will close it on [close] when the JDK runtime supports it (JDK 21+ adds
 *   [AutoCloseable] to `java.net.http.HttpClient`).
 *
 * The default for `followRedirects` is `false` because the SDK pipeline already has
 * `DefaultRedirectStep`; letting the JDK follow redirects underneath would double-handle
 * them. The default `httpVersion` is [HttpVersion.HTTP_2] — matching the JDK client's
 * own default and the SDK spec.
 *
 * **Request bodies and the JDK's own resends.** The JDK client can resend a request by itself,
 * re-reading its body. Examples:
 *  - it follows a redirect that keeps the method: 307/308, and 301/302 for methods other than
 *    POST. The JDK does this only with [Builder.followRedirects] set to `true` or a BYO client's
 *    redirect policy;
 *  - it answers an authentication challenge: a 407 from a plaintext HTTP proxy, or a 401/407
 *    handled by a BYO client's own [java.net.Authenticator];
 *  - on newer JDKs (not JDK 11), it replays a stream the server left unprocessed when it sent an
 *    HTTP/2 `GOAWAY`.
 *
 * Any body of at most 64 KiB (the copy threshold), replayable or one-shot, is copied once before
 * dispatch and the copy is resent. A replayable body above the copy threshold or of unknown length
 * is streamed again from its source. A one-shot (non-replayable) body above the copy threshold or
 * of unknown length is streamed once, straight from its source and never buffered whole, so it
 * cannot be resent: such a resend fails the call with a [NetworkException] asking for a replayable
 * body. Supply a replayable body whenever such a resend may happen.
 *
 * **JDK 11+ bytecode**. Consumers on Java 8 / 9 / 10 cannot use this module; the
 * OkHttp transport (`sdk-transport-okhttp`) covers JDK 8+ scenarios.
 *
 * Both transports are immutable after construction. The underlying
 * [java.net.http.HttpClient] is documented thread-safe.
 */
public class JdkHttpTransport private constructor(
    private val client: java.net.http.HttpClient,
    private val responseTimeout: Duration?,
    /**
     * `true` when the SDK created the underlying [java.net.http.HttpClient] via
     * [Builder.build]; `false` when the caller handed in their own client via [create].
     * Drives the close-or-no-op decision in [close] per the SDK's ownership-aware
     * lifecycle contract.
     */
    private val owned: Boolean,
    /**
     * The executor passed to [java.net.http.HttpClient.Builder.executor], when SDK-owned.
     * `null` when the JDK is using its default internal executor (which the JDK manages
     * itself) or when the transport was built via the BYO [create] factory. Only this
     * field's executor — if any — is shut down by [close]; user-supplied executors are
     * left untouched.
     */
    private val ownedExecutor: ExecutorService?,
    droppedHeaderLogging: DroppedHeaderLogging,
) : HttpClient, AsyncHttpClient {
    private val log: ClientLogger = ClientLogger("org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport")
    private val requestAdapter: RequestAdapter = RequestAdapter(log, droppedHeaderLogging)
    private val responseAdapter: ResponseAdapter = ResponseAdapter(log)

    /**
     * Latches `true` on the first [close] so subsequent calls are no-ops. `AtomicBoolean`
     * keeps the latch lock-free and virtual-thread-friendly per the SDK's concurrency rules.
     */
    private val closed: AtomicBoolean = AtomicBoolean(false)

    /**
     * Synchronously executes [request] on the caller's thread. Delegates to the per-call overload
     * with [RequestOptions.EMPTY], so the configured [responseTimeout] applies unchanged.
     */
    @Throws(IOException::class)
    override fun execute(request: Request): Response = execute(request, RequestOptions.EMPTY)

    /**
     * Synchronously executes [request] with per-call [options] on the caller's thread. When
     * [RequestOptions.timeout] is non-null it replaces the configured [responseTimeout] on this
     * request's [java.net.http.HttpRequest.Builder.timeout] for this call only; a null timeout
     * keeps the configured default. Honours `Thread.interrupt` via [InterruptedIOException]: the
     * JDK client surfaces a thread-interrupt mid-call as a wrapped [InterruptedException]; the
     * adapter unwraps that, re-asserts the thread interrupt status, and rethrows as
     * [InterruptedIOException] so callers see a consistent interrupt surface.
     *
     * Throws [IllegalArgumentException], before anything is sent, for a request the JDK client
     * cannot carry: a `CONNECT` request, or a URL that `java.net.URI` rejects or that has a scheme
     * other than http or https or no host. The message names such a URL only redacted, and no
     * native cause is attached.
     */
    @Throws(IOException::class)
    override fun execute(
        request: Request,
        options: RequestOptions,
    ): Response {
        val jdkRequest = requestAdapter.adapt(request, effectiveTimeout(options))
        // The dispatch is guarded on its own so only a `client.send` failure maps onto the
        // transport-error contract — a later `responseAdapter.adapt` failure keeps its own type.
        val jdkResponse: HttpResponse<InputStream> =
            try {
                client.send(jdkRequest, HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: InterruptedException) {
                // `HttpClient.send` declares `InterruptedException` — the JDK throws it when the
                // calling thread is interrupted mid-call. Re-assert the interrupt flag so the
                // caller's surrounding code can observe interrupt status, then surface as the
                // SDK's documented `InterruptedIOException`.
                Thread.currentThread().interrupt()
                val wrapped = InterruptedIOException("interrupted while waiting for response")
                wrapped.initCause(e)
                throw wrapped
            } catch (e: SocketTimeoutException) {
                // `SocketTimeoutException` extends `InterruptedIOException`, but a response/read
                // timeout is a retryable transport failure, not a thread interrupt. Letting it fall
                // into the `InterruptedIOException` branch below would spuriously set the caller's
                // interrupt flag. Classify it exactly like a generic transport IOException so it
                // surfaces as a retryable `NetworkException`, matching the retry steps' carve-out
                // (`is InterruptedIOException && !is SocketTimeoutException`, treating a socket
                // timeout as a retryable timeout). This catch must precede the
                // `InterruptedIOException` one to stay reachable, since it is a subtype.
                throw NetworkException(e.message, e)
            } catch (e: InterruptedIOException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (e: IOException) {
                // A non-interrupt transport failure — connect refused, DNS lookup failure, peer
                // reset, TLS handshake failure, a non-interrupt (Http)timeout — produced no
                // response. Surface it as the SDK's NetworkException; because that is itself an
                // IOException, existing `catch (IOException)` sites keep matching while the retry
                // classifier now sees the retryable transport-failure contract. The two interrupt
                // branches above run first, so an interrupt-derived failure is never wrapped here.
                throw NetworkException(e.message, e)
            }
        return responseAdapter.adapt(request, jdkResponse)
    }

    /**
     * Asynchronously executes [request]. Returns a [CompletableFuture] that completes with
     * the [Response] on success or completes exceptionally with the transport failure on
     * error — including a request-adaptation failure (the [IllegalArgumentException] `execute`
     * throws), which runs on the calling thread but is delivered through the future rather than
     * thrown synchronously.
     *
     * Cancelling the returned future cancels the underlying JDK exchange, and a response that
     * arrives in the cancellation race window is closed so its connection is not leaked (see
     * [bridgeAsyncResponse]). The intermediate `thenApply`-style future the JDK hands back does
     * not propagate cancellation to the `sendAsync` exchange on its own, so the bridge wires that
     * through explicitly. Consumers should still call `Response.close()` on success-path
     * completions to release the body's connection back to the pool. Delegates to the per-call
     * overload with [RequestOptions.EMPTY], so the configured [responseTimeout] applies unchanged.
     */
    override fun executeAsync(request: Request): CompletableFuture<Response> =
        executeAsync(request, RequestOptions.EMPTY)

    /**
     * Asynchronously executes [request] with per-call [options]. When [RequestOptions.timeout] is
     * non-null it replaces the configured [responseTimeout] on this request's per-request timeout
     * for this call only; a null timeout keeps the configured default. Otherwise identical to
     * [executeAsync]: the returned future completes with the [Response] or the transport failure,
     * and cancelling it cancels the underlying JDK exchange.
     */
    override fun executeAsync(
        request: Request,
        options: RequestOptions,
    ): CompletableFuture<Response> {
        // Held outside the try so the catch can release the JDK exchange if dispatch succeeded but a
        // later step threw (see the catch). Null until `sendAsync` returns: a throw at or before
        // dispatch leaves nothing to clean up.
        var inFlight: CompletableFuture<HttpResponse<InputStream>>? = null
        return try {
            val jdkRequest = requestAdapter.adapt(request, effectiveTimeout(options))
            // `sendAsync` is inside the guard too. Its contract does not promise that every failure
            // is delivered through the returned future: the JDK's own Javadoc permits a synchronous
            // `IllegalArgumentException` for a request it rejects, and a custom or future
            // `HttpClient` is free to throw on the caller's thread instead of returning a failed
            // future. Guarding the dispatch keeps the error-delivery contract documented above
            // intact whichever way a failure surfaces. (Today's stock JDK client packages such
            // failures into an already-failed future — e.g. on a closed client — which the bridge
            // propagates and so never reaches this catch; the guard is for the throwing case.)
            inFlight = client.sendAsync(jdkRequest, HttpResponse.BodyHandlers.ofInputStream())
            // `mapTransportFailure` maps a non-interrupt transport IOException delivered through the
            // exchange future onto the SDK's NetworkException contract (interrupt-derived failures
            // pass through untouched), mirroring the sync `execute` path.
            bridgeAsyncResponse(inFlight, ::mapTransportFailure) { jdkResponse ->
                responseAdapter.adapt(request, jdkResponse)
            }
        } catch (e: Exception) {
            // The async contract is that errors arrive through the returned future. The dispatch
            // path above runs on the caller's thread and can throw — request adaptation rejecting a
            // CONNECT request, a synchronous `sendAsync` rejection, or an unexpected adapter bug
            // such as an NPE — so route any of these into a failed future instead of throwing
            // synchronously where a future-composing caller's .exceptionally/.handle would never
            // observe it. The breadth is intentional: catching `Exception` (not `RuntimeException`)
            // keeps a future adapter step's checked exception on the future too. Only `Error` (OOM
            // and other JVM-fatal conditions) is left to propagate up the caller's stack rather
            // than be packaged into a future that may never be awaited.
            //
            // If `sendAsync` already returned an in-flight exchange, the only way control reaches
            // here is `bridgeAsyncResponse` throwing before it wired that future's cancellation
            // propagation — its result is never returned, so cancel the exchange directly to release
            // its connection rather than leak it on a future nothing will await. The cancel is a
            // no-op when `inFlight` is null (the throw happened at or before dispatch).
            inFlight?.cancel(true)
            CompletableFuture.failedFuture<Response>(e)
        }
    }

    /**
     * The per-request timeout to apply for this call: [RequestOptions.timeout] when the caller
     * supplied one, otherwise the transport's configured [responseTimeout] (which may itself be
     * null, i.e. no per-request timeout). The JDK client has no global response-timeout knob, so
     * the resolved value is handed to [RequestAdapter.adapt] and set via
     * [java.net.http.HttpRequest.Builder.timeout].
     */
    private fun effectiveTimeout(options: RequestOptions): Duration? = options.timeout ?: responseTimeout

    /**
     * Releases SDK-owned JDK HTTP resources. When this transport was built via [builder]:
     *
     *  1. The underlying [java.net.http.HttpClient] is closed when the JDK runtime exposes
     *     [AutoCloseable] on it. The interface was added in JDK 21 (JEP 461) along with
     *     `shutdown()` / `shutdownNow()` / `awaitTermination`; on JDK 11–20 the JDK client
     *     has no public close hook, so the close is skipped (the client's internal selector
     *     and daemon executor are released by the GC when the transport reference is
     *     dropped).
     *  2. Any [ExecutorService] the SDK created and passed to the JDK client builder is
     *     shut down. Today the [Builder] does not expose an executor knob, so this branch
     *     is unreachable from public API; the field is wired in advance so a future
     *     `Builder.executor(...)` addition can opt in without changing the close contract.
     *
     * When the caller supplied the [java.net.http.HttpClient] via [create] this method is a
     * no-op: the caller owns the client's lifecycle and may continue using it after the
     * transport is closed.
     *
     * Idempotent — repeated calls latch on the first invocation. Interrupt-safe — the close
     * path uses non-blocking shutdown semantics so `Thread.interrupt()` is preserved as-is.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        if (!owned) {
            return
        }
        // `java.net.http.HttpClient` became `AutoCloseable` in JDK 21 (JEP 461). The
        // `is AutoCloseable` check emits an `instanceof` bytecode that is valid on JDK 11
        // (where it always evaluates `false`) and on JDK 21+ (where the interface is
        // present). This keeps the module compilable on Java 11 while still releasing
        // resources promptly when the runtime supports it.
        val closeableClient: AutoCloseable? = client as? AutoCloseable
        if (closeableClient != null) {
            try {
                closeableClient.close()
            } catch (e: RuntimeException) {
                log.atWarning()
                    .event("jdkhttp.close.client.failed")
                    .cause(e)
                    .log("java.net.http.HttpClient close failed")
            }
        }
        ownedExecutor?.let { exec ->
            try {
                exec.shutdown()
            } catch (e: SecurityException) {
                log.atWarning()
                    .event("jdkhttp.close.executor.shutdown.denied")
                    .cause(e)
                    .log("JDK transport executor refused shutdown")
            }
        }
    }

    public companion object {
        /**
         * BYO factory: wrap a fully-configured [java.net.http.HttpClient]. The supplied
         * client is used verbatim — the SDK does not override connect timeout, redirect
         * policy, version, or executor, and [close] will NOT shut down this client (the
         * caller owns its lifecycle).
         *
         * [responseTimeout], when non-`null`, is applied to every outgoing request via
         * [java.net.http.HttpRequest.Builder.timeout] — the JDK client does not expose a
         * global response-timeout knob. Defaults to `null` (no per-request timeout).
         *
         * If the client's redirect policy is not `NEVER`, or it has its own
         * [java.net.Authenticator], the JDK may resend a request by itself: on a redirect that keeps
         * the method, or on a 401/407 its authenticator answers. A one-shot request body above the
         * copy threshold or of unknown length cannot be resent, so such a call fails with a
         * [NetworkException]; supply a replayable body (see the class documentation).
         *
         * **Proxy authentication stays the caller's.** The client asks its own
         * [java.net.Authenticator] about every 401 and 407 it receives, so one holding proxy
         * credentials should return them only when `getRequestorType()` is `PROXY`, as the one
         * [Builder.proxy] installs does: one that answers a `SERVER` request too sends them to any
         * origin that answers 401, as `Authorization`. With any authenticator, the client also
         * fails a Basic 401 it leaves unanswered and, on JDK 17 and 21, drops the request's own
         * `Authorization` (#562). The client sends `Proxy-Authorization` to no origin: not for a
         * 407 an origin returns inside a tunnel, which it asks the authenticator about as a `PROXY`
         * request and then re-sends without the header, nor when a request carries the header
         * itself, which the client puts on the tunnel's `CONNECT` (in a scheme
         * `jdk.http.auth.tunneling.disabledSchemes` allows) or on the request a plain proxy
         * forwards.
         *
         * @param droppedHeaderLogging how the transport logs a model-valid header the JDK client
         *   cannot encode and therefore drops. Defaults to [DroppedHeaderLogging.ONCE_PER_HEADER].
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            client: java.net.http.HttpClient,
            responseTimeout: Duration? = null,
            droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.ONCE_PER_HEADER,
        ): JdkHttpTransport =
            JdkHttpTransport(
                client,
                responseTimeout,
                owned = false,
                ownedExecutor = null,
                droppedHeaderLogging = droppedHeaderLogging,
            )

        /** Returns a fresh [Builder] for SDK-managed [java.net.http.HttpClient] construction. */
        @JvmStatic
        public fun builder(): Builder = Builder()

        /**
         * Default per-request response timeout in seconds. Matches the SDK spec
         * (`docs/superpowers/specs/2026-05-14-transport-layer-design.md` — Configuration
         * defaults table). 30 s is a comfortable upper bound for a single response-headers
         * round-trip; long-poll consumers should override via [Builder.responseTimeout].
         *
         * Internal because callers should rely on [Builder]'s default rather than reading
         * this value out — the constant is only public-to-the-Builder for the default
         * assignment.
         */
        internal const val DEFAULT_RESPONSE_TIMEOUT_SECONDS: Long = 30L

        /**
         * Default connect timeout in seconds applied when the [Builder] is used without
         * an explicit [Builder.connectTimeout] call. 10 s covers most real-world TCP + TLS
         * handshake latencies while keeping test feedback tight on dead ports.
         *
         * Internal for the same reason as [DEFAULT_RESPONSE_TIMEOUT_SECONDS] — callers rely
         * on the [Builder]'s default rather than reading this constant.
         */
        internal const val DEFAULT_CONNECT_TIMEOUT_SECONDS: Long = 10L
    }

    /**
     * HTTP protocol version requested for outgoing exchanges. Maps onto the JDK's
     * [java.net.http.HttpClient.Version]:
     *
     *  - [HTTP_1_1] → `Version.HTTP_1_1` (plaintext or TLS).
     *  - [HTTP_2] → `Version.HTTP_2` (negotiated via ALPN on TLS; falls back to HTTP/1.1
     *    when the server doesn't advertise `h2`).
     *
     * Default in the [Builder] is [HTTP_2], matching the JDK client's own default.
     */
    public enum class HttpVersion { HTTP_1_1, HTTP_2 }

    /**
     * Builder for [JdkHttpTransport]. The knobs exposed here are the subset of
     * `java.net.http.HttpClient.Builder` that the SDK pipeline understands; for anything
     * else (custom SSLContext, executor, authenticator, cookie handler) construct a
     * [java.net.http.HttpClient] directly and pass it to [JdkHttpTransport.create].
     *
     * Defaults:
     *  - `connectTimeout`: 10 seconds (TCP + TLS handshake budget). Pass `null` to
     *    `connectTimeout(null)` to disable and fall back to the JDK platform default.
     *  - `responseTimeout`: 30 seconds (applied per-request).
     *  - `proxy`: none.
     *  - `followRedirects`: `false` (SDK has `DefaultRedirectStep`).
     *  - `httpVersion`: [HttpVersion.HTTP_2].
     */
    public class Builder internal constructor() : SdkBuilder<JdkHttpTransport> {
        private val log: ClientLogger = ClientLogger("org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport.Builder")
        private var connectTimeout: Duration? = Duration.ofSeconds(DEFAULT_CONNECT_TIMEOUT_SECONDS)
        private var responseTimeout: Duration? = Duration.ofSeconds(DEFAULT_RESPONSE_TIMEOUT_SECONDS)
        private var proxy: ProxyOptions? = null
        private var followRedirects: Boolean = false
        private var httpVersion: HttpVersion = HttpVersion.HTTP_2
        private var droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.ONCE_PER_HEADER

        /**
         * Sets the connect timeout (TCP + TLS handshake). Pass `null` to disable the
         * timeout and fall back to the JDK's platform default (effectively infinite).
         */
        public fun connectTimeout(d: Duration?): Builder =
            apply {
                this.connectTimeout = d
            }

        /**
         * Sets the per-request response timeout. Applied via
         * [java.net.http.HttpRequest.Builder.timeout] on every outgoing request — the JDK
         * client itself does not differentiate between connect/read/write timeouts.
         */
        public fun responseTimeout(d: Duration): Builder =
            apply {
                this.responseTimeout = d
            }

        /**
         * Configures the proxy. Pass `null` to clear a previously-set proxy.
         *
         * With credentials on a plaintext HTTP proxy, the JDK answers the proxy's 407 by resending
         * the request itself. A one-shot request body above the copy threshold or of unknown length
         * cannot be resent, so that call fails; supply a replayable body (see the class
         * documentation).
         */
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
         *
         * If the resolved proxy carries Basic credentials, note the HTTPS CONNECT-tunnel caveat
         * documented on [applyProxy]: the JDK client does not send Basic proxy credentials on an
         * HTTPS tunnel unless `jdk.http.auth.tunneling.disabledSchemes` is cleared. The one-shot
         * body caveat on [proxy] applies too: on a plaintext HTTP proxy with credentials, the JDK
         * answers a 407 by resending the request, which a one-shot body above the copy threshold or
         * of unknown length cannot survive.
         */
        public fun proxyFromEnvironment(): Builder =
            apply {
                ProxyOptions.fromEnvironment()?.let { this.proxy = it }
            }

        /**
         * Whether the JDK should follow 3xx redirects automatically. `true` →
         * [java.net.http.HttpClient.Redirect.NORMAL]; `false` (default) →
         * [java.net.http.HttpClient.Redirect.NEVER]. Defaults to `false` because the SDK
         * pipeline owns redirect handling via `DefaultRedirectStep`.
         *
         * With `true`, a redirect that keeps the method (307/308, and 301/302 for methods other
         * than POST) makes the JDK re-send the request body itself. A one-shot request body above
         * the copy threshold or of unknown length cannot be re-sent, so such a call fails with a
         * [NetworkException]. Supply a replayable body, or leave redirects to the SDK's
         * `DefaultRedirectStep` (see the class documentation).
         */
        public fun followRedirects(enabled: Boolean): Builder =
            apply {
                this.followRedirects = enabled
            }

        /**
         * Selects the HTTP protocol version for outgoing exchanges. Defaults to
         * [HttpVersion.HTTP_2]; falls back to HTTP/1.1 automatically when ALPN negotiation
         * with the server fails.
         */
        public fun httpVersion(v: HttpVersion): Builder =
            apply {
                this.httpVersion = v
            }

        /**
         * How the transport logs a model-valid header the JDK client cannot encode and therefore
         * drops (e.g. a name with an interior space). Defaults to
         * [DroppedHeaderLogging.ONCE_PER_HEADER] — one `WARN` the first time each such header is
         * seen, the rest at verbose.
         */
        public fun droppedHeaderLogging(policy: DroppedHeaderLogging): Builder =
            apply {
                this.droppedHeaderLogging = policy
            }

        /**
         * Builds a [JdkHttpTransport]. The underlying [java.net.http.HttpClient] is created
         * with the knobs configured above; unconfigured knobs fall through to the JDK's
         * library defaults. The transport owns the resulting client, so
         * [JdkHttpTransport.close] will release it on JDK 21+ (where the JDK client gained
         * [AutoCloseable]) and is a no-op on JDK 11–20 (where the JDK client has no public
         * close hook).
         */
        override fun build(): JdkHttpTransport {
            val clientBuilder = java.net.http.HttpClient.newBuilder()
            connectTimeout?.let { clientBuilder.connectTimeout(it) }
            clientBuilder.followRedirects(
                if (followRedirects) {
                    java.net.http.HttpClient.Redirect.NORMAL
                } else {
                    java.net.http.HttpClient.Redirect.NEVER
                },
            )
            clientBuilder.version(
                when (httpVersion) {
                    HttpVersion.HTTP_2 -> java.net.http.HttpClient.Version.HTTP_2
                    HttpVersion.HTTP_1_1 -> java.net.http.HttpClient.Version.HTTP_1_1
                },
            )
            proxy?.let { applyProxy(clientBuilder, it) }
            // No SDK-owned executor today — the JDK client uses its internal cached daemon
            // executor when one isn't supplied via `Builder.executor`. When the Builder
            // exposes an executor knob in the future, capture it here and pass it through
            // to the [JdkHttpTransport] constructor so [close] can shut it down.
            return JdkHttpTransport(
                clientBuilder.build(),
                responseTimeout,
                owned = true,
                ownedExecutor = null,
                droppedHeaderLogging = droppedHeaderLogging,
            )
        }

        /**
         * Wires the SDK's [ProxyOptions] into the JDK client builder. Three concerns:
         *  1. The proxy type maps onto [java.net.Proxy.Type]. The JDK client supports HTTP
         *     proxies natively; SOCKS proxies route through `java.net.Socket` for the
         *     low-level connect, but the JDK client cannot accept a SOCKS proxy on its own
         *     builder. For SOCKS, configure a [java.net.ProxySelector] system-wide and
         *     leave [ProxyOptions.type] as HTTP from the SDK builder. This adapter silently
         *     returns without applying SOCKS — it does not throw, so callers who pass SOCKS
         *     via this builder see direct connections, not failures.
         *  2. Non-proxy hosts are honoured via a [ProxySelector] subclass that returns
         *     `Proxy.NO_PROXY` for matching hosts and the configured proxy otherwise.
         *  3. Credentials (when present) are wired through a process-scoped
         *     [ProxyAuthenticator]. The JDK client picks up this authenticator at request
         *     time; it answers **only** proxy (407) challenges whose host/port match the
         *     configured proxy, returning `null` for origin-server (401) challenges so the
         *     proxy credentials never leak to an origin host. The `java.net.http` client's
         *     built-in handling of a registered `Authenticator` covers the **Basic** scheme
         *     only — this transport does **not** perform Digest proxy authentication.
         *
         * **Basic proxy auth over an HTTPS CONNECT tunnel is disabled by default.** For an HTTPS
         * origin the JDK client establishes the proxy via a `CONNECT` tunnel, and since the fix for
         * JDK-8168839 the `java.net.http` client refuses to send Basic proxy credentials on that
         * tunnel — the `jdk.http.auth.tunneling.disabledSchemes` system property defaults to
         * `Basic`. So a [ProxyOptions.username] / [ProxyOptions.password] Basic credential that works
         * for a plaintext-HTTP origin (where the proxy is used as a forward proxy, not a tunnel)
         * is silently NOT sent for an `https://` origin, and the proxy answers `407`. This diverges
         * from the OkHttp transport, which sends Basic proxy credentials on HTTPS tunnels. To opt
         * back in, launch the JVM with `-Djdk.http.auth.tunneling.disabledSchemes=` (empty value)
         * — set it as an early startup property, since the JDK reads it once. Credentials are
         * deliberately never logged.
         *
         * A configured [ProxyOptions.challengeHandler] is **not** honoured by this transport:
         * `java.net.http.HttpClient` exposes no per-407 hook through which a custom
         * `ChallengeHandler` (e.g. Digest) could be invoked, so the handler is dropped with a
         * loud warning rather than silently ignored. Proxy authentication falls back to Basic
         * auth derived from [ProxyOptions.username] / [ProxyOptions.password] via
         * [ProxyAuthenticator]. To authenticate against a Digest-only proxy, pass a
         * pre-configured `java.net.http.HttpClient` carrying your own `Authenticator` to
         * [create]; the SDK uses that client as-is.
         */
        private fun applyProxy(
            clientBuilder: java.net.http.HttpClient.Builder,
            options: ProxyOptions,
        ) {
            if (options.challengeHandler != null) {
                log.atWarning()
                    .event("proxy.auth.challenge_handler.unsupported")
                    .log(
                        "ProxyOptions.challengeHandler is set but the JDK transport cannot invoke a " +
                            "custom ChallengeHandler: java.net.http.HttpClient exposes no per-407 hook. " +
                            "The handler is ignored; proxy auth falls back to Basic auth derived from " +
                            "ProxyOptions.username / ProxyOptions.password. For Digest proxy auth, pass a " +
                            "pre-configured java.net.http.HttpClient with your own Authenticator to create().",
                    )
            }
            if (options.type != ProxyOptions.Type.HTTP) {
                // SOCKS via the JDK client builder is not supported; silently return without
                // applying. See KDoc above for the system-wide workaround.
                return
            }
            val proxy = Proxy(Proxy.Type.HTTP, options.address)
            val selector =
                if (options.nonProxyHosts.isEmpty() && !options.bypassAllHosts) {
                    ProxySelector.of(options.address)
                } else {
                    NonProxyHostSelector(options, proxy)
                }
            clientBuilder.proxy(selector)
            val user = options.username
            val pass = options.password
            if (user != null && pass != null) {
                clientBuilder.authenticator(ProxyAuthenticator(options.address, user, pass))
            }
        }
    }

    /**
     * Process-scoped [Authenticator] that answers **only** proxy (407) challenges with the
     * configured proxy credentials. The JDK invokes the installed authenticator for both
     * `PROXY` (407) and `SERVER` (401) challenges; returning the proxy credentials for a
     * `SERVER` challenge would leak them to any origin host that emits a 401, so this
     * authenticator returns `null` for every non-proxy challenge — letting origin 401s fall
     * through to the SDK's own auth handling unanswered.
     *
     * The match is tightened further: the credentials are returned only when the challenging
     * host and port also match the configured proxy address, so a second proxy in the chain
     * (or a CONNECT tunnel to a different proxy) never receives these credentials either.
     *
     * The proxy password is held as a defensive copy and never logged.
     *
     * `internal` (not `private`) only so the module's own unit test can exercise the
     * proxy-vs-origin challenge discrimination directly; it is not part of the public API.
     */
    internal class ProxyAuthenticator(
        private val proxyAddress: InetSocketAddress,
        private val username: String,
        password: String,
    ) : Authenticator() {
        private val password: CharArray = password.toCharArray()

        override fun getPasswordAuthentication(): PasswordAuthentication? {
            if (requestorType != RequestorType.PROXY) {
                // Origin-server (401) challenge — never answer with proxy credentials.
                return null
            }
            val host = requestingHost
            val port = requestingPort
            val proxyHost = proxyAddress.hostString
            if (host != null && proxyHost != null && !host.equals(proxyHost, ignoreCase = true)) {
                return null
            }
            if (port != -1 && port != proxyAddress.port) {
                return null
            }
            return PasswordAuthentication(username, password.copyOf())
        }
    }

    /**
     * Wraps the JDK client's default proxy-selector semantics so non-proxy-host patterns
     * from [ProxyOptions] are honoured: hosts the [ProxyOptions] would bypass return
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
