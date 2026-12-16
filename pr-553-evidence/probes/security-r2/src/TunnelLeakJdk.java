import java.net.*;
import java.nio.file.*;
import mockwebserver3.*;
import okhttp3.tls.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.util.ProxyOptions;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

public class TunnelLeakJdk {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("cert")) {
            HeldCertificate cert = new HeldCertificate.Builder().addSubjectAlternativeName("localhost").build();
            Files.write(Paths.get("held.pem"), cert.certificatePem().getBytes());
            Files.write(Paths.get("held.key"), cert.privateKeyPkcs8Pem().getBytes());
            return;
        }
        System.out.println("java " + System.getProperty("java.version"));
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem"))) + new String(Files.readAllBytes(Paths.get("held.key"))));
        HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        MockWebServer proxy = new MockWebServer();
        proxy.useHttps(server.sslSocketFactory());
        proxy.start();
        proxy.enqueue(new MockResponse.Builder().inTunnel().build());                    // CONNECT -> 200, tunnel up
        proxy.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"origin\"").body("origin says 407").build()); // the origin, inside TLS
        proxy.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        ProxyOptions po = new ProxyOptions(ProxyOptions.Type.HTTP, new InetSocketAddress("localhost", proxy.getPort()), java.util.Collections.emptyList(), "proxy-user", "proxy-password");
        JdkHttpTransport t = JdkHttpTransport.builder().proxy(po).build();
        Request req = Request.builder().url("https://localhost:4443/after-redirect").get().build();
        try (Response r = t.execute(req)) {
            System.out.println("status seen by the SDK=" + r.getStatus().getCode());
        } catch (Exception e) { System.out.println("failed: " + e); }
        for (int i = 0, n = proxy.getRequestCount(); i < n; i++) {
            RecordedRequest rr = proxy.takeRequest();
            System.out.println("recorded " + (i + 1) + ": " + rr.getRequestLine() + " (TLS=" + (rr.getHandshake() != null) + ") Proxy-Authorization=" + rr.getHeaders().get("Proxy-Authorization"));
        }
        proxy.close(); t.close();
        System.exit(0);
    }
}
