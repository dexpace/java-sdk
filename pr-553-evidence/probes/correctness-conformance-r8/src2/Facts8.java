import java.net.*;
public class Facts8 {
  public static void main(String[] a) throws Exception {
    String l64 = new String(new char[64]).replace('\0', 'a');
    String[] us = { "https:///h/p", "https://", "https:////h/p", "http://:80/p", "http://my_host/p", "http://ex%61mple.com/p",
      "http://b\u00fccher.example/p", "http://\u0131bm.example/p", "http://a.1b/p", "http://[fe80::1%25lo]/p", "http://" + l64 + ".example/p",
      "http://h:0/p", "http://h:65536/p", "http://h:65535/p", "http://h:/p", "http://h./p" };
    for (String u : us) {
      String url; try { URL x = new URL(u); url = "host='" + x.getHost() + "' port=" + x.getPort(); } catch (Exception e) { url = "EX " + e.getClass().getSimpleName(); }
      String uri; try { URI x = new URI(u); uri = "host=" + x.getHost() + " port=" + x.getPort(); } catch (Exception e) { uri = "EX " + e.getClass().getSimpleName(); }
      String ok; okhttp3.HttpUrl h = okhttp3.HttpUrl.parse(u); ok = h == null ? "null" : "host=" + h.host() + " port=" + h.port();
      System.out.println(u + "\n   URL " + url + " | URI " + uri + " | HttpUrl.parse " + ok);
    }
  }
}
