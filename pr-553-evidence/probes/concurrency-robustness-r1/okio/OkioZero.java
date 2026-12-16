import okio.AsyncTimeout;
import java.util.concurrent.*;
public final class OkioZero {
    public static void main(String[] a) throws Exception {
        for (long n : new long[] {0L, 1L}) {
            CountDownLatch fired = new CountDownLatch(1);
            AsyncTimeout t = new AsyncTimeout() { @Override protected void timedOut() { fired.countDown(); } };
            t.timeout(n, TimeUnit.NANOSECONDS);
            t.enter();
            boolean f = fired.await(500, TimeUnit.MILLISECONDS);
            System.out.println("timeout(" + n + " ns): timedOut fired within 500 ms = " + f + ", exit() = " + t.exit());
        }
        try { new AsyncTimeout().timeout(-1, TimeUnit.NANOSECONDS); System.out.println("timeout(-1) accepted"); }
        catch (IllegalArgumentException e) { System.out.println("timeout(-1 ns): " + e); }
        System.exit(0);
    }
}
