/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.http.response.exception.Retryable
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.io.OkioIoProvider
import java.io.IOException
import java.io.InterruptedIOException
import java.io.UncheckedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.channels.ClosedByInterruptException
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unit tests for [TransportFailures] (SD-29, SD-32).
 *
 * Replaces `sdk-transport-jdkhttp/.../internal/TransportFailuresTest.kt` deleted in S5 Commit 3:
 * - `a bare transport IOException is wrapped as a retryable NetworkException` → ported in `classifyAsync` test
 * - `a CompletionException-wrapped IOException is unwrapped then mapped` → ported in `classifyAsync` test
 * - `an interrupt-derived failure is returned untouched` → updated to SD-29 flag-based rules (kept on
 *   cancelled call or interrupted thread; mapped to retryable `NetworkException` on clean call)
 * - `an UncheckedIOException is wrapped as a retryable NetworkException` → ported in `classifyAsync` test
 * - `an IOException that merely wraps an UncheckedIOException surfaces the inner message` → ported here
 * - `a non-IO failure is returned untouched` → ported in `classifyAsync` test
 * - `nested envelopes are stripped down to the root IOException` → ported in `classifyAsync` test
 * - `an envelope with no cause is returned untouched` → ported in `classifyAsync` test
 */
class TransportFailuresTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `checkBeforeSend enforces cancelled, call deadline, thread interrupt, and attempt deadline in order`() {
        val clock = FixedClock()
        val live = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(5)).build(), clock)
        TransportFailures.checkBeforeSend(live)

        // Cancelled wins over everything
        val cancelled = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), clock)
        cancelled.cancel()
        clock.advance(Duration.ofSeconds(10))
        assertFailsWith<InterruptedIOException> { TransportFailures.checkBeforeSend(cancelled) }

        // Call deadline wins over thread interrupt
        val expiredCall =
            Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), FixedClock())
        (expiredCall.clock as FixedClock).advance(Duration.ofSeconds(2))
        Thread.currentThread().interrupt()
        try {
            assertFailsWith<DeadlineExceededException> { TransportFailures.checkBeforeSend(expiredCall) }
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must stay set")
        } finally {
            Thread.interrupted()
        }

        // Thread interrupt on NONE and on live call
        Thread.currentThread().interrupt()
        try {
            assertFailsWith<InterruptedIOException> { TransportFailures.checkBeforeSend(Call.NONE) }
            assertFailsWith<InterruptedIOException> {
                TransportFailures.checkBeforeSend(Call(Call.nextId(), RequestOptions.EMPTY, FixedClock()))
            }
        } finally {
            Thread.interrupted()
        }

        // Attempt deadline with call time left -> retryable NetworkException
        val attemptClock = FixedClock()
        val attemptExpired =
            Call(
                Call.nextId(),
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(30))
                    .attemptTimeout(Duration.ofSeconds(1))
                    .build(),
                attemptClock,
            )
        attemptExpired.startAttemptDeadline()
        attemptClock.advance(Duration.ofSeconds(2))
        val netEx = assertFailsWith<NetworkException> { TransportFailures.checkBeforeSend(attemptExpired) }
        assertTrue(netEx.isRetryable)
    }

    @Test
    fun `classify applies strict priority order over flags, interrupt, timeouts, and generic IOExceptions`() {
        // 1. Cancelled call -> InterruptedIOException with cause kept
        val cancelled = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock()).apply { cancel() }
        val rawIo = IOException("socket closed")
        val cancelOut = TransportFailures.classify(rawIo, cancelled)
        assertIs<InterruptedIOException>(cancelOut)
        assertFalse(cancelOut is SocketTimeoutException)
        assertSame(rawIo, cancelOut.cause)

        // Cancelled call with SocketTimeoutException still classifies as plain InterruptedIOException
        val ste = SocketTimeoutException("read timed out")
        val cancelSte = TransportFailures.classify(ste, cancelled)
        assertIs<InterruptedIOException>(cancelSte)
        assertFalse(cancelSte is SocketTimeoutException)
        assertSame(ste, cancelSte.cause)

        // 2. Call deadline passed -> DeadlineExceededException (isRetryable = false)
        val clock = FixedClock()
        val deadlineCall = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), clock)
        clock.advance(Duration.ofSeconds(2))
        val deadlineOut = TransportFailures.classify(SocketTimeoutException("timed out"), deadlineCall)
        assertIs<DeadlineExceededException>(deadlineOut)
        assertFalse(deadlineOut.isRetryable)

        // 3. Thread interrupt flag set -> InterruptedIOException even for ClosedByInterruptException
        val live = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock())
        Thread.currentThread().interrupt()
        try {
            val cbie = ClosedByInterruptException()
            val intOut = TransportFailures.classify(cbie, live)
            assertIs<InterruptedIOException>(intOut)
            assertSame(cbie, intOut.cause)
            assertTrue(Thread.currentThread().isInterrupted, "classify must keep the interrupt flag")

            val existing = InterruptedIOException("already interrupted")
            assertSame(existing, TransportFailures.classify(existing, live))
        } finally {
            Thread.interrupted()
        }

        // 4. SocketTimeoutException or attempt deadline -> retryable NetworkException
        val timeoutOut = TransportFailures.classify(SocketTimeoutException("connect timed out"), live)
        assertIs<NetworkException>(timeoutOut)
        assertTrue(timeoutOut.isRetryable)

        // 5. Other IOException -> retryable NetworkException; existing NetworkException returned as-is
        val genericOut = TransportFailures.classify(IOException("reset"), live)
        assertIs<NetworkException>(genericOut)
        assertSame(genericOut, TransportFailures.classify(genericOut, live))
    }

    @Test
    fun `interrupted restores thread interrupt flag and returns InterruptedIOException with cause`() {
        val call = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock())
        val cause = InterruptedException("wait interrupted")
        assertFalse(Thread.currentThread().isInterrupted)
        try {
            val result = TransportFailures.interrupted(cause, call)
            assertTrue(Thread.currentThread().isInterrupted, "interrupted() must restore the thread flag")
            assertSame(cause, result.cause)
            assertEquals("wait interrupted", result.message)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `isBodyResendable and isCancelledOrInterrupted match SD-55 rules`() {
        val getReq = Request.builder().method(Method.GET).url(URL("https://api.example/")).build()
        assertTrue(TransportFailures.isBodyResendable(getReq))

        val replayablePost =
            Request.builder()
                .method(Method.POST)
                .url(URL("https://api.example/"))
                .body(RequestBody.create("hello"))
                .build()
        assertTrue(TransportFailures.isBodyResendable(replayablePost))

        val oneShot =
            Request.builder()
                .method(Method.POST)
                .url(URL("https://api.example/"))
                .body(RequestBody.create(Io.provider.source("one-shot".toByteArray())))
                .build()
        assertFalse(TransportFailures.isBodyResendable(oneShot))

        val live = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock())
        assertFalse(TransportFailures.isCancelledOrInterrupted(live))
        live.cancel()
        assertTrue(TransportFailures.isCancelledOrInterrupted(live))
    }

    @Test
    fun `classifyAsync unwraps envelopes, normalizes UncheckedIOException messages, and respects call flags`() {
        val bare = ConnectException("connection refused")
        val bareMapped = TransportFailures.classifyAsync(bare, Call.NONE)
        assertIs<NetworkException>(bareMapped)
        assertSame(bare, bareMapped.cause)
        assertTrue(bareMapped.isRetryable)

        val wrappedIo = IOException("reset by peer")
        val envMapped = TransportFailures.classifyAsync(CompletionException(wrappedIo), Call.NONE)
        assertIs<NetworkException>(envMapped)
        assertSame(wrappedIo, envMapped.cause)

        val nestedRoot = IOException("tls handshake failure")
        val nestedMapped =
            TransportFailures.classifyAsync(CompletionException(ExecutionException("exec", nestedRoot)), Call.NONE)
        assertIs<NetworkException>(nestedMapped)
        assertSame(nestedRoot, nestedMapped.cause)

        val unchecked = UncheckedIOException(IOException("request body write failed"))
        val uncheckedMapped = TransportFailures.classifyAsync(CompletionException(unchecked), Call.NONE)
        assertIs<NetworkException>(uncheckedMapped)
        assertSame(unchecked, uncheckedMapped.cause)
        assertTrue(uncheckedMapped.isRetryable)

        val msg = "request body write failed; the body was not sent in full"
        val uncheckedWithMsg = UncheckedIOException(msg, IOException(msg))
        val wrapper = IOException(uncheckedWithMsg)
        val wrapperMapped = TransportFailures.classifyAsync(CompletionException(wrapper), Call.NONE)
        assertIs<NetworkException>(wrapperMapped)
        assertEquals(msg, wrapperMapped.message)
        assertSame(wrapper, wrapperMapped.cause)

        val ownMsg = IOException("connection reset while sending the body", uncheckedWithMsg)
        assertEquals(
            "connection reset while sending the body",
            TransportFailures.classifyAsync(ownMsg, Call.NONE).message,
        )

        val boom = IllegalStateException("not a transport failure")
        assertSame(boom, TransportFailures.classifyAsync(boom, Call.NONE))

        val emptyEnvelope = CompletionException("no cause", null)
        assertSame(emptyEnvelope, TransportFailures.classifyAsync(emptyEnvelope, Call.NONE))

        // Cancelled call classifies CancellationException and InterruptedIOException as InterruptedIOException
        val cancelled = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock()).apply { cancel() }
        val cancelMapped = TransportFailures.classifyAsync(CancellationException("aborted"), cancelled)
        assertIs<InterruptedIOException>(cancelMapped)
        val iio = InterruptedIOException("interrupted")
        assertSame(iio, TransportFailures.classifyAsync(CompletionException(iio), cancelled))
    }

    @Test
    fun `classifyAsync ignores the interrupt flag of the thread it runs on`() {
        val live = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock())
        val failures =
            listOf(
                ConnectException("refused"),
                SocketTimeoutException("timed out"),
                IOException("reset"),
                UncheckedIOException(IOException("body")),
            )
        for (call in listOf(Call.NONE, live)) {
            for (failure in failures) {
                Thread.currentThread().interrupt()
                val classified = TransportFailures.classifyAsync(CompletionException(failure), call)
                assertTrue(Thread.interrupted(), "the flag is the thread's own and must stay set")
                assertIs<NetworkException>(classified, "$failure")
                assertSame<Throwable?>(failure, classified.cause)
            }
        }
    }

    @Test
    fun `classifyAsync maps a CancellationException by the call's flags, keeping it as the cause`() {
        // TRANSPORT-32: a cancelled call gives an interrupted-I/O error with the cause kept, a call
        // past its deadline the deadline error, and any other call the cancellation unchanged.
        val cancelled = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock()).apply { cancel() }
        val onCancelled = CancellationException("aborted")
        val cancelMapped = TransportFailures.classifyAsync(CompletionException(onCancelled), cancelled)
        assertIs<InterruptedIOException>(cancelMapped)
        assertSame(onCancelled, cancelMapped.cause)

        val clock = FixedClock()
        val expired = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), clock)
        clock.advance(Duration.ofSeconds(2))
        val onExpired = CancellationException("timer fired")
        val deadlineMapped = TransportFailures.classifyAsync(onExpired, expired)
        assertIs<DeadlineExceededException>(deadlineMapped)
        assertSame(onExpired, deadlineMapped.cause)

        val live = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock())
        val foreign = CancellationException("someone else's stage")
        assertSame(foreign, TransportFailures.classifyAsync(foreign, live))
        val wrappedForeign = CompletionException(foreign)
        assertSame(wrappedForeign, TransportFailures.classifyAsync(wrappedForeign, live), "unchanged means as given")
    }

    @Test
    fun `checkBeforeSendAsync ignores caller thread interrupt flag while enforcing call deadlines and cancellation`() {
        Thread.currentThread().interrupt()
        try {
            // Submitting thread interrupt does not fail non-blocking executeAsync
            TransportFailures.checkBeforeSendAsync(Call.NONE)
            val live = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock())
            TransportFailures.checkBeforeSendAsync(live)
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
        } finally {
            Thread.interrupted()
        }

        val clock = FixedClock()
        val expired = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), clock)
        clock.advance(Duration.ofSeconds(2))
        assertFailsWith<DeadlineExceededException> { TransportFailures.checkBeforeSendAsync(expired) }

        val cancelled = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock()).apply { cancel() }
        assertFailsWith<InterruptedIOException> { TransportFailures.checkBeforeSendAsync(cancelled) }
    }

    @Test
    fun `classify preserves Retryable IOExceptions and wrapped non-retryable Retryable causes`() {
        val live = Call(Call.nextId(), RequestOptions.EMPTY, FixedClock())
        val nonRetryable =
            object : IOException("non-retryable"), Retryable {
                override val isRetryable: Boolean = false
            }
        val deadline = DeadlineExceededException("nested deadline")
        val wrapped = IOException("outer", nonRetryable)
        val deepWrapped = IOException("l1", IOException("l2", nonRetryable))
        val cyclicA = IOException("a")
        val cyclicB = IOException("b", cyclicA)
        cyclicA.initCause(cyclicB)

        assertSame(nonRetryable, TransportFailures.classify(nonRetryable, live))
        assertSame(deadline, TransportFailures.classify(deadline, live))
        assertSame(wrapped, TransportFailures.classify(wrapped, live))
        assertSame(deepWrapped, TransportFailures.classify(deepWrapped, live))
        assertIs<NetworkException>(TransportFailures.classify(cyclicA, live))
    }
}
