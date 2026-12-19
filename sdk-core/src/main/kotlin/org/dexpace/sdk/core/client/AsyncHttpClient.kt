/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("AsyncHttpClients")

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.interruptibleFuture
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor

/**
 * Asynchronous transport SPI. The async-first counterpart of [HttpClient] — implementations
 * return a [CompletableFuture] that completes with the [Response] (or completes exceptionally).
 *
 * `CompletableFuture` is the SDK's canonical async contract: it ships with the Java 8 standard
 * library, has no third-party dependency, and is the lowest-common-denominator that every
 * other async ecosystem (Kotlin coroutines, Reactor `Mono`, Netty `Future`) can adapt to and
 * from without losing semantics. Adapter modules (`sdk-async-coroutines`,
 * `sdk-async-reactor`, `sdk-async-netty`, `sdk-async-virtualthreads`) provide ergonomic
 * facades for each ecosystem, all of which bridge through `CompletableFuture`.
 *
 * ## Thread-safety
 * Implementations are expected to be safe for concurrent calls from multiple threads. Per-call
 * state must be confined to the returned future's completion graph.
 *
 * ## Cancellation
 * Cancelling the returned [CompletableFuture] is a best-effort request to abort the in-flight
 * exchange — implementations should release transport resources (sockets, file descriptors)
 * via the underlying transport's cancellation hook. If the response has already been delivered,
 * cancelling the future does NOT close the [Response] body; callers must still call
 * `Response.close()` on success-path completions even when discarding the value.
 *
 * ## Lifecycle
 * [AsyncHttpClient] extends [AutoCloseable]. The default [close] is a no-op so SAM literals
 * (`AsyncHttpClient { request -> ... }`) and existing implementations remain valid without
 * modification. Transport implementations that own background threads or connection pools should
 * override [close] to release them. The contract mirrors [HttpClient.close]:
 *
 *  1. **Idempotent.** Repeated calls must be safe.
 *  2. **Ownership-aware.** Only release SDK-owned resources; user-supplied executors/clients
 *     are left untouched.
 *  3. **Interrupt-safe.** Honour `Thread.interrupt()` on any blocking shutdown step.
 *
 * After [close] returns, calls to [executeAsync] have undefined behaviour.
 *
 * ## Bridging to/from sync
 * - `HttpClient.asAsync(executor)` wraps a blocking transport in an async facade by submitting
 *   each `execute(...)` call to the given [Executor]. Pair with a virtual-thread executor on
 *   JDK 21+ for cheap concurrency.
 * - `AsyncHttpClient.asBlocking()` returns a sync [HttpClient] that blocks on
 *   `executeAsync(...).get()` and unwraps the [ExecutionException] so callers see the
 *   original [Exception] / [Response] semantics. The blocking wait honours
 *   `Thread.interrupt()`.
 */
public fun interface AsyncHttpClient : AutoCloseable {
    /**
     * Sends [request] over the underlying transport. The returned future completes with the
     * matching [Response] (caller owns close) or completes exceptionally with the transport
     * failure. The future MUST NOT return `null` on success — implementations that have no
     * response must complete exceptionally instead.
     */
    public fun executeAsync(request: Request): CompletableFuture<Response>

    /**
     * Sends [request] with per-call [options] applied. The default implementation ignores
     * [options] and delegates to [executeAsync], so this stays a single-abstract-method
     * `fun interface` and existing implementations (SAM literals, transports written before
     * per-request overrides) keep working unchanged. Transports that honour per-call overrides
     * override this method to read [options]; see the reference transports for the
     * per-call-timeout wiring. Pipelines thread the caller's options into this overload.
     */
    public fun executeAsync(
        request: Request,
        options: RequestOptions,
    ): CompletableFuture<Response> = executeAsync(request)

    /**
     * Releases any resources held by this transport. The default implementation is a no-op so
     * SAM literals and lightweight client wrappers do not need to implement [AutoCloseable.close]
     * explicitly. Transport implementations that own background threads, connection pools, or
     * executors must override this method; see the class-level "Lifecycle" KDoc for the contract.
     */
    public override fun close() {
        // No-op default. Transports with owned resources override this.
    }
}

