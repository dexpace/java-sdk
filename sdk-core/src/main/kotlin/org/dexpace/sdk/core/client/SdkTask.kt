/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.pipeline.asForeignCancellation
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeUnreceivedValue
import org.dexpace.sdk.core.internal.completeAsyncThroughOverrides
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Supplier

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
internal open class SdkTask<T>(
    private val task: Callable<T>,
    private val onFinish: ((SdkTask<T>) -> Unit)? = null,
    private val claimable: Boolean = false,
) : CompletableFuture<T>(), Runnable {
    private val lock = ReentrantLock()
    private var state: Int = STATE_NEW
    private var runner: Thread? = null
    private var deliveredInterrupt: Boolean = false

    override fun run() {
        executeIfClaimed()
    }

    /**
     * Attempts to claim this task if it has not yet started or been cancelled, running it inline
     * on the calling thread if claimed. Returns `true` if this call ran the task.
     */
    internal fun claimAndRunInline(): Boolean = executeIfClaimed()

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

    private fun executeIfClaimed(): Boolean {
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
            result = task.call()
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
                // Clear ONLY the interrupt this SdkTask delivered (CFG-20 / #259).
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
                if (failure is CancellationException) {
                    IOException("Task cancelled", failure)
                } else {
                    failure
                }
            super.completeExceptionally(mapped)
            if (failure is VirtualMachineError) {
                throw failure
            }
        } else {
            @Suppress("UNCHECKED_CAST")
            val value = result as T
            if (!super.complete(value) && value is AutoCloseable) {
                closeQuietly(value)
            }
        }
    }

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        val changed = super.cancel(mayInterruptIfRunning)
        if (changed) {
            abortRunner()
        }
        return changed
    }

    override fun complete(value: T): Boolean {
        val changed = super.complete(value)
        if (changed) {
            abortRunner()
        }
        return changed
    }

    override fun completeExceptionally(ex: Throwable): Boolean {
        val changed = super.completeExceptionally(ex)
        if (changed) {
            abortRunner()
        }
        return changed
    }

    override fun obtrudeValue(value: T) {
        super.obtrudeValue(value)
        abortRunner()
    }

    override fun obtrudeException(ex: Throwable) {
        super.obtrudeException(ex)
        abortRunner()
    }

    /** Overrides JDK 9+'s `completeAsync`, which bypasses the overrides above. */
    public fun completeAsync(
        supplier: Supplier<out T>,
        executor: Executor,
    ): CompletableFuture<T> = completeAsyncThroughOverrides(this, supplier, executor)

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

        internal fun <T> submit(
            executor: Executor,
            task: Callable<T>,
            onFinish: ((SdkTask<T>) -> Unit)? = null,
        ): SdkTask<T> {
            val future = SdkTask(task, onFinish)
            try {
                executor.execute(future)
            } catch (vm: VirtualMachineError) {
                future.completeExceptionally(vm)
                onFinish?.invoke(future)
                closeUnreceivedValue(future)
                throw vm
            } catch (t: Throwable) {
                future.completeExceptionally(asForeignCancellation(t))
                onFinish?.invoke(future)
            }
            return future
        }
    }
}

/**
 * Claimable [SdkTask] created by [Call.fork] that also acts as its own [RegisteredFork] handle
 * so no extra wrapper object is allocated per fork (SD-51, SD-27).
 */
internal class ForkTask<T>(
    override val owner: Any,
    task: Callable<T>,
    onFinish: (SdkTask<T>) -> Unit,
) : SdkTask<T>(task = task, onFinish = onFinish, claimable = true), RegisteredFork {
    override fun cancelFork() {
        cancel(true)
    }
}
