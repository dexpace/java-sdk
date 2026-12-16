import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.steps.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import mockwebserver3.*;
import java.util.concurrent.TimeUnit;

/** a204323's DefaultRedirectStep given an empty-authority Location, over each reference transport. */
public class RedirEmpty {
  public static void main(String[] a) throws Exception {
    MockWebServer s = new MockWebServer();
    s.start();
    String b = "http://localhost:" + s.getPort();
    String base = b + "/v1/items?page=1";
    for (String loc : new String[] {"//", "///evil.invalid/p", "//?x"}) {
      for (String tname : new String[]{"okhttp", "jdk"}) {
        HttpClient t = tname.equals("okhttp")
          ? OkHttpTransport.create(new okhttp3.OkHttpClient.Builder().followRedirects(false).build())
          : JdkHttpTransport.create(java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NEVER).build());
        HttpPipeline p = new HttpPipelineBuilder(t).append(new DefaultRedirectStep()).build();
        s.enqueue(new MockResponse.Builder().code(302).addHeader("Location", loc).build());
        s.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        String out;
        try (Response r = p.send(Request.Companion.get(base))) { out = "status=" + r.getStatus().getCode(); }
        catch (Exception e) { out = "EX " + e; }
        RecordedRequest r1 = s.takeRequest(2, TimeUnit.SECONDS);
        RecordedRequest r2 = s.takeRequest(500, TimeUnit.MILLISECONDS);
        System.out.println("LOC [" + loc + "] " + tname + ": " + out + " second=" + (r2 == null ? "none" : r2.getTarget()));
        if (r2 == null) { try { new java.net.URL(b + "/drain").openStream().close(); } catch (Exception e) {} s.takeRequest(500, TimeUnit.MILLISECONDS); }
      }
    }
    s.close();
    System.exit(0);
  }
}
