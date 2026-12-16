import org.jetbrains.lincheck.Lincheck;
import org.dexpace.sdk.benchmarks.*;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import java.io.InterruptedIOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

// Three actors over the engine prototype's real classes: an async call on a direct executor awaiting a transport stage,
// a second thread completing the stage, and a third cancelling the call the way Call.cancel resumes a leaf (flags set,
// then the leaf field read and its state compare-and-set). Times Lincheck's model checking per invocation.
public class EngineLincheck3R {
    public static void main(String[] a) {
        int inv = Integer.getInteger("inv", 1000);
        Request request = Request.get("https://example.com/x");
        Response prebuilt = Response.builder().request(request).protocol(Protocol.HTTP_1_1).status(Status.OK).build();
        Executor direct = Runnable::run;
        int reps = Integer.getInteger("reps", 3);
        for (int rep = 0; rep < reps; rep++) {
        long t0 = System.nanoTime();
        try {
            Lincheck.runConcurrentTest(inv, () -> {
                CompletableFuture<Response> stage = new CompletableFuture<>();
                AtomicReference<L3Call> callRef = new AtomicReference<>();
                L5Engine engine = new L5Engine(new int[] {7}, new ReqHook[0], (r, c) -> { callRef.set(c); return stage; }, true, null);
                AtomicReference<CompletableFuture<Response>> out = new AtomicReference<>();
                Thread caller = new Thread(() -> out.set(engine.sendAsync(request, direct)));
                Thread completer = new Thread(() -> stage.complete(prebuilt));
                Thread canceller = new Thread(() -> {
                    L3Call c = callRef.get();
                    if (c == null) return;
                    L3Call.FLAGS.getAndUpdate(c, f -> f | 2);
                    Object leaf = c.leaf;
                    if (leaf instanceof L5Leaf && ((L5Leaf) leaf).compareAndSet(0, 2)) {
                        ((L5Leaf) leaf).error = new InterruptedIOException("cancelled");
                        ((L5Dispatch) c.driver).dispatch((L5Leaf) leaf);
                    }
                });
                caller.start(); completer.start(); canceller.start();
                try { caller.join(); completer.join(); canceller.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                if (!out.get().isDone()) throw new AssertionError("the call did not end");
            });
            System.out.println("no failure found");
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            System.out.println(t.getClass().getSimpleName() + ": " + m.substring(0, Math.min(400, m.length())).replace('\n', ' '));
        }
        System.out.printf("rep=%d inv=%d %.1f s in the test%n", rep, inv, (System.nanoTime() - t0) / 1e9);
        }
    }
}
