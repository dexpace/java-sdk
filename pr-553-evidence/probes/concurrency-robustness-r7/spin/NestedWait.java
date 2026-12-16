import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * How long does SD-26's nested driver loop while its flag is set? From the cancel's interrupt (under the region table's
 * lock) to the resumption the cancel hands it after its later steps: the cascade to one bound call (its own table's
 * lock, nothing to interrupt), the attempt's onAbort hook (OkHttp's cancel closes the exchange's socket; here a
 * connected java.net.Socket's close), then the leaf's resumption into the driver's mailbox and an unpark.
 * The driver loops "while the mailbox is empty: park (returns at once, the flag being set), then yield" and counts.
 * Usage: java NestedWait <runs> <hookMicros extra busy work, 0 = the socket close alone>
 */
public final class NestedWait {
    static final ThreadMXBean MX = ManagementFactory.getThreadMXBean();
    public static void main(String[] a) throws Exception {
        int runs = Integer.parseInt(a[0]); long extra = Long.parseLong(a[1]) * 1000;
        long[] wall = new long[runs], cpu = new long[runs], it = new long[runs];
        ServerSocket ss = new ServerSocket(); ss.bind(new InetSocketAddress("127.0.0.1", 0));
        for (int r = -200; r < runs; r++) {
            ReentrantLock table = new ReentrantLock(), boundTable = new ReentrantLock();
            AtomicReference<Object> mailbox = new AtomicReference<>();
            Socket exchange = new Socket("127.0.0.1", ss.getLocalPort()); Socket peer = ss.accept();
            long[] res = new long[3]; volatile_parked[0] = false;
            Thread driver = new Thread(() -> {
                volatile_parked[0] = true;
                while (!Thread.currentThread().isInterrupted() && mailbox.get() == null) LockSupport.park(); // parked on its mailbox
                long t0 = System.nanoTime(), c0 = MX.getCurrentThreadCpuTime(), n = 0;
                while (mailbox.get() == null) { n++; LockSupport.park(); Thread.yield(); } // the flag set: park returns at once
                res[0] = System.nanoTime() - t0; res[1] = MX.getCurrentThreadCpuTime() - c0; res[2] = n;
                Thread.interrupted();
            });
            driver.start();
            while (!volatile_parked[0] || driver.getState() != Thread.State.WAITING) Thread.yield();
            // Call.cancel: flags set; under the lock, interrupt the region's thread
            table.lock(); try { if (!driver.isInterrupted()) driver.interrupt(); } finally { table.unlock(); }
            // after the lock: cascade to a bound call (its own cancel: its table's lock, no thread to interrupt)
            boundTable.lock(); boundTable.unlock();
            // the attempt's onAbort hook: the transport's abort closes the exchange's socket
            exchange.close();
            long e0 = System.nanoTime(); while (System.nanoTime() - e0 < extra) { /* a hook doing more work */ }
            // resume the suspended leaf: its resumption into the driver's mailbox
            mailbox.set(new Object()); LockSupport.unpark(driver);
            driver.join(); peer.close();
            if (r >= 0) { wall[r] = res[0]; cpu[r] = res[1]; it[r] = res[2]; }
        }
        System.out.printf("%s hook+%dus runs=%d | driver loop wall us p50 %.1f p99 %.1f max %.1f | cpu us p50 %.1f p99 %.1f max %.1f | iterations p50 %d p99 %d max %d%n",
                System.getProperty("java.version"), extra / 1000, runs, p(wall, 50), p(wall, 99), p(wall, 100), p(cpu, 50), p(cpu, 99), p(cpu, 100),
                (long) pl(it, 50), (long) pl(it, 99), (long) pl(it, 100));
    }
    static final boolean[] volatile_parked = new boolean[1];
    static double p(long[] v, int q) { return pl(v, q) / 1000.0; }
    static double pl(long[] v, int q) { long[] s = v.clone(); Arrays.sort(s); return s[Math.min(s.length - 1, (int) Math.ceil(q / 100.0 * s.length) - 1)]; }
}
