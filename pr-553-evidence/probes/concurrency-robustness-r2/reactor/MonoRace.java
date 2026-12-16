import java.io.Closeable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.reactivestreams.Subscription;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Mono;

/**
 * A future completing with a Closeable value (a delivered Response: cancel after delivery closes nothing, ASYNC-20)
 * races the subscriber's cancel. Counts values neither delivered to the subscriber nor closed.
 * Variant 1: Mono.fromFuture(supplier) as the adapter is at a204323. Variant 2: the same plus
 * doOnDiscard(Closeable.class, Closeable::close).
 */
public final class MonoRace {
    static final class Value implements Closeable {
        final AtomicInteger closes = new AtomicInteger();
        public void close() { closes.incrementAndGet(); }
    }

    static void spin(int max) {
        int n = ThreadLocalRandom.current().nextInt(max);
        long x = 0;
        for (int i = 0; i < n; i++) x += i;
        if (x == -1) System.out.println();
    }

    public static void main(String[] a) throws Exception {
        int rounds = 100_000;
        for (int variant = 1; variant <= 2; variant++) {
            int leaked = 0, delivered = 0, closed = 0;
            CyclicBarrier barrier = new CyclicBarrier(2);
            for (int r = 0; r < rounds; r++) {
                CompletableFuture<Value> f = new CompletableFuture<>();
                Value v = new Value();
                AtomicReference<Value> got = new AtomicReference<>();
                Mono<Value> m = Mono.fromFuture(() -> f);
                if (variant == 2) m = m.doOnDiscard(Closeable.class, c -> { try { c.close(); } catch (Exception e) { } });
                AtomicReference<Subscription> sub = new AtomicReference<>();
                m.subscribe(new BaseSubscriber<Value>() {
                    @Override protected void hookOnSubscribe(Subscription s) { sub.set(s); s.request(1); }
                    @Override protected void hookOnNext(Value value) { got.set(value); }
                });
                Thread t = new Thread(() -> {
                    try { barrier.await(); } catch (Exception e) { throw new RuntimeException(e); }
                    spin(200);
                    if (!f.complete(v)) v.close(); // the engine's delivery; one that loses closes (ASYNC-5)
                });
                t.start();
                barrier.await();
                spin(200);
                sub.get().cancel(); // dispose
                t.join();
                if (got.get() != null) delivered++;
                else if (v.closes.get() > 0) closed++;
                else leaked++;
            }
            System.out.println("java.version=" + System.getProperty("java.version") + " variant " + variant
                + (variant == 1 ? " fromFuture" : " fromFuture+doOnDiscard") + ": delivered=" + delivered
                + " closed=" + closed + " neither (leaked)=" + leaked);
        }
    }
}
