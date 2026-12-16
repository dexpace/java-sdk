import java.net.*;
public class Res { public static void main(String[] a) throws Exception {
  String base = "http://h/v1/items?page=1";
  for (String r : new String[]{"?page=2", "", "/v1/../v2", "g;x?y#s", ";x", "."}) {
    String u, i;
    try { u = new URL(new URL(base), r).toExternalForm(); } catch (Exception e) { u = "EX " + e; }
    try { i = new URI(base).resolve(r).toString(); } catch (Exception e) { i = "EX " + e; }
    System.out.println(System.getProperty("java.version") + " [" + r + "] URL=" + u + " URI=" + i);
  }
}}
