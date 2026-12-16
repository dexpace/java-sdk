import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
public final class SlowBodyServer {
    // Sends headers at once, then one body byte every 700 ms for 6 bytes (~4.2 s of body).
    public static HttpServer start() throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            ex.sendResponseHeaders(200, 6);
            try (OutputStream os = ex.getResponseBody()) {
                for (int i = 0; i < 6; i++) { os.write('a' + i); os.flush(); Thread.sleep(700); }
            } catch (Exception e) { /* client went away */ }
        });
        s.start();
        return s;
    }
}
