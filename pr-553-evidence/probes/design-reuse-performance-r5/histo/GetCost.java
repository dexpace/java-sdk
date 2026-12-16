import java.lang.management.ManagementFactory;
import javax.management.ObjectName;
import java.util.*;
import java.util.concurrent.*;

// What CompletableFuture.get() allocates when it must block (today's JdkHttpTransport.execute -> HttpClient.send ->
// sendAsync(...).get()): class histograms before and after N blocking gets, each completed by a second thread once the
// getter is parked.
public class GetCost {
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
        int n = Integer.parseInt(a[0]);
        final Thread getter = Thread.currentThread();
        final SynchronousQueue<CompletableFuture<String>> q = new SynchronousQueue<>();
        Thread completer = new Thread(() -> {
            try {
                while (true) {
                    CompletableFuture<String> f = q.take();
                    while (getter.getState() != Thread.State.WAITING) Thread.onSpinWait();
                    f.complete("x");
                }
            } catch (InterruptedException e) { }
        });
        completer.setDaemon(true);
        completer.start();
        CompletableFuture<?>[] keep = new CompletableFuture<?>[n];
        for (int i = 0; i < 2000; i++) { CompletableFuture<String> f = new CompletableFuture<>(); q.put(f); f.get(); }
        Map<String, long[]> before = histo();
        for (int i = 0; i < n; i++) { CompletableFuture<String> f = new CompletableFuture<>(); keep[i] = f; q.put(f); f.get(); }
        Map<String, long[]> after = histo();
        for (String k : new String[] { "java.util.concurrent.CompletableFuture$Signaller", "java.util.concurrent.CompletableFuture" }) {
            long[] p = before.getOrDefault(k, new long[2]);
            long[] q2 = after.getOrDefault(k, new long[2]);
            System.out.printf("%s %.2f objects/get %.1f B/get%n", k, (q2[0] - p[0]) / (double) n, (q2[1] - p[1]) / (double) n);
        }
    }
}
