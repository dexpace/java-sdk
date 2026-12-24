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
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.core.testing.SseTestBodies
import org.dexpace.sdk.core.testing.withMdcAdapter
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.helpers.BasicMDCAdapter
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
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

    @Test
    fun `Suspensions StageLeaf deliverOutcome closes response via closeSuppressing on interrupted blocking send`() {
        val closeIo = IOException("stage-leaf interrupted close io")
        val ioBody = countingThrowingBody("", closeIo)
        val (ioThrown, ioInterrupted, ioCancelled) = runStageLeafInterruptedBlocking(ioBody)
        assertIs<InterruptedIOException>(ioThrown)
        assertHasSuppressed(ioThrown, closeIo)
        assertTrue(ioInterrupted, "blocking send must preserve caller interrupt flag")
        assertTrue(ioCancelled, "interrupted blocking StageLeaf delivery must cancel call")
        assertEquals(1, ioBody.closeCount)

        val closeOom = OutOfMemoryError("stage-leaf interrupted close oom")
        val vmeBody = countingThrowingBody("", closeOom)
        val (vmeThrown, vmeInterrupted, vmeCancelled) = runStageLeafInterruptedBlocking(vmeBody)
        assertSame(closeOom, vmeThrown)
        assertTrue(vmeThrown.suppressed.any { it is InterruptedIOException })
        assertTrue(vmeInterrupted, "blocking send must preserve caller interrupt flag on VME")
        assertTrue(vmeCancelled, "interrupted blocking StageLeaf delivery must cancel call")
        assertEquals(1, vmeBody.closeCount)
    }

    @Test
    fun `Suspensions unwrapDoneFuture cancels call on interrupted failed or cancelled done future`() {
        val stageFailure = IllegalStateException("done stage boom")
        val failedFuture = CompletableFuture<Response>().apply { completeExceptionally(stageFailure) }
        val (failedThrown, failedInterrupted, failedCancelled) = runUnwrapDoneInterruptedStage(failedFuture)
        assertIs<InterruptedIOException>(failedThrown)
        assertSame(stageFailure, failedThrown.cause)
        assertTrue(failedInterrupted, "interrupt flag must stay set")
        assertTrue(failedCancelled, "call must be cancelled on interrupted failed done future")

        val cancelledFuture = CompletableFuture<Response>().apply { cancel(false) }
        val (cancelThrown, cancelInterrupted, cancelCancelled) = runUnwrapDoneInterruptedStage(cancelledFuture)
        assertIs<InterruptedIOException>(cancelThrown)
        assertTrue(cancelInterrupted, "interrupt flag must stay set")
        assertTrue(cancelCancelled, "call must be cancelled on interrupted cancelled done future")

        val stageOom = OutOfMemoryError("done stage oom")
        val vmeFuture = CompletableFuture<Response>().apply { completeExceptionally(stageOom) }
        val (vmeThrown, vmeInterrupted, _) = runUnwrapDoneInterruptedStage(vmeFuture)
        assertSame(stageOom, vmeThrown)
        assertTrue(vmeInterrupted, "interrupt flag must stay set on VME")
    }

    @Test
    fun `CallFuture unwindClaimed publishes suppressed errors before whenComplete and aligns VME`() {
        // (1) whenComplete observer already sees unwindScopeErr on closeOom.suppressed
        val rej1 = RejectedExecutionException("resumption rejected (observer)")
        val closeOom1 = OutOfMemoryError("carried response close oom (observer)")
        val unwindScopeErr = IllegalStateException("unwind scope close boom (observer)")
        val obs1 = AtomicReference<List<Throwable>>()
        val (f1, t1) = runUnwindClaimedWithUnwindFailure(rej1, closeOom1, unwindScopeErr, obs1)
        assertSame(closeOom1, f1)
        assertSame(closeOom1, t1)
        assertTrue(obs1.get().orEmpty().any { it === rej1 }, "whenComplete must see rejection error")
        assertTrue(obs1.get().orEmpty().any { it === unwindScopeErr }, "whenComplete must see unwindScopeErr")

        // (2) Primary VME vs secondary unwind VME keeps future and thread aligned on primary VME
        val rej2 = RejectedExecutionException("resumption rejected (double vme)")
        val closeOom2 = OutOfMemoryError("primary close oom")
        val unwindOom2 = OutOfMemoryError("secondary unwind oom")
        val obs2 = AtomicReference<List<Throwable>>()
        val (f2, t2) = runUnwindClaimedWithUnwindFailure(rej2, closeOom2, unwindOom2, obs2)
        assertSame(closeOom2, f2)
        assertSame(closeOom2, t2)
        assertHasSuppressed(closeOom2, rej2)
        assertHasSuppressed(closeOom2, unwindOom2)
        assertTrue(obs2.get().orEmpty().any { it === unwindOom2 }, "whenComplete must see secondary unwind VME")

        // (3) Non-VM rejection + unwind VME promotes cleanly on both future and thread
        val rej3 = RejectedExecutionException("resumption rejected (promote)")
        val unwindOom3 = OutOfMemoryError("promoted unwind oom")
        val obs3 = AtomicReference<List<Throwable>>()
        val (f3, t3) = runUnwindClaimedWithUnwindFailure(rej3, closeError = null, unwindOom3, obs3)
        assertSame(unwindOom3, f3)
        assertSame(unwindOom3, t3)
        assertHasSuppressed(unwindOom3, rej3)
        assertTrue(obs3.get().orEmpty().any { it === rej3 }, "whenComplete must see suppressed rejection")

        // (4) Primary VME vs FailureHook secondary VME inside deliverFailure stays aligned on primary VME
        val rej4 = RejectedExecutionException("resumption rejected (hook vme)")
        val closeOom4 = OutOfMemoryError("primary close oom (hook)")
        val hookOom4 = OutOfMemoryError("hook secondary oom")
        val obs4 = AtomicReference<List<Throwable>>()
        val (f4, t4) = runUnwindClaimedWithUnwindFailure(rej4, closeOom4, null, obs4, hookOom4)
        assertSame(closeOom4, f4)
        assertSame(closeOom4, t4)
        assertHasSuppressed(closeOom4, rej4)
        assertHasSuppressed(closeOom4, hookOom4)
        assertTrue(obs4.get().orEmpty().any { it === hookOom4 }, "whenComplete must see hook secondary VME")
    }

    @Test
    fun `Futures closeUnreceivedValue keeps primary VME over secondary close VME`() {
        // (1) AsyncDriver.start: executor runs first task inline (producing Response) then throws primary VME
        val primaryDriverOom = OutOfMemoryError("driver exec primary oom")
        val secondaryDriverCloseOom = OutOfMemoryError("driver close secondary oom")
        val driverBody = countingThrowingBody("ok", secondaryDriverCloseOom)
        val pipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> responseWithBody(Status.OK, driverBody, req) })
                .remove(Retry.ID)
                .build()
        val driverThrown =
            assertFailsWith<OutOfMemoryError> {
                pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY) { task ->
                    task.run()
                    throw primaryDriverOom
                }
            }
        assertSame(primaryDriverOom, driverThrown)
        assertEquals(1, driverBody.closeCount)

        // (2) Sender handler overload: executor runs handler inline (producing AutoCloseable) then throws primary VME
        val primaryHandlerOom = OutOfMemoryError("handler exec primary oom")
        val secondaryOrphanCloseOom = OutOfMemoryError("handler orphan close secondary oom")
        val orphanCloses = AtomicInteger(0)
        val orphan = countingThrowingCloseable(secondaryOrphanCloseOom, orphanCloses)
        val sender = FutureSender { CompletableFuture.completedFuture(TestExecutors.okResponse(sampleRequest())) }
        val handlerThrown =
            assertFailsWith<OutOfMemoryError> {
                sender.sendAsync(sampleRequest(), ResponseHandler { orphan }, RequestOptions.EMPTY) { task ->
                    task.run()
                    throw primaryHandlerOom
                }
            }
        assertSame(primaryHandlerOom, handlerThrown)
        assertEquals(1, orphanCloses.get())
    }

    @Test
    fun `AsyncPaginator Walk resume closes staged response and fails result when MDC restore throws`() {
        // (1) Pooled executor: non-VM restore failure + close IOException -> closes staged response, no hang
        val pool = Executors.newSingleThreadExecutor()
        try {
            val poolRestoreErr = IllegalStateException("paginator restore boom (pool)")
            val poolCloseIo = IOException("paginator staged close io")
            val poolBody = countingThrowingBody("a", poolCloseIo)
            val poolErr = runPaginatorMdcRestoreFailure(pool, poolRestoreErr, poolBody)
            assertSame(poolRestoreErr, poolErr)
            assertHasSuppressed(poolErr, poolCloseIo)
            assertEquals(1, poolBody.closeCount)
        } finally {
            pool.shutdownNow()
        }

        // (2) Direct executor: non-VM restore failure + close VME -> promotes close VME without hanging
        val directRestoreErr = IllegalStateException("paginator restore boom (direct)")
        val directCloseOom = OutOfMemoryError("paginator staged close oom")
        val directBody = countingThrowingBody("a", directCloseOom)
        val directErr = runPaginatorMdcRestoreFailure(Executor { it.run() }, directRestoreErr, directBody)
        assertSame(directCloseOom, directErr)
        assertHasSuppressed(directCloseOom, directRestoreErr)
        assertEquals(1, directBody.closeCount)

        // (3) MDC scope.close() failure after drive suspends fails result without hanging (#603)
        val scopeCloseErr = IllegalStateException("paginator mdc scope close boom")
        val (scopeFutureErr, scopeThreadErr) = runPaginatorMdcScopeCloseFailure(scopeCloseErr)
        assertSame(scopeCloseErr, scopeFutureErr)
        assertEquals(null, scopeThreadErr)
    }

    @Test
    fun `Async entry points fail future on MDC capture error and rethrow VME`() {
        val sends = AtomicInteger(0)
        val direct = Executor { it.run() }
        val customSender =
            Sender { req, _ ->
                sends.incrementAndGet()
                TestExecutors.okResponse(req)
            }
        val transport =
            HttpTransport { req, _ ->
                sends.incrementAndGet()
                TestExecutors.okResponse(req)
            }
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).build()
        val paginator = AsyncPaginator(customSender, sampleRequest(), singlePageStrategy(), executor = direct)

        val entries: List<() -> CompletableFuture<*>> =
            listOf(
                { customSender.sendAsync(sampleRequest(), RequestOptions.EMPTY, direct) },
                { customSender.sendAsync(sampleRequest(), ResponseHandler { "ok" }, RequestOptions.EMPTY, direct) },
                { pipeline.sendAsync(sampleRequest(), ResponseHandler { "ok" }, RequestOptions.EMPTY, direct) },
                { paginator.collectAllAsync() },
            )

        val captureBoom = IllegalStateException("mdc capture boom")
        withFailingCaptureMdc(captureBoom) {
            entries.forEach { start ->
                val future = start()
                assertSame(captureBoom, awaitFailure(future))
                assertFalse(future.isCancelled)
            }
        }
        val foreignCancel = CancellationException("mdc foreign cancel")
        withFailingCaptureMdc(foreignCancel) {
            entries.forEach { start ->
                val future = start()
                val err = assertIs<IOException>(awaitFailure(future))
                assertSame(foreignCancel, err.cause)
                assertFalse(future.isCancelled)
            }
        }
        val captureOom = OutOfMemoryError("mdc capture oom")
        withFailingCaptureMdc(captureOom) {
            entries.forEach { start ->
                assertSame(captureOom, assertFailsWith<OutOfMemoryError> { start() })
            }
        }
        assertEquals(0, sends.get(), "failed MDC capture must not dispatch any send")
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
        val body = throwingMediaTypeBody(mediaTypeError, closeError)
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
        closes: AtomicInteger = AtomicInteger(0),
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

    private fun secondScopeClosePropagator(unwindScopeError: Throwable?): ContextPropagator {
        val restores = AtomicInteger(0)
        return ContextPropagator {
            Restorer {
                val idx = restores.incrementAndGet()
                ContextScope {
                    if (idx == 2 && unwindScopeError != null) {
                        throw unwindScopeError
                    }
                }
            }
        }
    }

    private fun runUnwindClaimedWithUnwindFailure(
        rejectError: Throwable,
        closeError: Throwable?,
        unwindScopeError: Throwable?,
        observedSuppressed: AtomicReference<List<Throwable>>? = null,
        failureHookError: Throwable? = null,
    ): Pair<Throwable, Throwable?> {
        val stage = DirectCallbackStage<Response>()
        val builder =
            HttpPipeline.builder(asyncStageTransport(stage))
                .remove(Retry.ID)
                .propagate(secondScopeClosePropagator(unwindScopeError))
        if (failureHookError != null) {
            builder.onFailure(Position.CALL) { _, _ -> throw failureHookError }
        }
        val pipeline = builder.build()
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
        if (observedSuppressed != null) {
            future.whenComplete { _, err ->
                observedSuppressed.set(if (err != null) Futures.unwrap(err).suppressed.toList() else emptyList())
            }
        }
        tasks.removeFirst().run()
        val response =
            if (closeError != null) {
                throwingCloseResponse(closeError)
            } else {
                TestExecutors.okResponse(sampleRequest())
            }
        val threadThrown = runCatching { stage.deliver(response) }.exceptionOrNull()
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

    private fun runStageLeafInterruptedBlocking(body: CloseCountingResponseBody): Triple<Throwable, Boolean, Boolean> =
        runInterruptedBlockingStage { req -> immediateStage(responseWithBody(Status.OK, body, req)) }

    private fun runUnwrapDoneInterruptedStage(stage: CompletionStage<Response>): Triple<Throwable, Boolean, Boolean> =
        runInterruptedBlockingStage { stage }

    private fun runInterruptedBlockingStage(
        stageFactory: (Request) -> CompletionStage<Response>,
    ): Triple<Throwable, Boolean, Boolean> {
        val callRef = AtomicReference<Call>()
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
                    callRef.set(call)
                    Thread.currentThread().interrupt()
                    return stageFactory(request)
                }
            }
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).build()
        return try {
            val thrown = assertFailsWith<Throwable> { pipeline.send(sampleRequest()) }
            Triple(thrown, Thread.currentThread().isInterrupted, checkNotNull(callRef.get()).isCancelled)
        } finally {
            Thread.interrupted()
        }
    }

    private fun <T> immediateStage(value: T): CompletionStage<T> =
        object : CompletionStage<T> by CompletableFuture() {
            override fun whenComplete(action: java.util.function.BiConsumer<in T, in Throwable?>): CompletionStage<T> {
                action.accept(value, null)
                return this
            }
        }

    private fun runPaginatorMdcRestoreFailure(
        executor: Executor,
        restoreError: Throwable,
        body: CloseCountingResponseBody,
    ): Throwable {
        val page1 = CompletableFuture<Response>()
        val failRestore = AtomicBoolean(false)
        val failingRestoreAdapter =
            object : BasicMDCAdapter() {
                override fun getCopyOfContextMap(): MutableMap<String, String>? {
                    if (failRestore.get()) {
                        throw restoreError
                    }
                    return null
                }
            }
        return withMdcAdapter(failingRestoreAdapter) {
            val paginator =
                AsyncPaginator(
                    sender = FutureSender { page1 },
                    initialRequest = sampleRequest(),
                    strategy = singlePageStrategy(),
                    executor = executor,
                )
            val future = paginator.forEachAsync { }
            if (executor is ExecutorService) {
                executor.submit {}.get(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
            failRestore.set(true)
            page1.complete(responseWithBody(Status.OK, body))
            awaitFailure(future)
        }
    }

    private fun runPaginatorMdcScopeCloseFailure(scopeCloseError: Throwable): Pair<Throwable, Throwable?> {
        val page1 = CompletableFuture<Response>()
        val failingClearAdapter =
            object : BasicMDCAdapter() {
                override fun clear() {
                    throw scopeCloseError
                }
            }
        return withMdcAdapter(failingClearAdapter) {
            val tasks = ArrayDeque<Runnable>()
            val paginator =
                AsyncPaginator(
                    sender = FutureSender { page1 },
                    initialRequest = sampleRequest(),
                    strategy = singlePageStrategy(),
                    executor = { tasks.add(it) },
                )
            val future = paginator.forEachAsync { }
            val threadThrown = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
            assertTrue(page1.isCancelled, "in-flight page future must be cancelled when scope close fails the walk")
            awaitFailure(future) to threadThrown
        }
    }

    private fun withFailingCaptureMdc(
        captureError: Throwable,
        block: () -> Unit,
    ) {
        val failingCaptureAdapter =
            object : BasicMDCAdapter() {
                override fun getCopyOfContextMap(): MutableMap<String, String>? = throw captureError
            }
        withMdcAdapter(failingCaptureAdapter, block)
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
        object : ScheduledExecutorService by ManualScheduler() {
            override fun schedule(
                command: Runnable,
                delay: Long,
                unit: TimeUnit,
            ): ScheduledFuture<*> = throw rejectError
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
