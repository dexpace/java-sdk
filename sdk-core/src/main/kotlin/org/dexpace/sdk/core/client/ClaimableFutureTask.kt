/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.pipeline.wrapForeignCancellation
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.internal.ExternalCompletionFuture
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeUndeliveredResult
import org.dexpace.sdk.core.internal.withLockYielding
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Shared interruptible-task [CompletableFuture] backing [Sender]'s default `sendAsync`,
 * `Call.fork`, and single-flight bearer token fetches (SD-14, SD-26, SD-27, CFG-20, CFG-21).
 *
 * - External completion (`cancel`, `complete`, `completeExceptionally`, `obtrude*`) before the
 *   task finishes prevents a queued task from starting, or interrupts the running worker thread
 *   under SD-27's handshake (setting the interrupt flag only if clear, and clearing only an
 *   interrupt this task delivered when the worker exits so pre-existing flags survive).
 * - If the task produces an [AutoCloseable] result after the future was externally completed,
 *   the result is closed best-effort via [closeQuietly].
 * - When [claimable] is `true`, a waiter that blocks via [get], timed [get], [join], or
 *   [claimAndRunInline] claims and runs an unstarted task inline to prevent starvation on
 *   saturated or single-threaded executors (SD-26, SD-51).
 */
internal open class ClaimableFutureTask<T>(
    protected val task: Callable<T>,
    private val onFinish: ((ClaimableFutureTask<T>) -> Unit)? = null,
    private val claimable: Boolean = false,
    private val forCaller: Boolean = false,
) : ExternalCompletionFuture<T>(), Runnable {
    private val lock = ReentrantLock()
    private var state: Int = STATE_NEW
    private var runner: Thread? = null
    private var deliveredInterrupt: Boolean = false

    override fun run() {
        executeIfClaimed(inlineClaim = false)
    }

    /**
     * Attempts to claim this task if it has not yet started or been cancelled, running it inline
     * on the calling thread if claimed. Returns `true` if this call ran the task.
     */
    @JvmSynthetic
    internal fun claimAndRunInline(): Boolean = executeIfClaimed(inlineClaim = true)

    override fun get(): T {
        if (claimable && !isDone) {
            claimAndRunInline()
        }
        return super.get()
    }

    override fun get(
        timeout: Long,
        unit: TimeUnit,
    ): T {
        if (claimable && !isDone) {
            claimAndRunInline()
        }
        return super.get(timeout, unit)
    }

    override fun join(): T {
        if (claimable && !isDone) {
            claimAndRunInline()
        }
        return super.join()
    }

    protected open fun invokeTask(inlineClaim: Boolean): T = task.call()

    private fun executeIfClaimed(inlineClaim: Boolean): Boolean {
        val current = Thread.currentThread()
        lock.withLockYielding {
            if (state != STATE_NEW || isDone) {
                return false
            }
            state = STATE_RUNNING
            runner = current
        }

        var result: T? = null
        var failure: Throwable? = null
        try {
            result = invokeTask(inlineClaim)
        } catch (t: Throwable) {
            failure = t
        } finally {
            var clearInterrupt = false
            lock.withLockYielding {
                state = STATE_FINISHED
                runner = null
                clearInterrupt = deliveredInterrupt
            }
            if (clearInterrupt) {
                // Clear ONLY the interrupt this ClaimableFutureTask delivered (CFG-20 / #259).
                Thread.interrupted()
            }
            onFinish?.invoke(this)
        }

        completeFromExecution(result, failure)
        return true
    }

    private fun completeFromExecution(
        result: T?,
        failure: Throwable?,
    ) {
        if (failure != null) {
            val mapped =
                when {
                    failure is CancellationException -> {
                        val io = IOException("Task cancelled", failure)
                        if (forCaller) io.toSdkException() else io
                    }
                    forCaller && failure is IOException -> failure.toSdkException()
                    else -> failure
                }
            completeExceptionallyInternal(mapped)
            if (failure is VirtualMachineError) {
                throw failure
            }
        } else {
            @Suppress("UNCHECKED_CAST")
            val value = result as T
            if (!completeInternal(value) && value is AutoCloseable) {
                closeQuietly(value)
            }
        }
    }

    override fun onExternalCompletion() = abortRunner()

    private fun abortRunner() {
        val current = Thread.currentThread()
        lock.withLockYielding {
            when (state) {
                STATE_NEW -> state = STATE_CANCELLED
                STATE_RUNNING -> {
                    val t = runner
                    if (t != null && t !== current && !t.isInterrupted) {
                        t.interrupt()
                        deliveredInterrupt = true
                    }
                }
            }
        }
    }

    companion object {
        private const val STATE_NEW = 0
        private const val STATE_RUNNING = 1
        private const val STATE_FINISHED = 2
        private const val STATE_CANCELLED = 3

        @JvmSynthetic
        internal fun <T> submit(
            executor: Executor,
            task: Callable<T>,
            onFinish: ((ClaimableFutureTask<T>) -> Unit)? = null,
            forCaller: Boolean = false,
        ): ClaimableFutureTask<T> {
            val future = ClaimableFutureTask(task, onFinish, forCaller = forCaller)
            try {
                executor.execute(future)
            } catch (vm: VirtualMachineError) {
                future.completeExceptionally(vm)
                onFinish?.invoke(future)
                closeUndeliveredResult(future, vm)
                throw vm
            } catch (t: Throwable) {
                val wrapped = wrapForeignCancellation(t)
                val mapped =
                    if (forCaller && wrapped is IOException) {
                        wrapped.toSdkException(null, defaultReached = false)
                    } else {
                        wrapped
                    }
                future.completeExceptionally(mapped)
                onFinish?.invoke(future)
            }
            return future
        }
    }
}

/**
 * Claimable [ClaimableFutureTask] created by [Call.fork] that also acts as its own [RegisteredFork] handle
 * so no extra wrapper object is allocated per fork (SD-51, SD-27).
 *
 * Carries the attempt deadline snapshotted when the fork was created; when claimed inline by a waiting
 * thread, runs under the earlier of that snapshot and the waiting thread's active attempt deadline
 * (computed only after winning the claim so an executor thread winning the race never inherits the
 * waiter's deadline).
 */
internal class ForkTask<T>(
    private val call: Call,
    override val owner: Any,
    private val capturedAttemptDeadlineNanos: Long,
    private val forkContext: CapturedContext,
    task: Callable<T>,
    onFinish: (ClaimableFutureTask<T>) -> Unit,
) : ClaimableFutureTask<T>(task = task, onFinish = onFinish, claimable = true), RegisteredFork {
    override fun invokeTask(inlineClaim: Boolean): T {
        val effectiveDeadline =
            if (inlineClaim) {
                minDeadlineNanos(capturedAttemptDeadlineNanos, call.activeAttemptDeadlineNanos())
            } else {
                capturedAttemptDeadlineNanos
            }
        return executeForkBody(call, owner, effectiveDeadline, forkContext, task)
    }

    override fun cancelFork() {
        cancel(true)
    }
}

private fun minDeadlineNanos(
    a: Long,
    b: Long,
): Long =
    when {
        a == Call.NO_DEADLINE -> b
        b == Call.NO_DEADLINE -> a
        else -> minOf(a, b)
    }
