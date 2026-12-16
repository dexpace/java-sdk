import java.lang.management.ManagementFactory;
import javax.management.ObjectName;
import java.util.*;

// Exact per-call allocation by class: Epsilon GC (nothing is collected), a class histogram of every object
// before and after N calls, the difference divided by N.
public class Histo {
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
        org.dexpace.sdk.benchmarks.Lean2Benchmark b = new org.dexpace.sdk.benchmarks.Lean2Benchmark();
        java.lang.reflect.Method meth = b.getClass().getMethod(a[0]);
        int n = Integer.parseInt(a[1]);
        for (int i = 0; i < 20000; i++) meth.invoke(b);
        Map<String, long[]> before = histo();
        org.dexpace.sdk.benchmarks.Lean2Benchmark bb = b;
        Runnable r = () -> { try { meth.invoke(bb); } catch (Exception e) { throw new RuntimeException(e); } };
        // direct calls avoid reflection allocations
        switch (a[0]) {
            case "l2FieldOneHook": for (int i = 0; i < n; i++) b.l2FieldOneHook(); break;
            case "l2ListOneHook": for (int i = 0; i < n; i++) b.l2ListOneHook(); break;
            case "l2WrapOneHook": for (int i = 0; i < n; i++) b.l2WrapOneHook(); break;
            case "l2FieldRedirectRetry": for (int i = 0; i < n; i++) b.l2FieldRedirectRetry(); break;
            default: throw new IllegalArgumentException(a[0]);
        }
        Map<String, long[]> after = histo();
        long total = 0;
        List<String> rows = new ArrayList<>();
        for (Map.Entry<String, long[]> e : after.entrySet()) {
            long[] p = before.getOrDefault(e.getKey(), new long[2]);
            long dc = e.getValue()[0] - p[0], db = e.getValue()[1] - p[1];
            if (dc >= n / 2) { rows.add(String.format("%-90s %6.2f objects/call %7.1f B/call", e.getKey(), dc / (double) n, db / (double) n)); total += db; }
        }
        Collections.sort(rows);
        rows.forEach(System.out::println);
        System.out.printf("total %.1f B/call%n", total / (double) n);
    }
}
