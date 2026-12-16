import java.net.*;
public class Pred { public static void main(String[] a) throws Exception {
  String base = "https://api.example.com/v1/items?page=1";
  String[] refs = {"/a b", "::not a url::", "/a|b", "/a^b", "?q=a b", "https://B\\@api.example.com/p2", "https://a@b@api.example.com/p2",
    "https://ıbm.example/", "https://u:p@h.example/x", "http://[::1]:8080/x", "/x%2Fy?a=%26", "?x=[1]", "/a{b}", "//h.example/./a/../b", "../../x", "https:h.example/p", "https:/u:p@h.example/p", "not a url"};
  for (String r : refs) {
    String u, v;
    try { u = new URL(new URL(base), r).toExternalForm(); } catch (Exception e) { System.out.println(System.getProperty("java.version") + " [" + r + "] URL EX " + e.getClass().getSimpleName()); continue; }
    try { URI x = new URI(u); v = x.getHost() == null ? "REFUSED (no host)" : "ok host=" + x.getHost(); } catch (URISyntaxException e) { v = "REFUSED (URI rejects)"; }
    System.out.println(System.getProperty("java.version") + " [" + r + "] -> " + u + " : " + v);
  }
}}
