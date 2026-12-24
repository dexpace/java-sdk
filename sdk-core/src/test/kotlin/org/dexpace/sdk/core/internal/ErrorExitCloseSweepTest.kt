/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.TestExecutors
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.ObservedResponseBody
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.buffered
import org.dexpace.sdk.core.http.response.throwOnError
import org.dexpace.sdk.core.http.sse.SseStream
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.ContextScope
import org.dexpace.sdk.core.instrumentation.Restorer
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.pagination.AsyncPaginator
import org.dexpace.sdk.core.pagination.PageInfo
import org.dexpace.sdk.core.pagination.PaginationStrategy
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeSlf4jLogger
import org.dexpace.sdk.core.testing.FutureSender
import org.dexpace.sdk.core.testing.SseTestBodies
import org.dexpace.sdk.core.testing.withMdcAdapter
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.helpers.BasicMDCAdapter
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.ArrayDeque
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val AWAIT_TIMEOUT_SECONDS = 5L
private const val BUFFER_LIMIT_BYTES = 4L
private const val PREVIEW_LIMIT_BYTES = 64

/**
 * Sweep verifying that every error-exit close routes through [closeSuppressing] (attaching non-VM
 * close failures as suppressed on the primary failure and promoting [VirtualMachineError] over
 * non-VM primary failures per PIPE-57 and SEAM-30) and that EOF auto-closes never swallow VM errors.
 */
class ErrorExitCloseSweepTest {
    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `AsyncDriver runFirstSegment suppresses close IOException and promotes close VME`() {
        val scopeBoomIo = IllegalStateException("segment close boom (io)")
        val closeIo = IOException("close io")
        val (ioFutureErr, ioThreadErr) = runAsyncFirstSegmentExit(scopeBoomIo, closeIo)
        assertSame(scopeBoomIo, ioFutureErr)
        assertHasSuppressed(ioFutureErr, closeIo)
        assertEquals(null, ioThreadErr)

        val scopeBoomVme = IllegalStateException("segment close boom (vme)")
        val closeOom = OutOfMemoryError("close oom")
        val (vmeFutureErr, vmeThreadErr) = runAsyncFirstSegmentExit(scopeBoomVme, closeOom)
        assertSame(closeOom, vmeFutureErr)
        assertSame(closeOom, vmeThreadErr)
        assertHasSuppressed(closeOom, scopeBoomVme)
    }

    @Test
    fun `Sender withRestoredMdc suppresses close IOException and promotes close VME`() {
        val mdcCloseIo = IllegalStateException("mdc close boom (io)")
        val closeIo = IOException("response close io")
        val (ioFutureErr, ioThreadErr) = runSenderWithRestoredMdcExit(mdcCloseIo, closeIo)
        assertSame(mdcCloseIo, ioFutureErr)
        assertHasSuppressed(ioFutureErr, closeIo)
        assertEquals(null, ioThreadErr)

        val mdcCloseVme = IllegalStateException("mdc close boom (vme)")
        val closeOom = OutOfMemoryError("response close oom")
        val (vmeFutureErr, vmeThreadErr) = runSenderWithRestoredMdcExit(mdcCloseVme, closeOom)
        assertSame(closeOom, vmeFutureErr)
        assertSame(closeOom, vmeThreadErr)
        assertHasSuppressed(closeOom, mdcCloseVme)
    }

    @Test
    fun `Sender handOff suppresses close IOException and promotes close VME`() {
        val rejectedIo = RejectedExecutionException("handler pool rejected (io)")
        val closeIo = IOException("response close io")
        val senderIo = FutureSender { CompletableFuture.completedFuture(throwingCloseResponse(closeIo)) }
        val futureIo =
            senderIo.sendAsync(sampleRequest(), ResponseHandler { "ok" }, RequestOptions.EMPTY) { throw rejectedIo }
        val ioErr = awaitFailure(futureIo)
        assertSame(rejectedIo, ioErr)
        assertHasSuppressed(ioErr, closeIo)

        val rejectedVme = RejectedExecutionException("handler pool rejected (vme)")
        val closeOom = OutOfMemoryError("response close oom")
        val senderVme = FutureSender { CompletableFuture.completedFuture(throwingCloseResponse(closeOom)) }
        val rethrown =
            assertFailsWith<OutOfMemoryError> {
                senderVme.sendAsync(sampleRequest(), ResponseHandler { "ok" }, RequestOptions.EMPTY) {
                    throw rejectedVme
                }
            }
        assertSame(closeOom, rethrown)
        assertHasSuppressed(closeOom, rejectedVme)
    }

    @Test
    fun `Sender runHandlerWithMdc suppresses close IOException and promotes close VME`() {
        val restoreBoomIo = IllegalStateException("mdc restore boom (io)")
        val closeIo = IOException("response close io")
        val (ioFutureErr, ioThreadErr) = runSenderHandlerMdcExit(restoreBoomIo, closeIo)
        assertSame(restoreBoomIo, ioFutureErr)
        assertHasSuppressed(ioFutureErr, closeIo)
        assertEquals(null, ioThreadErr)

        val restoreBoomVme = IllegalStateException("mdc restore boom (vme)")
        val closeOom = OutOfMemoryError("response close oom")
        val (vmeFutureErr, vmeThreadErr) = runSenderHandlerMdcExit(restoreBoomVme, closeOom)
        assertSame(closeOom, vmeFutureErr)
        assertSame(closeOom, vmeThreadErr)
        assertHasSuppressed(closeOom, restoreBoomVme)
    }

