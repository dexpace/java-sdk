import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import mockwebserver3.*;
import okhttp3.*;

/** SD-31's interceptor rule (strip when route.requiresTunnel()) on HTTP/2 prior-knowledge routes: direct and through an HTTP proxy. */
public class H2cRoutes {
    static final List<String> seen = new CopyOnWriteArrayList<>();
    public static void main(String[] a) throws Exception {
        for (boolean viaProxy : new boolean[] {false, true}) run(viaProxy);
        System.exit(0);
    }
    static void run(boolean viaProxy) throws Exception {
        seen.clear();
        MockWebServer srv = new MockWebServer();
        srv.setProtocols(Arrays.asList(Protocol.H2_PRIOR_KNOWLEDGE));
        srv.start();
        if (viaProxy) srv.enqueue(new MockResponse.Builder().inTunnel().build());
        srv.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        OkHttpClient c = new OkHttpClient.Builder()
            .proxy(viaProxy ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("localhost", srv.getPort())) : Proxy.NO_PROXY)
            .protocols(Arrays.asList(Protocol.H2_PRIOR_KNOWLEDGE))
            .followRedirects(false).retryOnConnectionFailure(false)
            .addNetworkInterceptor(chain -> {
                Route r = chain.connection().route();
                Request req = chain.request();
                seen.add("before:" + r.proxy().type() + "/tunnel=" + r.requiresTunnel() + "/PA=" + (req.header("Proxy-Authorization") != null));
                if (r.requiresTunnel()) req = req.newBuilder().removeHeader("Proxy-Authorization").build();
                return chain.proceed(req);
            }).build();
        String url = viaProxy ? "http://origin.invalid/x" : "http://localhost:" + srv.getPort() + "/x";
        String outcome;
        try (okhttp3.Response r = c.newCall(new Request.Builder().url(url).header("Proxy-Authorization", "Bearer CALLER-SET").build()).execute()) {
            outcome = r.code() + "/" + r.protocol();
        } catch (Exception e) { outcome = "failed: " + e; }
        StringBuilder sb = new StringBuilder();
        for (int i = 0, n = srv.getRequestCount(); i < n; i++) {
            RecordedRequest rr = srv.takeRequest();
            sb.append(" | ").append(rr.getRequestLine()).append(" PA=").append(rr.getHeaders().get("Proxy-Authorization"));
        }
        System.out.printf("h2c %-6s %-16s%s%n     saw: %s%n", viaProxy ? "proxy" : "direct", outcome, sb, seen);
        srv.close();
    }
}
