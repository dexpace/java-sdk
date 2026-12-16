import java.net.*;
import mockwebserver3.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.util.ProxyOptions;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

public class JdkManaged {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        MockWebServer s = new MockWebServer(); s.start();
        s.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        s.enqueue(new MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"api\"").body("no").build());
        ProxyOptions po = new ProxyOptions(ProxyOptions.Type.HTTP, new InetSocketAddress("proxy.invalid", 3128), java.util.Collections.singletonList("localhost"), "proxy-user", "proxy-password");
        JdkHttpTransport t = JdkHttpTransport.builder().proxy(po).build();
        for (int i = 0; i < 2; i++) {
            Request req = Request.builder().url("http://localhost:" + s.getPort() + "/x" + i).get().setHeader("Authorization", "Bearer from-auth-plugin").build();
            try (Response r = t.execute(req)) { System.out.println("call " + i + ": status=" + r.getStatus().getCode()); }
            catch (Exception e) { System.out.println("call " + i + ": " + e); }
            RecordedRequest rr = s.takeRequest();
            System.out.println("   server saw " + rr.getTarget() + " Authorization=" + rr.getHeaders().get("Authorization"));
        }
        s.close();
        System.exit(0);
    }
}
