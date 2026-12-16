import java.net.*;
public class R { public static void main(String[] a) throws Exception {
  URI base = new URI("http://api.example/v1/items?page=1");
  for (String ref : new String[]{"///h/p", "//", "?page=2"}) {
    try { URI r = base.resolve(ref); System.out.println(ref + " -> " + r + " host=" + r.getHost() + " auth=" + r.getRawAuthority()); }
    catch (Exception e) { System.out.println(ref + " -> " + e); }
    try { URL u = new URL(base.toURL(), ref); System.out.println("  URL(base,ref) " + u + " host='" + u.getHost() + "'"); }
    catch (Exception e) { System.out.println("  URL " + e); }
  }
}}
