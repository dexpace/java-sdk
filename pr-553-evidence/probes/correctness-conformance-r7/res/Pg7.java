import mockwebserver3.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.pagination.*;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
public class Pg7 { public static void main(String[] a) throws Exception {
  for (String link : new String[]{"<http://my_host:PORT/p2>; rel=\"next\"", "<http://localhost:65536/p2>; rel=\"next\""}) {
   for (int i = 0; i < 2; i++) {
    MockWebServer s = new MockWebServer(); s.start();
    ((QueueDispatcher) s.getDispatcher()).setFailFast(new MockResponse.Builder().code(200).body("[]").build());
    String tn = i == 0 ? "jdk" : "okhttp";
    org.dexpace.sdk.core.client.HttpClient t = i == 0 ? JdkHttpTransport.builder().build() : OkHttpTransport.create(new okhttp3.OkHttpClient.Builder().followRedirects(false).dns(h -> java.util.Collections.singletonList(java.net.InetAddress.getLoopbackAddress())).build());
    s.enqueue(new MockResponse.Builder().code(200).addHeader("Link", link.replace("PORT", String.valueOf(s.getPort()))).body("[]").build());
    Request first = Request.Companion.get("http://localhost:" + s.getPort() + "/v1/items?page=1");
    LinkHeaderPaginationStrategy<String> st = new LinkHeaderPaginationStrategy<>(r -> Collections.emptyList());
    Request next;
    try (Response r = t.execute(first)) { next = st.parse(r, first).getNextRequest(); }
    s.takeRequest(1, TimeUnit.SECONDS);
    if (next == null) { System.out.println(tn + " " + link + " -> next=null (stream ends)"); s.close(); continue; }
    String out;
    try (Response r2 = t.execute(next)) { out = "status=" + r2.getStatus().getCode(); } catch (Exception e) { out = "EX " + e; }
    RecordedRequest r2 = s.takeRequest(1, TimeUnit.SECONDS);
    System.out.println(tn + " " + link + " -> next.url=" + next.getUrl() + " " + out + " wire=" + (r2 == null ? null : r2.getTarget()));
    s.close();
   }
  }
  System.exit(0);
}}
