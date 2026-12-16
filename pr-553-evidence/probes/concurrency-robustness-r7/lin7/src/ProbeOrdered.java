import proto.CallState;
import proto.CallState.Fork;
import java.util.concurrent.CountDownLatch;

/** Ordered real-thread runs of the two new races, 100 each: crossCall (needs -Dplant.ENTRY_LOCK to fail) and boundKind (-Dplant.OWN_FLAGS_ONLY). */
public final class ProbeOrdered {
    public static void main(String[] a) throws Exception {
        int n = 100, bad = 0;
        for (int i = 0; i < n; i++) bad += a[0].equals("crossCall") ? crossCall() : boundKind();
        System.out.println(System.getProperty("java.version") + " " + a[0] + " ENTRY_LOCK=" + CallState.ENTRY_LOCK + " OWN_FLAGS_ONLY=" + CallState.OWN_FLAGS_ONLY
                + ": failed in " + bad + "/" + n);
    }

    /** T inside P's region, its own flag set, waits for X's lock while H holds it; P's cancel reads T's flag meanwhile. */
    static int crossCall() throws Exception {
        CallState p = new CallState(Runnable::run), x = new CallState(Runnable::run);
        x.register(new Fork(null));
        CountDownLatch inP = new CountDownLatch(1), go = new CountDownLatch(1), hHolds = new CountDownLatch(1), hRelease = new CountDownLatch(1);
        boolean[] kept = new boolean[1];
        Thread h = new Thread(() -> { CallState.Table t = x.tableOrNull(); t.lock.lock(); hHolds.countDown(); try { hRelease.await(); } catch (InterruptedException e) { } t.lock.unlock(); });
        h.start(); hHolds.await();
        Thread t = new Thread(() -> {
            try { p.enter(); } catch (java.io.InterruptedIOException e) { throw new RuntimeException(e); }
            inP.countDown();
            try { go.await(); } catch (InterruptedException e) { throw new RuntimeException(e); }
            Thread.currentThread().interrupt();
            try { x.enter(); x.exit(); } catch (java.io.InterruptedIOException refused) { }
            p.exit();
            kept[0] = Thread.interrupted();
        });
        t.start(); inP.await();
        CallState.underLockBeforeReads = () -> {
            go.countDown();
            long end = System.nanoTime() + 200_000_000L; // until T waits for X's lock: queued (lock()) or spinning (tryLock loop)
            while (System.nanoTime() < end && !x.tableOrNull().lock.hasQueuedThread(t)) Thread.yield();
            try { Thread.sleep(2); } catch (InterruptedException e) { }
        };
        p.cancel(CallState.CANCELLED);
        CallState.underLockBeforeReads = null;
        hRelease.countDown(); h.join(); t.join();
        return kept[0] ? 0 : 1;
    }

    /** T inside O's region runs S, bound to O; O's call-deadline cancel interrupts T, then T's SD-33 check runs before O's cascade. */
    static int boundKind() throws Exception {
        CallState o = new CallState(Runnable::run), s = new CallState(Runnable::run);
        o.registerBound(s);
        CountDownLatch inO = new CountDownLatch(1), interrupted = new CountDownLatch(1), checked = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            try { o.enter(); s.enter(); } catch (java.io.InterruptedIOException e) { throw new RuntimeException(e); }
            inO.countDown();
            try { interrupted.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } // O's interrupt arrives
            Thread.currentThread().interrupt(); // await consumed it as it threw; restored, as SD-29 does
            s.regionEndCheck(); checked.countDown();
            s.exit(); o.exit(); Thread.interrupted();
        });
        t.start(); inO.await();
        CallState.afterLockBeforeCascade = () -> { interrupted.countDown(); try { checked.await(); } catch (InterruptedException e) { } };
        o.cancel(CallState.DEADLINE);
        CallState.afterLockBeforeCascade = null;
        t.join();
        return s.abortBits() == CallState.DEADLINE ? 0 : 1;
    }
}
