import java.lang.management.ManagementFactory;
import javax.management.ObjectName;
import java.util.*;

// Exact per-call allocation by class: Epsilon GC (nothing collected), class histograms before and after N calls.
public class Histo3 {
    static Map<String, long[]> histo() throws Exception {
        Object out = ManagementFactory.getPlatformMBeanServer().invoke(
            new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
            new Object[] { new String[] { "-all" } }, new String[] { String[].class.getName() });
        Map<String, long[]> m = new HashMap<>();
        for (String line : out.toString().split("\n")) {
            String[] p = line.trim().split("\\s+");
            if (p.length < 4 || !p[0].endsWith(":")) continue;
            m.put(p[3], new long[] { Long.parseLong(p[1]), Long.parseLong(p[2]) });
        }
        return m;
    }
    public static void main(String[] a) throws Exception {
        org.dexpace.sdk.benchmarks.Lean3Benchmark b = new org.dexpace.sdk.benchmarks.Lean3Benchmark();
        int n = Integer.parseInt(a[1]);
        Runnable call;
        switch (a[0]) {
            case "one": call = b::l3OneHookOneAbortHook; break;
            case "two": call = b::l3OneHookTwoAbortHooks; break;
            case "empty": call = b::l3Empty; break;
            default: throw new IllegalArgumentException(a[0]);
        }
        for (int i = 0; i < 20000; i++) call.run();
        Map<String, long[]> before = histo();
        switch (a[0]) {
            case "one": for (int i = 0; i < n; i++) b.l3OneHookOneAbortHook(); break;
            case "two": for (int i = 0; i < n; i++) b.l3OneHookTwoAbortHooks(); break;
            case "empty": for (int i = 0; i < n; i++) b.l3Empty(); break;
        }
        Map<String, long[]> after = histo();
        long total = 0;
        List<String> rows = new ArrayList<>();
        for (Map.Entry<String, long[]> e : after.entrySet()) {
            long[] p = before.getOrDefault(e.getKey(), new long[2]);
            long dc = e.getValue()[0] - p[0], db = e.getValue()[1] - p[1];
            if (dc >= n / 2) { rows.add(String.format("%-80s %6.2f objects/call %7.1f B/call", e.getKey(), dc / (double) n, db / (double) n)); total += db; }
        }
        Collections.sort(rows);
        rows.forEach(System.out::println);
        System.out.printf("total %.1f B/call%n", total / (double) n);
    }
}
