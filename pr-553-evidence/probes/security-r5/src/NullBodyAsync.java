import java.io.InputStream;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.concurrent.*;
import mockwebserver3.*;
import okhttp3.tls.*;

/** The design's JDK execute path is sendAsync + get(): does a CONNECT 407 the client does not answer come back with a null body there too? */
public class NullBodyAsync {
    public static void main(String[] a) throws Exception {
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem"))) + new String(Files.readAllBytes(Paths.get("held.key"))));
        HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        System.out.println("java " + System.getProperty("java.version") + " disabledSchemes=" + System.getProperty("jdk.http.auth.tunneling.disabledSchemes"));
        for (boolean auth : new boolean[] {false, true}) {
            MockWebServer proxy = new MockWebServer();
            proxy.useHttps(server.sslSocketFactory());
            proxy.start();
            for (int i = 0; i < 6; i++) proxy.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\"").body("denied").inTunnel().build());
            HttpClient.Builder b = HttpClient.newBuilder().proxy(ProxySelector.of(new InetSocketAddress("localhost", proxy.getPort())));
            if (auth) b.authenticator(new Authenticator() { protected PasswordAuthentication getPasswordAuthentication() { return new PasswordAuthentication("u", "p".toCharArray()); } });
            HttpClient c = b.build();
            CompletableFuture<HttpResponse<InputStream>> f = c.sendAsync(HttpRequest.newBuilder(URI.create("https://localhost:4443/x")).build(), HttpResponse.BodyHandlers.ofInputStream());
            try {
                HttpResponse<InputStream> r = f.get(10, TimeUnit.SECONDS);
                System.out.println("authenticator=" + auth + " status=" + r.statusCode() + " body()==null " + (r.body() == null) + " previousResponse=" + r.previousResponse().isPresent()
                    + " Proxy-Authenticate=" + r.headers().firstValue("Proxy-Authenticate").orElse(null) + " CONNECTs=" + proxy.getRequestCount());
            } catch (Exception e) { System.out.println("authenticator=" + auth + " failed " + e); }
            proxy.close();
        }
        System.exit(0);
    }
}
