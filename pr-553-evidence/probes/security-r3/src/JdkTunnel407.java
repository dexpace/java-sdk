import java.net.*;
import java.nio.file.*;
import mockwebserver3.*;
import okhttp3.tls.*;

/** JDK client through an HTTPS-tunnelling proxy; the origin answers 407 inside the tunnel. Who is asked, what is sent? */
public class JdkTunnel407 {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem"))) + new String(Files.readAllBytes(Paths.get("held.key"))));
        HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        MockWebServer proxy = new MockWebServer();
        proxy.useHttps(server.sslSocketFactory());
        proxy.start();
        proxy.enqueue(new MockResponse.Builder().inTunnel().build());
        proxy.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"origin\"").body("origin 407").build());
        proxy.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        final StringBuilder asked = new StringBuilder();
        java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
            .proxy(ProxySelector.of(new InetSocketAddress("localhost", proxy.getPort())))
            .authenticator(new Authenticator() {
                @Override protected PasswordAuthentication getPasswordAuthentication() {
                    asked.append(" [").append(getRequestorType()).append(" host=").append(getRequestingHost()).append(" port=").append(getRequestingPort()).append("]");
                    return new PasswordAuthentication("proxy-user", "proxy-password".toCharArray());
                }
            }).build();
        java.net.http.HttpResponse<String> r = client.send(java.net.http.HttpRequest.newBuilder(URI.create("https://localhost:4443/x")).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        System.out.println("status=" + r.statusCode() + " authenticator asked:" + asked);
        for (int i = 0, n = proxy.getRequestCount(); i < n; i++) {
            RecordedRequest rr = proxy.takeRequest();
            System.out.println("recorded " + (i + 1) + ": " + rr.getRequestLine() + " TLS=" + (rr.getHandshake() != null) + " Proxy-Authorization=" + rr.getHeaders().get("Proxy-Authorization"));
        }
        proxy.close();
        System.exit(0);
    }
}