/**
 * Wraps a blocking [HttpClient] as an [AsyncHttpClient] by submitting each `execute` call to
 * [executor]. Callers MUST supply an executor sized for their workload — there is intentionally
 * no default. Recommended setups:
 *  - JDK 21+: `Executors.newVirtualThreadPerTaskExecutor()` (or use
 *    `sdk-async-virtualthreads` which wires this for you with MDC propagation).
 *  - JDK 8-20: a `ThreadPoolExecutor` sized for your concurrent-request ceiling.
 *
 * `ForkJoinPool.commonPool()` is **not** an acceptable production choice — it pins a small
 * number of platform threads that the JVM shares with parallel streams and CompletableFuture
 * default executors, so a blocking HTTP call starves every other commonPool consumer.
 *
 * The returned future completes with the response from `execute`.
 *
 * ## Cancellation
 * Cancelling the returned future with `cancel(true)` interrupts the worker thread running the
 * in-flight `execute(...)`, matching [HttpPipeline.toAsync][org.dexpace.sdk.core.http.pipeline.legacy.toAsync]'s
 * cancellation semantics. The interrupt is delivered only while the send is actually executing — a
 * not-yet-started task (still queued on [executor]) is simply abandoned, and an already-completed
 * send is unaffected. `cancel(false)` completes the future as cancelled without interrupting the
 * worker, so a blocking `execute` that ignores interrupts runs to completion in the background.
 * For the interrupt to abort I/O, the wrapped [HttpClient] must honour `Thread.interrupt()` (the
 * shipped transports do).
 */
public fun HttpClient.asAsync(executor: Executor): AsyncHttpClient {
    val sync = this
    return object : AsyncHttpClient {
        override fun executeAsync(request: Request): CompletableFuture<Response> =
            executeAsync(request, RequestOptions.EMPTY)

        // Thread the caller's per-call options into the wrapped blocking send so overrides
        // (timeout, retry budget, tags) survive the sync→async bridge instead of being dropped
        // by the SPI's options-ignoring default.
        override fun executeAsync(
            request: Request,
            options: RequestOptions,
        ): CompletableFuture<Response> = interruptibleFuture(executor) { sync.execute(request, options) }
    }
}

/**
 * Wraps an [AsyncHttpClient] as a blocking [HttpClient] by blocking on `executeAsync(...).get()`
 * and unwrapping the [ExecutionException] so callers see the original exception. The current
 * thread blocks until the future completes — pair with virtual threads (JDK 21+) to keep
 * carrier threads available.
 *
 * The blocking wait honours `Thread.interrupt()`: interrupting the calling thread restores the
 * interrupt flag, cancels the in-flight future, and throws an [InterruptedIOException] (an
 * [IOException] subtype). The `throws IOException` contract lives on the returned client's
 * [HttpClient.execute] — where the blocking wait actually happens — not on this factory, which
 * only constructs the wrapper and performs no I/O.
 *
 * The returned [Response] must be closed by the caller, per the [HttpClient.execute] contract.
 */
public fun AsyncHttpClient.asBlocking(): HttpClient {
    val async = this
    return object : HttpClient {
        @Throws(IOException::class)
        override fun execute(request: Request): Response = execute(request, RequestOptions.EMPTY)

        // Thread the caller's per-call options into the wrapped async send so overrides survive
        // the async→sync bridge instead of being dropped by the SPI's options-ignoring default.
        @Throws(IOException::class)
        override fun execute(
            request: Request,
            options: RequestOptions,
        ): Response {
            val future = async.executeAsync(request, options)
            return try {
                future.get()
            } catch (ie: InterruptedException) {
                // `get()` parks interruptibly (unlike `join()`). Restore the interrupt flag, abort
                // the in-flight exchange, and surface an InterruptedIOException so callers' I/O
                // error handling terminates cleanly. See RetryRecovery.awaitDelay for the same pattern.
                Thread.currentThread().interrupt()
                future.cancel(true)
                val ioe = InterruptedIOException("Interrupted while waiting for response")
                ioe.initCause(ie)
                throw ioe
            } catch (ee: ExecutionException) {
                // `get()` wraps every exceptional completion in ExecutionException; unwrap so
                // callers' `catch (IOException)` blocks see the original failure rather than the
                // JDK wrapper. `CancellationException` from a cancelled future is unaffected — it
                // is a RuntimeException, not an ExecutionException, so it propagates as-is.
                throw Futures.unwrap(ee)
            }
        }
    }
}
