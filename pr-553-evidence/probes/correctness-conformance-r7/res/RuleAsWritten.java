import java.net.*;
import java.util.*;

/**
 * SD-59's rule as written at d32af9c, phrase by phrase:
 * - An absolute Location ("one with a scheme; //host is relative") is used as written; userinfo stripped (REDIR-12,
 *   everything before the authority's last '@', SD-41).
 * - A relative one: URL(base, ref); "a reference with no authority and an empty path keeps the base's path ... and any
 *   other has the dot segments of its resolved path removed (5.2.4)".
 * - Unresolvable when java.net.URI rejects its text as resolved, userinfo still in it, or when its URL.host is empty
 *   once its userinfo is removed. Scheme other than http/https: not followed (REDIR-31, PAGE-19).
 */
public class RuleAsWritten {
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
  static boolean hasScheme(String ref) { return ref.matches("^[A-Za-z][A-Za-z0-9+.-]*:.*"); }

  /** Returns the target text, or "REFUSED: why". */
  static String resolve(String base, String ref) {
    String text;
    try {
      if (hasScheme(ref)) {
        text = ref; // used as written
      } else {
        URL u = new URL(new URL(base), ref);
        boolean authority = ref.startsWith("//");
        String afterAuth = authority ? ref.substring(2).replaceFirst("^[^/?#]*", "") : ref;
        String refPath = afterAuth.split("[?#]", -1)[0];
        String path = (!authority && refPath.isEmpty()) ? new URL(base).getPath() : removeDotSegments(u.getPath());
        String q = u.getQuery(), f = u.getRef();
        text = u.getProtocol() + ":" + (u.getAuthority() != null ? "//" + u.getAuthority() : "") + path
            + (q != null ? "?" + q : "") + (f != null ? "#" + f : "");
      }
    } catch (Exception e) { return "REFUSED: URL threw " + e.getClass().getSimpleName(); }
    String scheme = text.substring(0, text.indexOf(':')).toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https")) return "REFUSED: scheme " + scheme + " (" + text + ")";
    try { new URI(text); } catch (URISyntaxException e) { return "REFUSED: URI rejects (" + e.getReason() + ") " + text; }
    String stripped = stripUserinfo(text);
    try {
      URL s = new URL(stripped);
      if (s.getHost() == null || s.getHost().isEmpty()) return "REFUSED: empty host (" + text + ")";
    } catch (MalformedURLException e) { return "REFUSED: URL(stripped) threw " + e.getMessage(); }
    return stripped;
  }
  static String stripUserinfo(String t) {
    int s = t.indexOf("//"); if (s < 0) return t;
    int end = s + 2; while (end < t.length() && "/?#".indexOf(t.charAt(end)) < 0) end++;
    String auth = t.substring(s + 2, end); int at = auth.lastIndexOf('@');
    return at < 0 ? t : t.substring(0, s + 2) + auth.substring(at + 1) + t.substring(end);
  }

  static final String[][] NORMAL = {
    {"g:h","g:h"},{"g","http://a/b/c/g"},{"./g","http://a/b/c/g"},{"g/","http://a/b/c/g/"},{"/g","http://a/g"},
    {"//g","http://g"},{"?y","http://a/b/c/d;p?y"},{"g?y","http://a/b/c/g?y"},{"#s","http://a/b/c/d;p?q#s"},
    {"g#s","http://a/b/c/g#s"},{"g?y#s","http://a/b/c/g?y#s"},{";x","http://a/b/c/;x"},{"g;x","http://a/b/c/g;x"},
    {"g;x?y#s","http://a/b/c/g;x?y#s"},{"","http://a/b/c/d;p?q"},{".","http://a/b/c/"},{"./","http://a/b/c/"},
    {"..","http://a/b/"},{"../","http://a/b/"},{"../g","http://a/b/g"},{"../..","http://a/"},{"../../","http://a/"},
    {"../../g","http://a/g"}};
  static final String[][] ABNORMAL = {
    {"../../../g","http://a/g"},{"../../../../g","http://a/g"},{"/./g","http://a/g"},{"/../g","http://a/g"},
    {"g.","http://a/b/c/g."},{".g","http://a/b/c/.g"},{"g..","http://a/b/c/g.."},{"..g","http://a/b/c/..g"},
    {"./../g","http://a/b/g"},{"./g/.","http://a/b/c/g/"},{"g/./h","http://a/b/c/g/h"},{"g/../h","http://a/b/c/h"},
    {"g;x=1/./y","http://a/b/c/g;x=1/y"},{"g;x=1/../y","http://a/b/c/y"},{"g?y/./x","http://a/b/c/g?y/./x"},
    {"g?y/../x","http://a/b/c/g?y/../x"},{"g#s/./x","http://a/b/c/g#s/./x"},{"g#s/../x","http://a/b/c/g#s/../x"},
    {"http:g","http:g"}};

  public static void main(String[] a) {
    String base = "http://a/b/c/d;p?q";
    int n = 0, same = 0;
    for (String[][] set : new String[][][]{NORMAL, ABNORMAL}) {
      for (String[] t : set) {
        n++;
        String got = resolve(base, t[0]);
        boolean eq = got.equals(t[1]);
        if (eq) same++;
        else System.out.println("[" + t[0] + "] rfc=" + t[1] + "  rule=" + got);
      }
    }
    System.out.println(System.getProperty("java.version") + ": " + n + " examples, " + same + " equal to RFC 3986 5.4");
  }
}
