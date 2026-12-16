import java.time.Duration;
import java.util.concurrent.*;
public final class Misc {
    public static void main(String[] a) throws Exception {
        // 1. A future completed exceptionally with a CancellationException nobody asked for reads as cancelled.
        CompletableFuture<String> f = new CompletableFuture<>();
        f.completeExceptionally(new CancellationException("a shared token fetch was cancelled by someone else"));
        System.out.println("completeExceptionally(CancellationException): isCancelled() = " + f.isCancelled());
        CompletableFuture<String> g = new CompletableFuture<>();
        g.completeExceptionally(new java.io.IOException("wrapped", new CancellationException()));
        System.out.println("completeExceptionally(IOException(cause=CancellationException)): isCancelled() = " + g.isCancelled());
        // 2. Duration overflow in a sleep with no deadline.
        try { Duration.ofSeconds(Long.MAX_VALUE).toMillis(); System.out.println("toMillis ok"); }
        catch (ArithmeticException e) { System.out.println("Duration.ofSeconds(Long.MAX_VALUE).toMillis(): " + e); }
        try { Duration.ofDays(365L * 300).toNanos(); System.out.println("300 years toNanos ok"); }
        catch (ArithmeticException e) { System.out.println("Duration.ofDays(365 * 300).toNanos(): " + e); }
        // 3. A cancelled timer stays queued (and keeps its task reachable) until its delay elapses.
        ScheduledThreadPoolExecutor s = new ScheduledThreadPoolExecutor(1);
        for (int i = 0; i < 10_000; i++) s.schedule(() -> { }, 30, TimeUnit.SECONDS).cancel(false);
        System.out.println("default policy: 10,000 cancelled 30 s timers, queue size = " + s.getQueue().size());
        s.setRemoveOnCancelPolicy(true);
        for (int i = 0; i < 10_000; i++) s.schedule(() -> { }, 30, TimeUnit.SECONDS).cancel(false);
        System.out.println("removeOnCancel=true: 10,000 more cancelled, queue size = " + s.getQueue().size());
        s.shutdownNow();
        // 4. Thread.sleep with a negative remaining.
        try { Thread.sleep(Duration.ofMillis(-1).toMillis()); } catch (IllegalArgumentException e) { System.out.println("Thread.sleep(-1): " + e); }
        System.exit(0);
    }
}
