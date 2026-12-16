import org.jetbrains.lincheck.Lincheck;
import org.dexpace.sdk.benchmarks.*;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

// One of the design's per-call-state scenarios, at its smallest, over the engine prototype's real classes (Kotlin
// coroutine, CallFuture, leaf, CompletableFuture's whenComplete): an async call on a direct executor awaiting a transport
// stage that a second thread completes. Times Lincheck's model checking per invocation on this code.
public class EngineLincheck {
    public static void main(String[] a) {
        int inv = Integer.getInteger("inv", 1000);
        Request request = Request.get("https://example.com/x");
        Response prebuilt = Response.builder().request(request).protocol(Protocol.HTTP_1_1).status(Status.OK).build();
        Executor direct = Runnable::run;
        long t0 = System.nanoTime();
        try {
            Lincheck.runConcurrentTest(inv, () -> {
                CompletableFuture<Response> stage = new CompletableFuture<>();
                L5Engine engine = new L5Engine(new int[] {7}, new ReqHook[0], (r, c) -> stage, true, null);
                AtomicReference<CompletableFuture<Response>> out = new AtomicReference<>();
                Thread caller = new Thread(() -> out.set(engine.sendAsync(request, direct)));
                Thread completer = new Thread(() -> stage.complete(prebuilt));
                caller.start(); completer.start();
                try { caller.join(); completer.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                if (out.get().join() != prebuilt) throw new AssertionError("wrong response");
            });
            System.out.println("no failure found");
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            System.out.println(t.getClass().getSimpleName() + ": " + m.substring(0, Math.min(400, m.length())).replace('\n', ' '));
        }
        System.out.printf("inv=%d %.1f s in the test%n", inv, (System.nanoTime() - t0) / 1e9);
    }
}
