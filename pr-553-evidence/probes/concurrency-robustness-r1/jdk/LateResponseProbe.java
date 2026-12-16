import java.io.*;
import java.net.*;
import java.net.http.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Raw HTTP/1.1 server: first request's headers delayed 1.5 s, then a complete keep-alive
 *  response; every request answered with Content-Length 5. Counts accepted connections. */
public final class LateResponseProbe {
    static final AtomicInteger accepted = new AtomicInteger();
    static final AtomicInteger requests = new AtomicInteger();
    public static void main(String[] a) throws Exception {
        String mode = a[0]; // "send" (interrupted sync send) or "async" (sendAsync + close on arrival)
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread srv = new Thread(() -> {
            while (true) {
                try {
                    Socket s = ss.accept(); accepted.incrementAndGet();
                    new Thread(() -> serve(s)).start();
                } catch (IOException e) { return; }
            }
        });
        srv.setDaemon(true); srv.start();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        URI uri = URI.create("http://127.0.0.1:" + ss.getLocalPort() + "/");
        HttpRequest req = HttpRequest.newBuilder(uri).build();
        if (mode.equals("send")) {
            Thread t = new Thread(() -> {
                try { client.send(req, HttpResponse.BodyHandlers.ofInputStream()); System.out.println("send returned"); }
                catch (Exception e) { System.out.println("first send threw " + e.getClass().getSimpleName()); }
            });
            t.start(); Thread.sleep(300); t.interrupt(); t.join();
        } else {
            CompletableFuture<HttpResponse<InputStream>> f = client.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
            Thread.sleep(300);
            f.cancel(true); // the call is cancelled; JDK 11 does not abort the exchange
            f.whenComplete((r, e) -> {}); // no-op: the cancelled future never yields the response
            // close-on-arrival: what the SD-32 bridge does, attached to the native future before cancel
        }
        Thread.sleep(2500); // the late response has fully arrived by now
        // second request: reuses the first connection only if the late response was released
        HttpResponse<Void> r2 = client.send(req, HttpResponse.BodyHandlers.discarding());
        System.out.println("JDK " + System.getProperty("java.version") + " mode=" + mode
            + ": second request status " + r2.statusCode() + ", connections accepted " + accepted.get());
        System.exit(0);
    }
    static void serve(Socket s) {
        try (Socket sock = s) {
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), "ISO-8859-1"));
            OutputStream out = sock.getOutputStream();
            while (true) {
                String line; boolean any = false;
                while ((line = in.readLine()) != null && !line.isEmpty()) any = true;
                if (!any) return;
                if (requests.incrementAndGet() == 1) Thread.sleep(1500);
                { byte[] body = new byte[4 << 20]; out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes("ISO-8859-1")); out.write(body); }
                out.flush();
            }
        } catch (Exception e) { }
    }
}
