import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Probes behind SD-104's watchdog: a transport-owned ScheduledThreadPoolExecutor that arms a task per blocking read.
 * E1: a default STPE never closed keeps its thread after its last task (a transport never closed keeps a thread).
 * E2: with allowCoreThreadTimeOut(true) and a 1 s keep-alive, a task due in 3 s still fires, the thread then ends
 *     within the keep-alive, and a later task starts a new thread.
 * E3: schedule() after shutdown() throws RejectedExecutionException (an unchecked exception out of a read).
 * E4: a reused Runnable whose cancel loses (it already started) and that checks only an "armed" flag closes the
 *     stream under the NEXT read; one that claims the current arm's deadline by CAS does not.
 */
public final class Watchdog {
    static final ThreadFactory DAEMON = r -> { Thread t = new Thread(r, "watchdog"); t.setDaemon(true); return t; };

    static int watchdogThreads() {
        int n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals("watchdog") && t.isAlive()) n++;
        return n;
    }

    public static void main(String[] a) throws Exception {
        System.out.println("java.version=" + System.getProperty("java.version"));

        // E1
        ScheduledThreadPoolExecutor e1 = new ScheduledThreadPoolExecutor(1, DAEMON);
        e1.setRemoveOnCancelPolicy(true);
        e1.schedule(() -> { }, 10, TimeUnit.MILLISECONDS).get();
        Thread.sleep(3000);
        System.out.println("E1 default policy, never shut down: watchdog threads alive 3 s after the last task = "
            + watchdogThreads());
        e1.shutdownNow();
        Thread.sleep(200);

        // E2
        ScheduledThreadPoolExecutor e2 = new ScheduledThreadPoolExecutor(1, DAEMON);
        e2.setRemoveOnCancelPolicy(true);
        e2.setKeepAliveTime(1, TimeUnit.SECONDS);
        e2.allowCoreThreadTimeOut(true);
        long t0 = System.nanoTime();
        ScheduledFuture<Long> f = e2.schedule(() -> (System.nanoTime() - t0) / 1_000_000, 3, TimeUnit.SECONDS);
        System.out.println("E2 idle-exit: a task due at 3 s with a 1 s keep-alive fired at " + f.get() + " ms");
        Thread.sleep(1500);
        System.out.println("E2 idle-exit: watchdog threads alive 1.5 s after it = " + watchdogThreads());
        long t1 = System.nanoTime();
        ScheduledFuture<Long> g = e2.schedule(() -> (System.nanoTime() - t1) / 1_000_000, 100, TimeUnit.MILLISECONDS);
        System.out.println("E2 idle-exit: a later task (due 100 ms) fired at " + g.get() + " ms; threads now "
            + watchdogThreads());
        // a cancelled task does not keep the thread
        ScheduledFuture<?> c = e2.schedule(() -> { }, 30, TimeUnit.SECONDS);
        c.cancel(false);
        Thread.sleep(1500);
        System.out.println("E2 idle-exit: threads 1.5 s after cancelling a 30 s task = " + watchdogThreads()
            + ", queue " + e2.getQueue().size());

        // E3
        ScheduledThreadPoolExecutor e3 = new ScheduledThreadPoolExecutor(1, DAEMON);
        e3.shutdown();
        try {
            e3.schedule(() -> { }, 1, TimeUnit.SECONDS);
            System.out.println("E3 schedule after shutdown: accepted");
        } catch (RejectedExecutionException ex) {
            System.out.println("E3 schedule after shutdown: " + ex.getClass().getSimpleName()
                + " (unchecked: escapes InputStream.read as no IOException)");
        }

        // E4
        System.out.println("E4 armed flag only:      stream closed under the next read = " + e4(false));
        System.out.println("E4 deadline claimed:     stream closed under the next read = " + e4(true));
        e2.shutdownNow();
    }

    /** Forced interleaving: the task for read N starts at its deadline and stalls before its check while read N
     *  returns (its cancel loses) and read N+1 arms; the task then resumes. */
    static boolean e4(boolean claimDeadline) throws Exception {
        ScheduledThreadPoolExecutor ses = new ScheduledThreadPoolExecutor(1, DAEMON);
        ses.setRemoveOnCancelPolicy(true);
        final long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(200);
        final AtomicBoolean armed = new AtomicBoolean();
        final AtomicLong armedDeadline = new AtomicLong(); // 0 = not armed
        final AtomicBoolean closed = new AtomicBoolean();
        final CountDownLatch taskStarted = new CountDownLatch(1);
        final CountDownLatch releaseTask = new CountDownLatch(1);
        final CountDownLatch taskDone = new CountDownLatch(1);
        final AtomicBoolean first = new AtomicBoolean(true);
        Runnable task = () -> { // one Runnable reused by every arm of the stream
            if (first.compareAndSet(true, false)) {
                taskStarted.countDown();
                try { releaseTask.await(); } catch (InterruptedException e) { return; }
            }
            if (claimDeadline) {
                long d = armedDeadline.get();
                if (d != 0 && System.nanoTime() - d >= 0 && armedDeadline.compareAndSet(d, -1)) closed.set(true);
            } else if (armed.get()) {
                closed.set(true);
            }
            taskDone.countDown();
        };
        // read N: arm, the read "blocks" until the task has started, then returns data
        long d1 = System.nanoTime() + timeoutNanos;
        armed.set(true); armedDeadline.set(d1);
        ScheduledFuture<?> f1 = ses.schedule(task, timeoutNanos, TimeUnit.NANOSECONDS);
        taskStarted.await();
        armed.set(false);
        boolean readNLost = !armedDeadline.compareAndSet(d1, 0);
        boolean cancelled = f1.cancel(false); // false: the task is already running
        // read N+1 arms with a fresh deadline 200 ms out and blocks
        long d2 = System.nanoTime() + timeoutNanos;
        armed.set(true); armedDeadline.set(d2);
        ScheduledFuture<?> f2 = ses.schedule(task, timeoutNanos, TimeUnit.NANOSECONDS);
        releaseTask.countDown();
        taskDone.await();
        boolean closedEarly = closed.get() && System.nanoTime() - d2 < 0;
        f2.cancel(false);
        ses.shutdownNow();
        System.out.println("  read N's cancel() of its task returned " + cancelled + " although the task was already running;"
            + " read N's own claim lost: " + readNLost);
        return closedEarly;
    }
}
