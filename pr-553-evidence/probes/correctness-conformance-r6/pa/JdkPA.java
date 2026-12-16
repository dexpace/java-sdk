import mockwebserver3.*;
import java.net.http.*;
import java.net.URI;
import java.util.concurrent.TimeUnit;
public class JdkPA {
  public static void main(String[] a) throws Exception {
    MockWebServer s = new MockWebServer(); s.start();
    s.enqueue(new MockResponse.Builder().body("ok").build());
    HttpClient c = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    String out;
    try {
      HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create(s.url("/d").toString())).header("Proxy-Authorization", "Bearer planted").build(), HttpResponse.BodyHandlers.ofString());
      out = "status=" + r.statusCode();
    } catch (Exception e) { out = "EX " + e; }
    RecordedRequest rr = s.takeRequest(2, TimeUnit.SECONDS);
    System.out.println(System.getProperty("java.version") + " allowRestricted=" + System.getProperty("jdk.httpclient.allowRestrictedHeaders") + " " + out + " origin PA=" + (rr == null ? "no request" : rr.getHeaders().get("Proxy-Authorization")));
    s.close();
  }
}
