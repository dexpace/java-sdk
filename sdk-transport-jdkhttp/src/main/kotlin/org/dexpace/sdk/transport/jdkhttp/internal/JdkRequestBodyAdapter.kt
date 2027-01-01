/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.RetryClassifiable
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.errors.CallTimeoutException
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Sink
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.UncheckedIOException
import java.net.SocketTimeoutException
import java.net.http.HttpRequest
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Flow
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.dexpace.sdk.core.http.request.RequestBody as SdkRequestBody

/**
 * Bridges an SDK [SdkRequestBody] onto a `java.net.http.HttpRequest.BodyPublisher`.
 *
 * `BodyPublisher` is a `Flow.Publisher<ByteBuffer>` (Reactive Streams). The SDK body produces
 * bytes through `writeTo(BufferedSink)` — a stream-style write API. There is no zero-allocation
 * bridge between the two; the adapter picks one of two strategies based on the declared
 * `contentLength()`:
 *
 *  - **Eager path (`0 ≤ contentLength ≤ 64 KiB`)** — drain the body, before dispatch, into an
 *    in-memory copy of exactly its declared length (in 8 KiB slices) and hand that to
 *    `BodyPublishers.ofByteArray`, which replays the copy on every subscription. The JDK reads the
 *    array deterministically; no extra threads, no piped-stream coordination. A body that writes
 *    more or fewer bytes than it declared fails here with a non-retryable [NetworkException]
 *    (`mayHaveReachedServer = false`), so the copy never exceeds 64 KiB and a mis-framed request
 *    is never sent; an [IOException] from the body's own `writeTo` is classified by the transport
 *    with `mayHaveReachedServer = false`, and any non-[IOException] failure (such as a
 *    consume-once `IllegalStateException` or a serialisation bug) propagates unchanged. Either way
 *    nothing is dispatched. Eager buffering is acceptable up to 64 KiB because the body would have
 *    to be materialised in the publisher anyway and small bodies do not benefit from streaming.
 *
 *  - **Streaming path (`contentLength > 64 KiB` or `-1L` (unknown))** — return a
 *    `BodyPublishers.ofInputStream` whose supplier creates a [PipedOutputStream] /
 *    [PipedInputStream] pair and a writer task for the subscription: a daemon writer thread drains
 *    `body.writeTo(...)` into the OutputStream while the publisher reads from the InputStream, on
 *    another thread of the same pool, so the body is never buffered whole. A replayable body gets a
 *    fresh pipe and writer on every subscription; a one-shot body only on the first (see
 *    "Per-subscription pipes and one-shot bodies" below). A known length is declared to the JDK
 *    (`BodyPublishers.fromPublisher(publisher, length)`) so the request is framed with
 *    `Content-Length`; only an unknown length is sent chunked (HTTP/1.1).
 *
 * The 64 KiB threshold is this transport's choice of the small fixed bound TRANSPORT-18 allows;
 * not exposed via the builder. Justification: the pipe coordination overhead measurably exceeds
 * the buffer cost below this size, and holding 64 KiB in heap is uncontroversial.
 *
 * ## Per-subscription pipes and one-shot bodies
 *
 * The JDK invokes the `ofInputStream` supplier **once per subscription**, and it re-subscribes
 * the same publisher whenever it resends the request itself. Examples: the 407 proxy-auth retry
 * driven by the `ProxyAuthenticator` this transport installs; a 401/407 answered by a BYO client's
 * own `Authenticator`; and, on newer JDKs (not JDK 11), an HTTP/2 `GOAWAY` for an unprocessed
 * stream. A supplier that returned one shared, already-draining stream would hand the second
 * subscription an exhausted pipe, so the resend would carry a truncated or empty body. The
 * supplier therefore never reuses a pipe or writer across subscriptions.
 *
 * A **replayable** body produces the same bytes on every `writeTo`, so each subscription streams
 * the full body straight from the source — no buffering, any number of resends.
 *
 * A **non-replayable** (one-shot) body can be written only once, so only the **first**
 * subscription streams it (directly from the source, never buffered up front). A later
 * subscription cannot replay the consumed body and fails loudly with a "supply a replayable
 * body" error instead of shipping a truncated or empty body — the consume-once discipline of the
 * SDK's single-use bodies. Callers that need such a resend to succeed must supply a replayable
 * body. See [streamingPublisher].
 *
 * ## Write failures
 *
 * A body whose `writeTo` throws part-way must fail the send, never complete it truncated. Only the
 * writer task ends the pipe cleanly: the body writes through a view of it that a close merely
 * flushes (so a body that closes its own sink, then fails, cannot end the pipe early), and the
 * writer records any failure **before** it closes the pipe; the reader's `close()` only tears the
 * pipe down. The subscription stream then turns the resulting end-of-stream into a
 * [BodyWriteFailure] (an [UncheckedIOException]) carrying the failure. An [IOException] the pipe
 * itself raises before the stream is closed — "Write end dead" / "Pipe broken" once the last
 * thread that wrote into it has exited, or an interrupted read — is surfaced unchecked the same
 * way, because it too means the body was not read to its end. The exception must be unchecked: the
 * JDK 11 `ofInputStream` reader swallows a checked `IOException` from `read` as a silent
 * end-of-stream, which would let a truncated body complete as if whole.
 *
 * A known-length body that writes fewer or more bytes than it declared fails on both paths with a
 * non-retryable [NetworkException] (callers see a non-retryable `TransportException`): the writer
 * checks for a short body before closing the pipe so the JDK's own retryable length check never
 * decides, stops overruns at the declared length, and withholds the final declared byte until the
 * write has succeeded so the server never receives a complete request whose send fails. A failed
 * write into the pipe is remembered the same way, so a body (or a layer under it) that swallows it
 * still fails the send instead of ending the pipe cleanly with the body cut short. See
 * [SubscriptionInputStream] and [BodyOutputStream].
 *
 * On both paths, a non-[IOException] thrown by the body's own `writeTo` (such as a consume-once
 * `IllegalStateException`, a serialisation bug, or an `Error`) propagates unchanged after one
 * attempt; on the streaming path [BodyWriteFailure] carries the original throwable across the
 * publisher boundary so `bridgeAsyncResponse` and `classifyExecutionFailure` restore it. A streamed [IOException] (or
 * wire-failure `SdkException` from a nested send), other than a non-timeout
 * [InterruptedIOException], is wrapped as a [NetworkException] with `mayHaveReachedServer = true`
 * and `isRetryable` derived from [TransportFailures]'s classification table and cause chain.
 *
 * ## Writer thread lifecycle
 *
 * [bodyWriterExecutor] is process-wide and daemon-threaded — JVM shutdown reaps any
 * stranded writers without an explicit close hook. Threads are named
 * `dexpace-jdkhttp-body-writer` so they are identifiable in thread dumps.
 *
 * A writer whose subscription stops reading would stay blocked in `PipedOutputStream.write`. The
 * returned [PipedInputStream] is therefore wrapped so that closing it cancels the writer [Future]
 * and closes the pipe's output end, unblocking the stuck writer. The JDK's `ofInputStream` reader
 * closes the stream at end-of-stream on every supported JDK, but it does not reliably close one
 * whose read threw, so a read that fails because the pipe itself failed runs the same teardown
 * before it throws. (A read that fails with a recorded writer failure needs none: that writer has
 * already finished.) Nor does the JDK close the stream of an upload it gives up on (an early
 * response, a reset, a timeout, a cancel), so the transport ends it with [release] once the
 * exchange's future completes. On JDK 11–15 a cancelled call's exchange runs on (TRANSPORT-36), and
 * so does its writer, until a response or the bound on the headers ends the exchange.
 *
 * ## Thread-safety
 *
 * Each call to [adaptBody] creates a fresh `BodyPublisher`; each streaming subscription that is
 * allowed to stream (every one for a replayable body, only the first for a one-shot body) gets a
 * fresh pipe + writer. The only state shared between subscriptions of one publisher is a one-shot
 * body's atomic first-subscription flag; nothing is shared between publishers.
 */
