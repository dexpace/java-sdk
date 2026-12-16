import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * How long can a thread spin in SD-27's yielding tryLock loop? It waits as long as another thread holds the region
 * table's lock; the longest hold is the cancel's: copy the call's thread and registration lists, then read each listed
 * thread's flag and interrupt it. Targets block in an NIO SocketChannel.read (an interrupt closes the channel on the
 * interrupting thread) or in LockSupport.park. Per run: the cancel's hold (ns), and a waiter that starts spinning once
 * the cancel holds the lock: its tryLock attempts, its CPU time, its wall wait; beside it the same waiter in lock().
 * Usage: java Hold <nio|park> <k targets> <runs> <spin|lock>
 */
public final class Hold {
    static final ThreadMXBean MX = ManagementFactory.getThreadMXBean();

    public static void main(String[] a) throws Exception {
        String kind = a[0]; int k = Integer.parseInt(a[1]); int runs = Integer.parseInt(a[2]); boolean spin = a[3].equals("spin");
        long[] hold = new long[runs], wait = new long[runs], cpu = new long[runs], tries = new long[runs];
        ServerSocketChannel server = ServerSocketChannel.open(); server.bind(new InetSocketAddress("127.0.0.1", 0));
        for (int r = -200; r < runs; r++) { // 200 warm-up runs
            ReentrantLock lock = new ReentrantLock();
            ArrayList<Thread> inside = new ArrayList<>(); ArrayList<Object> regs = new ArrayList<>();
            ArrayList<SocketChannel> peers = new ArrayList<>();
            CountDownLatch blocked = new CountDownLatch(k);
            for (int i = 0; i < k; i++) {
                final SocketChannel ch;
                if (kind.equals("nio")) { ch = SocketChannel.open(server.socket().getLocalSocketAddress()); peers.add(server.accept()); } else ch = null;
                Thread t = new Thread(() -> {
                    blocked.countDown();
                    if (ch != null) { try { ch.read(ByteBuffer.allocate(1)); } catch (Exception e) { /* ClosedByInterruptException */ } }
                    else { while (!Thread.currentThread().isInterrupted()) LockSupport.park(); }
                });
                t.start(); inside.add(t); regs.add(new Object());
            }
            blocked.await();
            for (Thread t : inside) while (t.getState() == Thread.State.RUNNABLE && kind.equals("park")) Thread.yield();
            Thread.sleep(2); // let each target settle in its read or park
            final long[] w = new long[3]; final boolean[] go = new boolean[1]; final java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean(); final CountDownLatch done = new CountDownLatch(1);
            lock.lock(); // the cancel takes the lock ...
            Thread waiter = new Thread(() -> {
                long c0 = MX.getCurrentThreadCpuTime(), t0 = System.nanoTime(), n = 0;
                started.set(true);
                if (spin) { while (!lock.tryLock()) { n++; Thread.yield(); } } else lock.lock();
                w[0] = System.nanoTime() - t0; w[1] = MX.getCurrentThreadCpuTime() - c0; w[2] = n;
                lock.unlock(); done.countDown();
            });
            waiter.start(); while (!started.get()) { /* busy: no park latency */ }
            if (!spin) while (!lock.hasQueuedThread(waiter)) Thread.yield();
            long h0 = System.nanoTime(); // ... and holds it for its work: copy the lists, read each flag, interrupt
            Thread[] snap = inside.toArray(new Thread[0]); Object[] rs = regs.toArray();
            for (Thread u : snap) if (!u.isInterrupted()) u.interrupt();
            long h1 = System.nanoTime();
            lock.unlock();
            done.await();
            for (Thread t : inside) t.join();
            for (SocketChannel p : peers) p.close();
            if (r >= 0) { hold[r] = h1 - h0; wait[r] = w[0]; cpu[r] = w[1]; tries[r] = w[2]; }
            if (rs.length != k) throw new AssertionError();
        }
        System.out.printf("%s %s k=%d waiter=%s runs=%d | hold us p50 %.1f p99 %.1f max %.1f | waiter wall us p50 %.1f p99 %.1f max %.1f | waiter cpu us p50 %.1f p99 %.1f max %.1f | tryLock attempts p50 %d p99 %d max %d%n",
                System.getProperty("java.version"), kind, k, a[3], runs,
                p(hold, 50), p(hold, 99), p(hold, 100), p(wait, 50), p(wait, 99), p(wait, 100), p(cpu, 50), p(cpu, 99), p(cpu, 100),
                (long) pl(tries, 50), (long) pl(tries, 99), (long) pl(tries, 100));
    }
    static double p(long[] v, int q) { return pl(v, q) / 1000.0; }
    static double pl(long[] v, int q) { long[] s = v.clone(); Arrays.sort(s); return s[Math.min(s.length - 1, (int) Math.ceil(q / 100.0 * s.length) - 1)]; }
}
