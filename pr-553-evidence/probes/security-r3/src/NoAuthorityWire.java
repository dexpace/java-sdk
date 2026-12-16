import java.net.*;
import mockwebserver3.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

/** An http URL with no authority whose path holds userinfo: what reaches the wire, and what the JDK transport says. */
public class NoAuthorityWire {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        MockWebServer s = new MockWebServer(); s.start();
        s.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        String spec = "http:/user:S3CR3T@localhost:" + s.getPort() + "/p";
        Request req = Request.builder().url(spec).get().build();
        try (OkHttpTransport t = OkHttpTransport.builder().build(); Response r = t.execute(req)) {
            System.out.println("okhttp status=" + r.getStatus().getCode());
        } catch (Exception e) { System.out.println("okhttp failed: " + e); }
        if (s.getRequestCount() > 0) {
            RecordedRequest rr = s.takeRequest();
            String all = rr.getRequestLine() + "\n" + rr.getHeaders();
            System.out.println("recorded: " + rr.getRequestLine() + " secretOnWire=" + all.contains("S3CR3T") + " Authorization=" + rr.getHeaders().get("Authorization"));
        }
        try (JdkHttpTransport t = JdkHttpTransport.builder().build(); Response r = t.execute(req)) {
            System.out.println("jdk status=" + r.getStatus().getCode());
        } catch (Throwable e) {
            StringBuilder chain = new StringBuilder();
            for (Throwable c = e; c != null; c = c.getCause()) chain.append(" | ").append(c);
            System.out.println("jdk failed" + chain + " secretInChain=" + chain.toString().contains("S3CR3T"));
        }
        s.close();
        System.exit(0);
    }
}
