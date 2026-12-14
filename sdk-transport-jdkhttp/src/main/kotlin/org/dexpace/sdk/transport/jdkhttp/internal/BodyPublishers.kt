/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Io
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.UncheckedIOException
import java.net.http.HttpRequest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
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
 *  - **Eager path (`0 ≤ contentLength ≤ 64 KiB`)** — drain the body into an in-memory
 *    [org.dexpace.sdk.core.io.Buffer] via the active [Io.provider], snapshot to a `ByteArray`,
 *    hand to `BodyPublishers.ofByteArray`. The JDK reads the array deterministically; no extra
 *    threads, no piped-stream coordination. Eager buffering is acceptable up to 64 KiB
 *    because the body would have to be materialised in the publisher anyway and small
 *    bodies do not benefit from streaming.
 *
 *  - **Streaming path (`contentLength > 64 KiB` or `-1L` (unknown))** — return a
 *    `BodyPublishers.ofInputStream` whose supplier creates a **fresh**
 *    [PipedOutputStream] / [PipedInputStream] pair and a **fresh** writer task on every
 *    invocation. A daemon writer thread drains `body.writeTo(...)` into the OutputStream;
 *    the publisher reads from the InputStream. The body is never buffered whole. A known
 *    length is declared to the JDK (`BodyPublishers.fromPublisher(publisher, length)`) so the
 *    request is framed with `Content-Length`; only an unknown length is sent chunked (HTTP/1.1).
 *    See "Per-subscription pipes and one-shot bodies" below for why the pipe and writer are
 *    created lazily, per-subscription, rather than once.
 *
 * The 64 KiB threshold matches the spec; not exposed via the builder. Justification: the
 * pipe coordination overhead measurably exceeds the buffer cost below this size, and
 * holding 64 KiB in heap is uncontroversial.
 *
 * ## Per-subscription pipes and one-shot bodies
 *
 * The JDK invokes the `ofInputStream` supplier **once per subscription**, and it re-subscribes
 * the same publisher on internal resends — notably the 407 proxy-auth retry driven by the
 * `ProxyAuthenticator` this transport installs, and HTTP/2 `GOAWAY` replays. A supplier that
 * returned one shared, already-draining stream would hand the second subscription an exhausted
 * pipe, so the authenticated retry would carry a truncated or empty body. The supplier therefore
 * constructs a new pipe + writer each time.
 *
 * A **replayable** body produces the same bytes on every `writeTo`, so each subscription streams
 * the full body straight from the source — no buffering, any number of resends.
 *
 * A **non-replayable** (one-shot) body can be written only once, so only the **first**
 * subscription streams it (directly from the source, never buffered up front). A later
 * subscription cannot replay the consumed body and fails loudly with a "supply a replayable
 * body" error instead of shipping a truncated or empty body — the consume-once discipline of the
 * SDK's single-use bodies. Callers that need the proxy-auth / `GOAWAY` resend to succeed must
 * supply a replayable body. See [streamingPublisher].
 *
 * ## Write failures
 *
 * A body whose `writeTo` throws part-way must fail the send, never complete it truncated. The
 * writer records its failure **before** closing the pipe, and the subscription stream turns the
 * resulting end-of-stream into an [java.io.UncheckedIOException] carrying the cause. The exception must be unchecked: the JDK 11 `ofInputStream` reader swallows
 * a checked `IOException` from `read` as a silent end-of-stream, which would let a truncated body
 * complete as if whole. See [SubscriptionInputStream].
 *
 * ## Writer thread lifecycle
 *
 * [bodyWriterExecutor] is process-wide and daemon-threaded — JVM shutdown reaps any
 * stranded writers without an explicit close hook. Threads are named
 * `dexpace-jdkhttp-body-writer` so they are identifiable in thread dumps.
 *
 * A subscription that is acquired but never drained (connect failure, cancellation before
 * the body is sent) would otherwise strand its writer thread blocked in
 * `PipedOutputStream.write`. The returned [PipedInputStream] is wrapped so that closing it
 * — which the JDK does when it abandons a subscription — cancels the writer [Future] and
 * closes the pipe's output end, unblocking the stuck writer.
 *
 * ## Thread-safety
 *
 * Each call to [adaptBody] creates a fresh `BodyPublisher`; each subscription to a streaming
 * publisher creates a fresh pipe + writer. The only state shared between subscriptions of one
 * publisher is a one-shot body's atomic first-subscription flag; nothing is shared between
 * publishers.
 */
internal object BodyPublishers {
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

    private val log: ClientLogger = ClientLogger("org.dexpace.sdk.transport.jdkhttp.BodyPublishers")

