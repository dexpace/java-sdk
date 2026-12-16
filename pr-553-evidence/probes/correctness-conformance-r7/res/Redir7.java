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
public class Redir7 {
  public static void main(String[] a) throws Exception {
    MockWebServer A = new MockWebServer(); A.start(); ((mockwebserver3.QueueDispatcher) A.getDispatcher()).setFailFast(new MockResponse.Builder().code(299).body("ff").build());
    MockWebServer B = new MockWebServer(); B.start(); ((mockwebserver3.QueueDispatcher) B.getDispatcher()).setFailFast(new MockResponse.Builder().code(298).body("ff").build());
    String hA = "localhost:" + A.getPort(), hB = "127.0.0.1:" + B.getPort();
    String[] locs = { "http://my_host:" + A.getPort() + "/p2", "http://\u0131bm.example:" + A.getPort() + "/p2", "http://ex%61mple.com:" + A.getPort() + "/p2", "http://localhost:65536/p2", "http://localhost:0/p2" };
    String base = "http://" + hA + "/v1/items?page=1";
    for (String loc : locs) {
      String urlRes, uriRes;
      try { URL u = new URL(new URL(base), loc); urlRes = u.toExternalForm() + " host=" + u.getHost(); } catch (Exception e) { urlRes = "EX " + e; }
      try { URI u = new URI(base).resolve(loc); uriRes = u + " host=" + u.getHost(); } catch (Exception e) { uriRes = "EX " + e; }
      System.out.println("LOC [" + loc + "] URL=" + urlRes + " URI=" + uriRes);
      for (String tname : new String[]{"okhttp", "jdk"}) {
        HttpClient t = tname.equals("okhttp")
          ? OkHttpTransport.create(new okhttp3.OkHttpClient.Builder().followRedirects(false).dns(h -> java.util.Collections.singletonList(java.net.InetAddress.getLoopbackAddress())).callTimeout(java.time.Duration.ofSeconds(5)).build())
          : JdkHttpTransport.create(java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NEVER).connectTimeout(java.time.Duration.ofSeconds(3)).build());
        HttpPipeline p = new HttpPipelineBuilder(t).append(new DefaultRedirectStep()).build();
        A.enqueue(new MockResponse.Builder().code(302).addHeaderLenient("Location", loc).build());
        String out;
        try (Response r = p.send(Request.Companion.get(base))) { out = "status=" + r.getStatus().getCode(); } catch (Exception e) { out = "EX " + e; }
        RecordedRequest a1 = A.takeRequest(1, TimeUnit.SECONDS), a2 = A.takeRequest(300, TimeUnit.MILLISECONDS), b1 = B.takeRequest(300, TimeUnit.MILLISECONDS);
        System.out.println("   " + tname + ": " + out + " A1=" + (a1 == null ? null : a1.getTarget()) + " A2=" + (a2 == null ? null : a2.getTarget()) + " B=" + (b1 == null ? null : b1.getTarget()));
      }
    }
    A.close(); B.close();
  }
}

