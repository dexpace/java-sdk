import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.util.concurrent.*;
public final class LateResponseProbe {
    public static void main(String[] a) throws Exception {
        String mode = a[0];
        CompletableFuture<String> serverSaw = new CompletableFuture<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            try {
                Thread.sleep(800);
                ex.sendResponseHeaders(200, 0);
                OutputStream os = ex.getResponseBody();
                byte[] chunk = new byte[64 * 1024];
                for (int i = 0; i < 320; i++) { os.write(chunk); os.flush(); }   // 20 MiB
                os.close();
                serverSaw.complete("server wrote all 20 MiB");
            } catch (Exception e) { serverSaw.complete("server write failed: " + e.getClass().getSimpleName() + " (exchange torn down)"); }
        });
        s.setExecutor(Executors.newCachedThreadPool());
        s.start();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.getAddress().getPort() + "/")).build();
        CompletableFuture<String> outcome = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            try {
                if (mode.equals("send")) {
                    client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                } else {
                    CompletableFuture<HttpResponse<java.io.InputStream>> cf = client.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
                    try { cf.get(); } catch (InterruptedException ie) {
                        cf.whenComplete((r, e) -> { if (r != null) { try { r.body().close(); } catch (Exception ignore) {} } });
                        throw ie;
                    }
                }
                outcome.complete("returned");
            } catch (Exception e) { outcome.complete("threw " + e.getClass().getSimpleName()); }
        });
        t.start();
        Thread.sleep(300);
        long t0 = System.nanoTime();
        t.interrupt();
        String c = outcome.get(5, TimeUnit.SECONDS);
        String r; try { r = serverSaw.get(10, TimeUnit.SECONDS); } catch (TimeoutException te) { r = "server still blocked writing after 10 s (connection held by an unreachable response)"; }
        System.out.println("JDK " + System.getProperty("java.version") + " mode=" + mode + ": caller " + c + " after " + (System.nanoTime()-t0)/1_000_000 + " ms; " + r);
        System.exit(0);
    }
}
