import java.net.*;
import java.util.*;
import mockwebserver3.*;
import okhttp3.*;

/** M17 over an h2c (prior knowledge) tunnel: does OkHttp 5.0.0 hand an origin's in-tunnel 407 to proxyAuthenticator, and does SD-31's gate (CONNECT or !requiresTunnel) refuse it? */
public class H2cTunnel407 {
    public static void main(String[] a) throws Exception {
        for (String mode : new String[] {"answer-every-407", "sd31-gate"}) run(mode);
        System.exit(0);
    }
    static void run(String mode) throws Exception {
        MockWebServer srv = new MockWebServer();
        srv.setProtocols(Arrays.asList(Protocol.H2_PRIOR_KNOWLEDGE));
        srv.start();
        srv.enqueue(new MockResponse.Builder().inTunnel().build());
        srv.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"o\"").build());
        srv.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        List<String> asked = new ArrayList<>();
        OkHttpClient c = new OkHttpClient.Builder()
            .proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("localhost", srv.getPort())))
            .protocols(Arrays.asList(Protocol.H2_PRIOR_KNOWLEDGE))
            .followRedirects(false).retryOnConnectionFailure(false)
            .proxyAuthenticator((rt, resp) -> {
                boolean connect = resp.request().method().equals("CONNECT");
                asked.add(resp.request().method() + "/tunnel=" + (rt == null ? "?" : rt.requiresTunnel()));
                if (mode.equals("sd31-gate") && !(connect || (rt != null && !rt.requiresTunnel()))) return null;
                if (resp.request().header("Proxy-Authorization") != null) return null;
                return resp.request().newBuilder().header("Proxy-Authorization", Credentials.basic("pu", "pp")).build();
            }).build();
        String outcome;
        try (okhttp3.Response r = c.newCall(new Request.Builder().url("http://origin.invalid/x").build()).execute()) { outcome = r.code() + "/" + r.protocol(); }
        catch (Exception e) { outcome = "failed: " + e; }
        StringBuilder sb = new StringBuilder();
        for (int i = 0, n = srv.getRequestCount(); i < n; i++) { RecordedRequest rr = srv.takeRequest(); sb.append(" | ").append(rr.getRequestLine()).append(" PA=").append(rr.getHeaders().get("Proxy-Authorization")); }
        System.out.printf("%-18s %-22s asked=%s%s%n", mode, outcome, asked, sb);
        srv.close();
    }
}
