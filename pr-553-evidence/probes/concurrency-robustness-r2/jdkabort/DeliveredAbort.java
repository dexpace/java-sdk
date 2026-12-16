import com.sun.net.httpserver.HttpServer;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Headers at once, 1 body byte, then a 5 s stall. A reader blocks on the stalled body; 300 ms later another thread
 *  (1) cancels the already-completed sendAsync future, or (2) closes the body InputStream. When does the read end? */
public final class DeliveredAbort {
    public static void main(String[] a) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            ex.sendResponseHeaders(200, 2);
            try (OutputStream os = ex.getResponseBody()) {
                os.write('a'); os.flush(); Thread.sleep(5000); os.write('b');
            } catch (Exception e) { }
        });
        s.start();
        HttpClient c = HttpClient.newHttpClient();
        URI u = URI.create("http://127.0.0.1:" + s.getAddress().getPort() + "/");
        System.out.println("java.version=" + System.getProperty("java.version"));
        for (int mode = 1; mode <= 2; mode++) {
            CompletableFuture<HttpResponse<InputStream>> f =
                c.sendAsync(HttpRequest.newBuilder(u).build(), HttpResponse.BodyHandlers.ofInputStream());
            HttpResponse<InputStream> r = f.get(5, TimeUnit.SECONDS);
            InputStream in = r.body();
            in.read(); // the first byte
            long t0 = System.nanoTime();
            AtomicReference<String> outcome = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            Thread reader = new Thread(() -> {
                try { int b = in.read(); outcome.set("read returned " + b); }
                catch (Exception e) { outcome.set(e.getClass().getSimpleName() + ": " + e.getMessage()); }
                done.countDown();
            });
            reader.start();
            Thread.sleep(300);
            if (mode == 1) System.out.println("  cancel(true) on the completed future returned " + f.cancel(true));
            else in.close();
            done.await(10, TimeUnit.SECONDS);
            System.out.println("  mode " + (mode == 1 ? "future.cancel(true)" : "body.close()") + ": " + outcome.get()
                + " after " + (System.nanoTime() - t0) / 1_000_000 + " ms");
        }
        s.stop(0);
        System.exit(0);
    }
}