    @Test
    fun `Sender runHandler suppresses close IOException and promotes close VME`() {
        val handlerBoomIo = IOException("handler boom (io)")
        val closeIo = IOException("response close io")
        val (ioFutureErr, ioThreadErr) = runSenderHandlerExit(handlerBoomIo, closeIo)
        assertSame(handlerBoomIo, ioFutureErr)
        assertHasSuppressed(ioFutureErr, closeIo)
        assertEquals(null, ioThreadErr)

        val handlerBoomVme = IOException("handler boom (vme)")
        val closeOom = OutOfMemoryError("response close oom")
        val (vmeFutureErr, vmeThreadErr) = runSenderHandlerExit(handlerBoomVme, closeOom)
        assertSame(closeOom, vmeFutureErr)
        assertSame(closeOom, vmeThreadErr)
        assertHasSuppressed(closeOom, handlerBoomVme)
    }

    @Test
    fun `Engine sendFastPath1 suppresses close IOException and promotes close VME`() {
        val closeIo = IOException("fastpath1 close io")
        val ioThrown = runFastPath1InterruptedClose(closeIo)
        assertIs<InterruptedIOException>(ioThrown)
        assertHasSuppressed(ioThrown, closeIo)

        val closeOom = OutOfMemoryError("fastpath1 close oom")
        val vmeThrown = runFastPath1InterruptedClose(closeOom)
        assertSame(closeOom, vmeThrown)
        assertTrue(vmeThrown.suppressed.any { it is InterruptedIOException })
    }

    @Test
    fun `Engine commitCallResponse and invokeInterceptorAt suppress close IOException and promote close VME`() {
        val commitCloseIo = IOException("commit close io")
        val commitIoThrown = runCommitCallResponseAbort(commitCloseIo)
        assertIs<InterruptedIOException>(commitIoThrown)
        assertHasSuppressed(commitIoThrown, commitCloseIo)

        val commitCloseOom = OutOfMemoryError("commit close oom")
        val commitVmeThrown = runCommitCallResponseAbort(commitCloseOom)
        assertSame(commitCloseOom, commitVmeThrown)
        assertTrue(commitVmeThrown.suppressed.any { it is InterruptedIOException })

        val interceptorCloseIo = IOException("interceptor close io")
        val interceptorIoThrown = runInterceptorReturnAfterAbort(interceptorCloseIo)
        assertIs<InterruptedIOException>(interceptorIoThrown)
        assertHasSuppressed(interceptorIoThrown, interceptorCloseIo)

        val interceptorCloseOom = OutOfMemoryError("interceptor close oom")
        val interceptorVmeThrown = runInterceptorReturnAfterAbort(interceptorCloseOom)
        assertSame(interceptorCloseOom, interceptorVmeThrown)
        assertTrue(interceptorVmeThrown.suppressed.any { it is InterruptedIOException })
    }

    @Test
    fun `Suspensions unwrapDoneFuture and StageLeaf deliverOutcome suppress close IOException and promote close VME`() {
        val doneCloseIo = IOException("unwrapDone close io")
        val doneIo = runUnwrapDoneAborted(doneCloseIo)
        assertIs<InterruptedIOException>(doneIo)
        assertHasSuppressed(doneIo, doneCloseIo)

        val doneCloseOom = OutOfMemoryError("unwrapDone close oom")
        val doneVme = runUnwrapDoneAborted(doneCloseOom)
        assertSame(doneCloseOom, doneVme)
        assertTrue(doneVme.suppressed.any { it is InterruptedIOException })

        val deliverCloseIo = IOException("deliverOutcome close io")
        val (deliverIoFuture, deliverIoThread) = runStageLeafAbortedDelivery(deliverCloseIo)
        assertIs<InterruptedIOException>(deliverIoFuture)
        assertHasSuppressed(deliverIoFuture, deliverCloseIo)
        assertEquals(null, deliverIoThread)

        val deliverCloseOom = OutOfMemoryError("deliverOutcome close oom")
        val (deliverVmeFuture, deliverVmeThread) = runStageLeafAbortedDelivery(deliverCloseOom)
        assertSame(deliverCloseOom, deliverVmeFuture)
        assertSame(deliverCloseOom, deliverVmeThread)
        assertTrue(deliverCloseOom.suppressed.any { it is InterruptedIOException })
    }

    @Test
    fun `Suspensions closeCarriedResponseSuppressing handles unwindClaimed and resumeInSegment failures`() {
        val rejIo = RejectedExecutionException("resumption rejected (io)")
        val closeIo = IOException("carried close io")
        val (unwindIoFuture, unwindIoThread) = runUnwindClaimedClose(rejIo, closeIo)
        assertSame(rejIo, unwindIoFuture)
        assertHasSuppressed(unwindIoFuture, closeIo)
        assertEquals(null, unwindIoThread)

        val rejVme = RejectedExecutionException("resumption rejected (vme)")
        val closeOom = OutOfMemoryError("carried close oom")
        val (unwindVmeFuture, unwindVmeThread) = runUnwindClaimedClose(rejVme, closeOom)
        assertSame(closeOom, unwindVmeFuture)
        assertSame(closeOom, unwindVmeThread)
        assertHasSuppressed(closeOom, rejVme)

        val enterBoomIo = IllegalStateException("enterSegment boom (io)")
        val segCloseIo = IOException("segment carried close io")
        val (segIoFuture, segIoThread) = runResumeEnterSegmentFailure(enterBoomIo, segCloseIo)
        assertSame(enterBoomIo, segIoFuture)
        assertHasSuppressed(segIoFuture, segCloseIo)
        assertEquals(null, segIoThread)

        val enterBoomVme = IllegalStateException("enterSegment boom (vme)")
        val segCloseOom = OutOfMemoryError("segment carried close oom")
        val (segVmeFuture, segVmeThread) = runResumeEnterSegmentFailure(enterBoomVme, segCloseOom)
        assertSame(segCloseOom, segVmeFuture)
        assertSame(segCloseOom, segVmeThread)
        assertHasSuppressed(segCloseOom, enterBoomVme)
    }

