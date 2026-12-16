import java.net.*;
import java.nio.file.*;
import mockwebserver3.*;
import okhttp3.tls.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.util.ProxyOptions;
import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

/** A caller-set Proxy-Authorization on an https request through an HTTP proxy: where does it go? */
public class CallerProxyAuth {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem"))) + new String(Files.readAllBytes(Paths.get("held.key"))));
        HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        for (String which : new String[] {"okhttp-managed", "okhttp-byo", "jdk-managed", "jdk-byo"}) {
            MockWebServer proxy = new MockWebServer();
            proxy.useHttps(server.sslSocketFactory());
            proxy.start();
            proxy.enqueue(new MockResponse.Builder().inTunnel().build());
            proxy.enqueue(new MockResponse.Builder().code(200).body("ok").build());
            InetSocketAddress pa = new InetSocketAddress("localhost", proxy.getPort());
            ProxyOptions po = new ProxyOptions(ProxyOptions.Type.HTTP, pa, java.util.Collections.emptyList(), null, null);
            HttpClient t;
            switch (which) {
                case "okhttp-managed": t = OkHttpTransport.builder().proxy(po).build(); break;
                case "okhttp-byo": t = OkHttpTransport.create(new okhttp3.OkHttpClient.Builder().proxy(new Proxy(Proxy.Type.HTTP, pa)).build()); break;
                case "jdk-managed": t = JdkHttpTransport.builder().proxy(po).build(); break;
                default: t = JdkHttpTransport.create(java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NEVER).proxy(ProxySelector.of(pa)).build()); break;
            }
            Request req = Request.builder().url("https://localhost:4443/x").get()
                .setHeader("Proxy-Authorization", "Basic Y2FsbGVyOnByb3h5LXNlY3JldA==").build();
            String outcome;
            try (Response r = t.execute(req)) { outcome = "status=" + r.getStatus().getCode(); }
            catch (Exception e) { outcome = "failed: " + e; }
            System.out.println(which + ": " + outcome);
            for (int i = 0, n = proxy.getRequestCount(); i < n; i++) {
                RecordedRequest rr = proxy.takeRequest();
                System.out.println("   recorded " + (i + 1) + ": " + rr.getRequestLine() + " (TLS=" + (rr.getHandshake() != null) + ") Proxy-Authorization=" + rr.getHeaders().get("Proxy-Authorization"));
            }
            proxy.close();
            try { ((AutoCloseable) t).close(); } catch (Exception ignored) { }
        }
        System.exit(0);
    }
}
