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
import org.dexpace.sdk.core.instrumentation.FakeSlf4jLogger
import org.dexpace.sdk.core.instrumentation.Restorer
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.SseTestBodies
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.MDCAdapter
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
        val senderIo = completedSender(throwingCloseResponse(closeIo))
        val futureIo =
            senderIo.sendAsync(sampleRequest(), ResponseHandler { "ok" }, RequestOptions.EMPTY) { throw rejectedIo }
        val ioErr = awaitFailure(futureIo)
        assertSame(rejectedIo, ioErr)
        assertHasSuppressed(ioErr, closeIo)

        val rejectedVme = RejectedExecutionException("handler pool rejected (vme)")
        val closeOom = OutOfMemoryError("response close oom")
        val senderVme = completedSender(throwingCloseResponse(closeOom))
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
        val okObserved = ObservedResponseBody(throwingCloseBody("hi", closeIo), PREVIEW_LIMIT_BYTES) {}
        assertEquals("hi", okObserved.string())

        val closeOom = OutOfMemoryError("eof close oom")
        val vmeObserved = ObservedResponseBody(throwingCloseBody("hi", closeOom), PREVIEW_LIMIT_BYTES) {}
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
            val sender = completedSender(throwingCloseResponse(bodyCloseError))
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
        val sender = completedSender(throwingCloseResponse(bodyCloseError))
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

    private fun completedSender(response: Response): Sender =
        object : Sender {
            override fun send(
                request: Request,
                options: RequestOptions,
            ): Response = error("unused")

            override fun sendAsync(
                request: Request,
                options: RequestOptions,
                executor: Executor,
            ): CompletableFuture<Response> = CompletableFuture.completedFuture(response)
        }

    private fun sampleRequest(): Request = TestExecutors.sampleRequest("/sweep")

    private fun throwingCloseResponse(
        closeError: Throwable,
        request: Request = sampleRequest(),
        status: Status = Status.OK,
    ): Response = responseWithBody(status, throwingCloseBody("", closeError), request)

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

    private fun throwingCloseBody(
        text: String,
        closeError: Throwable,
    ): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = text.toByteArray(Charsets.UTF_8).size.toLong()

            override fun source(): BufferedSource = Io.provider.source(text.toByteArray(Charsets.UTF_8))

            override fun close() = throw closeError
        }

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

    private fun <T> withMdcAdapter(
        adapter: MDCAdapter,
        block: () -> T,
    ): T {
        val field = MDC::class.java.getDeclaredField("MDC_ADAPTER").apply { isAccessible = true }
        val original = field.get(null)
        field.set(null, adapter)
        return try {
            block()
        } finally {
            field.set(null, original)
        }
    }
}
