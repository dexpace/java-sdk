import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
public class Direct8 {
  public static void main(String[] a) throws Exception {
    String l64 = new String(new char[64]).replace('\0', 'a');
    String[] us = { "http://my_host.invalid:8080/", "http://ex%61mple.invalid:8080/", "http://bücher.invalid:8080/",
      "http://[fe80::1%25lo]:8080/", "http://" + l64 + ".invalid:8080/", "http://localhost:65536/" };
    for (String tn : new String[]{"okhttp", "jdk"}) {
      HttpClient t = tn.equals("okhttp") ? OkHttpTransport.create(new okhttp3.OkHttpClient.Builder().followRedirects(false).build())
          : JdkHttpTransport.create(java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build());
      for (String u : us) {
        long t0 = System.nanoTime(); String out;
        try (Response r = t.execute(Request.Companion.get(u))) { out = "status=" + r.getStatus().getCode(); }
        catch (Throwable e) { out = e.getClass().getSimpleName() + (e.getCause() != null ? " cause=" + e.getCause().getClass().getSimpleName() : ""); }
        System.out.println(tn + " " + u.replace(l64, "<64a>") + " -> " + out + " (" + (System.nanoTime() - t0) / 1000000 + " ms)");
      }
    }
    System.exit(0);
  }
}
