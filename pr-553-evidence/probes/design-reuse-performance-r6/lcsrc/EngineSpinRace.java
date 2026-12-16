import org.dexpace.sdk.benchmarks.*;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import java.io.InterruptedIOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

// EngineRace with a spinning barrier in place of CyclicBarrier: the main thread publishes race i through a volatile
// counter that both workers spin on, and spins until both report done. The spin loops live in this (instrumented)
// test-side class, as a hand-written barrier in a test would.
public class EngineSpinRace {
    static volatile L3Call call;
    static volatile CompletableFuture<Response> stage;
    static volatile int go = -1;
    static final AtomicInteger done = new AtomicInteger();

    public static void main(String[] a) throws Exception {
        int races = Integer.getInteger("races", 100_000);
        int reps = Integer.getInteger("reps", 3);
        Request request = Request.get("https://example.com/x");
        Response prebuilt = Response.builder().request(request).protocol(Protocol.HTTP_1_1).status(Status.OK).build();
        Executor direct = Runnable::run;
        L5Engine engine = new L5Engine(new int[] {7}, new ReqHook[0], (r, c) -> { call = c; return stage; }, true, null);
        Thread completer = new Thread(() -> {
            int seen = -1;
            while (true) { int g; while ((g = go) == seen) { } seen = g; stage.complete(prebuilt); done.incrementAndGet(); }
        });
        Thread canceller = new Thread(() -> {
            int seen = -1;
            while (true) {
                int g; while ((g = go) == seen) { } seen = g;
                L3Call c = call;
                L3Call.FLAGS.getAndUpdate(c, f -> f | 2);
                Object leaf = c.leaf;
                if (leaf instanceof L5Leaf && ((L5Leaf) leaf).compareAndSet(0, 2)) {
                    ((L5Leaf) leaf).error = new InterruptedIOException("cancelled");
                    ((L5Dispatch) c.driver).dispatch((L5Leaf) leaf);
                }
                done.incrementAndGet();
            }
        });
        completer.setDaemon(true); canceller.setDaemon(true);
        completer.start(); canceller.start();
        int n = 0;
        for (int rep = 0; rep < reps; rep++) {
            int cancelled = 0;
            long t0 = System.nanoTime();
            for (int i = 0; i < races; i++, n++) {
                stage = new CompletableFuture<>();
                CompletableFuture<Response> out = engine.sendAsync(request, direct);
                done.set(0);
                go = n;
                while (done.get() < 2) { }
                if (!out.isDone()) throw new AssertionError("race " + i + ": the call did not end");
                if (out.isCompletedExceptionally()) cancelled++;
            }
            System.out.printf("rep=%d races=%d cancelled=%d %.2f s%n", rep, races, cancelled, (System.nanoTime() - t0) / 1e9);
        }
    }
}
