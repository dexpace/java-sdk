import org.dexpace.sdk.benchmarks.*;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import java.io.InterruptedIOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executor;

// The shape of section 6.2's "cancel racing the engine's delivery" row over the engine prototype: per race, an async call on a
// direct executor suspends on a stage not yet complete; two workers aligned by a CyclicBarrier then complete the stage
// and cancel the call (flags set, leaf field read, leaf state compare-and-set, resumption dispatched) at once; the
// main thread waits for both and checks the returned future is done. Prints seconds per 100,000 races.
public class EngineRace {
    static volatile L3Call call;
    static volatile CompletableFuture<Response> stage;

    public static void main(String[] a) throws Exception {
        int races = Integer.getInteger("races", 100_000);
        int reps = Integer.getInteger("reps", 3);
        Request request = Request.get("https://example.com/x");
        Response prebuilt = Response.builder().request(request).protocol(Protocol.HTTP_1_1).status(Status.OK).build();
        Executor direct = Runnable::run;
        L5Engine engine = new L5Engine(new int[] {7}, new ReqHook[0], (r, c) -> { call = c; return stage; }, true, null);
        CyclicBarrier start = new CyclicBarrier(3);
        CyclicBarrier end = new CyclicBarrier(3);
        Thread completer = new Thread(() -> {
            try { while (true) { start.await(); stage.complete(prebuilt); end.await(); } } catch (Exception e) { }
        });
        Thread canceller = new Thread(() -> {
            try {
                while (true) {
                    start.await();
                    L3Call c = call;
                    L3Call.FLAGS.getAndUpdate(c, f -> f | 2);
                    Object leaf = c.leaf;
                    if (leaf instanceof L5Leaf && ((L5Leaf) leaf).compareAndSet(0, 2)) {
                        ((L5Leaf) leaf).error = new InterruptedIOException("cancelled");
                        ((L5Dispatch) c.driver).dispatch((L5Leaf) leaf);
                    }
                    end.await();
                }
            } catch (Exception e) { }
        });
        completer.setDaemon(true); canceller.setDaemon(true);
        completer.start(); canceller.start();
        for (int rep = 0; rep < reps; rep++) {
            int cancelled = 0;
            long t0 = System.nanoTime();
            for (int i = 0; i < races; i++) {
                stage = new CompletableFuture<>();
                CompletableFuture<Response> out = engine.sendAsync(request, direct);
                start.await();
                end.await();
                if (!out.isDone()) throw new AssertionError("race " + i + ": the call did not end");
                if (out.isCompletedExceptionally()) cancelled++;
            }
            System.out.printf("rep=%d races=%d cancelled=%d %.2f s%n", rep, races, cancelled, (System.nanoTime() - t0) / 1e9);
        }
    }
}
