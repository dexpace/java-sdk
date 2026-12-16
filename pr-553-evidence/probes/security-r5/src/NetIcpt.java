import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import mockwebserver3.*;
import okhttp3.*;
import okhttp3.tls.*;

/**
 * SD-31's OkHttp fix as written: the client's network interceptors end with one removing Proxy-Authorization unless the
 * connection's route goes to an HTTP proxy without a tunnel. Records, per route, every request each network interceptor
 * sees (method, route proxy type, requiresTunnel) and what the server reads. A caller interceptor placed before it adds
 * the header ("caller-add"), and the proxyAuthenticator answers a plain proxy's 407 (SD-31's second arm).
 */
public class NetIcpt {
    static HandshakeCertificates server, client;
    static final List<String> seen = new CopyOnWriteArrayList<>();

    public static void main(String[] a) throws Exception {
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem"))) + new String(Files.readAllBytes(Paths.get("held.key"))));
        server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        client = new HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate()).build();
        for (String route : new String[] {"direct-http", "direct-https-h1", "direct-https-h2", "proxy-http", "proxy-http-407", "proxy-https", "proxy-https-h2"}) {
            for (String how : new String[] {"header", "caller-add"}) run(route, how);
        }
        System.exit(0);
    }

    static Interceptor recorder(String tag) {
        return chain -> {
            Route r = chain.connection().route();
            seen.add(tag + ":" + chain.request().method() + "/" + r.proxy().type() + "/tunnel=" + r.requiresTunnel() + "/PA=" + (chain.request().header("Proxy-Authorization") != null));
            return chain.proceed(chain.request());
        };
    }

    static Interceptor strip() {
        return chain -> {
            Route r = chain.connection().route();
            Request req = chain.request();
            if ((Boolean.getBoolean("tunnelOnly") ? r.requiresTunnel() : (r.proxy().type() != Proxy.Type.HTTP || r.requiresTunnel())) && req.header("Proxy-Authorization") != null)
                req = req.newBuilder().removeHeader("Proxy-Authorization").build();
            return chain.proceed(req);
        };
    }

    static void run(String route, String how) throws Exception {
        seen.clear();
        MockWebServer srv = new MockWebServer();
        boolean viaProxy = route.startsWith("proxy");
        boolean https = route.contains("https");
        boolean h2 = route.endsWith("h2");
        if (https) srv.useHttps(server.sslSocketFactory());
        if (h2) srv.setProtocols(Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1));
        srv.start();
        if (viaProxy && https) srv.enqueue(new MockResponse.Builder().inTunnel().build());
        if (route.equals("proxy-http-407")) srv.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\"").build());
        srv.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        InetSocketAddress pa = new InetSocketAddress("localhost", srv.getPort());
        OkHttpClient.Builder b = new OkHttpClient.Builder()
            .proxy(viaProxy ? new Proxy(Proxy.Type.HTTP, pa) : Proxy.NO_PROXY)
            .sslSocketFactory(client.sslSocketFactory(), client.trustManager())
            .followRedirects(false).retryOnConnectionFailure(false)
            .protocols(h2 ? Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1) : Arrays.asList(Protocol.HTTP_1_1))
            .proxyAuthenticator((rt, resp) -> {
                boolean connect = resp.request().method().equals("CONNECT");
                boolean plain = rt != null && !rt.requiresTunnel();
                if (!(connect || plain)) return null;
                if (resp.request().header("Proxy-Authorization") != null && !connect) return null;
                return resp.request().newBuilder().header("Proxy-Authorization", Credentials.basic("pu", "pp")).build();
            });
        b.addNetworkInterceptor(recorder("first"));
        if (how.equals("caller-add")) b.addNetworkInterceptor(c -> c.proceed(c.request().newBuilder().header("Proxy-Authorization", "Bearer CALLER-ADDED").build()));
        OkHttpClient byo = b.build();
        // the derived client, as SD-31 derives it: the strip interceptor appended last
        OkHttpClient derived = byo.newBuilder().addNetworkInterceptor(strip()).addNetworkInterceptor(recorder("after")).build();
        String url = viaProxy ? (https ? "https://localhost:4443/x" : "http://origin.invalid/x") : (https ? "https://localhost:" + srv.getPort() + "/x" : "http://localhost:" + srv.getPort() + "/x");
        Request.Builder rb = new Request.Builder().url(url);
        if (how.equals("header")) rb.header("Proxy-Authorization", "Bearer CALLER-SET");
        String outcome;
        try (okhttp3.Response r = derived.newCall(rb.build()).execute()) { outcome = r.code() + "/" + r.protocol(); }
        catch (Exception e) { outcome = "failed: " + e; }
        StringBuilder sb = new StringBuilder();
        for (int i = 0, n = srv.getRequestCount(); i < n; i++) {
            RecordedRequest rr = srv.takeRequest();
            String line = rr.getRequestLine();
            String role = line.startsWith("CONNECT") ? "CONNECT" : (viaProxy && !https ? "proxy" : "origin");
            sb.append(" | ").append(role).append(" PA=").append(rr.getHeaders().get("Proxy-Authorization"));
        }
        System.out.printf("%-16s %-10s %-14s%s%n     interceptors saw: %s%n", route, how, outcome, sb, seen);
        srv.close();
    }
}
