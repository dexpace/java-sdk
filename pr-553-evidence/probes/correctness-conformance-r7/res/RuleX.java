import java.net.*;

/** The proposed rule: RuleAsWritten's, with the empty-URL.host clause replaced by "java.net.URI reads, its userinfo removed, no host or a port outside 1-65535". */
public class RuleX {
  static String resolve(String base, String ref) {
    String r = RuleAsWritten.resolve(base, ref);
    if (r.startsWith("REFUSED")) return r;
    try {
      URI u = new URI(r);
      if (u.getHost() == null) return "REFUSED: no host";
      if (u.getPort() != -1 && (u.getPort() < 1 || u.getPort() > 65535)) return "REFUSED: port";
    } catch (URISyntaxException e) { return "REFUSED: URI rejects stripped"; }
    return r;
  }
  public static void main(String[] a) {
    String base = "http://a/b/c/d;p?q";
    int n = 0, same = 0;
    for (String[][] set : new String[][][]{RuleAsWritten.NORMAL, RuleAsWritten.ABNORMAL}) for (String[] t : set) {
      n++; String got = resolve(base, t[0]); if (got.equals(t[1])) same++; else System.out.println("  [" + t[0] + "] rfc=" + t[1] + " rule=" + got);
    }
    System.out.println(System.getProperty("java.version") + ": " + n + " examples, " + same + " equal");
    String b2 = "https://A/v1/items?page=1";
    String[] ts = {"http://u@x:S3CR3T@A/p2", "https://\u00e9@A/p2", "https://B\\@A/p2", "http://my_host/x", "https://\u0131bm.example/", "http://ex%61mple.com/", "http://A:65536/", "http://A:0/", "http://[::1]:8080/x", "https://ibm.example./", "http://[v1.x]/", "/p?a[b]", "/caf\u00e9", "//", "///h/p", "::not a url::", "http://[::1%25eth0]/", "http://A:/x", "../../../x", "//A/a/./b/../c"};
    for (String t : ts) System.out.println("  " + t + " -> " + resolve(b2, t));
  }
}
