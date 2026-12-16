public class UriHosts2 {
  public static void main(String[] a) throws Exception {
    String l64 = new String(new char[64]).replace('\0', 'a');
    String long254 = (new String(new char[63]).replace('\0', 'b') + ".").repeat(4).substring(0, 254);
    for (String t : new String[]{"http://" + l64 + ".example/", "http://" + long254 + "/", "http://[::1%25eth0]/", "http://[fe80::1%25lo]:8080/", "http://h:0/", "http://h:65535/", "http://h:65536/"}) {
      java.net.URI u = new java.net.URI(t);
      String ok; try { ok = okhttp3.HttpUrl.get(t).host(); } catch (Exception e) { ok = "IAE " + e.getMessage().substring(0, Math.min(40, e.getMessage().length())); }
      System.out.println(t.substring(0, Math.min(40, t.length())) + "... URI.host=" + (u.getHost() == null ? null : "set") + " port=" + u.getPort() + " OkHttp=" + (ok.startsWith("IAE") ? ok : "ok"));
    }
  }
}
