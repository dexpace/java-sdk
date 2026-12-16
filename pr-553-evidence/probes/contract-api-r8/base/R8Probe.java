import mockwebserver3.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.steps.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.pagination.*;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;

/** a204323: Redirect and the paginator on the inputs round 7 newly refuses (empty authority, port 0). */
public class R8Probe {
  static HttpClient transport(String tn) {
    return tn.equals("okhttp")
      ? OkHttpTransport.create(new okhttp3.OkHttpClient.Builder().followRedirects(false).callTimeout(java.time.Duration.ofSeconds(5)).build())
      : JdkHttpTransport.create(java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NEVER).connectTimeout(java.time.Duration.ofSeconds(3)).build());
  }
  public static void main(String[] a) throws Exception {
    String[] refs = {"////h/p", "//?page=2", "///h/p", "//", "http://localhost:0/p2"};
    for (String ref : refs) {
      for (String tn : new String[]{"okhttp", "jdk"}) {
        MockWebServer s = new MockWebServer(); s.start();
        ((QueueDispatcher) s.getDispatcher()).setFailFast(new MockResponse.Builder().code(299).body("ff").build());
        String base = "http://localhost:" + s.getPort() + "/v1/items?page=1";
        // Redirect
        HttpPipeline p = new HttpPipelineBuilder(transport(tn)).append(new DefaultRedirectStep()).build();
        s.enqueue(new MockResponse.Builder().code(302).addHeaderLenient("Location", ref).build());
        String out;
        try (Response r = p.send(Request.Companion.get(base))) { out = "status=" + r.getStatus().getCode(); } catch (Exception e) { out = "EX " + e; }
        RecordedRequest r1 = s.takeRequest(1, TimeUnit.SECONDS), r2 = s.takeRequest(300, TimeUnit.MILLISECONDS);
        System.out.println("REDIRECT " + tn + " Location [" + ref + "]: " + out + " second=" + (r2 == null ? null : r2.getTarget()));
        // Paginator's resolution, then the transport
        HttpClient t = transport(tn);
        s.enqueue(new MockResponse.Builder().code(200).addHeaderLenient("Link", "<" + ref + ">; rel=\"next\"").body("[]").build());
        Request first = Request.Companion.get(base);
        LinkHeaderPaginationStrategy<String> st = new LinkHeaderPaginationStrategy<>(x -> Collections.emptyList());
        Request next;
        try (Response r = t.execute(first)) { next = st.parse(r, first).getNextRequest(); }
        s.takeRequest(1, TimeUnit.SECONDS);
        if (next == null) { System.out.println("PAGINATOR " + tn + " <" + ref + ">: next=null (stream ends)"); s.close(); continue; }
        try (Response r3 = t.execute(next)) { out = "status=" + r3.getStatus().getCode(); } catch (Exception e) { out = "EX " + e; }
        RecordedRequest w = s.takeRequest(1, TimeUnit.SECONDS);
        System.out.println("PAGINATOR " + tn + " <" + ref + ">: next.url=" + next.getUrl() + " " + out + " wire=" + (w == null ? null : w.getTarget()));
        s.close();
      }
    }
    System.exit(0);
  }
}
