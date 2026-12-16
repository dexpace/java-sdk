public class UriHosts {
  public static void main(String[] a) throws Exception {
    for (String t : new String[]{"http://1a/", "http://a.1b/", "http://xn--bcher-kva.example/", "http://a-/", "http://localhost:8080/", "http://10.0.0.1/", "http://999.1.1.1/", "http://a.b-/", "http://my-host.internal/", "http://A.EXAMPLE./"}) {
      java.net.URI u = new java.net.URI(t);
      String ok; try { ok = okhttp3.HttpUrl.get(t).host(); } catch (Exception e) { ok = "IAE " + e.getMessage(); }
      System.out.println(t + " URI.host=" + u.getHost() + " OkHttp=" + ok);
    }
  }
}
