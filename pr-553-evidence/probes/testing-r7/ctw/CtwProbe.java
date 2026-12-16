import org.jetbrains.lincheck.Lincheck;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/** Does Lincheck find a check-then-write race on a volatile int written by getAndUpdate / getAndAdd / a plain write? */
public final class CtwProbe {
    static final class W { final java.util.concurrent.atomic.AtomicInteger a = new java.util.concurrent.atomic.AtomicInteger(); volatile int f; static final AtomicIntegerFieldUpdater<W> U = AtomicIntegerFieldUpdater.newUpdater(W.class, "f"); }
    static boolean set(W w, int mine, int other, String how) {
        if (how.equals("atomicGetAndUpdate") ? (w.a.get() & other) != 0 : (w.f & other) != 0) return false;
        switch (how) {
            case "getAndUpdate": W.U.getAndUpdate(w, x -> x | mine); break;
            case "getAndAdd": W.U.getAndAdd(w, mine); break;
            case "plain": w.f = w.f | mine; break;
            case "updateAndGet": W.U.updateAndGet(w, x -> x | mine); break;
            case "accumulateAndGet": W.U.accumulateAndGet(w, mine, (x, y) -> x | y); break;
            case "getAndAccumulate": W.U.getAndAccumulate(w, mine, (x, y) -> x | y); break;
            case "casLoop": for (;;) { int c = w.f; if (W.U.compareAndSet(w, c, c | mine)) break; } break;
            case "atomicGetAndUpdate": w.a.getAndUpdate(x -> x | mine); break;
            default: throw new IllegalArgumentException(how);
        }
        return true;
    }
    public static void main(String[] a) {
        String how = a[0]; Cnt.reset(); long t0 = System.nanoTime(); String v;
        try {
            Lincheck.runConcurrentTest(Integer.parseInt(a[1]), () -> {
                Cnt.inc();
                W w = new W(); boolean[] r = new boolean[2];
                Thread x = new Thread(() -> r[0] = set(w, 1, 2, how)); Thread y = new Thread(() -> r[1] = set(w, 2, 1, how));
                x.start(); y.start();
                try { x.join(); y.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                if (r[0] && r[1]) throw new AssertionError("both acted");
            });
            v = "no failure";
        } catch (Throwable t) { v = "FAILED " + t.getClass().getSimpleName(); }
        System.out.printf("%s ran=%d %.1fs %s%n", how, Cnt.get(), (System.nanoTime() - t0) / 1e9, v);
    }
}
