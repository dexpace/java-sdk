import org.jetbrains.lincheck.Lincheck;
import java.util.concurrent.atomic.AtomicInteger;

public class Probe {
    static int plain;
    public static void main(String[] args) {
        String which = args[0];
        try {
            if (which.equals("racy")) {
                Lincheck.runConcurrentTest(2000, () -> {
                    plain = 0;
                    Thread a = new Thread(() -> { int v = plain; plain = v + 1; });
                    Thread b = new Thread(() -> { int v = plain; plain = v + 1; });
                    a.start(); b.start();
                    try { a.join(); b.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                    if (plain != 2) throw new AssertionError("lost update: " + plain);
                });
            } else if (which.equals("interrupt")) {
                // a thread checks its flag, then "leaves"; another interrupts it: assert the flag after join is as either order allows
                Lincheck.runConcurrentTest(2000, () -> {
                    AtomicInteger seen = new AtomicInteger();
                    Thread a = new Thread(() -> { if (Thread.currentThread().isInterrupted()) seen.set(1); });
                    a.start();
                    Thread b = new Thread(a::interrupt);
                    b.start();
                    try { a.join(); b.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                    if (seen.get() == 1) throw new AssertionError("the interrupt reached the thread before its check");
                });
            }
            System.out.println(which + ": no failure found");
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            System.out.println(which + ": " + t.getClass().getName() + ": " + m.substring(0, Math.min(600, m.length())));
        }
    }
}
