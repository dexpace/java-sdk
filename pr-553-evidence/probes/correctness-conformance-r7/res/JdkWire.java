import java.net.*;
import java.net.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

public class JdkWire {
  public static void main(String[] a) throws Exception {
    ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    int port = ss.getLocalPort();
    Thread srv = new Thread(() -> {
      while (true) {
        try (Socket s = ss.accept()) {
          s.setSoTimeout(2000);
          InputStream in = s.getInputStream();
          ByteArrayOutputStream line = new ByteArrayOutputStream();
          int c; while ((c = in.read()) != -1 && c != '\n') line.write(c);
          byte[] b = line.toByteArray();
          StringBuilder hex = new StringBuilder();
          for (byte x : b) hex.append((x & 0xff) >= 0x80 ? String.format("\\x%02X", x & 0xff) : String.valueOf((char) x));
          System.out.println("  wire: " + hex.toString().trim());
          OutputStream out = s.getOutputStream();
          out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII)); out.flush();
        } catch (IOException e) { if (ss.isClosed()) return; }
      }
    });
    srv.setDaemon(true); srv.start();
    HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    String[] urls = { "http://127.0.0.1:" + port + "/café?q=é", "http://127.0.0.1:" + port + "/p?a[b]",
      "http://127.0.0.1:99999/x", "http://my_host/x", "http://bücher.example/", "http://ex%61mple.com/x" };
    for (String u : urls) {
      System.out.println(System.getProperty("java.version") + " " + u);
      try {
        URI uri = new URL(u).toURI();
        HttpRequest r;
        try { r = HttpRequest.newBuilder().uri(uri).timeout(java.time.Duration.ofSeconds(2)).build(); }
        catch (Exception e) { System.out.println("  newBuilder: " + e.getClass().getSimpleName() + ": " + e.getMessage()); continue; }
        CompletableFuture<HttpResponse<Void>> f;
        try { f = client.sendAsync(r, HttpResponse.BodyHandlers.discarding()); }
        catch (Exception e) { System.out.println("  sendAsync threw: " + e.getClass().getSimpleName() + ": " + e.getMessage()); continue; }
        try { System.out.println("  status " + f.get(3, TimeUnit.SECONDS).statusCode()); }
        catch (ExecutionException e) { System.out.println("  future failed: " + e.getCause().getClass().getSimpleName() + ": " + e.getCause().getMessage()); }
      } catch (Exception e) { System.out.println("  " + e.getClass().getSimpleName() + ": " + e.getMessage()); }
      Thread.sleep(200);
    }
    ss.close();
  }
}
