import java.net.*;
import java.nio.file.*;
import mockwebserver3.*;
import okhttp3.tls.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.util.ProxyOptions;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

/** Managed JDK transport with Basic proxy credentials; the proxy answers the CONNECT with 407 first. */
public class JdkConnect407 {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version") + " tunneling.disabledSchemes=" + System.getProperty("jdk.http.auth.tunneling.disabledSchemes"));
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem"))) + new String(Files.readAllBytes(Paths.get("held.key"))));
        HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        MockWebServer proxy = new MockWebServer();
        proxy.useHttps(server.sslSocketFactory());
        proxy.start();
        proxy.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"proxy\"").inTunnel().build());
        proxy.enqueue(new MockResponse.Builder().inTunnel().build());
        proxy.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        ProxyOptions po = new ProxyOptions(ProxyOptions.Type.HTTP, new InetSocketAddress("localhost", proxy.getPort()), java.util.Collections.emptyList(), "proxy-user", "proxy-password");
        try (JdkHttpTransport t = JdkHttpTransport.builder().proxy(po).build();
             Response r = t.execute(Request.builder().url("https://localhost:4443/x").get().build())) {
            System.out.println("status=" + r.getStatus().getCode());
        } catch (Exception e) { System.out.println("failed: " + e); StackTraceElement[] st = e.getStackTrace(); for (int i = 0; i < Math.min(8, st.length); i++) System.out.println("    at " + st[i]); }
        for (int i = 0, n = proxy.getRequestCount(); i < n; i++) {
            RecordedRequest rr = proxy.takeRequest();
            System.out.println("recorded " + (i + 1) + ": " + rr.getRequestLine() + " Proxy-Authorization=" + rr.getHeaders().get("Proxy-Authorization"));
        }
        proxy.close();
        System.exit(0);
    }
}
