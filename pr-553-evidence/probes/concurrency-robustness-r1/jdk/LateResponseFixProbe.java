import java.io.*;
import java.net.*;
import java.net.http.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Same server; the sync send is built as sendAsync + an interruptible get, and on interrupt the
 *  native future gets a close-on-arrival callback (the fix proposed for SD-32's sync path). */
public final class LateResponseFixProbe {
    public static void main(String[] a) throws Exception {
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        AtomicInteger accepted = new AtomicInteger(); AtomicInteger requests = new AtomicInteger();
        Thread srv = new Thread(() -> { while (true) { try { Socket s = ss.accept(); accepted.incrementAndGet();
            new Thread(() -> { try (Socket sock = s) {
                BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), "ISO-8859-1"));
                OutputStream out = sock.getOutputStream();
                while (true) { String line; boolean any = false;
                    while ((line = in.readLine()) != null && !line.isEmpty()) any = true;
                    if (!any) return;
                    if (requests.incrementAndGet() == 1) Thread.sleep(1500);
                    { byte[] body = new byte[4 << 20]; out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes("ISO-8859-1")); out.write(body); } out.flush(); }
            } catch (Exception e) { } }).start(); } catch (IOException e) { return; } } });
        srv.setDaemon(true); srv.start();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ss.getLocalPort() + "/")).build();
        Thread t = new Thread(() -> {
            CompletableFuture<HttpResponse<InputStream>> f = client.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
            try { f.get(); System.out.println("send returned"); }
            catch (InterruptedException ie) {
                f.whenComplete((r, e) -> { if (r != null) try { r.body().close(); } catch (IOException x) { } });
                f.cancel(true);
                System.out.println("first send interrupted; close-on-arrival attached");
            } catch (ExecutionException e) { System.out.println("failed " + e.getCause()); }
        });
        t.start(); Thread.sleep(300); t.interrupt(); t.join();
        Thread.sleep(2500);
        HttpResponse<Void> r2 = client.send(req, HttpResponse.BodyHandlers.discarding());
        System.out.println("JDK " + System.getProperty("java.version") + " fix: second request status " + r2.statusCode()
            + ", connections accepted " + accepted.get());
        System.exit(0);
    }
}
