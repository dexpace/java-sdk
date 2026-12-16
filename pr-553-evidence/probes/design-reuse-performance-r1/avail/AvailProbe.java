import java.io.*;
import java.net.*;
import java.net.http.*;
public final class AvailProbe {
    public static void main(String[] a) throws Exception {
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread srv = new Thread(() -> {
            try (Socket s = ss.accept()) {
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream()));
                String l; while ((l = r.readLine()) != null && !l.isEmpty()) { }
                OutputStream o = s.getOutputStream();
                o.write("HTTP/1.1 200 OK\r\nContent-Length: 20\r\n\r\n0123456789".getBytes()); o.flush();
                Thread.sleep(1500);
                o.write("abcdefghij".getBytes()); o.flush();
                Thread.sleep(200);
            } catch (Exception e) { e.printStackTrace(); }
        });
        srv.start();
        HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        HttpResponse<InputStream> resp = c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ss.getLocalPort() + "/")).build(),
            HttpResponse.BodyHandlers.ofInputStream());
        InputStream in = resp.body();
        Thread.sleep(200);
        byte[] buf = new byte[8192];
        for (int i = 0; i < 4; i++) {
            int av = in.available();
            long t0 = System.nanoTime();
            int n = in.read(buf, 0, buf.length);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            System.out.println("java " + System.getProperty("java.version") + " available=" + av + " read=" + n + " in " + ms + " ms");
            if (n < 0) break;
        }
    }
}
