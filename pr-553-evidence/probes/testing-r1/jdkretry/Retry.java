import java.io.*;
import java.net.*;
import java.net.http.*;
import java.util.concurrent.atomic.*;
public class Retry {
    // mode "fresh": every connection: read request, close without response.
    // mode "reused": first request on a connection gets a keep-alive 200; the next request on that connection is read then the socket closed.
    public static void main(String[] a) throws Exception {
        String mode = a[0];
        AtomicInteger requests = new AtomicInteger();
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Socket s = ss.accept();
                    new Thread(() -> serve(s, mode, requests)).start();
                }
            } catch (IOException e) { }
        });
        t.setDaemon(true); t.start();
        HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        URI u = URI.create("http://127.0.0.1:" + ss.getLocalPort() + "/x");
        if (mode.equals("reused")) {
            HttpResponse<String> r = c.send(HttpRequest.newBuilder(u).GET().build(), HttpResponse.BodyHandlers.ofString());
            System.out.println("warm-up status " + r.statusCode());
            Thread.sleep(200);
        }
        int before = requests.get();
        for (String m : new String[]{"GET", "POST"}) {
            int b = requests.get();
            try {
                HttpRequest.Builder rb = HttpRequest.newBuilder(u);
                if (m.equals("GET")) rb.GET(); else rb.POST(HttpRequest.BodyPublishers.ofString("x"));
                HttpResponse<String> r = c.send(rb.build(), HttpResponse.BodyHandlers.ofString());
                System.out.println(mode + " " + m + " status " + r.statusCode());
            } catch (IOException e) {
                System.out.println(mode + " " + m + " failed: " + e);
            }
            Thread.sleep(300);
            System.out.println(mode + " " + m + " server saw requests: " + (requests.get() - b));
            if (mode.equals("reused")) {
                // re-warm a pooled connection for the next method
                HttpResponse<String> r = c.send(HttpRequest.newBuilder(u).GET().header("X-Warm", "1").build(), HttpResponse.BodyHandlers.ofString());
                Thread.sleep(200);
            }
        }
    }
    static void serve(Socket s, String mode, AtomicInteger requests) {
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "ISO-8859-1"));
            OutputStream out = s.getOutputStream();
            int onThisConn = 0;
            while (true) {
                String line = in.readLine();
                if (line == null) return;
                int len = 0; boolean warm = false;
                String h;
                while ((h = in.readLine()) != null && !h.isEmpty()) {
                    if (h.toLowerCase().startsWith("content-length:")) len = Integer.parseInt(h.substring(15).trim());
                    if (h.toLowerCase().startsWith("x-warm:")) warm = true;
                }
                for (int i = 0; i < len; i++) in.read();
                onThisConn++;
                if (!warm) requests.incrementAndGet();
                boolean respond = mode.equals("reused") && (onThisConn == 1 || warm);
                if (!respond) { s.close(); return; }
                out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes("ISO-8859-1"));
                out.flush();
                if (warm) { /* next request on this conn will be dropped */ onThisConn = 1; }
            }
        } catch (IOException e) { }
    }
}
