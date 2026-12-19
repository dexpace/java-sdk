/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import java.util.concurrent.Executor

/**
 * Zero-dependency event-loop detection for `sendAsync` (SD-53, CALL-16).
 *
 * Rejects Netty `EventExecutorGroup` executors synchronously at the `sendAsync` call site and
 * fails calls whose first task runs on a Reactor `NonBlocking` thread, using [ClassValue] caches
 * so `sdk-core` references neither library directly and steady-state calls allocate nothing.
 */
internal object EventLoopCheck {
    private const val NETTY_EVENT_EXECUTOR_GROUP = "io.netty.util.concurrent.EventExecutorGroup"
    private const val REACTOR_NON_BLOCKING = "reactor.core.scheduler.NonBlocking"

    private val nettyExecutorCache: ClassValue<Boolean> =
        object : ClassValue<Boolean>() {
            override fun computeValue(type: Class<*>): Boolean = hasTypeInHierarchy(type, NETTY_EVENT_EXECUTOR_GROUP)
        }

    private val reactorNonBlockingCache: ClassValue<Boolean> =
        object : ClassValue<Boolean>() {
            override fun computeValue(type: Class<*>): Boolean = hasTypeInHierarchy(type, REACTOR_NON_BLOCKING)
        }

    /**
     * Throws [IllegalStateException] synchronously if [executor]'s class hierarchy contains
     * `io.netty.util.concurrent.EventExecutorGroup`.
     */
    internal fun checkExecutor(executor: Executor) {
        if (nettyExecutorCache.get(executor.javaClass)) {
            throw IllegalStateException(
                "Event-loop executor (${executor.javaClass.name}) is rejected by sendAsync; " +
                    "supply a worker Executor instead",
            )
        }
    }

    /**
     * Throws [IllegalStateException] if the current thread's class hierarchy implements
     * `reactor.core.scheduler.NonBlocking`.
     */
    internal fun checkCurrentThread() {
        val thread = Thread.currentThread()
        if (reactorNonBlockingCache.get(thread.javaClass)) {
            throw IllegalStateException(
                "Event-loop thread (${thread.javaClass.name}) cannot run an SDK call; " +
                    "supply a worker Executor instead",
            )
        }
    }

    private fun hasTypeInHierarchy(
        start: Class<*>,
        targetName: String,
    ): Boolean {
        var cur: Class<*>? = start
        while (cur != null) {
            if (cur.name == targetName || hasInterfaceInHierarchy(cur, targetName)) {
                return true
            }
            cur = cur.superclass
        }
        return false
    }

    private fun hasInterfaceInHierarchy(
        type: Class<*>,
        targetName: String,
    ): Boolean {
        for (iface in type.interfaces) {
            if (iface.name == targetName || hasInterfaceInHierarchy(iface, targetName)) {
                return true
            }
        }
        return false
    }
}
