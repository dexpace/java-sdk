import mockwebserver3.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.pagination.*;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
public class Pg2 { public static void main(String[] a) throws Exception {
  MockWebServer s = new MockWebServer(); s.start();
  for (String link : new String[]{"<not a url>; rel=\"next\"", "<../../../x>; rel=\"next\""}) {
   for (int i = 0; i < 2; i++) {
    org.dexpace.sdk.core.client.HttpClient t = i == 0 ? JdkHttpTransport.builder().build() : OkHttpTransport.builder().build();
    s.enqueue(new MockResponse.Builder().code(200).addHeader("Link", link).body("[]").build());
    s.enqueue(new MockResponse.Builder().code(200).body("[]").build());
    Request first = Request.Companion.get("http://localhost:" + s.getPort() + "/v1/items?page=1");
    LinkHeaderPaginationStrategy<String> st = new LinkHeaderPaginationStrategy<>(r -> Collections.emptyList());
    Request next;
    try (Response r = t.execute(first)) { next = st.parse(r, first).getNextRequest(); }
    String ex = null; if (next == null) { System.out.println((i == 0 ? "jdk" : "okhttp") + " link=" + link + " next=null (stream ends)"); s.takeRequest(1, TimeUnit.SECONDS); s.enqueue(new MockResponse.Builder().build()); continue; }
    try (Response r2 = t.execute(next)) { } catch (Exception e) { ex = e.toString(); System.out.println((i == 0 ? "jdk" : "okhttp") + " link=" + link + " next.url=" + next.getUrl() + " EX " + ex); s.takeRequest(1, TimeUnit.SECONDS); continue; }
    s.takeRequest(1, TimeUnit.SECONDS);
    System.out.println((i == 0 ? "jdk" : "okhttp") + " link=" + link + " next.url=" + next.getUrl() + " wire=" + s.takeRequest(1, TimeUnit.SECONDS).getTarget());
   }
  }
  s.close(); System.exit(0);
}}
