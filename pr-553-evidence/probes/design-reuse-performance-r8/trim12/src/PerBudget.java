/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 * SPDX-License-Identifier: MIT
 */
import org.jetbrains.lincheck.Lincheck;

/** Runs the given scenarios in one JVM, each at its own budget (name:budget,...), timing each and the whole. */
public final class PerBudget {
    public static void main(String[] a) {
        long all = System.nanoTime();
        for (String spec : a[0].split(",")) {
            String n = spec.split(":")[0];
            int inv = Integer.parseInt(spec.split(":")[1]);
            Runnable body = Rows.scenario(n); Cnt.reset(); long t0 = System.nanoTime(); String v;
            try { Lincheck.runConcurrentTest(inv, () -> { Cnt.inc(); body.run(); }); v = "ok"; }
            catch (Throwable t) { v = "FAILED"; }
            System.out.printf("  %-16s budget=%4d ran=%5d %6.2fs %s%n", n, inv, Cnt.get(), (System.nanoTime() - t0) / 1e9, v);
        }
        System.out.printf("all %.1fs (JVM start not included)%n", (System.nanoTime() - all) / 1e9);
    }
}
