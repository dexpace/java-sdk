import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.steps.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import mockwebserver3.*;
import java.net.*;
import java.util.concurrent.TimeUnit;

public class Redir {
  public static void main(String[] a) throws Exception {
    MockWebServer s = new MockWebServer();
    s.start();
    String b = "http://localhost:" + s.getPort();
    String[] locs = {
      "?page=2", "/v1/../v2/items", "../v2/items", "./x/../y",
      b + "/v1/../v2/items", b + "/v1/%2e%2e/v2/items", b + "/v1/./items",
      "//localhost:" + s.getPort() + "/a/./b/../c", "", "#frag",
      "http://user:pass@localhost:" + s.getPort() + "/ui"
    };
    String base = b + "/v1/items?page=1";
    for (String loc : locs) {
      String urlRes, uriRes;
      try { urlRes = new URL(new URL(base), loc).toExternalForm(); } catch (Exception e) { urlRes = "EX " + e; }
      try { uriRes = new URI(base).resolve(loc).toString(); } catch (Exception e) { uriRes = "EX " + e; }
      System.out.println("LOC [" + loc.replace(b, "B") + "]  URL(base,ref)=" + urlRes.replace(b, "B") + "  URI.resolve=" + uriRes.replace(b, "B"));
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
        System.out.println("   " + tname + ": " + out + " first=" + (r1 == null ? null : r1.getTarget()) + " second=" + (r2 == null ? "none" : r2.getTarget() + " auth=" + r2.getHeaders().get("Authorization")));
        if (r2 == null) { /* drain unused 200 */ }
        // drain leftover queued responses by resetting server queue: restart not needed; consume via dummy request if unused
        if (r2 == null) { try { new java.net.URL(b + "/drain").openStream().close(); } catch (Exception e) {} s.takeRequest(500, TimeUnit.MILLISECONDS); }
      }
    }
    s.close();
  }
}
