import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import mockwebserver3.*;
import java.net.URL;
import java.util.concurrent.TimeUnit;

/** The hop SD-59's function would build from an empty-authority Location (URL(base, ref)), sent through each a204323 transport. */
public class HopEmpty {
  public static void main(String[] a) throws Exception {
    MockWebServer s = new MockWebServer();
    s.start();
    String base = "http://other.invalid/v1/items?page=1";
    for (String loc : new String[] {"///localhost:" + s.getPort() + "/p", "//"}) {
      URL hop = new URL(new URL(base), loc);
      for (String tname : new String[]{"okhttp", "jdk"}) {
        HttpClient t = tname.equals("okhttp")
          ? OkHttpTransport.create(new okhttp3.OkHttpClient.Builder().followRedirects(false).build())
          : JdkHttpTransport.create(java.net.http.HttpClient.newBuilder().build());
        s.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        String out;
        try (Response r = t.execute(Request.Companion.get(hop.toExternalForm()))) { out = "status=" + r.getStatus().getCode(); }
        catch (Throwable e) { out = "EX " + e.getClass().getName() + ": " + e.getMessage(); }
        RecordedRequest r1 = s.takeRequest(500, TimeUnit.MILLISECONDS);
        System.out.println("LOC [" + loc + "] hop=" + hop.toExternalForm() + " authority='" + hop.getAuthority() + "' " + tname + ": " + out + " server saw=" + (r1 == null ? "none" : r1.getTarget()));
        if (r1 == null) { try { new java.net.URL("http://localhost:" + s.getPort() + "/drain").openStream().close(); } catch (Exception e) {} s.takeRequest(500, TimeUnit.MILLISECONDS); }
      }
    }
    s.close();
    System.exit(0);
  }
}