    @Test
    fun `CallForks executeForkBody suppresses close IOException and promotes close VME`() {
        val scopeBoomIo = IllegalStateException("fork scope boom (io)")
        val closeIo = IOException("fork result close io")
        val (ioFutureErr, ioThreadErr) = runForkScopeExitFailure(scopeBoomIo, closeIo)
        assertSame(scopeBoomIo, ioFutureErr)
        assertHasSuppressed(ioFutureErr, closeIo)
        assertEquals(null, ioThreadErr)

        val scopeBoomVme = IllegalStateException("fork scope boom (vme)")
        val closeOom = OutOfMemoryError("fork result close oom")
        val (vmeFutureErr, vmeThreadErr) = runForkScopeExitFailure(scopeBoomVme, closeOom)
        assertSame(closeOom, vmeFutureErr)
        assertSame(closeOom, vmeThreadErr)
        assertHasSuppressed(closeOom, scopeBoomVme)
    }

    @Test
    fun `Response buffered and throwOnError suppress close IOException and promote close VME`() {
        val readBoomIo = IOException("buffered read boom (io)")
        val closeIo = IOException("buffered close io")
        val bufIo =
            assertFailsWith<IOException> {
                responseWithBody(Status.OK, SseTestBodies.failingOnOpen(readBoomIo, closeIo))
                    .buffered(BUFFER_LIMIT_BYTES)
            }
        assertSame(readBoomIo, bufIo)
        assertHasSuppressed(bufIo, closeIo)

        val readBoomVme = IOException("buffered read boom (vme)")
        val closeOom = OutOfMemoryError("buffered close oom")
        val bufVme =
            assertFailsWith<OutOfMemoryError> {
                responseWithBody(Status.OK, SseTestBodies.failingOnOpen(readBoomVme, closeOom))
                    .buffered(BUFFER_LIMIT_BYTES)
            }
        assertSame(closeOom, bufVme)
        assertHasSuppressed(closeOom, readBoomVme)

        val errReadIo = IOException("error body read boom (io)")
        val errCloseIo = IOException("error body close io")
        val errIo =
            assertFailsWith<IOException> {
                responseWithBody(Status.INTERNAL_SERVER_ERROR, SseTestBodies.failingOnOpen(errReadIo, errCloseIo))
                    .throwOnError()
            }
        assertSame(errReadIo, errIo)
        assertHasSuppressed(errIo, errCloseIo)

        val errReadVme = IOException("error body read boom (vme)")
        val errCloseOom = OutOfMemoryError("error body close oom")
        val errVme =
            assertFailsWith<OutOfMemoryError> {
                responseWithBody(Status.INTERNAL_SERVER_ERROR, SseTestBodies.failingOnOpen(errReadVme, errCloseOom))
                    .throwOnError()
            }
        assertSame(errCloseOom, errVme)
        assertHasSuppressed(errCloseOom, errReadVme)
    }

    @Test
    fun `SseResponses requireSseSuccess suppresses close IOException and promotes close VME on 3xx`() {
        val closeIo = IOException("302 close io")
        val ioThrown =
            assertFailsWith<IOException> {
                requireSseSuccess(throwingCloseResponse(closeIo, status = Status.FOUND))
            }
        assertTrue(ioThrown.message.orEmpty().contains("302"))
        assertHasSuppressed(ioThrown, closeIo)

        val closeOom = OutOfMemoryError("302 close oom")
        val vmeThrown =
            assertFailsWith<OutOfMemoryError> {
                requireSseSuccess(throwingCloseResponse(closeOom, status = Status.FOUND))
            }
        assertSame(closeOom, vmeThrown)
        assertTrue(vmeThrown.suppressed.any { it is IOException && it.message.orEmpty().contains("302") })
    }

    @Test
    fun `ObservedResponseBody EOF auto-close ignores IOException and rethrows VirtualMachineError`() {
        val closeIo = IOException("eof close io")
        val okObserved = ObservedResponseBody(countingThrowingBody("hi", closeIo), PREVIEW_LIMIT_BYTES) {}
        assertEquals("hi", okObserved.string())

        val closeOom = OutOfMemoryError("eof close oom")
        val vmeObserved = ObservedResponseBody(countingThrowingBody("hi", closeOom), PREVIEW_LIMIT_BYTES) {}
        val thrown = assertFailsWith<OutOfMemoryError> { vmeObserved.string() }
        assertSame(closeOom, thrown)
    }

    @Test
    fun `SseStream closeResourceQuietly suppresses close IOException and promotes close VME`() {
        val readErrIo = IOException("sse read boom (io)")
        val closeIo = IOException("sse close io")
        val ioThrown =
            assertFailsWith<IOException> {
                SseStream.from(failingReadSource(readErrIo), throwingCloseable(closeIo)).toList()
            }
        assertSame(readErrIo, ioThrown)
        assertHasSuppressed(ioThrown, closeIo)

        val readErrVme = IOException("sse read boom (vme)")
        val closeOom = OutOfMemoryError("sse close oom")
        val vmeThrown =
            assertFailsWith<OutOfMemoryError> {
                SseStream.from(failingReadSource(readErrVme), throwingCloseable(closeOom)).toList()
            }
        assertSame(closeOom, vmeThrown)
        assertHasSuppressed(closeOom, readErrVme)

        val eofOom = OutOfMemoryError("sse eof close oom")
        val eofThrown =
            assertFailsWith<OutOfMemoryError> {
                SseStream.from(Io.provider.source(ByteArray(0)), throwingCloseable(eofOom)).toList()
            }
        assertSame(eofOom, eofThrown)
    }

    @Test
    fun `LoggingStage prepareResponseForLogging suppresses close IOException and promotes close VME`() {
        val metaBoomIo = IllegalStateException("mediaType boom (io)")
        val closeIo = IOException("logging close io")
        val ioThrown = runLoggingMetadataFailure(metaBoomIo, closeIo)
        assertSame(metaBoomIo, ioThrown)
        assertHasSuppressed(ioThrown, closeIo)

        val metaBoomVme = IllegalStateException("mediaType boom (vme)")
        val closeOom = OutOfMemoryError("logging close oom")
        val vmeThrown = runLoggingMetadataFailure(metaBoomVme, closeOom)
        assertSame(closeOom, vmeThrown)
        assertHasSuppressed(closeOom, metaBoomVme)
    }

