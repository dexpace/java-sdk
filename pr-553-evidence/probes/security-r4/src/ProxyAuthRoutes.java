import java.net.*;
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

/**
 * A caller-set Proxy-Authorization on each route kind: direct http, direct https, http through an
 * HTTP proxy (no tunnel), https through an HTTP proxy (tunnel). Which server reads it?
 * Variant "okhttp-fix" adds a network interceptor dropping the header unless the route's proxy
 * is HTTP and needs no tunnel.
 */
public class ProxyAuthRoutes {
    static HandshakeCertificates server;

    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version") + " tunneling.disabledSchemes="
            + System.getProperty("jdk.http.auth.tunneling.disabledSchemes"));
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem")))
            + new String(Files.readAllBytes(Paths.get("held.key"))));
        server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        for (String which : new String[] {"okhttp-managed", "okhttp-byo", "okhttp-fix", "jdk-managed", "jdk-byo"}) {
            for (String route : new String[] {"direct-http", "direct-https", "proxy-http", "proxy-https"}) {
                run(which, route);
            }
        }
        System.exit(0);
    }

    static okhttp3.Interceptor stripUnlessProxied() {
        return chain -> {
            okhttp3.Connection c = chain.connection();
            okhttp3.Route r = c == null ? null : c.route();
            boolean toProxy = r != null && r.proxy().type() == Proxy.Type.HTTP && !r.requiresTunnel();
            okhttp3.Request req = chain.request();
            if (!toProxy && req.header("Proxy-Authorization") != null) {
                req = req.newBuilder().removeHeader("Proxy-Authorization").build();
            }
            return chain.proceed(req);
        };
    }

    static void run(String which, String route) throws Exception {
        MockWebServer srv = new MockWebServer();
        boolean viaProxy = route.startsWith("proxy");
        boolean https = route.endsWith("https");
        if (https) srv.useHttps(server.sslSocketFactory());
        srv.start();
        if (viaProxy && https) srv.enqueue(new MockResponse.Builder().inTunnel().build());
        srv.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        InetSocketAddress pa = new InetSocketAddress("localhost", srv.getPort());
        String url = viaProxy ? (https ? "https://localhost:4443/x" : "http://origin.invalid/x")
            : (https ? "https://localhost:" + srv.getPort() + "/x" : "http://localhost:" + srv.getPort() + "/x");
        ProxyOptions po = viaProxy ? new ProxyOptions(ProxyOptions.Type.HTTP, pa, Collections.emptyList(), null, null) : null;
        HttpClient t;
        switch (which) {
            case "okhttp-managed": {
                OkHttpTransport.Builder b = OkHttpTransport.builder();
                if (po != null) b.proxy(po);
                t = b.build();
                break;
            }
            case "okhttp-byo":
            case "okhttp-fix": {
                okhttp3.OkHttpClient.Builder b = new okhttp3.OkHttpClient.Builder()
                    .proxy(viaProxy ? new Proxy(Proxy.Type.HTTP, pa) : Proxy.NO_PROXY);
                if (which.equals("okhttp-fix")) b.addNetworkInterceptor(stripUnlessProxied());
                t = OkHttpTransport.create(b.build());
                break;
            }
            case "jdk-managed": {
                JdkHttpTransport.Builder b = JdkHttpTransport.builder();
                if (po != null) b.proxy(po);
                t = b.build();
                break;
            }
            default:
                t = JdkHttpTransport.create(java.net.http.HttpClient.newBuilder()
                    .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                    .proxy(viaProxy ? ProxySelector.of(pa) : java.net.http.HttpClient.Builder.NO_PROXY).build());
        }
        Request req = Request.builder().url(url).get()
            .setHeader("Proxy-Authorization", "Bearer CALLER-PROXY-SECRET").build();
        String outcome;
        try (Response r = t.execute(req)) { outcome = "status=" + r.getStatus().getCode(); }
        catch (Exception e) { outcome = "failed: " + e; }
        StringBuilder sb = new StringBuilder();
        for (int i = 0, n = srv.getRequestCount(); i < n; i++) {
            RecordedRequest rr = srv.takeRequest();
            boolean tls = rr.getHandshake() != null;
            String role = rr.getRequestLine().startsWith("CONNECT") ? "CONNECT" : (viaProxy && !https ? "proxy" : (tls || !viaProxy ? "origin" : "?"));
            sb.append(" | ").append(role).append(" ").append(rr.getRequestLine()).append(" PA=").append(rr.getHeaders().get("Proxy-Authorization"));
        }
        System.out.printf("%-15s %-13s %-12s%s%n", which, route, outcome, sb);
        srv.close();
        try { ((AutoCloseable) t).close(); } catch (Exception ignored) { }
    }
}
