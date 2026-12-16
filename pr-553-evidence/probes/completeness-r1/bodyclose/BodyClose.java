import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.*;

public class BodyClose {
  public static void main(String[] a) throws Exception {
    ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    int port = ss.getLocalPort();
    Thread srv = new Thread(() -> {
      try (Socket s = ss.accept()) {
        BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream()));
        String l; while ((l = r.readLine()) != null && !l.isEmpty()) {}
        OutputStream o = s.getOutputStream();
        o.write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nab".getBytes()); o.flush();
        Thread.sleep(10000);
      } catch (Exception e) {}
    });
    srv.setDaemon(true); srv.start();
    HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).proxy(HttpClient.Builder.NO_PROXY).build();
    HttpResponse<InputStream> resp = c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/")).build(), HttpResponse.BodyHandlers.ofInputStream());
    InputStream in = resp.body();
    long t0 = System.nanoTime();
    ScheduledExecutorService ses = Executors.newSingleThreadScheduledExecutor(rr -> { Thread t = new Thread(rr); t.setDaemon(true); return t; });
    ses.schedule(() -> { try { in.close(); System.out.println("closed at " + (System.nanoTime()-t0)/1_000_000 + " ms"); } catch (IOException e) { System.out.println("close threw " + e); } }, 500, TimeUnit.MILLISECONDS);
    byte[] buf = new byte[100]; int total = 0;
    try {
      int n;
      while ((n = in.read(buf)) >= 0) { total += n; }
      System.out.println("EOF after " + total + " bytes at " + (System.nanoTime()-t0)/1_000_000 + " ms");
    } catch (IOException e) {
      System.out.println("read threw " + e + " after " + total + " bytes at " + (System.nanoTime()-t0)/1_000_000 + " ms");
    }
    System.out.println("java " + System.getProperty("java.version"));
    System.exit(0);
  }
}
