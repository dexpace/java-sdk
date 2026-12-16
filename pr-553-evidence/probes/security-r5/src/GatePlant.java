import java.net.*;
import java.nio.file.*;
import java.util.*;
import mockwebserver3.*;
import okhttp3.*;
import okhttp3.tls.*;

/**
 * §10.6's plant "answer every 407" on OkHttp's proxyAuthenticator, with and without SD-31's Proxy-Authorization network
 * interceptor: the origin answers 407 inside the tunnel, then 200. What does §10.3's in-tunnel 407 row observe?
 */
public class GatePlant {
    public static void main(String[] a) throws Exception {
        HeldCertificate cert = HeldCertificate.decode(new String(Files.readAllBytes(Paths.get("held.pem"))) + new String(Files.readAllBytes(Paths.get("held.key"))));
        HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        HandshakeCertificates client = new HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate()).build();
        for (String gate : new String[] {"gated", "answer-every-407"}) for (boolean icpt : new boolean[] {true, false}) for (boolean always407 : new boolean[] {false, true}) {
            MockWebServer srv = new MockWebServer();
            srv.useHttps(server.sslSocketFactory());
            srv.start();
            srv.enqueue(new MockResponse.Builder().inTunnel().build());
            int n = always407 ? 25 : 1;
            for (int i = 0; i < n; i++) srv.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"origin\"").build());
            srv.enqueue(new MockResponse.Builder().code(200).body("ok").build());
            OkHttpClient.Builder b = new OkHttpClient.Builder()
                .proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("localhost", srv.getPort())))
                .sslSocketFactory(client.sslSocketFactory(), client.trustManager())
                .followRedirects(false).retryOnConnectionFailure(false)
                .proxyAuthenticator((rt, resp) -> {
                    if (gate.equals("gated") && !resp.request().method().equals("CONNECT") && (rt == null || rt.requiresTunnel())) return null;
                    // the managed lambda's logic (a204323): give up when the request already carried them
                    if (resp.request().header("Proxy-Authorization") != null && !resp.request().method().equals("CONNECT")) return null;
                    return resp.request().newBuilder().header("Proxy-Authorization", Credentials.basic("proxy-user", "proxy-password")).build();
                });
            if (icpt) b.addNetworkInterceptor(chain -> {
                Route r = chain.connection().route();
                Request req = chain.request();
                if (r.proxy().type() != Proxy.Type.HTTP || r.requiresTunnel()) req = req.newBuilder().removeHeader("Proxy-Authorization").build();
                return chain.proceed(req);
            });
            String outcome;
            try (okhttp3.Response r = b.build().newCall(new Request.Builder().url("https://localhost:4443/x").build()).execute()) { outcome = "status=" + r.code(); }
            catch (Exception e) { outcome = "failed " + e; }
            StringBuilder sb = new StringBuilder();
            int inTunnel = 0, withCreds = 0;
            for (int i = 0, k = srv.getRequestCount(); i < k; i++) {
                RecordedRequest rr = srv.takeRequest();
                if (rr.getRequestLine().startsWith("CONNECT")) continue;
                inTunnel++;
                if (rr.getHeaders().get("Proxy-Authorization") != null) withCreds++;
            }
            System.out.printf("%-17s interceptor=%-5s origin407=%-6s %-60s in-tunnel requests=%d, carrying the proxy credentials=%d%n", gate, icpt, always407 ? "always" : "once", outcome, inTunnel, withCreds);
            srv.close();
        }
        System.exit(0);
    }
}
