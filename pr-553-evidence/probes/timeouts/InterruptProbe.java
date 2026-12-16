import com.sun.net.httpserver.HttpServer;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.util.concurrent.*;
public final class InterruptProbe {
    public static void main(String[] a) throws Exception {
        CompletableFuture<String> serverSaw = new CompletableFuture<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            try {
                Thread.sleep(1500);                       // headers arrive late
                ex.sendResponseHeaders(200, 0);
                OutputStream os = ex.getResponseBody();
                for (int i = 0; i < 20; i++) { os.write(new byte[1024]); os.flush(); Thread.sleep(50); }
                os.close();
                serverSaw.complete("server wrote the whole response (exchange NOT aborted)");
            } catch (Exception e) { serverSaw.complete("server write failed: " + e.getClass().getSimpleName() + " (exchange aborted)"); }
        });
        s.setExecutor(Executors.newCachedThreadPool());
        s.start();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.getAddress().getPort() + "/")).build();
        Thread caller = Thread.currentThread(); CompletableFuture<String> sendOutcome = new CompletableFuture<>(); Thread t = new Thread(() -> { try { client.send(req, HttpResponse.BodyHandlers.ofInputStream()); sendOutcome.complete("send returned"); } catch (Exception e) { sendOutcome.complete("send threw " + e.getClass().getSimpleName()); } }); t.start();
        Thread.sleep(300);
        t.interrupt(); String c = sendOutcome.get(5, TimeUnit.SECONDS);
        String r; try { r = serverSaw.get(10, TimeUnit.SECONDS); } catch (TimeoutException te) { r = "server still blocked after 10 s (exchange NOT aborted)"; }
        System.out.println("JDK " + System.getProperty("java.version") + " interrupted send:  " + c + "; " + r);
        System.exit(0);
    }
}