internal object JdkRequestBodyAdapter {
    /**
     * Maximum body size that is eagerly buffered before publication. Bodies at or under this
     * threshold are turned into a `ByteArray` via the IoProvider; bodies above use the
     * piped-stream + daemon writer path.
     */
    private const val EAGER_THRESHOLD_BYTES: Long = 64L * 1024L

    /**
     * Capacity of the piped pipe in the streaming path. 8 KiB matches the historical Okio
     * segment size and keeps producer/consumer alignment predictable.
     */
    private const val PIPE_BUFFER_BYTES: Int = 8 * 1024

    /** Maximum slice copied per step on the eager path so over-long bodies reject promptly. */
    private const val IO_CHUNK_BYTES: Long = 8L * 1024L

    /** What [InputStream.read] returns at the end of the stream. */
    private const val END_OF_STREAM: Int = -1

    private val log = ClientLogger("org.dexpace.sdk.transport.jdkhttp.JdkRequestBodyAdapter")

    /**
     * Daemon-thread executor shared across all `JdkHttpTransport` instances. Used only by the
     * streaming-body path, to write each body into its pipe and to read it out for the client. The
     * executor is created lazily on first use (with [LazyThreadSafetyMode.PUBLICATION] to avoid
     * pinning virtual-thread carriers) and never shut down — threads are daemon, so JVM shutdown
     * reaps any survivors.
     *
     * `newCachedThreadPool` is the right pool shape for tasks that wait for each other: a bounded
     * pool full of writers would leave no thread to read what they write. Idle threads time out
     * after 60 s, and peak concurrency is bounded only by request concurrency (two to three threads
     * per concurrent large body).
     */
    private val bodyWriterExecutor: ExecutorService by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Executors.newCachedThreadPool { r ->
            Thread(r, "dexpace-jdkhttp-body-writer").apply { isDaemon = true }
        }
    }

    /**
     * Adapts [body] into a [HttpRequest.BodyPublisher]. Returns
     * [HttpRequest.BodyPublishers.noBody] when [body] is `null`.
     */
    fun adaptBody(body: SdkRequestBody?): HttpRequest.BodyPublisher {
        if (body == null) {
            return HttpRequest.BodyPublishers.noBody()
        }
        val length = body.contentLength()
        return if (length in 0L..EAGER_THRESHOLD_BYTES) {
            eagerPublisher(body, length)
        } else {
            streamingPublisher(body, length)
        }
    }

    /**
     * Drains [body] into an in-memory copy of its declared [length] (`0..64 KiB`) through the
     * active [Io.provider] in [IO_CHUNK_BYTES] slices, and wraps the copy in
     * [HttpRequest.BodyPublishers.ofByteArray], which replays it on every subscription (a one-shot
     * body included: its single `writeTo` has already happened here).
     *
     * The drain is bounded by [length]: a body that writes more than it declared fails as soon as
     * the overrun reaches the copy, rather than being buffered without limit (and still fails if
     * it catches and swallows that rejection), and one that writes fewer fails once it finishes.
     * Either way the mismatch surfaces here, before dispatch, as a non-retryable
     * [NetworkException] (`mayHaveReachedServer = false`), matching the streaming path's
     * non-retryable [NetworkException] (TRANSPORT-18). The OkHttp transport rejects an over-long
     * or short body as a non-retryable [NetworkException] too, but does not remember an over-length
     * rejection the body swallowed (#480).
     *
     * A non-[IOException] failure thrown by the body's own `writeTo` is not caught: it propagates
     * unchanged out of request adaptation, before dispatch, matching the streaming path and OkHttp.
     * An [IOException] thrown by `writeTo` is classified by
     * [org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport] with `mayHaveReachedServer = false`.
     *
     * The copy runs on the caller's thread and ignores its interrupt flag (see [CopySink]); a body
     * whose own `writeTo` does blocking I/O still honours an interrupt there.
     */
    private fun eagerPublisher(
        body: SdkRequestBody,
        length: Long,
    ): HttpRequest.BodyPublisher {
        val copy = ByteArrayOutputStream(length.toInt())
        val target = BodyOutputStream(copy, length, mayHaveReachedServer = false)
        val sink = Io.provider.bufferedSink(CopySink(target))
        body.writeTo(sink)
        // Pushes the sink's buffered tail into the copy; a no-op if the body already closed it.
        sink.close()
        target.finish()
        if (target.bytesWritten != length) {
            throw NetworkException(
                "request body wrote ${target.bytesWritten} bytes, fewer than its declared length of $length bytes",
                isRetryable = false,
                mayHaveReachedServer = false,
            )
        }
        return HttpRequest.BodyPublishers.ofByteArray(copy.toByteArray())
    }

    /**
     * The primitive [Sink] under the eager path's in-memory copy: forwards every write to [target]
     * in bounded [IO_CHUNK_BYTES] slices so an over-long body fails after at most one slice rather
     * than allocating its whole chunk up front.
     *
     * The copy sink is built over this with `Io.provider.bufferedSink` rather than over [target]
     * with `Io.provider.sink(OutputStream)`, because a provider may attach a stream timeout to the
     * latter (Okio's checks the current thread's interrupt flag on every write). On the caller's
     * thread that would fail this in-memory copy whenever an interrupt is pending, so `executeAsync`
     * called from such a thread would fail for a small body only. A provider wraps a primitive
     * [Sink] with no timeout of its own (IO-40), so the copy neither checks nor clears the flag.
     */
    private class CopySink(
        private val target: BodyOutputStream,
    ) : Sink {
        override fun write(
            source: Buffer,
            byteCount: Long,
        ) {
            var remaining = byteCount
            while (remaining > 0L) {
                val step = minOf(remaining, IO_CHUNK_BYTES)
                target.write(source.readByteArray(step))
                remaining -= step
            }
        }

        override fun flush() {
            target.flush()
        }

        override fun close() {
            target.close()
        }
    }

    /**
     * Streaming publisher for bodies larger than the eager threshold (or of unknown length), with
     * [length] the body's declared `contentLength()`.
     *
     * The JDK calls the `ofInputStream` supplier **once per subscription** and re-subscribes on
     * internal resends (a redirect it follows, a proxy-auth retry, an HTTP/2 `GOAWAY` replay; see the
     * class documentation), so the supplier mints a fresh pipe + writer per subscription (see
     * [newSubscriptionStream]) and each subscription streams the body from its source. Nothing is
     * buffered up front: a body that is large or of unknown length is exactly the body that must
     * not be materialised into a `ByteArray`/`Buffer`.
     *
     * **Replayable body.** Every `writeTo` produces the same bytes, so every subscription (the
     * first and any resend) streams the full body straight from the source.
     *
     * **Non-replayable (one-shot) body.** Only the first subscription streams the body. A later
     * subscription gets a [ResendRefusedInputStream], which fails the resend loudly instead of
     * shipping a truncated or empty body. Buffering the body up front so resends could succeed
     * would re-import the OOM hazard this path exists to avoid (a 2 GiB upload would need 2 GiB of
     * heap, and a body above the byte-array limit would fail outright), so callers that need the
     * JDK's own resends to succeed must supply a replayable body.
     *
     * **Length.** `ofInputStream` always reports an unknown length, which the JDK frames as chunked.
     * A known [length] is therefore re-declared via [StreamingPublisher], so the request carries
     * `Content-Length`. The writer checks for both short writes (before closing the pipe, so the
     * JDK's own retryable length check never decides) and overruns (stopping at [length] via
     * [BodyOutputStream]), failing either with a non-retryable [NetworkException]. The writer also
     * withholds the final declared byte until the body's write has succeeded, so a failed write
     * ends the pipe at least one byte short and the JDK never completes the request on the wire.
     */
    private fun streamingPublisher(
        body: SdkRequestBody,
        length: Long,
    ): HttpRequest.BodyPublisher {
        if (body.isReplayable()) {
            return StreamingPublisher(length) { newSubscriptionStream(body, length) }
        }
        // Created once per publisher and captured by the supplier: admits exactly the
        // first subscription to stream the one-shot body.
        val firstSubscription = AtomicBoolean(true)
        return StreamingPublisher(length) {
            if (firstSubscription.compareAndSet(true, false)) {
                newSubscriptionStream(body, length)
            } else {
                log.atDebug()
                    .event("transport.jdkhttp.body.oneshot.resend")
                    .log("one-shot streaming body re-subscribed; failing the resend loudly")
                ResendRefusedInputStream()
            }
        }
    }

    /**
     * Ends the upload of [request], if it streams one, once the client's future for the exchange has completed:
     * with a response ([hasResponse]) or with a failure.
     *
     * The client completes that future only once it has finished with the body: sent it whole, or given up on it
     * (a reset or an early refusal by the server, a timeout, a cancel), and then it never closes the body's
     * stream itself (TRANSPORT-19). It may still read it once more, so a stream left without a response fails
     * that read and one whose exchange has a response ends it (see [SubscriptionInputStream]).
     */
    fun release(
        request: HttpRequest,
        hasResponse: Boolean,
    ) {
        (request.bodyPublisher().orElse(null) as? StreamingPublisher)?.release(hasResponse)
    }

    /**
     * The `System.nanoTime()` at which the client last took some of the body [request] streams, or opened it, or
     * `null` when no streamed body is open. The client takes more only once the connection has room for it.
     */
    fun lastReadNanos(request: HttpRequest): Long? =
        (request.bodyPublisher().orElse(null) as? StreamingPublisher)?.lastReadNanos()

    /**
     * `BodyPublishers.ofInputStream` over [open] with a declared [length], whose [release] ends the current
     * subscription, and one opened afterwards by a client that was still connecting when its exchange was
     * cancelled.
     */
    private class StreamingPublisher(
        private val length: Long,
        open: () -> InputStream,
    ) : HttpRequest.BodyPublisher {
        private val current = AtomicReference<SubscriptionInputStream?>()

        /** The `hasResponse` of a [release] that has happened. */
        @Volatile
        private var releasedWith: Boolean? = null

        private val source =
            HttpRequest.BodyPublishers.ofInputStream {
                open().also {
                    current.getAndSet(it as? SubscriptionInputStream)?.abandon()
                    releasedWith?.let(::release)
                }
            }

        override fun contentLength(): Long = length

        /**
         * Hands each `request` to [bodyWriterExecutor], as the source then waits for the body's bytes on the thread
         * that asks. For an HTTP/2 upload the client asks on the thread that reads the connection's frames, so a body
         * slow to produce them would hold up every other exchange on the connection (TRANSPORT-19).
         */
        override fun subscribe(subscriber: Flow.Subscriber<in ByteBuffer>) =
            source.subscribe(
                object : Flow.Subscriber<ByteBuffer> {
                    override fun onSubscribe(subscription: Flow.Subscription) =
                        subscriber.onSubscribe(
                            object : Flow.Subscription by subscription {
                                override fun request(n: Long) =
                                    bodyWriterExecutor.execute {
                                        try {
                                            subscription.request(n)
                                        } catch (e: UncheckedIOException) {
                                            // JDK 11 lets a failed read out of `request`; later ones call `onError`.
                                            subscriber.onError(e)
                                        }
                                    }
                            },
                        )

                    override fun onNext(item: ByteBuffer) = subscriber.onNext(item)

                    override fun onError(throwable: Throwable) = subscriber.onError(throwable)

                    override fun onComplete() = subscriber.onComplete()
                },
            )

        fun lastReadNanos(): Long? = current.get()?.lastReadNanos

        fun release(hasResponse: Boolean) {
            releasedWith = hasResponse
            val stream = current.getAndSet(null) ?: return
            if (hasResponse) stream.close() else stream.abandon()
        }
    }

    /**
     * Test seam: opens a single streaming subscription's InputStream directly — the stream the
     * `ofInputStream` supplier would hand the JDK — so a test can read it on a thread of its choosing,
     * hold it un-drained and close it, or read it to its end. The body's own `contentLength()` bounds
     * the writer, as on the production path. Each call drives [body]'s `writeTo` once, so a one-shot
     * [body] supports a single call — the same once-only use the production path enforces.
     */
    @JvmSynthetic
    internal fun openSubscriptionStreamForTest(body: SdkRequestBody): InputStream =
        newSubscriptionStream(body, body.contentLength())

    /**
     * Builds one subscription's InputStream: a fresh pipe pair plus a writer task draining
     * [body] into it, bounded by its declared [length] (negative when unknown). Returns the read end
     * wrapped in a [SubscriptionInputStream].
     *
     * Only the writer task ends the real pipe cleanly, in its `finally`, after it has recorded any
     * failure; the reader's [SubscriptionInputStream.close] only tears it down. The body writes
     * through a [BodyOutputStream] view of the pipe whose `close()` only flushes, so a body that
     * closes its sink — directly, through `sink.outputStream()`, or via a library that closes its
     * target — cannot end the pipe before its own failure is recorded. The pipe therefore ends
     * cleanly only after `writeTo`, the closing of the sink, [BodyOutputStream.finish] (which
     * releases a known-length body's withheld final byte), and the short-body length check have all
     * completed, and any failure is visible to the reader before it can observe end-of-stream.
     * Thread interruption in the writer is honoured per the repo convention: the flag is restored
     * before the task exits (a socket timeout raised by the body is a timeout, not an interrupt,
     * and does not set it).
     */
    private fun newSubscriptionStream(
        body: SdkRequestBody,
        length: Long,
    ): SubscriptionInputStream {
        val pipeIn = PipedInputStream(PIPE_BUFFER_BYTES)
        val pipeOut = PipedOutputStream(pipeIn)
        val writerFailure = AtomicReference<Throwable?>()
        val task =
            Runnable {
                try {
                    val target = BodyOutputStream(pipeOut, length, mayHaveReachedServer = true)
                    val sink = Io.provider.sink(target)
                    body.writeTo(sink)
                    // Pushes the sink's buffered tail into the pipe while a failure can still be
                    // recorded; a no-op if the body already closed the sink. Never closes the pipe.
                    sink.close()
                    // Only now, with the write known to have succeeded, is the final byte released.
                    target.finish()
                    // Check for short body BEFORE closing the pipe so our non-retryable failure is
                    // recorded ahead of the JDK's own retryable declared-length check.
                    if (length >= 0L && target.bytesWritten != length) {
                        throw NetworkException(
                            "request body wrote ${target.bytesWritten} bytes, fewer than its declared length of " +
                                "$length bytes",
                            isRetryable = false,
                            mayHaveReachedServer = true,
                        )
                    }
                } catch (t: Throwable) {
                    writerFailure.set(classifyStreamedBodyFailure(t))
                    logWriterFailure(t)
                    if ((t is InterruptedIOException && t !is SocketTimeoutException) || t is InterruptedException) {
                        // e.g. the writer Future was cancelled when the subscription was torn down.
                        // Restored for the repo convention (and any future non-pooled executor); the
                        // pool clears it before its next task, so no test can observe it today.
                        Thread.currentThread().interrupt()
                    }
                } finally {
                    closeQuietly(pipeOut)
                }
            }
        val writer: Future<*> = bodyWriterExecutor.submit(task)
        return SubscriptionInputStream(pipeIn, pipeOut, writer, writerFailure)
    }

    private fun classifyStreamedBodyFailure(t: Throwable): Throwable {
        val wireIo = extractWireFailure(t) ?: return t
        if (wireIo is InterruptedIOException && wireIo !is SocketTimeoutException) {
            return wireIo
        }
        if (wireIo is NetworkException && wireIo.mayHaveReachedServer) {
            return wireIo
        }
        val classified = TransportFailures.classifyAsync(wireIo, Call.NONE)
        val isRetryable = (classified as? RetryClassifiable)?.isRetryable ?: false
        return NetworkException(
            message = wireIo.message ?: "Request body write failed",
            cause = wireIo,
            isRetryable = isRetryable,
            mayHaveReachedServer = true,
        )
    }

    private fun extractWireFailure(t: Throwable): IOException? =
        when (t) {
            is IOException -> t
            is TransportException, is CallTimeoutException, is CallCancelledException -> t.cause as? IOException
            else -> null
        }

    /**
     * The stream an SDK body's sink writes into: forwards every byte to [target] but never closes
     * it, and holds the body to its [declaredLength].
     *
     * **Close shield.** `close()` only flushes [target]. The owner of [target] closes it — the
     * streaming writer task in its `finally`, after recording any failure — so a body that closes its
     * own sink cannot end the request body behind the writer's back.
     *
     * **Length bound.** When [declaredLength] is known (`>= 0`), a write that would take the running
     * total past it is rejected with a non-retryable [NetworkException] before any of its bytes
     * reach [target], and every write after it is rejected too. Neither the eager copy nor the JDK
     * ever sees more bytes than the body declared. The rejection is remembered, so the owner can
     * still fail the send via [finish] when the body caught and swallowed it — for instance around
     * its own `close()` — which would otherwise let exactly [declaredLength] of a longer body
     * through as if it were whole.
     *
     * **Withheld final byte.** When [declaredLength] is known and positive, the write that reaches
     * it forwards all but its last byte; that byte reaches [target] only in [finish], which the owner
     * calls once the body's write has succeeded. A write that fails after producing every declared
     * byte — the body throwing at the very end, or overrunning a length that is a multiple of its
     * write size — therefore leaves [target] one byte short, so the JDK aborts the request instead of
     * completing it on the wire and the server never receives a complete body that the send then
     * reports as failed.
     *
     * **Failed writes.** An [IOException] that [target] raises on a write (the pipe reporting "Read
     * end dead", an interrupted wait for space, …) is rethrown and remembered: every later write is
     * rejected, and [finish] fails, with an [IOException] whose cause is that failure. A body — or a
     * layer between the body and this stream — that catches and swallows the failed write therefore
     * still fails the send, rather than letting the writer end the pipe cleanly with the body cut
     * short (an unknown-length body would otherwise complete as if whole) or carrying a gap. The
     * later failures are fresh exceptions, so a `use { }` block that suppresses a close failure into
     * the original never sees the same instance twice.
     *
     * Used by one thread at a time, with accesses ordered by happens-before (the writer task, a
     * helper thread the body joins before returning, or the caller on the eager path).
     */
    private class BodyOutputStream(
        private val target: OutputStream,
        private val declaredLength: Long,
        private val mayHaveReachedServer: Boolean,
    ) : OutputStream() {
        /** Bytes accepted from the body so far, including a withheld final byte. */
        var bytesWritten: Long = 0L
            private set

        /** Set once a write was rejected for exceeding [declaredLength]; never cleared. */
        private var overrun = false

        /** The first [IOException] [target] raised on a write, or `null`; never cleared. */
        private var writeFailure: IOException? = null

        /** The withheld final declared byte (`0..255`), or [NO_HELD_BYTE]. */
        private var heldByte = NO_HELD_BYTE

        /**
         * Completes a successful write. Throws the over-length non-retryable [NetworkException] if
         * any write was rejected for exceeding [declaredLength], and an [IOException] caused by
         * the failure if a write to [target] failed — in both cases even when the body caught and
         * swallowed the original; otherwise forwards the withheld final byte, if any, and flushes
         * [target].
         */
        fun finish() {
            if (overrun) throw overrunError()
            writeFailure?.let { throw earlierWriteFailure(it) }
            val held = heldByte
            if (held != NO_HELD_BYTE) {
                heldByte = NO_HELD_BYTE
                forward { target.write(held) }
            }
            target.flush()
        }

        override fun write(b: Int) {
            admit(1)
            if (endsAtDeclaredLength(1)) {
                heldByte = b and BYTE_MASK
            } else {
                forward { target.write(b) }
            }
            bytesWritten++
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            admit(len)
            if (len > 0 && endsAtDeclaredLength(len)) {
                forward { target.write(b, off, len - 1) }
                heldByte = b[off + len - 1].toInt() and BYTE_MASK
            } else {
                forward { target.write(b, off, len) }
            }
            bytesWritten += len
        }

        override fun flush() {
            target.flush()
        }

        override fun close() {
            target.flush()
        }

        /** Rejects a write after an earlier failed one, or one that would overrun [declaredLength]. */
        private fun admit(byteCount: Int) {
            writeFailure?.let { throw earlierWriteFailure(it) }
            if (declaredLength >= 0L && (overrun || bytesWritten + byteCount > declaredLength)) {
                overrun = true
                throw overrunError()
            }
        }

        /** Runs one write to [target], remembering the [IOException] it raises before rethrowing it. */
        private inline fun forward(write: () -> Unit) {
            try {
                write()
            } catch (e: IOException) {
                writeFailure = e
                throw e
            }
        }

        private fun earlierWriteFailure(cause: IOException): IOException =
            IOException("an earlier write of the request body failed; the body was not sent in full", cause)

        /** Whether a write of [byteCount] (> 0) accepted bytes ends exactly at the declared length. */
        private fun endsAtDeclaredLength(byteCount: Int): Boolean =
            declaredLength > 0L && bytesWritten + byteCount == declaredLength

        private fun overrunError(): NetworkException =
            NetworkException(
                "request body wrote more than its declared length of $declaredLength bytes",
                isRetryable = false,
                mayHaveReachedServer = mayHaveReachedServer,
            )

        private companion object {
            const val NO_HELD_BYTE: Int = -1
            const val BYTE_MASK: Int = 0xFF
        }
    }

    /**
     * Stand-in stream handed to a **resent** subscription of a one-shot body. A consumed one-shot
     * body cannot be replayed, so rather than ship a truncated/empty body the stream fails its
     * first read with an [UncheckedIOException] (unchecked for the reason given on
     * [SubscriptionInputStream]), which reaches the subscriber's `onError` and fails the send.
     */
    private class ResendRefusedInputStream : InputStream() {
        override fun read(): Int = throw resendError()

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = throw resendError()

        private fun resendError(): UncheckedIOException {
            val message =
                "one-shot request body cannot be re-sent (the JDK client attempted an internal resend, " +
                    "e.g. a redirect it followed, a proxy-auth retry or an HTTP/2 GOAWAY replay); " +
                    "supply a replayable body"
            return UncheckedIOException(message, IOException(message))
        }
    }

    private fun logWriterFailure(t: Throwable) {
        log.atDebug()
            .event("transport.jdkhttp.body.write.failed")
            .field("error.message", t.message.orEmpty())
            .log("piped body writer ended with a failure")
    }

    /**
     * The read end of one streaming subscription: wraps its [PipedInputStream] to fail the send on
     * a body-write failure, and to tear the subscription down on close.
     *
     * **Failure propagation.** Two things must not read as a clean end of the body:
     *
     *  - When the writer recorded a failure in [writerFailure], end-of-stream is not a clean end:
     *    [read] throws a [BodyWriteFailure] (an [UncheckedIOException]) carrying the writer's
     *    failure (every later read throws again).
     *  - An [IOException] the pipe itself raises while this stream is still open — "Write end dead"
     *    or "Pipe broken" once the last thread that wrote into it has exited without the
     *    writer closing it (e.g. a body that wrote from a helper thread), or an
     *    [InterruptedIOException] on the reading thread, whose interrupt flag is then restored — is
     *    rethrown the same way, unchecked, with the pipe's exception as the cause. The writer
     *    recorded nothing in that case, because the body never threw. That liveness check can also
     *    fail a valid body that wrote from a helper thread and is still writing; it fails loudly
     *    rather than truncating, and replacing the pipe is tracked in #481. Because the JDK does not
     *    reliably close a stream whose read threw, this failure first tears the subscription down
     *    (see "Teardown") without marking the stream closed, so every later read fails on the
     *    closed pipe and is rethrown unchecked the same way.
     *
     * Both must be unchecked because the JDK 11 `ofInputStream` reader catches a checked
     * `IOException` from `read` and treats it as end-of-stream without closing the stream, so the
     * request would complete with a truncated body; an unchecked exception escapes that catch and
     * fails the send.
     *
     * **Reads after the end.** Once the stream has been closed, a read reports end-of-stream: the JDK 11
     * reader reads once more after it has closed the stream at a normal end-of-stream, and a client whose
     * HTTP/2 upload was refused early may read on when the server grants the connection more window. It
     * sends nothing more of that body, but on JDK 17 and 21 a failed read would fail the response the caller
     * is reading. After [abandon] a read fails as after a failed write: JDK 11 reports a timeout before it
     * closes the connection, so an end-of-stream could still complete a chunked body cut short.
     *
     * **Teardown.** Closing the read end also cancels the writer [Future] and closes the
     * [PipedOutputStream] write end, so a writer blocked in `PipedOutputStream.write` (or a body
     * blocked elsewhere) is released instead of pinning its thread and the body's resources. This
     * kill switch runs when the stream is closed — by the JDK's `ofInputStream` reader at
     * end-of-stream on every supported JDK, or by [release] when the exchange has a response — when it
     * is abandoned, and when a read fails because the pipe itself failed. A read that fails with a
     * recorded writer failure does not need it: that writer has already finished and closed its end.
     * Teardown is idempotent: the stream may be closed more than once, including after a failed read has
     * torn it down.
     */
    private class SubscriptionInputStream(
        private val pipeIn: PipedInputStream,
        private val pipeOut: PipedOutputStream,
        private val writer: Future<*>,
        private val writerFailure: AtomicReference<Throwable?>,
    ) : FilterInputStream(pipeIn) {
        /**
         * Set as the first step of [close], so a read that fails because the stream was closed is
         * told apart from a pipe failure while it was open.
         */
        @Volatile
        private var closed = false

        /** See [JdkRequestBodyAdapter.lastReadNanos]. */
        @Volatile
        var lastReadNanos: Long = System.nanoTime()
            private set

        override fun read(): Int = checkEndOfStream(readPipe { pipeIn.read() })

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = checkEndOfStream(readPipe { pipeIn.read(b, off, len) })

        /**
         * Runs one pipe [read], surfacing an [IOException] the pipe raises while the stream is open
         * as an [UncheckedIOException] after tearing the subscription down (see "Failure
         * propagation"). After [close] it is the end of the stream.
         */
        private inline fun readPipe(read: () -> Int): Int =
            try {
                read().also { lastReadNanos = System.nanoTime() }
            } catch (e: IOException) {
                if (closed) return END_OF_STREAM
                if (e is InterruptedIOException) {
                    // PipedInputStream reports an interrupted wait without restoring the flag.
                    Thread.currentThread().interrupt()
                }
                // The send fails here, and the JDK may never close this stream; release the writer
                // now. `closed` stays false, so later reads keep failing unchecked on the closed pipe.
                tearDown()
                val message = "request body pipe failed; the body was not sent in full"
                throw UncheckedIOException(message, IOException(message, e))
            }

        private fun checkEndOfStream(n: Int): Int {
            if (n == END_OF_STREAM && !closed) {
                writerFailure.get()?.let { cause ->
                    val message = "request body write failed; the body was not sent in full"
                    throw BodyWriteFailure(cause, message)
                }
            }
            return n
        }

        override fun close() {
            // Interrupt/cancel the writer first so a thread parked in PipedOutputStream.write
            // wakes up, then close both pipe ends. Order matters: closing pipeOut alone does
            // not unblock a writer mid-write, so the cancel(true) is what frees the thread.
            //
            // Deliberately does NOT call super.close(): FilterInputStream.close() would close
            // only the wrapped read end, but teardown here must also cancel the writer and
            // close the write end. closeQuietly(pipeIn) in tearDown covers the read end.
            //
            // `closed` is set before any pipe end is closed, so a read failing on the closed pipe
            // always sees it and reports end-of-stream (see readPipe).
            closed = true
            tearDown()
        }

        /** Ends the subscription of an exchange that failed: unless already closed, every later read fails. */
        fun abandon() {
            writerFailure.compareAndSet(null, IOException("the exchange ended before its body was sent"))
            tearDown()
        }

        /** The kill switch: cancels the writer, then closes both pipe ends. Idempotent. */
        private fun tearDown() {
            writer.cancel(true)
            closeQuietly(pipeOut)
            closeQuietly(pipeIn)
        }
    }
}

/**
 * Marker carrying a streamed request-body writer's failure across the `BodyPublisher` boundary so
 * `bridgeAsyncResponse` and `classifyExecutionFailure` can unwrap it, letting non-`IOException`
 * failures propagate unchanged and preserving non-retryable length-mismatch or classified
 * [NetworkException] flags (TRANSPORT-18).
 *
 * Extends [UncheckedIOException] because the JDK 11 `ofInputStream` reader treats a checked
 * `IOException` from `read` as clean end-of-stream and rethrows an [UncheckedIOException] out of
 * `subscription.request(n)`.
 */
internal class BodyWriteFailure(
    val original: Throwable,
    message: String,
) : UncheckedIOException(message, original as? IOException ?: IOException(message, original))
