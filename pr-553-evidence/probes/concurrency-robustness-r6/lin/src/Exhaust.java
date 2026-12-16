import org.jetbrains.lincheck.Lincheck;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

// How many invocations does Lincheck run before it reports the interleaving tree explored?
public class Exhaust {
    static int count;
    static final class Cell { volatile int v; static final AtomicIntegerFieldUpdater<Cell> U = AtomicIntegerFieldUpdater.newUpdater(Cell.class, "v"); }
    public static void main(String[] a) {
        int inv = Integer.parseInt(a[0]); int threads = Integer.parseInt(a[1]); int ops = Integer.parseInt(a[2]);
        long t0 = System.nanoTime();
        Lincheck.runConcurrentTest(inv, () -> {
            Cnt.inc();
            Cell c = new Cell();
            Thread[] ts = new Thread[threads];
            for (int i = 0; i < threads; i++) { ts[i] = new Thread(() -> { for (int k = 0; k < ops; k++) Cell.U.getAndIncrement(c); }); }
            for (Thread t : ts) t.start();
            for (Thread t : ts) { try { t.join(); } catch (InterruptedException e) { throw new RuntimeException(e); } }
            if (c.v != threads * ops) throw new AssertionError("lost");
        });
        System.out.printf("budget=%d threads=%d ops=%d invocations run=%d %.1f s%n", inv, threads, ops, Cnt.get(), (System.nanoTime() - t0) / 1e9);
    }
}
