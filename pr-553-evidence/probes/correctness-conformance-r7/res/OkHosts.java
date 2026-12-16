public class OkHosts {
  public static void main(String[] a) {
    for (String t : new String[]{"http://a%20b/", "http://a%2Fb/", "http://a%00b/", "http://a%zzb/", "http://-a/", "http://a..b/", "http://a:65536/", "http://a:0/", "http://[::1%25eth0]/", "http://a_b/"}) {
      String uri; try { java.net.URI u = new java.net.URI(t); uri = "URI ok host=" + u.getHost(); } catch (Exception e) { uri = "URI rejects"; }
      String ok; try { okhttp3.HttpUrl h = okhttp3.HttpUrl.get(t); ok = "ok host=" + h.host() + " port=" + h.port(); } catch (Exception e) { ok = e.getClass().getSimpleName() + ": " + e.getMessage(); }
      System.out.println(t + "  " + uri + "  OkHttp " + ok);
    }
  }
}
