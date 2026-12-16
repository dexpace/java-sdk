import java.net.*;
public class Res3986 {
  // RFC 3986 section 5.4.1 and 5.4.2 examples, base http://a/b/c/d;p?q
  static String[][] T = {
    {"g:h","g:h"},{"g","http://a/b/c/g"},{"./g","http://a/b/c/g"},{"g/","http://a/b/c/g/"},{"/g","http://a/g"},
    {"//g","http://g"},{"?y","http://a/b/c/d;p?y"},{"g?y","http://a/b/c/g?y"},{"#s","http://a/b/c/d;p?q#s"},
    {"g#s","http://a/b/c/g#s"},{"g?y#s","http://a/b/c/g?y#s"},{";x","http://a/b/c/;x"},{"g;x","http://a/b/c/g;x"},
    {"g;x?y#s","http://a/b/c/g;x?y#s"},{"","http://a/b/c/d;p?q"},{".","http://a/b/c/"},{"./","http://a/b/c/"},
    {"..","http://a/b/"},{"../","http://a/b/"},{"../g","http://a/b/g"},{"../..","http://a/"},{"../../","http://a/"},
    {"../../g","http://a/g"},
    {"../../../g","http://a/g"},{"../../../../g","http://a/g"},{"/./g","http://a/g"},{"/../g","http://a/g"},
    {"g.","http://a/b/c/g."},{".g","http://a/b/c/.g"},{"g..","http://a/b/c/g.."},{"..g","http://a/b/c/..g"},
    {"./../g","http://a/b/g"},{"./g/.","http://a/b/c/g/"},{"g/./h","http://a/b/c/g/h"},{"g/../h","http://a/b/c/h"},
    {"g;x=1/./y","http://a/b/c/g;x=1/y"},{"g;x=1/../y","http://a/b/c/y"},{"g?y/./x","http://a/b/c/g?y/./x"},
    {"g?y/../x","http://a/b/c/g?y/../x"},{"g#s/./x","http://a/b/c/g#s/./x"},{"g#s/../x","http://a/b/c/g#s/../x"},
    {"http:g","http:g | http://a/b/c/g (compat)"},
    {"//g/./x/../y","http://g/y"}, {"?","http://a/b/c/d;p?"}
  };
  public static void main(String[] a) throws Exception {
    String base = "http://a/b/c/d;p?q";
    for (String[] t : T) {
      String u, i;
      try { u = new URL(new URL(base), t[0]).toExternalForm(); } catch (Exception e) { u = "EX " + e.getClass().getSimpleName(); }
      try { i = new URI(base).resolve(t[0]).toString(); } catch (Exception e) { i = "EX " + e.getClass().getSimpleName(); }
      String mu = t[1].startsWith(u) ? "ok " : "DIFF";
      String mi = t[1].startsWith(i) ? "ok " : "DIFF";
      System.out.printf("%-14s rfc=%-24s URL[%s]=%-26s URI[%s]=%s%n", "[" + t[0] + "]", t[1], mu, u, mi, i);
    }
  }
}
