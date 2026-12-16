import org.jetbrains.lincheck.Lincheck;

/** Runs every scenario, clean or under one plant, in one JVM at one budget, as a test task would; times each. */
public final class Suite {
    public static void main(String[] a) {
        int inv = Integer.parseInt(a[0]);
        String[] names = a.length > 1 ? a[1].split(",") : new String[] {"flags", "regionExit", "priorFlag", "selfInterrupt",
                "hookRegister", "hooksUnderLock", "leafNoStage", "leafLate", "timer", "dropOnFailure", "forkCancel", "forkOwner", "rejectSchedule", "crossCall", "boundKind"};
        long all = System.nanoTime();
        for (String n : names) {
            Runnable body = Rows.scenario(n); Cnt.reset(); long t0 = System.nanoTime(); String v;
            try { Lincheck.runConcurrentTest(inv, () -> { Cnt.inc(); body.run(); }); v = "ok"; }
            catch (Throwable t) { v = "FAILED"; }
            System.out.printf("  %-16s ran=%5d %6.2fs %s%n", n, Cnt.get(), (System.nanoTime() - t0) / 1e9, v);
        }
        System.out.printf("budget %d: %d scenarios %.1fs in all (JVM start not included)%n", inv, names.length, (System.nanoTime() - all) / 1e9);
    }
}
