import java.net.*;
import java.nio.file.*;
import mockwebserver3.*;
import okhttp3.*;
import okhttp3.tls.*;

public class TunnelGuard {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem"))) + new String(Files.readAllBytes(Paths.get("held.key"))));
        HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        HandshakeCertificates client = new HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate()).build();
        MockWebServer proxy = new MockWebServer(); proxy.useHttps(server.sslSocketFactory()); proxy.start();
        proxy.enqueue(new MockResponse.Builder().inTunnel().build());
        proxy.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"origin\"").body("origin 407").build());
        proxy.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        okhttp3.Authenticator guarded = (route, response) -> {
            boolean proxys = "CONNECT".equals(response.request().method()) || route == null || !route.requiresTunnel();
            if (!proxys) return null;                                  // an origin's 407 inside the tunnel
            if (response.request().header("Proxy-Authorization") != null) return null;
            return response.request().newBuilder().header("Proxy-Authorization", Credentials.basic("proxy-user", "proxy-password")).build();
        };
        OkHttpClient c = new OkHttpClient.Builder().proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("localhost", proxy.getPort())))
            .sslSocketFactory(client.sslSocketFactory(), client.trustManager()).proxyAuthenticator(guarded).build();
        try (okhttp3.Response r = c.newCall(new okhttp3.Request.Builder().url("https://localhost:4443/after-redirect").build()).execute()) {
            System.out.println("status returned=" + r.code());
        }
        for (int i = 0, n = proxy.getRequestCount(); i < n; i++) {
            RecordedRequest rr = proxy.takeRequest();
            System.out.println("recorded " + (i + 1) + ": " + rr.getRequestLine() + " TLS=" + (rr.getHandshake() != null) + " Proxy-Authorization=" + rr.getHeaders().get("Proxy-Authorization"));
        }
        proxy.close();
        System.exit(0);
    }
}