    @Test
    fun `Response buffered and throwOnError close once and suppress or promote close errors when mediaType throws`() {
        val bufMetaIo = IllegalStateException("buffered mediaType boom (io)")
        val bufCloseIo = IOException("buffered mediaType close io")
        val bufIoCloses = AtomicInteger(0)
        val bufIoThrown =
            assertFailsWith<IllegalStateException> {
                responseWithBody(Status.OK, throwingMediaTypeBody(bufMetaIo, bufCloseIo, bufIoCloses))
                    .buffered(BUFFER_LIMIT_BYTES)
            }
        assertSame(bufMetaIo, bufIoThrown)
        assertHasSuppressed(bufIoThrown, bufCloseIo)
        assertEquals(1, bufIoCloses.get())

        val bufMetaVme = IllegalStateException("buffered mediaType boom (vme)")
        val bufCloseOom = OutOfMemoryError("buffered mediaType close oom")
        val bufVmeCloses = AtomicInteger(0)
        val bufVmeThrown =
            assertFailsWith<OutOfMemoryError> {
                responseWithBody(Status.OK, throwingMediaTypeBody(bufMetaVme, bufCloseOom, bufVmeCloses))
                    .buffered(BUFFER_LIMIT_BYTES)
            }
        assertSame(bufCloseOom, bufVmeThrown)
        assertHasSuppressed(bufCloseOom, bufMetaVme)
        assertEquals(1, bufVmeCloses.get())

        val errMetaIo = IllegalStateException("throwOnError mediaType boom (io)")
        val errCloseIo = IOException("throwOnError mediaType close io")
        val errIoCloses = AtomicInteger(0)
        val errIoThrown =
            assertFailsWith<IllegalStateException> {
                responseWithBody(
                    Status.INTERNAL_SERVER_ERROR,
                    throwingMediaTypeBody(errMetaIo, errCloseIo, errIoCloses),
                ).throwOnError()
            }
        assertSame(errMetaIo, errIoThrown)
        assertHasSuppressed(errIoThrown, errCloseIo)
        assertEquals(1, errIoCloses.get())

        val errMetaVme = IllegalStateException("throwOnError mediaType boom (vme)")
        val errCloseOom = OutOfMemoryError("throwOnError mediaType close oom")
        val errVmeCloses = AtomicInteger(0)
        val errVmeThrown =
            assertFailsWith<OutOfMemoryError> {
                responseWithBody(
                    Status.INTERNAL_SERVER_ERROR,
                    throwingMediaTypeBody(errMetaVme, errCloseOom, errVmeCloses),
                ).throwOnError()
            }
        assertSame(errCloseOom, errVmeThrown)
        assertHasSuppressed(errCloseOom, errMetaVme)
        assertEquals(1, errVmeCloses.get())
    }

    @Test
    fun `Sender invokeHandlerAndClose closes distinct orphan and avoids double-closing returned response`() {
        // Distinct AutoCloseable orphan with non-VM orphan close failure
        val respCloseIo = IOException("response close io")
        val orphanCloseIo = IOException("orphan close io")
        val respBodyIo = countingThrowingBody("", respCloseIo)
        val orphanIoCloses = AtomicInteger(0)
        val orphanIo = countingThrowingCloseable(orphanCloseIo, orphanIoCloses)
        val (ioFutureErr, ioThreadErr) = runHandlerReturning(respBodyIo) { orphanIo }
        assertSame(respCloseIo, ioFutureErr)
        assertHasSuppressed(ioFutureErr, orphanCloseIo)
        assertEquals(null, ioThreadErr)
        assertEquals(1, respBodyIo.closeCount)
        assertEquals(1, orphanIoCloses.get())

        // Distinct AutoCloseable orphan with VirtualMachineError from orphan close
        val respCloseVme = IOException("response close (vme)")
        val orphanCloseOom = OutOfMemoryError("orphan close oom")
        val respBodyVme = countingThrowingBody("", respCloseVme)
        val orphanVmeCloses = AtomicInteger(0)
        val orphanVme = countingThrowingCloseable(orphanCloseOom, orphanVmeCloses)
        val (vmeFutureErr, vmeThreadErr) = runHandlerReturning(respBodyVme) { orphanVme }
        assertSame(orphanCloseOom, vmeFutureErr)
        assertSame(orphanCloseOom, vmeThreadErr)
        assertHasSuppressed(orphanCloseOom, respCloseVme)
        assertEquals(1, respBodyVme.closeCount)
        assertEquals(1, orphanVmeCloses.get())

        // Handler returns response itself: response.close() throws once and is not called twice
        val selfCloseIo = IOException("self response close io")
        val selfBody = countingThrowingBody("", selfCloseIo)
        val (selfFutureErr, selfThreadErr) = runHandlerReturning(selfBody) { it }
        assertSame(selfCloseIo, selfFutureErr)
        assertEquals(0, selfFutureErr.suppressed.size)
        assertEquals(null, selfThreadErr)
        assertEquals(1, selfBody.closeCount)
    }

