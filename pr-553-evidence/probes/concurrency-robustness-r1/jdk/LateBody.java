import java.io.*;
import java.net.*;
import java.net.http.*;
import java.util.concurrent.*;

/** First exchange: headers delayed 1.5 s, then a 16 MiB body. The caller's thread is interrupted
 *  300 ms in. Reports whether the server's body write for that first exchange ever ends:
 *  "blocked" means nothing reads or closes the late response, so its connection is held. */
public final class LateBody {
    public static void main(String[] a) throws Exception {
        String mode = a[0]; // "send": plain HttpClient.send; "fix": sendAsync + get, close-on-arrival on interrupt
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        CompletableFuture<String> firstWrite = new CompletableFuture<>();
        Thread srv = new Thread(() -> {
            try (Socket sock = ss.accept()) {
                BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), "ISO-8859-1"));
                String line; while ((line = in.readLine()) != null && !line.isEmpty()) { }
                Thread.sleep(1500);
                OutputStream out = sock.getOutputStream();
                byte[] body = new byte[16 << 20];
                try {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes("ISO-8859-1"));
                    out.write(body); out.flush();
                    firstWrite.complete("server wrote the whole late body");
                } catch (IOException e) { firstWrite.complete("server write failed (client released the connection): " + e.getMessage()); }
            } catch (Exception e) { firstWrite.complete("server error " + e); }
        });
        srv.setDaemon(true); srv.start();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ss.getLocalPort() + "/")).build();
        Thread t = new Thread(() -> {
            if (mode.equals("send")) {
                try { client.send(req, HttpResponse.BodyHandlers.ofInputStream()); }
                catch (Exception e) { System.out.println("send threw " + e.getClass().getSimpleName()); }
            } else {
                CompletableFuture<HttpResponse<InputStream>> f = client.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
                try { f.get(); }
                catch (InterruptedException ie) {
                    f.whenComplete((r, e) -> { if (r != null) try { r.body().close(); } catch (IOException x) { } });
                    if (Runtime.version().feature() >= 16) f.cancel(true);
                    System.out.println("interrupted; close-on-arrival attached");
                } catch (ExecutionException e) { System.out.println("failed " + e.getCause()); }
            }
        });
        t.start(); Thread.sleep(300); t.interrupt(); t.join();
        String r;
        try { r = firstWrite.get(8, TimeUnit.SECONDS); } catch (TimeoutException te) { r = "server write still blocked 6.5 s after the body was due (late response never read or closed)"; }
        System.out.println("JDK " + System.getProperty("java.version") + " mode=" + mode + ": " + r);
        System.exit(0);
    }
}
