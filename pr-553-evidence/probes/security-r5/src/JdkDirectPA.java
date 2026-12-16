import java.net.*;
import java.net.http.*;
import mockwebserver3.*;

/** Does any JDK setting let a caller-set Proxy-Authorization reach an origin on a direct route? */
public class JdkDirectPA {
    public static void main(String[] a) throws Exception {
        System.out.println("java " + System.getProperty("java.version") + " allowRestrictedHeaders=" + System.getProperty("jdk.httpclient.allowRestrictedHeaders"));
        MockWebServer srv = new MockWebServer();
        srv.start();
        srv.enqueue(new MockResponse.Builder().code(200).build());
        HttpClient c = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
        String outcome;
        try {
            HttpResponse<Void> r = c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + srv.getPort() + "/x")).header("Proxy-Authorization", "Bearer GATEWAY-TOKEN").build(), HttpResponse.BodyHandlers.discarding());
            outcome = "status=" + r.statusCode();
        } catch (Exception e) { outcome = "failed " + e; }
        String got = srv.getRequestCount() > 0 ? srv.takeRequest().getHeaders().get("Proxy-Authorization") : "no request";
        System.out.println(outcome + " origin's Proxy-Authorization=" + got);
        srv.close();
        System.exit(0);
    }
}