    @Test
    fun `CallFuture recordRejection promotes later VME and unwindClaimed preserves VME over unwind error`() {
        // (1) Earlier non-VM rejection (scheduler rejection) followed by later VirtualMachineError on abort dispatch
        val schedRej = RejectedExecutionException("scheduler rejected")
        val execOom = OutOfMemoryError("executor oom on abort")
        val pendingStage = CompletableFuture<Response>()
        val dispatches = AtomicInteger(0)
        val tasks = ArrayDeque<Runnable>()
        val pipeline1 =
            HttpPipeline.builder(asyncStageTransport(pendingStage))
                .remove(Retry.ID)
                .scheduler(rejectingScheduler(schedRej))
                .build()
        val future1 =
            pipeline1.sendAsync(
                sampleRequest(),
                RequestOptions.builder().timeout(Duration.ofSeconds(AWAIT_TIMEOUT_SECONDS)).build(),
            ) { task ->
                if (dispatches.incrementAndGet() == 1) {
                    tasks.add(task)
                } else {
                    throw execOom
                }
            }
        val threadErr1 = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        val futureErr1 = awaitFailure(future1)
        assertSame(execOom, futureErr1)
        assertSame(execOom, threadErr1)
        assertHasSuppressed(execOom, schedRej)

        // (2) unwindClaimed keeps VirtualMachineError primary when unwindRejected throws a non-VM error
        val rej = RejectedExecutionException("resumption rejected")
        val closeOom = OutOfMemoryError("carried response close oom")
        val unwindScopeErr = IllegalStateException("unwind scope close boom")
        val (futureErr2, threadErr2) = runUnwindClaimedWithUnwindFailure(rej, closeOom, unwindScopeErr)
        assertSame(closeOom, futureErr2)
        assertSame(closeOom, threadErr2)
        assertHasSuppressed(closeOom, rej)
        assertHasSuppressed(closeOom, unwindScopeErr)
    }

    @Test
    fun `Suspensions unwrapDoneFuture closes response via closeSuppressing on interrupted blocking send`() {
        val closeIo = IOException("unwrap-interrupted close io")
        val ioBody = countingThrowingBody("", closeIo)
        val (ioThrown, ioInterrupted) = runUnwrapDoneInterruptedBlocking(ioBody)
        assertIs<InterruptedIOException>(ioThrown)
        assertHasSuppressed(ioThrown, closeIo)
        assertTrue(ioInterrupted, "blocking send must leave caller interrupt flag set")
        assertEquals(1, ioBody.closeCount)

        val closeOom = OutOfMemoryError("unwrap-interrupted close oom")
        val vmeBody = countingThrowingBody("", closeOom)
        val (vmeThrown, vmeInterrupted) = runUnwrapDoneInterruptedBlocking(vmeBody)
        assertSame(closeOom, vmeThrown)
        assertTrue(vmeThrown.suppressed.any { it is InterruptedIOException })
        assertTrue(vmeInterrupted, "blocking send must leave caller interrupt flag set even on VME")
        assertEquals(1, vmeBody.closeCount)
    }

    @Test
    fun `AsyncPaginator resume suppresses close IOException and promotes or rethrows VirtualMachineError`() {
        // Re-dispatch rejection with IOException from staged response close
        val rejIo = RejectedExecutionException("paginator re-dispatch rejected (io)")
        val closeIo = IOException("staged page close io")
        val ioBody = countingThrowingBody("a", closeIo)
        val ioFuture = runPaginatorRedispatchRejection(rejIo, ioBody)
        val ioErr = awaitFailure(ioFuture)
        assertSame(rejIo, ioErr)
        assertHasSuppressed(ioErr, closeIo)
        assertEquals(1, ioBody.closeCount)

        // Re-dispatch rejection with VirtualMachineError from staged response close
        val rejVme = RejectedExecutionException("paginator re-dispatch rejected (vme)")
        val closeOom = OutOfMemoryError("staged page close oom")
        val vmeBody = countingThrowingBody("a", closeOom)
        val vmeFuture = runPaginatorRedispatchRejection(rejVme, vmeBody)
        val vmeErr = awaitFailure(vmeFuture)
        assertSame(closeOom, vmeErr)
        assertHasSuppressed(closeOom, rejVme)
        assertEquals(1, vmeBody.closeCount)

        // Initial dispatch VirtualMachineError is rethrown synchronously from start
        val startOom = OutOfMemoryError("paginator initial dispatch oom")
        val startPaginator =
            AsyncPaginator(
                sender = FutureSender { CompletableFuture() },
                initialRequest = sampleRequest(),
                strategy = singlePageStrategy(),
                executor = { throw startOom },
            )
        val rethrown = assertFailsWith<OutOfMemoryError> { startPaginator.forEachAsync { } }
        assertSame(startOom, rethrown)
    }

    @Test
    fun `AsyncPaginator drainPage closes page before completing result and respects #603 on VME`() {
        // Sink failure + close IOException: closes before result.isDone and suppresses close IOException
        val sinkBoomIo = IllegalStateException("page sink boom (io)")
        val closeIo = IOException("drainPage close io")
        val (ioFutureErr, ioThreadErr, ioDoneDuringClose) =
            runPaginatorDrainPageExit(sinkError = sinkBoomIo, closeError = closeIo)
        assertSame(sinkBoomIo, ioFutureErr)
        assertHasSuppressed(ioFutureErr, closeIo)
        assertEquals(null, ioThreadErr)
        assertFalse(ioDoneDuringClose, "page must finish closing before result completes exceptionally")

        // Sink failure + close VME: closes before result.isDone, promotes VME into result without rethrowing (#603)
        val sinkBoomVme = IllegalStateException("page sink boom (vme)")
        val closeOom = OutOfMemoryError("drainPage close oom")
        val (vmeFutureErr, vmeThreadErr, vmeDoneDuringClose) =
            runPaginatorDrainPageExit(sinkError = sinkBoomVme, closeError = closeOom)
        assertSame(closeOom, vmeFutureErr)
        assertHasSuppressed(closeOom, sinkBoomVme)
        assertEquals(null, vmeThreadErr, "drainPage must not rethrow VME out of walk task (#603)")
        assertFalse(vmeDoneDuringClose, "page must finish closing before result completes exceptionally")

        // Clean sink + close VME: closes before result.isDone and records VME without rethrowing (#603)
        val cleanCloseOom = OutOfMemoryError("drainPage clean close oom")
        val (cleanVmeFutureErr, cleanVmeThreadErr, cleanDoneDuringClose) =
            runPaginatorDrainPageExit(sinkError = null, closeError = cleanCloseOom)
        assertSame(cleanCloseOom, cleanVmeFutureErr)
        assertEquals(null, cleanVmeThreadErr, "drainPage must not rethrow VME out of walk task (#603)")
        assertFalse(cleanDoneDuringClose, "page must finish closing before result completes exceptionally")
    }

