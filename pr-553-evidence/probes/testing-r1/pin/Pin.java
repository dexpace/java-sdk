import java.io.*;
import java.util.concurrent.*;
public class Pin {
    static final Object LOCK = new Object();
    static void pinnedSleep() throws Exception { synchronized (LOCK) { Thread.sleep(20); } }
    static void unpinnedSync() { synchronized (LOCK) { Math.sqrt(2); } }
    public static void main(String[] a) throws Exception {
        PrintStream orig = System.out;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buf, true));
        try (ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 3; i++) ex.submit(() -> { pinnedSleep(); return null; }).get();
            ex.submit(() -> { unpinnedSync(); return null; }).get();
        }
        System.setOut(orig);
        String s = buf.toString();
        int n = s.split("reason:MONITOR", -1).length - 1;
        System.out.println("captured bytes=" + s.length() + " monitorMarkers=" + n);
        System.out.println(s.length() > 0 ? s.substring(0, Math.min(400, s.length())) : "(empty)");
    }
}
