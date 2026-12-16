import java.net.*;
public class Mal { public static void main(String[] a) throws Exception {
  String[][] t = {{"https://api.example.com/x", "::not a url::"}, {"http://h/repo/issues?page=1", "not a url"}, {"http://h/repo/issues?page=1", "/a b"}, {"http://h/repo/issues?page=1", "http://h/a|b"}};
  for (String[] x : t) {
    String u, i;
    try { u = new URL(new URL(x[0]), x[1]).toExternalForm(); } catch (Exception e) { u = "EX " + e; }
    try { i = new URI(x[0]).resolve(x[1]).toString(); } catch (Exception e) { i = "EX " + e.getClass().getSimpleName(); }
    System.out.println(System.getProperty("java.version") + " [" + x[1] + "] URL=" + u + "  URI.resolve=" + i);
  }
}}
