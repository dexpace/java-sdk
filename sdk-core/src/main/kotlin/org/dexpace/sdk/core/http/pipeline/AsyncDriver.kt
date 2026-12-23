/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.closeAfter
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeUnreceivedValue
import org.dexpace.sdk.core.internal.completeAsyncThroughOverrides
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.function.Supplier
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/**
 * Asynchronous engine entry point (SD-26, §6.2.3).
 *
 * Allocates only the [CallFuture] itself, which simultaneously serves as the returned
 * [CompletableFuture], the coroutine's terminal continuation, its [EngineDriver], and the first
 * executor [Runnable] task.
 */
internal object AsyncDriver {
    /**
     * Captures the calling thread's context through [plan]'s propagators and hands it to [send]. A
     * propagator that throws fails the returned future, as any other user code of the call does,
     * instead of the caller (ASYNC-2).
     */
    internal inline fun capturing(
        plan: CallPlan,
        send: (CapturedContext) -> CompletableFuture<Response>,
    ): CompletableFuture<Response> {
        val captured =
            try {
                CapturedContext.capture(plan.propagators, bindCallSpan = plan.hasCallSpan)
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (t: Throwable) {
                return Futures.failed(asForeignCancellation(t))
            }
        return send(captured)
    }

    internal fun start(
        call: Call,
        executor: Executor,
    ): CallFuture {
        call.phase = Call.PHASE_QUEUED
        val future = CallFuture(call, executor)
        try {
            executor.execute(future)
        } catch (vm: VirtualMachineError) {
            future.completeFailureFromStart(vm)
            closeUnreceivedValue(future)
            throw vm
        } catch (t: Throwable) {
            future.completeFailureFromStart(t)
        }
        return future
    }
}

/**
 * Combined [CompletableFuture], [EngineDriver], coroutine completion, and first executor [Runnable]
 * for a single asynchronous [Call] (SD-26, SD-27, §6.2.3 rule 2).
 *
 * - Every external completion (`cancel`, `complete`, `completeExceptionally`, `obtrudeValue`,
 *   `obtrudeException`, `orTimeout`) aborts the in-flight call unless the engine has already
 *   committed via `Call.tryMarkDone()`.
 * - If the engine produces a [Response] whose delivery loses to an external completion, the
 *   response is closed immediately (ASYNC-5).
 * - If [executor] rejects a resumption task, the carried response is closed, the call is cancelled,
 *   and the coroutine unwinds on the rejecting thread so held responses close and `FailureHook`s
 *   run; the future fails with the [RejectedExecutionException] (SD-26). An executor that throws
 *   anything else is taken the same way, and one that ran the task before throwing has the call
 *   cancelled and the future failed with what it threw, unless the call already ended, so a call it
 *   already resumed sends nothing more. A virtual-machine error is rethrown: from `sendAsync` for
 *   the first task, after closing a response its future already holds, which nobody receives
 *   (SEAM-30); to the thread dispatching a resumption, except inside a stage's completion callback
 *   or a scheduler's timer task, where `CompletableFuture` or the scheduler catches it and nobody
 *   reads it: the future fails with it unless the call already ended, when nothing holds it
 *   (#602). A scheduler that rejects Retry's backoff fails the call the same way, so the retryable
 *   response it was waiting to re-send is closed, not returned (#317 records this for the deleted
 *   RetryRecovery).
 */
internal class CallFuture(
    private val call: Call,
    private val executor: Executor,
) : CompletableFuture<Response>(), EngineDriver, Runnable {
    @Volatile
    private var rejectionError: Throwable? = null

    override val context: CoroutineContext
        get() = this

    override val isAsync: Boolean
        get() = true

    override fun recordRejection(cause: Throwable) {
        if (rejectionError == null) {
            rejectionError = cause
        }
    }

    override fun run() {
        if (call.isAborted() || call.isDone()) {
            return
        }
        if (call.isCallDeadlineExceededNow()) {
            call.cancel(byDeadline = true)
        } else {
            call.phase = Call.PHASE_HANDLER
        }
        runFirstSegment()
    }

    private fun runFirstSegment() {
        val scope =
            try {
                call.context.enterSegment()
            } catch (t: Throwable) {
                deliverFailure(t)
                return
            }
        var outcome: Any? = null
        var failure: Throwable? = null
        try {
            EventLoopCheck.checkCurrentThread()
            outcome = (Call::runCall).startCoroutineUninterceptedOrReturn(call, this)
        } catch (t: Throwable) {
            failure = t
        }
        failure = scope.closeAfter(failure)
        when {
            outcome === COROUTINE_SUSPENDED -> failure?.let { failSegmentExit(it) }
            failure == null -> deliverResponse(outcome as Response)
            else -> {
                closeQuietly(outcome as Response?)
                deliverFailure(failure)
            }
        }
    }

    /**
     * Cancels the call and fails its future with [cause]. A call that already ended has reported its
     * outcome, so [cause] is thrown to the executor, as a virtual-machine error is in any case.
     */
    override fun failSegmentExit(cause: Throwable) {
        recordRejection(cause)
        val isEnded = !call.cancel(byDeadline = false)
        if (isEnded || cause is VirtualMachineError) {
            throw cause
        }
    }

    override fun dispatch(task: Runnable) {
        val toRun =
            if (task is ResumptionTask) {
                task
            } else {
                Runnable {
                    val scope = call.context.enterSegment()
                    try {
                        task.run()
                    } finally {
                        scope.close()
                    }
                }
            }
        try {
            executor.execute(toRun)
        } catch (vm: VirtualMachineError) {
            unwindOnExecutorFailure(task, vm)
            throw vm
        } catch (t: Throwable) {
            unwindOnExecutorFailure(task, t)
        }
    }

    override fun resumeWith(result: Result<Response>) {
        val error = result.exceptionOrNull()
        if (error != null) {
            deliverFailure(error)
        } else {
            deliverResponse(result.getOrThrow())
        }
    }

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        val changed = super.cancel(mayInterruptIfRunning)
        if (changed) {
            call.cancel(byDeadline = false)
        }
        return changed
    }

