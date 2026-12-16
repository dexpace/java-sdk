import java.net.*;
public class Slash {
  public static void main(String[] a) throws Exception {
    URL base = new URL("http://localhost:8080/v1/items?page=1");
    for (String r : new String[]{"//", "///h/p", "//:9/x"}) {
      URL u = new URL(base, r);
      String ok; try { okhttp3.HttpUrl h = okhttp3.HttpUrl.get(u.toExternalForm()); ok = h.host() + ":" + h.port() + h.encodedPath(); } catch (Exception e) { ok = "IAE " + e.getMessage(); }
      String uri; try { URI x = new URI(u.toExternalForm()); uri = "host=" + x.getHost(); } catch (Exception e) { uri = "rejects"; }
      System.out.println("[" + r + "] URL=" + u.toExternalForm() + " URL.host='" + u.getHost() + "' URI " + uri + " OkHttp=" + ok + " rule=" + RuleAsWritten.resolve(base.toString(), r));
    }
  }
}
