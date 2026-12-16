/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 * SPDX-License-Identifier: MIT
 */
import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.concurrent.locks.ReentrantLock;

/** Bytes a region table pays for a ReentrantLock taken only by tryLock(), against a CAS owner field in the table. */
public class LockAlloc {
    static final com.sun.management.ThreadMXBean MX = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    static final class WithLock { final ReentrantLock lock = new ReentrantLock(); Object a, b; }
    static final class WithCas { volatile Thread owner; Object a, b;
        static final AtomicReferenceFieldUpdater<WithCas, Thread> O = AtomicReferenceFieldUpdater.newUpdater(WithCas.class, Thread.class, "owner"); }
    static Object sink;
    public static void main(String[] x) {
        long tid = Thread.currentThread().getId(); int n = 1_000_000;
        for (int r = 0; r < 3; r++) {
            long b0 = MX.getThreadAllocatedBytes(tid);
            for (int i = 0; i < n; i++) { WithLock t = new WithLock(); while (!t.lock.tryLock()) Thread.yield(); t.lock.unlock(); sink = t; }
            long b1 = MX.getThreadAllocatedBytes(tid);
            for (int i = 0; i < n; i++) { WithCas t = new WithCas(); Thread me = Thread.currentThread(); while (!WithCas.O.compareAndSet(t, null, me)) Thread.yield(); t.owner = null; sink = t; }
            long b2 = MX.getThreadAllocatedBytes(tid);
            System.out.printf("%s table+ReentrantLock %.1f B, table+CAS owner %.1f B%n", System.getProperty("java.version"), (b1 - b0) / (double) n, (b2 - b1) / (double) n);
        }
    }
}
