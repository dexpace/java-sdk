import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;

// Probes for how SD-25..SD-27's protocols compose. Each section models the design's text and prints counts.
public class Compose {
    // ---- Region table, as SD-27 words it: snapshot + interrupt under the lock; delivered = found clear and set.
    static final class Table {
        final ReentrantLock lock = new ReentrantLock();
        final Set<Thread> inside = new HashSet<>();
        final Set<Thread> delivered = new HashSet<>();
        boolean cancelled;
    }
    static void enter(Table t) { t.lock.lock(); try { t.inside.add(Thread.currentThread()); } finally { t.lock.unlock(); } }
    static void exit(Table t) {
        t.lock.lock();
        try { Thread me = Thread.currentThread(); t.inside.remove(me); if (t.delivered.remove(me)) Thread.interrupted(); }
        finally { t.lock.unlock(); }
    }
    // skipSelf: the rule this round proposes (a cancel never interrupts the thread running it)
    static void interruptRegions(Table t, boolean skipSelf) {
        t.lock.lock();
        try {
            t.cancelled = true;
            for (Thread th : t.inside) {
                if (skipSelf && th == Thread.currentThread()) continue;
                if (!th.isInterrupted()) { th.interrupt(); t.delivered.add(th); }
            }
        } finally { t.lock.unlock(); }
    }

    // (1) A third-party transport's onAbort hook that interrupts the thread blocked in its execute.
    static String hookInterrupts(boolean hooksFirst) throws Exception {
        Table t = new Table();
        CountDownLatch inRegion = new CountDownLatch(1), cancelDone = new CountDownLatch(1), exited = new CountDownLatch(1);
        AtomicBoolean flagAfterExit = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            enter(t);
            inRegion.countDown();
            // an uninterruptible native wait (OkHttp's socket read): it ends when the native abort fires
            while (cancelDone.getCount() > 0) Thread.onSpinWait();
            // a transport restores the flag and throws InterruptedIOException; the region then exits
            exit(t);
            exited.countDown();
            // the pooled thread's next task starts here
            try { Thread.sleep(50); } catch (InterruptedException e) { flagAfterExit.set(true); }
            if (Thread.currentThread().isInterrupted()) flagAfterExit.set(true);
        });
        worker.start();
        inRegion.await();
        Runnable hook = worker::interrupt; // call.onAbort { worker.interrupt() }
        if (hooksFirst) { hook.run(); interruptRegions(t, false); cancelDone.countDown(); }
        else { interruptRegions(t, false); cancelDone.countDown(); exited.await(); hook.run(); }
        worker.join();
        return (hooksFirst ? "hooks then interrupt" : "interrupt then hooks (hook after the exit)")
            + ": next task saw an interrupt = " + flagAfterExit.get();
    }

    // (2) A cancel run by a thread inside the call's region (a nested driver's timed park expiring at the call
    //     deadline inside an interceptor's region): does the unwind that follows on that thread see an interrupt?
    static String selfCancel(boolean skipSelf) {
        Table t = new Table();
        enter(t);                       // the interceptor's region
        interruptRegions(t, skipSelf);  // the deadline path, on this thread
        boolean unwindSeesInterrupt;
        try { Thread.sleep(1); unwindSeesInterrupt = false; }   // a failure hook or the interceptor blocking briefly
        catch (InterruptedException e) { unwindSeesInterrupt = true; }
        exit(t);
        boolean after = Thread.interrupted();
        return (skipSelf ? "skip the running thread" : "interrupt every thread inside")
            + ": unwind interrupted = " + unwindSeesInterrupt + ", flag after region = " + after;
    }

    // (3) The JDK transport's execute awaits the sendAsync future with an interruptible get(); the cancel both
    //     interrupts that thread and (JDK 16+ onAbort) cancels the future. What does get() throw, in either order?
    static String getVersusCancel(boolean interruptFirst, int rounds) throws Exception {
        int ie = 0, ce = 0, other = 0, flagSetOnCe = 0;
        for (int i = 0; i < rounds; i++) {
            CompletableFuture<Object> f = new CompletableFuture<>();
            CountDownLatch waiting = new CountDownLatch(1);
            AtomicReference<Throwable> got = new AtomicReference<>();
            AtomicBoolean flag = new AtomicBoolean();
            Thread t = new Thread(() -> {
                waiting.countDown();
                try { f.get(); } catch (Throwable x) { got.set(x); flag.set(Thread.currentThread().isInterrupted()); }
            });
            t.start();
            waiting.await();
            while (t.getState() != Thread.State.WAITING) Thread.onSpinWait();
            if (interruptFirst) { t.interrupt(); f.cancel(true); } else { f.cancel(true); t.interrupt(); }
            t.join();
            Throwable x = got.get();
            if (x instanceof InterruptedException) ie++;
            else if (x instanceof CancellationException) { ce++; if (flag.get()) flagSetOnCe++; }
            else other++;
        }
        return (interruptFirst ? "interrupt, then cancel" : "cancel, then interrupt") + ": InterruptedException " + ie
            + ", CancellationException " + ce + " (flag set on " + flagSetOnCe + "), other " + other + " of " + rounds;
    }

    public static void main(String[] a) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        System.out.println("(1) " + hookInterrupts(true));
        System.out.println("(1) " + hookInterrupts(false));
        System.out.println("(2) " + selfCancel(false));
        Thread.interrupted();
        System.out.println("(2) " + selfCancel(true));
        System.out.println("(3) " + getVersusCancel(true, 2000));
        System.out.println("(3) " + getVersusCancel(false, 2000));
        // (4) a shut-down scheduler rejects the leaf's deadline timer the same way it rejects a backoff task
        ScheduledThreadPoolExecutor s = new ScheduledThreadPoolExecutor(1);
        s.shutdown();
        try { s.schedule(() -> {}, 1, TimeUnit.SECONDS); System.out.println("(4) scheduled"); }
        catch (RejectedExecutionException e) { System.out.println("(4) schedule after shutdown: " + e.getClass().getSimpleName()); }
    }
}
