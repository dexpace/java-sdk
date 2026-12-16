import mockwebserver3.*;
import java.net.*;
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

/**
 * At a204323: for each host spelling, what each reference transport does with
 * (D) a direct send, (R) a 302 Location to it through DefaultRedirectStep, (P) a rel=next link to it.
 * Two set-ups per transport: "dns" (OkHttp resolves every name to loopback; the JDK uses the system resolver)
 * and "proxy" (both send through an HTTP proxy, the server itself, which records the absolute-form target and Host).
 */
public class Hosts8 {
  static MockWebServer A, P;

  static HttpClient transport(String name, boolean viaProxy) {
    if (name.equals("okhttp")) {
      okhttp3.OkHttpClient.Builder b = new okhttp3.OkHttpClient.Builder().followRedirects(false)
          .callTimeout(java.time.Duration.ofSeconds(5));
      if (viaProxy) b.proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", P.getPort())));
      else b.dns(h -> Collections.singletonList(InetAddress.getLoopbackAddress()));
      return OkHttpTransport.create(b.build());
    }
    java.net.http.HttpClient.Builder b = java.net.http.HttpClient.newBuilder()
        .followRedirects(java.net.http.HttpClient.Redirect.NEVER).connectTimeout(java.time.Duration.ofSeconds(3));
    if (viaProxy) b.proxy(ProxySelector.of(new InetSocketAddress("127.0.0.1", P.getPort())));
    return JdkHttpTransport.create(b.build());
  }

  static String rec(MockWebServer s) throws Exception {
    RecordedRequest r = s.takeRequest(400, TimeUnit.MILLISECONDS);
    if (r == null) return "-";
    return r.getRequestLine() + " Host=" + r.getHeaders().get("Host");
  }

  static String ex(Throwable e) {
    String m = String.valueOf(e.getMessage());
    if (m.length() > 90) m = m.substring(0, 90) + "...";
    return "EX " + e.getClass().getSimpleName() + ": " + m;
  }

  static void fresh() throws Exception {
    if (A != null) { A.close(); P.close(); }
    A = new MockWebServer(); A.start(PORT);
    P = new MockWebServer(); P.start();
    ((QueueDispatcher) A.getDispatcher()).setFailFast(new MockResponse.Builder().code(299).body("[]").build());
    ((QueueDispatcher) P.getDispatcher()).setFailFast(new MockResponse.Builder().code(298).body("[]").build());
  }
  static int PORT;

  public static void main(String[] args) throws Exception {
    try (java.net.ServerSocket ss = new java.net.ServerSocket(0)) { PORT = ss.getLocalPort(); }
    fresh();
    String label64 = "a".repeat(64);
    String[] hosts = args.length > 0 ? args : new String[]{ "my_host", "ex%61mple.com", "bücher.example", "a.1b", "[fe80::1%25lo]", label64 + ".example", "localhost" };
    String base = "http://localhost:" + PORT + "/v1/items?page=1";
    for (String h : hosts) {
      String target = "http://" + h.replace("LABEL64", label64) + ":" + PORT + "/p2";
      String urlHost, uriHost, okHost;
      try { urlHost = new URL(target).getHost(); } catch (Exception e) { urlHost = ex(e); }
      try { uriHost = String.valueOf(new URI(target).getHost()); } catch (Exception e) { uriHost = ex(e); }
      try { okHost = okhttp3.HttpUrl.get(target).host(); } catch (Exception e) { okHost = ex(e); }
      System.out.println("== " + target);
      System.out.println("   URL.host=" + urlHost + " | URI.host=" + uriHost + " | HttpUrl.host=" + okHost);
      for (String tn : new String[]{"okhttp", "jdk"}) {
        for (boolean viaProxy : Boolean.getBoolean("noproxy") ? new boolean[]{false} : new boolean[]{false, true}) {
          fresh();
          String setup = tn + (viaProxy ? "/proxy" : "/dns");
          // (D) direct
          String d;
          try (Response r = new HttpPipelineBuilder(transport(tn, viaProxy)).build().send(Request.Companion.get(target))) {
            d = "status=" + r.getStatus().getCode();
          } catch (Throwable e) { d = ex(e); }
          d += " A[" + rec(A) + "] P[" + rec(P) + "]";
          // (R) redirect
          String rr;
          MockWebServer rs = viaProxy ? P : A;
          rs.enqueue(new MockResponse.Builder().code(302).addHeaderLenient("Location", target).build());
          HttpPipeline p = new HttpPipelineBuilder(transport(tn, viaProxy)).append(new DefaultRedirectStep()).build();
          String firstUrl = viaProxy ? "http://first.example/v1/items?page=1" : base;
          try (Response r = p.send(Request.Companion.get(firstUrl))) { rr = "status=" + r.getStatus().getCode(); }
          catch (Throwable e) { rr = ex(e); }
          rr += " first[" + rec(rs) + "] hop[" + rec(rs) + "]";
          // (P) paginator next link (strategy as at a204323, sent by the same transport)
          String pg;
          HttpClient t = transport(tn, viaProxy);
          MockWebServer srv = viaProxy ? P : A;
          srv.enqueue(new MockResponse.Builder().code(200).addHeaderLenient("Link", "<" + target + ">; rel=\"next\"").body("[]").build());
          Request first = Request.Companion.get(viaProxy ? "http://first.example/v1/items?page=1" : base);
          LinkHeaderPaginationStrategy<String> st = new LinkHeaderPaginationStrategy<>(r -> Collections.emptyList());
          Request next = null;
          try (Response r = t.execute(first)) { next = st.parse(r, first).getNextRequest(); } catch (Throwable e) { pg = ex(e); }
          srv.takeRequest(400, TimeUnit.MILLISECONDS);
          if (next == null) pg = "next=null (stream ends)";
          else {
            try (Response r = t.execute(next)) { pg = "status=" + r.getStatus().getCode(); } catch (Throwable e) { pg = ex(e); }
            pg += " page2[" + rec(srv) + "]";
          }
          System.out.println("   " + setup + "  D: " + d);
          System.out.println("   " + setup + "  R: " + rr);
          System.out.println("   " + setup + "  P: " + pg);
        }
      }
    }
    A.close(); P.close();
    System.exit(0);
  }
}
