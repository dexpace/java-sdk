import java.net.*;
import java.nio.file.*;
import mockwebserver3.*;
import okhttp3.tls.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.request.RequestBody;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.util.ProxyOptions;
import org.dexpace.sdk.core.io.Io;
import org.dexpace.sdk.io.OkioIoProvider;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

/** JDK managed transport, origin 407 inside a tunnel, a POST with a one-shot InputStream body: re-sent? */
public class JdkTunnel407Big {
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
        ProxyOptions po = new ProxyOptions(ProxyOptions.Type.HTTP, new InetSocketAddress("localhost", proxy.getPort()), java.util.Collections.emptyList(), "proxy-user", "proxy-password");
        final int[] reads = {0};
        java.io.InputStream in = new java.io.ByteArrayInputStream(new byte[2 * 1024 * 1024]) {
            @Override public synchronized int read(byte[] b, int off, int len) { reads[0]++; return super.read(b, off, len); }
        };
        try (JdkHttpTransport t = JdkHttpTransport.builder().proxy(po).build();
             Response r = t.execute(Request.builder().url("https://localhost:4443/x").post(RequestBody.create(in, 2 * 1024 * 1024, null)).build())) {
            System.out.println("status=" + r.getStatus().getCode() + " streamReads=" + reads[0]);
        } catch (Exception e) { System.out.println("failed: " + e); }
        for (int i = 0, n = proxy.getRequestCount(); i < n; i++) {
            RecordedRequest rr = proxy.takeRequest();
            System.out.println("recorded " + (i + 1) + ": " + rr.getRequestLine() + " bodySize=" + rr.getBodySize() + " Proxy-Authorization=" + rr.getHeaders().get("Proxy-Authorization"));
        }
        proxy.close();
        System.exit(0);
    }
}
