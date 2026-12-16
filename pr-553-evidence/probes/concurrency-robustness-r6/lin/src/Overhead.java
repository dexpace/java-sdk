import org.jetbrains.lincheck.Lincheck;
/** The fixed cost of each runConcurrentTest call: one scenario run k times in one JVM at a small budget. */
public final class Overhead {
    public static void main(String[] a) {
        String[] names = a[0].split(","); int inv = Integer.parseInt(a[1]);
        long all = System.nanoTime();
        for (String n : names) {
            Runnable body = Rows.scenario(n); long t0 = System.nanoTime(); Cnt.reset();
            try { Lincheck.runConcurrentTest(inv, () -> { Cnt.inc(); body.run(); }); } catch (Throwable t) { System.out.println("FAILED"); }
            System.out.printf("  %-14s ran=%d %.2fs%n", n, Cnt.get(), (System.nanoTime() - t0) / 1e9);
        }
        System.out.printf("total %.1fs%n", (System.nanoTime() - all) / 1e9);
    }
}
