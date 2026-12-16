import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;

// One abort hook per attempt for the JDK transport: it holds only the native future. Before headers it cancels the
// future (JDK 16+); once the future is complete it closes the body stream the future's response holds. Does closing
// through the future free a read blocked on a stalled body, as closing the stream directly does?
public class OneHook {
    static void hook(CompletableFuture<HttpResponse<InputStream>> f) {
        if (!f.isDone() && Runtime.version().feature() >= 16 && f.cancel(true)) return;
        if (!f.isDone() || f.isCompletedExceptionally()) return; // JDK 11-15 before headers: the late close handles it
        try { f.join().body().close(); } catch (IOException ignored) { }
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stall", ex -> {
            ex.sendResponseHeaders(200, 0);
            OutputStream os = ex.getResponseBody();
            os.write('a'); os.flush();
            try { Thread.sleep(5000); } catch (InterruptedException e) { }
            try { os.write('b'); os.close(); } catch (IOException e) { }
        });
        server.createContext("/slowheaders", ex -> {
            try { Thread.sleep(3000); } catch (InterruptedException e) { }
            try { ex.sendResponseHeaders(200, -1); ex.close(); } catch (IOException e) { }
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
        int port = server.getAddress().getPort();
        HttpClient client = HttpClient.newHttpClient();

        // 1. Delivered body: the hook runs 300 ms into a read blocked on the stalled body.
        CompletableFuture<HttpResponse<InputStream>> f = client.sendAsync(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/stall")).build(),
            HttpResponse.BodyHandlers.ofInputStream());
        InputStream in = f.get().body();
        System.out.println("first byte " + (char) in.read());
        long t0 = System.nanoTime();
        new Thread(() -> { sleep(300); hook(f); }).start();
        try {
            int b = in.read();
            System.out.printf("delivered body: read returned %d after %d ms%n", b, (System.nanoTime() - t0) / 1_000_000);
        } catch (IOException e) {
            System.out.printf("delivered body: read failed (%s) after %d ms%n", e, (System.nanoTime() - t0) / 1_000_000);
        }

        // 2. Before headers: the hook cancels the native future on JDK 16+, and does nothing on 11-15.
        CompletableFuture<HttpResponse<InputStream>> g = client.sendAsync(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/slowheaders")).build(),
            HttpResponse.BodyHandlers.ofInputStream());
        sleep(300);
        hook(g);
        System.out.printf("before headers: feature=%d cancelled=%b done=%b%n",
            Runtime.version().feature(), g.isCancelled(), g.isDone());
        server.stop(0);
        System.exit(0);
    }

    static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { throw new RuntimeException(e); } }
}
