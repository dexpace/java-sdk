/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 * SPDX-License-Identifier: MIT
 */
import java.lang.management.ManagementFactory;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicLong;

public class AqsFlag {
    static final com.sun.management.ThreadMXBean MX =
        (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    public static void main(String[] a) throws Exception {
        int runs = 200;
        for (String mode : new String[]{"lock", "tryLockYield"}) {
            int hiddenWhileWaiting = 0, restoredAfter = 0;
            long allocSum = 0; long spinNanosMax = 0; long yieldsMax = 0;
            for (int i = 0; i < runs; i++) {
                ReentrantLock lock = new ReentrantLock();
                lock.lock();
                AtomicLong alloc = new AtomicLong();
                AtomicLong yields = new AtomicLong();
                final boolean[] after = new boolean[1];
                final volatile_bool started = new volatile_bool();
                Thread t = new Thread(() -> {
                    Thread.currentThread().interrupt();
                    long tid = Thread.currentThread().getId();
                    long b0 = MX.getThreadAllocatedBytes(tid);
                    started.v = true;
                    if (mode.equals("lock")) {
                        lock.lock();
                    } else {
                        long y = 0;
                        while (!lock.tryLock()) { Thread.yield(); y++; }
                        yields.set(y);
                    }
                    long b1 = MX.getThreadAllocatedBytes(tid);
                    alloc.set(b1 - b0);
                    after[0] = Thread.currentThread().isInterrupted();
                    lock.unlock();
                });
                t.start();
                while (!started.v) Thread.yield();
                if (mode.equals("lock")) {
                    while (!lock.hasQueuedThread(t)) Thread.yield();
                    Thread.sleep(1); // let it park
                } else {
                    Thread.sleep(1);
                }
                boolean seen = t.isInterrupted();
                if (!seen) hiddenWhileWaiting++;
                long s = System.nanoTime();
                lock.unlock();
                t.join();
                spinNanosMax = Math.max(spinNanosMax, System.nanoTime() - s);
                if (after[0]) restoredAfter++;
                allocSum += alloc.get();
                yieldsMax = Math.max(yieldsMax, yields.get());
            }
            System.out.printf("%s %s: flag read clear while waiting %d/%d, flag set after acquiring %d/%d, mean bytes allocated by the waiter across the wait %.1f%n",
                System.getProperty("java.version"), mode, hiddenWhileWaiting, runs, restoredAfter, runs, allocSum / (double) runs);
        }
    }
    static final class volatile_bool { volatile boolean v; }
}
