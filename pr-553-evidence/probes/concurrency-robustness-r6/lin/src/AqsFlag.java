import java.util.concurrent.locks.ReentrantLock;

/** Does a thread waiting in ReentrantLock.lock() with its interrupt flag set read as not interrupted to another thread? */
public final class AqsFlag {
    public static void main(String[] a) throws Exception {
        int clearSeen = 0, restored = 0, n = 200;
        for (int i = 0; i < n; i++) {
            ReentrantLock lock = new ReentrantLock();
            lock.lock();
            boolean[] after = new boolean[1];
            Thread w = new Thread(() -> { Thread.currentThread().interrupt(); lock.lock(); after[0] = Thread.currentThread().isInterrupted(); lock.unlock(); });
            w.start();
            while (!(w.getState() == Thread.State.WAITING && lock.hasQueuedThread(w))) Thread.yield();
            Thread.sleep(1); // let it settle in its park
            boolean seen = w.isInterrupted();
            if (!seen) clearSeen++;
            lock.unlock(); w.join();
            if (after[0]) restored++;
        }
        System.out.println(System.getProperty("java.version") + ": flag read clear while waiting for the lock in " + clearSeen + "/" + n + "; restored once acquired in " + restored + "/" + n);
    }
}