    /**
     * Daemon-thread executor shared across all `JdkHttpTransport` instances. Used only by the
     * streaming-body path. The executor is created lazily on first use and never shut down —
     * threads are daemon, so JVM shutdown reaps any survivors.
     *
     * `newCachedThreadPool` is the right pool shape for a fan-in of bounded-life producer
     * tasks: idle threads time out after 60 s, peak concurrency is bounded only by request
     * concurrency (one thread per concurrent large body), and there is no head-of-line
     * blocking from a fixed pool.
     */
    private val bodyWriterExecutor: ExecutorService by lazy {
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
            eagerPublisher(body)
        } else {
            streamingPublisher(body, length)
        }
    }

    /**
     * Drains [body] into a fresh in-memory [org.dexpace.sdk.core.io.Buffer] obtained from the
     * active [Io.provider], snapshots to a byte array, and wraps in
     * [HttpRequest.BodyPublishers.ofByteArray]. The buffer is discarded after snapshot — its
     * memory is released when the array is handed off.
     */
    private fun eagerPublisher(body: SdkRequestBody): HttpRequest.BodyPublisher {
        val buffer = Io.provider.buffer()
        body.writeTo(buffer)
        return HttpRequest.BodyPublishers.ofByteArray(buffer.snapshot())
    }

    /**
     * Streaming publisher for bodies larger than the eager threshold (or of unknown length), with
     * [length] the body's declared `contentLength()`.
     *
     * The JDK calls the `ofInputStream` supplier **once per subscription** and re-subscribes on
     * internal resends (407 proxy-auth retry, HTTP/2 `GOAWAY` replay), so the supplier mints a fresh
     * pipe + writer per subscription (see [newSubscriptionStream]) and each subscription streams the
     * body from its source. Nothing is buffered up front: a body that is large or of unknown length
     * is exactly the body that must not be materialised into a `ByteArray`/`Buffer`.
     *
     * **Replayable body.** Every `writeTo` produces the same bytes, so every subscription (the
     * first and any resend) streams the full body straight from the source.
     *
     * **Non-replayable (one-shot) body.** Only the first subscription streams the body. A later
     * subscription gets a [ResendRefusedInputStream], which fails the resend loudly instead of
     * shipping a truncated or empty body. Buffering the body up front so resends could succeed
     * would re-import the OOM hazard this path exists to avoid (a 2 GiB upload would need 2 GiB of
     * heap, and a body above the byte-array limit would fail outright), so callers that need
     * proxy-auth / `GOAWAY` resend support must supply a replayable body.
     *
     * **Length.** `ofInputStream` always reports an unknown length, which the JDK frames as chunked.
     * A known [length] is therefore re-declared via [HttpRequest.BodyPublishers.fromPublisher], so
     * the request carries `Content-Length` and the JDK fails the send if the body produces fewer
     * or more bytes than it declared.
     */
    private fun streamingPublisher(
        body: SdkRequestBody,
        length: Long,
    ): HttpRequest.BodyPublisher {
        val publisher =
            if (body.isReplayable()) {
                HttpRequest.BodyPublishers.ofInputStream { newSubscriptionStream(body) }
            } else {
                // Created once per publisher and captured by the supplier: admits exactly the
                // first subscription to stream the one-shot body.
                val firstSubscription = AtomicBoolean(true)
                HttpRequest.BodyPublishers.ofInputStream {
                    if (firstSubscription.compareAndSet(true, false)) {
                        newSubscriptionStream(body)
                    } else {
                        log.atVerbose()
                            .event("transport.jdkhttp.body.oneshot.resend")
                            .log("one-shot streaming body re-subscribed; failing the resend loudly")
                        ResendRefusedInputStream()
                    }
                }
            }
        // The streaming path only sees lengths above the eager threshold (> 0, as fromPublisher
        // requires) or a negative "unknown" sentinel.
        return if (length < 0L) publisher else HttpRequest.BodyPublishers.fromPublisher(publisher, length)
    }

    /**
     * Test seam: opens a single streaming subscription's InputStream directly, bypassing the
     * `ofInputStream` publisher's own reader thread so a test can hold the stream un-drained and
     * close it, or read it to its end. Each call drives [body]'s `writeTo` once, so a one-shot
     * [body] supports a single call — the same once-only use the production path enforces.
     */
    @JvmSynthetic
    internal fun openSubscriptionStreamForTest(body: SdkRequestBody): InputStream = newSubscriptionStream(body)

    /**
     * Builds one subscription's InputStream: a fresh pipe pair plus a writer task draining
     * [body] into it. Returns the read end wrapped in a [SubscriptionInputStream].
     *
     * The writer records any failure **before** closing the pipe (the `finally` below), so by the
     * time the reader can observe end-of-stream the failure is visible to it and the send fails
     * rather than completing a truncated body. A clean close happens only after the whole body has
     * been written and flushed. Thread interruption in the writer is honoured per the repo
     * convention: the flag is restored before the task exits.
     */
    private fun newSubscriptionStream(body: SdkRequestBody): InputStream {
        val pipeIn = PipedInputStream(PIPE_BUFFER_BYTES)
        val pipeOut = PipedOutputStream(pipeIn)
        val writerFailure = AtomicReference<Throwable?>()
        val task =
            Runnable {
                try {
                    val sink = Io.provider.sink(pipeOut)
                    body.writeTo(sink)
                    // Push the buffered tail through while a failure can still be recorded. The
                    // sink owns nothing but pipeOut, which the finally block closes.
                    sink.flush()
                } catch (t: Throwable) {
                    writerFailure.set(t)
                    if (t is InterruptedIOException || t is InterruptedException) {
                        // e.g. the writer Future was cancelled when the subscription was abandoned.
                        Thread.currentThread().interrupt()
                    }
                    logWriterFailure(t)
                } finally {
                    closeQuietly(pipeOut)
                }
            }
        val writer: Future<*> = bodyWriterExecutor.submit(task)
        return SubscriptionInputStream(pipeIn, pipeOut, writer, writerFailure)
    }

    /**
     * Stand-in stream handed to a **resent** subscription of a one-shot body. A consumed one-shot
     * body cannot be replayed, so rather than ship a truncated/empty body the stream fails its
     * first read with an [UncheckedIOException] (unchecked for the reason given on
     * [SubscriptionInputStream]): on JDK 11 it surfaces on the subscriber's `request` stack, on
     * later JDKs through the subscriber's `onError`, and either way the send fails.
     */
    private class ResendRefusedInputStream : InputStream() {
        override fun read(): Int = throw resendError()

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = throw resendError()

        private fun resendError(): UncheckedIOException =
            UncheckedIOException(
                IOException(
                    "one-shot request body cannot be re-sent (the JDK transport attempted an internal " +
                        "resend, e.g. proxy-auth retry or HTTP/2 GOAWAY replay); supply a replayable body",
                ),
            )
    }

    private fun logWriterFailure(t: Throwable) {
        log.atVerbose()
            .event("transport.jdkhttp.body.write.failed")
            .field("error.message", t.message ?: "")
            .log("piped body writer failed; failing the send")
    }

    private fun closeQuietly(closeable: Closeable) {
        try {
            closeable.close()
        } catch (_: IOException) {
            // Best-effort teardown — the peer end may already be closed.
        }
    }

    /**
     * The read end of one streaming subscription: wraps its [PipedInputStream] to fail the send on
     * a body-write failure, and to tear the subscription down on close.
     *
     * **Failure propagation.** When the writer recorded a failure in [writerFailure], end-of-stream
     * is not a clean end: [read] throws an [UncheckedIOException] wrapping an [IOException] whose
     * cause is the writer's failure (every later read throws again). The exception must be
     * unchecked because the JDK 11 `ofInputStream` reader catches a checked `IOException` from
     * `read` and treats it as end-of-stream, so the request would complete with a truncated body;
     * an unchecked exception escapes that catch and fails the send.
     *
     * **Teardown.** Closing the read end also cancels the writer [Future] and closes the
     * [PipedOutputStream] write end. Without this, a JDK subscription that is acquired and then
     * abandoned (connect failure, cancellation before the body is sent) would leave the writer
     * thread blocked indefinitely in `PipedOutputStream.write`, pinning the writer thread and the
     * body's resources. `close()` is idempotent: the JDK may close the supplied stream more than once.
     */
    private class SubscriptionInputStream(
        private val pipeIn: PipedInputStream,
        private val pipeOut: PipedOutputStream,
        private val writer: Future<*>,
        private val writerFailure: AtomicReference<Throwable?>,
    ) : FilterInputStream(pipeIn) {
        override fun read(): Int = checkEndOfStream(pipeIn.read())

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = checkEndOfStream(pipeIn.read(b, off, len))

        private fun checkEndOfStream(n: Int): Int {
            if (n == -1) {
                writerFailure.get()?.let { cause ->
                    throw UncheckedIOException(
                        IOException("request body write failed; the body was not sent in full", cause),
                    )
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
            // close the write end. closeQuietly(pipeIn) below covers the read end.
            writer.cancel(true)
            closeQuietly(pipeOut)
            closeQuietly(pipeIn)
        }
    }
}
