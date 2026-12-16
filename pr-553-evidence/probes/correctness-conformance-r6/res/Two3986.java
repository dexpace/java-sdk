import java.net.*;
public class Two3986 {
  // RFC 3986 5.2.4
  static String removeDotSegments(String in) {
    StringBuilder out = new StringBuilder();
    String s = in;
    while (!s.isEmpty()) {
      if (s.startsWith("../")) s = s.substring(3);
      else if (s.startsWith("./")) s = s.substring(2);
      else if (s.startsWith("/./")) s = s.substring(2);
      else if (s.equals("/.")) s = "/";
      else if (s.startsWith("/../")) { s = s.substring(3); int i = out.lastIndexOf("/"); out.setLength(i < 0 ? 0 : i); }
      else if (s.equals("/..")) { s = "/"; int i = out.lastIndexOf("/"); out.setLength(i < 0 ? 0 : i); }
      else if (s.equals(".") || s.equals("..")) s = "";
      else { int j = s.indexOf('/', s.startsWith("/") ? 1 : 0); if (j < 0) j = s.length(); out.append(s, 0, j); s = s.substring(j); }
    }
    return out.toString();
  }
  // the stated rule: URL(base, ref); a reference with an empty path keeps the base's path; otherwise dot segments removed
  static String resolve(String base, String ref) throws Exception {
    if (ref.matches("^[A-Za-z][A-Za-z0-9+.-]*:.*")) return new URL(ref).toExternalForm(); // absolute: as written
    URL u = new URL(new URL(base), ref);
    String rest = ref.startsWith("//") ? ref.substring(2).replaceFirst("^[^/?#]*", "") : ref;
    String refPath = rest.split("[?#]", -1)[0];
    URL b = new URL(base);
    String path = refPath.isEmpty() && !ref.startsWith("//") ? b.getPath() : (ref.startsWith("/") && !ref.startsWith("//") ? removeDotSegments(u.getPath()) : u.getPath());
    String q = u.getQuery(); String f = u.getRef();
    return u.getProtocol() + "://" + u.getAuthority() + path + (q != null ? "?" + q : "") + (f != null ? "#" + f : "");
  }
  public static void main(String[] a) throws Exception {
    String base = "http://a/b/c/d;p?q";
    int bad = 0, n = 0;
    for (String[] t : Res3986.T) {
      if (t[0].equals("g:h") || t[0].equals("http:g")) continue; // absolute, used as written by design
      String r; try { r = resolve(base, t[0]); } catch (Exception e) { r = "EX " + e; }
      n++;
      if (!r.equals(t[1])) { bad++; System.out.println("DIFF [" + t[0] + "] rfc=" + t[1] + " got=" + r); }
    }
    String[][] extra = { {"http://h/v1/items?page=1", "?page=2", "http://h/v1/items?page=2"},
      {"http://h/v1/items?page=1", "/v1/../v2", "http://h/v2"}, {"http://h/v1/items?page=1", "../../x", "http://h/x"},
      {"http://h/v1/items?page=1", "a%2F..%2Fb", "http://h/v1/a%2F..%2Fb"}, {"http://h/v1/items?page=1", "%2e%2e/x", "http://h/v1/%2e%2e/x"},
      {"http://[::1]:8080/v1/items?page=1", "?p=2", "http://[::1]:8080/v1/items?p=2"} };
    for (String[] t : extra) { n++; String r = resolve(t[0], t[1]); if (!r.equals(t[2])) { bad++; System.out.println("DIFF " + t[1] + " exp=" + t[2] + " got=" + r); } }
    System.out.println(System.getProperty("java.version") + ": " + n + " cases, " + bad + " differ from RFC 3986");
  }
}
