import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
public class M16 {
  public static void main(String[] a) throws Exception {
    JdkHttpTransport t = JdkHttpTransport.create(java.net.http.HttpClient.newHttpClient());
    for (String u : new String[] {"https://localhost:1/search?q=a b&api_key=planted", "https://ıbm.example/x?api_key=planted"}) {
      try { t.execute(Request.Companion.get(u)).close(); System.out.println(u + " -> sent"); }
      catch (Throwable e) { System.out.println("[" + u + "] -> " + e.getClass().getName() + ": " + e.getMessage()); }
    }
    System.exit(0);
  }
}
