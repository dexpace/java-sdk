import java.util.concurrent.*;
import java.util.concurrent.locks.*;
/** SD-27's handshake in one ordered run: T in a region; a parent's cancel reads T's flag clear and interrupts it
 *  (delivered); then the caller's own interrupt arrives (another thread calls T.interrupt()); T leaves its region. */
public class LateCallerIntr {
  static final ReentrantLock lock = new ReentrantLock();
  static volatile boolean delivered;
  public static void main(String[] a) throws Exception {
    CountDownLatch inside = new CountDownLatch(1), cancelled = new CountDownLatch(1), callerDone = new CountDownLatch(1);
    final boolean[] flagAfter = new boolean[1];
    Thread t = new Thread(() -> {
      inside.countDown();                              // entered the region (an OkHttp-shaped execute ignoring interrupts)
      try { cancelled.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
      // await threw at once (the cancel's interrupt); restore, then wait for the caller's own interrupt uninterruptibly
      while (callerDone.getCount() > 0) Thread.yield();
      while (!lock.tryLock()) Thread.yield();          // exit takes the table's lock by tryLock
      try { if (delivered) Thread.interrupted(); } finally { lock.unlock(); }
      flagAfter[0] = Thread.currentThread().isInterrupted();
    });
    t.start(); inside.await();
    lock.lock(); try { if (!t.isInterrupted()) { t.interrupt(); delivered = true; } } finally { lock.unlock(); }  // parent's cancel
    cancelled.countDown();
    Thread.sleep(50);
    t.interrupt();                                     // the caller's own interrupt, after the cancel's
    callerDone.countDown();
    t.join();
    System.out.println(System.getProperty("java.version") + ": caller interrupted its thread; flag after the region = " + flagAfter[0]);
  }
}
