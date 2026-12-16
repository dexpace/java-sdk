import java.net.*;
import java.util.regex.*;

public class Targets {
  static final String UNRES = "A-Za-z0-9\\-._~", SUB = "!$&'()*+,;=";
  static final String PCT = "%[0-9A-Fa-f]{2}";
  static final String PCHAR = "(?:[" + UNRES + SUB + ":@]|" + PCT + ")";
  static final String USERINFO = "(?:[" + UNRES + SUB + ":]|" + PCT + ")*";
  static final String REGNAME = "(?:[" + UNRES + SUB + "]|" + PCT + ")*";
  static final String IPLIT = "\\[(?:[0-9A-Fa-f:.]+|v[0-9A-Fa-f]+\\.[" + UNRES + SUB + ":]+)\\]";
  static final Pattern RFC3986 = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://(?:" + USERINFO + "@)?(?:" + IPLIT + "|" + REGNAME
      + ")(?::[0-9]*)?(?:/" + PCHAR + "*)*(?:\\?(?:" + PCHAR + "|[/?])*)?(?:#(?:" + PCHAR + "|[/?])*)?$");

  public static void main(String[] a) throws Exception {
    String[] ts = {
      "http://h/caf\u00e9", "http://b\u00fccher.example/", "http://\u0131bm.example/", "http://\u00e9@h/p2", "http://h/p?q=\u00e9",
      "http://my_host/x", "http://ex%61mple.com/x", "http://h:99999/x", "http://[v1.x]/", "http://h:/x", "http://a!b/x",
      "http://h/a b", "http://h/a|b", "http://B\\@A/p2", "http://u@x:S@A/p2", "http://h/%zz", "http://h/a^b", "http://h/{x}",
      "http:///h/p", "http://h/p#a#b", "http://h/p?a[b]", "http://[::1]:8080/x", "http://h/p?a=%E9", "http://h~x/y" };
    for (String t : ts) {
      boolean rfc = RFC3986.matcher(t).matches();
      String uri; String uriHost;
      try { URI u = new URI(t); uri = "accepts"; uriHost = String.valueOf(u.getHost()); } catch (URISyntaxException e) { uri = "rejects"; uriHost = "-"; }
      String design = RuleAsWritten.resolve("http://h/base", t);
      String ok;
      try { okhttp3.HttpUrl h = okhttp3.HttpUrl.get(design.startsWith("REFUSED") ? t : design); ok = h.host() + ":" + h.port() + h.encodedPath() + (h.encodedQuery() != null ? "?" + h.encodedQuery() : ""); }
      catch (Exception e) { ok = "OkHttp " + e.getClass().getSimpleName() + ": " + e.getMessage(); }
      System.out.printf("%-26s rfc3986=%-5s URI=%-7s URI.host=%-14s design=%s | okhttp=%s%n", t, rfc, uri, uriHost,
          design.startsWith("REFUSED") ? design.replaceAll("\\(.*", "").trim() : "followed", ok);
    }
  }
}
