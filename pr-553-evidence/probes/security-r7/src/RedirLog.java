import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.steps.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import mockwebserver3.*;
import java.util.concurrent.TimeUnit;

/** a204323's DefaultRedirectStep: which Location values reach the log raw, and which are followed (logged redacted, if at all). */
public class RedirLog {
  public static void main(String[] a) throws Exception {
    MockWebServer s = new MockWebServer();
    s.start();
    String b = "http://localhost:" + s.getPort();
    for (String loc : new String[] {"/a b?api_key=S3CR3T", "///h/p?api_key=S3CR3T", "//?api_key=S3CR3T", "////h/p?api_key=S3CR3T", "/ok?api_key=S3CR3T"}) {
      HttpClient t = OkHttpTransport.create(new okhttp3.OkHttpClient.Builder().followRedirects(false).build());
      HttpPipeline p = new HttpPipelineBuilder(t).append(new DefaultRedirectStep()).build();
      s.enqueue(new MockResponse.Builder().code(302).addHeader("Location", loc).build());
      s.enqueue(new MockResponse.Builder().code(200).body("ok").build());
      String out;
      try (Response r = p.send(Request.Companion.get(b + "/v1/items?page=1"))) { out = "status=" + r.getStatus().getCode(); }
      catch (Exception e) { out = "EX " + e; }
      RecordedRequest r1 = s.takeRequest(2, TimeUnit.SECONDS);
      RecordedRequest r2 = s.takeRequest(500, TimeUnit.MILLISECONDS);
      System.out.println("RESULT LOC [" + loc + "]: " + out + " second=" + (r2 == null ? "none" : r2.getTarget()));
      if (r2 == null) { try { new java.net.URL(b + "/drain").openStream().close(); } catch (Exception e) {} s.takeRequest(500, TimeUnit.MILLISECONDS); }
    }
    s.close();
    System.exit(0);
  }
}
