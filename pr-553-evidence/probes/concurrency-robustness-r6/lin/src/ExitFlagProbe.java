import proto.CallState;

/**
 * Real threads, ordered: a worker with its own interrupt set leaves its region while a cancel holds the table's lock;
 * the cancel reads the worker's flag only once the worker waits for that lock. Does the worker keep its interrupt?
 */
public final class ExitFlagProbe {
    public static void main(String[] a) throws Exception {
        int lost = 0, n = 100;
        for (int i = 0; i < n; i++) {
            CallState c = new CallState(Runnable::run);
            java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1), go = new java.util.concurrent.CountDownLatch(1);
            boolean[] kept = new boolean[1];
            Thread w = new Thread(() -> {
                try { c.enter(); } catch (java.io.InterruptedIOException e) { throw new RuntimeException(e); }
                inside.countDown();
                try { go.await(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                Thread.currentThread().interrupt(); // its own interrupt, before the cancel reads its flag
                c.exit();
                kept[0] = Thread.interrupted();
            });
            w.start(); inside.await();
            CallState.underLockBeforeReads = () -> {
                go.countDown();
                long end = System.nanoTime() + 200_000_000L; // wait (bounded) for the worker to queue on the lock or spin for it
                while (System.nanoTime() < end && !(c.tableOrNull().lock.hasQueuedThread(w) || w.getState() == Thread.State.RUNNABLE && false)) Thread.yield();
                try { Thread.sleep(2); } catch (InterruptedException e) { throw new RuntimeException(e); }
            };
            c.cancel(CallState.CANCELLED);
            CallState.underLockBeforeReads = null;
            w.join();
            if (!kept[0]) lost++;
        }
        System.out.println(System.getProperty("java.version") + " plant LOCK_IN_REGION=" + CallState.LOCK_IN_REGION + ": the worker's own interrupt lost in " + lost + "/" + n);
    }
}
