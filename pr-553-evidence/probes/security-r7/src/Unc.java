import java.net.*;
public class Unc {
  public static void main(String[] a) throws Exception {
    URL base = new URL("https://api.example/v1/items?page=1");
    for (String r : new String[]{"////evil.example/p", "////", "/////evil.example/p", "////@evil.example/p", "////evil.example:443/p"}) {
      String u, ur, ok;
      try { URL x = new URL(base, r); u = x.toExternalForm() + " auth=" + x.getAuthority() + " path=" + x.getPath(); } catch (Exception e) { u = "ERR " + e; }
      try { ur = new URI(base.toExternalForm()).resolve(r).toString(); } catch (Exception e) { ur = "ERR " + e; }
      okhttp3.HttpUrl h = okhttp3.HttpUrl.get(base.toExternalForm()).resolve(r);
      ok = h == null ? "null" : h.toString();
      System.out.println(r + "\n   URL(base,ref)=" + u + "\n   URI.resolve=" + ur + "\n   OkHttp resolve=" + ok);
    }
  }
}
