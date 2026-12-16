import java.io.InputStream;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
public final class JdkProbe {
    public static void main(String[] a) throws Exception {
        var server = SlowBodyServer.start();
        var client = HttpClient.newHttpClient();
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"))
            .timeout(Duration.ofSeconds(1)).build();
        long t0 = System.nanoTime();
        HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        System.out.println("headers after ms=" + (System.nanoTime() - t0) / 1_000_000 + " status=" + resp.statusCode());
        try (InputStream in = resp.body()) {
            int n = 0; while (in.read() != -1) n++;
            System.out.println("JDK " + System.getProperty("java.version") + ": body fully read, bytes=" + n + " after ms=" + (System.nanoTime() - t0) / 1_000_000 + " (request timeout 1000 ms did NOT cover body)");
        } catch (Exception e) {
            System.out.println("JDK " + System.getProperty("java.version") + ": body read failed after ms=" + (System.nanoTime() - t0) / 1_000_000 + " with " + e);
        }
        server.stop(0);
        System.exit(0);
    }
}