    // ---- Helpers -----------------------------------------------------------------------------

    private fun runAsyncFirstSegmentExit(
        scopeCloseError: Throwable,
        bodyCloseError: Throwable,
    ): Pair<Throwable, Throwable?> {
        val throwingPropagator =
            ContextPropagator {
                Restorer {
                    ContextScope { throw scopeCloseError }
                }
            }
        val pipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> throwingCloseResponse(bodyCloseError, req) })
                .remove(Retry.ID)
                .propagate(throwingPropagator)
                .build()
        val tasks = ArrayDeque<Runnable>()
        val future = pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY) { tasks.add(it) }
        val threadThrown = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        return awaitFailure(future) to threadThrown
    }

    private fun runSenderWithRestoredMdcExit(
        mdcCloseError: Throwable,
        bodyCloseError: Throwable,
    ): Pair<Throwable, Throwable?> {
        val failingClearAdapter =
            object : BasicMDCAdapter() {
                override fun clear() {
                    throw mdcCloseError
                }
            }
        return withMdcAdapter(failingClearAdapter) {
            val sender = Sender { req, _ -> throwingCloseResponse(bodyCloseError, req) }
            val tasks = ArrayDeque<Runnable>()
            val future = sender.sendAsync(sampleRequest(), RequestOptions.EMPTY) { tasks.add(it) }
            val threadThrown = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
            awaitFailure(future) to threadThrown
        }
    }

    private fun runSenderHandlerMdcExit(
        restoreError: Throwable,
        bodyCloseError: Throwable,
    ): Pair<Throwable, Throwable?> {
        val calls = AtomicInteger(0)
        val failingRestoreAdapter =
            object : BasicMDCAdapter() {
                override fun getCopyOfContextMap(): MutableMap<String, String>? {
                    if (calls.incrementAndGet() >= 2) {
                        throw restoreError
                    }
                    return null
                }
            }
        return withMdcAdapter(failingRestoreAdapter) {
            val sender = FutureSender { CompletableFuture.completedFuture(throwingCloseResponse(bodyCloseError)) }
            val tasks = ArrayDeque<Runnable>()
            val future =
                sender.sendAsync(sampleRequest(), ResponseHandler { "ok" }, RequestOptions.EMPTY) { tasks.add(it) }
            val threadThrown = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
            awaitFailure(future) to threadThrown
        }
    }

    private fun runSenderHandlerExit(
        handlerError: Throwable,
        bodyCloseError: Throwable,
    ): Pair<Throwable, Throwable?> {
        val sender = FutureSender { CompletableFuture.completedFuture(throwingCloseResponse(bodyCloseError)) }
        val tasks = ArrayDeque<Runnable>()
        val future =
            sender.sendAsync(
                sampleRequest(),
                ResponseHandler<String> { throw handlerError },
                RequestOptions.EMPTY,
            ) { tasks.add(it) }
        val threadThrown = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        return awaitFailure(future) to threadThrown
    }

    private fun runFastPath1InterruptedClose(closeError: Throwable): Throwable {
        val sender =
            Sender.of { req, _ ->
                Thread.currentThread().interrupt()
                throwingCloseResponse(closeError, req)
            }
        return try {
            assertFailsWith<Throwable> { sender.send(sampleRequest()) }
        } finally {
            Thread.interrupted()
        }
    }

    private fun runCommitCallResponseAbort(closeError: Throwable): Throwable {
        val pipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> throwingCloseResponse(closeError, req) })
                .remove(Retry.ID)
                .onResponse(Position.CALL) { resp, call ->
                    call.cancel(byDeadline = false)
                    resp
                }
                .build()
        return assertFailsWith<Throwable> { pipeline.send(sampleRequest()) }
    }

    private fun runInterceptorReturnAfterAbort(closeError: Throwable): Throwable {
        val pipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> TestExecutors.okResponse(req) })
                .remove(Retry.ID)
                .intercept(Position.CALL) { req, chain ->
                    chain.call.cancel(byDeadline = false)
                    throwingCloseResponse(closeError, req)
                }
                .build()
        return assertFailsWith<Throwable> { pipeline.send(sampleRequest()) }
    }

    private fun runUnwrapDoneAborted(closeError: Throwable): Throwable {
        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = error("unused")

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    call.cancel(byDeadline = false)
                    return CompletableFuture.completedFuture(throwingCloseResponse(closeError, request))
                }
            }
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).build()
        return assertFailsWith<Throwable> { pipeline.send(sampleRequest()) }
    }

    private fun runStageLeafAbortedDelivery(closeError: Throwable): Pair<Throwable, Throwable?> {
        val stage = CompletableFuture<Response>()
        val callRef = AtomicReference<Call>()
        val transport = asyncStageTransport(stage, callRef)
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).build()
        val tasks = ArrayDeque<Runnable>()
        val future = pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY) { tasks.add(it) }
        tasks.removeFirst().run()
        stage.complete(throwingCloseResponse(closeError))
        callRef.get().cancel(byDeadline = false)
        val threadThrown = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        return awaitFailure(future) to threadThrown
    }

    private fun runUnwindClaimedClose(
        rejectError: Throwable,
        closeError: Throwable,
    ): Pair<Throwable, Throwable?> {
        val stage = DirectCallbackStage<Response>()
        val transport = asyncStageTransport(stage)
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).build()
        val dispatches = AtomicInteger(0)
        val tasks = ArrayDeque<Runnable>()
        val future =
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY) { task ->
                if (dispatches.incrementAndGet() == 1) {
                    tasks.add(task)
                } else {
                    throw rejectError
                }
            }
        tasks.removeFirst().run()
        val threadThrown =
            runCatching {
                stage.deliver(throwingCloseResponse(closeError))
            }.exceptionOrNull()
        return awaitFailure(future) to threadThrown
    }

    private fun runResumeEnterSegmentFailure(
        enterError: Throwable,
        closeError: Throwable,
    ): Pair<Throwable, Throwable?> {
        val restores = AtomicInteger(0)
        val propagator =
            ContextPropagator {
                Restorer {
                    if (restores.incrementAndGet() >= 2) {
                        throw enterError
                    }
                    ContextScope {}
                }
            }
        val stage = CompletableFuture<Response>()
        val transport = asyncStageTransport(stage)
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .propagate(propagator)
                .build()
        val tasks = ArrayDeque<Runnable>()
        val future = pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY) { tasks.add(it) }
        tasks.removeFirst().run()
        stage.complete(throwingCloseResponse(closeError))
        val threadThrown = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        return awaitFailure(future) to threadThrown
    }

    private fun runForkScopeExitFailure(
        scopeCloseError: Throwable,
        resultCloseError: Throwable,
    ): Pair<Throwable, Throwable?> {
        val restores = AtomicInteger(0)
        val propagator =
            ContextPropagator {
                Restorer {
                    val idx = restores.incrementAndGet()
                    ContextScope {
                        if (idx >= 2) {
                            throw scopeCloseError
                        }
                    }
                }
            }
        val tasks = ArrayDeque<Runnable>()
        val forkFutureRef = AtomicReference<CompletableFuture<Closeable>>()
        val threadThrownRef = AtomicReference<Throwable?>()
        val pipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> TestExecutors.okResponse(req) })
                .remove(Retry.ID)
                .propagate(propagator)
                .intercept(Position.CALL) { req, chain ->
                    val forkFuture = chain.call.fork { throwingCloseable(resultCloseError) }
                    forkFutureRef.set(forkFuture)
                    threadThrownRef.set(runCatching { tasks.removeFirst().run() }.exceptionOrNull())
                    chain.proceed(req)
                }
                .build()
        val callFuture = pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY) { tasks.add(it) }
        tasks.removeFirst().run()
        callFuture.get(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS).close()
        return awaitFailure(checkNotNull(forkFutureRef.get())) to threadThrownRef.get()
    }

    private fun runLoggingMetadataFailure(
        mediaTypeError: Throwable,
        closeError: Throwable,
    ): Throwable {
        val body =
            object : ResponseBody() {
                override fun mediaType(): MediaType? = throw mediaTypeError

                override fun contentLength(): Long = 0L

                override fun source(): BufferedSource = Io.provider.source(ByteArray(0))

                override fun close() = throw closeError
            }
        val pipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> responseWithBody(Status.OK, body, req) })
                .remove(Retry.ID)
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.BODY_AND_HEADERS)
                        .logger(ClientLogger.forTesting(FakeSlf4jLogger()))
                        .build(),
                )
                .build()
        return assertFailsWith<Throwable> { pipeline.send(sampleRequest()) }
    }

    private fun asyncStageTransport(
        stage: CompletionStage<Response>,
        callRef: AtomicReference<Call>? = null,
    ): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response = error("unused")

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response> {
                callRef?.set(call)
                return stage
            }
        }

    private fun throwingCloseable(error: Throwable): Closeable = Closeable { throw error }

    private fun throwingMediaTypeBody(
        mediaTypeError: Throwable,
        closeError: Throwable,
        closes: AtomicInteger,
    ): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = throw mediaTypeError

            override fun contentLength(): Long = 0L

            override fun source(): BufferedSource = Io.provider.source(ByteArray(0))

            override fun close() {
                closes.incrementAndGet()
                throw closeError
            }
        }

    private fun runUnwindClaimedWithUnwindFailure(
        rejectError: Throwable,
        closeError: Throwable,
        unwindScopeError: Throwable,
    ): Pair<Throwable, Throwable?> {
        val restores = AtomicInteger(0)
        val propagator =
            ContextPropagator {
                Restorer {
                    val idx = restores.incrementAndGet()
                    ContextScope {
                        if (idx == 2) {
                            throw unwindScopeError
                        }
                    }
                }
            }
        val stage = DirectCallbackStage<Response>()
        val pipeline =
            HttpPipeline.builder(asyncStageTransport(stage))
                .remove(Retry.ID)
                .propagate(propagator)
                .build()
        val dispatches = AtomicInteger(0)
        val tasks = ArrayDeque<Runnable>()
        val future =
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY) { task ->
                if (dispatches.incrementAndGet() == 1) {
                    tasks.add(task)
                } else {
                    throw rejectError
                }
            }
        tasks.removeFirst().run()
        val threadThrown =
            runCatching {
                stage.deliver(throwingCloseResponse(closeError))
            }.exceptionOrNull()
        return awaitFailure(future) to threadThrown
    }

    private fun runUnwrapDoneInterruptedBlocking(body: CloseCountingResponseBody): Pair<Throwable, Boolean> {
        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = error("unused")

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    Thread.currentThread().interrupt()
                    return CompletableFuture.completedFuture(responseWithBody(Status.OK, body, request))
                }
            }
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).build()
        return try {
            val thrown = assertFailsWith<Throwable> { pipeline.send(sampleRequest()) }
            thrown to Thread.currentThread().isInterrupted
        } finally {
            Thread.interrupted()
        }
    }

    private fun runPaginatorRedispatchRejection(
        rejectError: Throwable,
        body: CloseCountingResponseBody,
    ): CompletableFuture<Void> {
        val page1 = CompletableFuture<Response>()
        val dispatches = AtomicInteger(0)
        val paginator =
            AsyncPaginator(
                sender = FutureSender { page1 },
                initialRequest = sampleRequest(),
                strategy = singlePageStrategy(),
                executor = { task ->
                    if (dispatches.incrementAndGet() == 1) {
                        task.run()
                    } else {
                        throw rejectError
                    }
                },
            )
        val future = paginator.forEachAsync { }
        page1.complete(responseWithBody(Status.OK, body))
        return future
    }

    private fun runPaginatorDrainPageExit(
        sinkError: Throwable?,
        closeError: Throwable,
    ): Triple<Throwable, Throwable?, Boolean> {
        val resultRef = AtomicReference<CompletableFuture<Void>>()
        val doneDuringClose = AtomicBoolean(true)
        val body =
            CloseCountingResponseBody.ofText("a", type = null) {
                doneDuringClose.set(checkNotNull(resultRef.get()).isDone)
                throw closeError
            }
        val tasks = ArrayDeque<Runnable>()
        val paginator =
            AsyncPaginator(
                sender = FutureSender { CompletableFuture.completedFuture(responseWithBody(Status.OK, body)) },
                initialRequest = sampleRequest(),
                strategy = singlePageStrategy(),
                executor = { tasks.add(it) },
            )
        val future =
            paginator.forEachAsync {
                if (sinkError != null) {
                    throw sinkError
                }
            }
        resultRef.set(future)
        val threadThrown = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        assertEquals(1, body.closeCount)
        return Triple(awaitFailure(future), threadThrown, doneDuringClose.get())
    }

    private fun singlePageStrategy(): PaginationStrategy<String> =
        PaginationStrategy { _, _ -> PageInfo(items = listOf("item"), nextRequest = null) }

    private fun rejectingScheduler(rejectError: Throwable): ScheduledExecutorService =
        object : ScheduledExecutorService {
            override fun schedule(
                command: Runnable,
                delay: Long,
                unit: TimeUnit,
            ): ScheduledFuture<*> = throw rejectError

            override fun <V : Any?> schedule(
                callable: Callable<V>,
                delay: Long,
                unit: TimeUnit,
            ): ScheduledFuture<V> = throw rejectError

            override fun scheduleAtFixedRate(
                command: Runnable,
                initialDelay: Long,
                period: Long,
                unit: TimeUnit,
            ): ScheduledFuture<*> = throw rejectError

            override fun scheduleWithFixedDelay(
                command: Runnable,
                initialDelay: Long,
                delay: Long,
                unit: TimeUnit,
            ): ScheduledFuture<*> = throw rejectError

            override fun shutdown() = Unit

            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

            override fun isShutdown(): Boolean = false

            override fun isTerminated(): Boolean = false

            override fun awaitTermination(
                timeout: Long,
                unit: TimeUnit,
            ): Boolean = true

            override fun <T : Any?> submit(task: Callable<T>): Future<T> = throw rejectError

            override fun <T : Any?> submit(
                task: Runnable,
                result: T,
            ): Future<T> = throw rejectError

            override fun submit(task: Runnable): Future<*> = throw rejectError

            override fun <T : Any?> invokeAll(tasks: MutableCollection<out Callable<T>>): MutableList<Future<T>> =
                throw rejectError

            override fun <T : Any?> invokeAll(
                tasks: MutableCollection<out Callable<T>>,
                timeout: Long,
                unit: TimeUnit,
            ): MutableList<Future<T>> = throw rejectError

            override fun <T : Any?> invokeAny(tasks: MutableCollection<out Callable<T>>): T = throw rejectError

            override fun <T : Any?> invokeAny(
                tasks: MutableCollection<out Callable<T>>,
                timeout: Long,
                unit: TimeUnit,
            ): T = throw rejectError

            override fun execute(command: Runnable) = throw rejectError
        }

    private class DirectCallbackStage<T> : CompletionStage<T> by CompletableFuture() {
        private var callback: java.util.function.BiConsumer<in T, in Throwable?>? = null

        override fun whenComplete(action: java.util.function.BiConsumer<in T, in Throwable?>): CompletionStage<T> {
            callback = action
            return this
        }

        fun deliver(value: T) {
            checkNotNull(callback).accept(value, null)
        }
    }

    private fun sampleRequest(): Request = TestExecutors.sampleRequest("/sweep")

    private fun countingThrowingBody(
        text: String,
        closeError: Throwable,
    ): CloseCountingResponseBody = CloseCountingResponseBody.ofText(text, type = null) { throw closeError }

    private fun countingThrowingCloseable(
        closeError: Throwable,
        closes: AtomicInteger,
    ): AutoCloseable =
        AutoCloseable {
            closes.incrementAndGet()
            throw closeError
        }

    private fun <T> runHandlerReturning(
        body: ResponseBody,
        handler: ResponseHandler<T>,
    ): Pair<Throwable, Throwable?> {
        val tasks = ArrayDeque<Runnable>()
        val sender = FutureSender { CompletableFuture.completedFuture(responseWithBody(Status.OK, body)) }
        val future = sender.sendAsync(sampleRequest(), handler, RequestOptions.EMPTY) { tasks.add(it) }
        val threadErr = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        return awaitFailure(future) to threadErr
    }

    private fun throwingCloseResponse(
        closeError: Throwable,
        request: Request = sampleRequest(),
        status: Status = Status.OK,
    ): Response = responseWithBody(status, countingThrowingBody("", closeError), request)

    private fun responseWithBody(
        status: Status,
        body: ResponseBody,
        request: Request = sampleRequest(),
    ): Response =
        Response.builder()
            .request(request)
            .status(status)
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()

    private fun failingReadSource(readError: Throwable): BufferedSource =
        Io.provider.bufferedSource(
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long = throw readError

                override fun close() = Unit
            },
        )

    private fun awaitFailure(future: CompletableFuture<*>): Throwable {
        val ex =
            assertFailsWith<ExecutionException> {
                future.get(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
        return checkNotNull(ex.cause)
    }

    private fun assertHasSuppressed(
        primary: Throwable,
        expectedSuppressed: Throwable,
    ) {
        assertTrue(
            primary.suppressed.any { it === expectedSuppressed },
            "expected suppressed $expectedSuppressed on $primary, got ${primary.suppressed.toList()}",
        )
    }
}
