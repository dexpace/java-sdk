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
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.ManualClock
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unit tests for [TransportFailures] covering pre-send checks, sync and async exception
 * classification, envelope unwrapping, and interrupt-flag handling (SD-29, SD-32).
 */
class TransportFailuresTest {
    @Test
    fun `checkBeforeSend enforces cancelled, call deadline, thread interrupt, and attempt deadline in order`() {
        val clock = ManualClock()
        val live = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(5)).build(), clock)
        TransportFailures.checkBeforeSend(live)

        // Cancelled wins over everything
        val cancelled = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), clock)
        cancelled.cancel()
        clock.advance(Duration.ofSeconds(10))
        assertFailsWith<InterruptedIOException> { TransportFailures.checkBeforeSend(cancelled) }

        // Call deadline wins over thread interrupt
        val expiredCall =
            Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), ManualClock())
        (expiredCall.clock as ManualClock).advance(Duration.ofSeconds(2))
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
                TransportFailures.checkBeforeSend(Call(Call.nextId(), RequestOptions.EMPTY, ManualClock()))
            }
        } finally {
            Thread.interrupted()
        }

        // Attempt deadline with call time left -> retryable NetworkException
        val attemptClock = ManualClock()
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
        val cancelled = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock()).apply { cancel() }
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
        val clock = ManualClock()
        val deadlineCall = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), clock)
        clock.advance(Duration.ofSeconds(2))
        val deadlineOut = TransportFailures.classify(SocketTimeoutException("timed out"), deadlineCall)
        assertIs<DeadlineExceededException>(deadlineOut)
        assertFalse(deadlineOut.isRetryable)

        // 3. Thread interrupt flag set -> InterruptedIOException even for ClosedByInterruptException
        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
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
    fun `classifyInterrupted restores thread interrupt flag and returns InterruptedIOException with cause`() {
        val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
        val cause = InterruptedException("wait interrupted")
        assertFalse(Thread.currentThread().isInterrupted)
        try {
            val result = TransportFailures.classifyInterrupted(cause, call)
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

        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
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
        val cancelled = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock()).apply { cancel() }
        val cancelMapped = TransportFailures.classifyAsync(CancellationException("aborted"), cancelled)
        assertIs<InterruptedIOException>(cancelMapped)
        val iio = InterruptedIOException("interrupted")
        assertSame(iio, TransportFailures.classifyAsync(CompletionException(iio), cancelled))
    }

    @Test
    fun `classifyAsync ignores the interrupt flag of the thread it runs on`() {
        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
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
        val cancelled = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock()).apply { cancel() }
        val onCancelled = CancellationException("aborted")
        val cancelMapped = TransportFailures.classifyAsync(CompletionException(onCancelled), cancelled)
        assertIs<InterruptedIOException>(cancelMapped)
        assertSame(onCancelled, cancelMapped.cause)

        val clock = ManualClock()
        val expired = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), clock)
        clock.advance(Duration.ofSeconds(2))
        val onExpired = CancellationException("timer fired")
        val deadlineMapped = TransportFailures.classifyAsync(onExpired, expired)
        assertIs<DeadlineExceededException>(deadlineMapped)
        assertSame(onExpired, deadlineMapped.cause)

        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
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
            val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            TransportFailures.checkBeforeSendAsync(live)
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
        } finally {
            Thread.interrupted()
        }

        val clock = ManualClock()
        val expired = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build(), clock)
        clock.advance(Duration.ofSeconds(2))
        assertFailsWith<DeadlineExceededException> { TransportFailures.checkBeforeSendAsync(expired) }

        val cancelled = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock()).apply { cancel() }
        assertFailsWith<InterruptedIOException> { TransportFailures.checkBeforeSendAsync(cancelled) }
    }

    @Test
    fun `classify preserves RetryClassifiable IOExceptions and wrapped non-retryable RetryClassifiable causes`() {
        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
        val nonRetryable =
            object : IOException("non-retryable"), RetryClassifiable {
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

    @Test
    fun `transport failure classification sets isRetryable and mayHaveReachedServer on classify and classifyAsync`() {
        data class Row(
            val label: String,
            val failure: IOException,
            val expectedRetryable: Boolean,
            val expectedReached: Boolean,
        )

        val rows =
            listOf(
                Row("UnknownHostException", java.net.UnknownHostException("no dns"), true, false),
                Row("ConnectException", ConnectException("connection refused"), true, false),
                Row("NoRouteToHostException", java.net.NoRouteToHostException("no route"), true, false),
                Row("SSLPeerUnverifiedException", javax.net.ssl.SSLPeerUnverifiedException("hostname"), false, false),
                Row(
                    "SSLException with CertificateException",
                    javax.net.ssl.SSLException("untrusted", java.security.cert.CertificateException("bad cert")),
                    false,
                    false,
                ),
                Row("ProtocolException", java.net.ProtocolException("bad status line"), false, true),
                Row("SocketTimeoutException", SocketTimeoutException("Read timed out"), true, true),
                Row(
                    "connect SocketTimeoutException (safe default)",
                    SocketTimeoutException("Connect timed out"),
                    true,
                    true,
                ),
                Row("SocketException", java.net.SocketException("Connection reset"), true, true),
                Row("EOFException", java.io.EOFException("unexpected eof"), true, true),
                Row("bare SSLException", javax.net.ssl.SSLException("broken record"), true, true),
                Row(
                    "bare SSLHandshakeException without cert cause",
                    javax.net.ssl.SSLHandshakeException("eof"),
                    true,
                    true,
                ),
                Row("plain IOException", IOException("other"), true, true),
            )

        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
        for (row in rows) {
            val sync = assertIs<NetworkException>(TransportFailures.classify(row.failure, live), "sync ${row.label}")
            assertEquals(row.expectedRetryable, sync.isRetryable, "sync isRetryable ${row.label}")
            assertEquals(row.expectedReached, sync.mayHaveReachedServer, "sync mayHaveReachedServer ${row.label}")

            val async =
                assertIs<NetworkException>(
                    TransportFailures.classifyAsync(CompletionException(row.failure), live),
                    "async ${row.label}",
                )
            assertEquals(row.expectedRetryable, async.isRetryable, "async isRetryable ${row.label}")
            assertEquals(row.expectedReached, async.mayHaveReachedServer, "async mayHaveReachedServer ${row.label}")
        }
    }

    @Test
    fun `certificate failure detection walks arbitrary cause chain depths including JDK 21 shape and cycles`() {
        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())

        // 1. Direct CertificateException under SSLHandshakeException
        val direct =
            javax.net.ssl.SSLHandshakeException("untrusted").apply {
                initCause(java.security.cert.CertificateException("expired"))
            }
        // 2. Two-deep: SSLException -> IOException -> CertificateException
        val twoDeep =
            javax.net.ssl.SSLException(
                "ssl",
                IOException("wrapper", java.security.cert.CertificateException("revoked")),
            )
        // 3. JDK 21 shape: SSLHandshakeException -> SSLHandshakeException -> CertificateException -> CertPathBuilderException
        val innerHandshake =
            javax.net.ssl.SSLHandshakeException("PKIX path building failed").apply {
                initCause(
                    java.security.cert.CertificateException(
                        "validator failed",
                        java.security.cert.CertPathBuilderException("unable to find valid certification path"),
                    ),
                )
            }
        val jdk21Shape =
            javax.net.ssl.SSLHandshakeException("request failed").apply {
                initCause(innerHandshake)
            }
        // 4. SSLPeerUnverifiedException (OkHttp wrong-host shape)
        val wrongHost = javax.net.ssl.SSLPeerUnverifiedException("Hostname api.example not verified")

        for ((name, chain) in listOf(
            "direct" to direct,
            "twoDeep" to twoDeep,
            "jdk21" to jdk21Shape,
            "wrongHost" to wrongHost,
        )) {
            val sync = assertIs<NetworkException>(TransportFailures.classify(chain, live), "sync $name")
            assertFalse(sync.isRetryable, "sync $name must not be retryable")
            assertFalse(sync.mayHaveReachedServer, "sync $name must report mayHaveReachedServer=false")

            val async =
                assertIs<NetworkException>(
                    TransportFailures.classifyAsync(CompletionException(chain), live),
                    "async $name",
                )
            assertFalse(async.isRetryable, "async $name must not be retryable")
            assertFalse(async.mayHaveReachedServer, "async $name must report mayHaveReachedServer=false")
        }

        // Cyclic non-certificate SSLException terminates and stays retryable + reached=true
        val sslCycleA = javax.net.ssl.SSLException("a")
        val sslCycleB = IOException("b", sslCycleA)
        sslCycleA.initCause(sslCycleB)
        val cyclic = assertIs<NetworkException>(TransportFailures.classify(sslCycleA, live))
        assertTrue(cyclic.isRetryable)
        assertTrue(cyclic.mayHaveReachedServer)
    }

    @Test
    fun `classifyAsync preserves non-retryable cause inside UncheckedIOException`() {
        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
        val nonRetryable =
            object : IOException("length mismatch"), RetryClassifiable {
                override val isRetryable: Boolean = false
            }
        val unchecked = UncheckedIOException(nonRetryable)

        for (raw in listOf<Throwable>(unchecked, CompletionException(unchecked))) {
            val mapped = assertIs<NetworkException>(TransportFailures.classifyAsync(raw, live))
            assertFalse(mapped.isRetryable, "non-retryable cause under UncheckedIOException must stay non-retryable")
            assertTrue(mapped.mayHaveReachedServer)
            assertSame(unchecked, mapped.cause)
        }
    }

    @Test
    fun `classify treats java net http HttpConnectTimeoutException as retryable and not reached on JDK 11+`() {
        val cls =
            try {
                Class.forName("java.net.http.HttpConnectTimeoutException")
            } catch (_: ClassNotFoundException) {
                return
            }
        val instance = cls.getConstructor(String::class.java).newInstance("HTTP connect timed out") as IOException
        val live = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())

        val sync = assertIs<NetworkException>(TransportFailures.classify(instance, live))
        assertTrue(sync.isRetryable)
        assertFalse(sync.mayHaveReachedServer)

        val async = assertIs<NetworkException>(TransportFailures.classifyAsync(CompletionException(instance), live))
        assertTrue(async.isRetryable)
        assertFalse(async.mayHaveReachedServer)
    }
}
