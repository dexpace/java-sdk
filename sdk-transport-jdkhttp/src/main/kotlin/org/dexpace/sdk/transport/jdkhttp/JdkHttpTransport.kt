/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.client.RetryClassifiable
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.internal.ResponseAssembly
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.toPositiveMillis
import org.dexpace.sdk.transport.jdkhttp.internal.DrainOnCloseBodySubscriber
import org.dexpace.sdk.transport.jdkhttp.internal.JdkExchange
import org.dexpace.sdk.transport.jdkhttp.internal.JdkRequestBodyAdapter
import org.dexpace.sdk.transport.jdkhttp.internal.NATIVE_CANCEL_MIN_JDK
import org.dexpace.sdk.transport.jdkhttp.internal.RequestAdapter
import org.dexpace.sdk.transport.jdkhttp.internal.ResponseAdapter
import org.dexpace.sdk.transport.jdkhttp.internal.bridgeAsyncResponse
import org.dexpace.sdk.transport.jdkhttp.internal.classifyExecutionFailure
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.URL
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * `java.net.http.HttpClient` implementation of [HttpTransport].
 *
 * Both [execute] and [executeAsync] run over `HttpClient.sendAsync`. On JDK 16 and later,
 * cancelling the call cancels the in-flight `sendAsync` future natively; on JDK 11–15, `sendAsync`
 * cancellation does not abort the underlying exchange and cancelling the future first would drop
 * any late-arriving response, so the transport leaves the native future uncancelled and closes the
 * late response on arrival via `whenComplete` (#243, TRANSPORT-36). Once headers have arrived, the
 * single per-attempt abort hook closes the response body `InputStream` directly on every JDK so
 * stalled body reads unblock promptly (SD-32).
 *
 * **Waiting for headers.** `sendAsync` completes its future on `ForkJoinPool.commonPool()`, and so does
 * the stage of [executeAsync]. [execute] instead waits on a future of its own that the client completes
 * on its own thread as the headers arrive, so blocking calls finish while the application keeps that
 * pool busy, as when a parallel stream makes them on the pool's own threads. A failure before the
 * headers, such as a refused connection, still arrives through the pool: with none of its threads free,
 * a blocking call reports one only when its wait for the headers ends. From JDK 16 the transport bounds
 * that wait itself, cancelling the exchange when it ends, because from JDK 26 `HttpRequest.timeout` also
 * bounds the body read (TRANSPORT-31); on JDK 11–15 it sets that timeout, which there is all that closes
 * the connection of an unanswered request. A response timeout includes sending the request body only on
 * JDK 11–15; see [Builder.responseTimeout].
 *
 * **Closing a response early.** The JDK client closes the connection of a body it is told to stop reading.
 * So that a call which reads only the status keeps its connection, closing a response whose body has not
 * ended lets the client read on for up to 100 ms and 128 KiB, on its own threads, before it is told to
 * stop: a short body ends in that time. `close` itself does not wait, but the server of a long stream sees
 * it end that much later.
 *
 * Construction:
 * - [create] — BYO factory: wrap a caller-supplied [java.net.http.HttpClient]. [close] is a no-op
 *   because the caller owns the client's lifecycle.
 * - [builder] — SDK-managed config: constructs and owns a [java.net.http.HttpClient], which [close]
 *   shuts down on JDK 21+.
 *
 * **Request bodies and the JDK's own resends.** Any body of at most 64 KiB is copied once before
 * dispatch; replayable bodies above that threshold stream fresh on each subscription; one-shot
 * bodies above that threshold cannot be resent and fail with a [NetworkException] if the JDK
 * attempts a native resend (such as a plaintext-proxy 407 or an HTTP/2 `GOAWAY`). On both paths,
 * a known-length body whose written byte count disagrees with its declared length fails with a
 * non-retryable [NetworkException] (callers see a non-retryable `TransportException`), and any
 * non-[IOException] thrown by the body's own `writeTo` propagates unchanged (TRANSPORT-18).
 *
 * **Native re-sends.** `java.net.http.HttpClient` performs several retries with no per-client
 * switch (TRANSPORT-2): a failed TCP connect (`ConnectException`) is retried at most once across
 * JDK 11–27 (disabled JVM-wide via `-Djdk.httpclient.disableRetryConnect=true`); an expired pooled
 * connection (`ConnectionExpiredException`) is retried on idempotent methods (`GET`/`HEAD`, or all
 * methods when `-Djdk.httpclient.enableAllMethodRetry=true`) at most once on JDK 11–21 and up to
 * `jdk.httpclient.redirects.retrylimit` (default 5 attempts) on JDK 27; HTTP/2 unprocessed
 * requests (`isUnprocessedByPeer`, such as `GOAWAY`/`REFUSED_STREAM`) are retried for any method
 * from JDK 17 onward, at most once on JDK 17–21 and up to `jdk.httpclient.redirects.retrylimit`
 * (default 5 attempts) on JDK 27; and JDK 27 additionally retries HTTP/2 `StreamLimitException` up
 * to `jdk.httpclient.retryOnStreamlimit` (default 5).
 *
 * **Uploads an HTTP/2 server answers early.** The client returns a response only once it has sent the
 * whole request body or the server has ended the stream. JDK 11's client, and that of older updates of 17
 * (such as 17.0.9), never returns the second kind: a 401 or 413 sent before a body of more than 64 KiB was
 * read ends the call there only when its response timeout or deadline passes.
 *
 * **JDK 11+ bytecode.** Consumers on Java 8 / 9 / 10 cannot use this module; `sdk-transport-okhttp`
 * covers JDK 8+.
 *
 * Immutable after construction and thread-safe.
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
     * `null` when the JDK is using its default internal executor or when built via [create].
     */
    private val ownedExecutor: ExecutorService?,
    droppedHeaderLogging: DroppedHeaderLogging,
    readTimeoutNanos: Long,
) : HttpTransport {
    private val log = ClientLogger("org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport")
    private val requestAdapter = RequestAdapter(log, droppedHeaderLogging)
    private val readTimeoutScheduler: ScheduledThreadPoolExecutor? =
        if (readTimeoutNanos > 0L) createReadTimeoutScheduler() else null
    private val responseAdapter = ResponseAdapter(log, readTimeoutNanos, readTimeoutScheduler)
    private val supportsNativeCancel: Boolean = Runtime.version().feature() >= NATIVE_CANCEL_MIN_JDK

    /**
     * Latches `true` on the first [close] so subsequent calls are no-ops.
     */
    private val closed = AtomicBoolean(false)

    /**
     * Executes a single HTTP exchange for [request] under [call] over `client.sendAsync`, awaiting
     * headers interruptibly for the smaller of `call.remainingTime()` and the response timeout, and
     * classifying failures via [TransportFailures] (SD-32).
     */
    @Throws(IOException::class)
    override fun execute(
        request: Request,
        call: Call,
    ): Response {
        TransportFailures.checkBeforeSend(call)
        val headersTimeout = effectiveHeadersTimeout(call.remainingTime(), responseTimeout)
        val jdkRequest = adaptRequestForCall(request, call, headersTimeout, async = false)
        val exchange = JdkExchange(jdkRequest, supportsNativeCancel)
        exchange.send(client)
        val abortHook = Runnable { exchange.abort(CancellationException()) }
        call.onAbort(abortHook)
        val adapted = responseAdapter.adapt(request, awaitResponseHeaders(exchange, headersTimeout, call))
        return ResponseAssembly.attachAbortHook(adapted, call, abortHook)
    }

    /**
     * Starts a non-blocking HTTP exchange for [request] under [call] over `client.sendAsync` and
     * returns a [CompletionStage] completing with the adapted [Response] or classified failure
     * (SD-32). Never throws synchronously except for fatal [Error]s (TRANSPORT-21).
     */
    override fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response> {
        var inFlight: CompletableFuture<HttpResponse<InputStream>>? = null
        return try {
            TransportFailures.checkBeforeSendAsync(call)
            val headersTimeout = effectiveHeadersTimeout(call.remainingTime(), responseTimeout)
            val jdkRequest = adaptRequestForCall(request, call, headersTimeout, async = true)
            val headersWait = CompletableFuture<Unit>()
            val sent =
                client.sendAsync(jdkRequest) { _ ->
                    headersWait.complete(Unit)
                    DrainOnCloseBodySubscriber()
                }
            inFlight = sent
            val abortHook = createAbortHook(inFlight)
            val bridged =
                bridgeAsyncResponse(inFlight, call, supportsNativeCancel) { jdkResponse ->
                    ResponseAssembly.attachAbortHook(responseAdapter.adapt(request, jdkResponse), call, abortHook)
                }
            // Added after the bridge, so it runs before the bridge does, and the caller's continuations.
            sent.whenComplete { response, _ ->
                JdkRequestBodyAdapter.release(jdkRequest, hasResponse = response != null)
            }
            call.onAbort {
                abortHook.run()
                bridged.completeExceptionally(TransportFailures.classifyAsync(IOException("Call cancelled"), call))
            }
            if (headersTimeout != null && supportsNativeCancel) {
                // A failure or a cancel before the headers ends the wait too.
                bridged.whenComplete { _, _ -> headersWait.complete(Unit) }
                scheduleHeadersTimeout(jdkRequest, headersWait, headersTimeout, bridged, sent, call)
            }
            bridged
        } catch (e: Exception) {
            if (inFlight != null) {
                abandonInFlight(inFlight)
            }
            CompletableFuture.failedFuture<Response>(e)
        }
    }

    /**
     * Fails [bridged] and cancels [inFlight] when [headersTimeout], and what [remainingHeadersTimeout] adds to it, passes before
     * [headersWait] completes. The failure is delivered on the pool `sendAsync` delivers on, not on the JDK's one
     * timer thread, where a caller's blocking continuation would hold up every other timer.
     */
    private fun scheduleHeadersTimeout(
        jdkRequest: HttpRequest,
        headersWait: CompletableFuture<Unit>,
        headersTimeout: Duration,
        bridged: CompletableFuture<Response>,
        inFlight: CompletableFuture<HttpResponse<InputStream>>,
        call: Call,
    ) {
        // Completed, never cancelled: on older JDKs, such as 17.0.9, a future that ends in an exception leaves its
        // timer queued until it is due.
        val timer = CompletableFuture<Boolean>()
        timer.thenAccept { hasPassed ->
            if (hasPassed) {
                CompletableFuture.runAsync {
                    val left = remainingHeadersTimeout(jdkRequest, call)
                    if (left != null) {
                        scheduleHeadersTimeout(jdkRequest, headersWait, left, bridged, inFlight, call)
                        return@runAsync
                    }
                    // A response that arrived at the bound may have been delivered first; it is the caller's then.
                    val timeoutFailure = TransportFailures.classifyAsync(headersTimeoutException(), call)
                    if (bridged.completeExceptionally(timeoutFailure)) {
                        inFlight.cancel(true)
                    }
                }
            }
        }
        timer.completeOnTimeout(true, headersTimeout.toMillis(), TimeUnit.MILLISECONDS)
        headersWait.whenComplete { _, _ -> timer.complete(false) }
    }

    /**
     * What is left of the bound on the headers once a wait for them has run out, or `null` for nothing. The call's
     * deadlines are absolute, but [responseTimeout] counts from the last time the client took some of a streamed
     * request body: an upload may take longer than it, though not stall for as long.
     */
    private fun remainingHeadersTimeout(
        jdkRequest: HttpRequest,
        call: Call,
    ): Duration? {
        val lastRead = JdkRequestBodyAdapter.lastReadNanos(jdkRequest)
        if (!supportsNativeCancel || responseTimeout == null || lastRead == null) {
            return null
        }
        val left = responseTimeout.minusNanos(System.nanoTime() - lastRead)
        val remaining = call.remainingTime()
        return if (left <= Duration.ZERO || remaining == Duration.ZERO) {
            null
        } else {
            effectiveHeadersTimeout(remaining, left)
        }
    }

    /**
     * Adapts [request], giving the JDK [headersTimeout] as the request's own timeout only on JDK 11-15, where that timeout
     * is all that can abort an exchange. From JDK 16 the transport bounds the wait for headers itself, since from
     * JDK 26 `HttpRequest.timeout` also bounds reading the body (TRANSPORT-31).
     */
    private fun adaptRequestForCall(
        request: Request,
        call: Call,
        headersTimeout: Duration?,
        async: Boolean,
    ): HttpRequest =
        try {
            requestAdapter.adapt(request, if (supportsNativeCancel) null else headersTimeout)
        } catch (e: IOException) {
            throw classifyEagerFailure(e, call, async)
        }

    private fun classifyEagerFailure(
        error: IOException,
        call: Call,
        async: Boolean,
    ): IOException {
        val classified =
            if (async) {
                TransportFailures.classifyAsync(error, call) as IOException
            } else {
                TransportFailures.classify(error, call)
            }
        val alreadyReached = error is NetworkException && error.mayHaveReachedServer
        return when {
            classified is NetworkException && classified.mayHaveReachedServer && !alreadyReached ->
                NetworkException(
                    message = classified.message,
                    cause = classified.cause ?: error,
                    isRetryable = classified.isRetryable,
                    mayHaveReachedServer = false,
                )
            classified !is NetworkException &&
                classified !is DeadlineExceededException &&
                classified !is InterruptedIOException &&
                classified !is RetryClassifiable ->
                // TransportFailures returned a plain IOException because its cause chain holds a
                // non-retryable RetryClassifiable. Wrap as non-retryable NetworkException with
                // mayHaveReachedServer = false because nothing was dispatched yet.
                NetworkException(
                    message = classified.message,
                    cause = classified,
                    isRetryable = false,
                    mayHaveReachedServer = false,
                )
            else -> classified
        }
    }

    /**
     * Returns `true` because this transport provides a non-blocking [executeAsync] implementation.
     */
    override fun isNonBlocking(): Boolean = true

    /**
     * Returns `true` when [url] has an ASCII `http` or `https` scheme, a valid authority/path
     * boundary, converts to a [java.net.URI] with a host, and has a port of at most 65535
     * (SD-29, TRANSPORT-38).
     */
    override fun canSend(url: URL): Boolean = RequestAdapter.canSend(url)

    private fun awaitResponseHeaders(
        exchange: JdkExchange,
        headersTimeout: Duration?,
        call: Call,
    ): HttpResponse<InputStream> =
        try {
            if (headersTimeout == null) {
                exchange.responseFuture.get()
            } else {
                awaitResponseHeadersWithTimeout(exchange, headersTimeout, call)
            }
        } catch (e: InterruptedException) {
            exchange.abort(e)
            throw TransportFailures.classifyInterrupted(e, call)
        } catch (_: TimeoutException) {
            val timedOut = headersTimeoutException()
            exchange.abort(timedOut)
            throw TransportFailures.classify(timedOut, call)
        } catch (e: CancellationException) {
            throw TransportFailures.classify(IOException("Request cancelled", e), call)
        } catch (e: ExecutionException) {
            throw when (val classified = classifyExecutionFailure(e, call)) {
                is IOException, is RuntimeException, is Error -> classified
                else -> NetworkException(classified.message, classified)
            }
        }

    private fun awaitResponseHeadersWithTimeout(
        exchange: JdkExchange,
        headersTimeout: Duration,
        call: Call,
    ): HttpResponse<InputStream> {
        var wait = headersTimeout
        while (true) {
            try {
                return exchange.responseFuture.get(wait.toMillis(), TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                wait = remainingHeadersTimeout(exchange.request, call) ?: throw e
            }
        }
    }

    private fun headersTimeoutException(): HttpTimeoutException = HttpTimeoutException("request timed out")

    private fun createAbortHook(inFlight: CompletableFuture<HttpResponse<InputStream>>): Runnable =
        Runnable {
            if (supportsNativeCancel && !inFlight.isDone && inFlight.cancel(true)) {
                return@Runnable
            }
            closeInFlightBody(inFlight)
        }

    private fun closeInFlightBody(inFlight: CompletableFuture<HttpResponse<InputStream>>) {
        if (inFlight.isDone && !inFlight.isCompletedExceptionally) {
            val response =
                try {
                    inFlight.getNow(null)
                } catch (_: CancellationException) {
                    // Future was cancelled, so it holds no response body to close.
                    null
                } catch (_: CompletionException) {
                    // Future completed exceptionally, so it holds no response body to close.
                    null
                }
            closeQuietly(response?.body())
        }
    }

    private fun abandonInFlight(inFlight: CompletableFuture<HttpResponse<InputStream>>) {
        inFlight.whenComplete { lateResponse, _ -> closeQuietly(lateResponse?.body()) }
        if (supportsNativeCancel) {
            inFlight.cancel(true)
        }
    }

    /**
     * Releases SDK-owned JDK HTTP resources. When this transport was built via [builder]:
     *
     *  1. The underlying [java.net.http.HttpClient] is shut down on JDK 21 and later: it takes no new
     *     request, and releases its threads and connections once the calls in flight and the open
     *     response bodies have ended. `close` does not wait for them. On JDK 11–20 the JDK client has
     *     no public hook for this, so its internal selector and daemon executor are released by the GC
     *     when the transport reference is dropped.
     *  2. Any [ExecutorService] the SDK created and passed to the JDK client builder is
     *     shut down. Today the [Builder] does not expose an executor knob, so this branch
     *     is unreachable from public API; the field is wired in advance so a future
     *     `Builder.executor(...)` addition can opt in without changing the close contract.
     *
     * When the caller supplied the [java.net.http.HttpClient] via [create] this method is a
     * no-op: the caller owns the client's lifecycle and may continue using it after the
     * transport is closed.
     *
     * Either way the read-timeout scheduler is left running: a response body obtained before
     * close may still be read, and each blocking read arms its idle timer there. Its one daemon
     * thread exits once no timer has been pending for a second.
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
        // JDK 21 made the client `AutoCloseable` and gave it `shutdown()`, called by reflection as this module compiles
        // against JDK 11. Its `close()` would wait for every open exchange, and for ever once a cancelled HTTP/1.1 call
        // has left the client's count of them too high (#242).
        if (client is AutoCloseable) {
            try {
                java.net.http.HttpClient::class.java.getMethod("shutdown").invoke(client)
            } catch (e: ReflectiveOperationException) {
                log.atWarn()
                    .event("jdkhttp.close.client.failed")
                    .cause(e)
                    .log("java.net.http.HttpClient shutdown failed")
            }
        }
        ownedExecutor?.let { exec ->
            try {
                exec.shutdown()
            } catch (e: SecurityException) {
                log.atWarn()
                    .event("jdkhttp.close.executor.shutdown.denied")
                    .cause(e)
                    .log("JDK transport executor refused shutdown")
            }
        }
    }

    public companion object {
        /**
         * BYO factory: wrap a caller-supplied [java.net.http.HttpClient]. [close] will NOT shut
         * down this client (the caller owns its lifecycle).
         *
         * Because a `java.net.http.HttpClient` cannot be derived after construction, [client] MUST
         * have [java.net.http.HttpClient.Redirect.NEVER]; a client that follows redirects is
         * rejected with [IllegalArgumentException] so the SDK's Redirect slot and secret check see
         * every hop (TRANSPORT-1, TRANSPORT-35).
         *
         * [responseTimeout], when non-`null`, bounds each request's wait for response headers as
         * [Builder.responseTimeout] does — the JDK client does not expose a global response-timeout
         * knob. Defaults to `null` (no bound but the call's own deadlines).
         *
         * **Proxy authentication stays the caller's.** The client asks its own
         * [java.net.Authenticator] about every 401 and 407 it receives, so one holding proxy
         * credentials should return them only when `getRequestorType()` is `PROXY`, as the one
         * [Builder.proxy] installs does: one that answers `SERVER` challenges sends credentials to
         * every host that challenges (untrusted redirect targets included, beneath the secret
         * check). With any authenticator, the client drops the request's own `Authorization` header
         * on JDK 17 and 21, and on JDK 11, 17 and 21 a Basic 401 left unanswered fails the attempt
         * with a retryable [NetworkException] (#562). An unanswered `CONNECT` 407 is returned as a `407`
         * [Response] with an empty body and its `Proxy-Authenticate` header intact (#563).
         *
         * `java.net.http` also performs native re-sends that no per-client setting controls
         * (see the class documentation for exact JDK 11–27 limits): a failed TCP connect (once,
         * disabled JVM-wide via `jdk.httpclient.disableRetryConnect`), an expired pooled
         * connection (idempotent methods unless `jdk.httpclient.enableAllMethodRetry`, once on
         * JDK 11–21, up to `jdk.httpclient.redirects.retrylimit` default 5 on JDK 27), HTTP/2
         * unprocessed requests (any method from JDK 17, once on JDK 17–21, up to 5 on JDK 27),
         * HTTP/2 `StreamLimitException` on JDK 27 (`jdk.httpclient.retryOnStreamlimit`, default 5),
         * and a 407 an origin returns inside a tunnel when an authenticator is installed.
         * @throws IllegalArgumentException if [client] follows redirects (`followRedirects() != NEVER`)
         *   or [readTimeout] is negative.
         * @param droppedHeaderLogging how the transport logs a model-valid header the JDK client
         *   cannot encode and therefore drops. Defaults to [DroppedHeaderLogging.WARN_ONCE_PER_HEADER].
         * @param readTimeout longest idle gap allowed between response-body bytes (default 10 s,
         *   matching OkHttp; `Duration.ZERO` disables the bound for quiet streams; SD-104).
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            client: java.net.http.HttpClient,
            responseTimeout: Duration? = null,
            droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER,
            readTimeout: Duration = Duration.ofSeconds(DEFAULT_READ_TIMEOUT_SECONDS),
        ): JdkHttpTransport {
            require(client.followRedirects() == java.net.http.HttpClient.Redirect.NEVER) {
                "JdkHttpTransport.create requires HttpClient.Redirect.NEVER so the SDK pipeline owns redirects " +
                    "(got ${client.followRedirects()})"
            }
            return JdkHttpTransport(
                client,
                responseTimeout,
                owned = false,
                ownedExecutor = null,
                droppedHeaderLogging = droppedHeaderLogging,
                readTimeoutNanos = toReadTimeoutNanos(readTimeout),
            )
        }

        /** Returns a fresh [Builder] for SDK-managed [java.net.http.HttpClient] construction. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()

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

        /**
         * Default idle response-body read timeout in seconds (matches OkHttp's 10 s default;
         * SD-104, #467).
         */
        internal const val DEFAULT_READ_TIMEOUT_SECONDS: Long = 10L

        internal const val READ_TIMEOUT_THREAD_PREFIX: String = "dexpace-jdkhttp-read-timeout-"
        private const val READ_TIMEOUT_THREAD_KEEP_ALIVE_SECONDS: Long = 1L
        private val readTimeoutThreadId = AtomicInteger(0)

        /**
         * Validates and converts [duration] to nanoseconds for `IdleTimeoutInputStream`: rejects
         * negative values, maps `Duration.ZERO` and `toNanos()` overflow to `0L` (unbounded, per
         * SD-21 / SD-104).
         */
        @JvmSynthetic
        internal fun toReadTimeoutNanos(duration: Duration): Long {
            require(!duration.isNegative) { "readTimeout must not be negative, got $duration" }
            if (duration.isZero) {
                return 0L
            }
            return try {
                duration.toNanos()
            } catch (_: ArithmeticException) {
                0L
            }
        }

        private fun createReadTimeoutScheduler(): ScheduledThreadPoolExecutor =
            ScheduledThreadPoolExecutor(
                1,
                ReadTimeoutThreadFactory(JdkHttpTransport::class.java.classLoader),
            ).apply {
                removeOnCancelPolicy = true
                setKeepAliveTime(READ_TIMEOUT_THREAD_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)
                allowCoreThreadTimeOut(true)
            }

        private class ReadTimeoutThreadFactory(
            private val classLoader: ClassLoader?,
        ) : ThreadFactory {
            override fun newThread(r: Runnable): Thread =
                Thread(r, "$READ_TIMEOUT_THREAD_PREFIX${readTimeoutThreadId.incrementAndGet()}").apply {
                    isDaemon = true
                    contextClassLoader = classLoader
                }
        }

        /**
         * Computes the bound on a request's wait for headers: `min(remaining, responseTimeout)`
         * rounded up to at least 1 ms, never zero or negative (SD-32, TRANSPORT-6), or `null` for none.
         */
        @JvmSynthetic
        internal fun effectiveHeadersTimeout(
            remaining: Duration?,
            responseTimeout: Duration?,
        ): Duration? {
            val chosen =
                when {
                    remaining == null -> responseTimeout
                    responseTimeout == null -> remaining
                    remaining <= responseTimeout -> remaining
                    else -> responseTimeout
                } ?: return null
            return Duration.ofMillis(toPositiveMillis(chosen))
        }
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
     *  - `readTimeout`: 10 seconds (idle gap between response-body bytes; `Duration.ZERO` disables).
     *  - `proxy`: none.
     *  - `httpVersion`: [HttpVersion.HTTP_2].
     *
     * Native redirect following is always disabled (`Redirect.NEVER`) so the SDK pipeline owns
     * redirect handling (TRANSPORT-1).
     */
    public class Builder private constructor() : SdkBuilder<JdkHttpTransport> {
        private val log = ClientLogger("org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport.Builder")
        private var connectTimeout: Duration? = Duration.ofSeconds(DEFAULT_CONNECT_TIMEOUT_SECONDS)
        private var responseTimeout: Duration? = Duration.ofSeconds(DEFAULT_RESPONSE_TIMEOUT_SECONDS)
        private var readTimeout: Duration = Duration.ofSeconds(DEFAULT_READ_TIMEOUT_SECONDS)
        private var proxy: ProxyOptions? = null
        private var httpVersion: HttpVersion = HttpVersion.HTTP_2
        private var droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER

        /**
         * Sets the connect timeout (TCP + TLS handshake). Pass `null` to disable the
         * timeout and fall back to the JDK's platform default (effectively infinite).
         */
        public fun connectTimeout(timeout: Duration?): Builder = apply { connectTimeout = timeout }

        /**
         * Sets the per-request response timeout, which bounds the wait for response headers, not body
         * reads (see [readTimeout]). Defaults to 30 s.
         *
         * For a request body of more than 64 KiB, or of unknown length, it counts from the last time the
         * client took some of that body, so it ends an upload that stalls and not one that takes long. On
         * JDK 11 to 15 it counts from the start and includes the whole upload: raise it there for one that
         * takes longer.
         */
        public fun responseTimeout(timeout: Duration): Builder = apply { responseTimeout = timeout }

        /**
         * Sets the idle read timeout (longest gap allowed between response-body bytes). Defaults
         * to 10 s (matching OkHttp). Pass [Duration.ZERO] for no idle read timeout (e.g. a quiet
         * SSE stream). Negative durations are rejected by [build] with [IllegalArgumentException];
         * durations overflowing nanosecond precision saturate to unbounded (SD-104, TRANSPORT-37).
         */
        public fun readTimeout(timeout: Duration): Builder = apply { readTimeout = timeout }

        /**
         * Configures the proxy. Pass `null` to clear a previously-set proxy.
         *
         * With credentials on a plaintext HTTP proxy, the JDK answers the proxy's 407 by resending
         * the request itself. A one-shot request body above the copy threshold or of unknown length
         * cannot be resent, so that call fails; supply a replayable body (see the class
         * documentation).
         *
         * **With proxy credentials, JDK 17 and 21 drop the request's own `Authorization` header**
         * from every request, one to a host the proxy is bypassed for included, so `Auth`'s bearer
         * and Basic credentials never reach the server (#562). JDK 11 and 26 send the header, as
         * `sdk-transport-okhttp` does on any JDK, and a credential in another header, such as an API
         * key, is sent everywhere. On JDK 11, 17 and 21 a Basic 401 from the server then also fails
         * the attempt with a retryable [NetworkException] instead of returning.
         */
        public fun proxy(proxy: ProxyOptions?): Builder = apply { this.proxy = proxy }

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
         * HTTPS tunnel unless `jdk.http.auth.tunneling.disabledSchemes` is cleared. What [proxy]
         * says of credentials applies too: the dropped `Authorization` header, and the one-shot body
         * that cannot survive the JDK's own resend.
         */
        public fun proxyFromEnvironment(): Builder = apply { ProxyOptions.fromEnvironment()?.let { proxy = it } }

        /**
         * Selects the HTTP protocol version for outgoing exchanges. Defaults to
         * [HttpVersion.HTTP_2]; falls back to HTTP/1.1 automatically when ALPN negotiation
         * with the server fails.
         */
        public fun httpVersion(version: HttpVersion): Builder = apply { httpVersion = version }

        /**
         * How the transport logs a model-valid header the JDK client cannot encode and therefore
         * drops (e.g. a name with an interior space). Defaults to
         * [DroppedHeaderLogging.WARN_ONCE_PER_HEADER] — one `WARN` the first time each such header is
         * seen, the rest at DEBUG.
         */
        public fun droppedHeaderLogging(policy: DroppedHeaderLogging): Builder = apply { droppedHeaderLogging = policy }

        /**
         * Builds a [JdkHttpTransport]. The underlying [java.net.http.HttpClient] is created
         * with the knobs configured above; unconfigured knobs fall through to the JDK's
         * library defaults. The transport owns the resulting client, so
         * [JdkHttpTransport.close] will shut it down on JDK 21+ and is a no-op on JDK 11–20 (where
         * the JDK client has no public hook for it).
         *
         * @throws IllegalArgumentException if [readTimeout] or [connectTimeout] is invalid.
         */
        override fun build(): JdkHttpTransport = buildWith(java.net.http.HttpClient.newBuilder())

        /**
         * Builds the transport on [clientBuilder] instead of a fresh `HttpClient.Builder`,
         * applying the same settings [build] does. A test seam for injecting custom TLS trust
         * material (`HandshakeCertificates`) into SDK-managed clients.
         */
        @JvmSynthetic
        internal fun buildWith(clientBuilder: java.net.http.HttpClient.Builder): JdkHttpTransport {
            val readTimeoutNanos = toReadTimeoutNanos(readTimeout)
            connectTimeout?.let { clientBuilder.connectTimeout(it) }
            clientBuilder.followRedirects(java.net.http.HttpClient.Redirect.NEVER)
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
                readTimeoutNanos = readTimeoutNanos,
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
         *  2. Non-proxy hosts are honoured via a [java.net.ProxySelector] subclass that returns
         *     `Proxy.NO_PROXY` for matching hosts and the configured proxy otherwise.
         *  3. Credentials (when present) are wired through a per-client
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
                log.atWarn()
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
            clientBuilder.proxy(options.toProxySelector())
            val user = options.username
            val pass = options.password
            if (user != null && pass != null) {
                clientBuilder.authenticator(ProxyAuthenticator(options.address, user, pass))
            }
        }

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()
        }
    }

    /**
     * Per-client [Authenticator] that answers **only** proxy (407) challenges with the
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
}
