import mockwebserver3.*;
import java.util.concurrent.TimeUnit;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
public class UI2 { public static void main(String[] a) throws Exception {
  MockWebServer s = new MockWebServer(); s.start();
  for (int i = 0; i < 2; i++) {
    s.enqueue(new MockResponse.Builder().code(200).build());
    String u = "http://u:planted@localhost:" + s.getPort() + "/p";
    try (Response r = (i == 0 ? (org.dexpace.sdk.core.client.HttpClient) JdkHttpTransport.builder().build() : OkHttpTransport.builder().build()).execute(Request.Companion.get(u))) {
      System.out.println((i == 0 ? "jdk" : "okhttp") + " status=" + r.getStatus().getCode());
    } catch (Throwable e) { System.out.println((i == 0 ? "jdk" : "okhttp") + " EX " + e); }
    RecordedRequest rr = s.takeRequest(1, TimeUnit.SECONDS);
    System.out.println("  server: " + (rr == null ? "none" : rr.getRequestLine() + " auth=" + rr.getHeaders().get("Authorization")));
    if (rr == null) { s.close(); s = new MockWebServer(); s.start(); }
  }
  System.exit(0);
}}