    override fun complete(value: Response): Boolean {
        val changed = super.complete(value)
        if (changed) {
            call.cancel(byDeadline = false)
        }
        return changed
    }

    override fun completeExceptionally(ex: Throwable): Boolean {
        val changed = super.completeExceptionally(ex)
        if (changed) {
            call.cancel(byDeadline = false)
        }
        return changed
    }

    override fun obtrudeValue(value: Response) {
        super.obtrudeValue(value)
        call.cancel(byDeadline = false)
    }

    override fun obtrudeException(ex: Throwable) {
        super.obtrudeException(ex)
        call.cancel(byDeadline = false)
    }

    /** Overrides JDK 9+'s `completeAsync`, which bypasses the overrides above. */
    public fun completeAsync(
        supplier: Supplier<out Response>,
        executor: Executor,
    ): CompletableFuture<Response> = completeAsyncThroughOverrides(this, supplier, executor)

    /**
     * Fails the call with what its executor threw while taking the first task. The executor may
     * have run that task before throwing, so the failure is recorded and the call cancelled first:
     * one it already started stops there and sends nothing more, and its unwinding reports this
     * failure, as a call whose resumption the executor failed does.
     */
    internal fun completeFailureFromStart(error: Throwable) {
        recordRejection(error)
        call.cancel(byDeadline = false)
        super.completeExceptionally(error)
    }

    private fun deliverResponse(response: Response) {
        if (!super.complete(response)) {
            closeQuietly(response)
        }
    }

    private fun deliverFailure(error: Throwable) {
        val mapped = normalizeCallFailure(call, error)
        call.tryMarkDone()
        val reported = if (mapped is VirtualMachineError) mapped else (rejectionError ?: mapped)
        super.completeExceptionally(reported)
        if (mapped is VirtualMachineError) {
            throw mapped
        }
    }

    /**
     * Ends the call with [cause], which [executor] threw while taking [task]: unwinds through a
     * resumption task it never ran, or cancels the call and fails the future with [cause] when it
     * ran the task or the task is no resumption, unless the call already ended, whose future keeps
     * its outcome.
     */
    private fun unwindOnExecutorFailure(
        task: Runnable,
        cause: Throwable,
    ) {
        if (task is ResumptionTask && task.tryClaim()) {
            unwindClaimed(task, cause)
        } else {
            recordRejection(cause)
            call.cancel(byDeadline = false)
            deliverFailure(cause)
        }
    }

    /** Unwinds the call through [task], whose resumption the caller has claimed. */
    private fun unwindClaimed(
        task: ResumptionTask,
        cause: Throwable,
    ) {
        task.closeCarriedResponse()
        recordRejection(cause)
        call.cancel(byDeadline = false)
        task.unwindRejected(cause)
    }
}
