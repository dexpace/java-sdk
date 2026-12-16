import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * JDK 21, virtual threads. A waiter whose interrupt flag is set waits for a hand-off another virtual thread makes (SD-26's
 * nested driver awaiting the cancel's resumption; SD-27's tryLock loop awaiting the table's lock). LockSupport.park()
 * returns at once while the flag is set, so the wait is a loop; with or without Thread.yield() in it.
 * Run with -Djdk.virtualThreadScheduler.parallelism=N -Djdk.virtualThreadScheduler.maxPoolSize=N.
 * Usage: java VtSpin <mailbox|lock> <hot|yield> <waiters> <runs>
 *   mailbox: each waiter (flag set) loops until its canceller (another virtual thread, started after the waiter, which
 *            briefly blocks on a contended ReentrantLock as a hook taking a lock would) writes its mailbox.
 *   lock:    each waiter (flag set) loops on tryLock() while its canceller holds the lock and blocks briefly inside.
 */
public final class VtSpin {
    public static void main(String[] a) throws Exception {
        String what = a[0]; boolean yield = a[1].equals("yield"); int waiters = Integer.parseInt(a[2]); int runs = Integer.parseInt(a[3]);
        long iters = 0, worstMs = 0; int hung = 0;
        for (int r = 0; r < runs; r++) {
            AtomicLong n = new AtomicLong(); CountDownLatch end = new CountDownLatch(2 * waiters); long t0 = System.nanoTime();
            ReentrantLock other = new ReentrantLock(); // held briefly by a platform thread: a hook's lock, contended
            CountDownLatch held = new CountDownLatch(1); // (a first version polled other.isLocked() and could miss the 1 ms hold)
            Thread holder = new Thread(() -> { other.lock(); held.countDown(); try { Thread.sleep(1); } catch (InterruptedException e) { } finally { other.unlock(); } });
            holder.start(); held.await();
            for (int i = 0; i < waiters; i++) {
                AtomicBoolean mailbox = new AtomicBoolean(); ReentrantLock table = new ReentrantLock();
                AtomicBoolean waiting = new AtomicBoolean();
                Thread.ofVirtual().start(() -> {
                    Thread.currentThread().interrupt(); // its region's interrupt, delivered by the cancel
                    waiting.set(true);
                    if (what.equals("mailbox")) { while (!mailbox.get()) { n.incrementAndGet(); LockSupport.park(); if (yield) Thread.yield(); } }
                    else { while (!table.tryLock()) { n.incrementAndGet(); if (yield) Thread.yield(); } table.unlock(); }
                    Thread.interrupted(); end.countDown();
                });
                Thread.ofVirtual().start(() -> { // the canceller: a virtual thread too (a parent call's, or a user's cancel)
                    if (what.equals("lock")) table.lock();
                    try {
                        while (!waiting.get()) Thread.yield();
                        other.lock(); other.unlock(); // its work blocks briefly: the virtual thread unmounts and needs a carrier back
                    } finally { if (what.equals("lock")) table.unlock(); }
                    mailbox.set(true); end.countDown();
                });
            }
            boolean ok = end.await(5, TimeUnit.SECONDS);
            holder.join();
            long ms = (System.nanoTime() - t0) / 1_000_000;
            if (!ok) { hung++; System.out.printf("run %d: not done after 5 s (waiter loop iterations so far %d)%n", r, n.get()); System.exit(1); }
            iters += n.get(); worstMs = Math.max(worstMs, ms);
        }
        System.out.printf("%s %s %s waiters=%d parallelism=%s runs=%d: all done, worst run %d ms, loop iterations per waiter %d%n",
                System.getProperty("java.version"), what, a[1], waiters, System.getProperty("jdk.virtualThreadScheduler.parallelism"), runs, worstMs, iters / ((long) runs * waiters));
    }
}
