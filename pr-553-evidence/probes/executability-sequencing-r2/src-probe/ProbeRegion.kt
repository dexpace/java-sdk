/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.probe

import java.util.concurrent.atomic.AtomicReferenceFieldUpdater
import java.util.concurrent.locks.ReentrantLock

internal class ProbeTable {
    val lock = ReentrantLock()
    val inside = ArrayList<Thread>()
    val delivered = HashSet<Thread>()
}

internal class ProbeRegion(private val plantExitWithoutLock: Boolean) {
    @Volatile
    var region: Any? = null

    fun enter() {
        UPDATER.compareAndSet(this, null, Thread.currentThread())
    }

    fun exit() {
        val me = Thread.currentThread()
        if (UPDATER.compareAndSet(this, me, null)) return
        val t = region as ProbeTable
        if (!plantExitWithoutLock) t.lock.lock()
        try {
            t.inside.remove(me)
            if (t.delivered.remove(me)) Thread.interrupted()
        } finally {
            if (!plantExitWithoutLock) t.lock.unlock()
        }
    }

    fun cancel() {
        var t = ProbeTable()
        while (true) {
            val r = region
            if (r is ProbeTable) {
                t = r
                break
            }
            t.inside.clear()
            if (r != null) t.inside.add(r as Thread)
            if (UPDATER.compareAndSet(this, r, t)) break
        }
        t.lock.lock()
        try {
            for (u in ArrayList(t.inside)) {
                if (u === Thread.currentThread()) continue
                if (!u.isInterrupted) {
                    u.interrupt()
                    t.delivered.add(u)
                }
            }
        } finally {
            t.lock.unlock()
        }
    }

    private companion object {
        val UPDATER: AtomicReferenceFieldUpdater<ProbeRegion, Any> =
            AtomicReferenceFieldUpdater.newUpdater(ProbeRegion::class.java, Any::class.java, "region")
    }
}
