import java.io.InputStream;
import java.net.*;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.util.*;
import mockwebserver3.*;
import okhttp3.tls.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.util.ProxyOptions;
import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

/** Every site where a proxy's 407 meets the transports: which yield a null JDK body, and what each transport surfaces. */
public class JdkNullBody {
    static HandshakeCertificates server;

    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version") + " tunneling.disabledSchemes="
            + System.getProperty("jdk.http.auth.tunneling.disabledSchemes"));
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem")))
            + new String(Files.readAllBytes(Paths.get("held.key"))));
        server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        // site: name, tunnel?, proxy creds?, 407 count before success (99 = always)
        run("raw-jdk CONNECT 407, no authenticator", "raw", true, false, 99);
        run("raw-jdk CONNECT 407, Basic authenticator", "raw-auth", true, true, 99);
        run("raw-jdk plain proxy 407, no authenticator", "raw", false, false, 99);
        run("jdk-managed CONNECT 407 once, creds", "jdk-managed", true, true, 1);
        run("jdk-managed CONNECT 407 always, creds", "jdk-managed", true, true, 99);
        run("jdk-managed CONNECT 407, no creds", "jdk-managed", true, false, 99);
        run("jdk-byo CONNECT 407, no authenticator", "jdk-byo", true, false, 99);
        run("jdk-managed plain proxy 407 always, creds", "jdk-managed", false, true, 99);
        run("jdk-managed plain proxy 407, no creds", "jdk-managed", false, false, 99);
        run("okhttp-managed CONNECT 407, no creds", "okhttp-managed", true, false, 99);
        run("okhttp-managed CONNECT 407 always, creds", "okhttp-managed", true, true, 99);
        run("okhttp-managed plain proxy 407, no creds", "okhttp-managed", false, false, 99);
        System.exit(0);
    }

    static void run(String label, String which, boolean tunnel, boolean creds, int n407) throws Exception {
        MockWebServer proxy = new MockWebServer();
        if (tunnel) proxy.useHttps(server.sslSocketFactory());
        proxy.start();
        int count = Math.min(n407, 6);
        for (int i = 0; i < count; i++) {
            MockResponse.Builder b = new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"proxy\"").body("denied");
            if (tunnel) b.inTunnel();
            proxy.enqueue(b.build());
        }
        if (n407 < 99) {
            if (tunnel) proxy.enqueue(new MockResponse.Builder().inTunnel().build());
            proxy.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        }
        InetSocketAddress pa = new InetSocketAddress("localhost", proxy.getPort());
        String url = tunnel ? "https://localhost:4443/x" : "http://origin.invalid/x";
        ProxyOptions po = new ProxyOptions(ProxyOptions.Type.HTTP, pa, Collections.emptyList(), creds ? "proxy-user" : null, creds ? "proxy-password" : null);
        String outcome;
        if (which.startsWith("raw")) {
            java.net.http.HttpClient.Builder b = java.net.http.HttpClient.newBuilder().proxy(ProxySelector.of(pa));
            if (which.equals("raw-auth")) b.authenticator(new Authenticator() {
                protected PasswordAuthentication getPasswordAuthentication() { return new PasswordAuthentication("proxy-user", "proxy-password".toCharArray()); }
            });
            java.net.http.HttpClient c = b.build();
            try {
                HttpResponse<InputStream> r = c.send(java.net.http.HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofInputStream());
                outcome = "status=" + r.statusCode() + " body()==null:" + (r.body() == null) + " Proxy-Authenticate=" + r.headers().firstValue("Proxy-Authenticate").orElse(null);
                if (r.body() != null) r.body().close();
            } catch (Exception e) { outcome = "failed: " + e; }
        } else {
            HttpClient t;
            switch (which) {
                case "jdk-managed": t = JdkHttpTransport.builder().proxy(po).build(); break;
                case "jdk-byo": t = JdkHttpTransport.create(java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NEVER).proxy(ProxySelector.of(pa)).build()); break;
                default: t = OkHttpTransport.builder().proxy(po).build();
            }
            try (Response r = t.execute(Request.builder().url(url).get().build())) {
                outcome = "status=" + r.getStatus().getCode();
            } catch (Throwable e) {
                StackTraceElement[] st = e.getStackTrace();
                outcome = "failed: " + e + (st.length > 0 ? " at " + st[0] : "");
            }
            try { ((AutoCloseable) t).close(); } catch (Exception ignored) { }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0, k = proxy.getRequestCount(); i < k; i++) {
            RecordedRequest rr = proxy.takeRequest();
            String pauth = rr.getHeaders().get("Proxy-Authorization");
            sb.append(" | ").append(rr.getRequestLine().split(" ")[0]).append(pauth == null ? "" : "+PA");
        }
        System.out.printf("%-45s %s%n%-45s  recorded%s%n", label, outcome, "", sb);
        proxy.close();
    }
}
