import org.jetbrains.lincheck.Lincheck;
import java.util.concurrent.atomic.AtomicInteger;

// Times Lincheck.runConcurrentTest over a trivial two-thread block (two increments of one AtomicInteger), repeated in
// one JVM, to separate the per-call cost from the scenario's.
public class Trivial {
    public static void main(String[] a) throws Exception {
        int inv = Integer.getInteger("inv", 1);
        int reps = Integer.getInteger("reps", 4);
        for (int rep = 0; rep < reps; rep++) {
            long t0 = System.nanoTime();
            Lincheck.runConcurrentTest(inv, () -> {
                AtomicInteger n = new AtomicInteger();
                Thread t = new Thread(n::incrementAndGet);
                t.start();
                n.incrementAndGet();
                try { t.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                if (n.get() != 2) throw new AssertionError();
            });
            System.out.printf("rep=%d inv=%d %.2f s%n", rep, inv, (System.nanoTime() - t0) / 1e9);
        }
    }
}
